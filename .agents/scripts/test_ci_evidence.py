"""Attempt-scoped Actions evidence with real immutable Git trees and an in-memory API."""
from copy import deepcopy
from functools import lru_cache
import unittest
from unittest.mock import patch

import ci_changes as ci
import ci_evidence as proof
import delivery as d
import delivery_controller as controller
from test_ci_impact import repository, put, git, commit
from test_ci_split import WORKFLOWS, parse_yaml_subset, eval_gha_expr

REPO = "owner/project"
TIME = "2026-12-27T03:12:03Z"


class Actions:
    repo = REPO

    def __init__(self):
        self.logs = []
        self.runs = {}
        self.jobs = {}
        self.records = {}

    def pages(self, path, key=None):
        self.logs.append(path)
        if path.startswith("actions/workflows/"):
            workflow = path.split("/")[2]
            event = path.split("event=")[1].split("&")[0]
            sha = path.split("head_sha=")[1].split("&")[0] if "head_sha=" in path else None
            return self.runs.get((workflow, event, sha), [])
        if path.startswith("actions/runs/"):
            _, _, run, attempts, attempt, label = path.split("/")
            if (attempts, label) != ("attempts", "jobs"):
                raise AssertionError(path)
            return self.jobs[(int(run), int(attempt))]
        if path.startswith("commits/"):
            return self.records.get(path.split("/")[1], [])
        raise AssertionError(path)

    def add(self, workflow, sha, *, pr=None, required=(), event="pull_request", before=None, target=None,
            created=TIME, ident=None, attempt=1):
        if event == "pull_request":
            branch = pr["head"]["ref"]
            title = f"PR {pr['number']} {sha} {pr['base']['sha']}"
            if workflow == "ci.yml":
                title += " release:skip"
        else:
            branch = "main"
            title = ("Main " if event == "push" else "Manual main ") + sha
        number = ident or (100 + len(self.jobs))
        run = dict(id=number, run_attempt=attempt, display_title=title, head_sha=sha,
                   head_branch=branch, path=".github/workflows/" + workflow, event=event,
                   repository=dict(full_name=REPO), head_repository=dict(full_name=REPO),
                   status="completed", conclusion="success", created_at=created,
                   triggering_actor=dict(login="reviewer"), pull_requests=[deepcopy(pr)] if pr else [])
        self.runs.setdefault((workflow, event, sha if event != "workflow_dispatch" else None), []).append(run)
        jobs = []
        # Render step names from the actual workflow, independent of the verifier's expected names.
        definition = parse_yaml_subset((WORKFLOWS / workflow).read_text())
        for job in definition["jobs"].values():
            if "steps" not in job:
                continue
            steps = []
            for step in job["steps"]:
                if "name" not in step:
                    continue
                name = (step["name"].replace("${{ inputs.repair_sha }}", target or "")
                        .replace("${{ github.event.before }}", before or "").replace("${{ github.sha }}", sha))
                condition = step.get("if")
                context = {
                    "github.event_name": event, "steps.detect.outputs.spec_check": "false",
                    "needs.changes.outputs.filter": str(ci.ROLLOUT == "filter").lower(),
                    "needs.changes.outputs.blocked": "false",
                    **{"needs.changes.outputs." + key: str(key in required).lower() for key in ci.TARGETS},
                }
                passed = not condition or condition == "always()" or eval_gha_expr(condition, context)
                steps.append(dict(name=name, status="completed", conclusion="success" if passed else "skipped"))
            jobs.append(dict(name=job["name"], labels=[job["runs-on"]], head_sha=sha, id=1000+len(jobs),
                             status="completed", conclusion="success", run_id=number, run_attempt=attempt, steps=steps))
        self.jobs[(number, attempt)] = jobs
        return run, jobs


class PullRequest(unittest.TestCase):
    def setUp(self):
        self.base = self.enter(repository())
        for name in proof.NATIVES:
            put(".github/workflows/ci-" + name + ".yml")
        self.base = commit()
        self.enter(patch.object(ci, "ROLLOUT", "filter"))
        self.api = Actions()

    def enter(self, manager):
        # Python 3.9 compatible enterContext().
        result = manager.__enter__()
        self.addCleanup(manager.__exit__, None, None, None)
        return result

    def prepare(self, paths, required):
        for path in paths:
            put(path)
        self.head = commit()
        self.pr = dict(number=13, labels=[dict(name="release:skip")], created_at=TIME,
                       head=dict(ref="fix/topic", sha=self.head, repo=dict(full_name=REPO)),
                       base=dict(ref="main", sha=self.base))
        self.paths = d.paths(self.base, self.head)
        self.main, self.jobs = self.api.add("ci.yml", self.head, pr=self.pr, required=required)
        self.natives = {}
        for name in proof.NATIVES:
            if name in required:
                self.natives[name] = self.api.add(f"ci-{name}.yml", self.head, pr=self.pr, required=required)

    def ready(self):
        return controller.pr_ready(self.api, self.pr, self.paths)

    def test_v1b_control_and_implementation_cannot_self_exempt(self):
        self.prepare(["services/api/x.go", ".agents/scripts/ci_changes.py", ".github/workflows/ci.yml"], [])
        self.assertIn("独立签署", self.ready())
        self.assertEqual(self.api.logs, [])

    def test_v8a_affected_only_both_orders(self):
        self.prepare(["apps/android/core-music/src/commonMain/Test.kt"], ("windows", "macos", "android"))
        self.assertEqual(self.ready(), "")
        self.assertFalse(any("ci-ios.yml" in request for request in self.api.logs))
        self.main.update(status="in_progress", conclusion=None)
        self.assertTrue(self.ready().startswith("等待"))
        self.main.update(status="completed", conclusion="success")
        windows, macos = self.natives["windows"][0], self.natives["macos"][0]
        windows.update(status="queued", conclusion=None)
        self.assertTrue(self.ready().startswith("等待"))
        macos["conclusion"] = "failure"
        self.assertIn("ci-macos.yml 检查失败", self.ready())
        windows.update(status="completed", conclusion="success")
        macos["conclusion"] = "success"
        self.assertEqual(self.ready(), "")

    def test_v8a_verify_before_filter_phase(self):
        with patch.object(ci, "ROLLOUT", "verify"):
            self.prepare(["apps/android/app/src/main/View.kt"], ("android",))
            self.assertEqual(self.ready(), "")
            self.assertFalse(any("ci-" in request for request in self.api.logs))
            self.jobs[2]["steps"] = []
            self.assertIn("缺少成功步骤", self.ready())

    def test_v8a_single_desktop_and_mobile(self):
        self.prepare(["apps/android/desktop-windows/src/main/App.kt"], ("windows",))
        self.assertEqual(self.ready(), "")
        self.assertFalse(any("ci-macos" in request or "ci-ios" in request for request in self.api.logs))
        self.assertTrue(any("ci-windows" in request for request in self.api.logs))

    def test_v9a_run_identity_attempt_and_job_variants(self):
        self.prepare(["apps/android/desktop-macos/src/main/App.kt"], ("macos",))
        run, jobs = self.natives["macos"]
        self.cache_immutable_objects()
        self.assertEqual(self.ready(), "")
        for key, value in (
            ("head_sha", self.base), ("event", "workflow_dispatch"), ("head_branch", "other"),
            ("path", ".github/workflows/ci-windows.yml"), ("head_repository", dict(full_name="other/project")),
            ("display_title", run["display_title"] + " "), ("created_at", "2026-12-26T03:12:03Z"),
            ("pull_requests", []), ("pull_requests", [dict(self.pr, number=2)]),
            ("pull_requests", [dict(self.pr, base=dict(ref="main", sha=self.head))]),
            ("pull_requests", [dict(self.pr, head=dict(ref="wrong", sha=self.head))]),
            ("run_attempt", 0), ("id", True), ("conclusion", "cancelled"),
        ):
            with self.subTest(key=key), patch.dict(run, {key: value}):
                self.assertNotEqual(self.ready(), "")
        for key, value in (("name", "other"), ("head_sha", self.base), ("status", "skipped"),
                           ("conclusion", "cancelled"), ("run_id", 9), ("run_attempt", 2),
                           ("steps", []), ("labels", ["ubuntu-latest"])):
            with self.subTest(key=key), patch.dict(jobs[-1], {key: value}):
                self.assertNotEqual(self.ready(), "")
        jobs.append(jobs[-1])
        self.assertIn("重复", self.ready())
        jobs.pop()
        _, retry = self.api.add("ci-macos.yml", self.head, pr=self.pr, ident=run["id"], attempt=2)
        retry[-1]["conclusion"] = "failure"
        self.assertIn("第 2 次", self.ready())
        self.assertIn(f"actions/runs/{run['id']}/attempts/2/jobs", self.api.logs)
        retry[-1]["conclusion"] = "success"
        self.assertEqual(self.ready(), "")
        del retry[-1]["run_attempt"]
        self.assertNotEqual(self.ready(), "")
        self.assertIn(f"actions/runs/{run['id']}/attempts/2/jobs", self.api.logs)
        self.paths = ["docs/only.md"]
        self.assertIn("完整差异", self.ready())

    def test_v9b_no_ghost_success(self):
        self.prepare(["services/api/change.go", "apps/admin/src/Index.tsx",
                      "apps/android/core-music/src/jvmCommonTest/Marker.kt"], ("go", "ts", "android", "macos", "windows"))
        self.cache_immutable_objects()
        self.assertEqual(self.ready(), "")
        names = set()
        for jobs in (self.jobs, *(pair[1] for pair in self.natives.values())):
            for job in jobs:
                for step in job["steps"]:
                    if step["conclusion"] != "success" or step["name"].startswith("Check original main"):
                        continue
                    names.add(step["name"])
                    with self.subTest(job=job["name"], step=step["name"]), patch.dict(step, conclusion="skipped"):
                        self.assertNotEqual(self.ready(), "")
        self.assertIn("Verify Go with vet and race tests", names)
        self.assertIn("Verify TypeScript workspaces", names)
        self.assertIn("Verify mounted arm64 DMG, dynamic libraries and licenses", names)

    def cache_immutable_objects(self):
        # Reuse the same real Git snapshot while mutating only the Actions response fields.
        self.enter(patch.object(ci, "verified_impact", lru_cache()(ci.verified_impact)))
        self.enter(patch.object(controller, "_tree_has_file", lru_cache()(controller._tree_has_file)))

    def test_v9a_inline_ios_revert_requires_real_attempt(self):
        git("rm", "-q", ".github/workflows/ci-ios.yml")
        self.prepare([".github/workflows/ci.yml"], ("go", "ts", "android", "macos", "windows", "ios"))
        self.assertIn("缺少原生工作流", self.ready())
        inline = self.natives["ios"][1][-1]
        self.jobs.append(inline)
        self.assertIn("缺少原生工作流", self.ready())
        inline["run_id"] = self.main["id"]
        self.assertEqual(self.ready(), "")
        inline["steps"] = []
        self.assertIn("缺少原生工作流", self.ready())

    def test_v9a_v10b_window_only_when_missing(self):
        self.prepare(["apps/ios/Feature.swift", *[f"docs/{n}.md" for n in range(299)]], ("ios",))
        self.api.runs.pop(("ci-ios.yml", "pull_request", self.head))
        self.assertTrue(self.ready().startswith("等待"))
        self.prepare(["docs/extra.md"], ("ios",))
        self.assertEqual(len(self.paths), 301)
        self.assertEqual(self.ready(), "")
        self.api.runs.pop(("ci-ios.yml", "pull_request", self.head))
        self.assertIn("超过 300", self.ready())
        self.assertNotIn("重跑", self.ready())

    def test_delivery_controller_cannot_weaken_checks_in_own_product_pr(self):
        self.prepare([".agents/scripts/delivery_controller.py", "services/api/main.go"], ())
        self.assertIn("独立签署", self.ready())
        self.assertEqual(self.api.logs, [])

    def test_noncanonical_capability_tree_is_rejected_before_green_jobs(self):
        self.prepare(["specs/Capabilities/play/rules/old.md", "services/api/a.go"], ("go",))
        self.assertIn("归档或能力复核失败", self.ready())
        self.assertEqual(self.api.logs, [])
        with patch("spec_verify.verify_objects"):
            self.assertIn("缺少成功步骤", self.ready())

    def test_archive_must_be_checked_by_base(self):
        self.prepare(["specs/archive/example/.spec-receipt.json"], ())
        with patch("spec_verify.verify_objects", side_effect=ValueError("stale")) as verify:
            self.assertIn("归档或能力复核失败", self.ready())
            verify.assert_called_once_with(self.base, self.head)
        self.assertEqual(self.api.logs, [])
        with patch("spec_verify.verify_objects"):
            self.assertIn("缺少成功步骤", self.ready())
            for step in self.jobs[0]["steps"]:
                if step["name"].startswith("Verify capability"):
                    step["conclusion"] = "success"
            self.assertEqual(self.ready(), "")


if __name__ == "__main__":
    unittest.main()
