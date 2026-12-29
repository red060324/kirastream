"""Exercise real commands against disposable repos. No user config or network."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from unittest import mock, TestCase, main

import test_agent_check as legacy
ROOT = legacy.ROOT

CLI = ROOT / ".agents/scripts/spec_flow.py"


class Changes(TestCase):
    setUp = legacy.Workflow.setUp
    git = legacy.Workflow.git
    run_cmd = legacy.Workflow.run_cmd
    hook = legacy.Workflow.hook
    check = legacy.Workflow.check

    def fixture(self):
        self.git("switch", "main")
        self.cap = self.repo / "specs/capabilities/play/spec.md"
        self.cap.parent.mkdir(parents=True)
        self.cap.write_text("# Player\n\n### play.read\n旧读法\n- 保留 | 起点错 | 读取 | 拒绝\n\n### play.other\n未改\n- 正常 | 原因 | 操作 | 结果\n")
        self.git("add", ".")
        self.git("commit", "-m", "seed")
        self.git("switch", "-C", "feat/test")
        self.folder = self.repo / "specs/changes/demo"
        self.folder.mkdir(parents=True)
        self.spec = self.folder / "spec.md"
        self.spec.write_text(f"""# 读取
Format: 2
Spec ID: demo
Tier: Lite
Branch: feat/test
Status: DRAFT
Base: {self.git("rev-parse", "HEAD").strip()}

现状证据来自读测试。目标是补齐短段，非目标是放松起点。自审反例为直接忽略短段。
|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|补读短段|用户样例|
|U-2|限制|不改协议|用户样例|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|补读范围|U-1|丢内容|仅补缺口|无|

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|MODIFIED|play.read|新读法|I-1|
|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|有效|读取|完整|
|S-2|AC-1|边界|短段|读取|补齐|
|S-3|AC-1|保留|起点错|读取|拒绝|
""")
        self.tasks = self.folder / "tasks.md"
        self.tasks.write_text("- [ ] [PRE_MERGE] T-1 AC-1 补读并比对结果\n")
        self.tests = self.folder / "test-plan.md"
        self.tests.write_text("""|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|单测|abc|输出abc|必测|
|V-1.b|S-2|单测|a|接着读bc|必测|
|V-1.c|S-3|单测|b|拒绝|必测|
""")

    def cli(self, action="check", name="demo", code=0, **env):
        r = subprocess.run([sys.executable, "-B", str(CLI), action], cwd=self.repo,
                           capture_output=True, text=True, env=dict(self.env, CHANGE=name, **env))
        self.assertEqual(r.returncode, code, r.stdout + r.stderr)
        return r.stdout

    def snapshot(self):
        return {str(p): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in self.repo.rglob("*") if ".git" not in p.parts and p.is_file()}

    def test_discovery(self):
        self.fixture()
        (self.repo / "specs/archive/x").mkdir(parents=True)
        (self.repo / "specs/archive/x/spec.md").write_text("historical")
        self.git("add", ".")
        self.git("commit", "-m", "draft")
        self.tasks.write_text(self.tasks.read_text() + "\n")
        before = self.snapshot()
        msg = self.check()
        self.assertIn("changes/demo DRAFT", msg)
        self.assertIn("play.read", msg)
        self.assertNotIn("UNKNOWN", msg)
        self.assertIn("普通", str(self.hook()))
        self.assertIn("demo", self.cli(name=""))
        self.assertIn("demo", self.cli("diff", "", 2))
        self.assertEqual(before, self.snapshot())

    def test_structure(self):
        self.fixture()
        self.assertIn("旧读法", self.cli("diff"))
        for file, old, new, key in [
            (self.spec, "|AC-1|MODIFIED", "|AC-1|MODIFIED|play.new|新增|I-1|\n|AC-1|MODIFIED", "AC-1"),
            (self.spec, "S-2", "S-1", "S-1"),
            (self.tasks, "PRE_MERGE", "FOLLOW_UP", "AC-1"),
            (self.tasks, "AC-1", "AC-8", "AC-8"),
            (self.tests, "S-2", "S-7", "S-7"),
            (self.tests, "接着读bc", "", "V-1.b"),
            (self.tests, "拒绝|必测", "拒绝|可选", "S-3"),
            (self.spec, "新读法", "TODO", "spec.md"),
            (self.spec, "起点错", "偏移错", "起点错"),
            (self.spec, "play.read", "play.none", "play.none"),
            (self.spec, "MODIFIED", "REMOVED", "迁移")]:
            with self.subTest(key=key):
                src = file.read_text()
                file.write_text(src.replace(old, new))
                self.assertIn(key, self.cli(code=1))
                file.write_text(src)

    def test_decisions_and_review(self):
        self.fixture()
        s = self.spec.read_text() + "\n~~~\nTODO\n~~~\n<!-- TODO -->\nOPEN-1 策略\n"
        self.spec.write_bytes(s.replace("\n", "\r\n").encode())
        self.assertIn("WARN", self.cli())
        self.spec.write_text(s.replace("DRAFT", "APPROVED"))
        self.assertIn("OPEN-1", self.cli(code=1))
        self.spec.write_text(s.split("OPEN")[0].replace("Lite","Full").replace("DRAFT","APPROVED"))
        (self.folder / "plan.md").write_text("设计已记录")
        (self.folder / "review.md").write_text("Review: SELF")
        self.assertIn("INDEPENDENT", self.cli(code=1))

    def done(self):
        self.spec.write_text(self.spec.read_text().replace("DRAFT","IMPLEMENTED"))
        self.tasks.write_text(self.tasks.read_text().replace("[ ]", "[x]"))
        digest = re.search(r"^Digest: (\w+)", self.cli(code=1), re.M)[1]
        self.report = self.folder / "report.md"
        self.report.write_text(f"""Digest: {digest}
|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Python|abc|读abc|test_read|PASS|
|V-1.b|Python|a|续读bc|test_short|PASS|
|V-1.c|Python|b|拒绝|test_bad|PASS|
""")
        return self.cli("archive").split("EXPECT=")[-1].strip()

    def test_missing_proof_and_stale(self):
        self.fixture()
        fp = self.done()
        src = self.report.read_text()
        for bad in [src.split("|V-1.c")[0],src.replace("test_bad",""),src.replace("PASS","SKIP"),
                    src.replace("拒绝","旧版失败")]:
            self.report.write_text(bad)
            self.assertIn("V-1.c",self.cli("archive",code=1))
        self.report.write_text(src)
        self.spec.write_text(self.spec.read_text()+"新增约束\n")
        self.assertIn("Digest",self.cli(code=1))
        self.spec.write_text(self.spec.read_text().split("新增约束")[0])
        self.report.write_text(src+"\n")
        before = self.snapshot()
        self.cli("archive",code=1,APPLY="1",EXPECT=fp)
        self.assertEqual(before,self.snapshot())

    def test_archive(self):
        self.fixture()
        fp = self.done()
        before = self.snapshot()
        self.cli("archive")
        self.assertEqual(before,self.snapshot())
        self.cli("archive", APPLY="1", EXPECT=fp)
        self.assertIn("新读法",self.cap.read_text())
        self.assertIn("未改",self.cap.read_text())
        self.assertTrue((self.repo / "specs/archive/demo/report.md").exists())
        after = self.snapshot()
        self.cli("archive", APPLY="1", EXPECT=fp)
        self.assertEqual(after,self.snapshot())
        self.assertEqual(self.git("rev-parse","HEAD"),self.git("rev-parse","main"))

    def test_conflict(self):
        import shutil
        self.fixture()
        fp = self.done()
        other = self.folder.parent/"other"
        shutil.copytree(self.folder,other)
        (other/"spec.md").write_text(self.spec.read_text().replace("demo","other").replace("IMPLEMENTED","DRAFT"))
        before = self.snapshot()
        self.assertIn("other",self.cli("diff",code=1))
        self.cli("archive",code=1,APPLY="1",EXPECT=fp)
        self.assertEqual(before,self.snapshot())

    def test_refuse(self):
        self.fixture()
        self.cli("archive",code=1,APPLY="1",EXPECT="any")
        fp=self.done()
        self.cli("archive","../demo",2,APPLY="1",EXPECT=fp)
        ext=self.repo.parent / "outside"
        ext.write_text("unchanged")
        (self.folder/"evil").symlink_to(ext)
        self.cli("archive",code=2,APPLY="1",EXPECT=fp)
        self.assertEqual(ext.read_text(),"unchanged")
        (self.folder/"evil").unlink()
        self.cap.write_text(self.cap.read_text()+"user")
        self.cli("archive",code=1,APPLY="1",EXPECT=fp)
        self.git("restore",".")
        (self.repo/"specs/archive/demo").mkdir(parents=True)
        self.cli("archive",code=1,APPLY="1",EXPECT=fp)

    def test_recovery(self):
        import spec_archive as archive
        self.fixture()
        fp=self.done()
        previous=Path.cwd()
        os.chdir(self.repo)
        self.addCleanup(os.chdir,previous)
        name="demo"
        cap=self.cap.relative_to(self.repo)
        folder=self.folder.relative_to(self.repo)
        journal=Path(".git/spec-archive.pending")
        before=self.snapshot()
        changes={cap:(cap.read_text(),"changed\n")}
        fp=archive.fingerprint(folder,changes)
        real_replace=archive.replace

        def simulate(exc):
            def fail(path,data):
                if path.name==archive.RECEIPT:
                    raise exc
                real_replace(path,data)
            with mock.patch.object(archive,"replace",fail), self.assertRaises(type(exc)):
                archive.write(journal,folder,changes,fp)

        simulate(OSError("disk full"))
        self.assertEqual(before,self.snapshot())
        simulate(KeyboardInterrupt())
        self.assertTrue(journal.is_file())
        self.cli("archive",APPLY="1",EXPECT=fp)
        self.assertEqual(before,self.snapshot())
        simulate(KeyboardInterrupt())
        cap.write_text("manual")
        self.assertIn(str(cap),self.cli("archive",code=2,APPLY="1",EXPECT=fp))
        self.assertEqual(cap.read_text(),"manual")
        self.assertTrue(journal.is_file())

    def test_lock_and_branch(self):
        import spec_archive as archive
        self.fixture()
        fp=self.done()
        with archive.lock(self.repo.resolve()/".git"):
            self.assertIn("锁",self.cli("archive",code=2,APPLY="1",EXPECT=fp))
        self.git("switch","--detach")
        self.assertIn("branch",self.cli("archive",code=1,APPLY="1",EXPECT=fp))

    def test_changed_main(self):
        self.fixture()
        fp=self.done()
        def change_main(needle):
            self.git("switch","main")
            self.cap.write_text(self.cap.read_text().replace(needle,needle+"改"))
            self.git("add",str(self.cap))
            self.git("commit","-m","other")
            self.git("switch","feat/test")
        change_main("未改")
        self.cli("diff")
        change_main("旧读法")
        before=self.snapshot()
        self.assertIn("冲突",self.cli("archive",code=1,APPLY="1",EXPECT=fp))
        self.assertEqual(before,self.snapshot())

    def test_full_and_mixed_delta(self):
        self.fixture()
        s=self.spec.read_text().replace("Lite","Full")
        s=s.replace("|场景 ID", """|AC-2|ADDED|play.new|新行为|I-1|
|AC-3|REMOVED|play.other|迁移至 play.new|I-1|
|场景 ID""")
        self.spec.write_text(s+"""|S-4|AC-2|正常|原因|操作|结果|
|S-5|AC-3|边界|旧入口|操作|提示新入口|

处置 play.other#1 S-4 新入口保留原行为
""")
        self.tasks.write_text(self.tasks.read_text().replace("AC-1","AC-1 AC-2 AC-3"))
        self.tests.write_text(self.tests.read_text()+"""|V-2|S-4|交互|入口|完成|必测|
|V-3|S-5|交互|旧入口|提示|必测|
""")
        from test_research import seed, record
        seed(self)
        d = record(self)
        review = self.folder/"review.md"
        review.write_text(f"Approval-Digest: {d}\n" + review.read_text())
        self.spec.write_text(self.spec.read_text().replace("DRAFT","IMPLEMENTED"))
        self.tasks.write_text(self.tasks.read_text().replace("[ ]","[x]"))
        self.assertIn("report.md",self.cli(code=1))
        report=self.folder/"report.md"
        report.write_text(f"Digest: {d}\n|测试 ID|环境|输入|实际输出|证据|结果|\n|---|---|---|---|---|---|\n"+
            "".join(f"|{k}|Linux|原始样本|与参考相同|记录{k}|PASS|\n" for k in ("V-1.a","V-1.b","V-1.c","V-2","V-3"))+
            "\n|门禁|证据|结果|\n|---|---|---|\n"+
            "".join(f"|{k}|记录{k}|PASS|\n" for k in ("规格对齐","合入任务","需求追踪","合规与资源","验证执行")))
        out=self.cli("archive")
        self.assertIn("REMOVED",out)
        fp=out.split("EXPECT=")[-1].strip()
        valid = review.read_text()
        review.write_text(valid.split("\n", 1)[1])
        before = self.snapshot()
        for args in ({}, {"APPLY": "1", "EXPECT": fp}):
            self.assertIn("Approval-Digest", self.cli("archive",code=1,**args))
            self.assertEqual(before, self.snapshot())
        review.write_text(valid)
        report.write_text(report.read_text().replace("执行|PASS","执行|BLOCKED"))
        self.assertIn("验证执行",self.cli("archive",code=1,APPLY="1",EXPECT=fp))
        report.write_text(report.read_text().replace("BLOCKED","PASS"))
        self.cli("archive",APPLY="1",EXPECT=fp)
        self.assertNotIn("play.other",self.cap.read_text())
        self.assertNotIn("play.new", self.cap.read_text())
        self.assertIn("### play.new", (self.cap.parent / "rules/new.md").read_text())
        self.cli(name="")
        self.git("add", "specs")
        self.git("commit", "-m", "full archive")
        self.cli("verify", SPEC_BASE=self.git("rev-parse", "main").strip(),
                 SPEC_HEAD=self.git("rev-parse", "HEAD").strip())

    def test_hook_pressure(self):
        self.fixture()
        self.spec.write_text(self.spec.read_text().replace("DRAFT","APPROVED"))
        for path,a,b in [(self.spec,"|AC|","优化播放"),(self.tests,"S-1","S-11"),
                         (self.spec,"S-2","S-1"),(self.spec,"新读法","OPEN-1"),
                         (self.tests,"接着读bc","试一下")]:
            src=path.read_text()
            path.write_text(src.replace(a,b))
            before=self.snapshot()
            self.assertIn("injectSteps",self.hook(lastUserInput="只读评审，不修改"))
            self.assertEqual(before,self.snapshot())
            path.write_text(src)
        self.assertEqual(self.hook(lastUserInput="走 Fast Path"),{})
        self.assertIn("spec-check",str(self.hook(lastUserInput="新的需求")))


if __name__ == "__main__":
    main()
