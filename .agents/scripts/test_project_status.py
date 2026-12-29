"""End-to-end checks in disposable repositories. Neither query may write."""
import re
import shutil

from test_project_fixture import ACTIVE, APP, LocalRepo, doc, report, write


class Project(LocalRepo):
    def test_two_views_and_merge(self):
        """V-1.a/b, V-2.a, V-7.a, V-8.a/b/c/d, V-10.a."""
        self.nine()
        out = self.make()
        detail = self.make("parallel-check")
        self.assertIn("工作区 9", out)
        for alias in ("admin", "windows"):
            self.assertRegex(out, alias + r".*本地 7")
        self.assertRegex(out, r"old.*独有 0.*本地 0")
        self.assertNotIn("独有 466", out)
        for i in range(6):
            self.assertIn(f"feat{i}", out)
        self.assertIn("episode", out)
        self.assertIn("APPROVED", out)
        self.assertIn("V-1.b@32", out)
        self.assertIn("合入任务@75", out)
        self.assertIn("验证执行@78", out)
        self.assertNotIn("V-8@", out)
        self.assertIn("未跟踪 7", out)
        self.assertIn("Windows", out)
        self.assertIn("Android", out)
        self.assertIn("Settings.kt", detail)
        self.assertIn("spec.md:16", detail)
        self.assertIn("文本冲突", detail)
        self.assertIn("文本干净", detail)
        self.assertRegex(detail, r"规则 (3/6|6/3).*交集 0")
        key = lambda t: re.search("证据版本 ([a-f0-9]+)", t)[1]
        self.assertEqual(key(out), key(detail))
        self.assertEqual(set(re.findall(r"\[([0-9a-f]{10})\]", out)),
                         set(re.findall(r"\[([0-9a-f]{10})\]", detail)))
        self.assertRegex(detail, r"(desktop.*↔.*player|player.*↔.*desktop).*playback/spec.md.*文本冲突")
        self.assertNotRegex(detail, r"(web.*↔.*player|player.*↔.*web).*(navigation|resolution|workflow)/spec.md")
        self.assertRegex(detail, r"(web.*↔.*desktop|desktop.*↔.*web).*navigation/spec.md.*起点")
        self.assertRegex(detail, r"windows.*→.*desktop.*Settings.kt.*删除")
        self.cache(self.merged)
        moved = self.make("parallel-check")
        self.assertNotEqual(key(out), key(moved))
        self.assertRegex(moved, "player.*独有 0")
        self.assertRegex(moved, r"desktop.*↔.*主干.*playback/spec.md.*文本冲突")
        self.assertNotRegex(moved, r"(desktop.*↔.*player|player.*↔.*desktop).*playback/spec.md")
        self.assertEqual(moved.count("V-1.b@32"), 1)
        self.assertRegex(moved, "主干.*episode.*APPROVED")
        write(self.player, ACTIVE + "/report.md", report().replace("|V-1.b|a|b|c|d|BLOCKED|",
                                                                 "|V-1.b|a|b|c|d|PASS|"))
        write(self.player, "specs/changes/new/spec.md", doc("new"))
        fork = self.make()
        self.assertEqual(fork.count("V-1.b@32"), 1)
        self.assertEqual(fork.count("合入任务@75"), 2)
        self.assertIn("changes/new", fork)
        self.assertRegex(fork, r"player.*独有 0.*本地 2")

    def test_local_evidence_variants(self):
        """V-1.b/c, V-2.b. Metadata from visible lines only; no folder-as-identity."""
        self.assertIn("无可见任务", self.make())
        write(self.root, "specs/changes/research/research.md", "Kind: feature\n")
        write(self.root, "specs/old-directory/spec.md", "Status: archived\n")
        write(self.root, "specs/changes/cancelled/spec.md", doc("cancelled", "SUPERSEDED"))
        for path in ["changes", "archive"]:
            write(self.root, f"specs/{path}/both/spec.md", doc("both"))
        write(self.root, "specs/changes/small/spec.md", doc("small", tier="Lite"))
        write(self.root, "specs/changes/small/test-plan.md", report() + "## 实测结果\n" + report())
        out = self.make()
        for text in ("RESEARCH", "旧目录", "SUPERSEDED", "同 ID 目录并存", "未知"):
            self.assertIn(text, out)
        self.assertNotIn("V-1.b@32", out)
        self.assertIn("V-1.b@111", out)
        self.assertNotRegex(out, r"\d+%")
        self.assertNotIn("fixture@", out)
        tracked = write(self.root, APP + "/src/main/App.kt", "original")
        self.cache(self.commit("add"))
        tracked.write_text("saved")
        self.git("add", tracked)
        tracked.write_text("original")
        out = self.make()
        self.assertIn("独有 0 路径 · 本地 1", out)
        self.assertIn("暂存 1 · 未暂存 1", out)
        self.assertIn("Android", out)

    def test_baseline_records_once_and_retire(self):
        """V-8.c/d: clean main alone, unknown author, archival and supersession."""
        spec = write(self.root, ACTIVE + "/spec.md", doc("episode", "APPROVED"))
        write(self.root, ACTIVE + "/report.md", report())
        committed = self.commit("active")
        self.cache(committed)
        self.assertEqual(self.make().count("V-1.b@32"), 1)
        spec.write_text(doc("episode", "SUPERSEDED"))
        self.cache(self.commit("supersede"))
        self.assertIn("无可见任务", self.make())
        self.git("revert", "--no-edit", "HEAD")
        (self.root / "specs/archive").mkdir()
        self.git("mv", ACTIVE, "specs/archive/episode")
        self.cache(self.commit("archive"))
        self.assertNotIn("V-1.b@", self.make())

    def test_registration_edges(self):
        """V-2.a, V-3.a, V-14.b."""
        from workspace_git import entries
        dangling = self.work("pruned")
        shutil.rmtree(dangling)
        locked = self.work("locked")
        self.git("worktree", "lock", "--reason", "SECRET_MARK", locked)
        detached = self.work("current", folder="a/twin")
        self.work("other", folder="b/twin")
        self.git("switch", "--detach", root=detached)
        bad = self.work("bad")
        write(bad, "specs/changes/bad/spec.md", b"\xff")
        write(self.root, "specs/changes/fine/spec.md", doc("fine"))
        out = self.make()
        self.assertIn("工作区 6", out)
        self.assertEqual(len(set(re.findall(r"twin#(\w+)", out))), 2)
        for marker in ("locked", "prunable", "分离头", "材料不可读", "changes/fine"):
            self.assertIn(marker, out)
        self.assertNotIn("SECRET_MARK", out)
        self.assertNotIn("无可见任务", out)
        self.assertEqual(next(entries(b"worktree /tmp/r\x00bare\x00\x00")).flags, ("bare",))
        write(bad, "specs/changes/bad/spec.md", doc("bad"))
        self.assertNotIn("材料不可读", self.make())

    def test_reference_disambiguation(self):
        """V-3.a/b. Same-name tags do not shadow or replace branch refs."""
        self.git("tag", "main")
        self.git("tag", "origin/main")
        self.git("switch", "-c", "feat/draft")
        head = self.commit("cache")
        self.cache(head)
        self.assertIn("origin/main " + head[:9], self.make())
        self.git("update-ref", "-d", "refs/remotes/origin/main")
        self.assertIn("本地 main " + self.base[:9], self.make())
        self.git("branch", "-d", "main")
        write(self.root, ACTIVE + "/spec.md", doc("episode"))
        out = self.make()
        self.assertIn("缺少主干基线", out)
        self.assertIn("changes/episode", out)
        self.cache(self.base)
        self.assertNotIn("缺少主干基线", self.make())

    def test_local_only_and_no_dependencies(self):
        """V-13.c. Recovery with only the progress view."""
        self.assertIn("依赖未检查", self.make(DEPENDENCIES="0"))
        out = self.make(OFFLINE="0")
        self.assertIn("未识别正式 origin", out)
        self.assertNotIn("依赖未检查", out)

    def test_index_and_local_reports_keep_separate_versions(self):
        """V-2.b, V-8.d, V-9.a. The index and working copy need not agree."""
        write(self.root, ACTIVE + "/spec.md", doc("episode", "APPROVED"))
        write(self.root, ACTIVE + "/report.md", report())
        base = self.commit("active")
        self.cache(base)
        w = self.work("episode", base)
        self.assertRegex(self.make(), "同版 episode#")
        report_path = write(w, ACTIVE + "/report.md", report().replace("V-1.b", "V-2.b"))
        self.git("add", ACTIVE, root=w)
        report_path.write_text(report().replace("V-1.b", "V-3.b"))
        out = self.make()
        self.assertIn("索引与工作区材料不同", out)
        self.assertNotIn("同版 episode#", out)
        for n in range(1, 4):
            self.assertEqual(out.count(f"V-{n}.b@32"), 1)
        self.assertRegex(out, r"主干 · .*V-1.b@32")
        self.assertRegex(out, r"索引·另有工作区改动 .*V-2.b@32")
        self.assertRegex(out, r"工作区 [0-9a-f]{8}.*V-3.b@32")
        report_path.unlink()
        out = self.make()
        self.assertIn("V-2.b@32", out)
        self.assertNotIn("V-3.b@32", out)

    def test_platform_evidence_and_index_removal(self):
        """V-1.c: a task title can identify its platform, a branch name alone cannot."""
        w = self.work("admin")
        path = write(w, "specs/changes/admin/spec.md", doc("admin"))
        self.assertRegex(self.make(), "admin#.*未知")
        path.write_text(doc("admin").replace("Proposal", "KiraStream 管理后台功能"))
        self.assertRegex(self.make(), "admin#.*Admin")
        self.commit("admin", w)
        self.git("rm", "--cached", "specs/changes/admin/spec.md", root=w)
        out = self.make()
        self.assertRegex(out, "admin#.*本地 1")
        self.assertIn("暂存 1 · 未暂存 0 · 未跟踪 1", out)
