"""Lost deployment acknowledgements through the real host lock and receipt store."""
import io
import os
from copy import deepcopy
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

import delivery_guard
import ota
import ota_host
import ota_remote
import release
from ota_store import digest, encoded, record, write
from test_ota_host import COMPOSE, IMAGE, NEW, Runtime, deploy_request, policy
from test_ota_store import NEXT, OLD, fields, temporary


class DeploymentRecovery(unittest.TestCase):
    def setUp(self):
        self.root = temporary(self)
        self.api = Runtime(self.root)
        self.host = ota_host.Host(self.api, self.root / "lock")
        self.host.store.initialize(OLD)
        write(self.host.control, encoded(policy()), 0o600)
        self.request = deploy_request(self.host.status())
        self.query = dict(action="verify-deploy", **{k: self.request[k] for k in
                                                    ("run", "attempt", "sha", "image", "digest")})
        self.outputs, self.messages, self.calls, self.probes = {}, [], [], []
        self.health = {"status": "ok"}
        self.version = fields(OLD)
        self.image_id = NEW.split("@")[1]
        for item in (
            patch.object(ota, "wait_local"),
            patch.object(ota, "urlopen", self.probe),
            patch.object(ota_host, "image_info", side_effect=self.inspect),
            patch.object(release, "summary", side_effect=self.messages.append),
            patch.object(release, "output", side_effect=self.outputs.__setitem__),
        ):
            item.start()
            self.addCleanup(item.stop)

    def inspect(self, image, compose, sha):
        self.assertEqual((image, compose, sha), (NEW, digest(COMPOSE), NEXT["sha"]))
        return self.image_id

    def probe(self, url, timeout):
        self.probes.append(url)
        data = {ota.LOCAL + "/healthz": self.health,
                ota.LOCAL + "/api/v1/app/version": self.version}
        return io.BytesIO(encoded(data[url]))

    def disconnect(self, request):
        self.calls.append(request["action"])
        result = self.host.handle("backend", request)
        if request["action"] == "deploy":
            self.probes.clear()
            raise subprocess.TimeoutExpired("ssh", 600)
        return result

    def workspace(self):
        original = Path.cwd()
        self.addCleanup(os.chdir, original)
        os.chdir(self.root)
        Path("deploy").mkdir()
        Path("deploy/docker-compose.ecs.yml").write_bytes(COMPOSE)
        env = patch.dict(os.environ, GITHUB_SHA=NEXT["sha"], GITHUB_RUN_ID="42", GITHUB_RUN_ATTEMPT="1",
                         KIRASTREAM_IMAGE=NEW, RUNNER_TEMP=str(self.root))
        env.start()
        self.addCleanup(env.stop)

    def test_lost_reply_confirms_original_attempt_after_fresh_probes(self):
        self.workspace()
        # The registry manifest and Docker's local image ID are distinct.
        self.image_id = "sha256:" + "7"*64
        running = self.api.running

        def inspect_runtime(*args, **kwargs):
            result = running(*args, **kwargs)
            if result["image"] == NEW:
                result["imageId"] = self.image_id
            return result

        with patch.object(self.api, "running", side_effect=inspect_runtime), \
                patch.object(delivery_guard, "before_write", return_value=True) as gate, \
                patch.object(ota_remote, "send", side_effect=self.disconnect), \
                patch.object(self.api, "pull", wraps=self.api.pull) as pull:
            ota_remote.operate("deploy")
        self.assertEqual(self.calls, ["status", "deploy", "verify-deploy"])
        self.assertEqual((gate.call_count, pull.call_count, self.api.starts), (1, 1, 1))
        self.assertEqual(self.probes, [ota.LOCAL + "/api/v1/app/version", ota.LOCAL + "/healthz"])
        self.assertEqual(self.outputs, dict(verified_digest=NEW.split("@")[1], verified_image_id=self.image_id))
        self.assertIn("回查", self.messages[-1])

    def test_explicit_rejection_or_bad_receipt_is_not_a_transport_failure(self):
        self.host.handle("backend", self.request)
        for failure in (subprocess.CalledProcessError(1, "ssh"), ValueError("bad reply"),
                        dict(self.host.status(), image=IMAGE), FileNotFoundError("ssh")):
            with patch.object(ota_remote, "send", side_effect=[failure]) as send, \
                    self.assertRaises((subprocess.CalledProcessError, ValueError, FileNotFoundError)):
                ota_remote.send_prepared(self.request)
            send.assert_called_once_with(self.request)
        self.assertFalse(self.outputs)

    def test_successful_deploy_requires_full_unchanged_host_and_matching_commit_record(self):
        installed = self.host.handle("backend", self.request)
        confirmation = self.host.handle("backend", self.query)
        partial = {k: installed[k] for k in ("image", "imageId", "compose")}
        for override in ({"epoch": "8"*64}, {"version": NEXT["version"]}, {"state": "8"*64},
                         {"generation": 55}, {"pending": True}, {"frozen": True},
                         {"imageId": "sha256:" + "8"*64}, {"container": "8"*64}, {"mode": "env"}):
            with self.subTest(override=override), patch.object(
                    ota_remote, "send", side_effect=[dict(installed, **override), confirmation]):
                with self.assertRaises(ValueError):
                    ota_remote.send_prepared(self.request)
                self.assertFalse(self.outputs)
        for replies in ([partial], [installed, dict(confirmation, healthy=False)],
                        [installed, dict(confirmation, attempt=99)], [installed, dict(confirmation, receipt="0"*64)]):
            with patch.object(ota_remote, "send", side_effect=replies), self.assertRaises(ValueError):
                ota_remote.send_prepared(self.request)
            self.assertFalse(self.outputs)
        with patch.object(ota_remote, "send", side_effect=[installed, confirmation]) as send:
            ota_remote.send_prepared(self.request)
        self.assertEqual([c.args[0]["action"] for c in send.call_args_list], ["deploy", "verify-deploy"])
        self.assertEqual(self.outputs["verified_image_id"], self.image_id)
        self.assertEqual(self.api.starts, 1)

    def test_environment_mode_recovery_and_idempotent_read(self):
        self.api.mode = "env"
        write(self.host.control, encoded(policy(mode="env")), 0o600)
        request = deploy_request(self.host.status())
        with patch.object(ota_remote, "send", side_effect=self.disconnect):
            ota_remote.send_prepared(request)
        self.assertEqual(self.outputs["verified_image_id"], self.image_id)
        with patch.object(ota_host, "write", side_effect=AssertionError("read-only")), \
                patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            self.host.handle("backend", self.query)
        self.assertEqual(self.api.starts, 1)

    def test_missing_commit_or_unavailable_read_stops_without_resubmitting(self):
        for missing in (True, False):
            def lose(request):
                self.calls.append(request["action"])
                if request["action"] == "deploy" or not missing:
                    raise TimeoutError()
                return self.host.handle("backend", request)

            self.calls.clear()
            with patch.object(ota_remote, "send", side_effect=lose), self.assertRaises((FileNotFoundError, TimeoutError)):
                ota_remote.send_prepared(self.request)
            self.assertEqual(self.calls, ["deploy", "verify-deploy"])
            self.assertFalse(self.outputs)
            self.assertIn("未确认", self.messages[-1])
        self.assertEqual(self.api.starts, 0)

    def test_unchanged_first_deployment_can_retry_only_original_target(self):
        before = self.host.status()
        with patch.object(self.api, "check_reader", side_effect=ValueError("candidate rejected")), \
                self.assertRaisesRegex(ValueError, "candidate rejected"):
            self.host.handle("backend", self.request)
        self.assertFalse(self.host.deployment.exists())
        self.assertEqual(self.host.status(), before)
        self.assertNotIn(b"PG=untouched", self.host.previous.read_bytes())
        original = record(self.host.previous)
        second = dict(self.request, attempt=2)
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            for change in (dict(sha=OLD["sha"]), dict(run=43), dict(image=NEW[:-1]+"a"),
                           dict(compose="eA==", digest=digest(b"x"))):
                with self.subTest(change=list(change)), self.assertRaises(ValueError):
                    self.host.handle("backend", dict(second, **change))
            for key in ("image", "digest", "compose"):
                write(self.host.previous, encoded(dict(original, **{key: "bad"})), 0o600)
                with self.assertRaises(ValueError):
                    self.host.handle("backend", second)
            legacy = {k: original[k] for k in ("image", "digest", "compose")}
            write(self.host.previous, encoded(legacy), 0o600)
            with self.assertRaises(ValueError):
                self.host.handle("backend", second)
            for attempt in (True, 0, 2, 3):
                invalid = dict(original, target=dict(original["target"], attempt=attempt))
                write(self.host.previous, encoded(invalid), 0o600)
                with self.assertRaises(ValueError):
                    self.host.handle("backend", second)
            write(self.host.previous, encoded(original), 0o600)
            with patch.dict(self.health, status="down"), self.assertRaises(ValueError):
                self.host.handle("backend", second)
            with patch.object(self.api, "config", return_value="changed"), self.assertRaises(ValueError):
                self.host.handle("backend", second)
            write(self.host.control, encoded(dict(policy(), epoch="9"*64)), 0o600)
            with self.assertRaises(ValueError):
                self.host.handle("backend", dict(second, expected=self.host.status()))
            write(self.host.control, encoded(policy()), 0o600)
        self.host.handle("backend", second)
        self.assertEqual((self.api.starts, record(self.host.deployment)["attempt"]), (1, 2))

    def test_verified_rollback_may_recreate_only_the_original_container_image(self):
        before = self.host.status()
        with patch.object(ota, "wait_local", side_effect=[ValueError("target unhealthy"), None]), \
                self.assertRaisesRegex(ValueError, "target unhealthy"):
            self.host.handle("backend", self.request)
        restored = self.host.status()
        self.assertNotEqual(before["container"], restored["container"])
        self.assertEqual(dict(before, container=restored["container"]), restored)
        second = dict(self.request, attempt=2, expected=restored)
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            with patch.object(self.api, "starts", 3), self.assertRaises(ValueError):
                self.host.handle("backend", dict(second, expected=self.host.status()))
            different = dict(imageId="sha256:" + "d"*64)
            with patch.object(self.api, "running", return_value=dict(restored, **different)), self.assertRaises(ValueError):
                self.host.handle("backend", dict(second, expected=self.host.status()))
        self.host.handle("backend", second)
        self.assertEqual((self.api.starts, record(self.host.deployment)["attempt"]), (3, 2))

    def test_incomplete_rollback_cannot_authorize_retry(self):
        with patch.object(ota, "wait_local", side_effect=[ValueError(), TimeoutError()]), self.assertRaises(TimeoutError):
            self.host.handle("backend", self.request)
        self.assertEqual(self.host.status()["image"], IMAGE)
        self.assertFalse(self.host.deployment.exists())
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")), \
                self.assertRaises(ValueError):
            self.host.handle("backend", dict(deploy_request(self.host.status()), attempt=2))
        self.assertEqual(self.api.starts, 2)

    def test_rollback_with_different_image_id_cannot_register_a_new_container(self):
        running = self.api.running

        def changed(*args, **kwargs):
            result = running(*args, **kwargs)
            if self.api.starts == 2:
                result["imageId"] = "sha256:" + "7"*64
            return result

        with patch.object(self.api, "running", side_effect=changed), \
                patch.object(ota, "wait_local", side_effect=[TimeoutError(), None]), \
                self.assertRaisesRegex(ValueError, "rollback identity changed"):
            self.host.handle("backend", self.request)
        self.assertEqual(record(self.host.previous)["status"], self.request["expected"])
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")), \
                self.assertRaises(ValueError):
            self.host.handle("backend", dict(deploy_request(self.host.status()), attempt=2))
        self.assertFalse(self.host.deployment.exists())

    def test_first_host_contact_can_follow_a_build_only_attempt(self):
        self.host.handle("backend", dict(self.request, attempt=2))
        self.assertEqual((self.api.starts, record(self.host.deployment)["attempt"]), (1, 2))

    def test_crash_after_install_before_commit_cannot_adopt_a_running_image(self):
        def lost_commit(path, body, *args):
            if path == self.host.deployment:
                raise OSError("interrupted before receipt")
            write(path, body, *args)

        with patch.object(ota_host, "write", side_effect=lost_commit), self.assertRaises(OSError):
            self.host.handle("backend", self.request)
        self.assertEqual(self.host.status()["image"], NEW)
        with self.assertRaises(FileNotFoundError):
            self.host.handle("backend", self.query)
        second = dict(deploy_request(self.host.status()), attempt=2)
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            for image in (NEW, IMAGE):
                with self.assertRaises(ValueError):
                    self.host.handle("backend", dict(second, image=image))
        self.assertFalse(self.host.deployment.exists())
        self.assertEqual(self.api.starts, 1)

    def test_legacy_receipt_has_no_runtime_proof_but_preserves_run_floor(self):
        self.host.handle("backend", self.request)
        legacy = {k: self.request[k] for k in ("run", "attempt", "sha", "image")}
        write(self.host.deployment, encoded(legacy), 0o600)
        with self.assertRaises(ValueError):
            self.host.handle("backend", self.query)
        second = dict(deploy_request(self.host.status()), attempt=2)
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            for run in (42, 41):
                with self.assertRaises(ValueError):
                    self.host.handle("backend", dict(second, run=run))
        self.assertEqual(record(self.host.deployment), legacy)
        self.assertEqual(self.api.starts, 1)

    def test_newer_run_can_deploy_after_legacy_receipt(self):
        previous = dict(run=41, attempt=3, sha=OLD["sha"], image=IMAGE)
        write(self.host.deployment, encoded(previous), 0o600)
        self.host.handle("backend", self.request)
        proof = self.host.handle("backend", self.query)
        self.assertEqual((proof["format"], proof["run"], proof["attempt"]), (1, 42, 1))
        self.assertEqual(self.api.starts, 1)

    def test_container_change_during_health_probe_invalidates_readback(self):
        self.host.handle("backend", self.request)
        original = record(self.host.deployment)

        def restarting(url, timeout):
            if url.endswith("/healthz"):
                self.api.starts += 1
            return self.probe(url, timeout)

        with patch.object(ota, "urlopen", restarting), self.assertRaises(ValueError):
            self.host.handle("backend", self.query)
        self.assertEqual(record(self.host.deployment), original)

    def test_only_exact_backend_operation_can_read_a_completed_deployment(self):
        self.host.handle("backend", self.request)
        with self.assertRaises(ValueError):
            self.host.handle("android", self.query)
        for bad in (dict(sha=OLD["sha"]), dict(attempt=2), dict(attempt=True), dict(run=43),
                    dict(image=IMAGE), dict(digest="0"*64), dict(compose="malformed")):
            with self.subTest(keys=list(bad)), self.assertRaises(ValueError):
                self.host.handle("backend", dict(self.query, **bad))
        original = record(self.host.deployment)
        for bad in (dict(role="android"), dict(format=True), dict(attempt=True), dict(sha=OLD["sha"]),
                    dict(status=dict(original["status"], container="1"*64))):
            write(self.host.deployment, encoded(dict(original, **bad)), 0o600)
            with self.subTest(keys=list(bad)), self.assertRaises(ValueError):
                self.host.handle("backend", self.query)
        self.assertEqual(self.api.starts, 1)

    def test_current_runtime_policy_health_and_full_ota_must_still_match(self):
        self.host.handle("backend", self.request)
        for changed in ({"status": "down"}, *({field: "stale"} for field in self.version)):
            with patch.dict(self.health if "status" in changed else self.version, changed), \
                    self.subTest(keys=list(changed)), self.assertRaises(ValueError):
                self.host.handle("backend", self.query)
        for owner, name, changed in ((self.api, "starts", 2), (self, "image_id", "sha256:" + "1"*64)):
            with patch.object(owner, name, changed), self.assertRaises(ValueError):
                self.host.handle("backend", self.query)
        for change in (dict(frozen=True), dict(epoch="2"*64)):
            write(self.host.control, encoded(dict(policy(), **change)), 0o600)
            with self.assertRaises(ValueError):
                self.host.handle("backend", self.query)
        write(self.host.control, encoded(policy()), 0o600)
        self.host.store.prepare(NEXT, lambda _: None)
        with self.assertRaises(ValueError):
            self.host.handle("backend", self.query)
        self.host.store.confirm(NEXT, lambda _: None)
        self.version = fields(NEXT)
        with self.assertRaises(ValueError):
            self.host.handle("backend", self.query)
        self.assertEqual(self.api.starts, 1)

    def test_mismatched_read_response_cannot_green_a_timed_out_attempt(self):
        self.host.handle("backend", self.request)
        proof = self.host.handle("backend", self.query)
        for key, change in (("role", "android"), ("format", 0), ("run", 43), ("attempt", 2),
                            ("sha", OLD["sha"]), ("healthy", False), ("image", IMAGE),
                            ("status.version", NEXT["version"]), ("status.state", "0"*64),
                            ("status.pending", True), ("status.compose", "0"*64),
                            ("status.imageId", "bad"), ("status.container", ""),
                            ("status.imageId", "sha256:" + "8"*64), ("status.container", "8"*64),
                            ("receipt", "0"*64)):
            item = deepcopy(proof)
            if key.startswith("status."):
                item["status"][key.split(".")[1]] = change
            else:
                item[key] = change
            with self.subTest(key=key), patch.object(ota_remote, "send", side_effect=[TimeoutError(), item]), \
                    self.assertRaises(ValueError):
                ota_remote.send_prepared(self.request)
            self.assertFalse(self.outputs)

    def test_new_attempt_rechecks_same_run_only_without_registry_or_restart(self):
        self.host.handle("backend", self.request)
        committed = record(self.host.deployment)
        second = dict(deploy_request(self.host.status()), attempt=2)
        with patch.object(self.api, "pull", side_effect=AssertionError("unexpected registry call")):
            for wrong in (dict(image=IMAGE), dict(sha=OLD["sha"]), dict(run=1)):
                with self.assertRaises(ValueError):
                    self.host.handle("backend", dict(second, **wrong))
            with patch.dict(self.health, status="down"), self.assertRaises(ValueError):
                self.host.handle("backend", second)
            self.assertEqual(record(self.host.deployment), committed)
            self.probes.clear()
            with patch.object(ota_remote, "send", side_effect=self.disconnect):
                ota_remote.send_prepared(second)
            self.assertEqual(record(self.host.deployment)["attempt"], 2)
            self.assertEqual(self.outputs["verified_image_id"], self.image_id)
            with self.assertRaises(ValueError):
                self.host.handle("backend", self.query)
            self.host.handle("backend", dict(self.query, attempt=2))
        self.assertEqual(self.api.starts, 1)


if __name__ == "__main__":
    unittest.main()
