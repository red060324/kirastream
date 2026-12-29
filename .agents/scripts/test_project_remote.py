"""Offline version and privacy checks for the read-only GitHub adapter."""
from copy import deepcopy
import unittest
from unittest.mock import patch

from project_status import scan
from test_project_fixture import LocalRepo, write
from workspace_git import Repository, Unavailable, digest
import workspace_remote as service

HEAD = "a" * 40
BASE = "b" * 40
OTHER = "c" * 40
ORIGIN = {"full_name": service.REPO}
BRANCH = "feat/from-remote"
PULL = {
    "number": 85, "state": "open", "head": {"sha": HEAD, "ref": BRANCH, "repo": ORIGIN},
    "base": {"sha": BASE, "ref": "main", "repo": ORIGIN}, "labels": [{"name": "release:skip"}],
    "draft": False, "mergeable": False, "created_at": "2026-01-01T00:00:00Z", "merged": False
}
RUN = {
    "id": 400, "run_attempt": 1, "head_repository": ORIGIN, "head_branch": BRANCH,
    "head_sha": HEAD, "event": "pull_request", "path": ".github/workflows/ci.yml",
    "status": "completed", "conclusion": "success", "pull_requests": [PULL],
    "created_at": "2026-01-02T00:00:00Z", "display_title": f"PR 85 {HEAD} {BASE} release:skip",
}
CHECK = {"id": 555, "head_sha": HEAD, "app": {"id": 990}, "status": "completed",
         "name": service.GATE, "conclusion": "action_required"}


class Response:
    def __init__(self):
        self.main = BASE
        self.pull = deepcopy(PULL)
        self.runs = [deepcopy(RUN)]
        self.checks = [deepcopy(CHECK)]
        self.requests = []
        self.change = None
        self.extra = []

    def get(self, path):
        self.requests.append(path)
        if self.requests.count(path) == 2 and self.change:
            self.change(self, path)
        if path == "commits/main":
            return {"sha": self.main}
        if path.startswith("pulls?"):
            return deepcopy([self.pull] + self.extra)
        if path == "pulls/85":
            return deepcopy(self.pull)
        if path.startswith("actions/runs?"):
            return {"workflow_runs": deepcopy(self.runs)}
        if path.startswith("commits/" + HEAD + "/check-runs?"):
            return {"check_runs": deepcopy(self.checks)}
        raise AssertionError(path)

    def report(self, sha=HEAD):
        payload = service.inspect(self.get, {"local": [digest(BRANCH), sha],
                                            "not-sent": [digest("feat/NEVER_OUT"), OTHER]})
        return "\n".join(payload["reports"]["local"]["lines"] + payload["gaps"])


class Remote(unittest.TestCase):
    def test_current_and_reference_results(self):
        """V-4.a/c: inspect current, old, recalculating and clear separately."""
        api = Response()
        api.runs.append(dict(RUN, path=".github/workflows/ci-windows.yml", id=510))
        api.main = OTHER
        stale = api.report()
        self.assertIn("旧基线", stale)
        self.assertNotIn("已确认阻塞", stale)
        self.assertNotIn("当前 success", stale)
        api.main = BASE
        current = api.report()
        for item in ("已确认阻塞", "CI 当前 success", "Windows 当前 success",
                     "交付检查 action_required", "仅供参考"):
            self.assertIn(item, current)
        self.assertNotIn("已授权", current)
        api.pull["mergeable"] = True
        self.assertNotIn("已确认阻塞", api.report())
        api.pull["mergeable"] = None
        self.assertIn("合并状态待核实", api.report())

    def test_merged_or_closed(self):
        """V-4.b: never equate a closed PR or a changed head with a merge."""
        api = Response()
        api.pull["state"] = "closed"
        self.assertIn("已关闭", api.report())
        for bad in ("unknown", True, None, "2025-01-01T00:00:00Z"):
            api.pull.update(merged=True, merged_at=bad)
            self.assertIn("待核实", api.report())
            self.assertNotIn("已合入", api.report())
        api.pull.update(merged=True, merged_at="2026-05-03T00:00:00Z")
        self.assertIn("已合入", api.report())
        self.assertNotIn("已合入", api.report(OTHER))
        self.assertFalse(any("/runs" in path for path in api.requests))

    def test_run_identity(self):
        """V-5.a/b. One dimension changes at a time."""
        for change in (dict(event="push"), dict(head_repository={"full_name": "fork/other"}),
                       dict(head_branch="other"), dict(head_sha=OTHER),
                       dict(created_at="2025-01-01T00:00:00Z"), dict(path="fake/ci.yml"),
                       dict(created_at="2026-01-01T00:30:00+01:00"), dict(created_at=True),
                       dict(created_at="2026-02-30T00:00:00Z"), dict(created_at="zzz"),
                       dict(pull_requests=[dict(PULL, number=93)]),
                       dict(pull_requests=[dict(PULL, base={"sha": OTHER})]),
                       dict(display_title=RUN["display_title"].replace("skip", "patch"))):
            with self.subTest(change=change):
                api = Response()
                api.runs[0].update(change)
                self.assertNotIn("当前 success", api.report())
        api = Response()
        api.pull["head"]["repo"] = {"full_name": "fork/other"}
        self.assertIn("未匹配", api.report())
        api = Response()
        api.extra = [dict(PULL, number=93)]
        self.assertIn("不唯一", api.report())

    def test_latest_attempt_is_required(self):
        """V-5.b/c. Don't fall back to old green, even ahead of a partial rerun."""
        api = Response()
        api.runs.insert(0, dict(RUN, run_attempt=2, conclusion="failure"))
        self.assertIn("当前 failure", api.report())
        api.runs[0]["status"] = "in_progress"
        self.assertIn("当前 in_progress", api.report())
        api.runs += [dict(api.runs[0])]
        self.assertNotIn("当前 in_progress", api.report())
        api.checks += [dict(CHECK, app={"id": 321}, id=556, conclusion="success")]
        self.assertIn("来源待核实", api.report())
        api.checks.clear()
        self.assertIn("未见记录", api.report())
        self.assertIn("远端头不同", api.report(OTHER))

    def test_change_invalidates_only_dependent_results(self):
        """V-6.b/c. Old responses returning out of order cannot overwrite rechecks."""
        for field in ("main", "base", "head", "state", "label", "run", "attempt", "status", "check"):
            with self.subTest(field=field):
                api = Response()

                def change(remote, _):
                    remote.change = None
                    if field == "main":
                        remote.main = OTHER
                    if field in ("base", "head"):
                        remote.pull[field]["sha"] = OTHER
                    if field == "state":
                        remote.pull["state"] = "closed"
                    if field == "label":
                        remote.pull["labels"] = [{"name": "release:major"}]
                    if field == "run":
                        remote.runs.append(dict(RUN, id=401))
                    if field == "attempt":
                        remote.runs[0]["run_attempt"] = 2
                    if field == "status":
                        remote.runs[0]["conclusion"] = "failure"
                    if field == "check":
                        remote.checks[0]["conclusion"] = "success"

                api.change = change
                observed = api.report()
                if field == "check":
                    self.assertIn("当前 success", observed)
                    self.assertIn("记录变化", observed)
                    self.assertNotIn("action_required", observed)
                    self.assertIn("交付检查 success", api.report())
                else:
                    self.assertNotIn("当前 success", observed)
                    if field == "status":
                        self.assertIn("当前 failure", api.report())
                self.assertNotIn("缓存滞后", observed)

    def test_pagination_and_errors(self):
        """V-6.a: no negative inference on a truncated response."""
        data = service.pages(lambda p: [{}] * (100 if "page=1" == p.split("&")[-1] else 1), "pulls")
        self.assertEqual(len(data), 101)
        for reply in (None, "not a list", [None], [{}] * 100):
            with self.assertRaises(Unavailable):
                service.pages(lambda _: reply, "pulls")
        with self.assertRaises(Unavailable):
            service.pages(lambda _: {"total_count": 51, "runs": []}, "runs", "runs")
        with patch.dict("os.environ", {}, clear=True), patch.object(service.shutil, "which", return_value=None):
            self.assertIn("工具", service.attempt(service.worker)[1])

    def test_no_disclosure_or_writes(self):
        """V-13.a/b. Only use remote-known identifiers, even on unexpected responses."""
        api = Response()
        api.report()
        for path in api.requests:
            self.assertRegex(path, service.API)
            for forbidden in ("NEVER_OUT", BRANCH, "local", OTHER):
                self.assertNotIn(forbidden, path)
        api.pull["number"] = "../other/PRIVATEMARK"
        self.assertNotIn("PRIVATEMARK", api.report())
        self.assertNotIn("PRIVATEMARK", str(api.requests))
        with patch.object(service.http.client, "HTTPSConnection") as connect:
            response = connect.return_value.getresponse.return_value.__enter__.return_value
            for code in (302, 401, 403, 429, 500):
                response.status = code
                with self.assertRaises(Unavailable):
                    service.get_client("example")("commits/main")
                self.assertEqual(connect.call_args.args, ("api.github.com",))
                self.assertEqual(connect.return_value.request.call_args.args,
                                 ("GET", "/repos/red060324/kirastream/commits/main"))
                connect.return_value.close.assert_called()
            self.assertEqual(connect.return_value.request.call_count, 5)
            for path in ("https://attacker", "../other", "pulls/abc", "pulls/1\nAuthorization"):
                with self.assertRaises(Unavailable):
                    service.get_client("example")(path)
            self.assertEqual(connect.return_value.request.call_count, 5)

    def test_incomplete_or_ambiguous_remote_records(self):
        """V-5.b, V-6.a. Malformed status and multiply-linked runs cannot supply green."""
        for invalid in [dict(status="success"), dict(status="completed", conclusion=None),
                        dict(pull_requests=[PULL, dict(PULL, number=2)])]:
            api = Response()
            api.runs[0].update(invalid)
            self.assertNotIn("当前 success", api.report())
        api = Response()
        api.pull["mergeable"] = "false"
        self.assertNotIn("已确认阻塞", api.report())
        self.assertIn("待核实", api.report())


class ProgressWithRemote(LocalRepo):
    def test_many_tasks_one_pr_and_merged_with_local_files(self):
        """V-1.a, V-4.b, V-5.c, V-6.a. Integrate a real worktree graph with paged PR data."""
        self.nine()
        branch, sha = "feat/player", self.android
        item = deepcopy(PULL)
        item["head"].update(ref=branch, sha=sha)
        item["base"].update(sha=self.base)
        item["mergeable"] = True
        calls = []

        def get(path):
            calls.append(path)
            if path == "commits/main":
                return {"sha": self.base}
            if path.startswith("pulls?"):
                if path.endswith("page=1"):
                    return [dict(PULL, number=n+100) for n in range(100)]
                return [deepcopy(item)]
            if path == "pulls/85":
                return deepcopy(item)
            if path.startswith("actions/runs?"):
                return {"workflow_runs": [dict(RUN, pull_requests=[item], head_branch=branch,
                                               head_sha=sha, display_title=f"PR 85 {sha} {self.base} release:skip")]}
            if path.startswith(f"commits/{sha}/check-runs?"):
                return {"check_runs": [dict(CHECK, head_sha=sha)]}
            raise AssertionError(path)

        def query(_, works):
            targets = {w.key: [digest(w.entry.branch), w.head] for w in works if w.entry.branch}
            return service.inspect(get, targets)

        with patch.object(service, "query", side_effect=query):
            view = scan(Repository(self.root))
            self.assertIn("工作区 9", view)
            self.assertIn("匹配开放 PR 1", view)
            self.assertEqual(view.count("#85 "), 1)
            self.assertIn("CI 当前 success", view)
            self.assertEqual(calls.count("pulls/85"), 2)
            self.assertTrue(any("page=2" in req for req in calls))
            self.assertNotIn("feat/player", str(calls))
            self.cache(self.merged)
            write(self.player, "apps/admin/new.ts", "pending")
            item.update(state="closed", merged=True, merged_at="2026-05-03T00:00:00Z")
            out = scan(Repository(self.root))
            self.assertRegex(out, r"player#.*独有 0 路径 · 本地 1")
            self.assertRegex(out, r"#85 .*已合入")
            self.assertEqual(out.count("V-1.b@32"), 1)
            item["head"]["sha"] = OTHER
            stale = scan(Repository(self.root))
            self.assertIn("同分支远端头不同", stale)
            self.assertNotIn("已合入", stale)
            self.assertIn("本地 1", stale)
