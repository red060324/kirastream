"""Real local signed merges and an in-memory Actions history. No production network."""
from copy import deepcopy
from dataclasses import replace
from http.client import IncompleteRead
import json
import os
from pathlib import Path
import re
import subprocess
import unittest
from unittest.mock import Mock, patch

import delivery as d
import delivery_queue as q
import release
import test_delivery as fixture
import test_spec_rules
from spec_verify import verify_objects

ANCHOR, A, B, C, D = (ch * 40 for ch in "0abcd")
IMAGE, CONTAINER = ("sha256:" + ch * 64 for ch in "ab")
APK = "e" * 64
TAG = "android-v1.5.12"
DOC, SWIFT = "docs/guidance/new.md", "apps/ios/Sources/App/Demo.swift"
POLICY = q.Policy("isolate", ANCHOR, frozenset(), "")


def record(sha, base, *, android=False, ecs=False, separate=False):
    data = dict(deploy=ecs, control=ecs, policy="patch" if android else "skip", task="sample",
                base=base, version="1.5.12", code=162, previous="v1.5.11",
                aggregate=d.digest(["发布修复"]), notes=["发布修复"])
    return q.Record(sha, d.digest(sha)[:40], int(sha[0], 16), data, separate)


def job(name, result="success", step=""):
    return dict(name=name, status="completed" if result else "in_progress", conclusion=result,
                steps=[dict(name=step, status="completed", conclusion=result)] if step else [])


class History:
    repo = fixture.REPO

    def __init__(self, main=A):
        self.main = main
        self.remaining = 1000
        self.prs = {}
        self.runs = {}
        self.jobs = {}
        self.manual = []
        self.protection = [{"type": "branch_policy"}]
        self.pending = []
        self.approvals = []

    def add(self, sha, workflow=q.CI, result="success", android=False, attempt=1):
        n = len(self.jobs) + 1
        repo = dict(full_name=self.repo)
        run = dict(id=n, run_attempt=attempt, workflow_id=(11 if workflow == q.CI else 12),
                   head_sha=sha, path=".github/workflows/" + workflow, head_branch="main", event="push",
                   repository=repo, head_repository=repo, status="completed" if result else "in_progress",
                   conclusion=result)
        self.runs.setdefault((sha, workflow), []).append(run)
        if workflow == q.CI:
            jobs = [job(name) for name in (*d.JOBS, q.PRE)]
            jobs.append(job("publish / release", result if android else "skipped"))
            if android and result == "success":
                jobs.append(job("publish / Android verified " + TAG + " " + APK, step="Verify Android receipt"))
        else:
            jobs = [job("preflight"), job(q.BUILD, result, "Deploy and verify API image")]
            if result == "success":
                jobs.append(job(f"API verified {IMAGE} {CONTAINER}", step="Verify deployed image"))
        for i, j in enumerate(jobs):
            j.update(id=n * 100 + i, run_id=n, run_attempt=attempt, head_sha=sha)
        self.jobs[n] = jobs
        return run, jobs

    def request(self, path):
        if path.startswith("environments/"):
            return dict(name=path.split("/")[1], id=3, updated_at="2026-12-28T00:00:00Z",
                        deployment_branch_policy=dict(custom_branch_policies=True, protected_branches=False),
                        protection_rules=self.protection)
        if path.endswith("/pending_deployments"):
            return self.pending
        if path.endswith("/approvals"):
            return self.approvals
        if path == "commits/main":
            return dict(sha=self.main)
        if path.startswith("actions/workflows/"):
            workflow = path.split("/")[-1]
            identity = {q.CI: 11, q.ECS: 12, "release-android.yml": 13}[workflow]
            return dict(id=identity, path=".github/workflows/" + workflow)
        raise AssertionError(path)

    def pages(self, path, key=None):
        if path.endswith("/deployment-branch-policies") and key == "branch_policies":
            return [dict(name="main", type="branch")]
        if path.startswith("actions/runs?event=workflow_dispatch"):
            return self.manual if path.endswith("=in_progress") else []
        if path.startswith("commits/"):
            return self.prs[path.split("/")[1]]
        m = re.fullmatch(r"actions/workflows/([^/]+)/runs\?event=push&head_sha=(\w+)", path)
        if m and key == "workflow_runs":
            return self.runs.get((m[2], m[1]), [])
        m = re.fullmatch(r"actions/runs/(\d+)/attempts/(\d+)/jobs", path)
        if m and key == "jobs":
            return self.jobs[int(m[1])]
        raise AssertionError(path)


class SignedChain(test_spec_rules.Repository, unittest.TestCase):
    def setUp(self):
        fixture.GitFixture.setUp(self)
        self.repo = Path.cwd()
        self.env = dict(PATH=os.environ["PATH"], HOME=str(self.repo.parent), GIT_CONFIG_NOSYSTEM="1")
        self.api = History()
        d.git("switch", "main")
        for domain in ("navigation", "workflow"):
            path = Path("specs/capabilities", domain, "spec.md")
            path.parent.mkdir(parents=True)
            path.write_text(f"### {domain}.old\n旧能力\n- 保留 | 进入 | 操作 | 保留\n")
        d.git("add", "specs")
        d.git("commit", "-qm", "docs(spec): register capability domains")
        self.base = d.git("rev-parse", "HEAD")
        self.policy = replace(POLICY, anchor=self.base)
        d.git("tag", "v1.5.11", self.base)

    def signed(self, name, paths, *args, archive=None):
        base = d.git("rev-parse", "HEAD")
        d.git("update-ref", "refs/remotes/origin/main", base)
        branch = "feat/" + name
        d.git("switch", "-c", branch)
        for path in paths:
            Path(path).parent.mkdir(parents=True, exist_ok=True)
            Path(path).write_text(name)
        d.git("add", "--", *paths)
        d.git("commit", "-qm", "fix(task): example")
        if archive:
            self.base = base
            self.template = """# iOS 导航
Format: 2
Spec ID: demo
Tier: Lite
Branch: feat/test
Status: DRAFT
Base: current

自审反例为返回后误跳到首项，用例同时核对原位置。

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|保留 iOS 返回位置|用户样例|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|返回原位置|U-1|丢失位置|无|无|
"""
            self.proposal([archive], name="sample")
            self.apply()
            self.commit("docs(ios): archive navigation behavior")
        cmd = self.args[:] + list(args)
        cmd[cmd.index("--base")+1] = base
        with patch("sys.argv", cmd), patch.dict(os.environ, DELIVERY_SIGNERS=self.signers), \
                patch.object(release, "REPO", fixture.REPO), patch.object(release, "latest", return_value="v1.5.11"):
            d.authorize()
        head = d.git("rev-parse", "HEAD")
        d.git("switch", "main")
        return head, d.intent(head, branch, base, self.api.repo, self.signers)

    def land(self, head, data):
        d.git("merge", "--no-ff", "-qm", "merged", head)
        sha = self.api.main = d.git("rev-parse", "HEAD")
        repo = dict(full_name=self.api.repo)
        self.api.prs[sha] = [dict(merge_commit_sha=sha, state="closed", merged_at="today", draft=False,
            base=dict(ref="main", repo=repo), head=dict(ref=data["branch"], sha=head, repo=repo),
            number=1 + len(self.api.prs), body="## 用户更新说明\n- 修复列表",
            labels=[dict(name="release:" + data["policy"])])]
        return sha

    def read(self, policy=None):
        return q.rebuild(self.api, policy or self.policy, self.api.main, self.signers)

    def test_real_signed_abc_and_replay(self):
        a = self.land(*self.signed("release", [self.source], "--policy", "patch", "--version", "1.5.12", "--code", "162"))
        _, jobs = self.api.add(a, result=None, android=True)
        times = ["A started"]
        for name, paths in (("doc", [DOC]), ("client", [SWIFT])):
            ledger = self.read()
            self.assertEqual(ledger.gaps, [])
            self.assertEqual([r.sha for r in ledger.pending], [a])
            archive = ("ADDED", "navigation.ios-return", "iOS 返回原位置") if name == "client" else None
            if archive:
                runner = self.repo.parent / "runner"
                d.git("clone", "-q", "--no-local", str(self.repo), str(runner))
            head, data = self.signed(name, paths, archive=archive)
            changed = d.paths(data["base"], head)
            if archive:
                verify_objects(data["base"], head)
                self.assertIn("specs/archive/sample/.spec-receipt.json", changed)
                self.assertIn("specs/capabilities/navigation/rules/ios-return.md", changed)
                self.assertFalse(ledger.candidate(head, dict(data, task="other"), changed))
            self.assertTrue(ledger.candidate(head, data, changed))
            self.assertFalse(ledger.candidate(head, dict(data, base=self.policy.anchor), changed))
            self.assertFalse(ledger.candidate(head, None, changed))
            self.assertFalse(self.read(replace(self.policy, mode="drain")).candidate(head, data, changed))
            successor = self.land(head, data)
            # The first check of B or C can start after A needs its next permit.
            self.assertTrue(self.read().gaps)
            view = q.rebuild(self.api, self.policy, successor, self.signers, continuing=a)
            self.assertEqual(view.owner(a, "android").sha, a)
            if archive:
                # A checkout predating the successor sees its objects only through
                # the private store created by delivery_origin.read_main.
                try:
                    os.chdir(runner)
                    d.git("checkout", "-q", "--detach", a)
                    with self.assertRaises(subprocess.CalledProcessError):
                        d.git("cat-file", "-e", successor)
                    with patch.dict(os.environ, GIT_ALTERNATE_OBJECT_DIRECTORIES=str(self.repo / ".git/objects")):
                        replay = q.rebuild(self.api, self.policy, successor, self.signers, continuing=a)
                        self.assertEqual(replay.owner(a, "android").sha, a)
                    self.assertEqual(d.git("rev-parse", "HEAD"), a)
                    self.assertEqual(d.git("status", "--porcelain"), "")
                    with self.assertRaises(subprocess.CalledProcessError):
                        d.git("cat-file", "-e", successor)
                finally:
                    os.chdir(self.repo)
            self.api.add(successor)
            d.git("branch", "-d", data["branch"])
            times.append(name)
        self.assertIsNone(jobs[-1]["conclusion"])
        self.assertEqual(times, ["A started", "doc", "client"])
        self.assertEqual(len(self.read().records), 3)
        self.assertEqual(self.read().owner(a, "android").data["notes"], ["修复列表"])
        with self.assertRaises(ValueError):
            d.merged_notes(self.policy.anchor, self.api.main, self.api.main, [], self.api.repo, self.signers)
        self.api.add(a, result="failure", android=True, attempt=2)
        seen = set()
        for _ in range(2):
            fresh = self.read()
            self.assertIn("失败", fresh.pending[0].describe())
            q.notify_ledger(fresh, lambda *m: seen.add(m))
        self.assertEqual(len(seen), 3)
        self.api.prs[self.api.main][0]["body"] = "changed"
        self.assertTrue(self.read().gaps)

    def test_complete_archive_must_be_new_and_match_signed_task(self):
        head, data = self.signed("client", [SWIFT], archive=("ADDED", "navigation.ios-back", "返回"))
        base = data["base"]
        paths = d.paths(base, head)
        self.assertTrue(q.independent(data, paths, head=head))
        for name, change in (("report.md", "late edit"), (".spec-receipt.json", "{}")):
            d.git("switch", "-q", "--detach", head)
            p = Path("specs/archive/sample", name)
            p.write_text(change)
            d.git("commit", "-qam", "docs(spec): modify archived material")
            bad = d.git("rev-parse", "HEAD")
            self.assertFalse(q.independent(data, d.paths(base, bad), head=bad))
        d.git("switch", "-q", "--detach", head)
        Path("specs/archive/sample/.spec-receipt.json").unlink()
        d.git("commit", "-qam", "docs(spec): remove receipt")
        bad = d.git("rev-parse", "HEAD")
        self.assertFalse(q.independent(data, d.paths(base, bad), head=bad))

    def test_verified_archive_cannot_rewrite_existing_or_control_rules(self):
        for change in (("ADDED", "workflow.ios-task", "修订控制流程"),
                       ("MODIFIED", "navigation.old", "修订公共规则")):
            with self.subTest(change=change):
                head, data = self.signed(change[0].lower(), [SWIFT], archive=change)
                verify_objects(data["base"], head)
                self.assertFalse(q.independent(data, d.paths(data["base"], head), head=head))

    def test_non_merge_gap_and_lost_anchor(self):
        a = self.land(*self.signed("deploy", ["services/api/main.go"], "--deploy"))
        self.api.add(a)
        self.api.add(a, q.ECS, None)
        d.git("commit", "--allow-empty", "-qm", "unmanaged")
        bad = d.git("rev-parse", "HEAD")
        self.api.add(self.land(*self.signed("doc", [DOC])))
        ledger = self.read()
        self.assertEqual(ledger.gaps[0][0], bad)
        self.assertEqual(ledger.pending[0].sha, a)
        with self.assertRaises(ValueError):
            ledger.owner(a, "ecs")
        self.assertTrue(self.read(replace(self.policy, anchor=D)).gaps)
        with patch.object(q, "HISTORY_LIMIT", 2):
            self.assertTrue(self.read().gaps)


class LedgerTest(unittest.TestCase):
    def setUp(self):
        self.api = History()
        self.actions = History()
        self.rows = {A: record(A, ANCHOR, android=True)}
        self.api.add(A, result=None, android=True)

    def read(self, policy=POLICY, **kwargs):
        with patch.object(q, "first_parent", return_value=list(self.rows)), \
                patch.object(q, "_record", side_effect=lambda api, sha, _: deepcopy(self.rows[sha])):
            return q.rebuild(self.api, policy, self.api.main, "signers", **kwargs)

    def final(self, policy=POLICY, *, data=None):
        controller = Mock(api=self.api, actions_api=self.actions, base=self.api.main, signers="signers")
        with patch.object(q, "first_parent", return_value=list(self.rows)), \
                patch.object(q, "_record", side_effect=lambda api, sha, _: deepcopy(self.rows[sha])), \
                patch.object(q, "regular_delta", return_value=True), \
                patch.object(q, "live_policy", return_value=policy):
            return q.final_candidate(controller, self.read(policy), B, data or record(B, self.api.main).data, [DOC])

    def test_only_original_worker_can_ignore_waiting_independent_successors(self):
        self.rows[B] = record(B, A, separate=True)
        self.api.main = B
        _, b_jobs = self.api.add(B, result=None)
        b_jobs.pop(-2)
        self.assertTrue(self.read().gaps)
        drain = replace(POLICY, mode="drain")
        self.assertEqual(self.read(drain, continuing=A).owner(A, "android").sha, A)
        self.assertEqual(self.read(drain, initiating=A, continuing=A).owner(A, "android").sha, A)
        with self.assertRaises(ValueError):
            self.read(replace(drain, stopped=frozenset([B])), continuing=A).owner(A, "android")
        self.rows[B].separate = False
        with self.assertRaises(ValueError):
            self.read(continuing=A).owner(A, "android")
        self.rows[B] = record(B, A, ecs=True, separate=True)
        with self.assertRaises(ValueError):
            self.read(continuing=A).owner(A, "android")

    def test_replacement_success_survives_rebuild_without_erasing_original_failure(self):
        self.api.add(A, result="failure", android=True)
        fix = self.rows[D] = record(D, A, android=True)
        self.api.main = D
        policy = replace(POLICY, stopped=frozenset([A]), replacement=A + ":" + fix.head)
        self.api.add(D, android=True, result=None)
        follow = record(B, D, android=True)
        self.assertFalse(self.read(policy).candidate(follow.head, follow.data, [DOC]))
        _, jobs = self.api.add(D, android=True, attempt=2)
        data = dict(sha=D, version="1.5.12", code=162, previous="v1.5.11",
                    changes=["发布修复"], text="发布修复", sha256=APK)
        with patch.object(release, "metadata", return_value=data):
            for _ in range(2):
                ledger = self.read(policy)
                self.assertTrue(ledger.clear)
                self.assertTrue(ledger.candidate(follow.head, follow.data, [DOC]))
                self.assertTrue(ledger.manual_allowed(D))
                old = ledger.records[0]
                self.assertEqual(old.replaced_by, D)
                self.assertIn("失败", old.describe())
                self.assertIn("替代已完成", old.describe())
                self.assertFalse(old.settled)
                with self.assertRaises(ValueError):
                    ledger.owner(A, "android")
            self.assertTrue(self.read(replace(policy, replacement="")).gaps)
            self.assertTrue(self.read(replace(policy, replacement=A + ":" + C)).gaps)
            self.rows[B] = follow
            self.api.main = B
            self.api.add(B, android=True, result=None)
            self.assertEqual(self.read(policy).owner(B, "android").sha, B)
            with patch.dict(jobs[-1], steps=[]):
                broken = self.read(policy)
                self.assertTrue(broken.gaps)
                self.assertNotIn("替代已完成", broken.records[0].describe())
                with self.assertRaises(ValueError):
                    broken.owner(B, "android")
            self.assertEqual(self.read(policy).owner(B, "android").sha, B)

    def test_stopped_permit_failure_only_allows_bound_completed_replacement(self):
        for lane, gate in (("android", "publish / permit-draft / authorize"),
                           ("android", "publish / public / recheck / observe"),
                           ("ecs", "permit-image / authorize"), ("ecs", "recheck-deploy / observe")):
            with self.subTest(gate=gate):
                self.api = History()
                targets = {lane: True}
                self.rows[A] = record(A, ANCHOR, **targets)
                if lane == "ecs":
                    self.api.add(A)
                workflow = q.CI if lane == "android" else q.ECS
                run, jobs = self.api.add(A, workflow, None, android=True)
                jobs[-1]["name"] = gate
                self.assertTrue(self.final())
                fix = record(D, A, **targets)
                policy = replace(POLICY, stopped=frozenset([A]), replacement=A + ":" + fix.head)
                self.assertFalse(self.read(policy).candidate(fix.head, fix.data, [DOC]))
                run.update(status="completed", conclusion="failure")
                jobs[-1].update(status="completed", conclusion="failure")
                self.assertTrue(self.read().gaps)
                self.assertFalse(self.final())
                self.assertTrue(self.read(policy).candidate(fix.head, fix.data, [DOC]))
                self.assertFalse(self.read(policy).candidate(B, fix.data, [DOC]))
                for change in (dict(name="Unknown"), dict(status="in_progress"), dict(conclusion="cancelled"),
                               dict(name="permit-deploy / authorize" if lane == "android"
                                    else "publish / public / recheck / observe")):
                    with patch.dict(jobs[-1], change):
                        self.assertFalse(self.read(policy).candidate(fix.head, fix.data, [DOC]))

    def test_non_production_or_waiting_job_is_not_proof_of_a_writer_in_flight(self):
        self.assertTrue(self.final())
        jobs = self.api.jobs[1]
        for change in (dict(name="Unexpected"), dict(status="completed", conclusion="skipped"),
                       dict(status="completed", conclusion="success"), dict(status="completed"),
                       dict(status="waiting"), dict(status="queued", conclusion="failure")):
            with patch.dict(jobs[-1], change):
                self.assertFalse(self.final(), change)
        jobs.pop()
        self.assertFalse(self.final())

    def test_early_merge_rechecks_environment_for_each_pending_lane(self):
        self.rows[A] = record(A, ANCHOR, android=True, ecs=True)
        ecs, _ = self.api.add(A, q.ECS, None)
        with patch.object(self.api, "request", wraps=self.api.request) as requests:
            self.assertTrue(self.final())
            observed = {c.args[0] for c in requests.call_args_list}
            for lane in ("ecs", "android"):
                self.assertIn("environments/" + lane + "-production", observed)
            self.assertIn(f"actions/runs/{ecs['id']}/pending_deployments", observed)
        for attr, value in (("protection", [{"type": "required_reviewers"}]),
                            ("protection", [{"type": "wait_timer"}]),
                            ("approvals", [{"state": "rejected"}]), ("pending", [{"environment": {}}])):
            with patch.object(self.api, attr, value):
                self.assertFalse(self.final(), attr)
        with patch.object(self.api, "remaining", None):
            self.assertFalse(self.final())
        with patch.object(self.api, "remaining", 1):
            self.assertFalse(self.final())
        with patch("delivery_permit.environment_state", return_value=None):
            self.assertFalse(self.final())

    def test_production_budget_history_and_recovery_reserve(self):
        skip = record(B, A)
        with patch.object(q, "HISTORY_LIMIT", 2), patch.object(q, "regular_delta", return_value=True):
            ledger = self.read()
            self.assertFalse(ledger.candidate(B, skip.data, [DOC]))
            self.assertEqual(ledger.owner(A, "android").sha, A)
            self.api.add(A, result="failure", android=True)
            fix = record(D, A, android=True)
            policy = replace(POLICY, stopped=frozenset([A]), replacement=A + ":" + fix.head)
            self.assertTrue(self.read(policy).candidate(fix.head, fix.data, [DOC]))
        with patch.object(q, "HISTORY_LIMIT", 1):
            self.assertFalse(self.read(policy).candidate(fix.head, fix.data, [DOC]))
        with patch.object(self.api, "remaining", 1):
            self.assertTrue(self.read(initiating=A, continuing=A).gaps)
            self.assertTrue(self.read(continuing=A).gaps)
        with patch.object(self.api, "remaining", None):
            self.assertTrue(self.read(continuing=A).gaps)
        self.assertFalse(self.read(initiating=A, continuing=A).gaps)
        self.assertFalse(self.read(continuing=A).gaps)
        # One more than a complete replay can still be far short of the
        # separate create, APK, checksum and release.json operations.
        with patch.object(self.api, "remaining", 420):
            self.assertTrue(self.read(initiating=A, continuing=A).gaps)
            self.assertFalse(self.read(continuing=A).gaps)
        self.rows.clear()
        previous = ANCHOR
        for n in range(20):
            sha = f"{n+1:040x}"
            self.rows[sha] = record(sha, previous, separate=True)
            previous = sha
            self.api.add(sha)
        self.api.main = previous
        ledger = self.read()
        self.assertTrue(ledger.clear)
        self.assertFalse(ledger.candidate(C, record(C, previous, android=True, ecs=True).data, [DOC]))
        self.assertTrue(ledger.candidate(C, record(C, previous).data, [DOC]))

    def test_manual_preflight_and_single_stage_have_distinct_budgets(self):
        self.rows[A] = record(A, ANCHOR)
        self.api.add(A)
        for preview in (True, False):
            args = dict(manual_run=33, preview_tip=preview)
            self.assertTrue(self.read(manual_start=True, **args).manual_allowed(A))
            with patch.object(self.api, "remaining", 120):
                self.assertFalse(self.read(manual_start=True, **args).manual_allowed(A))
                self.assertTrue(self.read(**args).manual_allowed(A))
            with patch.object(self.api, "remaining", 1):
                self.assertFalse(self.read(**args).manual_allowed(A))

    def test_final_candidate_uses_actions_quota_not_installation_quota(self):
        self.api.remaining = 4999
        # A + independent B costs 14 API reads per full pass. Reserve 48
        # non-history calls for a live stage and 8 for B's own preflight.
        self.actions.remaining = 70
        with patch.object(self.actions, "request", wraps=self.actions.request) as request:
            self.assertTrue(self.final())
            request.assert_called_once_with("commits/main")
        for remaining in (None, 69, 0, True, "1000"):
            with patch.object(self.actions, "remaining", remaining):
                self.assertFalse(self.final())
        with patch.object(self.actions, "main", C):
            self.assertFalse(self.final())
        with patch.object(self.actions, "repo", "other/owner"):
            self.assertFalse(self.final())
        self.api.add(A, result="failure", android=True)
        self.assertFalse(self.final())
        self.actions.remaining = 1000
        self.assertTrue(self.final())
        self.rows[A] = record(A, ANCHOR)
        self.api.add(A)
        production = record(B, A, android=True).data
        self.actions.remaining = 300
        self.assertFalse(self.final(data=production))
        self.assertTrue(self.final())
        self.actions.remaining = 1000
        self.assertTrue(self.final(data=production))

    def test_unreadable_chain_does_not_report_a_zero_balance(self):
        with patch.object(q, "first_parent", side_effect=ValueError("unknown")):
            ledger = q.rebuild(self.api, POLICY, A, "signers")
        notify = Mock()
        q.notify_ledger(ledger, notify)
        self.assertIn("未结总数未知", notify.call_args.args[2])
        self.assertFalse(ledger.clear)

    def test_intermediate_gap_does_not_claim_an_authorized_replacement_succeeded(self):
        self.api.add(A, result="failure", android=True)
        fix = self.rows[D] = record(D, B, android=True)
        policy = replace(POLICY, stopped=frozenset([A]), replacement=A + ":" + fix.head)
        self.api.main = D
        self.api.add(D, android=True)
        data = dict(sha=D, version="1.5.12", code=162, previous="v1.5.11",
                    changes=["发布修复"], text="发布修复", sha256=APK)
        with patch.object(q, "first_parent", return_value=[A, B, D]), \
                patch.object(q, "_record", side_effect=lambda api, sha, _: deepcopy(self.rows[sha])), \
                patch.object(release, "metadata", return_value=data):
            missing = q.rebuild(self.api, policy, D, "signers")
            self.assertEqual(missing.gaps[0][0], B)
            self.assertFalse(missing.records[0].replacement_verified)
            self.assertFalse(missing.clear)
            self.rows[B] = record(B, A, separate=True)
            self.api.add(B)
            restored = q.rebuild(self.api, policy, D, "signers")
            self.assertTrue(restored.records[0].replacement_verified)
            self.assertTrue(restored.clear)

    def test_live_policy_requires_both_current_production_destinations(self):
        live = dict(DELIVERY_SIGNERS="trusted", DELIVERY_MODE="merge", DELIVERY_APP_ID="1",
                    DELIVERY_QUEUE_MODE="isolate", DELIVERY_QUEUE_ANCHOR=ANCHOR,
                    ECS_HOST_KEY="ssh-ed25519 example", KIRASTREAM_API_URL="https://example.invalid")
        env = dict(live, PATH="/usr/bin", GITHUB_REPOSITORY=fixture.REPO, GITHUB_REF="refs/heads/main")
        env["API_URL"] = env.pop("KIRASTREAM_API_URL")
        with patch.dict(os.environ, env, clear=True), patch.object(q, "_control_key", "fixture"), \
                patch.object(q.subprocess, "run") as read:
            read.return_value = Mock(returncode=0, stdout=json.dumps(live).encode())
            self.assertEqual(q.live_policy(), POLICY)
            for name in ("ECS_HOST_KEY", "KIRASTREAM_API_URL"):
                for value in (None, "", "different"):
                    changed = dict(live)
                    if value is None:
                        changed.pop(name)
                    else:
                        changed[name] = value
                    read.return_value.stdout = json.dumps(changed).encode()
                    with self.assertRaises(ValueError):
                        q.live_policy()
                local = "API_URL" if name == "KIRASTREAM_API_URL" else name
                read.return_value.stdout = json.dumps(dict(live, **{name: ""})).encode()
                with patch.dict(os.environ, {local: ""}), self.assertRaises(ValueError):
                    q.live_policy()

    def test_paths_and_declared_impact(self):
        good = record(B, A).data
        for p in [SWIFT, DOC, "apps/android/desktop-macos/src/main/kotlin/app/Player.kt",
                  "apps/android/desktop-windows/src/main/kotlin/app/Player.kt", "apps/admin/src/page.tsx"]:
            self.assertTrue(q.independent(good, [p]), p)
        self.assertFalse(q.independent(good, ["apps/web/src/page.tsx"]))
        for other in ("apps/android/core-music/src/commonMain/F.kt", "apps/android/settings.gradle.kts",
                      "services/api/x", "deploy/docker-compose.ecs.yml", "Makefile", "new/x",
                      ".agents/scripts/a.py", ".github/workflows/ci.yml", "specs/archive/old/plan.md",
                      "specs/archive/sample/plan.md", "specs/archive/sample/.spec-receipt.json",
                      "README.md/../../Makefile", "apps/ios/Sources/../script.swift"):
            self.assertFalse(q.independent(good, [SWIFT, other]), other)
        self.assertFalse(q.independent(good, []))
        for extra in [dict(policy="patch"), dict(deploy=True), dict(control=True)]:
            self.assertFalse(q.independent(dict(good, **extra), [SWIFT]))

    def test_changed_job_identity_and_incomplete_preflight(self):
        run, jobs = self.api.add(A, android=True, attempt=2, result=None)
        self.assertFalse(self.read().gaps)
        for field, bad in [("head_sha", C), ("id", 0), ("run_attempt", 1), ("run_id", 1),
                           ("name", q.PRE), ("conclusion", "failure")]:
            with patch.dict(jobs[0], {field: bad}):
                self.assertTrue(self.read().gaps, field)
        for field, bad in [("head_sha", C), ("head_branch", "other"), ("event", "pull_request"),
                           ("path", ".github/workflows/ci-ios.yml"), ("workflow_id", 33),
                           ("head_repository", dict(full_name="other/repo"))]:
            with patch.dict(run, {field: bad}):
                self.assertTrue(self.read().gaps, field)
        jobs.pop(-2)
        self.assertTrue(self.read().gaps)
        with patch.object(self.api, "pages", side_effect=RuntimeError("truncated")):
            self.assertTrue(self.read().gaps)

    def test_manual_dispatch_paths_and_push_workflow_identity(self):
        run = self.api.runs[(A, q.CI)][0]
        ci = ".github/workflows/ci.yml"
        path = ".github/workflows/deploy-backend.yml"
        manual = dict(id=999, event="workflow_dispatch", head_sha=A, repository=dict(full_name=self.api.repo))
        for suffix in ("", "@main", "@refs/heads/main", "@" + A):
            with self.subTest(suffix=suffix):
                self.assertEqual(q.workflow_path(path + suffix, A), path)
                with patch.dict(run, path=ci + suffix):
                    self.assertTrue(self.final())
                self.api.manual = [dict(manual, path=path + suffix)]
                self.assertFalse(self.final())
                self.assertFalse(q.active_manual(self.api, current_run=999))
                self.api.manual.clear()
        for invalid in (path + "@" + B, path + "@main@main", path + "@refs/tags/main", path + "@",
                        path + "@feature", "other/" + path, None):
            with self.subTest(invalid=invalid):
                with self.assertRaises(ValueError):
                    q.workflow_path(invalid, A)
                self.api.manual = [dict(manual, path=invalid)]
                self.assertFalse(self.final())
                self.assertEqual([r.sha for r in self.read().pending], [A])
        self.api.manual = [dict(manual, path=".github/workflows/android-preview.yml@main")]
        self.assertTrue(self.final())
        self.api.manual = [dict(manual, path=".github/workflows/unclassified.yml")]
        self.assertFalse(self.final())

    def test_manual_release_can_write_even_when_an_unsigned_build_was_expected(self):
        event = dict(id=91, event="workflow_dispatch", head_sha=A, repository=dict(full_name=self.api.repo))
        for name in ("ios", "macos", "windows", "web"):
            for prefix in (["ci", "release"] if name != "web" else ["release"]):
                row = dict(event, path=f".github/workflows/{prefix}-{name}.yml@main")
                with patch.object(self.api, "pages",
                                  side_effect=lambda path, key: [row] if path.endswith("=waiting") else []):
                    self.assertEqual(q.active_manual(self.api), prefix == "release")

    def test_manual_start_during_reverse_scan_is_not_lost(self):
        path = ".github/workflows/release-android.yml@main"
        manual = dict(id=999, event="workflow_dispatch", head_sha=A, repository=dict(full_name=self.api.repo),
                      path=path)
        calls = []

        def transitions(path, _key):
            calls.append(path)
            current = "queued" if len(calls) == 1 else "in_progress"
            return [manual] if path.endswith("status=" + current) else []

        with patch.object(self.api, "pages", side_effect=transitions):
            self.assertTrue(q.active_manual(self.api))

    def test_interrupted_manual_read_keeps_known_pending_tasks(self):
        with patch.object(q, "active_manual", side_effect=IncompleteRead(b"")):
            ledger = self.read()
            self.assertTrue(ledger.gaps)
            self.assertFalse(self.final())
            self.assertEqual([r.sha for r in ledger.pending], [A])

    def test_missing_writer_fields_do_not_hide_the_original_run(self):
        writer = self.api.jobs[1][-1]
        for field in ("status", "conclusion"):
            with self.subTest(field=field), patch.dict(writer, steps=1):
                del writer[field]
                ledger = self.read()
                self.assertTrue(ledger.gaps)
                self.assertFalse(self.final())
                notify = Mock()
                q.notify_ledger(ledger, notify)
                self.assertEqual(notify.call_count, 2)
                self.assertIn("/actions/runs/1/attempts/1", notify.call_args_list[0].args[2])
                self.assertIn("交付历史不完整", notify.call_args.args[2])

    def test_public_recovery_is_distinct_from_stopped_and_unverified_results(self):
        _, jobs = self.api.add(A, result="failure", android=True)
        writer = jobs[-1]
        writer.update(name="publish / prepare / execute",
                      steps=[job("Verify public assets before OTA"), job("Prepare OTA and check local API", "failure")])
        ledger = self.read()
        self.assertIn("制品已公开", ledger.records[0].describe())
        self.assertIn("恢复 OTA", ledger.records[0].describe())
        writer["steps"][0].update(conclusion="skipped")
        self.assertNotIn("制品已公开", self.read().records[0].describe())
        stopped = self.read(replace(POLICY, stopped=frozenset([A])))
        notify = Mock()
        q.notify_ledger(stopped, notify)
        text = notify.call_args.args[2]
        self.assertIn("已停止", text)
        self.assertNotIn("恢复缺步", text)

    def test_real_notification_dedup_during_path_and_attempt_transitions(self):
        from delivery_controller import Controller
        comments = []
        api = Mock(repo=self.api.repo)
        api.request.return_value = {"sha": A}
        with patch.dict(os.environ, DELIVERY_BOT="trusted", DELIVERY_MAINTAINER="maintainer"), \
                patch.object(d, "git", return_value=A):
            controller = Controller(api)
        api.pages.return_value = comments
        api.request.side_effect = lambda path, method, data: comments.append(dict(user=dict(login=controller.bot), **data))
        run = self.api.runs[(A, q.CI)][0]
        jobs = self.api.jobs[run["id"]]
        jobs[-1]["name"] = "publish / draft / execute"
        for number, step in ((1, "Ready for Attach original APK"), (1, "Attach original APK"),
                             (1, "Attach original checksum"), (2, "Attach original checksum")):
            run["run_attempt"] = number
            for j in jobs:
                j["run_attempt"] = number
            jobs[-1]["steps"] = [job(step, None)]
            for _ in range(2):
                q.notify_ledger(self.read(), controller.notify)
        self.assertEqual(len(comments), 4)
        self.assertIn("写入前核对", comments[0]["body"])
        self.assertIn("上传 APK", comments[1]["body"])
        self.assertIn("/attempts/2", comments[-1]["body"])

    def test_distinct_progress_actions_and_attempts_have_distinct_notifications(self):
        jobs = self.api.jobs[1]
        jobs[-1].update(status="completed", conclusion="success")
        current = dict(jobs[-1], id=399, status="in_progress", conclusion=None)
        jobs.append(current)
        messages = set()
        for stage, step, label in (
                ("draft", "Reserve private draft", "创建草稿"),
                ("draft", "Attach original APK", "上传 APK"),
                ("draft", "Attach original checksum", "上传校验和"),
                ("draft", "Attach original metadata", "上传版本说明"),
                ("public", "Verify immutable draft and publish", "公开制品"),
                ("prepare", "Prepare OTA and check local API", "准备 OTA"),
                ("confirm", "Confirm OTA after public and local checks", "确认 OTA")):
            current.update(name=f"publish / {stage} / execute", steps=[job(step, None)])
            for _ in range(2):
                ledger = self.read()
                self.assertFalse(ledger.gaps)
                message = ledger.records[0].describe()
                self.assertIn(label, message)
                self.assertIn("等待原运行", message)
                self.assertNotIn("恢复缺步", message)
                self.assertIn("/actions/runs/1/attempts/1", message)
                q.notify_ledger(ledger, lambda *row: messages.add(row))
        self.assertEqual(len(messages), 7)
        current["steps"] = [job("unknown @name <unsafe>", None)]
        self.assertNotIn("unsafe", self.read().records[0].describe())
        current.update(status="completed", conclusion="failure", steps=[job("Confirm OTA after public and local checks", "failure")])
        self.api.runs[(A, q.CI)][0].update(status="completed", conclusion="failure")
        for attempt in (1, 2):
            self.api.runs[(A, q.CI)][0]["run_attempt"] = attempt
            for j in jobs:
                j["run_attempt"] = attempt
            ledger = self.read()
            message = ledger.records[0].describe()
            self.assertIn("确认 OTA", message)
            self.assertIn("失败", message)
            self.assertIn("勿重发", message)
            self.assertIn("/actions/runs/1/attempts/" + str(attempt), message)
            q.notify_ledger(ledger, lambda *row: messages.add(row))
        self.assertEqual(len(messages), 9)

    def test_label_every_protected_push_operation_including_ready_and_observer(self):
        import delivery_current
        import delivery_permit
        for stage, requests in delivery_current.REQUESTS.items():
            lane = delivery_permit.lane_for(stage)
            activity = q.ANDROID_ACTIVITY if lane == "android" else q.ECS_ACTIVITY
            for request, operation in requests:
                with self.subTest(stage=stage, request=request):
                    writer, guard, _ = delivery_current.names(dict(stage=stage, event="push"), request)
                    self.assertIn(writer, activity)
                    self.assertIn(guard, activity)
                    self.assertIn(operation, q.OPERATIONS)
                    dest = job(writer, None)
                    run = q.Run(1, 1, "in_progress", None, {guard: job(guard, None), writer: dest}, self.api.repo)
                    labels = {run.activity(lane)}
                    for step in ("Ready for " + operation, operation):
                        dest["steps"] = [job(step, None)]
                        labels.add(run.activity(lane))
                    self.assertEqual(len(labels), 3)

    def test_same_public_read_in_different_stages_keeps_its_stage(self):
        writer = self.api.jobs[1][-1]
        writer["steps"] = [job("Verify public assets before OTA", None)]
        for stage, label in (("prepare", "准备 OTA"), ("confirm", "确认 OTA")):
            writer["name"] = f"publish / {stage} / execute"
            text = self.read().records[0].describe()
            self.assertIn(label, text)
            self.assertIn("回验公开制品", text)

    def test_deploy_only_reports_current_action_without_android_recovery(self):
        self.rows[A] = record(A, ANCHOR, ecs=True)
        self.api.add(A)
        _, jobs = self.api.add(A, q.ECS, result="failure", attempt=3)
        for name, label in (("build-image", "构建镜像"), ("push-image", "推送镜像"),
                            (q.BUILD, "部署和健康核验")):
            jobs[-1].update(name=name, steps=[])
            text = self.read().records[0].describe()
            self.assertIn("ECS", text)
            self.assertIn(label, text)
            self.assertIn("失败", text)
            self.assertIn("/actions/runs/3/attempts/3", text)
            self.assertNotIn("Android", text)
            self.assertNotIn("发包", text)

    def test_stop_replacement_after_two_successors(self):
        self.api.add(A, result="failure", android=True)
        self.rows[B] = record(B, A, separate=True)
        self.rows[C] = record(C, B, separate=True)
        self.api.add(B)
        self.api.add(C)
        self.api.main = C
        fix = record(D, C, android=True)
        pol = replace(POLICY, stopped=frozenset([A]), replacement=A + ":" + fix.head)
        ledger = self.read(pol)
        self.assertTrue(ledger.candidate(fix.head, fix.data, [DOC]))
        self.assertFalse(ledger.candidate(B, fix.data, [DOC]))
        self.assertFalse(ledger.candidate(fix.head, dict(fix.data, base=A), [DOC]))
        self.assertFalse(ledger.candidate(fix.head, record(D, C).data, [DOC]))
        with self.assertRaises(ValueError):
            ledger.owner(A, "android")
        self.rows[D] = fix
        self.api.main = D
        self.api.add(D, android=True, result=None)
        new = self.read(pol)
        self.assertEqual(new.records[0].replaced_by, D)
        self.assertEqual(new.owner(D, "android").sha, D)
        self.assertFalse(new.records[0].settled)
        self.rows[B].separate = False
        self.assertTrue(self.read(pol).gaps)

    def test_ecs_only_manual_and_mismatched_receipt(self):
        self.rows[A] = record(A, ANCHOR, ecs=True)
        self.api.add(A)
        for result in [None, "failure"]:
            self.api.add(A, q.ECS, result)
            ledger = self.read()
            self.assertEqual(ledger.owner(A, "ecs").targets, {"ecs"})
            self.assertFalse(ledger.manual_allowed(A))
            with patch.object(q, "regular_delta", return_value=True):
                self.assertTrue(ledger.candidate(B, record(B, A).data, [SWIFT]))
                self.assertFalse(ledger.candidate(C, record(C, A, ecs=True).data, [SWIFT]))
        self.api.add(B, q.ECS)
        self.assertFalse(self.read().clear)
        self.api.main = B
        self.rows[B] = record(B, A, separate=True)
        self.api.add(B)
        self.assertFalse(self.read().manual_allowed(B))
        _, jobs = self.api.add(A, q.ECS)
        self.assertTrue(self.read().manual_allowed(B))
        self.api.manual.append(dict(id=999, event="workflow_dispatch", repository=dict(full_name=self.api.repo),
                                    path=".github/workflows/release-android.yml"))
        self.assertFalse(self.read().manual_allowed(B))
        self.assertTrue(self.read(manual_run=999).manual_allowed(B))
        jobs[-1]["steps"][0]["conclusion"] = "skipped"
        self.assertTrue(self.read().gaps)

    def test_history_keeps_actual_release_and_missing_receipt(self):
        self.rows[D] = record(D, A, android=True)
        self.api.main = D
        _, a_jobs = self.api.add(A, android=True)
        self.api.add(D, android=True)
        data = dict(sha=A, version="1.5.12", code=162, previous="v1.5.11",
                    changes=["发布修复"], text="发布修复", sha256=APK)
        with patch.object(release, "metadata", side_effect=lambda tag, published_sha: dict(data, sha=published_sha)), \
                patch.object(release, "latest", side_effect=AssertionError):
            ledger = self.read()
            self.assertTrue(ledger.clear)
            self.assertIn("已完成，已由", ledger.records[0].describe())
            with self.assertRaises(ValueError):
                ledger.owner(A, "android")
            a_jobs[-1]["steps"] = []
            broken = self.read()
            self.assertTrue(broken.gaps)
            self.assertIn("android", broken.records[0].outstanding)
            self.assertFalse(broken.records[0].replaced_by)

    def test_lock_and_policy_defaults(self):
        self.assertEqual(q.Policy.read({}).mode, "off")
        self.assertEqual(q.Policy.read({"DELIVERY_QUEUE_ANCHOR": ANCHOR}).mode, "drain")
        for mode in ("off", "observe", "drain", ""):
            policy = q.Policy.read(dict(DELIVERY_QUEUE_MODE=mode, DELIVERY_QUEUE_ANCHOR=A,
                                        DELIVERY_QUEUE_OBSERVE_ANCHOR=B))
            self.assertTrue(policy.enforced)
            self.assertEqual((policy.mode, policy.anchor), ("drain", A))
        for values in [{"DELIVERY_QUEUE_MODE": "isolate"}, {"DELIVERY_QUEUE_MODE": "oops"},
                       {"DELIVERY_QUEUE_MODE": "observe"},
                       {"DELIVERY_QUEUE_ANCHOR": A, "DELIVERY_REPLACEMENT": A + ":" + B}]:
            with self.assertRaises(ValueError):
                q.Policy.read(values)
        controller = Mock(api=self.api, base=A)
        with patch.dict(os.environ, DELIVERY_QUEUE_MODE="observe", DELIVERY_QUEUE_ANCHOR="",
                        DELIVERY_QUEUE_OBSERVE_ANCHOR=ANCHOR), \
                patch.object(q, "rebuild", return_value=self.read()):
            self.assertIsNone(q.plan_controller(controller))
            controller.notify.assert_not_called()
        with patch.dict(os.environ, DELIVERY_QUEUE_MODE="observe", DELIVERY_QUEUE_ANCHOR=ANCHOR), \
                patch.object(q, "first_parent", return_value=[A]), \
                patch.object(q, "_record", return_value=deepcopy(self.rows[A])):
            ledger = q.plan_controller(controller)
            self.assertEqual(ledger.policy.mode, "drain")
            self.assertEqual([r.sha for r in ledger.pending], [A])
            controller.notify.assert_called_once()
