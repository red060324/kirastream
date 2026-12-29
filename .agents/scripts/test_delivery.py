import os
import re
import subprocess
import tempfile
import unittest
from http.client import IncompleteRead
from pathlib import Path
from unittest.mock import patch, Mock
from urllib.error import HTTPError

import delivery as d
import delivery_controller as c
import delivery_guard as guard
from delivery_api import Api

REPO = "owner/project"


class GitFixture(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(temp.name)
        self.enter = patch.dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        self.enter.start()
        self.addCleanup(self.enter.stop)
        subprocess.check_call(["ssh-keygen","-q","-t","ed25519","-N","","-f","testkey"])
        self.signers = "tester "+Path("testkey.pub").read_text()
        os.mkdir("repo")
        os.chdir("repo")
        d.git("init","-q","-b","main")
        d.git("config","user.name","tester")
        d.git("config","user.email","tester@example.org")
        d.git("commit","-qm","initial","--allow-empty")
        self.base = d.git("rev-parse","HEAD")
        d.git("update-ref","refs/remotes/origin/main",self.base)
        d.git("switch","-c","feat/sample")
        self.source = "apps/android/app/src/main/file"
        Path(self.source).parent.mkdir(parents=True)
        Path(self.source).write_text("example")
        d.git("add",self.source)
        d.git("commit","-qm","fix(ui): 修复列表")
        self.args = ["delivery","--repo",REPO,"--base",self.base,"--task","sample",
                     "--approval","a"*64,"--key",str(Path("../testkey").resolve()),"--evidence","local tests","--merge","--note","修复列表"]
        with patch("sys.argv",self.args):
            d.authorize()
        self.sha = d.git("rev-parse","HEAD")

    def signed(self):
        return d.intent(self.sha,"feat/sample",self.base,REPO,self.signers)

    def merge(self):
        d.git("switch","main")
        d.git("merge","--no-ff","-qm","merged",self.sha)
        return d.git("rev-parse","HEAD")

    def test_ios_workflow_lookup_distinguishes_missing_path_from_bad_tree(self):
        workflow = Path(c.IOS_WORKFLOW_PATH)
        workflow.parent.mkdir(parents=True)
        workflow.write_text("name: independent\n")
        d.git("add", c.IOS_WORKFLOW_PATH)
        d.git("commit", "-qm", "ci(ios): introduce standalone workflow")
        self.assertTrue(c._tree_has_file("HEAD", c.IOS_WORKFLOW_PATH))
        self.assertFalse(c._tree_has_file(self.sha, c.IOS_WORKFLOW_PATH))
        with self.assertRaises(subprocess.CalledProcessError):
            c._tree_has_file("0" * 40, c.IOS_WORKFLOW_PATH)

    def test_bootstrap_must_not_ship(self):
        controller = ".github/workflows/delivery.yml"
        files = [controller,".github/workflows/deploy-backend.yml"]
        with patch.object(d,"paths",return_value=files):
            c.release.bootstrap_check(self.base,self.sha,"skip")
            with self.assertRaises(ValueError):
                c.release.bootstrap_check(self.base,self.sha,"patch")
            for path in ("deploy/docker-compose.ecs.yml","services/api/main.go"):
                with self.subTest(path=path), self.assertRaises(ValueError):
                    files.append(path)
                    c.release.bootstrap_check(self.base,self.sha,"skip")
                files.pop()

    def test_remote_tag_must_resolve_to_approved_commit(self):
        d.git("remote","add","origin",".")
        tag = "v1.5.14"
        with self.assertRaises(ValueError):
            c.release.verify_remote_tag(tag,self.sha)
        d.git("tag",tag,self.base)
        with self.assertRaises(ValueError):
            c.release.verify_remote_tag(tag,self.sha)
        c.release.verify_remote_tag(tag,self.base)
        d.git("tag","-a","v1.6.0","-m","annotated",self.sha)
        c.release.verify_remote_tag("v1.6.0",self.sha)

    def test_signed_identity(self):
        self.assertEqual(self.signed()["notes"],["修复列表"])
        for branch, repo in [("fix/sample",REPO),("feat/sample","owner/other")]:
            with self.assertRaises(ValueError):
                d.intent(self.sha,branch,self.base,repo,self.signers)
        with self.assertRaises((ValueError,subprocess.CalledProcessError)):
            d.intent(self.sha,"feat/sample",self.base,REPO,"invalid")
        msg = d.git("show","-s","--format=%B",self.sha)
        d.git("commit","--allow-empty","-qm",msg)
        with self.assertRaises(subprocess.CalledProcessError):
            d.intent("HEAD","feat/sample",self.base,REPO,self.signers)
        d.git("commit","--allow-empty","-qm","unsigned")
        self.assertIsNone(d.intent("HEAD","feat/sample",self.base,REPO,self.signers))

    def test_merged_signed_tree(self):
        sha = self.merge()
        self.assertEqual(d.merged_intent(sha,REPO,self.signers), self.signed())
        Path(self.source).write_text("other")
        d.git("commit","--amend","-a","--no-edit")
        with self.assertRaises(ValueError):
            d.merged_intent("HEAD",REPO,self.signers)

    def test_backend_required(self):
        Path("services/api").mkdir(parents=True)
        d.git("mv",self.source,"services/api/file")
        d.git("commit","-qm","rename")
        with patch("sys.argv",self.args), self.assertRaises(ValueError):
            d.authorize()

    def test_unavailable_diff_rejects_signing(self):
        with patch("sys.argv",self.args), patch.object(d,"paths",side_effect=subprocess.CalledProcessError(128,"git diff")):
            with self.assertRaises(subprocess.CalledProcessError):
                d.authorize()
        self.assertEqual(d.git("rev-parse","HEAD"),self.sha)
        with self.assertRaises(subprocess.CalledProcessError):
            d.paths(self.base,"unknown-object-for-test")

    def test_deployment_paths_bind_both_sides_of_rename(self):
        cases = [("services/api/file",),("deploy/docker-compose.ecs.yml",),
                 (".github/workflows/deploy-backend.yml",),("services/api/file","apps/android/file"),
                 ("apps/android/file",),("move-out",)]
        for files in cases:
            with self.subTest(files=files):
                if files == ("move-out",):
                    d.git("mv","services/api/file","outside")
                else:
                    for name in files:
                        path = Path(name)
                        path.parent.mkdir(exist_ok=True,parents=True)
                        path.write_text(str(files))
                        d.git("add",name)
                base = d.git("rev-parse","HEAD")
                d.git("update-ref","refs/remotes/origin/main",base)
                d.git("commit","-qm","case")
                args = self.args.copy()+["--control"]
                args[args.index("--base")+1] = base
                needs = files != ("apps/android/file",)
                with patch("sys.argv",args+([] if needs else ["--deploy"])), self.assertRaises(ValueError):
                    d.authorize()
                with patch("sys.argv",args+(["--deploy"] if needs else [])):
                    d.authorize()
                head = d.git("rev-parse","HEAD")
                self.assertEqual(d.intent(head,"feat/sample",base,REPO,self.signers)["deploy"],needs)

    def test_skip_and_tamper(self):
        sha = self.merge()
        pr = dict(head=dict(ref="feat/sample",sha=self.sha),labels=[dict(name="release:skip")],
                  body="## 用户更新说明\n- 修复列表")
        with patch.dict(os.environ, GITHUB_SHA=sha, GITHUB_EVENT_NAME="push", GITHUB_REPOSITORY=REPO,
                        DELIVERY_MODE="merge", DELIVERY_SIGNERS=self.signers, GITHUB_REF="refs/heads/main"), \
                patch.object(c.release,"REPO",REPO),patch.object(c.release,"api",return_value={"sha":sha}), \
                patch.object(c.release,"merged_pr",return_value=pr),patch.object(c.release,"output") as output:
            guard.guard("android")
            output.assert_not_called()
            with self.assertRaises(ValueError):
                guard.guard("ecs")
            with patch.dict(os.environ,DELIVERY_STOPPED=sha),self.assertRaises(ValueError):
                guard.guard("android")
            pr["labels"][0]["name"] = "release:major"
            with self.assertRaises(ValueError):
                guard.guard("android")

    def test_description(self):
        _, body, label = c.describe("feat/sample",self.sha,["file"],self.signed())
        self.assertEqual(label,"release:skip")
        self.assertEqual(c.release.notes(body),["修复列表"])
        self.assertEqual(c.managed("manual\n"+body,body),"manual\n"+body)
        for text in ["manual",body+body,body+"## 用户更新说明"]:
            with self.assertRaises(ValueError):
                c.managed(text,body)

    def test_previous_and_version(self):
        sha = self.merge()
        d.git("tag","v1.5.13",self.base)
        Path(self.source).write_text("menu")
        d.git("commit","-qam","menu")
        data = dict(policy="patch",previous="v1.5.13",code=164,version="1.5.14",
                    notes=["新增菜单"],base=sha,aggregate=d.digest(["修复列表","新增菜单"]))
        with patch.object(c.release,"latest",return_value="v1.5.13"),patch.object(
                c.release,"metadata",return_value=dict(version="1.5.13",code=163)):
            self.assertEqual(d.preview(data,REPO,self.signers,"HEAD"),["修复列表","新增菜单"])
            for mode, version in (("minor","1.6.0"),("major","2.0.0")):
                variant = dict(data,policy=mode,version=version,notes=["修复列表","新增菜单"])
                self.assertEqual(d.preview(variant,REPO,self.signers,"HEAD"),["修复列表","新增菜单"])
            with self.assertRaisesRegex(ValueError,"invalid OTA text"):
                d.preview(dict(data,notes=["字"*1200]),REPO,self.signers,"HEAD")
            for k,v in [("code",165),("version","1.6.0"),("aggregate","wrong"),("previous","v1.5.12")]:
                with self.assertRaises(ValueError):
                    d.preview(dict(data,**{k:v}),REPO,self.signers,"HEAD")


class ApiTests(unittest.TestCase):
    def test_guard(self):
        api = Api(REPO,"fake")
        for path in ("https://other.test","../other","//other.test"):
            with self.assertRaises(ValueError):
                api._build_url(path)
        api._opener.open = Mock(side_effect=HTTPError("https://test",403,"secret",{},None))
        with self.assertRaisesRegex(RuntimeError,"403$"):
            api.request("pulls")

    def test_pages(self):
        api = Api(REPO,"fake")
        api.request = Mock(side_effect=[list(range(100)),[100]])
        self.assertEqual(len(api.pages("pulls?state=open")),101)
        self.assertIn("state=open",api.request.call_args.args[0])
        api.request = Mock(return_value={"total_count":2,"jobs":[1]})
        with self.assertRaises(RuntimeError):
            api.pages("actions/runs/1/jobs","jobs")


class Coordination(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ,DELIVERY_APP_ID="11",DELIVERY_MODE="merge",
                         DELIVERY_EXISTING="{}",DELIVERY_BOOTSTRAP="b"*40,DELIVERY_BOT="trusted",DELIVERY_MAINTAINER="tester")
        env.start()
        self.addCleanup(env.stop)
        self.sha = "a"*40
        self.base = "b"*40
        self.branch = "fix/bug"
        self.records = []
        self.merged = []
        self.pr = None
        self.jobs = [dict(name=name,head_sha=self.sha,status="completed",conclusion="success",
                          run_id=1,run_attempt=1) for name in d.JOBS]
        self.ios_jobs = [dict(id=8848,name=d.IOS_JOB,head_sha=self.sha,status="completed",conclusion="success",
                              run_id=201,run_attempt=1)]
        self.ios_jobs_by_attempt = None
        self.ios_pr_runs = []
        self.ios_main_runs = []
        self.ios_main_jobs_by_attempt = None
        self.ios_pr_queries = 0
        self.ios_main_pages_queries = 0
        self.head_has_ios_workflow = True
        self.ancestors = [self.base]
        self.run_info = dict(id=1,head_sha=self.sha,head_branch=self.branch,head_repository=dict(full_name=REPO),
                             event="pull_request",path=".github/workflows/ci.yml",status="completed",
                             repository=dict(full_name=REPO),
                             conclusion="success",created_at="2026",run_attempt=1,pull_requests=[],
                             display_title=f"PR 8 {self.sha} {self.base} release:skip")
        self.ios_run_info = dict(id=201,head_sha=self.sha,head_branch=self.branch,head_repository=dict(full_name=REPO),
                                 event="pull_request",path=".github/workflows/ci-ios.yml",status="completed",
                                 repository=dict(full_name=REPO),
                                 conclusion="success",created_at="2026",run_attempt=1,pull_requests=[],
                                 display_title=f"PR 8 {self.sha} {self.base}")
        self.info = dict(policy="skip",version=None,evidence="unit tests",notes=[])
        self.api = Mock(repo=REPO)
        self.api.request.side_effect = self.request
        self.api.pages.side_effect = self.pages
        for key, value in (("git",self.base),("paths",["apps/android/app/src/main/App.kt"]),("intent",self.info)):
            p = patch.object(d,key,return_value=value)
            p.start()
            self.addCleanup(p.stop)
        self.controller = c.Controller(self.api)
        d.git.side_effect = self.git_cmd

    def git_cmd(self, *args):
        if args and args[0] == "ls-tree":
            self.assertEqual(args[1:], ("--name-only", "-z", self.sha, "--", c.IOS_WORKFLOW_PATH))
            return c.IOS_WORKFLOW_PATH + "\0" if self.head_has_ios_workflow else ""
        if args and args[0] == "rev-list":
            return "\n".join(self.ancestors)
        if args and args[0] == "merge-base":
            return self.base
        return self.sha

    def pages(self, path, *args):
        if path=="branches":
            return [dict(name=self.branch,commit=dict(sha=self.sha))]
        if path.startswith("pulls?"):
            return [self.pr] if self.pr else []
        if "check-runs" in path:
            return []
        if path.endswith("comments") or path.startswith("issues?"):
            return self.records
        if path.startswith("actions/workflows/ci-ios.yml/runs"):
            if "event=push" in path:
                self.ios_main_pages_queries += 1
            else:
                self.ios_pr_queries += 1
            return list(self.ios_pr_runs)
        if path.startswith("actions/workflows"):
            return [self.run_info]
        if path.startswith(f"actions/runs/{self.ios_run_info['id']}/attempts/") and path.endswith("/jobs"):
            attempt = int(path.split("/attempts/")[1].split("/")[0])
            if self.ios_jobs_by_attempt is not None:
                return self.ios_jobs_by_attempt.get(attempt, [])
            return self.ios_jobs
        if path.startswith(f"actions/runs/{self.ios_run_info['id']}/jobs"):
            raise AssertionError("pr_ready must query attempt-scoped jobs, not bare /jobs")
        if self.ios_main_jobs_by_attempt is not None and "/attempts/" in path and path.endswith("/jobs"):
            parts = path.split("/")
            run_id, attempt = int(parts[2]), int(parts[4])
            if (run_id, attempt) in self.ios_main_jobs_by_attempt:
                return self.ios_main_jobs_by_attempt[(run_id, attempt)]
        if path.endswith("/jobs"):
            return self.jobs
        raise AssertionError(path)

    def request(self,path,method="GET",data=None):
        if path=="commits/main":
            return dict(sha=self.base)
        if path=="branches/main":
            return dict(protected=True)
        if path=="actions/workflows/ci-ios.yml/runs?event=push&branch=main&per_page=20":
            return dict(workflow_runs=[{"repository": {"full_name": REPO}, **run} for run in self.ios_main_runs])
        if path=="pulls":
            self.pr = dict(user=dict(login="trusted[bot]"),draft=False,number=8,body=data["body"],
                           state="open",mergeable=True,created_at="2026",labels=[],
                           head=dict(sha=self.sha,ref=self.branch,repo=dict(full_name=REPO)),
                           base=dict(sha=self.base,ref="main"))
            self.run_info["pull_requests"] = [self.pr]
            self.ios_run_info["pull_requests"] = [self.pr]
            return self.pr
        if path=="issues/8/labels":
            self.pr["labels"] = [dict(name=data["labels"][0])]
        elif path in ("issues/8/comments", "issues"):
            self.records.append(dict(user=dict(login="trusted[bot]"),**data))
        elif path=="pulls/8/merge":
            self.merged.append(data["sha"])
            self.pr["state"]="closed"
            return dict(merged=True)
        elif path=="pulls/8":
            return self.pr
        elif path!="check-runs":
            raise AssertionError(path)

    def test_signal_then_ci(self):
        self.controller.run()
        self.assertEqual(self.pr["labels"],[dict(name="release:skip")])
        self.assertFalse(self.merged)
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged,[self.sha])

    def test_no_signature_and_notification_dedup(self):
        with patch.object(d,"intent",return_value=None):
            for _ in range(3):
                self.controller.run()
        self.assertFalse(self.merged)
        self.assertEqual(len(self.records),1)

    def test_wrong_workflow_same_checks(self):
        self.controller.run()
        self.run_info["path"] = ".github/workflows/other.yml"
        self.controller.run()
        self.assertEqual(self.merged, [])

    def test_shadow_pr_rejects_wrong_newer_identity_before_considering_previous_green(self):
        self.controller.run()
        original = self.api.pages.side_effect
        for fields in (dict(path=self.run_info["path"] + "@main"), dict(head_branch="feat/other"),
                       dict(repository={"full_name": "other/repo"}), dict(event="push"),
                       dict(head_sha=self.base)):
            with self.subTest(fields=fields):
                newer = dict(self.run_info, id=2, **fields)
                self.api.pages.side_effect = lambda path, key=None: (
                    [self.run_info, newer] if path.startswith("actions/workflows/ci.yml/runs")
                    else original(path, key))
                self.assertTrue(c.pr_ready(self.api, self.pr, d.paths.return_value))

    def test_strict_main_uses_latest_before_checking_identity_and_attempt_jobs(self):
        from test_delivery_queue import History
        history = History(self.sha)
        self.controller.base = self.sha
        self.controller.api = history
        d.paths.return_value = ["services/api/main.go"]
        history.add(self.sha)
        latest, jobs = history.add(self.sha, attempt=2)
        history.add(self.sha, c.queue.ECS)
        ecs, _ = history.add(self.sha, c.queue.ECS, attempt=2)
        with (patch.object(c.release, "merged_pr", return_value={"number": 8}),
              patch.object(d, "merged_intent", return_value=self.info),
              patch.object(self.controller, "notify")):
            for suffix in ("", "@main", "@refs/heads/main", "@" + self.sha):
                with (self.subTest(suffix=suffix), patch.dict(latest, path=latest["path"] + suffix),
                      patch.dict(ecs, path=ecs["path"] + suffix)):
                    self.assertTrue(self.controller.settled())
            for run in (latest, ecs):
                for fields in (dict(path=run["path"]+"@main", conclusion="failure"),
                               dict(path=run["path"]+"@refs/tags/main"), dict(path=run["path"]+"@"+self.base),
                               dict(path=run["path"]+"@main@main"), dict(path=".github/workflows/other.yml"),
                               dict(head_branch="feat/other"), dict(event="workflow_dispatch"),
                               dict(head_sha=self.base), dict(repository={"full_name": "other/repo"}),
                               dict(head_repository={"full_name": "other/repo"})):
                    with self.subTest(workflow=run["path"], fields=fields), patch.dict(run, fields):
                        self.assertFalse(self.controller.settled())
            required = next(job for job in jobs if job["name"] == c.queue.PRE)
            for fields in (dict(run_id=1), dict(run_attempt=1), dict(head_sha=self.base)):
                with self.subTest(fields=fields), patch.dict(required, fields):
                    self.assertFalse(self.controller.settled())
            runs = history.runs[(self.sha, c.queue.CI)]
            runs.insert(0, dict(latest, run_attempt=3, conclusion="failure"))
            self.assertFalse(self.controller.settled())
            runs.append(dict(latest))
            with self.assertRaises(ValueError):
                self.controller.settled()

    def test_foreign_repo(self):
        self.controller.run()
        self.run_info["head_repository"] = {"full_name": "attacker/repo"}
        self.controller.run()
        self.assertEqual(self.merged, [])

    def test_conflict_then_restore_success(self):
        self.controller.run()
        self.pr["mergeable"] = False
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.pr["mergeable"] = True
        self.controller.run()
        self.assertEqual(len(self.merged), 1)

    def test_failure_includes_numeric_job_id(self):
        self.controller.run()
        self.jobs[0]["id"] = 4242
        self.jobs[0]["conclusion"] = "failure"
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertTrue(any("4242" in r.get("body", "") for r in self.records))

    def test_pending_release_then_stale_preview(self):
        self.controller.run()
        with patch.object(self.controller, "settled", return_value=False):
            self.controller.run()
        self.assertFalse(self.merged)
        self.assertIn("前一单未完成", self.records[-1]["body"])
        with patch.object(d, "preview", side_effect=ValueError("expired")):
            self.controller.run()
        self.assertFalse(self.merged)
        self.assertIn("过期", self.records[-1]["body"])
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

    def test_wrong_snapshot_and_modified_body(self):
        self.controller.run()
        self.run_info["display_title"] = "earlier"
        self.controller.run()
        self.assertFalse(self.merged)
        self.run_info["display_title"] = f"PR 8 {self.sha} {self.base} release:skip"
        self.pr["body"] = self.pr["body"].replace("unit tests","tampered")
        self.controller.run()
        self.assertFalse(self.merged)

    def test_fail_closed(self):
        self.controller.run()
        with patch.dict(os.environ,DELIVERY_MODE="observe"):
            self.controller.run()
        with patch.dict(os.environ,DELIVERY_STOPPED=self.sha):
            self.controller.run()
        self.pr["labels"].append(dict(name="release:major"))
        self.controller.run()
        self.assertFalse(self.merged)

    def test_replacement(self):
        self.controller.run()
        with patch.object(c.Controller,"settled",return_value=False):
            self.controller.run()
            with patch.dict(os.environ,DELIVERY_REPLACEMENT=self.base+":"+self.sha):
                self.controller.run()
                self.assertFalse(self.merged)
                with patch.dict(os.environ,DELIVERY_STOPPED=self.base):
                    self.controller.run()
        self.assertEqual(self.merged,[self.sha])

    def test_one_finished_path_does_not_signal_a_failure(self):
        self.controller.base = self.sha
        d.paths.return_value = ["services/api/main.go"]
        for ci,ecs in (("通过","等待"),("等待","通过"),("等待","等待")):
            with patch.object(self.controller,"status",side_effect=[ci,ecs]), \
                    patch.object(c,"latest_run",return_value=None), \
                    patch.object(c.release,"merged_pr") as read:
                self.assertFalse(self.controller.settled())
                read.assert_not_called()
                self.assertEqual(self.records,[])

    def test_mixed_deploy_missing_then_failed_after_publication(self):
        self.controller.base = self.sha
        d.paths.return_value = ["services/api/main.go", "apps/android/client"]
        self.jobs.append(dict(self.jobs[0], name="publish / preflight"))
        failed = dict(self.run_info, id=2, conclusion="failure")
        with (patch.object(c, "latest_run", side_effect=[self.run_info, None, self.run_info, failed]),
              patch.object(c.release, "merged_pr", return_value={"number": 8}),
              patch.object(d, "merged_intent", return_value={"version": "1.2.3"}),
              patch.object(c.release, "latest", return_value="android-v1.2.3")):
            self.assertFalse(self.controller.settled())
            self.assertEqual(self.records, [])
            self.assertFalse(self.controller.settled())
            self.assertEqual(len(self.records), 1)
            self.assertIn("ECS 部署失败", self.records[0]["body"])
            self.assertIn("勿重发", self.records[0]["body"])

    def test_incomplete_job_never_reports_success(self):
        self.controller.base = self.sha
        for status in ("failure","skipped","cancelled"):
            self.jobs[0]["conclusion"] = status
            self.assertEqual(self.controller.status(self.run_info,d.JOBS[0]),"未实际完成")
        self.assertEqual(self.controller.status(self.run_info,"publish / release"),"未实际完成")
        self.assertEqual(self.controller.status(self.run_info,d.JOBS[1]),"通过")

    def test_pending_is_not_a_failure(self):
        self.controller.run()
        self.run_info.update(status="in_progress", conclusion=None)
        self.controller.run()
        self.assertEqual(self.records, [])
        self.assertEqual(self.merged, [])
        self.run_info.update(status="completed", conclusion="failure")
        self.controller.run()
        self.assertEqual(len(self.records),1)
        self.assertIn("检查失败",self.records[0]["body"])

    def test_version_changes_at_final_preview(self):
        self.info.update(policy="patch", previous="v1.5.13", version="1.5.14", code=164,
                         base=self.base, aggregate=d.digest([]))
        self.run_info["display_title"] = f"PR 8 {self.sha} {self.base} release:patch"
        self.controller.run()
        with (patch.object(c.release, "latest", side_effect=["v1.5.13", "v1.5.14"]) as latest,
              patch.object(c.release, "metadata", side_effect=[
                  dict(version="1.5.13", code=163), dict(version="1.5.14", code=164)]),
              patch.object(d, "merged_notes", return_value=[]),
              patch.object(self.controller, "gate") as gate):
            self.controller.run()
            self.assertFalse(self.merged)
            self.assertEqual(latest.call_count, 2)
            self.assertTrue(gate.called)
            self.assertFalse(gate.call_args.args[1])
            self.assertIn("过期",self.records[-1]["body"])

    def test_failed_new_attempt_blocks_previous_success(self):
        self.controller.run()
        self.run_info.update(run_attempt=2,conclusion="failure")
        self.controller.run()
        self.assertEqual(self.merged,[])
        self.run_info.update(run_attempt=3,conclusion="success")
        self.controller.run()
        self.assertEqual(self.merged, [])
        for job in self.jobs:
            job.update(run_attempt=3)
        self.controller.run()
        self.assertEqual(self.merged,[self.sha])

    def test_required_jobs_block_merge_until_all_valid(self):
        self.controller.run()
        baseline = list(self.jobs)
        self.assertEqual(len(baseline), len(d.JOBS))
        for index, job in enumerate(baseline):
            variants = {
                "missing": [],
                "duplicate": [job, dict(job)],
                "wrong_head": [dict(job, head_sha="0" * 40)],
                "wrong_run": [dict(job, run_id=99)],
                "wrong_attempt": [dict(job, run_attempt=2)],
                **{state: [dict(job, conclusion=state)]
                   for state in ("failure", "skipped", "cancelled", None)},
            }
            for case, replacement in variants.items():
                with self.subTest(job=job["name"], case=case):
                    try:
                        self.jobs[index:index+1] = replacement
                        self.controller.run()
                        self.assertEqual(self.merged, [])
                    finally:
                        self.jobs[:] = baseline
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

    def test_incomplete_attempt_is_not_authorization(self):
        self.controller.run()
        original = self.pr
        for job in self.jobs:
            for field in ("name","status","head_sha","conclusion","run_id","run_attempt"):
                with self.subTest(job=job["name"],field=field):
                    value = job.pop(field)
                    try:
                        self.controller.run()
                        self.assertIs(self.pr,original)
                        self.assertFalse(self.merged)
                    finally:
                        job[field] = value
        self.controller.run()
        self.assertEqual(self.merged,[self.sha])

    def test_changed_author_cannot_be_claimed(self):
        self.controller.run()
        for author in (None, {}, {"login":"other"}):
            self.pr["user"] = author
            self.controller.run()
            self.assertFalse(self.merged)

    def test_merge_timeout_after_success_rechecks_once(self):
        self.controller.run()
        def timeout(path,method="GET",data=None):
            result = self.request(path,method,data)
            if path=="pulls/8/merge":
                self.pr["merged"] = True
                raise RuntimeError("response lost")
            return result
        self.api.request.side_effect = timeout
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged,[self.sha])

    def test_same_head_policy_change_requires_fresh_validation(self):
        self.controller.run()
        self.pr["labels"] = [dict(name="release:major")]
        self.controller.run()
        self.assertFalse(self.merged)
        self.pr["labels"] = [dict(name="release:skip")]
        self.run_info["display_title"] = f"PR 8 {self.sha} {self.base} release:major"
        self.controller.run()
        self.assertFalse(self.merged)
        self.run_info["display_title"] = f"PR 8 {self.sha} {self.base} release:skip"
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

    def test_head_change_during_merge_revokes_old_gate(self):
        self.controller.run()
        gates = []
        def changed(path, method="GET", data=None):
            if path == "check-runs":
                gates.append((data["head_sha"], data["conclusion"]))
            if path == "pulls/8/merge":
                self.assertEqual(data["sha"], self.sha)
                self.pr["head"]["sha"] = "f" * 40
                self.pr["merged"] = False
                raise RuntimeError("409 head changed")
            return self.request(path, method, data)
        self.api.request.side_effect = changed
        self.controller.run()
        self.assertFalse(self.merged)
        self.assertEqual(gates, [(self.sha, "success"), (self.sha, "action_required")])
        self.assertIn("提交已变化", self.records[-1]["body"])

    def test_rejected_same_head_merge_cannot_leave_authorization_green(self):
        self.controller.run()
        self.pr["merged"] = False
        self.pr["base"]["repo"] = dict(full_name=REPO)
        gates = []

        def rejected(path, method="GET", data=None):
            if path == "check-runs":
                gates.append(data["conclusion"])
            if path == "pulls/8/merge":
                if lost:
                    raise RuntimeError("response lost")
                return dict(merged=False)
            return self.request(path, method, data)

        self.api.request.side_effect = rejected
        with patch.object(c.queue, "plan_controller", return_value=Mock(clear=True)), \
                patch.object(c.queue, "final_candidate", return_value=True):
            for lost in (True, False):
                with self.subTest(lost=lost):
                    gates.clear()
                    self.controller.run()
                    self.assertEqual(gates, ["success", "action_required"])
                    self.assertFalse(self.merged)
            self.api.request.side_effect = self.request
            self.controller.run()
            self.assertEqual(self.merged, [self.sha])

    def test_only_existing_green_authorization_revoked_for_wait_or_draft(self):
        self.controller.run()
        gates = []
        prior = dict(app=dict(id=11), conclusion="success")

        def pages(path, *args):
            if "check-runs" in path:
                return [prior]
            return self.pages(path, *args)

        def record(path, method="GET", data=None):
            if path == "check-runs":
                gates.append((data["head_sha"], data["conclusion"]))
                prior["conclusion"] = data["conclusion"]
            return self.request(path, method, data)

        self.api.pages.side_effect = pages
        self.api.request.side_effect = record
        self.run_info.update(status="in_progress", conclusion=None, run_attempt=2)
        for draft in (False, True):
            with self.subTest(draft=draft):
                gates.clear()
                prior["conclusion"] = "success"
                self.pr["draft"] = draft
                self.controller.run()
                self.controller.run()
                self.assertEqual(gates, [(self.sha, "action_required")])
                self.assertFalse(self.merged or self.records)
        self.pr["draft"] = False
        self.run_info.update(status="completed", conclusion="success")
        for job in self.jobs:
            job.update(run_attempt=2)
        self.controller.run()
        self.assertEqual(gates[-1], (self.sha, "success"))
        self.assertEqual(self.merged, [self.sha])

    def test_lost_merge_and_unreadable_pr_revokes_gate_without_retry(self):
        self.controller.run()
        attempted, gates = [], []

        def unavailable(path, method="GET", data=None):
            if path == "check-runs":
                gates.append(data["conclusion"])
            if path == "pulls/8/merge":
                attempted.append(path)
                raise RuntimeError("timeout")
            if attempted and path == "pulls/8":
                raise RuntimeError("unavailable")
            return self.request(path, method, data)

        def branches(path, *args):
            rows = self.pages(path, *args)
            if path == "branches":
                rows.append(dict(name="fix/other", commit=dict(sha=self.sha)))
            return rows

        self.api.request.side_effect = unavailable
        self.api.pages.side_effect = branches
        with patch.object(self.controller, "reconcile", wraps=self.controller.reconcile) as reconcile, \
                self.assertRaises(ValueError):
            self.controller.run()
        self.assertEqual(reconcile.call_count, 1)
        self.assertEqual(attempted, ["pulls/8/merge"])
        self.assertEqual(gates, ["success", "action_required"])

    def test_stale_check_list_does_not_replace_fresh_authorization(self):
        self.controller.run()
        gates = []

        def stale(path, *args):
            if "check-runs" in path:
                return [dict(app=dict(id=11), conclusion="success")]
            return self.pages(path, *args)

        def record(path, method="GET", data=None):
            if path == "check-runs":
                gates.append(data["conclusion"])
            return self.request(path, method, data)

        self.api.pages.side_effect = stale
        self.api.request.side_effect = record
        self.controller.run()
        self.assertEqual(gates, ["action_required", "success"])
        self.assertEqual(self.merged, [self.sha])

    def test_head_change_during_final_check(self):
        self.controller.run()
        def changed(path,method="GET",data=None):
            if path=="pulls/8":
                return dict(self.pr,head=dict(self.pr["head"],sha="f"*40))
            return self.request(path,method,data)
        self.api.request.side_effect = changed
        self.controller.run()
        self.assertFalse(self.merged)
        self.assertIn("合入条件已变化",self.records[0]["body"])

    def test_retry_notification_after_permission_restored(self):
        def denied(path,method="GET",data=None):
            if path=="issues/8/comments":
                raise RuntimeError("HTTP 403")
            return self.request(path,method,data)
        self.controller.run()
        self.api.request.side_effect = denied
        with self.assertRaisesRegex(RuntimeError,"403"):
            self.controller.notify(8,self.sha,"检查失败")
        self.assertFalse(self.records)
        self.api.request.side_effect = self.request
        for _ in range(2):
            self.controller.notify(8,self.sha,"检查失败")
        self.assertEqual(len(self.records),1)

    def test_ignored_branch_and_manual_states(self):
        for branch in ("main","not-a-task","refs/tags/v1.5.14"):
            with patch.object(self,"branch",branch):
                self.controller.run()
        with patch.dict(os.environ,DELIVERY_EXISTING='{"fix/bug":"'+self.sha+'"}'):
            self.controller.run()
        with patch.object(d,"paths",return_value=[]):
            self.controller.run()
        self.assertIsNone(self.pr)
        self.controller.run()
        original = self.pr
        for change in (dict(state="closed"),dict(draft=True),dict(user=dict(login="other"))):
            self.pr = dict(original,**change)
            untouched = self.pr
            self.controller.run()
            self.assertIs(self.pr,untouched)
        self.assertFalse(self.merged)
        self.assertFalse(self.records)

    def test_branch_created_during_previous_checkout(self):
        for result in (subprocess.CalledProcessError(1, "git"), self.base):
            with patch.object(d,"git",side_effect=[result]):
                self.controller.run()
            self.assertIsNone(self.pr)
            self.assertEqual(self.records,[])
        self.controller.run()
        self.assertIsNotNone(self.pr)
        self.assertEqual(self.merged,[])

    def test_describe_and_settled_use_android_prefixed_tag(self):
        _, block, label = c.describe("feat/sample", self.sha, ["apps/android/app/src/main/App.kt"],
                                     dict(self.info, policy="patch", version="1.8.1"))
        self.assertEqual(label, "release:patch")
        self.assertIn("release:patch · android-v1.8.1", block)

        # settled() success branch with android-v1.8.1
        self.controller.base = "9" * 40
        ci_run = dict(id=101, head_sha=self.controller.base, event="push",
                      path=".github/workflows/ci.yml", status="completed", conclusion="success",
                      head_repository=dict(full_name=REPO))
        ecs_run = dict(id=102, head_sha=self.controller.base, event="push",
                       path=".github/workflows/deploy-backend.yml", status="completed", conclusion="failure",
                       head_repository=dict(full_name=REPO))
        pr_obj = dict(number=99)
        merged_data = dict(self.info, policy="patch", version="1.8.1")

        def status_ok(run, job):
            return "通过"

        with patch.object(c, "latest_run", return_value=ci_run), \
                patch.object(d, "paths", return_value=["apps/android/app/src/main/App.kt"]), \
                patch.object(self.controller, "status", side_effect=status_ok), \
                patch.object(c.release, "merged_pr", return_value=pr_obj), \
                patch.object(d, "merged_intent", return_value=merged_data), \
                patch.object(c.release, "latest", return_value="android-v1.8.1"), \
                patch.object(c.release, "metadata", return_value={"sha": self.controller.base}), \
                patch.object(self.controller, "notify") as notify:
            self.assertTrue(self.controller.settled())
            self.assertIn("已发布 android-v1.8.1", notify.call_args.args[2])
            self.assertIn("/releases/tag/android-v1.8.1", notify.call_args.args[2])

        # settled() failure-after-publish branch (L174): android-v1.8.1 already published while ECS failed
        def status_ecs_fail(run, job):
            return "失败" if run is ecs_run else "通过"

        with patch.object(c, "latest_run", side_effect=[ci_run, ecs_run]), \
                patch.object(d, "paths", return_value=["services/api/main.go"]), \
                patch.object(self.controller, "status", side_effect=status_ecs_fail), \
                patch.object(c.release, "merged_pr", return_value=pr_obj), \
                patch.object(d, "merged_intent", return_value=merged_data), \
                patch.object(c.release, "latest", return_value="android-v1.8.1"), \
                patch.object(self.controller, "notify") as notify:
            self.assertFalse(self.controller.settled())
            self.assertIn("GitHub 已公开，核对 OTA 和部署，恢复原任务，勿重发", notify.call_args.args[2])

    def test_v4a_conditional_ios_gate_and_run_name_cross_contract(self):
        # 1) Pure Android + commonMain PR never queries ci-ios.yml and merges once ci.yml passes
        d.paths.return_value = [
            "apps/android/app/src/main/App.kt",
            "apps/android/core-music/src/commonMain/Playback.kt",
        ]
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])
        self.assertEqual(self.ios_pr_queries, 0)

        # Reset for iOS PR lifecycle: missing -> in_progress -> failure (job #8848) -> retry success
        self.merged.clear()
        self.records.clear()
        self.pr = None
        d.paths.return_value = ["apps/ios/Sources/App/AnimeViews.swift"]
        self.controller.run()  # opens PR & sets label
        self.controller.run()  # ci-ios.yml missing -> waiting, zero failure notification
        self.assertEqual(self.merged, [])
        self.assertEqual(self.records, [])
        self.assertGreater(self.ios_pr_queries, 0)

        self.ios_pr_runs = [dict(self.ios_run_info, status="in_progress", conclusion=None)]
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertEqual(self.records, [])

        self.ios_pr_runs = [dict(self.ios_run_info, status="completed", conclusion="failure")]
        self.ios_jobs = [dict(self.ios_jobs[0], id=8848, conclusion="failure")]
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertTrue(any("8848" in r["body"] for r in self.records))

        # Cross-contract test: render real ci-ios.yml run-name PR format directly into pr_ready()
        wf_text = (Path(__file__).resolve().parents[2] / ".github/workflows/ci-ios.yml").read_text(encoding="utf-8")
        m_fmt = re.search(r"format\('([^']+)',\s*github\.event\.pull_request\.number", wf_text)
        self.assertIsNotNone(m_fmt)
        rendered = m_fmt.group(1).format(self.pr["number"], self.sha, self.base)
        self.ios_pr_runs = [dict(self.ios_run_info, display_title=rendered + " ")]
        self.ios_jobs = [dict(self.ios_jobs[0], id=8849, conclusion="success")]
        self.assertTrue(c.pr_ready(self.api, self.pr, d.paths.return_value).startswith("等待"))

        self.ios_pr_runs = [dict(self.ios_run_info, display_title=rendered)]
        self.assertEqual(c.pr_ready(self.api, self.pr, d.paths.return_value), "")
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

    def test_v5a_adversarial_unknown_300_replay_toctou_and_single_pr_revert(self):
        # 1) unknown_paths blocks for BOTH ios_pr=False and ios_pr=True with sanitized output & no retry suffix
        for paths_case in (
            ["unknown_dir/@bad<1>.txt"],
            ["apps/ios/A.swift", "unknown_dir/@bad<2>.txt"],
        ):
            with self.subTest(unknown_case=paths_case):
                self.merged.clear()
                self.records.clear()
                self.pr = None
                d.paths.return_value = paths_case
                self.controller.run()
                self.controller.run()
                self.assertEqual(self.merged, [])
                self.assertEqual(len(self.records), 1)
                body = self.records[0]["body"]
                self.assertIn("存在未登记路径", body)
                self.assertNotIn("重跑完整检查", body)
                # Strip @maintainer mention prefix before asserting zero '@'/'<' in sanitized path text
                msg_part = body.split("@tester ", 1)[1].split(" · [", 1)[0]
                self.assertNotIn("@", msg_part)
                self.assertNotIn("<", msg_part)

        # 2) 300 vs 301 file boundaries
        many_docs = [f"docs/f{i}.md" for i in range(300)]
        # 300 files (299 docs + 1 ios) missing ci-ios.yml -> waiting, zero alerts
        self.merged.clear()
        self.records.clear()
        self.pr = None
        self.ios_pr_runs = []
        d.paths.return_value = many_docs[:299] + ["apps/ios/A.swift"]
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertEqual(self.records, [])

        # 301 files with ios_pr=True and NO ci-ios.yml -> non-waiting stop(), no retry suffix
        self.records.clear()
        self.pr = None
        d.paths.return_value = many_docs + ["apps/ios/A.swift"]
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertEqual(len(self.records), 1)
        self.assertIn("超过 300 文件", self.records[0]["body"])
        self.assertIn("拆分", self.records[0]["body"])
        self.assertNotIn("重跑", self.records[0]["body"])

        # The file count never exempts an existing run from checking the PR snapshot.
        self.records.clear()
        self.ios_pr_runs = [dict(self.ios_run_info, head_branch="feat/other")]
        self.controller.run()
        self.assertEqual(self.merged, [])

        # 301 files with ios_pr=True and failing ci-ios.yml still block delivery.
        self.records.clear()
        self.ios_pr_runs = [dict(self.ios_run_info, status="completed", conclusion="failure")]
        self.ios_jobs = [dict(self.ios_jobs[0], id=9001, conclusion="failure")]
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertTrue(any("9001" in r["body"] for r in self.records))

        # 301 files with ios_pr=True and PASSING valid ci-ios.yml -> merges!
        self.ios_pr_runs = [dict(self.ios_run_info)]
        self.ios_jobs = [dict(self.ios_jobs[0], id=9002, conclusion="success")]
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

        # 301 files with ios_pr=False -> merges without ci-ios.yml!
        self.merged.clear()
        self.records.clear()
        self.pr = None
        self.ios_pr_runs = []
        d.paths.return_value = many_docs + ["docs/f300.md"]
        self.controller.run()
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

        # 3) Anti-replay & attempt-scoped jobs on ios_pr=True
        self.merged.clear()
        self.records.clear()
        self.pr = None
        d.paths.return_value = ["apps/ios/Sources/App/AnimeViews.swift"]
        self.controller.run()
        base_ios = dict(self.ios_run_info)
        for label, bad_run in (
            ("foreign_repo", dict(base_ios, head_repository={"full_name": "attacker/repo"})),
            ("wrong_path", dict(base_ios, path=".github/workflows/other.yml")),
            ("wrong_branch", dict(base_ios, head_branch="feat/other")),
            ("wrong_pr_list", dict(base_ios, pull_requests=[])),
            ("wrong_pr_number", dict(base_ios, pull_requests=[dict(self.pr, number=999)])),
            ("wrong_pr_head", dict(base_ios, pull_requests=[dict(self.pr, head=dict(sha="0" * 40))])),
            ("wrong_base_in_pr", dict(base_ios, pull_requests=[dict(self.pr, base=dict(sha="0" * 40, ref="main"))])),
            ("push_decoy", dict(base_ios, event="push")),
            ("dispatch_decoy", dict(base_ios, event="workflow_dispatch")),
            ("wrong_title", dict(base_ios, display_title="PR 999 " + self.sha + " " + self.base)),
            ("stale_created_at", dict(base_ios, created_at="2025")),
        ):
            with self.subTest(replay_case=label):
                self.ios_pr_runs = [bad_run]
                self.assertNotEqual(c.pr_ready(self.api, self.pr, d.paths.return_value), "")

        # Job defects + attempt 1 success / attempt 2 failure
        self.ios_pr_runs = [dict(base_ios, run_attempt=2)]
        self.ios_jobs_by_attempt = {
            1: [dict(self.ios_jobs[0], id=1)],
            2: [dict(self.ios_jobs[0], id=2, run_attempt=2, conclusion="failure")],
        }
        res_att = c.pr_ready(self.api, self.pr, d.paths.return_value)
        self.assertIn("#2", res_att)
        self.ios_jobs_by_attempt = None
        # A successful previous attempt returned under the current URL cannot authorize this PR.
        self.assertIn("运行或尝试不匹配", c.pr_ready(self.api, self.pr, d.paths.return_value))
        self.ios_pr_runs = [dict(base_ios)]
        good_job = self.ios_jobs[0]
        for label, bad_jobs in (
            ("missing", []),
            ("duplicate", [self.ios_jobs[0], dict(self.ios_jobs[0])]),
            ("wrong_head", [dict(self.ios_jobs[0], head_sha="0" * 40)]),
            ("skipped", [dict(self.ios_jobs[0], conclusion="skipped")]),
            ("cancelled", [dict(self.ios_jobs[0], conclusion="cancelled")]),
        ):
            with self.subTest(job_case=label):
                self.ios_jobs = bad_jobs
                self.assertNotEqual(c.pr_ready(self.api, self.pr, d.paths.return_value), "")

        # 4) A newly failing run between the initial and final checks must prevent merging.
        self.ios_jobs = [dict(good_job, id=9003)]
        orig_pr_ready = c.pr_ready
        calls = [0]

        def flip_on_second(api, pr_arg, changed_arg):
            calls[0] += 1
            if calls[0] == 2:
                self.ios_pr_runs = [dict(base_ios, status="completed", conclusion="failure")]
            return orig_pr_ready(api, pr_arg, changed_arg)

        with patch.object(c, "pr_ready", side_effect=flip_on_second):
            self.controller.run()
        self.assertEqual(self.merged, [])

        # 5) Single-PR safe git revert vs malicious deletion of ci-ios.yml
        self.merged.clear()
        self.records.clear()
        self.pr = None
        d.paths.return_value = [".github/workflows/ci-ios.yml", ".github/workflows/ci.yml"]
        self.ios_pr_runs = []
        self.head_has_ios_workflow = False
        self.controller.run()
        # Malicious deletion: ci.yml does NOT have passing d.IOS_JOB -> immediate non-waiting stop()
        self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertEqual(len(self.records), 1)
        self.assertIn("PR 删除了 .github/workflows/ci-ios.yml", self.records[0]["body"])
        self.assertNotIn("重跑完整检查", self.records[0]["body"])

        # A single-PR revert restores and passes the iOS job in ci.yml.
        self.jobs.append(dict(self.jobs[0], id=99, name=d.IOS_JOB))
        self.controller.run()
        self.assertEqual(self.merged, [self.sha])

    def test_v5a_tree_read_failure_is_not_a_verified_revert(self):
        d.paths.return_value = [c.IOS_WORKFLOW_PATH]
        self.controller.run()
        self.jobs.extend(self.ios_jobs)
        self.ios_pr_runs = [dict(self.ios_run_info, conclusion="failure")]

        def unreadable_tree(*args):
            if args[0] in ("ls-tree", "cat-file"):
                raise subprocess.CalledProcessError(128, "git")
            return self.git_cmd(*args)

        with patch.object(d, "git", side_effect=unreadable_tree):
            self.controller.run()
        self.assertEqual(self.merged, [])
        self.assertIn("无法核对", self.records[-1]["body"])

    def test_v6a_settled_isolated_and_async_main_ios_alert_topological(self):
        m2 = "2" * 40
        m1b = "3" * 40
        m1 = "1" * 40
        foreign = "9" * 40
        self.controller.base = m2
        self.ancestors = [m2, m1b, m1]

        # 1) settled() ignores ci-ios.yml in_progress or failure completely
        ci_main = dict(id=50, head_sha=m2, event="push", path=".github/workflows/ci.yml",
                       status="completed", conclusion="success", head_repository=dict(full_name=REPO))
        self.ios_main_runs = [
            dict(id=300, head_sha=m2, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO))
        ]
        with patch.object(c, "latest_run", return_value=ci_main), \
                patch.object(d, "paths", return_value=["apps/android/app/src/main/App.kt"]), \
                patch.object(self.controller, "status", return_value="通过"), \
                patch.object(c.release, "merged_pr", return_value={"number": 8}), \
                patch.object(d, "merged_intent", return_value={"policy": "skip", "version": None}), \
                patch.object(self.controller, "notify"):
            self.assertTrue(self.controller.settled())

        # 2) in_progress, non-ancestor, foreign repo, wrong path -> 0 alerts; never calls api.pages for runs
        self.records.clear()
        self.ios_main_runs = [
            dict(id=301, head_sha=m2, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="in_progress", conclusion=None, run_attempt=1, head_repository=dict(full_name=REPO)),
            dict(id=302, head_sha=foreign, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO)),
            dict(id=303, head_sha=m2, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name="evil/repo")),
            dict(id=304, head_sha=m2, head_branch="main", event="push", path=".github/workflows/other.yml",
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO)),
            dict(id=305, head_sha=m2, head_branch="feat/other", event="push", path=c.IOS_WORKFLOW_PATH,
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO)),
        ]
        with patch.object(c.release, "merged_pr", return_value={"number": 8}):
            self.controller.check_async_ios_main()
        self.assertEqual(self.records, [])
        self.assertEqual(self.ios_main_pages_queries, 0)

        # 3) Topological order: newer M2 (id=199, success) supersedes older M1 (id=200, failure) -> 0 alerts
        self.ios_main_runs = [
            dict(id=200, head_sha=m1, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO)),
            dict(id=199, head_sha=m2, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="success", run_attempt=1, head_repository=dict(full_name=REPO)),
        ]
        self.ios_main_jobs_by_attempt = {
            (199, 1): [dict(self.ios_jobs[0], id=1, run_id=199, head_sha=m2)],
        }
        self.controller.check_async_ios_main()
        self.assertEqual(self.records, [])

        # 4) M1 failed on attempt 2 (attempt 1 succeeded), M1b non-iOS advanced main -> 1 dedup alert across 3 polls
        self.controller.base = m1b
        self.ancestors = [m1b, m1]
        self.ios_main_runs = [
            dict(id=210, head_sha=m1, head_branch="main", event="push", path=".github/workflows/ci-ios.yml",
                 status="completed", conclusion="success", run_attempt=1, head_repository=dict(full_name=REPO)),
            dict(id=210, head_sha=m1, head_branch="main", event="push", path=c.IOS_WORKFLOW_PATH + "@main",
                 status="completed", conclusion="failure", run_attempt=2, head_repository=dict(full_name=REPO)),
        ]
        self.ios_main_jobs_by_attempt = {
            (210, 1): [dict(self.ios_jobs[0], id=1, run_id=210, head_sha=m1)],
            (210, 2): [dict(self.ios_jobs[0], id=2, run_id=210, run_attempt=2, head_sha=m1, conclusion="failure")],
        }
        with patch.object(c.release, "merged_pr", return_value={"number": 8}):
            for _ in range(3):
                self.controller.check_async_ios_main()
        self.assertEqual(len(self.records), 1)
        self.assertIn("主干异步 iOS CI 失败", self.records[0]["body"])
        self.assertIn("不阻塞主干交付与 Android 发版", self.records[0]["body"])

        # A pending or unverified newer attempt must not revive an obsolete failure alert.
        self.records.clear()
        for fields in (dict(status="in_progress", conclusion=None),
                       dict(path=c.IOS_WORKFLOW_PATH+"@wrong")):
            self.ios_main_runs.append(dict(self.ios_main_runs[-1], run_attempt=3, **fields))
            with patch.object(c.release, "merged_pr") as read:
                self.controller.check_async_ios_main()
                read.assert_not_called()
            self.ios_main_runs.pop()

        # 5) merged_pr is None -> creates single deduped Issue
        self.records.clear()
        with patch.object(c.release, "merged_pr", return_value=None):
            self.controller.check_async_ios_main()
            self.controller.check_async_ios_main()
        self.assertEqual(len(self.records), 1)
        self.assertIn("交付协调失败", self.records[0]["title"])

    def test_v6a_ios_api_fault_does_not_block_same_round_android_merge(self):
        incomplete = dict(head_sha=self.base, head_branch="main", event="push", path=c.IOS_WORKFLOW_PATH,
                          repository=dict(full_name=REPO),
                          status="completed", conclusion="success", run_attempt=1, head_repository=dict(full_name=REPO))
        self.ios_main_jobs_by_attempt = {(399, 1): [None]}
        for bad_response in (
            None, RuntimeError("HTTP 502"), IncompleteRead(b"partial"),
            {"workflow_runs": [None]}, {"workflow_runs": [incomplete]},
            {"workflow_runs": [dict(incomplete, id=399)]},
        ):
            with self.subTest(bad_response=bad_response):
                self.merged.clear()
                self.pr = None
                self.controller.run()

                def flaky(path, method="GET", data=None):
                    if path.startswith("actions/workflows/ci-ios.yml/runs?event=push"):
                        if isinstance(bad_response, Exception):
                            raise bad_response
                        return bad_response
                    return self.request(path, method, data)

                with patch.object(self.controller, "call", side_effect=flaky), \
                        patch.object(c.release, "merged_pr", return_value=None), patch("builtins.print") as log:
                    self.controller.run()
                self.assertEqual(self.merged, [self.sha])
                self.assertIn("::warning::", log.call_args.args[0])
                self.assertEqual(self.records, [])

    def test_v6a_unavailable_comment_authors_and_invalid_alert_targets(self):
        failure = dict(id=400, head_sha=self.base, head_branch="main", event="push", path=c.IOS_WORKFLOW_PATH,
                       status="completed", conclusion="failure", run_attempt=1, head_repository=dict(full_name=REPO))
        for target in ({"number": 8}, {"url": "missing-number"}, {"number": 0}, {"number": "8"}):
            with self.subTest(target=target):
                self.merged.clear()
                self.records.clear()
                self.ios_main_runs = []
                self.pr = None
                self.controller.run()
                self.ios_main_runs = [failure]
                self.records.extend([{"user": None, "body": "deleted account"}, {}])
                with patch.object(c.release, "merged_pr", return_value=target), patch("builtins.print") as log:
                    self.controller.run()
                    self.controller.check_async_ios_main()
                self.assertEqual(self.merged, [self.sha])
                if target == {"number": 8}:
                    self.assertEqual(len(self.records), 3)
                    self.assertIn("主干异步 iOS CI 失败", self.records[-1]["body"])
                else:
                    self.assertEqual(len(self.records), 2)
                    self.assertIn("::warning::", log.call_args.args[0])
