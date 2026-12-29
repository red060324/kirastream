"""Push one immutable ECS image, then verify the registry bytes before deployment."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

import delivery_current as current
import delivery_guard
import ota_actions as actions
from delivery import require
import release

REPOSITORY = "crpi-80dvxw9gjxwditzc.cn-hangzhou.personal.cr.aliyuncs.com/red-1/kirastream-api"


def skopeo(*args):
    return subprocess.check_output(["skopeo", *args], timeout=300, stderr=subprocess.DEVNULL)


def manifest(source):
    raw = skopeo("inspect", "--raw", source)
    doc = json.loads(raw)
    require(doc["schemaVersion"] == 2 and doc["layers"] and actions.DIGEST.fullmatch(doc["config"]["digest"]),
            "需要单平台镜像")
    return hashlib.sha256(raw).hexdigest()


def candidate():
    source = "oci-archive:" + str(Path(os.environ["RUNNER_TEMP"], "image.tar"))
    settings = json.loads(skopeo("inspect", "--config", source))
    labels = settings["config"]["Labels"]
    compose = hashlib.sha256(Path("deploy/docker-compose.ecs.yml").read_bytes()).hexdigest()
    require(settings["architecture"] == "amd64" and settings["os"] == "linux" and
            labels["org.opencontainers.image.revision"] == os.environ["GITHUB_SHA"]
            and labels["io.kirastream.ota-format"] == "1" and labels["io.kirastream.compose-sha256"] == compose,
            "镜像缺少本次部署输入")
    return source, manifest(source)


PIN = "ECS candidate sha256:"
WRITERS = {"build-image": "Push on strict current main only",
           "push-image": "Recheck stage and push exact digest"}


def denied_before_push(entries, job, step):
    """A failed control step cannot satisfy the detached writer's mandatory finish barrier."""
    writer, observer, _ = current.names({"stage": "ecs-push", "event": "push"}, "apply")
    guard = entries.get(observer)
    if (job["name"] != writer or job["conclusion"] != "failure" or step["conclusion"] != "failure"
            or not guard or guard["conclusion"] != "failure"):
        return False
    check = current.named(guard["steps"], "Authorize apply")
    return bool(check and check["status"] == "completed" and check["conclusion"] == "failure")


def attempt_digest(api, run, attempt):
    """A partial rerun can omit jobs. Only an observed write pins a digest."""
    route = f"actions/runs/{run['id']}/attempts/{attempt}/jobs?per_page=100"
    response = api.request(route)
    jobs = response["jobs"]
    require(isinstance(jobs, list) and actions.positive(response["total_count"])
            and len(jobs) == response["total_count"] <= 100
            and all(j["run_id"] == run["id"] and j["head_sha"] == run["head_sha"]
                    and j["run_attempt"] == attempt and actions.positive(j["id"])
                    and j["status"] == "completed" for j in jobs)
            and len({j["id"] for j in jobs}) == len(jobs) == len({j["name"] for j in jobs}),
            "先前镜像尝试的记录不完整")
    entries = {j["name"]: j for j in jobs}
    require(attempt > 1 or WRITERS.keys() <= entries.keys(), "首轮写入作业记录不完整")
    pinned = []
    for name, target in WRITERS.items():
        job = entries.get(name)
        if not job or (job["conclusion"] == "skipped" and not job.get("steps")):
            continue
        writes = [s for s in job["steps"] if s["name"] == target]
        require(len(writes) == 1 and writes[0]["status"] == "completed", "镜像写入尝试不明")
        if writes[0]["conclusion"] == "skipped" or denied_before_push(entries, job, writes[0]):
            continue
        pins = [s for s in job["steps"] if s["name"].startswith(PIN)]
        require(len(pins) == 1 and pins[0]["status"] == "completed" and pins[0]["conclusion"] == "success"
                and actions.positive(pins[0]["number"]) and actions.positive(writes[0]["number"])
                and pins[0]["number"] < writes[0]["number"],
                "镜像写入前缺少原始摘要")
        content = pins[0]["name"][len(PIN):]
        require(actions.DIGEST.fullmatch("sha256:" + content), "先前镜像标记有误")
        pinned.append(content)
    require(len(pinned) <= 1, "同一次尝试存在多个推送作业")
    return pinned[0] if pinned else None


def prior_content():
    attempt = int(os.environ["GITHUB_RUN_ATTEMPT"])
    require(1 <= attempt <= 10, "镜像重试超出取证范围")
    if attempt == 1:
        return None
    api = actions.client()
    run = actions.run_info(api)
    workflow = api.request("actions/workflows/" + actions.ECS)
    require(actions.positive(run["workflow_id"]) and run["workflow_id"] == workflow["id"]
            and actions.workflow_path(run["path"], run["head_sha"]) == workflow["path"]
            == ".github/workflows/" + actions.ECS, "部署工作流身份不符")
    prior = {attempt_digest(api, run, i) for i in range(1, attempt)} - {None}
    require(len(prior) <= 1, "同一运行的历史镜像摘要冲突")
    return next(iter(prior), None)


def restore():
    """Never rebuild a possibly published manifest on a rerun of the same workflow."""
    content = prior_content()
    if content:
        repo = "docker://" + REPOSITORY
        source = repo + "@sha256:" + content
        dest = repo + ":sha-" + os.environ["GITHUB_SHA"] + "-" + content
        require(manifest(source) == content and manifest(dest) == content, "先前推送的原镜像不可确认")
        path = Path(os.environ["RUNNER_TEMP"], "image.tar")
        require(not path.exists() and not path.is_symlink(), "恢复路径已占用")
        skopeo("copy", "--preserve-digests", source, "oci-archive:" + str(path))
        require(candidate()[1] == content, "恢复后镜像与原始构建不一致")
    release.output("restored", "true" if content else "false")


def publish():
    sha = os.environ["GITHUB_SHA"]
    source, content = candidate()
    require(actions.SHA.fullmatch(sha) and content == os.environ["DELIVERY_CONTENT"], "组装后的镜像已变化")
    tag = "sha-" + sha + "-" + content
    repo = "docker://" + REPOSITORY
    dest = repo + ":" + tag
    digest = "sha256:" + content
    previous = prior_content()
    require(not previous or previous == content, "同一运行不得更换镜像")
    tags = json.loads(skopeo("list-tags", repo))
    require(isinstance(tags["Tags"], list) and tags["Repository"] == REPOSITORY, "无法核实目标镜像仓库")
    require(not previous or tag in tags["Tags"], "无法确认原镜像，禁止重复推送")
    if tag in tags["Tags"]:
        verify_remote(repo, dest, content)
        if os.environ.get("DELIVERY_GRANT"):
            release.output("ready_key", "verified")
    elif delivery_guard.before_write("ecs-push", digest, payload={"content": content}):
        push_prepared(content, source)


def verify_remote(repo, dest, content):
    digest = "sha256:" + content
    require(manifest(repo + "@" + digest) == content and manifest(dest) == content,
            "目标镜像摘要无法回读")
    release.output("digest", digest)


def push_prepared(content, source=None):
    if source is None:
        source = "oci-archive:" + str(Path(os.environ["RUNNER_TEMP"], "image.tar"))
    repo = "docker://" + REPOSITORY
    dest = repo + ":sha-" + os.environ["GITHUB_SHA"] + "-" + content
    try:
        skopeo("copy", "--preserve-digests", source, dest)
    except (subprocess.SubprocessError, OSError):
        # A lost reply is never a reason to push a second time.
        require(manifest(dest) == content, "镜像推送结果不明")
    verify_remote(repo, dest, content)


if __name__ == "__main__":
    try:
        if sys.argv[1] == "restore":
            restore()
        elif sys.argv[1] == "inspect":
            release.output("content", candidate()[1])
        elif sys.argv[1] == "push":
            publish()
        else:
            sys.exit(2)
    except Exception:
        sys.exit("停止镜像交付，核对原主干提交、镜像摘要及本次注册表结果")
