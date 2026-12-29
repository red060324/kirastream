"""Failure isolation, provenance, bounded resources and query-only behavior."""
import hashlib
import os
from pathlib import Path
import signal
import subprocess
import sys
import time
from unittest.mock import patch

from project_status import scan
from test_project_fixture import ACTIVE, APP, PLAY, ROOT, LocalRepo, doc, report, write
from workspace_git import MAX_TEXT, Repository, Unavailable, regular_file, run


class Boundaries(LocalRepo):
    def inspect(self, online=False):
        return scan(Repository(self.root), detail=True, offline=not online)

    def files(self):
        return {p.relative_to(self.home): (p.stat().st_mtime_ns, hashlib.sha256(p.read_bytes()).digest())
                for p in self.home.rglob("*") if p.is_file() and not p.is_symlink()}

    def test_readonly_and_no_workspace_code(self):
        """V-13.a/b, V-14.a. No credential, extension, raw path or repository changes."""
        other = self.work("PRIVATE_MARK")
        self.git("remote", "add", "origin", "https://untrusted.example.com/sample")
        secret = "SECRET_MARK"
        sentinel = self.home / "started"
        script = f"#!/bin/sh\ntouch '{sentinel}'\n"
        hook = write(other, "hooks/post-index-change", script)
        hook.chmod(0o755)
        self.git("config", "core.hooksPath", str(hook.parent))
        self.git("config", "core.fsmonitor", str(hook))
        self.git("config", "merge.trap.driver", str(hook))
        write(other, "gradlew", script).chmod(0o755)
        write(other, ".gitattributes", "*.md merge=trap\n")
        write(other, "sitecustomize.py", f"open({str(sentinel)!r}, 'w').close()")
        write(other, "specs/changes/draft/spec.md", doc("draft", extra=secret))
        write(other, ".gitignore", "ignore*\n")
        write(other, "ignore-" + secret, secret)
        write(other, ".env." + secret, secret)
        write(other, "apps/admin/bad\n\x1b[0m.ts", secret)
        write(self.root, "apps/admin/bad\n\x1b[0m.ts", secret)
        snapshot = self.files()
        for cmd in ("project-status", "parallel-check"):
            out = self.make(cmd, OFFLINE="0", PYTHONPATH=str(other))
            self.assertIn("未识别正式 origin", out)
            self.assertNotIn(secret, out)
            self.assertNotIn("PRIVATE_MARK", out)
            self.assertNotIn(str(self.home), out)
            self.assertNotIn("\x1b", out)
            self.assertFalse(sentinel.exists())
            self.assertEqual(snapshot, self.files())
        self.git("config", "filter.sentinel.clean", str(hook))
        write(other, ".gitattributes", "* filter=sentinel")
        self.assertIn("已隔离外部过滤器", self.inspect())
        self.assertFalse(sentinel.exists())
        self.git("config", "--unset", "filter.sentinel.clean")
        admin = Path(self.git("rev-parse", "--absolute-git-dir", root=other))
        write(admin, "config.worktree", f"[core]\nfsmonitor = {hook}\n")
        self.assertIn("独立配置", self.inspect())
        self.assertFalse(sentinel.exists())

    def test_safe_files_and_fake_roots(self):
        """V-14.b/c. Endpoints include a hanging FIFO, symlinks and an invalid registration."""
        bad = self.work("bad")
        peer = self.work("peer")
        private = write(self.home, "outside", doc("NEVER_OUT"))
        directory = bad / "specs/changes"
        directory.mkdir(parents=True)
        (directory / "symlink").symlink_to(private.parent, target_is_directory=True)
        leaf = write(bad, "specs/changes/link/spec.md", "")
        leaf.unlink()
        leaf.symlink_to(private)
        pipe = write(bad, "specs/changes/fifo/spec.md", "")
        pipe.unlink()
        os.mkfifo(pipe)
        write(bad, "specs/changes/fifo/tasks.md", "stage")
        write(bad, "specs/changes/big/spec.md", b"x" * (MAX_TEXT + 1))
        write(peer, "specs/changes/peer/spec.md", doc("peer"))
        for path in ("specs/changes/link/spec.md", "specs/changes/fifo/spec.md",
                     "specs/changes/symlink/outside", "../outside", "/etc/hosts"):
            with self.assertRaises(Unavailable):
                regular_file(bad, path)
        result = self.inspect()
        self.assertNotIn("NEVER_OUT", result)
        self.assertIn("材料不可读", result)
        self.assertIn("changes/peer", result)
        (bad / ".git").write_text((peer / ".git").read_text())
        self.assertIn("反向登记不符", self.inspect())

    def test_open_race(self):
        """V-14.b. A file switched to a link between lstat and open is not followed."""
        path = write(self.root, ACTIVE + "/spec.md", "before")
        target = write(self.home, "outside.md", "after")
        safe_open = os.open

        def race(name, flags, **kwargs):
            if name == "spec.md":
                path.unlink()
                path.symlink_to(target)
            return safe_open(name, flags, **kwargs)

        with patch("os.open", side_effect=race), self.assertRaises(Unavailable):
            regular_file(self.root, ACTIVE + "/spec.md")

    def test_conflicts_remain_blocking(self):
        """V-9.a, V-12.a. Local conflict dominates a benign hint, then clears."""
        write(self.root, PLAY, "# base\n### playback.aaa\nbase\n")
        self.base = self.commit("start")
        self.cache(self.base)
        a, b = self.work("a"), self.work("b")
        for root in (a, b):
            write(root, PLAY, f"# base\n### playback.aaa\n{root.name}\n")
            self.commit(root.name, root)
        self.git("merge", "feat/b", root=a, check=False)
        self.assertIn("UU ", self.git("status", "--short", root=a))
        out = self.inspect()
        self.assertIn("[阻塞] a#", out)
        self.assertIn("未解决 " + PLAY, out)
        self.git("merge", "--abort", root=a)
        self.assertNotIn("[阻塞] a#", self.inspect())

    def test_stale_material_and_registration(self):
        """V-15.a/b. Recheck the evidence, not only the head or stat cache."""
        a, b = self.work("a"), self.work("b")
        path = write(a, ACTIVE + "/spec.md", doc("episode", extra="`Old.kt`"))
        report_file = write(a, ACTIVE + "/report.md", report())
        write(b, "specs/changes/other/spec.md", doc("other"))
        write(b, APP + "/Old.kt", "named")

        def switch(action):
            def remote(*_):
                action()
                return {"main": self.base, "gaps": [], "reports": {}}
            with patch("workspace_remote.query", side_effect=remote):
                return self.inspect(online=True)

        def same_length():
            before = path.stat()
            path.write_text(path.read_text().replace("Old.kt", "New.kt"))
            os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))

        for fn in [same_length, lambda: report_file.write_text(report().replace("BLOCKED", "PASS")),
                   lambda: self.git("switch", "-c", "feat/different", root=a),
                   lambda: self.commit("new", a)]:
            out = switch(fn)
            self.assertIn("本轮失效", out)
            self.assertIn("changes/other", out)
            self.assertNotIn("V-1.b@32", out)
            self.assertNotIn("Old.kt", out)
        self.assertNotIn("本轮失效", self.inspect())
        self.assertIn("新增登记", switch(lambda: self.work("extra")))
        self.assertIn("登记或提交变化", switch(lambda: self.git("worktree", "remove", a)))
        new = self.commit("advance")
        out = switch(lambda: self.cache(new))
        self.assertIn("基线变化", out)
        self.assertIn("changes/other", out)

    def test_base_version_and_remote_fallback(self):
        """V-6.a, V-8.b: remote commit missing, same, descendant or diverged."""
        older = self.commit("older")
        self.cache(older)
        newer = self.commit("newer")
        fork = self.git("commit-tree", "HEAD^{tree}", "-p", self.base, "-m", "elsewhere")
        write(self.root, ACTIVE + "/spec.md", doc("episode"))
        for sha, expected in ((older, ""), (newer, "缓存滞后"), (fork, "基线不同"), ("f"*40, "基线不同")):
            with patch("workspace_remote.query", return_value={"main": sha, "reports": {}, "gaps": []}):
                out = self.inspect(online=True)
                self.assertIn(expected, out)
                if sha != newer:
                    self.assertNotIn("缓存滞后", out)
        with patch("workspace_remote.query", side_effect=Unavailable("限流")):
            out = self.inspect(online=True)
            self.assertIn("限流", out)
            self.assertIn("changes/episode", out)

    def test_budgets(self):
        """V-14.c. No quadratic scans for unrelated files. Test explicit saturation too."""
        for i in range(10):
            write(self.work(f"w{i}"), f"apps/admin/src/f{i}.ts", str(i))
        repo = Repository(self.root)
        out = scan(repo, detail=True, offline=True)
        self.assertIn("工作区 11", out)
        self.assertLess(repo.calls, 11 * 10)
        write(self.root, "apps/admin/src/f0.ts", "main")
        with patch("workspace_links.MAX_LINKS", 0):
            self.assertIn("关联数量超限", self.inspect())
        with patch("workspace_git.MAX_PATHS", 0):
            self.assertIn("路径数超限", self.inspect())
        with patch("project_status.MAX_TREES", 2):
            self.assertIn("未扫描 9", self.inspect())
        with self.assertRaisesRegex(Unavailable, "超限"):
            run([sys.executable, "-c", "print('x'*50000)"], self.root, self.env,
                time.monotonic()+5, limit=100)

    def test_deadlines_and_interruption(self):
        """V-14.c, V-16.a. Reap the group after timeout or termination, then re-run."""
        code = ("import os, subprocess, time, sys, pathlib; "
                "c=subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(30)']); "
                "pathlib.Path('pid').write_text(str(c.pid)); time.sleep(30)")
        with self.assertRaisesRegex(Unavailable, "超时"):
            run([sys.executable, "-c", code], self.root, self.env, time.monotonic()+1)
        pid = int((self.root / "pid").read_text())
        for _ in range(30):
            info = subprocess.run(["ps", "-p", str(pid), "-o", "stat="], capture_output=True, text=True)
            if not info.stdout.strip() or info.stdout.lstrip().startswith("Z"):
                break
            time.sleep(.05)
        else:
            self.fail("child process survived deadline")
        cli = [sys.executable, "-IB", str(ROOT / ".agents/scripts/project_status.py"), "status"]
        failed = subprocess.run(cli, cwd=self.home, capture_output=True, env=self.env, timeout=10)
        self.assertNotEqual(failed.returncode, 0)
        self.assertNotIn(str(self.home), failed.stderr.decode())
        self.assertNotIn("无可见任务", failed.stdout.decode())
        sleeper = write(self.home, "bin/git", "#!/bin/sh\necho $$ > interrupted\nexec sleep 30\n")
        sleeper.chmod(0o755)
        env = dict(self.env, PATH=str(sleeper.parent) + ":" + self.env["PATH"])
        with subprocess.Popen(cli, cwd=self.root, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as p:
            for _ in range(150):
                if (self.root / "interrupted").exists():
                    break
                time.sleep(.02)
            p.send_signal(signal.SIGTERM)
            _, stderr = p.communicate(timeout=6)
            self.assertNotEqual(p.returncode, 0)
            self.assertIn("中断", stderr.decode())
        with self.assertRaises(ProcessLookupError):
            os.kill(int((self.root / "interrupted").read_text()), 0)
        with subprocess.Popen(cli, cwd=self.root, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as p:
            p.stdout.close()
            self.assertNotEqual(p.wait(timeout=8), 0)
        self.assertIn("工作区 1", self.make())

    def test_report_and_split_index_boundaries(self):
        """V-13.a, V-14.c. Bound the report and don't let Git freshen a shared index."""
        part = write(self.root, ".git/sharedindex.deadbeef", "fixture")
        prior = part.stat().st_mtime_ns
        self.assertIn("分离索引", self.inspect())
        self.assertEqual(part.stat().st_mtime_ns, prior)
        with patch("project_status.MAX_REPORT", 128):
            self.assertIn("输出达到上限", self.inspect())

    def test_single_tree_archive_snapshot(self):
        """An in-progress archive never appears as a partially valid capability."""
        import fcntl
        import spec_archive
        write(self.root, PLAY, "# Existing\n### playback.old\nText\n")
        self.base = self.commit("rule base")
        self.cache(self.base)
        first, peer = self.work("first"), self.work("peer")
        path = "specs/capabilities/playback/rules/example.md"
        for w in (first, peer):
            write(w, path, "### playback.example\n" + w.name + "\n")
        write(peer, ACTIVE + "/spec.md", doc("episode"))
        admin = Path(self.git("rev-parse", "--absolute-git-dir", root=first))
        state = self.files()
        handle = os.open(admin, os.O_RDONLY | os.O_DIRECTORY)
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            out = self.inspect()
            self.assertIn("共享锁不可用", out)
            self.assertIn("changes/episode", out)
            self.assertNotIn("规则 playback.example", out)
        finally:
            os.close(handle)
        self.assertEqual(state, self.files())
        pending = write(admin, "spec-archive.pending", "archiving")
        self.assertIn("归档未结", self.inspect())
        pending.unlink()
        out = self.inspect()
        if hasattr(spec_archive, "tree_lock"):
            self.assertIn("规则 playback.example · 能力/能力 · 不同改写", out)
            write(first, PLAY, "### playback.example\nduplicate\n")
            self.assertIn("能力目录受限", self.inspect())
        else:
            self.assertIn("尚未支持独立规则", out)

    def test_pending_on_committed_rules_and_drafts(self):
        """A locked tree retains paths and committed facts without publishing rule comparisons."""
        write(self.root, PLAY, "# Rules\n### playback.old\nknown\n")
        self.base = self.commit("seed")
        self.cache(self.base)
        a, b = self.work("a"), self.work("b")
        ac = ("|AC|操作|能力 ID|行为全文|范围 ID|\n|---|---|---|---|---|\n"
              "|AC-1|MODIFIED|playback.intent|待定操作|I-1|\n")
        for w in (a, b):
            write(w, PLAY, "# Rules\n### playback.old\n" + w.name + "\n")
            write(w, f"specs/changes/{w.name}/spec.md", doc(w.name, extra=ac))
            self.commit("committed " + w.name, w)
        admin = Path(self.git("rev-parse", "--absolute-git-dir", root=a))
        pending = write(admin, "spec-archive.pending", "interrupted")
        before = self.files()
        out = self.inspect()
        self.assertIn("归档未结", out)
        self.assertIn(PLAY, out)
        self.assertNotIn("规则 playback.old", out)
        self.assertNotIn("规则 playback.intent", out)
        self.assertEqual(before, self.files())
        pending.unlink()
        unblocked = self.inspect()
        self.assertIn("规则 playback.old", unblocked)
        self.assertIn("规则 playback.intent", unblocked)

    def test_split_main_local_delete_and_active_intent(self):
        """V-1.b in the combined readers. Older versions must expose the limitation."""
        import spec_archive
        write(self.root, PLAY, "# Rules\n### playback.old\nknown\n")
        self.base = self.commit("seed")
        self.cache(self.base)
        provider, peer = self.work("provider"), self.work("peer")
        path = "specs/capabilities/playback/rules/example.md"
        rule = write(provider, path, "### playback.example\nContent\n")
        added = self.commit("independent definition", provider)
        ac = ("|AC|操作|能力 ID|行为全文|范围 ID|\n|---|---|---|---|---|\n"
              "|AC-1|MODIFIED|playback.example|proposal|I-1|\n")
        write(peer, "specs/changes/peer/spec.md", doc("peer", extra=ac))
        initial = self.inspect()
        self.cache(added)
        rule.unlink()
        before = self.files()
        changed = self.inspect()
        self.assertEqual(before, self.files())
        if hasattr(spec_archive, "tree_lock"):
            self.assertRegex(initial, r"(provider.*peer|peer.*provider).*规则 playback.example.*拟改与实际")
            self.assertRegex(changed, r"peer.*主干.*规则 playback.example.*拟改与实际")
            self.assertRegex(changed, r"(provider.*peer|peer.*provider).*规则 playback.example.*拟改与实际")
        else:
            for report in (initial, changed):
                self.assertIn("尚未支持独立规则", report)
                self.assertNotIn("规则 playback.example", report)

    def test_capability_alias_and_mode_are_not_rule_evidence(self):
        import spec_archive
        write(self.root, PLAY, "# Rules\n### playback.old\nknown\n")
        self.base = self.commit("seed")
        self.cache(self.base)
        a, b = self.work("a"), self.work("b")
        alias = write(a, "specs/capabilities/playback/RULES/alias.md", "### playback.alias\nbody\n")
        self.assertIn("规则路径或模式异常", self.inspect())
        alias.unlink()
        alias.parent.rmdir()
        path = "specs/capabilities/playback/rules/example.md"
        file = write(a, path, "### playback.example\ncontent\n")
        write(b, path, "### playback.example\npeer\n")
        file.chmod(0o755)
        if hasattr(spec_archive, "tree_lock"):
            report = self.inspect()
            self.assertIn("能力快照受限", report)
            self.assertNotIn("规则 playback.example", report)
        self.commit("bad file mode", a)
        self.git("update-index", "--chmod=+x", path, root=a)
        self.git("commit", "--allow-empty", "-qm", "executable", root=a)
        report = self.inspect()
        self.assertIn("规则路径或模式异常", report)
        self.assertIn(path, report)
        self.assertNotIn("规则 playback.example", report)

    def test_root_aliases_and_file_in_place_of_directory_limit_rule_evidence(self):
        a, b = self.work("alias"), self.work("file")
        write(a, "Specs/Capabilities/playback/spec.md", "### playback.example\nnot canonical\n")
        write(b, "specs/capabilities", "wrong type\n")
        before = self.files()
        output = self.inspect()
        self.assertIn("规则路径或模式异常 路径#", output)
        self.assertNotIn("Specs/Capabilities/playback/spec.md", output)
        self.assertIn("规则路径或模式异常 specs/capabilities", output)
        self.assertNotIn("规则 playback.example", output)
        self.assertEqual(before, self.files())
