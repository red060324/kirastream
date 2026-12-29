"""Three-way text, rule intent and source-to-consumer evidence on disposable refs."""
from unittest.mock import patch

from project_status import scan
from test_project_fixture import APP, CORE, DESKTOP, MAC, PLAY, WIN, LocalRepo, doc, write
from workspace_git import Repository, Unavailable


AC_HEADER = "|AC|操作|能力 ID|行为全文|范围 ID|\n|---|---|---|---|---|\n"


def proposal(root, name, body, stage="DRAFT"):
    write(root, "specs/changes/" + name + "/spec.md", doc(name, stage, AC_HEADER + body))


class Links(LocalRepo):
    def show(self):
        return scan(Repository(self.root), detail=True, offline=True)

    def test_rule_intents(self):
        """V-7.b: visible AC vs blocks, even on different paths."""
        x, y = self.work("x"), self.work("y")
        body = "|AC-1|ADDED|navigation.same|headline|I-1|\n|AC-2|ADDED|playback.intent|intro|I-1|\n"
        proposal(x, "x", body)
        proposal(y, "y", body.replace("intro", "second"))
        proposal(y, "withdrawn", "|AC-1|ADDED|playback.old|intro|I-1|\n", "SUPERSEDED")
        write(x, PLAY, "# Rules\n### playback.intent\nbody\n### playback.old\nbody\n")
        both = self.show()
        self.assertIn("规则 navigation.same · 拟改/拟改 · 同值", both)
        self.assertIn("规则 playback.intent · 拟改/拟改 · 不同改写", both)
        self.assertIn("拟改与实际需核实", both)
        self.assertNotIn("playback.old", both)

    def test_changed_sections_with_clean_text(self):
        """V-7.a/b. A clean text merge can still change the same rule twice."""
        base = "# Header\n### playback.one\nA\n2\n3\n4\n5\n6\nB\n### playback.two\npre\n"
        write(self.root, PLAY, base)
        self.base = self.commit("common")
        self.cache(self.base)
        a, b = self.work("a"), self.work("b")
        write(a, PLAY, base.replace("\nA\n", "\nnew\n"))
        write(b, PLAY, base.replace("\nB\n", "\nnew\n"))
        self.commit("first", a)
        self.commit("second", b)
        out = self.show()
        self.assertIn("文本干净", out)
        self.assertIn("规则 playback.one · 能力/能力 · 不同改写", out)
        write(a, PLAY, base.split("### playback.two")[0])
        write(b, PLAY, base.replace("pre", "post"))
        self.assertIn("规则 playback.two · 能力/能力 · 不同改写", self.show())

    def test_overlay_and_invalid_objects(self):
        """V-8.a, V-9.a/b."""
        write(self.root, PLAY, "# Header\n### playback.one\nA\n")
        self.base = self.commit("common")
        self.cache(self.base)
        a, b = self.work("a"), self.work("b")
        for root in [a, b]:
            write(root, PLAY, "# Header\n### playback.one\nchanged\n")
            write(root, "apps/web/file.ts", "typescript" + root.name)
            self.commit("same " + root.name, root)
        out = self.show()
        self.assertIn("共同内容", out)
        self.assertIn("仅路径，未试合", out)
        for data in ("# Header\n### playback.one\nA\n### playback.one\nB\n", b"A\0B"):
            write(a, PLAY, data)
            self.commit("invalid", a)
            observed = self.show()
            self.assertIn("规则解析受限" if isinstance(data, str) else "非文本", observed)
            self.assertIn("apps/web/file.ts", observed)
        write(a, PLAY, "# Header\n### playback.one\nstage\n")
        self.git("add", PLAY, root=a)
        self.assertIn("本地覆盖", self.show())
        self.git("mv", PLAY, "other.md", root=a)
        write(b, "other.md", "new")
        out = self.show()
        self.assertIn("本地覆盖", out)
        self.assertIn("独有 2 路径 · 本地 2", out)
        self.commit("delete", a)
        self.assertIn("未试合，新增或删除", self.show())

    def test_unsupported_tool_and_git_errors(self):
        """V-9.b. Don't turn usage or binary failures into conflict counts."""
        repo = Repository(self.root)
        obj = (b"100644", "0"*40)
        with patch.object(repo, "blob", return_value=b"abc"):
            repo.merge_supported = False
            self.assertIn("不支持", repo.merge_text(obj, obj, obj))
            repo.merge_supported = True
            with patch.object(repo, "invoke", return_value=(129, b"")):
                self.assertIn("未试合", repo.merge_text(obj, obj, obj))
            with patch.object(repo, "invoke", return_value=(255, b"")):
                self.assertIn("未试合", repo.merge_text(obj, obj, obj))
        with self.assertRaises(Unavailable):
            repo.blob(obj)
        with self.assertRaises(Unavailable):
            repo.blob((b"120000", self.base))

    def test_shallow_and_unrelated(self):
        """V-9.c. Preserve local evidence when commit comparison is impossible."""
        a, b = self.work("a"), self.work("b")
        self.git("switch", "--orphan", "feat/new", root=a)
        write(a, "unrelated.md", "elsewhere")
        self.commit("unrelated", a)
        for w in [a, b]:
            write(w, "apps/admin/file.ts", "file")
        self.assertIn("没有唯一共同祖先", self.show())
        (self.root / ".git/shallow").write_text(self.base + "\n")
        out = self.show()
        self.assertIn("浅历史", out)
        self.assertIn("apps/admin/file.ts", out)
        self.assertIn("本地覆盖", out)

    def test_ancestor_ambiguity(self):
        """V-9.c: actual criss-cross merge with two best ancestors."""
        one = self.commit("a")
        two = self.git("commit-tree", "HEAD^{tree}", "-p", self.base, "-m", "b")
        alpha = self.git("commit-tree", "HEAD^{tree}", "-p", one, "-p", two, "-m", "a+b")
        beta = self.git("commit-tree", "HEAD^{tree}", "-p", two, "-p", one, "-m", "b+a")
        self.cache(beta)
        x = self.work("x", alpha)
        write(x, APP + "/local.kt", "code")
        self.assertEqual(len(self.git("merge-base", "--all", alpha, beta).splitlines()), 2)
        out = self.show()
        self.assertIn("没有唯一共同祖先", out)
        self.assertRegex(out, r"x#.*独有 未知.*本地 1")

    def test_explicit_refs_and_migration(self):
        """V-10.a/b, V-12.a: require a unique inline reference, retain the deletion after merge."""
        self.shared()
        windows, desktop = self.work("windows"), self.work("desktop")
        old = "specs/changes/windows/spec.md"
        write(windows, old, doc("windows", extra=f"`{DESKTOP}`"))
        (desktop / DESKTOP).unlink()
        supplied = self.commit("remove", desktop)
        self.assertRegex(self.show(), "windows.*→.*desktop.*引用.*Settings.kt.*删除")
        self.cache(supplied)
        current = self.show()
        self.assertRegex(current, "windows.*→.*主干.*引用.*Settings.kt.*删除")
        self.assertNotRegex(current, r"windows#\w+ → desktop#")
        write(windows, old, doc("windows", extra="Settings.kt\n<!-- `Settings.kt` -->\n```\n`Settings.kt`\n```"))
        self.assertNotIn("引用 apps/", self.show())
        write(windows, MAC + "/Settings.kt", "extra")
        self.commit("same basename", windows)
        write(windows, old, doc("windows", extra="`Settings.kt`"))
        ambiguous = self.show()
        self.assertIn("引用重名", ambiguous)
        self.assertNotIn("引用 apps/", ambiguous)

    def test_consumer_content_and_ancestry(self):
        """V-11.a/b. Consumers can cherry-pick then revert a change."""
        self.shared()
        w, p = self.work("windows"), self.work("provider")
        write(w, WIN + "/src/main/action.kt", "consumer")
        self.commit("consume", w)
        write(p, DESKTOP, "new")
        self.assertIn("提供方有本地改动", self.show())
        sha = self.commit("supply", p)
        self.assertIn("提交未纳入 · 内容不同", self.show())
        write(w, DESKTOP, "new")
        self.assertIn("本地覆盖或状态不全", self.show())
        self.commit("pick", w)
        self.assertIn("提交未纳入 · 内容一致", self.show())
        self.git("merge", "-q", "--no-edit", sha, root=w)
        self.assertIn("提交已纳入 · 内容一致", self.show())
        write(w, DESKTOP, "old")
        self.commit("undo", w)
        self.assertIn("提交已纳入 · 内容不同", self.show())

    def test_module_filters_and_declaration_drift(self):
        """V-11.c. Changed declaration affects one consumer, not its sibling."""
        self.shared()
        windows = self.work("windows")
        for name, path in (("ios", "apps/ios"), ("mac", MAC), ("android", APP)):
            write(self.work(name), path + "/src/Boot.kt", "user")
        self.work("nochanges")
        write(windows, WIN + "/src/main/File.kt", "user")
        provider = self.work("provider")
        write(provider, DESKTOP, "changed")
        write(provider, CORE + "/src/jvmCommonMain/M.kt", "jvm")
        self.commit("shared", provider)
        out = self.show()
        self.assertRegex(out, "windows.*→.*provider.*desktop-shared")
        self.assertRegex(out, "mac.*→.*provider.*desktop-shared")
        self.assertRegex(out, "android.*→.*provider.*core-music")
        self.assertNotRegex(out, "(ios|nochanges)#.*→.*provider")
        write(provider, CORE + "/src/commonMain/M.kt", "shared")
        write(windows, WIN + "/build.gradle.kts",
              'if (enabled) {\n    implementation(project(":desktop-shared"))\n}\n')
        self.commit("conditional dependency", windows)
        out = self.show()
        self.assertRegex(out, "windows.*→.*provider.*desktop-shared.*声明待核实")
        self.assertNotRegex(out, "mac#.*→.*provider.*声明待核实")
        write(windows, WIN + "/build.gradle.kts", "configuration()")
        out = self.show()
        self.assertRegex(out, "ios#.*→.*provider.*core-music")
        self.assertRegex(out, "windows.*→.*provider.*声明待核实")
        self.assertNotRegex(out, "mac#.*→.*provider.*声明待核实")
        self.git("rm", "-f", WIN + "/build.gradle.kts", root=windows)
        self.commit("remove declaration", windows)
        self.assertRegex(self.show(), "windows.*→.*provider.*声明待核实")

    def test_unreadable_status_is_not_a_clean_merge(self):
        """V-3.a, V-9.b, V-14.a. Unknown local overlays preclude a text verdict."""
        write(self.root, PLAY, "# Header\n### playback.one\nA\n")
        self.base = self.commit("base rule")
        self.cache(self.base)
        for name in ("one", "two"):
            w = self.work(name)
            write(w, PLAY, "# Header\n### playback.one\n" + name + "\n")
            self.commit(name, w)
        admin = self.git("rev-parse", "--absolute-git-dir", root=w)
        from pathlib import Path
        (Path(admin) / "index.lock").touch()
        out = self.show()
        self.assertIn("状态未知，未试合", out)
        self.assertNotIn("文本冲突 1", out)
        self.assertNotIn("文本干净", out)
