"""Exercise the protected producer/consumer protocol without any real credentials or writes."""
from contextlib import nullcontext
from copy import deepcopy
from datetime import datetime, timezone
import hashlib
import subprocess
import sys
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import delivery as d
import delivery_current as current
import delivery_guard as guard
import delivery_origin as origin
import delivery_permit as p
import delivery_queue as q
import delivery_submit as submit
import delivery_image
import ota_deploy
import ota_remote
from test_delivery_draft import drafts
import release
from test_delivery_queue import History, A, ANCHOR, B, C, POLICY, TAG, APK, IMAGE, CONTAINER, record, job

NOW = 1700000000
LIVE = dict(image=ota_deploy.REPO + "@" + IMAGE, imageId=CONTAINER)


def ts(offset):
    return datetime.fromtimestamp(NOW + offset, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class Runtime(History):
    repo = release.REPO

    def request(self, path):
        if path == "branches/main":
            return {"protected": True}
        if path == "actions/runs/" + str(self.current["id"]):
            return self.current
        return super().request(path)


class ProductionTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = dict(GITHUB_REPOSITORY=release.REPO, GITHUB_REF="refs/heads/main", GITHUB_SHA=A,
                        GITHUB_EVENT_NAME="push", GITHUB_RUN_ID="1", GITHUB_RUN_ATTEMPT="1",
                        DELIVERY_MODE="merge", DELIVERY_SIGNERS="fixture", DELIVERY_QUEUE_MODE="isolate",
                        DELIVERY_QUEUE_ANCHOR=ANCHOR, DELIVERY_CONTENT=APK, RUNNER_TEMP=tmp.name)
        self.meta = dict(sha=A, tag=TAG, version="1.5.12", code=162, previous="v1.5.11",
                         text="发布修复", changes=["发布修复"], sha256=APK)
        name = release.asset_name(TAG)
        self.public = dict(tag_name=TAG, name=TAG, draft=False, prerelease=False, id=42,
                           target_commitish=A, body="- 发布修复",
                           upload_url=f"https://uploads.github.com/repos/{release.REPO}/releases/42/assets" +
                           "{?name,label}", assets=[dict(name=f, id=i+1, size=101, state="uploaded",
                            digest="sha256:" + APK) for i, f in enumerate((name, name + ".sha256", "release.json"))])
        self.checkout = A
        self.time = NOW
        self.chain = [A, B]
        self.rows = {B: record(B, A, separate=True)}
        for ctx in (
            patch.dict(os.environ, self.env, clear=True), patch.object(release, "PLAN", self.root/"release.json"),
            patch.object(origin, "read_main", return_value=nullcontext()),
            patch.object(origin, "client", side_effect=lambda: self.api),
            patch.object(q, "first_parent", side_effect=lambda *_: self.chain),
            patch.object(q, "_record", side_effect=lambda _, sha, __: deepcopy(self.rows[sha])),
            patch.object(d, "git", side_effect=lambda *args: self.checkout),
            patch.object(p.time, "time", side_effect=lambda: self.time),
            patch.object(p.time, "sleep", side_effect=lambda n: setattr(self, "time", self.time + n)),
            patch.object(release, "metadata", return_value=self.meta),
            patch.object(release, "api", return_value=self.public),
            patch.object(release, "latest", side_effect=lambda: "v1.5.11" if self.stage in ("draft", "public") else TAG), patch.object(d, "preview")
        ):
            ctx.start()
            self.addCleanup(ctx.stop)
        release.PLAN.write_text(json.dumps(self.meta))
        for entry, raw in zip(self.public["assets"][1:], [
                f"{APK}  {name}\n".encode(), release.PLAN.read_bytes()]):
            entry.update(size=len(raw), digest="sha256:" + hashlib.sha256(raw).hexdigest())

    def grant(self, stage):
        self.time = NOW
        self.stage = stage
        android = p.lane_for(stage) == "android"
        self.target = TAG if android else IMAGE
        self.api = Runtime(B)
        self.rows[A] = record(A, ANCHOR, ecs=True, android=android)
        ci, ci_jobs = self.api.add(A, result=None if android else "success", android=android)
        ecs, ecs_jobs = self.api.add(A, q.ECS, result="success" if android else None)
        self.api.current, self.jobs = (ci, ci_jobs) if android else (ecs, ecs_jobs)
        os.environ.update(GITHUB_RUN_ID=str(self.api.current["id"]), DELIVERY_CONTENT=APK if android else IMAGE[7:])
        if android:
            self.jobs[-1] = dict(self.jobs[-1], conclusion="success", status="completed")
        else:
            self.jobs.pop()
        source = ("publish / " if android else "") + p.STAGES[stage][0] + " / authorize"
        self.control = self.new(source, -8)
        with patch.object(q, "live_policy", return_value=POLICY):
            permit = p.issue(stage, self.target)
        self.proof = p.decode(permit)
        os.environ["DELIVERY_GRANT"] = permit
        self.control.update(status="completed", conclusion="success", completed_at=ts(2),
                            steps=[dict(name="Issue single-stage permit", status="completed", conclusion="success")])
        self.time = NOW + 8
        op = current.REQUESTS[stage][0][0]
        writer, observer, _ = current.names(self.proof, op)
        self.dest = self.new(writer, 4)
        self.watch = self.new(observer, 3)
        self.activate(op)

    def new(self, name, start):
        run = self.api.current
        entry = dict(job(name, None), head_sha=A, run_id=run["id"], run_attempt=run["run_attempt"],
                     started_at=ts(start), id=500 + len(self.jobs))
        self.jobs.append(entry)
        return entry

    def activate(self, op):
        self.request = op
        name = dict(current.REQUESTS[self.stage])[op]
        self.dest["steps"] = [dict(name=name, number=2, status="in_progress", conclusion=None, started_at=ts(5)),
                              dict(name="Ready for " + name, number=1, status="completed",
                                   conclusion="success", completed_at=ts(5))]
        self.watch["steps"] = [dict(name="Authorize " + op, status="in_progress", conclusion=None,
                                    started_at=ts(4))]

    def allow(self):
        with patch.object(q, "live_policy", return_value=POLICY) as check:
            current.verify_boundary(self.api, self.proof, self.request, observer=True)
            check.assert_called_once()
        self.watch["steps"][0].update(status="completed", conclusion="success", completed_at=ts(7))

    def write(self):
        ready = p.prepare(q.Policy.read(), self.stage, self.target, request=self.request, installed=LIVE)
        # The isolated observer must re-evaluate mutable inputs after preparation.
        with patch.object(q, "live_policy", return_value=POLICY):
            p.revalidate(self.api, ready)
        p.finish(ready, self.request)

    def test_all_real_stages_observer_revocation_and_consumption(self):
        requests = []
        for stage in p.STAGES:
            with self.subTest(stage=stage):
                self.grant(stage)
                for op, _ in current.REQUESTS[stage]:
                    self.activate(op)
                    with patch.object(q, "live_policy", side_effect=ValueError("revoked")), \
                            self.assertRaises(ValueError):
                        current.verify_boundary(self.api, self.proof, op, observer=True)
                    with patch.dict(self.watch["steps"][0], status="completed", conclusion="failure",
                                    completed_at=ts(6)), self.assertRaises(ValueError):
                        self.write()
                    self.allow()
                    self.write()
                    requests.append((stage, op))
                    with self.assertRaises(FileExistsError):
                        self.write()
        self.assertEqual(len(requests), 10)
        self.assertEqual(len(list(self.root.glob("consumed-*"))), 10)

    def test_reject_wait_missing_identity_review_change_and_expiration(self):
        self.grant("ota-confirm")
        self.allow()
        for rule in ["required_reviewers", "wait_timer", "custom"]:
            self.api.protection = [{"type": rule}]
            with self.assertRaises(ValueError):
                self.write()
        self.api.protection = [{"type": "branch_policy"}]
        self.api.approvals = [dict(state="approved", user=dict(id=2), environments=[dict(id=3)])]
        with self.assertRaises(ValueError):
            self.write()
        self.api.approvals = []
        self.api.pending = [dict(environment="android-production")]
        with self.assertRaises(ValueError):
            self.write()
        self.api.pending = []
        for obj, key, val in [
            (self.dest, "started_at", ts(31)), (self.control, "completed_at", None),
            (self.control, "id", 778), (self.control, "run_attempt", 2), (self.control, "head_sha", B),
            (self.watch["steps"][0], "completed_at", ts(3)),
            (os.environ, "GITHUB_RUN_ATTEMPT", "3"), (os.environ, "DELIVERY_APP_KEY", "not-allowed"),
            (os.environ, "DELIVERY_CONTENT", "0"*64), (os.environ, "DELIVERY_STOPPED", A),
            (os.environ, "DELIVERY_SIGNERS", "rotation"), (os.environ, "DELIVERY_MODE", "observe"),
            (os.environ, "GITHUB_REF", "refs/tags/v1.5.12"), (os.environ, "GITHUB_EVENT_NAME", "workflow_dispatch"),
        ]:
            with patch.dict(obj, {key: val}), self.subTest(key=key), self.assertRaises((ValueError, KeyError)):
                self.write()
        self.time += 25
        with self.assertRaises(ValueError):
            self.write()
        self.time += 125
        with self.assertRaises(ValueError):
            self.write()
        self.assertFalse(list(self.root.glob("consumed-*")))

    def test_mixed_depends_on_current_exact_deployment(self):
        self.grant("ota-prepare")
        self.allow()
        self.assertEqual(self.proof["deployment"], [2, 1, IMAGE, CONTAINER])
        for changes in ({"imageId": IMAGE}, {"image": ota_deploy.REPO + "@" + CONTAINER}):
            with patch.dict(LIVE, changes), self.assertRaises(ValueError):
                self.write()
        with patch.object(release, "latest", return_value="android-v1.5.13"), self.assertRaises(ValueError):
            self.write()
        self.api.add(A, q.ECS, attempt=2)
        with self.assertRaises(ValueError):
            self.write()
        self.assertFalse(list(self.root.glob("consumed-*")))

    def test_main_move_checkout_mismatch_unrelated_attempt_manual_race_and_stop(self):
        self.grant("ecs-deploy")
        self.allow()
        for changes in ({"DELIVERY_QUEUE_MODE": "drain"}, {"DELIVERY_MODE": "observe"},
                        {"GITHUB_REPOSITORY": "other/repo"}, {"GITHUB_SHA": C},
                        {"DELIVERY_STOPPED": A, "DELIVERY_REPLACEMENT": A + ":" + C}):
            with patch.dict(os.environ, changes), self.assertRaises(ValueError):
                self.write()
        with self.assertRaises(ValueError):
            guard.before_write("ecs-push", IMAGE)
        with self.assertRaises(ValueError):
            guard.before_write("ecs-deploy", CONTAINER)
        self.checkout = C
        with self.assertRaises(ValueError):
            self.write()
        self.checkout = A
        self.api.main = C
        with self.assertRaises(ValueError):
            self.write()
        self.api.main = B
        self.rows[B].separate = False
        with self.assertRaises(ValueError):
            self.write()
        self.rows[B].separate = True
        self.api.manual = [dict(id=449, event="workflow_dispatch", repository=dict(full_name=self.api.repo),
                                workflow_id=13, path=".github/workflows/release-android.yml")]
        with self.assertRaises(ValueError):
            self.write()
        self.api.manual.clear()
        self.write()

    def test_reverse_dispatch_checks_unsettled_auto_before_scheduling_and_on_write(self):
        self.grant("ecs-deploy")
        self.checkout = B
        self.api.add(B)
        manual = dict(self.api.current, id=18, head_sha=B, event="workflow_dispatch")
        self.api.current = manual
        os.environ.update(GITHUB_SHA=B, GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_RUN_ID="18",
                          DELIVERY_MANUAL_ECS=B)
        with patch.object(release, "guard"):
            for scheduling in (True, False):
                with self.assertRaises(ValueError):
                    origin.verify(self.api, POLICY, "ecs", scheduling=scheduling)
            self.api.add(A, q.ECS)
            self.assertEqual(origin.verify(self.api, POLICY, "ecs", scheduling=True), (B, None))
            self.api.add(A, q.ECS, result=None)
            with self.assertRaises(ValueError):
                origin.verify(self.api, POLICY, "ecs")

    def test_scheduling_binds_live_workflow_and_latest_same_sha_run(self):
        self.grant("ecs-push")
        self.assertEqual(origin.verify(self.api, POLICY, "ecs", scheduling=True)[1].sha, A)
        with patch.dict(self.api.current, workflow_id=77), self.assertRaises(ValueError):
            origin.verify(self.api, POLICY, "ecs", scheduling=True)
        self.api.add(A, q.ECS, result=None)
        with self.assertRaises(ValueError):
            origin.verify(self.api, POLICY, "ecs", scheduling=True)

    def test_verified_noop_cannot_carry_a_previous_attempt_into_deploy(self):
        self.workspace()
        self.grant("ecs-push")
        with patch.dict(os.environ, READY_KEY="verified", GITHUB_RUN_ATTEMPT="2"), self.assertRaises(ValueError):
            submit.submit("ecs-push")
        self.assertNotIn("digest", self.outputs)
        with patch.dict(os.environ, READY_KEY="verified"):
            submit.submit("ecs-push")
        self.assertEqual(self.outputs["digest"], IMAGE)

    def test_core_waits_for_ci_visibility_but_never_retries_malformed_identity(self):
        api = History()
        def arrive(seconds):
            self.assertEqual(seconds, 10)
            api.add(A)
        with patch.object(guard.time, "sleep", side_effect=arrive) as pause:
            guard.wait_for_preflight(api, A, attempts=2)
            pause.assert_called_once()
            _, jobs = api.add(A, attempt=2)
            jobs[0]["run_attempt"] = 1
            with self.assertRaises(ValueError):
                guard.wait_for_preflight(api, A, attempts=2)
            pause.assert_called_once()

    def test_unrelated_skip_preflight_does_not_depend_on_failed_a_permit(self):
        self.grant("ota-prepare")
        self.control.update(conclusion="failure")
        self.api.current, _ = self.api.add(B, result=None)
        self.checkout = B
        os.environ.update(GITHUB_SHA=B, GITHUB_RUN_ID=str(self.api.current["id"]))
        with patch.object(release, "output") as output, patch.object(d, "git", side_effect=lambda *a:
                d.PREFIX + "signed" if a[0] == "show" else self.checkout):
            guard.schedule("android")
            self.assertEqual([c.args for c in output.call_args_list], [("isolated", "true")])

    def test_manual_preview_refuses_signed_tip_even_with_correct_sha(self):
        self.grant("ota-recover")
        self.api.current = dict(self.api.current, id=18, event="workflow_dispatch",
                                workflow_id=13, path=".github/workflows/release-android.yml")
        os.environ.update(GITHUB_RUN_ID="18", GITHUB_EVENT_NAME="workflow_dispatch")
        with patch.object(release, "guard"), patch("android_preview.preflight"), self.assertRaises(ValueError):
            origin.verify(self.api, POLICY, "android", scheduling=True)


    def workspace(self):
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(self.root)
        Path("deploy").mkdir()
        Path("deploy/docker-compose.ecs.yml").write_text("services: {}")
        self.outputs = {}
        outputs = patch.object(release, "output", side_effect=self.outputs.__setitem__)
        outputs.start()
        self.addCleanup(outputs.stop)

    def commit(self, operation):
        os.environ["READY_KEY"] = self.outputs.pop("ready_key")
        submit.submit(operation)

    def test_draft_and_public_submit_only_after_observer_sees_preparation(self):
        self.workspace()
        source = Path("release.apk")
        source.write_bytes(b"verified apk")
        real = guard.before_write
        with drafts() as (cli, check, pages, _), patch.object(release, "check_apk"), \
                patch(__name__ + ".APK", hashlib.sha256(source.read_bytes()).hexdigest()):
            check.side_effect = real
            self.grant("draft")
            files = release.signed_candidate(self.meta, Path("."), "", source)
            for count, (op, _) in enumerate(current.REQUESTS["draft"]):
                self.activate(op)
                release.write_draft(self.meta, files, part=op)
                self.assertEqual(len(pages) + cli.uploads.call_count, count)
                self.allow()
                self.commit(op)
                self.assertEqual(len(pages) + cli.uploads.call_count, count+1)
            self.assertEqual(cli.uploads.call_count, 3)
            release.write_draft(self.meta, files, part="apk")
            self.assertEqual(self.outputs["ready_key"], "verified")
            self.commit("apk")
            self.assertEqual(cli.uploads.call_count, 3)
            self.grant("public")
            release.public(self.meta, Path("."), "")
            self.assertFalse(any("PATCH" in x.args for x in cli.call_args_list))
            self.allow()
            self.commit("public")
            self.assertEqual(sum("PATCH" in x.args for x in cli.call_args_list), 1)
            self.assertFalse(list(self.root.glob("delivery-ready-*")))

    def test_ota_handoff_and_exact_request_identity(self):
        self.workspace()
        state = dict(LIVE, frozen=False, mode="live", epoch="abc", generation=6,
                     version="1.5.11", pending=False)
        changes = []

        def host(request):
            if request["action"] == "status":
                return deepcopy(state)
            changes.append(request["action"])
            self.assertEqual(request["expected"], state)
            state.update(version=self.meta["version"], pending=request["action"] == "prepare")
            if state["pending"]:
                state["generation"] += 1
                return dict(state, receipt=ota_remote.receipt(request, state))
            return dict(state)

        with patch.object(ota_remote, "send", side_effect=host), patch.object(release, "verify_public_record"), \
                patch.object(release, "verify_ota"), patch.object(release, "summary"):
            self.grant("ota-prepare")
            ota_remote.operate("prepare")
            self.assertEqual(changes, [])
            self.allow()
            self.commit("ota-prepare")
            self.assertEqual(changes, ["prepare"])
            os.environ.update(OTA_RECEIPT=self.outputs["receipt"], API_URL="https://example.invalid")
            self.grant("ota-confirm")
            ota_remote.operate("confirm")
            self.allow()
            self.commit("ota-confirm")
            self.assertEqual(changes, ["prepare", "confirm"])
            self.assertEqual(self.outputs["verified_tag"], TAG)
            self.assertFalse(state["pending"])

    def test_deploy_and_push_submit_only_after_read_only_steps(self):
        self.workspace()
        self.grant("ecs-push")
        Path("image.tar").write_bytes(b"staged")
        with patch.object(delivery_image, "candidate", return_value=("oci-archive:image.tar", IMAGE[7:])), \
                patch.object(delivery_image, "skopeo", return_value=json.dumps(
                    {"Repository": delivery_image.REPOSITORY, "Tags": []})) as registry, \
                patch.object(delivery_image, "manifest", return_value=IMAGE[7:]):
            delivery_image.publish()
            self.assertEqual([c.args[0] for c in registry.call_args_list], ["list-tags"])
            self.allow()
            self.commit("ecs-push")
            self.assertEqual([c.args[0] for c in registry.call_args_list], ["list-tags", "copy"])
            self.assertEqual(self.outputs["digest"], IMAGE)
        self.grant("ecs-deploy")
        os.environ.update(KIRASTREAM_IMAGE=LIVE["image"])
        state = dict(LIVE, frozen=False, pending=False, generation=1, mode="live",
                     version="1.5.11", epoch="a"*64, state="b"*64, container="c"*64,
                     compose=ota_remote.digest(Path("deploy/docker-compose.ecs.yml").read_bytes()))

        def host(payload):
            if payload["action"] == "verify-deploy":
                proof = ota_remote.deployment_record(payload, state)
                return dict(proof, healthy=True, receipt=ota_remote.digest(ota_remote.encoded(proof)))
            return state

        with patch.object(ota_remote, "send", side_effect=host) as send, patch.object(release, "summary"):
            ota_remote.operate("deploy")
            self.assertEqual([c.args[0]["action"] for c in send.call_args_list], ["status"])
            self.allow()
            self.commit("ecs-deploy")
            self.assertEqual([c.args[0]["action"] for c in send.call_args_list], ["status", "deploy", "verify-deploy"])
            self.assertEqual(self.outputs["verified_image_id"], CONTAINER)

    def test_handoff_does_not_expose_secrets_or_accept_replacement_and_replay(self):
        self.workspace()
        self.grant("ecs-push")
        self.allow()
        file = Path("image.tar")
        os.environ["GH_TOKEN"] = "unique_private_fixture"
        os.environ["DELIVERY_STAGE_KEY"] = "non_exported_transfer_key"
        for case in ("file", "contents", "mode", "operation", "wrong-permit", "revocation", "replay"):
            file.write_bytes(b"staged")
            with self.subTest(case=case), patch.object(delivery_image, "push_prepared") as write:
                self.assertFalse(guard.before_write("ecs-push", IMAGE, payload=dict(content=IMAGE[7:])))
                ready = self.outputs["ready_key"]
                path = Path("delivery-ready-" + ready)
                self.assertEqual(path.stat().st_mode & 0o777, 0o600)
                for secret in ("GH_TOKEN", "DELIVERY_STAGE_KEY", "DELIVERY_GRANT"):
                    self.assertNotIn(os.environ[secret], path.read_text())
                if case == "file":
                    file.write_bytes(b"other")
                elif case == "contents":
                    path.write_bytes(b"{}")
                elif case == "mode":
                    path.chmod(0o644)
                elif case == "replay":
                    self.commit("ecs-push")
                    write.assert_called_once_with(IMAGE[7:])
                    with self.assertRaises(FileNotFoundError):
                        submit.submit("ecs-push")
                    continue
                changes = {"wrong-permit": {"DELIVERY_GRANT": d.encode(dict(self.proof, source=1000))},
                           "revocation": {"DELIVERY_STOPPED": A}}.get(case, {})
                with patch.dict(os.environ, changes), self.assertRaises(ValueError):
                    self.commit("ecs-deploy" if case == "operation" else "ecs-push")
                write.assert_not_called()
                path.unlink(missing_ok=True)

    def test_slow_preparation_revocation_and_failed_writer_are_distinct(self):
        self.grant("draft")
        action, ready = self.dest["steps"]
        ready.update(status="in_progress", conclusion=None)
        action.update(status="queued")
        self.time += 35

        def finish_at_boundary(_):
            self.time += 2
            ready.update(status="completed", conclusion="success", completed_at=ts(44))
            action.update(status="in_progress", started_at=ts(45))

        with patch.object(p.time, "sleep", side_effect=finish_at_boundary), \
                patch.object(q, "live_policy", side_effect=ValueError("revoked after preparation")) as live, \
                self.assertRaisesRegex(ValueError, "revoked after preparation"):
            current.verify_boundary(self.api, self.proof, "create", observer=True)
        live.assert_called_once()
        self.assertEqual(self.time, NOW+45)
        for bad in ({"conclusion": "failure"}, {"number": 3}, {"completed_at": ts(46)}):
            with patch.dict(ready, bad), patch.object(q, "live_policy") as live, self.assertRaises(ValueError):
                current.verify_boundary(self.api, self.proof, "create", observer=True)
            live.assert_not_called()
        self.api.pending = [{"environment": "delivery-control"}]
        with patch.object(q, "live_policy") as live, self.assertRaises(ValueError):
            current.verify_boundary(self.api, self.proof, "create", observer=True)
        live.assert_not_called()
        self.api.pending = []
        self.dest.update(status="completed", conclusion="failure")
        with patch.object(q, "live_policy") as live:
            current.verify_boundary(self.api, self.proof, "apk", observer=True)
            live.assert_not_called()
        with self.assertRaises(ValueError):
            current.verify_boundary(self.api, self.proof, "apk")
        self.assertFalse(list(self.root.glob("consumed-*")))

    def test_unsigned_manual_preview_checks_prior_writes_and_ref(self):
        self.grant("public")
        self.checkout = B
        self.api.current = dict(self.api.current, id=18, head_sha=B, event="workflow_dispatch",
                                workflow_id=13, path=".github/workflows/release-android.yml@refs/heads/main")
        os.environ.update(GITHUB_RUN_ID="18", GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_SHA=B)

        def git(*args):
            if "%P" in args[-2]:
                return A + " " + C
            if args[0] == "show":
                return "feat(ui): ordinary change"
            return B

        with patch.object(d, "git", side_effect=git), patch.object(d, "paths", return_value=["apps/ios/test"]), \
                patch.object(release, "guard"), patch("android_preview.preflight"), \
                patch.object(q, "first_parent", side_effect=lambda *_: [A, B]):
            with self.assertRaises(ValueError):
                origin.verify(self.api, POLICY, "android", scheduling=True)
            self.api.add(A, android=True)
            self.assertEqual(origin.verify(self.api, POLICY, "android", scheduling=True), (B, None))
            with patch.dict(self.api.current, workflow_id=11), self.assertRaises(ValueError):
                origin.verify(self.api, POLICY, "android", scheduling=True)
            with patch.dict(self.api.current, path=".github/workflows/release-android.yml@other"), \
                    self.assertRaises(ValueError):
                origin.verify(self.api, POLICY, "android", scheduling=True)

    def test_cli_never_consumes_existing_release_plan(self):
        self.workspace()
        for linked in (False, True):
            if linked:
                release.PLAN.unlink()
                release.PLAN.symlink_to("missing-plan")
            cli = subprocess.run([sys.executable, "-B", release.__file__, "plan"],
                                 capture_output=True, text=True)
            self.assertNotEqual(cli.returncode, 0)
            self.assertIn("refuse existing release plan", cli.stderr)


    def test_recheck_observes_mutations_after_ready_without_fresh_authority(self):
        self.workspace()
        current_host = dict(LIVE, frozen=False)
        for case in ("ecs", "published", "intent", "manual", "successor", "approval", "asset", "protection",
                     "code", "notes", "extras", "body", "replaced"):
            self.rows[B].separate = True
            self.grant("ota-prepare")
            with self.subTest(case=case), patch.object(release, "verify_public_record"), \
                    patch.object(ota_remote, "send", return_value=current_host) as send:
                ota_remote.operate("prepare")
                if case == "ecs":
                    self.api.add(A, q.ECS, result=None, attempt=2)
                if case == "intent":
                    self.rows[A].data["policy"] = "skip"
                if case == "manual":
                    self.api.manual.append(dict(id=144, head_sha=B, event="workflow_dispatch",
                                                repository=dict(full_name=release.REPO),
                                                path=".github/workflows/deploy-backend.yml@main"))
                if case == "successor":
                    self.rows[B].separate = False
                if case == "approval":
                    self.api.approvals = [dict(state="approved", user=dict(id=33), environments=[dict(id=3)])]
                if case == "protection":
                    self.api.protection = [dict(type="wait_timer")]
                change = {"asset": dict(sha256="0"*64), "code": dict(code=163),
                          "notes": dict(changes=["已改"], text="已改"), "extras": dict(unknown=True)}.get(case, {})
                public = deepcopy(self.public)
                if case == "body":
                    public["body"] = "incorrect"
                if case == "replaced":
                    public["assets"][-1]["id"] = 202
                with patch.object(release, "latest", return_value="android-v1.5.13" if case == "published" else TAG), \
                        patch.object(release, "api", return_value=public), \
                        patch.object(release, "metadata", return_value=dict(self.meta, **change)), \
                        patch.object(q, "live_policy", return_value=POLICY), self.assertRaises(ValueError):
                    current.verify_boundary(self.api, self.proof, "apply", observer=True)
                self.watch["steps"][0].update(status="completed", conclusion="failure", completed_at=ts(7))
                with self.assertRaises(ValueError):
                    self.commit("ota-prepare")
                self.assertEqual([c.args[0]["action"] for c in send.call_args_list], ["status"])
                self.assertFalse(list(self.root.glob("consumed-*")))

    def test_job_time_has_real_zone_and_preserves_subseconds(self):
        self.assertEqual(p.stamp("2020-01-20T09:42:40.500-08:00"), p.stamp("2020-01-20T17:42:40+00:00") + .5)
        self.assertEqual(p.stamp(ts(2)), NOW+2)
        for malformed in ("2020-01-20T09:42:40", "2020-01-20", "", None):
            with self.assertRaises(ValueError):
                p.stamp(malformed)
