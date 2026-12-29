"""Recompute ordinary archive receipts after corrupting the underlying evidence."""
from unittest import TestCase, main
from unittest.mock import patch

import spec_archive
import spec_format
from spec_objects import tree
from spec_receipt import RECEIPT, encoded, load_record, receipt, validate_receipt
from spec_verify import verify_objects
import test_research
from test_spec_rules import Repository


class ArchiveProof(Repository, TestCase):
    def sample(self, *, inline=False, full=False):
        self.start()
        self.proposal([("ADDED", "play.new", "独立规则")])
        if inline:
            self.tasks.write_text(self.tasks.read_text() + "- [ ] [FOLLOW_UP] T-2 AC-1 后续回访\n")
            report = self.report.read_text().split("\n", 1)[1]
            text = self.tests.read_text() + "\n## 实测结果\nDigest: " + spec_format.digest(self.folder) + "\n" + report
            self.tests.write_bytes(text.replace("\n", "\r\n").encode())
            self.report.unlink()
        if full:
            self.spec.write_text(self.spec.read_text().replace("IMPLEMENTED", "DRAFT"))
            test_research.seed(self)
            (self.folder / "evidence/raw.bin").write_bytes(b"\xff\x00")
            digest = test_research.record(self)
            review = self.folder / "review.md"
            review.write_text(f"Approval-Digest: {digest}\n" + review.read_text())
            self.spec.write_text(self.spec.read_text().replace("DRAFT", "IMPLEMENTED"))
            rows = self.report.read_text().split("\n", 1)[1]
            self.report.write_text(f"Digest: {digest}\n" + rows + "\n|门禁|证据|结果|\n|---|---|---|\n" +
                                   "".join(f"|{k}|记录{k}|PASS|\n" for k in sorted(spec_format.GATES)))
        self.apply()
        self.path = self.archive / "demo"
        self.head = self.commit("archive accepted change")
        verify_objects(self.base, self.head, self.repo)

    def reissue(self, **bindings):
        path = self.path / RECEIPT
        record = load_record(path.read_bytes())
        record["bindings"].update(bindings)
        record["files"] = spec_archive.materials(self.path)
        result = receipt(record)
        validate_receipt(result, "demo", record["files"], result["preview"])
        path.write_bytes(encoded(result))
        return self.commit("reissue internally consistent receipt")

    def test_reissued_receipt_cannot_hide_missing_results_or_incomplete_tasks(self):
        self.sample()
        for name, source, replacement, error in (
                ("tasks.md", "[x]", "[ ]", "T-1"),
                ("report.md", "|PASS|", "|BLOCKED|", "V-1"),
                ("report.md", "|V-2|本地|样本|已完成|取证2|PASS|\n", "", "V-2"),
                ("report.md", "取证3", "未测", "V-3")):
            with self.subTest(name=name, error=error):
                self.git("switch", "--detach", self.head)
                path = self.path / name
                self.assertIn(source, path.read_text())
                path.write_text(path.read_text().replace(source, replacement, 1))
                altered = self.reissue()
                with self.assertRaisesRegex(ValueError, error):
                    verify_objects(self.base, altered, self.repo)
                self.assertIn(error, self.cli("check", name="", code=2))

    def test_binding_must_be_an_available_commit_in_the_selected_object_store(self):
        self.sample()
        tree_id = self.git("rev-parse", "HEAD^{tree}").strip()
        for key, ref in (("base", "0" * 40), ("head", "0" * 40), ("main", "f" * 40), ("main", tree_id),
                         ("base", self.head), ("head", self.head), ("main", self.head)):
            with self.subTest(key=key, ref=ref):
                self.git("switch", "--detach", self.head)
                if key == "base":
                    spec, report = self.path / "spec.md", self.path / "report.md"
                    spec.write_text(spec.read_text().replace(self.base, ref))
                    report.write_text("Digest: " + spec_format.digest(self.path) + "\n" +
                                      report.read_text().split("\n", 1)[1])
                altered = self.reissue(**{key: ref})
                with self.assertRaisesRegex(ValueError, "基线"):
                    verify_objects(self.base, altered, self.repo)

    def test_preview_snapshots_compare_only_the_targeted_definition_once(self):
        self.start()
        self.proposal([("MODIFIED", "play.read", "新行为")])
        self.apply()
        self.path = self.archive / "demo"
        head = self.commit("change one paragraph")
        for original in ("未改", "旧读法"):
            with self.subTest(original=original):
                self.git("switch", "--detach", self.base)
                self.cap.write_text(self.cap.read_text().replace(original, "另一个版本"))
                other = self.commit("different preview snapshot")
                self.git("switch", "--detach", head)
                altered = self.reissue(head=other, main=other)
                with patch("spec_verify.tree", wraps=tree) as read:
                    if original == "旧读法":
                        with self.assertRaisesRegex(ValueError, "play.read"):
                            verify_objects(self.base, altered, self.repo)
                    else:
                        verify_objects(self.base, altered, self.repo)
                refs = [call.args[1] for call in read.call_args_list]
                self.assertCountEqual(refs, [self.base, altered, other])

    def test_inline_crlf_results_and_open_followup_read_only_the_selected_objects(self):
        self.sample(inline=True)
        tests = self.path / "test-plan.md"
        tests.write_bytes(tests.read_bytes().replace(b"|PASS|", b"|BLOCKED|"))
        altered = self.reissue()
        before = self.snapshot()
        with patch.object(spec_format, "content", side_effect=AssertionError("worktree read")):
            verify_objects(self.base, self.head, self.repo)
            with self.assertRaisesRegex(ValueError, "V-1"):
                verify_objects(self.base, altered, self.repo)
        self.assertEqual(before, self.snapshot())

    def test_full_gate_failure_survives_reissued_receipt(self):
        self.sample(full=True)
        report = self.path / "report.md"
        report.write_text(report.read_text().replace("验证执行|PASS|", "验证执行|BLOCKED|"))
        altered = self.reissue()
        with self.assertRaisesRegex(ValueError, "验证执行"):
            verify_objects(self.base, altered, self.repo)

    def test_inline_result_locations_keep_original_lines(self):
        self.start()
        self.proposal([("ADDED", "play.new", "独立规则")])
        report = self.report.read_text()
        self.report.unlink()
        source = self.tests.read_text() + "\n## 实测结果\n" + report
        for newline in ("\n", "\r\n"):
            with self.subTest(newline=repr(newline)):
                self.tests.write_bytes(source.replace("\n", newline).encode())
                result = self.cli("rules", RULE="play.new")
                for vid in ("V-1", "V-2", "V-3"):
                    line, = (n for n, row in enumerate(source.splitlines(), 1) if row.startswith(f"|{vid}|本地|"))
                    self.assertIn(f"{vid} specs/changes/demo/test-plan.md:{line} PASS", result)
        self.apply()
        self.assertIn("specs/archive/demo/test-plan.md:11 PASS", self.cli("rules", RULE="play.new"))

    def test_cannot_drop_retired_scene_or_scope_with_reissued_receipt(self):
        self.start()
        self.proposal([("MODIFIED", "play.read", "修订")])
        self.apply()
        self.path = self.archive / "demo"
        self.head = self.commit("accepted replacement")
        for old, new, error in (("处置 play.read#1 S-1 已覆盖旧场景", "", "处置 play.read#1"),
                                ("|修订|I-1|", "|修订|I-9|", "I-9")):
            with self.subTest(old=old):
                self.git("switch", "--detach", self.head)
                spec = self.path / "spec.md"
                self.assertIn(old, spec.read_text())
                spec.write_text(spec.read_text().replace(old, new))
                report = self.path / "report.md"
                report.write_text("Digest: " + spec_format.digest(self.path) + "\n" +
                                  report.read_text().split("\n", 1)[1])
                altered = self.reissue()
                with self.assertRaisesRegex(ValueError, error):
                    verify_objects(self.base, altered, self.repo)
                self.assertIn(error, self.cli("check", name="", code=2))

    def test_full_review_is_more_than_matching_digests(self):
        self.sample(full=True)
        review = self.path / "review.md"
        original = review.read_text()
        for fragment, replacement in (("|范围|范围|", None), ("|方案|产品 技术 测试|", None),
                                      ("独立基线:", None), ("|通过|", "|退回|"),
                                      ("Review: INDEPENDENT", "Review: SELF")):
            with self.subTest(fragment=fragment):
                self.assertIn(fragment, original)
                if replacement is None:
                    data = "".join(line for line in original.splitlines(True) if not line.startswith(fragment))
                else:
                    data = original.replace(fragment, replacement)
                review.write_text(data)
                altered = self.reissue()
                with self.assertRaises(ValueError):
                    verify_objects(self.base, altered, self.repo)
                self.cli("check", name="", code=2)
                verify_objects(self.base, self.head, self.repo)

    def test_unchanged_historical_evidence_is_not_rejudged(self):
        self.sample()
        tasks = self.path / "tasks.md"
        tasks.write_text(tasks.read_text().replace("[x]", "[ ]"))
        historical = self.reissue(head="0" * 40)
        self.proposal([("ADDED", "play.next", "新规则")], name="next")
        self.apply()
        latest = self.commit("unrelated new archive")
        verify_objects(historical, latest, self.repo)
        with self.assertRaises(ValueError):
            verify_objects(self.base, latest, self.repo)


if __name__ == "__main__":
    main()
