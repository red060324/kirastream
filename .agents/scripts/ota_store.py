"""Durable OTA cutover protocol. All mutations run under the host lock."""
import hashlib
import json
import os
import re
import stat

import ota


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


def digest(body):
    return hashlib.sha256(body).hexdigest()


def checked(info, directory=False):
    kind = stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode) and info.st_nlink == 1
    require(kind and info.st_uid == os.geteuid() and not info.st_mode & 0o022,
            "untrusted OTA file or directory")


def read(path, limit=ota.MAX_BYTES):
    checked(path.parent.lstat(), True)
    checked(path.lstat())
    fd = os.open(str(path), os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as f:
        info = os.fstat(fd)
        checked(info)
        body = f.read(limit + 1)
        require(len(body) == info.st_size and len(body) <= limit, "oversized or unstable file")
        return body


def record(path, limit=ota.MAX_BYTES):
    body = read(path, limit)
    item = ota.parse(body)
    require(isinstance(item, dict) and encoded(item) == body, "invalid canonical OTA record")
    return item


def write(path, body, mode=0o644):
    checked(path.parent.lstat(), True)
    try:
        checked(path.lstat())
    except FileNotFoundError:
        pass
    ota.atomic(path, body, mode)


def generation(value):
    return type(value) is int and 0 < value < 2 ** 63


def identity(item):
    require(isinstance(item, dict) and set(item) == {"digest", "generation", "sha", "tag", "version"}
            and all(isinstance(item[k], str) for k in ("digest", "sha", "tag", "version"))
            and generation(item["generation"]) and re.fullmatch("[a-f0-9]{64}", item["digest"])
            and re.fullmatch("[a-f0-9]{40}", item["sha"]), "invalid OTA identity")
    ota.version(item["version"])
    require(item["tag"] in ("v" + item["version"], "android-v" + item["version"]), "invalid OTA tag")
    return item


def snapshot(target, number):
    fields = ota.fields(target["version"], target["tag"], target["text"])
    raw = encoded(dict(fields, format=1, generation=number, sha=target["sha"], tag=target["tag"]))
    require(len(raw) <= ota.MAX_BYTES, "oversized OTA snapshot")
    key = identity(dict(digest=digest(raw), generation=number, sha=target["sha"],
                        tag=target["tag"], version=target["version"]))
    return key, raw


def matches(target, key):
    expected, raw = snapshot(target, key["generation"])
    require(expected == key, "different task or same version with different content")
    return raw


class Store:
    def __init__(self, root):
        self.folder = root / "snapshots"
        self.pointer = self.folder / "active.json"
        self.state = root / "state" / "state.json"
        self.private = root / "private"
        for folder in (root, self.folder, self.state.parent, self.private):
            checked(folder.lstat(), True)
        require(self.private.stat().st_mode & 0o077 == 0, "OTA control directory is not private")

    def load(self):
        # Never infer a missing or broken lower bound from a snapshot, pointer or environment.
        current = record(self.state)
        require(set(current) == {"confirmed", "format", "pending"} and
                type(current["format"]) is int and current["format"] == 1, "invalid OTA state")
        floor = identity(current["confirmed"])
        if current["pending"] is not None:
            pending = identity(current["pending"])
            require(pending["generation"] == floor["generation"] + 1
                    and ota.version(pending["version"]) > ota.version(floor["version"]),
                    "invalid OTA cutover")
        return current

    def check_pointer(self, key):
        try:
            existing = identity(record(self.pointer))
        except FileNotFoundError:
            return
        require(existing == key or (existing["generation"] < key["generation"] and
                                    ota.version(existing["version"]) < ota.version(key["version"])),
                "unproven OTA pointer")

    def files(self, key):
        return [self.folder / (str(key["generation"]) + suffix) for suffix in (".json", ".recovery.json")]

    def expected(self, key):
        for path in self.files(key):
            try:
                raw = read(path)
            except FileNotFoundError:
                continue
            if digest(raw) == key["digest"]:
                body = ota.parse(raw)
                target = dict(key, text=body["changelog"])
                require(matches(target, key) == raw, "invalid OTA snapshot")
                return ota.fields(key["version"], key["tag"], target["text"])
        raise ValueError("no verified copy of current OTA generation")

    def copies(self, key, raw, repair=False):
        for path in self.files(key):
            try:
                existing = read(path)
                if existing == raw:
                    continue
                # Only the already authorized generation can repair local drift.
                require(repair, "staging collision")
            except FileNotFoundError:
                pass
            write(path, raw)
        require(all(read(path) == raw for path in self.files(key)), "OTA preparation failed")

    def stage(self, current, key, raw):
        created = [p for p in self.files(key) if not os.path.lexists(str(p))]
        try:
            self.copies(key, raw)
            # This single rename is the visible cutover. A failed directory
            # sync may still leave it visible, so consult disk before cleanup.
            write(self.state, encoded(dict(current, pending=key)))
        except Exception:
            if self.load() == current:
                for path in created:
                    try:
                        if read(path) == raw:
                            path.unlink()
                    except FileNotFoundError:
                        pass
            raise

    def initialize(self, target):
        """Only the local, separately authorized transition may seed a first floor."""
        key, raw = snapshot(target, 1)
        try:
            state = self.load()
        except FileNotFoundError:
            # Keep proof of a partially completed import. Never silently reset a lost floor.
            marker = self.private / "import.json"
            try:
                existing = record(marker)
            except FileNotFoundError:
                existing = dict(initial=key, committed=False)
                write(marker, encoded(existing), 0o600)
            require(existing == dict(initial=key, committed=False), "already activated, missing OTA state")
            self.copies(key, raw)
            write(self.state, encoded(dict(confirmed=key, format=1, pending=None)))
        else:
            require(state["pending"] is None, "OTA cutover unresolved")
            key = state["confirmed"]
            self.check_pointer(key)
            if ota.version(target["version"]) > ota.version(key["version"]):
                # A newer release may have been confirmed in environment
                # mode after an explicit projection. We are still frozen
                # and the caller has matched its signed record and live API.
                key, raw = snapshot(target, key["generation"] + 1)
                self.copies(key, raw)
                write(self.state, encoded(dict(confirmed=key, format=1, pending=None)))
            else:
                self.copies(key, matches(target, key), repair=True)
        self.check_pointer(key)
        write(self.pointer, encoded(key))
        write(self.private / "import.json", encoded(dict(initial=key, committed=True)), 0o600)

    def prepare(self, target, check):
        state = self.load()
        original = state["pending"] or state["confirmed"]
        self.check_pointer(original)
        current = ota.version(original["version"])
        new = ota.version(target["version"])
        require(new >= current, "OTA downgrade")
        if new == current:
            key = original
            self.copies(key, matches(target, key), repair=True)
        else:
            require(state["pending"] is None, "resolve pending OTA before advancing")
            check(self.expected(original))
            key, raw = snapshot(target, original["generation"] + 1)
            self.stage(state, key, raw)
        if not self.pointer.exists() or record(self.pointer) != key:
            write(self.pointer, encoded(key))
        check(self.expected(key))
        return key

    def confirm(self, target, check):
        state = self.load()
        key = state["pending"] or state["confirmed"]
        raw = matches(target, key)
        require(identity(record(self.pointer)) == key and all(read(path) == raw for path in self.files(key)),
                "unverified OTA pointer or snapshot")
        check(self.expected(key))
        if state["pending"] is not None:
            write(self.state, encoded(dict(confirmed=key, format=1, pending=None)))
        require(self.load() == dict(confirmed=key, format=1, pending=None), "OTA confirmation incomplete")
        return key
