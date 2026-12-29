"""The main push ledger is advisory. All writes here go to an in-memory Actions double."""
import io
import json
import os
from functools import lru_cache
from pathlib import Path
from contextlib import redirect_stdout
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import ci_audit as audit
import ci_changes as ci
import ci_evidence as proof
import delivery_controller as controller
from test_ci_evidence import Actions, REPO, TIME
from test_ci_impact import repository, put, git, commit


class MainActions(Actions):
    def __init__(self):
        super().__init__()
        self.messages = {}
        self.error = ""

    def pages(self, path, key=None):
        if self.error and self.error in path:
            raise RuntimeError("truncated pagination")
        if path.startswith("issues"):
            return self.messages.get(path.split("?")[0], [])
        return super().pages(path, key)

    def request(self, path, method, data):
        if method != "POST":
            raise AssertionError(path)
        if path == "check-runs" and data["name"] == audit.CHECK and data["conclusion"] == "neutral":
            records = self.records.setdefault(data["head_sha"], [])
            records.append(dict(data, app=dict(id=13), id=1+len(records)))
        elif path.startswith("issues"):
            self.messages.setdefault(path, []).append(dict(data, user=dict(login="delivery[bot]")))
        else:
            raise AssertionError("audit must not grant authorization or write production state: " + path)


class MainAudit(unittest.TestCase):
    def setUp(self):
        self.base = self.enter(repository())
        self.enter(patch.object(ci, "ROLLOUT", "filter"))
        self.enter(patch.object(ci, "AUDIT_BASE", self.base))
        self.enter(patch.dict(os.environ, DELIVERY_APP_ID="13", GITHUB_EVENT_NAME="schedule"))
        self.merged = self.enter(patch.object(audit.release, "merged_pr", return_value=dict(number=17)))
        self.clock = self.enter(patch.object(audit.time, "time", return_value=proof.timestamp(TIME)))
        self.api = MainActions()
        self.ctrl = SimpleNamespace(api=self.api, call=self.api.request, base=self.base, repo=REPO,
                                    bot="delivery[bot]", maintainer="owner")
        self.ctrl.notify = lambda *args: controller.Controller.notify(self.ctrl, *args)

    def enter(self, manager):
        result = manager.__enter__()
        self.addCleanup(manager.__exit__, None, None, None)
        return result

    def push(self, *paths):
        for path in paths:
            put(path)
        head = commit()
        self.api.add("ci.yml", head, event="push", before=self.ctrl.base)
        self.ctrl.base = head
        return head

    def run_audit(self):
        out = io.StringIO()
        with redirect_stdout(out):
            controller.Controller.check_async_ios_main(self.ctrl)
        return out.getvalue()

    def state(self, sha):
        return audit.ledger(self.ctrl, sha)

    def test_v10a_qualified_main_path_is_bound_to_latest_attempt(self):
        sha = self.push("apps/ios/Water.swift")
        flow = "ci-ios.yml"
        self.api.add(flow, sha, event="push", ident=101)
        new, _ = self.api.add(flow, sha, event="push", ident=102)
        back, _ = self.api.add(flow, sha, event="workflow_dispatch", target=sha, ident=107)

        def repair():
            return audit.manual_backfill(self.api, "ios", sha, proof.timestamp(TIME), {sha: 0})

        for suffix in ("", "@main", "@refs/heads/main", "@" + sha):
            path = ".github/workflows/" + flow + suffix
            with patch.dict(new, path=path), patch.dict(back, path=path):
                self.assertEqual(audit.push_run(self.api, flow, sha)["id"], 102)
                self.assertEqual(repair()["run"], 107)
                if suffix:
                    self.assertFalse(proof.valid_run(dict(new, event="pull_request"),
                                                     REPO, flow, "pull_request", "main", sha))
        for suffix in ("@refs/heads/tmp", "@" + self.base, "@main@main", "@", "@refs/tags/main"):
            path = ".github/workflows/" + flow + suffix
            with patch.dict(new, path=path), self.assertRaises(ValueError):
                audit.push_run(self.api, flow, sha)
            with patch.dict(back, path=path), self.assertRaises(ValueError):
                repair()
        for field in ("repository", "head_repository"):
            with patch.dict(new, {field: REPO}), self.assertRaises(ValueError):
                audit.push_run(self.api, flow, sha)
        self.api.add(flow, sha, event="workflow_dispatch", ident=107, attempt=2)
        self.assertIsNone(repair())

    def test_v10a_late_retry_reopens_confirmed_commit_and_recovers(self):
        first = self.push("apps/ios/B.swift")
        self.api.add("ci-ios.yml", first, event="push", ident=800)
        second = self.push("apps/android/desktop-shared/src/main/B.kt")
        self.api.add("ci-windows.yml", second, event="push", ident=700)
        self.api.add("ci-macos.yml", second, event="push", ident=701)
        self.assertEqual(self.run_audit(), "")
        self.assertEqual(self.state(second)["cursor"], second)
        self.assertFalse(self.api.messages)
        # A stale event has no authority. Look up the exact newest attempt independently.
        put("hint.json", json.dumps({"workflow_run": dict(head_sha=first, event="push", conclusion="success")}))
        _, jobs = self.api.add("ci-ios.yml", first, event="push", ident=800, attempt=2)
        jobs[-1]["conclusion"] = "failure"
        with patch.dict(os.environ, GITHUB_EVENT_NAME="workflow_run", GITHUB_EVENT_PATH="hint.json"):
            self.run_audit()
        self.run_audit()
        self.assertEqual(self.state(second)["cursor"], self.base)
        messages = self.api.messages["issues/17/comments"]
        self.assertEqual(len(messages), 1)
        self.assertIn("第 2 次", messages[0]["body"])
        self.assertIn(first, messages[0]["body"])
        retry, _ = self.api.add("ci-ios.yml", first, event="push", ident=800, attempt=3)
        retry.update(status="in_progress", conclusion=None)
        self.run_audit()
        self.assertEqual(len(messages), 1)
        retry.update(status="completed", conclusion="success")
        self.run_audit()
        self.assertEqual(self.state(second)["cursor"], second)
        self.assertEqual(len(messages), 2)
        self.assertIn("已恢复", messages[-1]["body"])

    def test_v10a_in_progress_and_failure_are_independent(self):
        sha = self.push("apps/android/core-music/src/commonTest/M.kt")
        self.merged.return_value = None
        ios, _ = self.api.add("ci-ios.yml", sha, event="push")
        ios.update(status="in_progress", conclusion=None)
        for name in ("windows", "macos"):
            run, _ = self.api.add("ci-" + name + ".yml", sha, event="push")
            run["conclusion"] = "failure"
        self.run_audit()
        self.run_audit()
        self.assertEqual(len(self.api.messages["issues"]), 2)
        self.assertEqual(self.state(sha)["targets"]["ios"]["state"], "running")
        self.assertEqual(self.state(sha)["cursor"], self.base)

    def test_v10a_v10b_pagination_error_preserves_gap_and_warning(self):
        sha = self.push("apps/android/desktop-windows/src/main/windows.kt")
        self.run_audit()
        self.api.error = "ci-windows.yml"
        self.clock.return_value += audit.PERIOD_SECONDS
        self.assertIn("limited", self.run_audit())
        self.assertEqual(self.state(sha)["cursor"], self.base)
        self.assertTrue(self.state(sha)["targets"]["windows"]["limited"])
        self.assertFalse(self.api.messages)
        self.api.error = ""
        self.run_audit()
        self.assertEqual(len(self.api.messages["issues/17/comments"]), 1)
        self.api.error = "ci.yml"
        self.assertIn("limited", self.run_audit())
        self.api.error = ""
        self.api.add("ci-windows.yml", sha, event="push")
        self.assertEqual(self.run_audit(), "")
        self.assertEqual(self.state(sha)["cursor"], sha)
        self.assertIn("自动运行", self.api.messages["issues/17/comments"][-1]["body"])

    def test_v10b_path_window_missing_then_explicit_same_sha_manual_backfill(self):
        self.enter(patch.object(ci, "verified_impact", lru_cache()(ci.verified_impact)))
        earlier = self.push("apps/ios/Previous.swift")
        self.api.add("ci-ios.yml", earlier, event="push")
        self.run_audit()

        def large_push(count):
            # Exercise actual tree diffs without writing thousands of worktree files.
            blob = git("hash-object", "-w", "--stdin", data=str(count).encode())
            names = [f".agents/notes/{n}.md" for n in range(count - 1)]
            names.append("apps/android/core-music/src/commonMain/Z.kt")
            git("update-index", "--index-info", data="".join(
                f"100644 {blob}\t{name}\n" for name in names).encode())
            head = git("commit-tree", git("write-tree"), "-p", self.ctrl.base, "-m", "window")
            self.api.add("ci.yml", head, event="push", before=self.ctrl.base)
            self.ctrl.base = head
            return head

        first = large_push(3000)
        self.assertEqual(len(ci.changes("push", earlier, first)[1]), 3000)
        for platform in ("windows", "macos"):
            self.api.add("ci-" + platform + ".yml", first, event="push")
        self.run_audit()
        self.assertEqual(self.state(first)["targets"]["ios"]["state"], "awaiting")
        self.assertEqual(self.state(first)["cursor"], earlier)
        second = large_push(3001)
        self.assertEqual(len(ci.changes("push", first, second)[1]), 3001)
        for platform in ("windows", "macos"):
            self.api.add("ci-" + platform + ".yml", second, event="push")
        self.run_audit()
        self.clock.return_value += audit.PERIOD_SECONDS - 1
        self.run_audit()
        self.assertFalse(self.api.messages)
        self.clock.return_value += 1
        self.run_audit()
        self.run_audit()
        messages = self.api.messages["issues/17/comments"]
        self.assertEqual(len(messages), 2)
        self.assertIn(first, messages[0]["body"])
        self.assertIn(second, messages[1]["body"])
        self.assertEqual(self.state(second)["cursor"], earlier)
        self.api.add("ci-ios.yml", second, event="workflow_dispatch")
        self.run_audit()
        self.assertEqual(self.state(second)["targets"]["ios"]["state"], "missing")
        self.api.add("ci-ios.yml", second, event="workflow_dispatch", target=second)
        self.run_audit()
        self.assertEqual(self.state(second)["targets"]["ios"]["state"], "backfill")
        self.assertEqual(self.state(second)["cursor"], earlier)
        self.assertIn("reviewer", messages[-1]["body"])
        self.assertIn("仅作主干补验", messages[-1]["body"])
        self.api.add("ci-ios.yml", second, event="workflow_dispatch", target=first)
        self.run_audit()
        self.assertEqual(self.state(second)["cursor"], second)
        self.assertEqual(len(messages), 4)

    def test_v10b_main_push_union_excludes_intermediate_push_inference(self):
        name = "apps/android/desktop-macos/src/main/Temporary.kt"
        put(name)
        middle = commit()
        Path(name).unlink()
        head = self.push("docs/only.md")
        _, plan = ci.verified_impact("push", self.base, head)
        self.assertIn("macos", plan["required"])
        self.run_audit()
        self.assertNotIn(middle, self.api.records)
        self.assertEqual(self.state(head)["targets"]["macos"]["state"], "awaiting")
        self.assertEqual(self.state(head)["before"], self.base)
        self.assertEqual(self.state(head)["cursor"], self.base)

    def test_v10b_missing_boundary_and_manual_checkout(self):
        sha = self.push("apps/ios/Feature.swift")
        self.api.runs.clear()
        self.assertIn("unknown push boundary", self.run_audit())
        self.assertIsNone(self.state(sha)["cursor"])
        self.assertFalse(self.api.messages)
        env = dict(REPAIR_SHA=self.base, GITHUB_SHA=sha, GITHUB_EVENT_NAME="workflow_dispatch",
                   GITHUB_REF="refs/heads/main", GITHUB_TRIGGERING_ACTOR="reviewer")
        for changes in (dict(GITHUB_EVENT_NAME="push"), dict(REPAIR_SHA="--all"),
                        dict(GITHUB_REF="refs/heads/fix/branch"), dict(REPAIR_SHA="a"*40)):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                ci.repair(dict(env, **changes))
        out = io.StringIO()
        with redirect_stdout(out):
            ci.repair(env)
        self.assertIn("reviewer", out.getvalue())
        self.assertEqual(git("rev-parse", "HEAD"), self.base)

    def test_unresolved_predecessor_does_not_hide_later_failure(self):
        older = self.push("docs/old.md")
        self.api.runs.clear()
        newer = self.push("apps/ios/Feature.swift")
        run, _ = self.api.add("ci-ios.yml", newer, event="push")
        run["conclusion"] = "failure"
        self.assertIn("unknown push boundary", self.run_audit())
        self.assertEqual(len(self.api.messages["issues/17/comments"]), 1)
        self.assertIsNone(self.state(older)["cursor"])
        self.assertIsNone(self.state(newer)["cursor"])

    def test_deadline_is_nonblocking_and_releases_alarm(self):
        with patch("ci_audit.reconcile", side_effect=audit.AuditDeadline), patch("ci_audit.signal.alarm") as alarm:
            self.assertIn("limited", self.run_audit())
            self.assertEqual([call.args[0] for call in alarm.call_args_list], [90, 0])
        self.assertFalse(self.api.messages)


if __name__ == "__main__":
    unittest.main()
