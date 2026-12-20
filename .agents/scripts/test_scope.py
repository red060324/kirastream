"""Scope authorization and traceability in disposable Git repositories."""
from unittest import TestCase, main
import re
import test_spec_flow as samples
import test_research as trial


def add_item(t, row):
    t.spec.write_text(t.spec.read_text().replace("\n\n|AC|操作", "\n"+row+"\n\n|AC|操作"))


class Scope(TestCase):
    setUp = samples.Changes.setUp
    git = samples.Changes.git
    run_cmd = samples.Changes.run_cmd
    cli = samples.Changes.cli
    fixture = samples.Changes.fixture
    snapshot = samples.Changes.snapshot
    hook = samples.Changes.hook
    done = samples.Changes.done

    def test_out_of_scope_and_positive_controls(self):
        self.fixture()
        initial=self.spec.read_text()
        for sample in ("十秒拦截", "专属动效", "持久化24小时", "评审者新增入口", "服务端图片缓存", "时间校准", "全局重写"):
            with self.subTest(sample=sample):
                self.spec.write_text(initial.replace("新读法|I-1",sample+"|I-2"))
                add_item(self,f"|I-2|PROPOSAL|{sample}|AI|不影响目标|不做|无|")
                self.assertIn("I-2",self.cli("review",code=1))
        for sample in ("取消及关闭响应", "保护旧进度", "区分本地异常", "验证大字"):
            self.spec.write_text(initial.replace("新读法|I-1",sample+"|I-1 I-2"))
            add_item(self,f"|I-2|REQUIRED|{sample}|I-1|不做会破坏原行为|复用既有机制|无|")
            self.cli("review")

    def test_dependency_and_necessity(self):
        self.fixture()
        original=self.spec.read_text()
        for row in ["REQUIRED|保护|I-1|会丢失|无|无", "REQUIRED|新增按钮|I-9|失败|无|无", "REQUIRED|换线|I-1|无|直接重试|无",
                    "REQUIRED|定时|I-2|超时|只改原逻辑|无", "USER|新规则|U-2|缺口|不改|无",
                    "UNKNOWN|保存时长|无|不详|不保存|无", "PROPOSAL|新增|AI|无|不做|U-1"]:
            self.spec.write_text(original.replace("新读法|I-1","新读法|I-1 I-2"))
            add_item(self, "|I-2|"+row+"|")
            self.assertIn("I-2",self.cli(code=1))

    def test_nonbinding_items_cannot_leak(self):
        self.fixture()
        add_item(self,"|I-2|UNKNOWN|是否保存|无|未决|不持久化|无|")
        self.cli()
        for path,a,b in [(self.tests,"输出abc","输出abc I-2"), (self.tasks,"补读","I-2 补读"),
                         (self.spec,"|补齐|","|补齐 I-2|"), (self.tasks,"补读","十秒提示OPEN-1补读")]:
            original=path.read_text()
            path.write_text(original.replace(a,b))
            self.assertIn("I-2" if "I-2" in b else "OPEN-1",self.cli(code=1))
            path.write_text(original)
        self.tasks.write_text(self.tasks.read_text()+"- [ ] [FOLLOW_UP] T-2 AC-1 I-2 仅讨论\n")
        self.cli(code=1)

    def test_confirmed_proposal_keeps_original_source(self):
        self.fixture()
        self.spec.write_text(self.spec.read_text().replace("|U-1|目标|","|U-3|确认|同意原建议|明确回复|\n|U-1|目标|")
                             .replace("新读法|I-1","新读法|I-1 I-2"))
        add_item(self,"|I-2|PROPOSAL|原建议|AI|非必要|不做|U-3|")
        self.cli()
        self.spec.write_text(self.spec.read_text().replace("同意原建议|明确回复","同意原建议|无"))
        self.cli(code=1)

    def test_scope_before_plan_and_stale_baseline(self):
        self.fixture()
        trial.seed(self,True)
        self.review=self.folder/"review.md"
        trial.record(self,True)
        plan=self.folder/"plan.md"
        plan.unlink()
        self.tasks.unlink()
        self.tests.unlink()
        self.spec.write_text(self.spec.read_text().split("|AC|操作")[0])
        self.assertIn("SCOPE",str(self.hook()))
        self.cli("review",STAGE="scope")
        self.spec.write_text(self.spec.read_text().replace("补读范围","擅自扩展"))
        self.assertIn("摘要",self.cli("review",STAGE="scope",code=1))

    def test_baseline_and_scope_metadata(self):
        self.fixture()
        original = self.spec.read_text()
        for field in ("Base:", "Format:", "Risk:"):
            self.spec.write_text(original.replace(field, "Removed:") if field != "Risk:" else original.replace("Tier: Lite", "Tier: Lite\nRisk: high"))
            self.assertIn("范围草稿", self.cli("review", STAGE="scope", code=1))
        self.spec.write_text(original)
        trial.seed(self, True)
        trial.record(self, True)
        review = self.folder/"review.md"
        before = review.read_text()
        for value, match in [("…","基线"),("增加定时","摘要")]:
            review.write_text(before.replace("补读不丢数据", value))
            self.assertIn(match, self.cli("review", STAGE="scope", code=1))

    def test_missing_blind_and_hidden_decision(self):
        self.fixture()
        trial.seed(self,True)
        trial.record(self,True)
        self.review=self.folder/"review.md"
        self.review.write_text(re.sub(r"(?m)^\|范围\|.*\n","",self.review.read_text()))
        self.assertIn("范围", self.cli("review",code=1))
        self.tests.write_text(self.tests.read_text().replace("输出abc","R-2 输出abc"))
        self.assertIn("R-2",self.cli(code=1))

    def test_copy_and_full_hook(self):
        self.fixture()
        trial.seed(self, True)
        add_item(self,"|I-2|PROPOSAL|保存二十四小时|读者建议|无|不保存|无|")
        self.tests.write_text(self.tests.read_text().replace("输出abc","输出abc 保存二十四小时"))
        self.assertIn("文本重合", self.cli())
        self.tests.write_text(self.tests.read_text().replace("输出abc 保存", "输出abc 禁止保存"))
        self.assertIn("文本重合", self.cli())
        self.tests.write_text(self.tests.read_text().replace("输出abc", "输出abc I-2"))
        self.assertIn("范围或交付依据异常",str(self.hook()))

    def test_embedded_and_alternate_task(self):
        self.fixture()
        add_item(self, "|I-2|PROPOSAL|新增|建议|无|不做|无|")
        original = self.spec.read_text()
        self.spec.write_text(original.replace("补读范围","补读范围且执行 I-2"))
        for stage in ("scope", "spec"):
            self.assertIn("I-2", self.cli("review", code=1, STAGE=stage))
        self.spec.write_text(original)
        original_task = self.tasks.read_text()
        self.tasks.write_text(original_task+"* [ ] [FOLLOW_UP] T-2 AC-1 执行 I-2\n")
        self.assertIn("标准列表", self.cli("review", code=1))
        self.tasks.write_text(original_task+"  并执行 I-2。\n")
        self.assertIn("I-2", self.cli("review", code=1))
        self.tasks.write_text(original_task)
        trial.seed(self, True)
        self.spec.write_text(self.spec.read_text().replace("补读范围","采用 R-2 确定范围"))
        self.assertIn("R-2", self.cli("review", STAGE="scope", code=1))

    def test_refused_archive(self):
        self.fixture()
        fp=self.done()
        self.spec.write_text(self.spec.read_text().replace("|新读法|I-1|","|新读法|I-9|"))
        before=self.snapshot()
        self.assertIn("I-9",self.cli("archive",code=1,APPLY="1",EXPECT=fp))
        self.assertEqual(before,self.snapshot())


if __name__=="__main__":
    main()
