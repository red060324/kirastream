"""Restricted ECS entry point for Python 3.6+. See docs/guidance/ota-live.md."""
import base64
import contextlib
import os
from pathlib import Path
import re
import sys
import tempfile
import time
from urllib.parse import urlsplit

import ota
from ota_deploy import API, image_info, pinned, settings
from ota_store import Store, checked, digest, encoded, matches, read, record, require, snapshot, write

LOCK = "/var/lock/kirastream-ota.lock"
COMMAND = "kirastream-ota-v1"
ROLES = {"android": ("status", "prepare", "confirm"), "backend": ("status", "deploy", "verify-deploy")}
DRAIN = ("oldJobsDrained", "oldAccessRevoked", "oldRetriesBlocked", "unknownResultsResolved")


@contextlib.contextmanager
def locked(path=LOCK, timeout=30):
    import fcntl
    fd = os.open(str(path), os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
    try:
        checked(os.fstat(fd))
        deadline = time.monotonic() + timeout
        while True:
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() >= deadline:
                    raise RuntimeError("OTA lock timeout")
                time.sleep(0.1)
        yield
    finally:
        os.close(fd)


def check_local(fields):
    ota.probe(ota.LOCAL, fields)


def validate_request(role, request):
    require(isinstance(request, dict) and request.get("action") in ROLES.get(role, ()),
            "unknown role or operation")
    base = {"action", "sha", "run", "attempt"}
    action = request["action"]
    extra = {"status": set(), "prepare": {"expected", "target"},
             "confirm": {"expected", "target", "receipt"},
             "deploy": {"expected", "image", "compose", "digest"},
             "verify-deploy": {"image", "digest"}}[action]
    require(set(request) == base | extra and re.fullmatch("[0-9a-f]{40}", request["sha"])
            and all(type(request[k]) is int and request[k] > 0 for k in ("run", "attempt")),
            "invalid ECS request binding")
    if action in ("prepare", "confirm"):
        target = request["target"]
        require(set(target) == {"version", "tag", "text", "sha"} and target["sha"] == request["sha"],
                "unbound OTA record")
        snapshot(target, 1)
    if action in ("deploy", "verify-deploy"):
        pinned(request["image"])
        require(re.fullmatch("[0-9a-f]{64}", request["digest"]), "invalid Compose digest")


def deployment_record(request, status):
    """Bind the private commit record to the exact runtime and OTA generation."""
    ota.version(status["version"])
    require(status["image"] == request["image"] and status["compose"] == request["digest"]
            and re.fullmatch("sha256:[0-9a-f]{64}", status["imageId"])
            and all(re.fullmatch("[0-9a-f]{64}", status[k]) for k in ("container", "epoch", "state"))
            and status["frozen"] is False and status["pending"] is False
            and type(status["generation"]) is int
            and ((status["mode"] == "env" and status["generation"] == 0)
                 or (status["mode"] == "live" and status["generation"] > 0)),
            "unverified deployment identity")
    return dict(format=1, role="backend", status=status,
                **{k: request[k] for k in ("run", "attempt", "sha", "image")})


class Host:
    def __init__(self, api, lock=LOCK):
        self.api = api
        self.lock = lock
        self.store = Store(api.root)
        self.control = self.store.private / "policy.json"
        self.publication = self.store.private / "ota-operation.json"
        self.previous = self.store.private / "previous.json"
        self.deployment = self.store.private / "deployment.json"
        self.proof = self.store.private / "transition.json"
        self.switched = self.store.private / "switched.json"

    def policy(self):
        p = record(self.control)
        require(p["mode"] in ("live", "env") and re.fullmatch("[0-9a-f]{64}", p["epoch"])
                and type(p["frozen"]) is bool and all(p.get(k) is True for k in DRAIN),
                "legacy writer isolation unverified")
        return p

    def status(self):
        p = self.policy()
        status = dict(self.api.running(p["mode"]), mode=p["mode"], epoch=p["epoch"], frozen=p["frozen"])
        if p["mode"] == "live":
            state = self.store.load()
            key = state["pending"] or state["confirmed"]
            status.update(generation=key["generation"], version=key["version"],
                          pending=state["pending"] is not None, state=digest(encoded(state)))
        else:
            fields = self.api.legacy()
            status.update(generation=0, version=fields["latestVersion"], pending=False, state=digest(encoded(fields)))
        return status

    def compare(self, request):
        actual = self.status()
        require(not actual["frozen"] and encoded(actual) == encoded(request["expected"]),
                "stale host, image, mode or generation")
        return actual

    def current(self, status):
        if status["mode"] == "env":
            return self.api.legacy()
        state = self.store.load()
        key = state["pending"] or state["confirmed"]
        self.store.check_pointer(key)
        return self.store.expected(key)

    def bind_publication(self, request, before):
        """Persist the run and attempt before a cutover can become visible under the host lock."""
        target = request["target"]
        version = ota.version(target["version"])
        current = ota.version(before["version"])
        require(version >= current and (not before["pending"] or version == current), "stale OTA target")
        if before["mode"] == "live" and version == current:
            state = self.store.load()
            matches(target, state["pending"] or state["confirmed"])
        binding = dict(run=request["run"], attempt=request["attempt"], version=target["version"],
                       sha=request["sha"], target=digest(encoded(target)))
        try:
            prior = record(self.publication)
        except FileNotFoundError:
            require(not before["pending"] and request["action"] == "prepare", "OTA operation unavailable")
            prior = None
        if prior is not None:
            require(isinstance(prior, dict) and set(prior) == set(binding)
                    and all(type(prior[k]) is int and prior[k] > 0 for k in ("run", "attempt"))
                    and re.fullmatch("[0-9a-f]{40}", prior["sha"])
                    and re.fullmatch("[0-9a-f]{64}", prior["target"]), "invalid OTA operation")
            previous = ota.version(prior["version"])
            if request["action"] == "confirm":
                require(encoded(prior) == encoded(binding), "superseded OTA receipt")
                return
            if version == previous:
                require(binding["attempt"] >= prior["attempt"] and
                        dict(prior, attempt=binding["attempt"]) == binding, "superseded OTA operation")
            else:
                require(not before["pending"] and previous <= current < version, "unresolved OTA operation")
        if binding != prior:
            write(self.publication, encoded(binding), 0o600)

    def android(self, request):
        before = self.compare(request)
        target = request["target"]
        fields = ota.fields(target["version"], target["tag"], target["text"])
        self.bind_publication(request, before)
        if request["action"] == "prepare":
            if before["mode"] == "live":
                self.store.prepare(target, check_local)
            else:
                if target["version"] != before["version"]:
                    check_local(self.api.legacy())
                ota.apply(target["version"], target["text"], target["tag"])
            after = self.status()
            require(after["image"] == before["image"] and after["mode"] == before["mode"]
                    and (after["mode"] != "live" or after["container"] == before["container"]),
                    "API changed during OTA")
            check_local(fields)
            return dict(after, receipt=receipt(request, after))
        # The caller has checked the public endpoint outside this lock.
        # Bind that check to this exact preparation, not just a version string.
        require(request["receipt"] == receipt(request, before), "stale OTA receipt")
        if before["mode"] == "live":
            self.store.confirm(target, check_local)
        else:
            require(self.api.legacy() == fields, "environment OTA drift")
            check_local(fields)
        after = self.status()
        require(not after["pending"] and after["version"] == target["version"], "confirmation incomplete")
        return after

    def previous_deployment(self, request, current):
        # Keep the previous Compose for operator rollback. Bind the local
        # configuration by digest only and never include it in SSH receipts.
        compose = read(self.api.compose)
        require(digest(compose) == current["compose"], "unexpected previous Compose")
        return dict(image=current["image"], digest=current["compose"],
                    compose=base64.b64encode(compose).decode("ascii"),
                    config=digest(self.api.config().encode("utf-8")), status=current,
                    target={k: request[k] for k in ("run", "attempt", "sha", "image", "digest")})

    def install(self, image, compose, mode, expected, previous=None):
        old = self.api.config()
        old_compose = read(self.api.compose)
        prior_mode = self.policy()["mode"]
        prior = self.api.running(prior_mode)
        if mode == "live":
            self.api.check_reader(image, expected)
        try:
            write(self.api.compose, compose)
            write(self.api.env, settings(old, image, mode).encode("utf-8"), 0o600)
            self.api.up(image, mode)
            ota.wait_local(expected)
            installed = self.api.running(mode, compatible=True)
            require(installed["image"] == image and installed["compose"] == digest(compose),
                    "deployed API does not match target")
            return installed
        except Exception:
            write(self.api.compose, old_compose)
            write(self.api.env, old.encode("utf-8"), 0o600)
            self.api.up(prior["image"], prior_mode)
            ota.wait_local(expected)
            restored = self.api.running(prior_mode)
            require(restored["image"] == prior["image"], "API rollback incomplete")
            if previous is not None:
                # Compose may recreate the old container. Record its new ID
                # only after the original image, inputs and OTA are healthy.
                status = dict(previous["status"], container=restored["container"])
                check_local(expected)
                require(re.fullmatch("[0-9a-f]{64}", restored["container"])
                        and encoded(self.status()) == encoded(status)
                        and self.api.config() == old and read(self.api.compose) == old_compose,
                        "rollback identity changed")
                write(self.previous, encoded(dict(previous, status=status)), 0o600)
            raise

    def checked_deployment(self, request, before, fields, image_id):
        installed = self.api.running(before["mode"], compatible=True)
        proof = deployment_record(request, dict(before, **installed))
        require(installed["imageId"] == image_id and fields["latestVersion"] == before["version"],
                "deployed image or OTA mismatch")
        check_local(fields)
        require(encoded(self.status()) == encoded(proof["status"]), "deployment changed during probe")
        return proof

    def verify_deploy(self, request, current, prior):
        # A matching image alone does not attribute a completed deployment to
        # this run. Never repair a missing receipt or refresh it on a read.
        require(encoded(prior) == encoded(deployment_record(request, current)), "unconfirmed deployment")
        image_id = image_info(request["image"], request["digest"], request["sha"])
        proof = self.checked_deployment(request, current, self.current(current), image_id)
        require(encoded(proof) == encoded(prior) == encoded(record(self.deployment)), "deployment identity changed")
        return proof

    def check_first_retry(self, request, current):
        try:
            previous = record(self.previous, 2 * ota.MAX_BYTES)
        except FileNotFoundError:
            return  # No installation reached the host yet.
        target = previous.get("target")
        require(isinstance(target, dict) and type(target.get("attempt")) is int
                and 0 < target["attempt"] < request["attempt"], "missing previous deployment identity")
        original = dict(request, attempt=target["attempt"])
        require(encoded(previous) == encoded(self.previous_deployment(original, current)),
                "unconfirmed rollback or different deployment target")
        check_local(self.current(current))

    def resume_deploy(self, request, current):
        require(not current["pending"], "OTA verification pending")
        try:
            prior = record(self.deployment)
        except FileNotFoundError:
            prior = None
        if prior is not None:
            require(type(prior["run"]) is int and 0 < prior["run"] <= request["run"]
                    and type(prior["attempt"]) is int and prior["attempt"] > 0, "superseded ECS request")
        if prior is None or prior["run"] < request["run"]:
            if request["attempt"] > 1:
                # A cutover can finish just before the private receipt write
                # fails. Do not adopt or overwrite an unaccounted-for image.
                require(current["image"] != request["image"] and (prior is None or current["image"] == prior["image"]),
                        "missing original deployment proof")
                if prior is None:
                    self.check_first_retry(request, current)
            return None
        require(request["attempt"] >= prior["attempt"], "superseded ECS attempt")
        proof = self.verify_deploy(dict(request, attempt=prior["attempt"]), current, prior)
        if request["attempt"] > prior["attempt"]:
            # Only an authorized deploy may record a later attempt. It must
            # pass fresh checks against the same commit and immutable digest.
            write(self.deployment, encoded(dict(proof, attempt=request["attempt"])), 0o600)
        return proof["status"]

    def deploy(self, request):
        image = pinned(request["image"])
        body = base64.b64decode(request["compose"], validate=True)
        require(0 < len(body) <= ota.MAX_BYTES and digest(body) == request["digest"], "bad Compose checksum")
        with locked(self.lock):
            resumed = self.resume_deploy(request, self.compare(request))
            if resumed is not None:
                return resumed
        # Upload and registry pulls never hold the activation lock. A unique
        # staging path cannot replace the active Compose file before the CAS.
        with tempfile.TemporaryDirectory(dir=str(self.store.private)) as folder:
            staged = Path(folder) / "docker-compose.ecs.yml"
            write(staged, body, 0o600)
            self.api.pull(image, request["digest"], request["sha"])
            with locked(self.lock):
                current = self.compare(request)
                resumed = self.resume_deploy(request, current)
                if resumed is not None:
                    return resumed
                expected = self.current(current)
                check_local(expected)
                compose = read(staged)
                require(digest(compose) == request["digest"], "staged Compose changed")
                expected_id = image_info(image, request["digest"], request["sha"])
                if current["image"] != image or current["compose"] != request["digest"]:
                    previous = self.previous_deployment(request, current)
                    write(self.previous, encoded(previous), 0o600)
                    self.install(image, compose, current["mode"], expected, previous)
                proof = self.checked_deployment(request, current, expected, expected_id)
                write(self.deployment, encoded(proof), 0o600)
                return proof["status"]

    def handle(self, role, request):
        validate_request(role, request)
        if request["action"] == "deploy":
            return self.deploy(request)
        with locked(self.lock):
            if request["action"] == "status":
                return self.status()
            if request["action"] == "verify-deploy":
                proof = self.verify_deploy(request, self.status(), record(self.deployment))
                return dict(proof, healthy=True, receipt=digest(encoded(proof)))
            return self.android(request)

    def transition(self, action):
        """Local operator only. Keep writers frozen through external verification."""
        with locked(self.lock):
            policy = self.policy()
            proof = record(self.proof)
            before = self.status()
            require(policy["frozen"] and proof["action"] == action and proof["expected"] == before
                    and proof["approved"] == proof["published"] and not before["pending"],
                    "missing transition authorization or original publication")
            target = proof["approved"]
            snapshot(target, 1)
            fields = ota.fields(target["version"], target["tag"], target["text"])
            require(fields == self.current(before), "release does not match live version")
            check_local(fields)
            mode = before["mode"]
            image = before["image"]
            compose = read(self.api.compose)
            self.api.running(mode, compatible=True)
            if mode == "live":
                matches(target, self.store.load()["confirmed"])
            if action == "restore-image":
                previous = record(self.previous, 2 * ota.MAX_BYTES)
                image = pinned(previous["image"])
                compose = base64.b64decode(previous["compose"], validate=True)
                require(digest(compose) == previous["digest"] and image == proof["restoreImage"],
                        "unknown rollback target")
                image_info(image, previous["digest"])
            elif action == "activate" and mode == "env":
                self.store.initialize(target)
                self.api.check_mount(self.store, self.store.load()["confirmed"])
                mode = "live"
            elif action == "project-env" and mode == "live":
                old = read(self.api.app_env, 128 * 1024).decode("utf-8")
                projected = ota.render(old, target["version"], target["text"], target["tag"])
                ota.replace(self.api.app_env, projected)
                mode = "env"
            else:
                raise ValueError("unsupported mode transition")
            try:
                self.install(image, compose, mode, fields)
            except Exception:
                if action == "project-env":
                    ota.replace(self.api.app_env, old)
                raise
            write(self.control, encoded(dict(policy, mode=mode)), 0o600)
            current = self.status()
            write(self.switched, encoded(dict(status=current, proof=digest(encoded(proof)))), 0o600)
            return current

    def finish(self):
        """Only the operator can reopen the two writers after an external check."""
        with locked(self.lock):
            binding = record(self.switched)
            proof = record(self.proof)
            current = self.status()
            require(current["frozen"] and current == binding["status"]
                    and digest(encoded(proof)) == binding["proof"], "unverified transition")
            fields = self.current(current)
            url = proof["publicURL"]
            parts = urlsplit(url)
            require(parts.scheme in ("http", "https") and parts.hostname
                    and not (parts.username or parts.password or parts.query or parts.fragment),
                    "invalid public API")
        ota.probe(url, fields)
        with locked(self.lock):
            require(self.status() == current and record(self.proof) == proof and record(self.switched) == binding,
                    "transition changed during external probe")
            check_local(fields)
            policy = dict(self.policy(), frozen=False, epoch=os.urandom(32).hex())
            write(self.control, encoded(policy), 0o600)
            return self.status()


def receipt(request, status):
    return digest(encoded(dict(status=status, run=request["run"], attempt=request["attempt"],
                               target=request["target"])))


def main():
    role, = sys.argv[1:]
    require(os.geteuid() == 0, "requires restricted host identity")
    if role in ROLES:
        require(os.environ.get("SSH_ORIGINAL_COMMAND") == COMMAND, "untrusted SSH command")
        body = sys.stdin.buffer.read(65537)
        require(len(body) <= 65536, "oversized ECS request")
        return Host(API()).handle(role, ota.parse(body))
    require(role in ("activate", "project-env", "restore-image", "finish", "status")
            and "SSH_ORIGINAL_COMMAND" not in os.environ, "unknown host command")
    host = Host(API())
    if role == "status":
        with locked(host.lock):
            return host.status()
    return host.finish() if role == "finish" else host.transition(role)


if __name__ == "__main__":
    try:
        sys.stdout.buffer.write(encoded(main()))
    except Exception:
        sys.exit("ECS action not confirmed. Inspect the original task and current generation.")
