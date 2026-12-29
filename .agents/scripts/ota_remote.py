"""Trusted workflow client. Send bounded data to the forced ECS command."""
import base64
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import ota
import release
from ota_deploy import pinned
from ota_host import COMMAND, deployment_record, receipt
from ota_store import digest, encoded, require


def send(payload):
    host, key = os.environ["ECS_HOST"], os.environ["ECS_HOST_KEY"]
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]*", host)
            and re.fullmatch(r"ssh-ed25519 [A-Za-z0-9+/]+=*", key), "missing pinned ECS host key")
    with tempfile.TemporaryDirectory() as folder:
        identity = Path(folder, "identity")
        with identity.open("w", encoding="utf-8") as out:
            os.fchmod(out.fileno(), 0o600)
            out.write(os.environ["ECS_SSH_KEY"].rstrip() + "\n")
        known = Path(folder, "known_hosts")
        known.write_text("kirastream-ecs " + key + "\n", encoding="ascii")
        command = ["ssh", "-F", "/dev/null", "-T", "-x", "-i", str(identity),
                   "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes", "-o", "IdentityAgent=none",
                   "-o", "ClearAllForwardings=yes", "-o", "StrictHostKeyChecking=yes",
                   "-o", "HostKeyAlias=kirastream-ecs", "-o", "UserKnownHostsFile=" + str(known),
                   "-o", "GlobalKnownHostsFile=/dev/null", "-o", "ConnectTimeout=15",
                   "root@" + host, COMMAND]
        raw = subprocess.check_output(command, input=encoded(payload), timeout=600, stderr=subprocess.DEVNULL,
                                      env={"PATH": os.environ["PATH"]})
        require(len(raw) <= ota.MAX_BYTES, "oversized host receipt")
        return ota.parse(raw)


def operate(action):
    import delivery_guard
    base = dict(sha=os.environ["GITHUB_SHA"], run=int(os.environ["GITHUB_RUN_ID"]),
                attempt=int(os.environ["GITHUB_RUN_ATTEMPT"]))
    inquiry = dict(base, action="status")
    current = send(inquiry)
    require(current["frozen"] is False, "ECS writes frozen")
    request = dict(base, action=action, expected=current)
    if action == "deploy":
        image = pinned(os.environ["KIRASTREAM_IMAGE"])
        compose = Path("deploy/docker-compose.ecs.yml").read_bytes()
        request.update(image=image, compose=base64.b64encode(compose).decode("ascii"), digest=digest(compose))
        target = image.split("@")[1]
        if delivery_guard.before_write("ecs-deploy", target, payload=request):
            send_prepared(request)
        return

    require(action in ("prepare", "confirm"), "invalid OTA command")
    data = ota.parse(release.PLAN.read_bytes())
    tag, _ = release.resolve_release_tag(data)
    release.verify_public_record(data)
    request["target"] = {k: data[k] for k in ("version", "tag", "text", "sha")}
    try:
        if action == "confirm":
            request["receipt"] = os.environ["OTA_RECEIPT"]
            require(request["receipt"] == receipt(request, current), "prepared generation changed")
            release.verify_ota(data, os.environ["API_URL"])
            phase = "ota-confirm"
        else:
            phase = "ota-recover" if os.environ.get("RESUME") == "true" else "ota-prepare"
        ready = delivery_guard.before_write(phase, tag, installed=current, payload=request)
    except Exception:
        diagnose(request)
        raise
    if ready:
        send_prepared(request)


def validate_request(stage, target, request):
    require(request["sha"] == os.environ["GITHUB_SHA"] and request["run"] == int(os.environ["GITHUB_RUN_ID"])
            and request["attempt"] == int(os.environ["GITHUB_RUN_ATTEMPT"]), "wrong host request")
    if stage == "ecs-deploy":
        require(request["action"] == "deploy" and pinned(request["image"]).endswith("@" + target)
                and request["digest"] == digest(Path("deploy/docker-compose.ecs.yml").read_bytes()),
                "wrong image or compose")
        return
    data = ota.parse(release.PLAN.read_bytes())
    action = {"ota-prepare": "prepare", "ota-recover": "prepare", "ota-confirm": "confirm"}[stage]
    require(request["action"] == action and target == data["tag"] and
            request["target"] == {k: data[k] for k in ("version", "tag", "text", "sha")}, "wrong OTA target")


def expected_deployment(request, status):
    expected = request["expected"]
    require(isinstance(status, dict) and set(status) == set(expected), "incomplete deployment status")
    if expected["image"] != request["image"] or expected["compose"] != request["digest"]:
        expected = dict(expected, image=request["image"], compose=request["digest"],
                        imageId=status["imageId"], container=status["container"])
    require(encoded(status) == encoded(expected), "unexpected deployment state")
    return deployment_record(request, expected)


def recover_deployment(request):
    # Ask once under the same forced key. A status read, even with a matching
    # image, cannot tell which attempt completed or whether it is healthy.
    inquiry = dict(action="verify-deploy", **{k: request[k] for k in ("run", "attempt", "sha", "image", "digest")})
    try:
        result = send(inquiry)
        status = result["status"]
        proof = expected_deployment(request, status)
        require(encoded(result) == encoded(dict(proof, healthy=True, receipt=digest(encoded(proof)))),
                "unverified deployment readback")
        return status
    except Exception:
        release.summary("部署结果未确认，核对原运行、镜像及健康记录，勿重复部署")
        raise


def send_prepared(request):
    action = request["action"]
    if action == "deploy":
        image = request["image"]
        target = image.split("@")[1]
        try:
            installed = send(request)
            source = ""
        except (TimeoutError, ConnectionError, subprocess.TimeoutExpired, subprocess.CalledProcessError) as err:
            # SSH returns 255 on transport failure. A remote rejection must
            # stay failed even if an earlier deployment is visible.
            if isinstance(err, subprocess.CalledProcessError) and err.returncode != 255:
                raise
            installed = recover_deployment(request)
            source = "回查"
        else:
            # A plain deployment response is not bound to a run and attempt.
            # A single read-only query checks the committed proof and probes the host.
            expected_deployment(request, installed)
            proof = recover_deployment(request)
            require(encoded(installed) == encoded(proof), "deployment changed before confirmation")
        release.output("verified_digest", target)
        release.output("verified_image_id", installed["imageId"])
        release.summary(f"API 镜像、运行身份、健康和版本已{source}确认")
        return

    current, data = request["expected"], request["target"]
    tag = data["tag"]
    try:
        after = send(request)
        require(after["version"] == data["version"] and after["mode"] == current["mode"]
                and after["image"] == current["image"] and after["epoch"] == current["epoch"],
                "wrong OTA generation")
        if action == "prepare":
            proof = after.pop("receipt")
            require(receipt(request, after) == proof, "invalid host receipt")
            release.output("receipt", proof)
            release.summary(f"{tag} 本机核验通过，代号 {int(after['generation'])}，等待外部确认")
        else:
            require(after["pending"] is False and after["generation"] == current["generation"],
                    "OTA confirmation missing")
            release.output("verified_version", data["version"])
            release.output("verified_tag", tag)
            release.summary(f"{tag} 已确认，代号 {int(after['generation'])}")
    except Exception:
        diagnose(request)
        raise


def diagnose(request):
    action, data = request["action"], request["target"]
    tag = data["tag"]
    inquiry = dict(action="status", **{k: request[k] for k in ("run", "attempt", "sha")})
    # A timeout may occur after the atomic cutover. Never compensate by
    # installing the previous version. Re-read only, then fail the job.
    stage = "结果不明"
    try:
        observed = send(inquiry)
        if observed["version"] == data["version"]:
            stage = "已切换待确认" if observed["pending"] else "目标已可见，复核确认记录"
        elif ota.version(observed["version"]) > ota.version(data["version"]):
            stage = "已有更高版本，禁止旧任务覆盖"
        else:
            stage = "尚未切换"
        stage += f"，代号 {int(observed['generation'])}"
    except Exception:
        pass
    release.summary(f"{tag} 制品已公开，核对更新信息。{action} 阶段{stage}。从原任务恢复，勿重发。")


if __name__ == "__main__":
    try:
        operate(sys.argv[1])
    except Exception:
        sys.exit("ECS operation not confirmed. Check the protected task and host state.")
