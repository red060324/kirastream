import os
import subprocess
import tempfile
import unittest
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
        self.jobs = [dict(name=name,head_sha=self.sha,status="completed",conclusion="success") for name in d.JOBS]
        self.run_info = dict(id=1,head_sha=self.sha,head_branch=self.branch,head_repository=dict(full_name=REPO),
                             event="pull_request",path=".github/workflows/ci.yml",status="completed",
                             conclusion="success",created_at="2026",run_attempt=1,pull_requests=[],
                             display_title=f"PR 8 {self.sha} {self.base} release:skip")
        self.info = dict(policy="skip",version=None,evidence="unit tests",notes=[])
        self.api = Mock(repo=REPO)
        self.api.request.side_effect = self.request
        self.api.pages.side_effect = self.pages
        for key, value in (("git",self.base),("paths",["client"]),("intent",self.info)):
            p = patch.object(d,key,return_value=value)
            p.start()
            self.addCleanup(p.stop)
        self.controller = c.Controller(self.api)
        d.git.return_value = self.sha

    def pages(self, path, *args):
        if path=="branches":
            return [dict(name=self.branch,commit=dict(sha=self.sha))]
        if path.startswith("pulls?"):
            return [self.pr] if self.pr else []
        if "check-runs" in path:
            return []
        if path.endswith("comments"):
            return self.records
        if path.startswith("actions/workflows"):
            return [self.run_info]
        if path.endswith("/jobs"):
            return self.jobs
        raise AssertionError(path)

    def request(self,path,method="GET",data=None):
        if path=="commits/main":
            return dict(sha=self.base)
        if path=="branches/main":
            return dict(protected=True)
        if path=="pulls":
            self.pr = dict(user=dict(login="trusted[bot]"),draft=False,number=8,body=data["body"],
                           state="open",mergeable=True,created_at="2026",labels=[],
                           head=dict(sha=self.sha,ref=self.branch,repo=dict(full_name=REPO)),
                           base=dict(sha=self.base,ref="main"))
            self.run_info["pull_requests"] = [self.pr]
            return self.pr
        if path=="issues/8/labels":
            self.pr["labels"] = [dict(name=data["labels"][0])]
        elif path=="issues/8/comments":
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
            for field in ("name","status","head_sha","conclusion"):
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
