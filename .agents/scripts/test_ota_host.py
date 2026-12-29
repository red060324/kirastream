"""Use disposable directories and a Docker adapter under the real POSIX lock."""
import base64
import concurrent.futures
import json
import os
import threading
import unittest
from unittest.mock import patch

import ota
import ota_deploy as docker
import ota_host as host
from ota_store import digest, encoded, read, record, write
from test_ota_store import OLD, NEXT, LAST, fields, temporary

IMAGE = docker.REPO + "@sha256:" + "f" * 64
NEW = docker.REPO + "@sha256:" + "e" * 64
COMPOSE = b"services: {}\n"


def policy(mode="live", frozen=False):
    return dict(mode=mode, epoch="0"*64, frozen=frozen, **{key: True for key in host.DRAIN})


def base(action, target=NEXT):
    return dict(action=action, sha=target["sha"], run=42, attempt=1)


def deploy_request(expected):
    return dict(base("deploy"), image=NEW, expected=expected, digest=digest(COMPOSE),
                compose=base64.b64encode(COMPOSE).decode())


class Runtime(docker.API):
    def __init__(self, root):
        self.root = root
        self.app_env = root / "app.env"
        self.compose = root / "compose"
        self.env = root / ".env"
        for path in (self.app_env, self.compose, self.env):
            path.touch(mode=0o600)
        self.app_env.write_text(ota.render("KIRASTREAM_LATEST_APP_VERSION=1.8.0\n", "1.8.0", OLD["text"], OLD["tag"]))
        self.compose.write_bytes(b"old")
        self.env.write_text(docker.settings("PG=untouched\n", IMAGE, "live"))
        self.image = IMAGE
        self.mode = "live"
        self.starts = 0

    def running(self, mode, compatible=False):
        if mode != self.mode:
            raise ValueError("bad API mode")
        return dict(image=self.image, imageId=self.image.split("@")[1],
                    compose=digest(self.compose.read_bytes()), container=digest(str(self.starts).encode()))

    def up(self, image, mode):
        self.starts += 1
        self.image = image
        self.mode = mode

    def pull(self, image, compose, sha):
        return image.split("@")[1]

    def check_mount(self, store, key):
        if not read(store.state):
            raise ValueError("no mount")

    def check_reader(self, image, expected):
        if expected["minSupportedVersion"] != "0.1.0":
            raise ValueError("invalid floor")


class HostTests(unittest.TestCase):
    def setUp(self):
        root = temporary(self)
        self.api = Runtime(root)
        self.host = host.Host(self.api, root / "lock")
        self.host.store.initialize(OLD)
        write(self.host.control, encoded(policy()), 0o600)
        for mocked in (patch.object(host, "check_local"), patch.object(ota, "wait_local"),
                       patch.object(host, "image_info", side_effect=lambda image, *_: image.split("@")[1])):
            mocked.start()
            self.addCleanup(mocked.stop)

    def prepare(self, expected, target=NEXT):
        return self.host.handle("android", dict(base("prepare", target), target=target, expected=expected))

    def confirm(self, result, target=NEXT):
        expected = dict(result)
        proof = expected.pop("receipt")
        return self.host.handle("android", dict(base("confirm", target), target=target,
                                                expected=expected, receipt=proof))

    def test_bound_roles_freeze_drain_and_old_commands(self):
        before = self.host.status()
        for field in host.DRAIN:
            write(self.host.control, encoded(dict(policy(), **{field: False})), 0o600)
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.prepare(before)
        write(self.host.control, encoded(policy(frozen=True)), 0o600)
        with self.assertRaises(ValueError):
            self.prepare(self.host.status())
        write(self.host.control, encoded(policy()), 0o600)
        for role, payload in (("backend", base("prepare")), ("android", deploy_request(before)),
                              ("legacy", base("status")), ("android", dict(base("status"), script="old")),
                              ("android", dict(base("status"), run=0)),
                              ("android", dict(base("prepare"), target=OLD, expected=before))):
            with self.assertRaises(ValueError):
                self.host.handle(role, payload)
        for cmd in ("python3 -", "scp -t /opt", "kirastream-ota-v1 && true", ""):
            with patch.object(host.os, "geteuid", return_value=0), patch.dict(
                    os.environ, SSH_ORIGINAL_COMMAND=cmd), patch.object(host.sys, "argv", ["host", "android"]):
                with self.assertRaises(ValueError):
                    host.main()
        self.assertEqual(self.host.status(), before)
        self.assertEqual(self.api.starts, 0)

    def test_simultaneous_reordered_stale_and_idempotent(self):
        prior = self.host.status()
        barrier = threading.Barrier(2)
        def compete(target):
            barrier.wait(timeout=3)
            try:
                return target, self.prepare(prior, target)
            except ValueError:
                return target, None

        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            outcomes = list(pool.map(compete, (NEXT, LAST)))
        (selected, activated), = [it for it in outcomes if it[1]]
        self.assertTrue(activated["pending"])
        rejected = dict(activated, receipt="0"*64)
        with self.assertRaises(ValueError):
            self.confirm(rejected, selected)
        installed = self.confirm(activated, selected)
        self.assertFalse(installed["pending"])
        with self.assertRaises(ValueError):
            self.confirm(activated, selected)
        self.assertEqual(self.confirm(self.prepare(installed, selected), selected), installed)
        if selected != LAST:
            self.confirm(self.prepare(installed, LAST), LAST)
        current = self.host.status()
        self.assertEqual(current["version"], LAST["version"])
        with self.assertRaises(ValueError):
            self.prepare(current, NEXT)
        self.assertEqual(self.host.status(), current)
        self.assertEqual(self.api.starts, 0)
        with host.locked(self.host.lock):
            with self.assertRaisesRegex(RuntimeError, "timeout"), host.locked(self.host.lock, timeout=0):
                self.fail("lock re-entered")
        with host.locked(self.host.lock, timeout=0):
            pass

    def test_only_original_run_can_resume_and_new_attempt_retires_older_receipts(self):
        def request(action, run, attempt, **args):
            req = dict(base(action), run=run, attempt=attempt, expected=self.host.status(), target=NEXT, **args)
            return self.host.handle("android", req)

        first = request("prepare", 27, 2)
        self.assertTrue(first["pending"])
        before = self.host.status()
        # The process exits between SSH calls. The owner must survive a new Host instance.
        self.host = host.Host(self.api, self.host.lock)
        for run, attempt in ((80, 1), (27, 1)):
            with self.subTest(run=run, attempt=attempt), self.assertRaises(ValueError):
                request("prepare", run, attempt)
            self.assertEqual(before, self.host.status())
        self.assertEqual(request("prepare", 27, 2), first)
        later = request("prepare", 27, 3)
        self.assertNotEqual(later["receipt"], first["receipt"])
        with self.assertRaises(ValueError):
            request("confirm", 27, 2, receipt=first["receipt"])
        confirmed = request("confirm", 27, 3, receipt=later["receipt"])
        self.assertFalse(confirmed["pending"])
        self.assertEqual(confirmed["generation"], before["generation"])
        self.assertEqual(self.api.starts, 0)
        self.assertEqual(self.confirm(self.prepare(confirmed, LAST), LAST)["version"], LAST["version"])

    def test_operation_must_be_durable_before_cutover_and_corruption_stops_recovery(self):
        before = self.host.status()
        binding = self.host.store.private / "ota-operation.json"
        with patch.object(self.host.store, "prepare", side_effect=OSError("crash before new generation")):
            with self.assertRaises(OSError):
                self.prepare(before)
        self.assertEqual(before, self.host.status())
        raw = read(binding)
        self.assertEqual(binding.stat().st_mode & 0o777, 0o600)
        with self.assertRaises(ValueError):
            self.host.handle("android", dict(base("prepare"), run=80, target=NEXT, expected=before))
        with self.assertRaises(ValueError):
            self.prepare(before, LAST)
        self.assertEqual(read(binding), raw)
        write(binding, b"null", 0o600)
        with self.assertRaises(ValueError):
            self.prepare(before)
        self.assertEqual(read(binding), b"null")
        write(binding, raw, 0o600)
        self.assertFalse(self.confirm(self.prepare(before))["pending"])

    def test_unbound_pending_generation_cannot_be_claimed(self):
        self.host.store.prepare(NEXT, lambda *_: None)
        before = self.host.status()
        self.assertTrue(before["pending"])
        with self.assertRaises(ValueError):
            self.prepare(before)
        self.assertEqual(before, self.host.status())

    def test_deploy_stage_lock_and_compare_again(self):
        before = self.host.status()
        msg = deploy_request(before)
        for invalid in (dict(msg, digest="x"), dict(msg, image="other@sha256:" + "e"*64),
                        dict(msg, expected=dict(before, image=NEW)), dict(msg, expected=dict(before, mode="env"))):
            with self.assertRaises(ValueError):
                self.host.handle("backend", invalid)
        def interleave(*_):
            self.assertEqual(self.api.compose.read_bytes(), b"old")
            staged, = self.host.store.private.glob("*/docker-compose.ecs.yml")
            self.assertEqual(staged.read_bytes(), COMPOSE)
            # A complete OTA can proceed during a long pull. The stale
            # deployment must fail after reacquiring the shared host lock.
            self.confirm(self.prepare(before))
        with patch.object(self.api, "pull", side_effect=interleave), self.assertRaises(ValueError):
            self.host.handle("backend", msg)
        self.assertEqual(self.api.starts, 0)
        self.assertEqual(self.api.compose.read_bytes(), b"old")
        self.assertEqual(list(self.host.store.private.glob("*/docker-compose.ecs.yml")), [])
        with patch.object(host, "image_info", side_effect=ValueError), self.assertRaises(ValueError):
            self.host.handle("backend", deploy_request(self.host.status()))
        self.assertEqual(self.api.starts, 0)
        current = self.host.status()
        self.assertEqual(current["version"], NEXT["version"])
        deployed = self.host.handle("backend", deploy_request(current))
        self.assertEqual(deployed["imageId"], NEW.split("@")[1])
        self.assertIn("PG=untouched", self.api.config())
        self.assertEqual(self.api.starts, 1)
        self.assertEqual(record(self.host.previous)["image"], IMAGE)
        self.host.handle("backend", deploy_request(self.host.status()))
        self.assertEqual(self.api.starts, 1)
        with self.assertRaises(ValueError):
            self.host.handle("backend", dict(deploy_request(self.host.status()), run=1))

    def test_deploy_failure_keeps_original_image_and_config(self):
        before = self.host.status()
        old = self.api.config()
        with patch.object(ota, "wait_local", side_effect=RuntimeError), self.assertRaises(RuntimeError):
            self.host.handle("backend", deploy_request(before))
        self.assertEqual(self.api.config(), old)
        self.assertEqual(self.api.image, IMAGE)
        self.assertEqual(self.api.compose.read_bytes(), b"old")
        self.assertEqual(self.api.starts, 2)

    def proof(self, action, target):
        write(self.host.control, encoded(policy(self.api.mode, True)), 0o600)
        proof = dict(expected=self.host.status(), approved=target, published=target, action=action,
                     publicURL="https://api.invalid")
        write(self.host.store.private / "transition.json", encoded(proof), 0o600)

    def test_transition_requires_matching_approval_and_readable_mount(self):
        self.confirm(self.prepare(self.host.status()))
        self.proof("project-env", OLD)
        with self.assertRaises(ValueError):
            self.host.transition("project-env")
        self.proof("project-env", NEXT)
        with patch.object(ota.os, "fchown"):
            result = self.host.transition("project-env")
        self.assertEqual(result["mode"], "env")
        self.assertEqual(self.api.legacy(), fields(NEXT))
        self.proof("activate", NEXT)
        with patch.object(self.api, "check_mount", side_effect=PermissionError), self.assertRaises(PermissionError):
            self.host.transition("activate")
        self.assertEqual(self.api.mode, "env")
        self.assertEqual(self.host.transition("activate")["mode"], "live")
        self.assertEqual(self.host.status()["version"], NEXT["version"])
        before = self.host.status()
        with patch.object(ota, "probe", side_effect=TimeoutError), self.assertRaises(TimeoutError):
            self.host.finish()
        self.assertTrue(self.host.status()["frozen"])
        def external(url, expected):
            self.assertEqual(url, "https://api.invalid")
            self.assertEqual(expected, fields(NEXT))
            with host.locked(self.host.lock, timeout=0):
                pass
        with patch.object(ota, "probe", side_effect=external):
            after = self.host.finish()
        self.assertFalse(after["frozen"])
        self.assertNotEqual(before["epoch"], after["epoch"])
        with self.assertRaises(ValueError):
            self.host.finish()


class DockerChecks(unittest.TestCase):
    def test_candidate_must_read_snapshot_without_environment_and_is_removed(self):
        api = Runtime(temporary(self))
        for candidate in (fields(OLD), fields(NEXT)):
            calls = []

            def command(*args, **kwargs):
                calls.append(args)
                if args[0] == "exec":
                    return json.dumps({"status": "ok"} if args[-1].endswith("/healthz") else candidate)
                return ""

            with patch.object(docker, "docker", side_effect=command):
                if candidate == fields(NEXT):
                    docker.API.check_reader(api, IMAGE, fields(NEXT))
                else:
                    with self.assertRaisesRegex(ValueError, "compatible OTA reader"):
                        docker.API.check_reader(api, IMAGE, fields(NEXT))
            launch = calls[0]
            name = launch[launch.index("--name") + 1]
            self.assertEqual(launch[-1], IMAGE)
            self.assertEqual(launch[launch.index("--network") + 1], "none")
            self.assertIn("--read-only", launch)
            self.assertIn("KIRASTREAM_OTA_MODE=live", launch)
            for field in ("LATEST_APP_VERSION", "RELEASE_URL", "RELEASE_CHANGELOG"):
                self.assertIn("KIRASTREAM_" + field + "=", launch)
            self.assertEqual(sum(arg.endswith(",readonly") for arg in launch), 2)
            self.assertEqual(calls[-1], ("rm", "-f", "-v", name))

    def test_actual_running_image_and_read_only_mount_rules(self):
        api = Runtime(temporary(self))
        mode = "live"
        image_id = IMAGE.split("@")[1]
        labels = {"io.kirastream.ota-format": "1", "io.kirastream.compose-sha256": digest(b"old"),
                  "org.opencontainers.image.revision": OLD["sha"]}
        image = dict(Id=image_id, Config=dict(Labels=labels))
        mounts = [dict(Destination=docker.MOUNT+name, Source=str(api.root/name), RW=False, Type="bind")
                  for name in ("state", "snapshots")]
        item = dict(Id="container", State=dict(Running=True), Config=dict(Image=IMAGE, Env=["KIRASTREAM_OTA_MODE=live"]),
                    Image=image_id, Mounts=mounts)
        def inspect(*args):
            if args[0] == "exec":
                return uid
            return json.dumps([image if args[0] == "image" else item])
        uid = "10001"
        with patch.object(docker, "docker", side_effect=inspect):
            self.assertEqual(docker.API.running(api, mode)["imageId"], image_id)
            for obj, attr, wrong in ((mounts[0], "RW", True), (mounts[0], "Source", "/etc"),
                                     (item, "Mounts", mounts[:1]), (item, "Image", "sha256:" + "0"*64),
                                     (labels, "io.kirastream.ota-format", "0"),
                                     (labels, "io.kirastream.compose-sha256", "stale"),
                                     (item["Config"], "Env", []), (item["State"], "Running", False)):
                with patch.dict(obj, {attr: wrong}), self.assertRaises(ValueError):
                    docker.API.running(api, mode)
            uid = "0"
            with self.assertRaises(ValueError):
                docker.API.running(api, mode)


if __name__ == "__main__":
    unittest.main()
