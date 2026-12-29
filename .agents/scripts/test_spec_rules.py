"""Behavioral capability regressions in complete, disposable local Git histories."""
import os
import subprocess
import sys
from unittest import TestCase, main, mock

import spec_format
import spec_rules
from spec_verify import verify_objects
import test_spec_flow as old


class Repository:
    setUp = old.Changes.setUp
    git = old.Changes.git
    run_cmd = old.Changes.run_cmd
    cli = old.Changes.cli
    fixture = old.Changes.fixture
    snapshot = old.Changes.snapshot

    def start(self, *, mixed=False):
        self.repo = self.repo.resolve()
        self.fixture()
        self.template = self.spec.read_text().split("|AC|操作")[0]
        self.rules = self.cap.parent / "rules"
        self.nav = self.cap.parents[1] / "nav/spec.md"
        self.source = self.cap.parent / "rules/old.md"
        self.new = self.cap.parent / "rules/new.md"
        self.archive = self.repo / "specs/archive"
        self.journal = self.repo / ".git/spec-archive.pending"
        if mixed:
            self.git("switch", "main")
            self.rules.mkdir()
            self.source.write_text("### play.old\n旧入口\n- 正常 | 打开 | 操作 | 跳转\n")
            (self.rules / "fixed.md").write_text("### play.fixed\n第一段\n\n第二段\n- 边界 | 断网 | 操作 | 保留\n")
            self.nav.parent.mkdir()
            self.nav.write_text("# 导航\n\n### nav.route\n引用 play.old\n- 正常 | 打开 | 操作 | 跳转\n")
            self.cap.write_bytes(self.cap.read_text().replace("未改", "原段落  \n\n  未改").replace("\n", "\r\n").encode())
            self.git("add", "specs/capabilities")
            self.git("commit", "-m", "both layouts")
            self.git("switch", "-C", "feat/test")
        self.base = self.git("rev-parse", "HEAD").strip()

    def proposal(self, actions, *, name="demo", dispositions=True):
        """Real Lite tables, trace IDs, proof and digest. No production shortcuts."""
        self.folder = self.repo / "specs/changes" / name
        self.folder.mkdir(parents=True, exist_ok=True)
        self.spec = self.folder / "spec.md"
        self.report = self.folder / "report.md"
        self.tasks = self.folder / "tasks.md"
        self.tests = self.folder / "test-plan.md"
        branch = self.git("branch", "--show-current").strip()
        prefix = self.template.replace("Spec ID: demo", f"Spec ID: {name}").replace("feat/test", branch)
        prefix = prefix.replace("DRAFT", "IMPLEMENTED")
        prefix = "\n".join(("Base: " + self.base if line.startswith("Base: ") else line) for line in prefix.splitlines())
        table = ["|AC|操作|能力 ID|行为全文|范围 ID|", "|---|---|---|---|---|"]
        scenes = ["|场景 ID|AC|类型|前提|触发|预期|", "|---|---|---|---|---|---|"]
        tests = ["|测试 ID|场景 ID|方法|输入|可观察断言|级别|", "|---|---|---|---|---|---|"]
        proof = ["|测试 ID|环境|输入|实际输出|证据|结果|", "|---|---|---|---|---|---|"]
        reasons, refs = [], []
        for i, (op, key, body) in enumerate(actions, 1):
            refs.append(f"AC-{i}")
            table.append(f"|AC-{i}|{op}|{key}|{body}|I-1|")
            if op != "ADDED" and dispositions:
                reasons.append(f"处置 {key}#1 S-{3*i-2} 已覆盖旧场景")
            for j, kind in enumerate(("正常", "边界", "保留"), 1):
                sid = (i - 1) * 3 + j
                scenes.append(f"|S-{sid}|AC-{i}|{kind}|已打开|操作|{key} 完成|")
                tests.append(f"|V-{sid}|S-{sid}|实测|样本|已完成|必测|")
                proof.append(f"|V-{sid}|本地|样本|已完成|取证{sid}|PASS|")
        self.spec.write_text("\n".join([prefix, *table, *scenes, "", *reasons, ""]))
        self.tasks.write_text("- [x] [PRE_MERGE] T-1 " + " ".join(refs) + " 记录结果\n")
        self.tests.write_text("\n".join(tests) + "\n")
        self.report.write_text("Digest: " + spec_format.digest(self.folder) + "\n" + "\n".join(proof) + "\n")

    def preview(self):
        return self.cli("archive", self.folder.name).split("EXPECT=")[-1].strip()

    def apply(self, fp=None):
        return self.cli("archive", self.folder.name, APPLY="1", EXPECT=fp or self.preview())

    def commit(self, message):
        self.git("add", "specs")
        self.git("commit", "-m", message)
        return self.git("rev-parse", "HEAD").strip()


class Rules(Repository, TestCase):
    def test_lookup_domain_id_cross_reference_and_receipt(self):
        self.start(mixed=True)
        self.proposal([("ADDED", "play.new", "新入口")])
        self.apply()
        self.proposal([("MODIFIED", "play.new", "下一版")], name="draft")
        self.spec.write_text(self.spec.read_text().replace("IMPLEMENTED", "DRAFT"))
        before = self.snapshot()
        single = self.cli("rules", RULE="play.new")
        self.assertIn(single.strip(), self.cli("rules", DOMAIN="play"))
        for expected in ("play/rules/new.md:1", "新入口", "S-1", "V-1", "report.md:", "PASS",
                         "changes/draft/spec.md", "DRAFT AC-1", "archive/demo/spec.md", ".spec-receipt.json"):
            self.assertIn(expected, single)
        self.assertIn("来源 未知", self.cli("rules", RULE="play.read"))
        self.assertIn("引用 play.old → specs/capabilities/play/rules/old.md:1", self.cli("rules", RULE="nav.route"))
        self.assertIn("被 nav.route 引用", self.cli("rules", RULE="play.old"))
        self.cli("rules", code=2, RULE="play.old", DOMAIN="nav")
        self.assertEqual(before, self.snapshot())
        (self.archive / "demo/report.md").write_text("人工变更")
        self.assertIn("凭据失配", self.cli("rules", RULE="play.new"))

    def test_blob_adapter_committed_working_deletion_and_intent(self):
        self.start(mixed=True)
        self.proposal([("MODIFIED", "play.fixed", "提案")])
        root = self.repo.resolve()
        before = spec_rules.git_catalog(root, self.base)
        self.assertEqual(before, spec_rules.worktree_catalog(root))
        fixed = self.rules / "fixed.md"
        old = spec_rules.parse_rule_file(str(fixed.relative_to(self.repo)), fixed.read_text())
        fixed.unlink()
        self.assertNotIn("play.fixed", spec_rules.worktree_catalog(root))
        self.assertIn("play.fixed", old)
        self.assertIn("无现行定义", self.cli("rules", RULE="play.fixed"))
        self.assertIn("play.fixed", self.cli("diff", code=1))
        self.assertEqual(before, spec_rules.git_catalog(root, self.base))

    def test_malformed_catalog_aborts_every_consumer(self):
        self.start()
        self.proposal([("ADDED", "play.new", "规则")])
        fp = self.preview()
        self.rules.mkdir()
        outside = self.repo.parent / "outside"
        outside.write_text("私有资料")
        for name, content in (
                ("read.md", b"### play.read\ncopy"), ("bad.md", b"### play.bad\na\n### play.bad\nb"),
                ("bad.md", b"### other.bad\nbody"), ("bad.md", b"### play.wrong\nbody"),
                ("BAD.md", b"### play.bad\nbody"), ("bad.MD", b"### play.bad\nbody"),
                ("bad.md", b"\xff"), ("bad.md", b""), ("bad.md", b"### play.bad\nbody\n- broken"),
                ("bad.md", "link"), ("bad.md", "unreadable"), ("bad.md", "pipe"), ("bad.md", "executable")):
            with self.subTest(name=name, content=content):
                target = self.rules / name
                if content == "link":
                    target.symlink_to(outside)
                elif content == "pipe":
                    os.mkfifo(target)
                elif isinstance(content, str):
                    target.write_text("### play.bad\nbody\n")
                    target.chmod(0 if content == "unreadable" else 0o755)
                else:
                    target.write_bytes(content)
                try:
                    for action in ("check", "diff", "archive"):
                        msg = self.cli(action, code=2, APPLY="1", EXPECT=fp)
                        self.assertIn("play/rules/" + name, msg)
                        if name == "read.md":
                            self.assertIn("play/spec.md", msg)
                    self.assertFalse(self.new.exists() or self.journal.exists() or self.archive.exists())
                finally:
                    target.unlink()
        self.rules.rmdir()
        self.rules.symlink_to(self.repo.parent)
        with mock.patch.object(spec_rules, "read_file", wraps=spec_rules.read_file) as read:
            with self.assertRaisesRegex(ValueError, "rules"):
                spec_rules.worktree_files(self.repo.resolve())
            self.assertFalse(any("rules" in call.args[0].parts for call in read.call_args_list))
        self.assertEqual(outside.read_text(), "私有资料")

    def test_three_and_six_two_orders(self):
        self.start()
        old = self.cap.read_text()
        paths = [self.repo.parent / n for n in ("left", "base", "right")]
        for p, count in zip(paths, (3, 0, 6)):
            p.write_text(old + "".join(f"\n### play.r{count}-{i}\nadded\n" for i in range(count)))
        merged = subprocess.run(["git", "merge-file", "--stdout", *paths], cwd=self.repo, env=self.env, capture_output=True)
        self.assertEqual((merged.returncode, merged.stdout.count(b"<<<<<<< ")), (1, 1))
        heads, touched = [], []
        for number in (3, 6):
            if heads:
                self.git("switch", "-c", "feat/right", self.base)
            self.proposal([("ADDED", f"play.r{number}-{i}", "新增") for i in range(number)],
                          name="demo" if not heads else "right")
            self.apply()
            head = self.commit(f"add {number}")
            heads.append(head)
            touched.append(set(self.git("diff", "--name-only", self.base, head, "--", "specs/capabilities").splitlines()))
            self.assertEqual(len(touched[-1]), number)
        self.assertFalse(touched[0] & touched[1])
        trees = []
        for i, (left, right) in enumerate((heads, heads[::-1])):
            verify_objects(left, right, self.repo)
            self.git("switch", "-c", f"merged-{i}", left)
            self.git("merge", "--no-ff", "--no-edit", right)
            trees.append(self.git("rev-parse", "HEAD^{tree}"))
            self.assertEqual(old, self.cap.read_text())
            catalog = spec_rules.worktree_catalog(self.repo.resolve())
            added = [r for k, r in catalog.items() if k.startswith(("play.r3-", "play.r6-"))]
            self.assertEqual((len(added), sum(len(r.scenes) for r in added)), (9, 27))
            verify_objects(self.base, self.git("rev-parse", "HEAD").strip(), self.repo)
        self.assertEqual(trees[0], trees[1])

    def test_staged_unstaged_renamed_and_changed_main(self):
        self.start(mixed=True)
        self.proposal([("MODIFIED", "play.fixed", "提案")])
        fp = self.preview()
        fixed = self.rules / "fixed.md"
        original = fixed.read_text()
        fixed.write_text(original + "staged")
        self.git("add", str(fixed))
        fixed.write_text(original)
        self.assertIn("play.fixed", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
        self.git("restore", "--staged", str(fixed))
        fixed.unlink()
        self.cap.write_bytes(self.cap.read_bytes() + original.encode())
        self.assertIn("冲突", self.cli("diff", code=1))
        self.git("restore", "specs/capabilities")
        self.git("switch", "main")
        fixed.unlink()
        self.git("add", "specs/capabilities")
        self.git("commit", "-m", "delete target")
        self.git("switch", "feat/test")
        self.assertIn("play.fixed", self.cli("diff", code=1))
        self.assertEqual(original, fixed.read_text())

    def test_index_only_collision_across_layouts(self):
        self.start()
        self.proposal([("ADDED", "play.new", "独立规则")])
        fp = self.preview()
        original = self.cap.read_bytes()
        self.cap.write_bytes(original + b"\n### play.new\nonly staged\n")
        self.git("add", str(self.cap))
        self.cap.write_bytes(original)
        before = self.snapshot()
        self.assertIn("play.new", self.cli("diff", code=1))
        self.assertIn("play.new", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
        self.assertEqual(before, self.snapshot())
        self.git("restore", "--staged", str(self.cap))
        self.git("rm", "--cached", str(self.cap))
        before = self.snapshot()
        self.assertIn("play.new", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
        self.assertEqual(before, self.snapshot())
        self.cap.write_bytes(original + b"\n### play.unrelated\nonly staged\n")
        self.git("add", str(self.cap))
        self.cap.write_bytes(original)
        self.apply()
        self.assertIn("play.new", self.new.read_text())
        self.assertIn("play.unrelated", self.git("show", ":specs/capabilities/play/spec.md"))

    def test_index_duplicate_of_legacy_target_and_new_consumer(self):
        self.start(mixed=True)
        self.proposal([("MODIFIED", "play.read", "修订原文")])
        fp = self.preview()
        duplicate = self.rules / "read.md"
        duplicate.write_text("### play.read\n另一份\n")
        self.git("add", str(duplicate))
        duplicate.unlink()
        self.assertIn("play.read", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
        self.git("restore", "--staged", str(duplicate))
        self.proposal([("REMOVED", "play.fixed", "迁移至 play.read")])
        fp = self.preview()
        old = self.nav.read_text()
        self.nav.write_text(old + "引用 play.fixed\n")
        self.git("add", str(self.nav))
        self.nav.write_text(old)
        self.assertIn("play.fixed", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
        self.assertTrue((self.rules / "fixed.md").is_file())

    def test_sentence_end_reference_prevents_dangling_migration(self):
        self.start(mixed=True)
        self.git("switch", "main")
        self.nav.write_text("### nav.route\nSee play.old. Ignore play.unknown.kt and build.gradle.kts.\n")
        self.git("add", str(self.nav))
        self.git("commit", "-m", "reference with punctuation")
        self.git("switch", "-C", "feat/test")
        self.base = self.git("rev-parse", "HEAD").strip()
        self.proposal([("REMOVED", "play.old", "迁移到 play.read")])
        self.assertIn("被 nav.route 引用", self.cli("rules", RULE="play.old"))
        self.assertIn("play.old 无目标", self.cli("archive", code=1))
        self.proposal([("MODIFIED", "nav.route", "无需引用"), ("REMOVED", "play.old", "迁移到 play.gone.")])
        self.assertIn("play.gone", self.cli("archive", code=1))
        self.assertTrue(self.source.exists())

    def test_same_id_and_unrelated_main_advance(self):
        self.start()
        self.proposal([("ADDED", "play.new", "新行为")])
        fp = self.preview()
        for key in ("another", "new"):
            self.git("switch", "main")
            self.rules.mkdir(exist_ok=True)
            (self.rules / (key + ".md")).write_text(f"### play.{key}\nother\n")
            self.git("add", "specs/capabilities")
            self.git("commit", "-m", key)
            self.git("switch", "feat/test")
            if key == "another":
                self.assertNotEqual(fp, self.preview())
                self.assertIn("指纹不符", self.cli("archive", code=1, APPLY="1", EXPECT=fp))
            else:
                self.assertIn("play.new", self.cli("diff", code=1))

    def test_existing_positions_and_incoming_references(self):
        self.start(mixed=True)
        actions = [("MODIFIED", "play.read", "修订"), ("REMOVED", "play.old", "迁移至 play.new"),
                   ("ADDED", "play.new", "新入口"), ("MODIFIED", "play.fixed", "修订独立文件")]
        self.proposal(actions)
        before = self.snapshot()
        for action in ("diff", "archive"):
            self.assertIn("引用 play.old 无目标", self.cli(action, code=1, APPLY="1", EXPECT="invalid"))
        self.assertEqual(before, self.snapshot())
        actions.append(("MODIFIED", "nav.route", "引用 play.new"))
        self.proposal(actions, dispositions=False)
        self.assertIn("处置 play.old#1", self.cli(code=1))
        self.proposal(actions)
        untouched = self.cap.read_bytes().split(b"### play.other")[1]
        docs = {p.name: p.read_bytes() for p in self.folder.iterdir()}
        self.apply()
        self.assertEqual(untouched, self.cap.read_bytes().split(b"### play.other")[1])
        self.assertIn(b"### play.read\r\n", self.cap.read_bytes())
        self.assertFalse(self.source.exists())
        self.assertTrue(self.new.exists())
        self.assertIn("修订独立文件", (self.rules / "fixed.md").read_text())
        self.assertIn("引用 play.new", self.nav.read_text())
        for name, data in docs.items():
            self.assertEqual((self.archive / "demo" / name).read_bytes(), data)
        history = self.cli("rules", RULE="play.old")
        self.assertIn("无现行定义", history)
        self.assertIn("AC-2 REMOVED", history)
        self.assertIn("archive/demo/spec.md", history)
        self.cli(name="")
        head = self.commit("mixed change")
        verify_objects(self.base, head, self.repo)
        self.cli("verify", SPEC_BASE=self.base, SPEC_HEAD=head)

    def test_read_only_rollback_round_trip(self):
        self.start(mixed=True)
        self.proposal([("ADDED", "play.new", "第三条")])
        self.apply()
        before = self.snapshot()
        patch = subprocess.check_output([sys.executable, "-B", old.CLI, "rollback"], cwd=self.repo,
                                        env=self.env, stderr=subprocess.PIPE)
        self.assertEqual(before, self.snapshot())
        history = self.cli("rules", RULE="play.new").split("来源 ")[1:]
        originals = spec_rules.worktree_catalog(self.repo.resolve())
        for opts in (["--check"], []):
            result = subprocess.run(["git", "apply", *opts, "-"], cwd=self.repo, env=self.env,
                                    input=patch, capture_output=True)
            self.assertEqual(result.returncode, 0, result.stderr)
        restored = spec_rules.worktree_catalog(self.repo.resolve())
        self.assertEqual({k: (v.block, v.scenes, v.references) for k, v in originals.items()},
                         {k: (v.block, v.scenes, v.references) for k, v in restored.items()})
        self.assertTrue(all(v.path.endswith("/spec.md") for v in restored.values()))
        self.assertEqual(history, self.cli("rules", RULE="play.new").split("来源 ")[1:])
        self.assertEqual(self.cli("rollback"), "")

    def test_two_confirmed_archives_on_distinct_legacy_paragraphs(self):
        self.start()
        self.proposal([("MODIFIED", "play.read", "新读法")])
        self.apply()
        self.commit("first archive")
        self.proposal([("MODIFIED", "play.other", "新操作")], name="another")
        self.apply()
        self.cli(name="")
        head = self.commit("second archive")
        verify_objects(self.base, head, self.repo)
        self.assertIn("新读法", self.cap.read_text())
        self.assertIn("新操作", self.cap.read_text())

    def test_trusted_reader_rejects_stale_receipt_duplicate_and_late_edit(self):
        self.start()
        self.proposal([("ADDED", "play.new", "新行为")])
        self.apply()
        head = self.commit("archive")
        verify_objects(self.base, head, self.repo)
        for p, append in ((self.archive / "demo/report.md", "\nedit"),
                          (self.new, "\nedit"), (self.cap, "\n### play.new\ndouble")):
            with self.subTest(p=p):
                self.git("switch", "--detach", head)
                p.write_text(p.read_text() + append)
                altered = self.commit("bad")
                with self.assertRaises(ValueError):
                    verify_objects(self.base, altered, self.repo)
        self.cli("verify", code=2, SPEC_BASE="HEAD", SPEC_HEAD=head)


if __name__ == "__main__":
    main()
