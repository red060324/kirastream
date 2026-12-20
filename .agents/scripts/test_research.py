"""Real offline entry points with isolated Git histories."""
import re
from unittest import TestCase, main

import test_spec_flow as fixtures



def seed(case, high=False):
    d = case.folder
    case.spec.write_text(case.spec.read_text().replace("Lite", "Full"))
    (d / "plan.md").write_text("分段读取，保留单流回退")
    (d / "review.md").write_text("Review: SELF\n")
    (d / "evidence").mkdir()
    (d / "evidence/trace.txt").write_text("first=0,next=0")
    case.research = d / "research.md"
    case.research.write_text(f"""Kind: bug
Risk: {'high' if high else 'normal'}
Branch: feat/test
Base: {case.git('rev-parse','HEAD').strip()}

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|补读短段|用户样例|
|U-2|限制|不改协议|用户样例|

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|specs/capabilities/play/spec.md#L1-L3|本地基线|核对读取规则|首段有效|
|E-2|实验|evidence/trace.txt|模拟器|读取短段|重复请求起点|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|模拟器重读|E-1 E-2|核对下一起点|是|
|R-2|未知|手机现场|无|采集真机对照|否|
""")


def record(case, high=False):
    (case.folder/"review.md").write_text("独立基线: 补读不丢数据\n")
    out = case.cli("check")
    spec = re.search(r"^Digest: (\w+)", out, re.M)[1]
    research = re.search(r"^Research-Digest: (\w+)", out, re.M)[1] if high else None
    review = case.folder / "review.md"
    scope = re.search(r"^Scope-Digest: (\w+)",out,re.M)[1]
    lines = [f"独立基线: 补读不丢数据\nReview: INDEPENDENT\nDigest: {spec}\n",
             "|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|",
             "|---|---|---|---|---|---|---|"]
    if high:
        lines.append(f"|调研|调研|reader|{research}|复核对照|手机未知|通过|")
    lines.append(f"|范围|范围|scope-reader|{scope}|无新增功能|单次样例|通过|")
    lines.append(f"|方案|产品 技术 测试|peer|{spec}|补测丢尾段|等长替换|通过|")
    review.write_text("\n".join(lines) + "\n\n处理见复核表。\n")
    return spec


class Evidence(TestCase):
    setUp = fixtures.Changes.setUp
    git = fixtures.Changes.git
    run_cmd = fixtures.Changes.run_cmd
    cli = fixtures.Changes.cli
    fixture = fixtures.Changes.fixture
    snapshot = fixtures.Changes.snapshot
    hook = fixtures.Changes.hook

    def start(self):
        self.fixture()
        seed(self, high=True)
        self.review = self.folder/"review.md"

    def test_research_before_spec(self):
        self.start()
        for p in list(self.folder.glob("*.md")):
            if p != self.research:
                p.unlink()
        before = self.snapshot()
        self.assertIn("Research-Digest:",self.cli("research"))
        self.assertIn("调研",self.cli("review",code=1,STAGE="research"))
        msg = str(self.hook())
        self.assertIn("RESEARCH",msg)
        self.assertNotIn("缺少 tasks",msg)
        self.assertEqual(before,self.snapshot())

    def test_evidence(self):
        self.start()
        original = self.research.read_text()
        for a,b,needle in [
            ("#L1-L3","#L1-L999","E-1"),
            ("play/spec.md","ghost.kt","E-1"),
            ("evidence/trace.txt","../trace.txt","E-2"),
            ("evidence/trace.txt","evidence/missing.txt","E-2"),
            ("E-1 E-2","E-9","R-1"),
            ("E-1 E-2","无","R-1"),
            ("真机对照|否","真机对照|是","R-2"),
            ("已验证","待验证假设","R-1"),
            ("实验","外部","E-2"),
            ("E-2|实验","E-1|实验","E-1"),
            ("|重复请求起点|","|TODO|","占位")]:
            with self.subTest(b=b):
                self.research.write_text(original.replace(a,b))
                self.assertIn(needle,self.cli("research",code=1))
        self.research.write_text(original)
        (self.folder/"evidence/link").symlink_to(self.repo.parent)
        self.cli("research",code=2)

    def test_versions(self):
        self.start()
        record(self,True)
        before=self.snapshot()
        self.cli("review",STAGE="research")
        self.cli("review")
        self.assertEqual(before,self.snapshot())
        self.tasks.write_text(self.tasks.read_text()+"附加审查\n")
        self.cli("review",STAGE="research")
        self.assertIn("摘要",self.cli("review",code=1))
        record(self,True)
        (self.folder/"evidence/trace.txt").write_text("different")
        self.assertIn("摘要",self.cli("review",code=1,STAGE="research"))
        self.assertIn("摘要",self.cli("review",code=1))
        self.spec.write_text(self.spec.read_text().replace("DRAFT","APPROVED"))
        self.cli("check",code=1)

    def test_roles_and_findings(self):
        self.start()
        record(self,True)
        original=self.review.read_text()
        for a,b in [("产品 技术 测试","产品 技术"),("peer","SELF"),("通过","退回")]:
            self.review.write_text(original.replace(a,b))
            self.cli("review",code=1)
        self.review.write_text(original+"""
|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|方案|Major|V-1|漏字节|核对输出|未解决|原测试遗漏|
""")
        self.assertIn("REV-1",self.cli("review",code=1))
        self.review.write_text(self.review.read_text().replace("未解决","已复核"))
        self.cli("review")
        self.review.write_text(self.review.read_text().replace("已复核","延期"))
        self.spec.write_text(self.spec.read_text().replace("DRAFT","APPROVED"))
        self.assertIn("REV-1",self.cli("check",code=1))
        self.assertIn("REV-1",self.cli("archive",code=1,APPLY="1",EXPECT="wrong"))

    def test_real_make_and_advisory(self):
        self.start()
        before=self.snapshot()
        for target in ("research-check","spec-review-check"):
            cmd = ["make","-sf",str(fixtures.ROOT/"Makefile"),target,"CHANGE=demo"]
            if target=="research-check":
                self.assertIn("Research-Digest",self.run_cmd(*cmd))
                record(self,True)
                before=self.snapshot()
            else:
                self.assertIn("Digest",self.run_cmd(*cmd))
        self.assertEqual(before,self.snapshot())
        self.cli("research","",2)
        self.cli("review",code=2,STAGE="mistyped")

    def test_legacy_full_and_manual_rebinding(self):
        self.start()
        d=record(self,True)
        self.tasks.write_text(self.tasks.read_text()+"new\n")
        new=re.search(r"^Digest: (\w+)",self.cli(),re.M)[1]
        self.review.write_text(self.review.read_text().replace(d,new,1))
        self.assertIn("摘要",self.cli("review",code=1))
        self.research.unlink()
        self.spec.write_text(self.spec.read_text().replace("DRAFT","APPROVED"))
        self.assertIn("research.md",self.cli("check",code=1))

    def test_independent_lite(self):
        self.fixture()
        self.cli("review")
        self.spec.write_text(self.spec.read_text().replace("Tier: Lite","Tier: Lite\nRisk: elevated"))
        (self.folder/"review.md").write_text("Review: SELF\n")
        self.cli("review",code=1)
        record(self)
        self.cli("review")
        self.tests.write_text(self.tests.read_text()+"\n## 实测结果\n"+self.tests.read_text().replace("V-1","V-8"))
        self.cli("review",code=1)

    def test_optional_review(self):
        self.start()
        record(self)
        self.assertIn("调研", self.cli("review",code=1))
        self.research.write_text(self.research.read_text().replace("high","normal"))
        record(self)
        self.cli("review")
        record(self,True)
        self.review.write_text(self.review.read_text().replace("手机未知|通过","手机未知|退回"))
        self.cli("review",code=1,STAGE="research")

    def test_detached_rows_and_version(self):
        self.start()
        record(self,True)
        r=self.review.read_text()
        decline=next(s for s in r.splitlines() if s.startswith("|方案|")).replace("通过","退回")
        for row in [decline,"REV-2|方案|Major|V-1|丢内容|补测|未解决|原测试遗漏|","Major 未解决"]:
            with self.subTest(row=row):
                self.review.write_text(r+"\n"+row+"\n")
                self.cli("review",code=1)
        self.review.write_text(r)
        src=self.research.read_text()
        self.research.write_text(src+"\n|R-3|未知|关键冲突|无|补查|是|\n")
        self.cli("research",code=1)
        self.research.write_text(src.replace("本地基线","0"*40))
        self.cli("research",code=1)
        self.research.write_text(src)
        self.tests.write_text(self.tests.read_text()+"\n## 实测结果\n"+self.tests.read_text().replace("V-1","V-8"))
        self.assertIn("摘要", self.cli("review",code=1))


if __name__ == "__main__":
    main()
