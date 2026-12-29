"""Bounded read-only Git and filesystem operations for the two workspace queries."""
from dataclasses import dataclass
from functools import lru_cache
import hashlib
import os
from pathlib import Path
import re
import selectors
import shutil
import signal
import stat
import subprocess
import time


MAX_GIT = 4 * 1024 * 1024
MAX_TEXT = 512 * 1024
MAX_PATHS = 12000
MAX_TREES = 64
SHA = re.compile(r"[0-9a-f]{40}")
SAFE_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,91}")
PRIVATE = re.compile(r"(?i)secret|token|password|credential|\.env|key(store)?\.|private|gh[pousr]_")


class Unavailable(Exception):
    """Only short, fixed explanations cross the output boundary."""


def digest(data):
    return hashlib.sha256(data if isinstance(data, bytes) else str(data).encode("utf-8", "surrogateescape")).hexdigest()


def safe_name(name):
    return bool(SAFE_NAME.fullmatch(name) and not PRIVATE.search(name))


def display_path(path):
    parts = path.split("/")
    if path == "Makefile":
        return path
    if (len(parts) == 3 and parts[:2] in ([".agents", "scripts"], [".github", "workflows"])
            and safe_name(parts[2]) and parts[2].endswith((".py", ".yml", ".sh"))):
        return path
    if (len(path) <= 230 and path.startswith(("apps/", "specs/", "services/", "packages/", "docs/"))
            and all(safe_name(s) for s in parts)):
        return path
    return "路径#" + digest(path)[:10]


def regular_file(root, rel, limit=MAX_TEXT):
    """Resolve beneath an open directory. No symlinks, devices, FIFOs or hard links."""
    parts = rel.split("/")
    if not parts or any(p in ("", ".", "..") for p in parts):
        raise Unavailable("路径越界")
    base = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    directory = base | os.O_DIRECTORY
    try:
        fd = os.open("/", directory)
        try:
            for name in (*root.parts[1:], *parts[:-1]):
                child = os.open(name, directory, dir_fd=fd)
                os.close(fd)
                fd = child
            before = os.stat(parts[-1], dir_fd=fd, follow_symlinks=False)
            if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1:
                raise Unavailable("材料非独立普通文件")
            if before.st_size > limit:
                raise Unavailable("材料超限")
            leaf = os.open(parts[-1], base, dir_fd=fd)
            with os.fdopen(leaf, "rb") as src:
                if not os.path.samestat(before, os.fstat(leaf)):
                    raise Unavailable("材料身份变化")
                data = src.read(limit + 1)
                after = os.fstat(leaf)
                if len(data) != before.st_size or after.st_mtime_ns != before.st_mtime_ns:
                    raise Unavailable("材料读取中变化")
                return data
        finally:
            os.close(fd)
    except FileNotFoundError:
        return None
    except (OSError, ValueError):
        raise Unavailable("材料不可安全读取") from None


def run(args, cwd, env, deadline, limit=MAX_GIT, *, data=None, help_text=False, discard=False):
    """Bound output while reading, reap the process group even on interrupt or timeout."""
    if time.monotonic() >= deadline:
        raise Unavailable("查询超时")
    try:
        child = subprocess.Popen(args, cwd=cwd, env=env, start_new_session=True,
                                 stdin=subprocess.PIPE if data else subprocess.DEVNULL,
                                 stdout=subprocess.DEVNULL if discard else subprocess.PIPE,
                                 stderr=subprocess.STDOUT if help_text else subprocess.DEVNULL)
    except (OSError, ValueError):
        raise Unavailable("工具不可用") from None
    output = bytearray()
    with child, selectors.DefaultSelector() as poll:
        try:
            if child.stdout:
                poll.register(child.stdout, selectors.EVENT_READ)
            if child.stdin:
                poll.register(child.stdin, selectors.EVENT_WRITE)
            while poll.get_map():
                for event, mask in poll.select(max(0, deadline - time.monotonic())):
                    pipe = event.fileobj
                    if mask == selectors.EVENT_WRITE:
                        data = data[os.write(pipe.fileno(), data[:512]):]
                        if not data:
                            poll.unregister(pipe)
                            pipe.close()
                    else:
                        chunk = os.read(pipe.fileno(), 65536)
                        if not chunk:
                            poll.unregister(pipe)
                        output.extend(chunk)
                        if len(output) > limit:
                            raise Unavailable("查询输出超限")
                if time.monotonic() >= deadline:
                    raise Unavailable("查询超时")
            code = child.wait(timeout=max(.001, deadline - time.monotonic()))
            return code, bytes(output)
        except subprocess.TimeoutExpired:
            raise Unavailable("查询超时") from None
        except OSError:
            raise Unavailable("工具通信失败") from None
        finally:
            if child.returncode is None:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                child.wait()


@dataclass(frozen=True)
class Entry:
    root: Path
    head: str
    branch: str
    flags: tuple

    @property
    def key(self):
        return digest(self.root)[:12]

    @property
    def label(self):
        name = self.root.name
        return (name if safe_name(name) else "工作区") + "#" + self.key


def entries(raw):
    seen = set()
    for block in raw.rstrip(b"\0").split(b"\0\0"):
        fields = dict(s.partition(b" ")[::2] for s in block.split(b"\0"))
        path = fields.get(b"worktree", b"")
        if not path.startswith(b"/") or path in seen or b".." in path.split(b"/"):
            raise Unavailable("工作区清单异常")
        seen.add(path)
        flags = tuple(k.decode() for k in (b"bare", b"locked", b"prunable", b"detached") if k in fields)
        branch = os.fsdecode(fields.get(b"branch", b"")).removeprefix("refs/heads/")
        sha = os.fsdecode(fields.get(b"HEAD", b""))
        yield Entry(Path(os.fsdecode(path)), sha if SHA.fullmatch(sha) else "", branch, flags)


class LocalPaths(dict):
    """Keep staged blob identities separate from the working copy at the same path."""
    def __init__(self):
        super().__init__()
        self.staged = {}


def status_paths(raw):
    paths = LocalPaths()
    for row in raw.split(b"\0"):
        if not row:
            continue
        kind = row[:1]
        count = {b"1": 8, b"u": 10, b"?": 1}.get(kind)
        if not count:
            raise Unavailable("状态记录不完整")
        parts = row.split(b" ", count)
        if len(parts) != count + 1 or not parts[-1]:
            raise Unavailable("路径记录不完整")
        state = "??" if kind == b"?" else "UU" if kind == b"u" else os.fsdecode(parts[1])
        if len(state) != 2:
            raise Unavailable("索引状态不明")
        path = os.fsdecode(parts[-1])
        if kind == b"1" and state[0] != ".":
            obj = os.fsdecode(parts[7])
            if not SHA.fullmatch(obj):
                raise Unavailable("索引对象异常")
            paths.staged[path] = None if state[0] == "D" else (parts[4], obj)
        if path in paths:
            # A staged removal plus an untracked replacement is a single path, two layers.
            if {state, paths[path]} != {"D.", "??"}:
                raise Unavailable("重复状态记录")
            state = "D?"
        paths[path] = state
        if len(paths) > MAX_PATHS:
            raise Unavailable("路径数超限")
    return paths


class Repository:
    """One short-lived scan. Only immutable object lookups are cached."""
    def __init__(self, root):
        self.root = Path(root).resolve()
        self.until = time.monotonic() + 75
        self.git = shutil.which("git")
        if not self.git or not os.path.isabs(self.git):
            raise Unavailable("找不到 Git")
        self.env = dict(PATH=os.defpath, LC_ALL="C", GIT_CONFIG_NOSYSTEM="1",
                        GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT="0",
                        GIT_NO_LAZY_FETCH="1", GIT_ALLOW_PROTOCOL="", GIT_OPTIONAL_LOCKS="0",
                        GIT_NO_REPLACE_OBJECTS="1", GIT_LITERAL_PATHSPECS="1")
        self.common = Path(os.fsdecode(self.read("rev-parse", "--path-format=absolute",
                                                 "--git-common-dir").rstrip(b"\n")))
        self.shallow = self.read("rev-parse", "--is-shallow-repository").strip() != b"false"
        self.trees = {}
        self.blobs = {}
        self.calls = 0
        self.merge_supported = None
        self.is_ancestor = lru_cache(1024)(self._is_ancestor)
        self.fork = lru_cache(1024)(self._fork)
        self.delta = lru_cache(256)(self._delta)

    def invoke(self, *args, prefix=(), **options):
        self.calls = getattr(self, "calls", 0) + 1
        cmd = [self.git, "--no-optional-locks", "--no-pager", "-c", "core.fsmonitor=false",
               "-c", "core.hooksPath=/dev/null", "-c", "core.untrackedCache=false",
               "-c", "gc.auto=0", "-c", "submodule.recurse=false", *prefix, *args]
        return run(cmd, self.root, self.env, min(self.until, time.monotonic()+5), **options)

    def read(self, *args, **kwargs):
        code, out = self.invoke(*args, **kwargs)
        if code:
            raise Unavailable("Git 查询失败或对象缺失")
        return out

    def registration(self):
        return list(entries(self.read("worktree", "list", "--porcelain", "-z")))

    def base(self):
        for ref, label in (("refs/remotes/origin/main", "origin/main"), ("refs/heads/main", "本地 main")):
            code, value = self.invoke("rev-parse", "--verify", "--quiet", ref + "^{commit}")
            if code == 0 and SHA.fullmatch(os.fsdecode(value.strip())):
                return os.fsdecode(value.strip()), label
            if code != 1:
                raise Unavailable("主干引用异常")
        return "", "缺少主干基线"

    def origin(self):
        code, data = self.invoke("remote", "get-url", "--all", "origin")
        urls = data.splitlines()
        return code == 0 and len(urls) == 1 and urls[0].removesuffix(b".git") in (
            b"https://github.com/red060324/kirastream", b"git@github.com:red060324/kirastream")

    def identity(self, entry):
        """Verify linkage both ways. Never let a missing directory fall back to its parent."""
        root = entry.root
        try:
            if not root.is_dir() or root.resolve(strict=True) != root:
                raise Unavailable("登记目录不可达")
            if (root / ".git") == self.common and not self.common.is_symlink():
                return self.common
            link = regular_file(root, ".git", 8192) or b""
            if not link.startswith(b"gitdir: "):
                raise Unavailable("登记关系不符")
            admin = root / os.fsdecode(link[8:].rstrip(b"\n"))
            if (admin.parent != self.common / "worktrees" or admin.resolve(strict=True) != admin or
                    (regular_file(admin, "commondir", 8192) or b"").strip() != b"../.." or
                    (regular_file(admin, "gitdir", 8192) or b"").rstrip(b"\n") != os.fsencode(root / ".git")):
                raise Unavailable("工作区反向登记不符")
            return admin
        except (OSError, RuntimeError):
            raise Unavailable("工作区身份不可核实") from None

    def status(self, entry):
        admin = self.identity(entry)
        args = ("--git-dir=" + str(admin), "--work-tree=" + str(entry.root))
        if os.path.lexists(admin / "config.worktree") or os.path.lexists(admin / "index.lock"):
            raise Unavailable("工作区有独立配置或索引锁")
        try:
            if any(admin.glob("sharedindex.*")):
                raise Unavailable("分离索引可能刷新时间，仅读提交")
        except OSError:
            raise Unavailable("索引目录不可读") from None
        config = self.read("config", "--name-only", "--list", "-z", prefix=args)
        if re.search(rb"(?:^|\x00)filter\.[^\x00]+\.(?:clean|process)\x00", config, re.I):
            raise Unavailable("已隔离外部过滤器")
        raw = self.read("status", "--porcelain=v2", "-z", "--no-renames", "-uall",
                        "--ignore-submodules=all", prefix=args)
        return digest(raw), status_paths(raw)

    def _fork(self, left, right):
        if not left or not right or self.shallow:
            raise Unavailable("浅历史或基线缺失")
        code, data = self.invoke("merge-base", "--all", left, right)
        commits = data.splitlines()
        if code or len(commits) != 1:
            raise Unavailable("没有唯一共同祖先")
        return os.fsdecode(commits[0])

    def _is_ancestor(self, first, second):
        if not first or not second or self.shallow:
            return None
        code, _ = self.invoke("merge-base", "--is-ancestor", first, second)
        return code == 0 if code in (0, 1) else None

    def _delta(self, old, new):
        if old == new:
            return frozenset()
        raw = self.read("diff", "--no-ext-diff", "--no-textconv", "--no-renames",
                        "--ignore-submodules=all", "--name-only", "-z", old, new, "--")
        paths = frozenset(os.fsdecode(x) for x in raw.split(b"\0") if x)
        if len(paths) > MAX_PATHS:
            raise Unavailable("提交路径数超限")
        return paths

    def tree(self, sha):
        if not sha:
            raise Unavailable("提交未知")
        if sha not in self.trees:
            raw = self.read("ls-tree", "-rz", "--full-tree", sha)
            files = {}
            for line in raw.split(b"\0"):
                if line:
                    info, path = line.split(b"\t", 1)
                    mode, _, obj = info.split(b" ")
                    files[os.fsdecode(path)] = (mode, os.fsdecode(obj))
                    if len(files) > MAX_PATHS:
                        raise Unavailable("提交树超限")
            if len(self.trees) >= 24:
                del self.trees[next(iter(self.trees))]
            self.trees[sha] = files
        return self.trees[sha]

    def blob(self, obj):
        if not obj:
            return None
        mode, oid = obj
        if mode not in (b"100644", b"100755"):
            raise Unavailable("非常规对象")
        if oid not in self.blobs:
            raw = self.read("cat-file", "blob", oid, limit=MAX_TEXT)
            if b"\0" in raw:
                raise Unavailable("非文本对象")
            if len(self.blobs) >= 256 or sum(map(len, self.blobs.values())) + len(raw) > 16*1024*1024:
                self.blobs.clear()
            self.blobs[oid] = raw
        return self.blobs[oid]

    def text(self, sha, path):
        return self.blob(self.tree(sha).get(path))

    def merge_text(self, left, bottom, right):
        if not all((left, bottom, right)):
            return "未试合，新增或删除"
        for obj in (left, bottom, right):
            raw = self.blob(obj)
            try:
                raw.decode("utf-8")
            except UnicodeError:
                return "未试合，非 UTF-8"
        if self.merge_supported is None:
            _, help_output = self.invoke("merge-file", "-h", help_text=True)
            self.merge_supported = b"object-id" in help_output
        if not self.merge_supported:
            return "未试合，Git 不支持对象模式"
        code, _ = self.invoke("merge-file", "--object-id", "--stdout",
                              left[1], bottom[1], right[1], discard=True)
        if code == 0:
            return "文本干净"
        if 1 <= code <= 127:
            return f"文本冲突 {code} 处"
        return "未试合，Git 文本检查失败"
