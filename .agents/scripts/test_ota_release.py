"""Android authorization, publication and two-sided probe regressions."""
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest
from unittest.mock import Mock, patch

import android_preview
import delivery
import delivery_guard
import ota_actions as actions
import ota
import ota_host
import ota_deploy
import ota_remote
import release
from test_delivery_draft import drafts
from ota_store import encoded, write
from test_ota_host import Runtime, policy
from test_ota_store import OLD, NEXT, LAST, fields, temporary


IMAGE = "sha256:" + "b"*64
CONTAINER = "sha256:" + "c"*64


def deployment(sha, result):
    repo = dict(full_name=release.REPO)
    run = dict(id=84, run_attempt=2, head_sha=sha, head_branch="main", repository=repo, head_repository=repo,
               event="push", status="completed" if result else "waiting", conclusion=result,
               path=".github/workflows/" + actions.ECS, workflow_id=42)
    done = dict(status="completed", conclusion="success")
    jobs = [dict(id=i, name=name, run_id=84, run_attempt=2, head_sha=sha, **done,
                 steps=[dict(name=step, **done)] if step else [])
            for i, (name, step) in enumerate((
                ("preflight", None), (actions.BUILD, "Deploy and verify API image"),
                (f"API verified {IMAGE} {CONTAINER}", "Verify deployed image")), 1)]
    route = "actions/workflows/" + actions.ECS
    pages = {route: dict(id=42, path=run["path"]),
             f"{route}/runs?event=push&head_sha={sha}&per_page=100&page=1": dict(total_count=1, workflow_runs=[run]),
             "actions/runs/84/attempts/2/jobs?per_page=100&page=1": dict(total_count=len(jobs), jobs=jobs)}
    api = Mock(repo=release.REPO)
    api.request.side_effect = pages.__getitem__
    return api, run, jobs


def response(data, healthy=True):
    def get(url, timeout):
        body = {"status": "ok" if healthy else "down"} if url.endswith("/healthz") else data
        return io.BytesIO(body if isinstance(body, bytes) else encoded(body))
    return get


class ProbeTests(unittest.TestCase):
    def test_mixed_release_requires_exact_deployment_and_attempt(self):
        sha = NEXT["sha"]
        for case in ("waiting", "failure", "wrong-sha", "wrong-attempt", "missing-proof", "success"):
            with self.subTest(case=case):
                result = None if case == "waiting" else "failure" if case == "failure" else "success"
                api, run, jobs = deployment(sha, result)
                if case == "wrong-sha":
                    run["head_sha"] = OLD["sha"]
                elif case == "wrong-attempt":
                    jobs[-1]["run_attempt"] = 1
                elif case == "missing-proof":
                    jobs[-1]["steps"] = []
                if case == "success":
                    self.assertEqual(delivery_guard.wait_for_ecs(api, sha, attempts=1), (IMAGE, CONTAINER))
                else:
                    with self.assertRaises(ValueError):
                        delivery_guard.wait_for_ecs(api, sha, attempts=1)

    def test_wait_for_same_sha_only_when_deployment_list_is_complete(self):
        sha = NEXT["sha"]
        api, _, _ = deployment(sha, "success")
        reply = api.request.side_effect
        empty = dict(total_count=0, workflow_runs=[])
        with patch.object(delivery_guard.time, "sleep") as pause:
            api.request.side_effect = lambda url: empty if api.request.call_count == 1 else reply(url)
            self.assertEqual(delivery_guard.wait_for_ecs(api, sha, attempts=2), (IMAGE, CONTAINER))
            pause.assert_called_once_with(10)
            for count in (0, 1):
                pause.reset_mock()
                api.request.reset_mock()
                api.request.side_effect = None
                api.request.return_value = dict(total_count=count, workflow_runs=[])
                with self.assertRaises(ValueError):
                    delivery_guard.wait_for_ecs(api, sha, attempts=2)
                self.assertEqual(api.request.call_count, 1 if count else 2)
                self.assertEqual(pause.call_count, 0 if count else 1)

    def test_publication_warning_covers_resume_verification_and_lost_reply(self):
        path = Path(__file__).resolve().parents[2] / ".github/workflows/release-android.yml"
        workflow = path.read_text()
        section = workflow.split("      - name: Report unconfirmed OTA\n")[1].split("      - name:", 1)[0]
        self.assertIn("id: published", workflow.split("      - name: Verify signed build")[1].split("      - name:", 1)[0])
        self.assertIn("if: failure() && steps.confirmed.outcome != 'success'\n", section)
        mapping = dict(RESUME="plan.outputs.resume", PUBLISHED="published.outcome",
                       ATTEMPTED="published.outputs.publication_attempted", VERIFIED="verified.outcome",
                       VERSION="plan.outputs.version", PREPARED="ota.outcome")
        for name, source in mapping.items():
            self.assertIn(name + ": " + chr(36) + "{{ steps." + source + " }}", section)
        script = textwrap.dedent(section.split("        run: |\n")[1])
        for values, expected in (
                (dict(PUBLISHED="success", VERIFIED="failure"), "公开附件"),
                (dict(RESUME="true", VERIFIED="skipped"), "公开附件"),
                (dict(ATTEMPTED="true", PUBLISHED="failure"), "公开结果未知"),
                (dict(PUBLISHED="failure"), None),
                (dict(RESUME="false", PUBLISHED="skipped"), None),
                (dict(VERIFIED="success", PREPARED="failure"), "准备"),
                (dict(VERIFIED="success", PREPARED="success"), "确认")):
            with self.subTest(values=values), tempfile.TemporaryDirectory() as tmp:
                result = Path(tmp, "summary")
                result.touch()
                env = dict.fromkeys(mapping, "")
                env.update(values, VERSION="1.8.9", GITHUB_STEP_SUMMARY=str(result))
                subprocess.run(["bash", "-euc", script], env=env, check=True)
                out = result.read_text()
                if expected:
                    for needle in ("1.8.9", expected, "原任务", "勿重发"):
                        self.assertIn(needle, out)
                    if expected == "公开结果未知":
                        self.assertNotIn("已公开", out)
                else:
                    self.assertEqual(out, "")

    def test_publication_attempt_is_recorded_before_request_even_if_reply_is_lost(self):
        events = []
        def invoke(*args):
            events.append(args[:4])
            raise subprocess.TimeoutExpired("gh", 5)

        payload = dict(data=dict(changes=["修复"], sha=NEXT["sha"]), release_id=77)
        with patch.object(release, "run", side_effect=invoke), patch.object(
                release, "output", side_effect=lambda *args: events.append(args)):
            with self.assertRaises(subprocess.TimeoutExpired):
                release.send_operation("public", "apply", NEXT["tag"], payload)
        self.assertEqual(events, [("publication_attempted", "true"), ("gh", "api", "--method", "PATCH")])

    def test_deployment_pages_are_complete_unique_and_stable(self):
        first = [dict(id=i) for i in range(1, 101)]
        for last, total in (([], 101), ([dict(id=1)], 101), ([dict(id=101)], 102), ([dict(id=101)], 101)):
            api = Mock()
            api.request.side_effect = [dict(total_count=101, jobs=first), dict(total_count=total, jobs=last)]
            if last == [dict(id=101)] and total == 101:
                self.assertEqual(actions.records(api, "jobs", "jobs"), first + last)
            else:
                with self.assertRaises(ValueError):
                    actions.records(api, "jobs", "jobs")
            self.assertEqual(api.request.call_args.args, ("jobs?per_page=100&page=2",))

    def test_each_omission_type_and_value_blocks_both_sides(self):
        expected = fields(NEXT)
        for name in expected:
            for mutation in ("missing", 42, None, ["invalid"], "", "9.9.9", ota.legacy_url(NEXT["version"])):
                changed = dict(expected)
                if mutation == "missing":
                    changed.pop(name)
                else:
                    changed[name] = mutation
                with self.subTest(field=name, change=mutation):
                    self.assert_blocked(changed)
        self.assert_blocked(expected, False)
        self.assert_blocked(b'{"latestVersion":"1.0.0",' + encoded(expected)[1:])
        self.assert_blocked(encoded(expected) + b" " * ota.MAX_BYTES)
        self.assert_blocked(b'""')
        self.assert_blocked(b'{')
        with patch.object(release, "urlopen", response(expected)), self.assertRaises(ValueError):
            release.verify_ota(dict(NEXT, text=None), "https://example.invalid")

    def assert_blocked(self, info, healthy=True):
        get = response(info, healthy)
        with patch.object(ota, "urlopen", get), self.assertRaises(ValueError):
            ota_host.check_local(fields(NEXT))
        with patch.object(release, "urlopen", get), self.assertRaises(ValueError):
            release.verify_ota(NEXT, "https://example.invalid")

    def test_paginated_release_version_and_blocked_tag(self):
        pages = [[dict(tag_name="ios-v1.0." + str(i)) for i in range(100)] +
                 [dict(tag_name="windows-v99.0.0"), dict(tag_name=OLD["tag"]), dict(tag_name=NEXT["tag"])],
                 [dict(tag_name="android-v2.0.0", draft=True), dict(tag_name="android-v3.0.0", prerelease=True),
                  dict(tag_name=LAST["tag"])]]
        with patch.object(release, "run", return_value=json.dumps(pages)) as calls:
            self.assertEqual(release.latest(), LAST["tag"])
            self.assertIn("--paginate", calls.call_args.args)
            self.assertNotIn("releases/latest", " ".join(calls.call_args.args))
        self.assertEqual(release.bump(LAST["version"], 171, "patch"), ("1.8.11", 172))
        wrong = NEXT["sha"] + "\trefs/tags/" + LAST["tag"]
        with patch.object(release, "run", return_value=wrong), patch.object(release, "latest", return_value=LAST["tag"]), \
                patch.object(release, "check_apk") as check, self.assertRaisesRegex(ValueError, "approved commit"):
            release.verify(LAST, Path("."), "https://example.invalid")
        check.assert_not_called()

    def test_forced_ssh_command_sends_only_data_and_cleans_identity(self):
        paths = []
        def ssh(command, **options):
            self.assertEqual(command[-1], ota_host.COMMAND)
            self.assertEqual(command[-2], "root@ecs.invalid")
            self.assertIn("StrictHostKeyChecking=yes", command)
            self.assertIn("IdentityAgent=none", command)
            self.assertEqual(set(options["env"]), {"PATH"})
            self.assertNotIn("sensitive", " ".join(command))
            self.assertEqual(ota.parse(options["input"]), {"action": "status"})
            identity = Path(command[command.index("-i") + 1])
            self.assertEqual(identity.stat().st_mode & 0o777, 0o600)
            paths.append(identity)
            raise TimeoutError()
        with patch.dict(os.environ, ECS_HOST="ecs.invalid", ECS_HOST_KEY="ssh-ed25519 AAAAAAAA",
                        ECS_SSH_KEY="sensitive"), patch.object(ota_remote.subprocess, "check_output", ssh):
            with self.assertRaises(TimeoutError):
                ota_remote.send(dict(action="status"))
            self.assertFalse(paths[0].exists())
            for field, value in (("ECS_HOST_KEY", ""), ("ECS_HOST", "-F"), ("ECS_HOST_KEY", "ssh-ed25519 AAA\nX")):
                with patch.dict(os.environ, {field: value}), self.assertRaises(ValueError):
                    ota_remote.send(dict(action="status"))


class PublicationTests(unittest.TestCase):
    def setUp(self):
        self.root = temporary(self)
        self.data = dict(NEXT, sha256="1"*64, code=170, previous=OLD["tag"], changes=[NEXT["text"]])
        self.signed = dict(policy="patch", version=NEXT["version"], code=170, previous=OLD["tag"],
                           aggregate=delivery.digest(self.data["changes"]))
        self.public = dict(tag_name=NEXT["tag"], draft=False, prerelease=False, body="- " + NEXT["text"])
        self.output = {}
        self.messages = []
        for item in (patch.dict(os.environ, GITHUB_SHA=NEXT["sha"], GITHUB_EVENT_NAME="push", GITHUB_RUN_ID="27",
                                GITHUB_RUN_ATTEMPT="1", API_URL="https://api.invalid", RESUME=""),
                     patch.object(release, "PLAN", self.root / "release.json"),
                     patch.object(release, "latest", return_value=NEXT["tag"]),
                     patch.object(release, "metadata", return_value=self.data),
                     patch.object(release, "api", return_value=self.public),
                     patch.object(delivery_guard, "guard", return_value=self.signed),
                     patch.object(release, "output", side_effect=self.output.__setitem__),
                     patch.object(release, "summary", side_effect=self.messages.append)):
            item.start()
            self.addCleanup(item.stop)
        release.PLAN.write_bytes(encoded(self.data))
        self.public["assets"] = self.approved_assets()

    def approved_assets(self):
        name = release.asset_name(self.data["tag"])
        entries = [dict(name=name, size=1000, digest="sha256:" + self.data["sha256"])]
        checksum = f"{self.data['sha256']}  {name}\n".encode()
        for filename, raw in ((name + ".sha256", checksum), ("release.json", release.PLAN.read_bytes())):
            entries.append(dict(name=filename, size=len(raw), digest="sha256:" + hashlib.sha256(raw).hexdigest()))
        return [dict(item, state="uploaded", id=i) for i, item in enumerate(entries, 1)]

    def test_published_assets_are_rechecked_before_each_ota_write(self):
        api = Runtime(self.root)
        host = ota_host.Host(api, self.root / "host.lock")
        host.store.initialize(OLD)
        write(host.control, encoded(policy()), 0o600)
        writes = []

        def transfer(payload):
            if payload["action"] != "status":
                writes.append(payload["action"])
            return host.handle("android", payload)

        changes = (lambda a: a.pop(0), lambda a: a[0].update(digest="sha256:"+"f"*64),
                   lambda a: a[0].update(state="starter"), lambda a: a[1].update(digest="sha256:"+"e"*64),
                   lambda a: a[2].update(digest="sha256:"+"d"*64), lambda a: a.append(dict(a[0])),
                   lambda a: a[1].update(id=a[0]["id"]), lambda a: a[0].update(name="unexpected.apk"))
        with patch.object(ota_remote, "send", side_effect=transfer), patch.object(
                ota_host, "check_local"), patch.object(delivery, "paths", return_value=[]), patch.object(
                release, "verify_ota"):
            release.verify_public_record(self.data)
            for stage in ("prepare", "confirm"):
                for mutate in changes:
                    assets = deepcopy(self.public["assets"])
                    mutate(assets)
                    before = list(writes)
                    with patch.dict(self.public, assets=assets), self.assertRaises(ValueError):
                        ota_remote.operate(stage)
                    self.assertEqual(writes, before)
                ota_remote.operate(stage)
                if stage == "prepare":
                    os.environ["OTA_RECEIPT"] = self.output["receipt"]
            self.assertEqual(writes, ["prepare", "confirm"])
            self.assertFalse(host.status()["pending"])

    def test_deleted_apk_during_deployment_check_blocks_both_preparation_paths(self):
        host = ota_host.Host(Runtime(self.root), self.root / "host.lock")
        host.store.initialize(OLD)
        write(host.control, encoded(policy()), 0o600)
        before = host.status()

        def check_deployment(client, sha, attempts):
            self.assertEqual((sha, attempts), (NEXT["sha"], 1))
            self.public["assets"].pop(0)
            return before["image"].split("@")[1], before["imageId"]

        def transfer(payload):
            return host.handle("android", payload)

        changed = ["services/api/cmd/server/main.go"]
        for resume in ("", "true"):
            with self.subTest(resume=resume), patch.dict(os.environ, RESUME=resume), patch.dict(
                    self.public, assets=self.approved_assets()), patch.object(delivery, "paths", return_value=changed), \
                    patch.object(actions, "client"), patch.object(ota_host, "check_local"), \
                    patch.object(delivery_guard, "wait_for_ecs", side_effect=check_deployment) as wait, \
                    patch.object(ota_remote, "send", side_effect=transfer) as send:
                with self.assertRaisesRegex(ValueError, "missing public release assets"):
                    ota_remote.operate("prepare")
                wait.assert_called_once()
                self.assertEqual({call.args[0]["action"] for call in send.call_args_list}, {"status"})
                self.assertEqual(host.status(), before)
                self.assertFalse(host.publication.exists())

    def test_deleted_apk_during_external_probe_cannot_confirm(self):
        api = Runtime(self.root)
        host = ota_host.Host(api, self.root / "host.lock")
        host.store.initialize(OLD)
        write(host.control, encoded(policy()), 0o600)

        def transfer(payload):
            return host.handle("android", payload)

        with patch.object(ota_remote, "send", side_effect=transfer) as send, patch.object(
                ota_host, "check_local"), patch.object(delivery, "paths", return_value=[]):
            ota_remote.operate("prepare")
            os.environ["OTA_RECEIPT"] = self.output["receipt"]
            with patch.object(release, "verify_ota", side_effect=lambda *_: self.public["assets"].pop(0)):
                with self.assertRaises(ValueError):
                    ota_remote.operate("confirm")
        self.assertNotIn("confirm", [call.args[0]["action"] for call in send.call_args_list])
        self.assertTrue(host.status()["pending"])

    def test_android_only_and_mixed_host_requests_use_the_same_signed_target(self):
        request = dict(action="prepare", target=NEXT, run=27, attempt=1, sha=NEXT["sha"])
        installed = dict(image=ota_deploy.REPO + "@" + IMAGE, imageId=CONTAINER)
        api, _, _ = deployment(NEXT["sha"], "success")

        def authorize(body=request, current=installed):
            return delivery_guard.before_write("ota-prepare", NEXT["tag"], installed=current, payload=body)

        with patch.object(actions, "client", return_value=api) as client, patch.object(
                delivery, "paths", return_value=["apps/android/app/build.gradle.kts"]) as changed:
            self.assertTrue(authorize())
            client.assert_not_called()
            for edit in (dict(attempt=2), dict(run=28), dict(sha=OLD["sha"]),
                         dict(target=OLD), dict(action="confirm")):
                with self.assertRaises(ValueError):
                    authorize(dict(request, **edit))
            with patch.dict(self.signed, policy="skip"), self.assertRaises(ValueError):
                authorize()
            client.assert_not_called()
            changed.return_value = ["services/api/cmd/server/main.go"]
            self.assertTrue(authorize())
            client.assert_called_once()
            for edit in (dict(imageId=IMAGE), dict(image=ota_deploy.REPO + "@" + CONTAINER)):
                with self.assertRaises(ValueError):
                    authorize(current=dict(installed, **edit))

    def test_original_signed_aggregate_and_public_record_both_required(self):
        release.verify_public_record(self.data)
        changed = dict(self.data, text="同标签重签", changes=["同标签重签"])
        for invalid in (changed, dict(self.data, sha="d"*40), dict(self.data, text=""),
                        dict(self.data, sha256=None), dict(self.data, previous="unrelated")):
            with self.assertRaises((TypeError, ValueError)):
                release.verify_public_record(invalid)
        with patch.dict(self.signed, aggregate=delivery.digest(changed["changes"])), self.assertRaises(ValueError):
            release.verify_public_record(changed)
        for bad in (dict(body="- 变更"), dict(body=self.public["body"]+"\n"), dict(tag_name=OLD["tag"]),
                    dict(draft=True), dict(prerelease=True)):
            with patch.dict(self.public, bad), self.assertRaises(ValueError):
                release.verify_public_record(self.data)
        with patch.dict(os.environ, GITHUB_EVENT_NAME="workflow_dispatch"), patch.object(
                android_preview, "resolve", return_value=(self.data, True)) as approve:
            release.verify_public_record(self.data)
            approve.return_value = (changed, True)
            with self.assertRaises(ValueError):
                release.verify_public_record(self.data)
        self.assertEqual(ota.parse(release.PLAN.read_bytes()), self.data)

    def test_after_publication_timeout_then_resume_never_republishes(self):
        api = Runtime(self.root)
        host = ota_host.Host(api, self.root / "host.lock")
        host.store.initialize(OLD)
        write(host.control, encoded(policy()), 0o600)
        original = Path.cwd()
        self.addCleanup(os.chdir, original)
        os.chdir(self.root)
        source = Path("apps/android/app/build/outputs/apk/release/app-release.apk")
        source.parent.mkdir(parents=True)
        source.write_bytes(b"test package")
        signed = dict(self.data)
        with patch.object(release, "guard"), patch.object(release, "latest", return_value=OLD["tag"]), \
                patch.object(release, "check_apk"), drafts() as (gh, draft_gate, _, _):
            release.publish(signed, Path("."), "https://api.invalid")
        self.assertEqual([call.args[0] for call in draft_gate.call_args_list], ["draft"] * 4 + ["public"])
        self.data.update(signed)
        self.public["assets"] = self.approved_assets()
        self.assertEqual(sum(call.args[:3] == ("gh", "release", "create") for call in gh.call_args_list), 1)
        self.assertEqual(sum("draft=false" in call.args for call in gh.call_args_list), 1)
        Path("event").write_text("{}")
        def transfer(payload):
            return host.handle("android", payload)
        with patch.object(ota_remote, "send", side_effect=transfer), patch.object(
                delivery_guard, "before_write") as guard, patch.object(
                ota_host, "check_local"), patch.object(release, "publish") as publish:
            ota_remote.operate("prepare")
            token = self.output["receipt"]
            os.environ["OTA_RECEIPT"] = token
            self.assertTrue(host.status()["pending"])
            with patch.object(release, "urlopen", side_effect=TimeoutError), self.assertRaises(TimeoutError):
                ota_remote.operate("confirm")
            self.assertTrue(host.status()["pending"])
            self.assertTrue(any("已切换待确认" in m for m in self.messages))
            with patch.dict(os.environ, GITHUB_EVENT_PATH="event", GITHUB_ACTIONS="true"):
                release.plan()
            self.assertEqual(self.output["resume"], "true")
            os.environ.update(RESUME="true", GITHUB_RUN_ATTEMPT="2")
            ota_remote.operate("prepare")
            self.assertNotEqual(token, self.output["receipt"])
            with self.assertRaisesRegex(ValueError, "prepared generation"):
                ota_remote.operate("confirm")
            os.environ["OTA_RECEIPT"] = self.output["receipt"]
            with patch.object(release, "urlopen", response(fields(NEXT))):
                ota_remote.operate("confirm")
            self.assertFalse(host.status()["pending"])
            self.assertEqual(self.output["verified_tag"], NEXT["tag"])
            self.assertEqual([call.args for call in guard.call_args_list],
                             [(stage, NEXT["tag"]) for stage in ("ota-prepare", "ota-recover", "ota-confirm")])
            publish.assert_not_called()
            self.assertEqual(api.starts, 0)
            self.assertEqual(ota.parse(release.PLAN.read_bytes()), self.data)


if __name__ == "__main__":
    unittest.main()
