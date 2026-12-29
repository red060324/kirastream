"""Kill real archive subprocesses. All paths and Git indexes are temporary."""
import errno
import json
import os
from pathlib import Path
import select
import shutil
import subprocess
import sys
from unittest import TestCase, main, mock

import spec_archive as archive
import spec_lock
import spec_staging as staging
from spec_receipt import encoded, sha
from spec_rules import worktree_catalog
from test_spec_rules import Repository


def interrupt(stage, fp):
    """Tests patch normal I/O boundaries here. No fault switches in production code."""
    import spec_flow
    count = 0

    def after(name):
        if stage == "pause" and name == "install-1":
            print("paused", file=sys.stderr, flush=True)
            sys.stdin.readline()
            os._exit(86)
        if stage == name:
            os._exit(86)

    def watch(operation):
        original = getattr(archive, operation)

        def perform(*args, **kwargs):
            nonlocal count
            value = original(*args, **kwargs)
            if operation == "install":
                count += 1
                after(f"install-{count}")
            elif operation in ("replace", "remove"):
                after(operation + "-" + args[0].name)
            else:
                after(operation)
            return value

        setattr(archive, operation, perform)

    for operation in ("replace", "create_parents", "install", "commit_folder", "remove", "clean_parents"):
        watch(operation)
    if stage.startswith(("prepare-", "publish-", "cleanup-")):
        prefix = ".spec-archive-" + fp + "-"

        def observe(module, method, label, arg):
            original = getattr(module, method)

            def perform(*args, **kwargs):
                result = original(*args, **kwargs)
                name = str(args[arg])
                if label == "publish-" or name.startswith(prefix):
                    after(label + name.removeprefix(prefix))
                return result

            setattr(module, method, perform)

        # Exit immediately after the system call, before the caller can record its result.
        observe(os, "mkdir", "prepare-", 0)
        observe(os, "open", "prepare-", 0)
        observe(staging, "rename_exclusive", "publish-", 3)
        observe(os, "replace", "publish-", 1)
        observe(os, "unlink", "cleanup-", 0)
        observe(os, "rmdir", "cleanup-", 0)
    spec_flow.run("archive", "demo", True, fp)


class Recovery(Repository, TestCase):
    def prepare(self):
        self.start(mixed=True)
        self.proposal([("ADDED", "nav.add", "新入口"), ("MODIFIED", "nav.route", "引用 play.new"),
                       ("ADDED", "play.new", "新规则"), ("REMOVED", "play.old", "迁移至 play.new"),
                       ("MODIFIED", "play.read", "重新读取")])
        self.fp = self.preview()
        self.original = self.snapshot()

    def command(self, stage):
        return [sys.executable, "-B", Path(__file__).resolve(), "--interrupt", stage, self.fp]

    def crash(self, stage):
        result = subprocess.run(self.command(stage), cwd=self.repo, env=self.env, capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 86, (stage, result.stdout, result.stderr))

    def recover(self, *, code=0):
        return self.cli("archive", APPLY="1", EXPECT=self.fp, code=code)

    def assert_original(self):
        self.assertEqual(self.snapshot(), self.original)
        self.assertFalse(self.journal.exists())
        self.assertFalse(self.archive.exists())
        self.assertFalse((self.nav.parent / "rules").exists())
        self.assertFalse(list((self.repo / ".git").glob(".spec-archive-*")))

    def test_syscall_boundaries_before_and_after_publication(self):
        self.prepare()
        initial = self.repo.parent / "original"
        shutil.copytree(self.repo / "specs", initial)
        for stage in ("prepare-dir-0", "prepare-new-0", "prepare-old-1", "prepare-proof", "prepare-journal",
                      "publish-spec-archive.pending", "publish-archive", "publish-rules",
                      "publish-add.md", "publish-spec.md", "publish-.spec-receipt.json", "publish-demo"):
            with self.subTest(stage=stage):
                self.crash(stage)
                self.assertFalse(any(p.name.startswith(".spec-") and p.name != archive.RECEIPT
                                     for p in (self.repo / "specs").rglob("*")))
                if stage.startswith("prepare-"):
                    self.assertFalse(self.journal.exists())
                    self.assertEqual(self.original, self.snapshot())
                    # An interrupted private preparation can safely start over.
                    self.crash("publish-spec-archive.pending")
                self.assertTrue(self.journal.exists())
                self.recover()
                if stage == "publish-demo":
                    self.assertTrue(archive.same_archive(self.archive / "demo", self.fp))
                    shutil.rmtree(self.repo / "specs")
                    shutil.copytree(initial, self.repo / "specs")
                self.assert_original()

    def test_syscall_boundaries_during_rollback(self):
        self.prepare()
        self.crash("publish-" + archive.RECEIPT)
        self.crash("publish-spec.md")
        self.crash("publish-old.md")
        self.recover()
        self.assert_original()
        self.crash("publish-spec-archive.pending")
        self.crash("cleanup-new-0")
        self.crash("cleanup-dir-0")
        self.recover()
        self.assert_original()

    def test_no_clobber_and_unclaimed_directories(self):
        self.prepare()
        first = staging.slot(self.journal.parent, self.fp, "dir-0")
        first.mkdir(mode=0o700)
        self.assertIn("未登记", self.recover(code=2))
        self.assertTrue(first.exists())
        first.rmdir()
        self.crash("publish-spec-archive.pending")
        saved = self.repo.parent / "saved"
        for path in (first, self.archive):
            if path == first:
                first.rename(saved)
            path.mkdir(mode=0o700)
            self.recover(code=2)
            self.assertTrue(path.is_dir() and self.journal.exists())
            path.rmdir()
            if path == first:
                saved.rename(first)
        self.recover()
        self.assert_original()
        # The actual publication primitive must reject a concurrent arrival,
        # even if it is an empty directory that normal rename would replace.
        with archive.directory(self.repo.parent) as fd:
            for directory in (False, True):
                for name in ("src", "dst"):
                    path = self.repo.parent / name
                    if directory:
                        path.mkdir()
                    else:
                        path.write_text(name)
                wanted = (self.repo.parent / "dst").stat().st_ino
                with self.assertRaises(FileExistsError):
                    staging.rename_exclusive(fd, "src", fd, "dst")
                self.assertEqual((self.repo.parent / "dst").stat().st_ino, wanted)
                for name in ("src", "dst"):
                    path = self.repo.parent / name
                    path.rmdir() if directory else path.unlink()

    def test_no_partial_rollback_on_missing_or_replaced_backup(self):
        self.prepare()
        self.crash("publish-" + archive.RECEIPT)
        snapshot = self.snapshot()
        backup = staging.slot(self.journal.parent, self.fp, "old-1")
        saved = self.repo.parent / "saved"
        os.link(backup, saved)
        self.recover(code=2)
        self.assertEqual(snapshot, self.snapshot())
        saved.unlink()
        backup.rename(saved)
        self.assertIn("副本缺失", self.recover(code=2))
        self.assertEqual(snapshot, self.snapshot())
        shutil.copyfile(saved, backup)
        self.assertIn("暂存文件", self.recover(code=2))
        self.assertEqual(snapshot, self.snapshot())
        backup.unlink()
        saved.rename(backup)
        self.recover()
        self.assert_original()

    def test_v2_restore_interrupted_during_private_preparation(self):
        self.start()
        before = self.snapshot()
        original = self.cap.read_text()
        new = original.replace("旧读法", "新读法")
        previous = Path.cwd()
        try:
            os.chdir(self.repo)
            state = archive.prepare(self.folder.relative_to(self.repo), {self.cap.relative_to(self.repo): (original, new)})
        finally:
            os.chdir(previous)
        state["format"] = 2
        self.fp = state["preview"]
        self.cap.write_text(new)
        self.journal.write_bytes(encoded(state))
        self.crash("prepare-old-0")
        self.crash("publish-spec.md")
        self.recover()
        self.assertEqual(before, self.snapshot())
        self.assertFalse(self.journal.exists())
        self.assertFalse(list(self.journal.parent.glob(".spec-archive-*")))

    def test_crash_matrix_and_second_interruption(self):
        self.prepare()
        template = self.repo.parent / "initial"
        shutil.copytree(self.repo / "specs", template)
        stages = ["replace-spec-archive.pending", "create_parents",
                  *(f"install-{n}" for n in range(1, 6)), "replace-" + archive.RECEIPT,
                  "commit_folder", "remove-spec-archive.pending"]
        for stage in stages:
            with self.subTest(stage=stage):
                self.crash(stage)
                self.assertEqual(self.journal.exists(), stage != "remove-spec-archive.pending")
                if stage.startswith("install-") or stage == "replace-" + archive.RECEIPT:
                    self.crash("install-1")
                    self.assertTrue(self.journal.exists())
                if stage == "replace-" + archive.RECEIPT:
                    self.crash("remove-" + archive.RECEIPT)
                    self.crash("clean_parents")
                self.recover()
                if stage in ("commit_folder", "remove-spec-archive.pending"):
                    committed = self.snapshot()
                    self.assertTrue(archive.same_archive(self.archive / "demo", self.fp))
                    self.assertFalse(self.source.exists() or self.journal.exists())
                    self.assertTrue(self.new.exists())
                    self.assertIn("重新读取", self.cap.read_text())
                    self.recover()
                    self.assertEqual(committed, self.snapshot())
                    shutil.rmtree(self.repo / "specs")
                    shutil.copytree(template, self.repo / "specs")
                self.assert_original()

    def test_mid_write_and_pending_reject_other_consumers(self):
        self.prepare()
        with subprocess.Popen(self.command("pause"), cwd=self.repo, env=self.env, stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as child:
            try:
                self.assertTrue(select.select([child.stderr], [], [], 15)[0], "writer did not pause")
                self.assertEqual(child.stderr.readline().strip(), "paused")
                self.assertTrue((self.nav.parent / "rules/add.md").exists())
                self.assertTrue(self.source.exists())
                partial = self.snapshot()
                self.assert_blocked("锁")
                self.assertEqual(self.snapshot(), partial)
            finally:
                child.communicate("continue\n", timeout=10)
            self.assertEqual(child.returncode, 86)
        self.assert_blocked("恢复")
        self.assertEqual(self.snapshot(), partial)
        self.recover()
        self.assert_original()
        self.assertIn("旧入口", self.cli("rules", RULE="play.old"))

    def assert_blocked(self, reason):
        for action in ("rules", "diff", "check", "archive", "rollback"):
            output = self.cli(action, code=2)
            self.assertIn(reason, output)
            self.assertNotIn("### ", output)
            self.assertNotIn("EXPECT=", output)
        self.assertIn(reason, self.cli("archive", "another", code=2, APPLY="1", EXPECT=self.fp))
        with self.assertRaisesRegex(ValueError, reason):
            worktree_catalog(self.repo)

    def test_reader_first_no_lock_or_index_writes(self):
        self.prepare()
        index = self.repo / ".git/index"
        before = (index.read_bytes(), index.stat().st_mtime_ns, sorted(os.listdir(index.parent)))
        with spec_lock.tree_lock(self.repo) as admin:
            old_x = self.source.read_bytes()
            with spec_lock.tree_lock(self.repo, gitdir=admin):
                self.assertIn("旧入口", self.cli("rules", RULE="play.old"))
                self.assertIn("锁", self.recover(code=2))
                with self.assertRaisesRegex(ValueError, "升级"):
                    with spec_lock.tree_lock(self.repo, exclusive=True):
                        self.fail("upgraded")
            self.assertIn("play.old", self.nav.read_text())
            self.assertEqual(old_x, self.source.read_bytes())
        self.assertEqual(before, (index.read_bytes(), index.stat().st_mtime_ns, sorted(os.listdir(index.parent))))
        self.assert_original()
        self.apply(self.fp)
        self.assertIn("play.new", self.nav.read_text())
        self.assertFalse(self.source.exists())

    def test_foreign_content_and_symlinks_remain_untouched(self):
        self.prepare()
        self.crash("replace-" + archive.RECEIPT)
        fixed = self.cap.read_bytes()
        proof = self.folder / archive.RECEIPT
        saved = proof.read_bytes()
        for target in (self.cap, self.new, proof, self.report):
            with self.subTest(path=target):
                old = target.read_bytes()
                target.write_text("manual")
                before = self.snapshot()
                self.recover(code=2)
                self.assertEqual(before, self.snapshot())
                self.assertTrue(self.journal.exists())
                target.write_bytes(old)
        self.assertEqual((fixed, saved), (self.cap.read_bytes(), proof.read_bytes()))
        outside = self.repo.parent / "outside"
        outside.write_text("do not modify")
        old = self.new.read_bytes()
        original = self.repo.parent / "original-file"
        self.new.rename(original)
        self.new.symlink_to(outside)
        self.recover(code=2)
        self.assertEqual(outside.read_text(), "do not modify")
        self.new.unlink()
        self.new.write_bytes(old)
        self.new.chmod(original.stat().st_mode & 0o777)
        self.assertIn("已被替换", self.recover(code=2))
        self.new.unlink()
        original.rename(self.new)
        self.rules.rename(self.rules.parent / "owned")
        self.rules.symlink_to(self.repo.parent)
        self.recover(code=2)
        self.assertTrue(self.journal.exists())
        self.rules.unlink()
        (self.rules.parent / "owned").rename(self.rules)
        self.recover()
        self.assert_original()

    def test_commit_only_when_receipt_and_all_finals_match(self):
        self.prepare()
        self.crash("commit_folder")
        for path in (self.archive / "demo" / archive.RECEIPT, self.archive / "demo/report.md", self.new):
            old = path.read_bytes()
            path.write_text("manual")
            before = self.snapshot()
            self.recover(code=2)
            self.assertTrue(self.journal.exists())
            self.assertEqual(before, self.snapshot())
            path.write_bytes(old)
        self.source.write_text("unexpected")
        self.recover(code=2)
        self.source.unlink()
        self.recover()
        self.assertFalse(self.journal.exists())
        self.assertTrue(archive.same_archive(self.archive / "demo", self.fp))

    def test_fingerprint_binds_existence_evidence_mode_and_competitors(self):
        self.prepare()
        old_mode = self.cap.stat().st_mode & 0o777
        self.cap.chmod(0o600 if old_mode != 0o600 else 0o640)
        self.assertNotEqual(self.fp, self.preview())
        self.assertIn("指纹不符", self.recover(code=1))
        self.cap.chmod(old_mode)
        self.new.write_text("### play.new\nmanual")
        self.assertIn("play.new", self.recover(code=1))
        self.new.unlink()
        (self.folder / "trace.txt").write_text("fresh evidence")
        self.assertNotEqual(self.fp, self.preview())
        self.assertIn("指纹不符", self.recover(code=1))
        (self.folder / "trace.txt").unlink()
        competing = self.folder.parent / "another"
        competing.mkdir()
        (competing / "spec.md").write_text(self.spec.read_text().replace("IMPLEMENTED", "DRAFT"))
        self.assertIn("冲突", self.recover(code=1))
        shutil.rmtree(competing)
        self.assert_original()

    def test_empty_file_absence_and_unclaimed_receipt(self):
        self.prepare()
        proof = self.folder / archive.RECEIPT
        proof.write_bytes(b"")
        self.assertIn("已有凭据", self.cli("archive", code=1))
        self.assertEqual(proof.read_bytes(), b"")
        proof.unlink()
        self.assertIsNone(archive.snapshot(self.new))
        self.new.write_bytes(b"")
        self.new.chmod(0o640)
        empty = archive.snapshot(self.new)
        self.assertEqual(empty, dict(mode=0o640, text="", sha256=sha(b"")))
        archive.install(self.new, empty, None, staged=None)
        self.assertIsNone(archive.snapshot(self.new))
        tmp = self.journal.parent / "empty"
        archive.install(self.new, None, empty, staged=(tmp, staging.prepare_file(tmp, b"", 0o640)))
        self.assertEqual(archive.snapshot(self.new), empty)

    def test_original_legacy_journal_and_invalid_paths(self):
        self.start()
        self.original = self.snapshot()
        relative = str(self.cap.relative_to(self.repo))
        old = self.cap.read_text()
        new = old.replace("旧读法", "新读法")
        self.cap.write_text(new)
        files = archive.materials(self.folder)
        for extra in ("specs/capabilities/play/specXmd", "specs/capabilities/Play/spec.md",
                      "specs/capabilities/../spec.md", "specs/capabilities/play/rules/old.md",
                      "../other", "/tmp/plain", None):
            with self.subTest(extra=extra):
                paths = {relative: [old, new]}
                if extra:
                    paths[extra] = ["x", "y"]
                pairs = {p: [sha(a.encode()), sha(b.encode())] for p, (a, b) in paths.items()}
                self.fp = sha(encoded(["demo", files, pairs]))
                self.journal.write_bytes(encoded(dict(name="demo", files=files, paths=paths, created=True, preview=self.fp)))
                if extra:
                    self.assertIn("非法", self.recover(code=2))
                    self.assertEqual(self.cap.read_text(), new)
                    self.assertTrue(self.journal.exists())
                else:
                    self.recover()
        self.assertEqual(self.snapshot(), self.original)

    def test_draining_old_writer_blocks_shared_reads(self):
        self.start()
        with spec_lock.lock(self.repo / ".git"):
            self.assertIn("锁", self.cli("rules", code=2))
            self.assertIn("锁", self.cli("check", code=2))
        self.assertIn("旧读法", self.cli("rules", RULE="play.read"))

    def test_unknown_version_suspicious_path_and_unsupported_directory_lock(self):
        self.prepare()
        with mock.patch.object(spec_lock.fcntl, "flock", side_effect=OSError(errno.ENOTSUP, "unsupported")):
            with self.assertRaisesRegex(ValueError, "目录锁"):
                worktree_catalog(self.repo)
        self.assertFalse((self.repo / ".git/spec-archive.lock").exists())
        self.crash("install-1")
        raw = self.journal.read_bytes()
        for what in ("format", "path", "mode", "hash", "identity"):
            state = json.loads(raw)
            if what == "format":
                state["format"] = archive.JOURNAL_VERSION + 1
            elif what == "path":
                state["paths"]["specs/capabilities/../spec.md"] = next(iter(state["paths"].values()))
            elif what == "identity":
                state["created"]["specs/changes"] = [1, 2]
            else:
                first = next(iter(state["paths"].values()))["new"]
                first["mode" if what == "mode" else "sha256"] = 0o777 if what == "mode" else "0" * 64
            self.journal.write_bytes(encoded(state))
            before = self.snapshot()
            self.recover(code=2)
            self.assertEqual(before, self.snapshot())
            self.assertTrue(self.journal.exists())
        self.journal.write_bytes(raw)
        self.recover()
        self.assert_original()


if __name__ == "__main__":
    if sys.argv[1:2] == ["--interrupt"]:
        interrupt(sys.argv[2], sys.argv[3])
    else:
        main()
