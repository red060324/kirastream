"""Durable cutover, interrupted writes and independent floor regressions."""
from pathlib import Path
import os
import tempfile
import unittest
from unittest.mock import patch

import ota
import ota_store as store

OLD = dict(version="1.8.0", tag="v1.8.0", sha="a" * 40, text="旧版原文")
NEXT = dict(version="1.8.9", tag="android-v1.8.9", sha="b" * 40, text="新版本")
LAST = dict(version="1.8.10", tag="android-v1.8.10", sha="c" * 40, text="下一版本")


def fields(target):
    return ota.fields(target["version"], target["tag"], target["text"])


def temporary(test):
    temp = tempfile.TemporaryDirectory()
    test.addCleanup(temp.cleanup)
    root = Path(temp.name)
    for name in ("private", "snapshots", "state"):
        (root / name).mkdir(mode=0o700)
    return root


class StoreTests(unittest.TestCase):
    def setUp(self):
        self.root = temporary(self)
        self.store = store.Store(self.root)
        self.store.initialize(OLD)
        self.a, _ = store.snapshot(OLD, 1)
        self.b, self.new = store.snapshot(NEXT, 2)

    def test_cutover_faults_and_durable_recovery(self):
        for moment in ("before", "after"):
            for step in ("2.json", "2.recovery.json", "intent", "active.json", "confirmed"):
                with self.subTest(moment=moment, step=step):
                    folder = temporary(self)
                    host = store.Store(folder)
                    host.initialize(OLD)
                    calls = []
                    atomic = ota.atomic

                    def interrupt(path, raw, mode):
                        name = path.name
                        if name == "state.json":
                            name = "intent" if ota.parse(raw)["pending"] else "confirmed"
                        calls.append(name)
                        if step == name and moment == "before":
                            raise OSError("interrupted before rename")
                        atomic(path, raw, mode)
                        if step == name and moment == "after":
                            raise OSError("interrupted after rename")

                    with patch.object(ota, "atomic", interrupt), self.assertRaises(OSError):
                        host.prepare(NEXT, lambda _: None)
                        host.confirm(NEXT, lambda _: None)
                    self.assertEqual(calls[-1], step)
                    cold = store.Store(folder)
                    state = cold.load()
                    cutover = step in ("active.json", "confirmed") or step == "intent" and moment == "after"
                    active = state["pending"] or state["confirmed"]
                    self.assertEqual(active, self.b if cutover else self.a)
                    self.assertEqual(cold.expected(active), fields(NEXT if cutover else OLD))
                    self.assertEqual(state["confirmed"] == self.b, step == "confirmed" and moment == "after")
                    cold.prepare(NEXT, lambda _: None)
                    cold.confirm(NEXT, lambda _: None)
                    self.assertEqual(cold.load(), dict(format=1, confirmed=self.b, pending=None))
                    with patch.object(ota, "atomic") as write:
                        cold.prepare(NEXT, lambda _: None)
                        cold.confirm(NEXT, lambda _: None)
                        write.assert_not_called()

    def test_atomic_sync_and_failure_cleanup(self):
        path = self.root / "state" / "proof"
        ota.atomic(path, b"first")
        with patch.object(ota.os, "fsync", side_effect=OSError("disk full")):
            with self.assertRaises(OSError):
                ota.atomic(path, b"second")
        self.assertEqual(path.read_bytes(), b"first")
        self.assertEqual(list(path.parent.glob(".kirastream-*")), [])
        with patch.object(ota.os, "fsync", wraps=os.fsync) as synced:
            ota.atomic(path, b"third")
            self.assertEqual(synced.call_count, 2)
        self.assertEqual(path.read_bytes(), b"third")

    def test_current_and_pending_recovery(self):
        def broken(version):
            raise RuntimeError("endpoint mismatch")

        with self.assertRaises(RuntimeError):
            self.store.prepare(NEXT, broken)
        self.assertEqual(self.store.load()["confirmed"], self.a)
        self.assertFalse(self.store.files(self.b)[0].exists())

        def after(fields):
            if fields["latestVersion"] == NEXT["version"]:
                raise RuntimeError("after cutover")

        with self.assertRaises(RuntimeError):
            self.store.prepare(NEXT, after)
        with self.assertRaises(RuntimeError):
            self.store.confirm(NEXT, broken)
        self.assertEqual(self.store.load(), dict(format=1, confirmed=self.a, pending=self.b))
        for target in (OLD, LAST, dict(NEXT, text="重新签署"), dict(NEXT, sha="f"*40),
                       dict(NEXT, tag="v1.8.9"), dict(NEXT, text="")):
            with self.subTest(target=target), self.assertRaises(ValueError):
                self.store.prepare(target, lambda _: None)
        for path in self.store.files(self.b):
            path.write_bytes(self.new.replace("新版本".encode(), "漂移".encode()))
        with self.assertRaises(ValueError):
            self.store.confirm(NEXT, lambda _: None)
        self.store.prepare(NEXT, lambda _: None)
        for path in self.store.files(self.b):
            self.assertEqual(path.read_bytes(), self.new)
        self.store.confirm(NEXT, lambda _: None)
        self.store.prepare(LAST, lambda _: None)
        self.store.confirm(LAST, lambda _: None)
        self.assertEqual(self.store.load()["confirmed"]["version"], LAST["version"])
        for delayed in (self.store.prepare, self.store.confirm):
            with self.assertRaises(ValueError):
                delayed(NEXT, lambda _: None)
        self.assertTrue(all(path.exists() for path in self.store.files(self.b)))

    def test_pending_with_stale_pointer_requires_same_generation_repair(self):
        self.store.prepare(NEXT, lambda _: None)
        # Crash between durable pending state and active pointer publication.
        store.write(self.store.pointer, store.encoded(self.a))
        primary, backup = self.store.files(self.b)
        backup.unlink()
        cold = store.Store(self.root)
        before = {p: p.read_bytes() for p in (primary, cold.pointer, cold.state)}
        with self.assertRaises(ValueError):
            cold.confirm(NEXT, lambda _: self.fail("premature confirmation"))
        for wrong in (dict(NEXT, text="other content"), OLD, LAST):
            with self.assertRaises(ValueError):
                cold.prepare(wrong, lambda _: self.fail("wrong generation"))
        self.assertFalse(backup.exists())
        self.assertEqual(before, {p: p.read_bytes() for p in before})
        with patch.object(store, "write", wraps=store.write) as writes:
            self.assertEqual(cold.prepare(NEXT, lambda _: None), self.b)
            self.assertEqual([c.args[0] for c in writes.call_args_list], [backup, cold.pointer])
        self.assertEqual(cold.confirm(NEXT, lambda _: None), self.b)
        with patch.object(store, "write") as writes:
            self.assertEqual(cold.prepare(NEXT, lambda _: None), self.b)
            self.assertEqual(cold.confirm(NEXT, lambda _: None), self.b)
            writes.assert_not_called()
        self.assertEqual(cold.load(), dict(format=1, confirmed=self.b, pending=None))

    def test_state_pointer_replay_and_missing_floor(self):
        self.store.prepare(NEXT, lambda _: None)
        self.store.confirm(NEXT, lambda _: None)
        store.write(self.store.pointer, store.encoded(self.a))
        with self.assertRaises(ValueError):
            self.store.prepare(OLD, lambda _: None)
        self.store.prepare(NEXT, lambda _: None)
        self.assertEqual(store.record(self.store.pointer), self.b)
        for forged in (dict(self.b, digest="f"*64), dict(self.b, generation=3)):
            store.write(self.store.pointer, store.encoded(forged))
            with self.assertRaises(ValueError):
                self.store.prepare(NEXT, lambda _: None)
        store.write(self.store.pointer, store.encoded(self.b))
        self.store.state.unlink()
        with self.assertRaises(FileNotFoundError):
            self.store.prepare(OLD, lambda _: None)
        with self.assertRaises(ValueError):
            self.store.initialize(OLD)
        self.assertFalse(self.store.state.exists())

    def test_reactivation_after_a_newer_verified_environment_release(self):
        self.store.initialize(NEXT)
        self.assertEqual(self.store.load(), dict(confirmed=self.b, format=1, pending=None))
        self.assertEqual(store.record(self.store.pointer), self.b)
        for target in (OLD, dict(NEXT, text="同一版本改写")):
            with self.assertRaises(ValueError):
                self.store.initialize(target)
        self.store.prepare(LAST, lambda _: None)
        with self.assertRaises(ValueError):
            self.store.initialize(LAST)
        self.assertEqual(self.store.load()["confirmed"], self.b)
        self.assertEqual(self.store.expected(self.b), fields(NEXT))

    def test_untrusted_files_and_noncanonical_records(self):
        path = self.store.state
        original = path.read_bytes()
        for body in (b"{", b"[]", b"{}", original.replace(b'"format":1', b'"format":1,"format":1'),
                     original.replace(b'"format":1', b'"format":true'), original+b" ",
                     original.replace(b'"generation":1', b'"generation":0'), b"x"*(ota.MAX_BYTES+1)):
            with self.subTest(length=len(body)), self.assertRaises(ValueError):
                path.write_bytes(body)
                self.store.prepare(NEXT, lambda _: None)
        path.write_bytes(original)
        path.chmod(0o666)
        with self.assertRaises(ValueError):
            self.store.load()
        path.chmod(0o600)
        link = path.with_suffix(".linked")
        for kind in ("symlink", "hardlink", "fifo", "directory"):
            if kind == "symlink":
                link.symlink_to(path)
            elif kind == "hardlink":
                os.link(path, link)
            elif kind == "directory":
                link.mkdir()
            else:
                os.mkfifo(link)
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                store.read(link)
            with self.assertRaises(ValueError):
                store.write(link, b"wrong")
            link.rmdir() if kind == "directory" else link.unlink()
        with patch.object(os, "geteuid", return_value=os.geteuid()+1), self.assertRaises(ValueError):
            self.store.load()
        self.assertEqual(path.read_bytes(), original)
        bad = self.store.files(self.b)[0]
        bad.symlink_to(path)
        with self.assertRaises(ValueError):
            self.store.prepare(NEXT, lambda _: None)
        self.assertEqual(path.read_bytes(), original)


if __name__ == "__main__":
    unittest.main()
