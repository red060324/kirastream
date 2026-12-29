"""One cooperative lock per registered worktree. Readers create no files."""
from contextlib import contextmanager
from contextvars import ContextVar
import os
from pathlib import Path
import stat

try:
    import fcntl
except ImportError:  # A read without exclusion could mix two different generations.
    fcntl = None

from spec_files import directory, identity, info_at, read_file

PENDING = "spec-archive.pending"
_HELD = ContextVar("spec_tree_lock", default=None)


def registration(root, expected):
    marker = root / ".git"
    if marker.is_dir() and not marker.is_symlink():
        admin = marker
    else:
        link = read_file(marker, limit=8192)
        if not link or not link[0].startswith(b"gitdir: "):
            raise ValueError("工作树缺 Git 登记，拒绝读取")
        admin = root / os.fsdecode(link[0][8:].rstrip(b"\n"))
        if (expected and admin != expected) or admin.parent.name != "worktrees":
            raise ValueError("工作树 Git 目录不符")
        reverse = read_file(admin / "gitdir", limit=8192)
        common = read_file(admin / "commondir", limit=8192)
        if (not reverse or reverse[0].rstrip(b"\n") != os.fsencode(marker)
                or not common or common[0].rstrip(b"\n") != b"../.."):
            raise ValueError("工作树反向登记不符")
    if expected and admin != expected:
        raise ValueError("工作树 Git 目录不符")
    return admin


def acquire(fd, exclusive):
    if fcntl is None or not hasattr(fcntl, "flock"):
        raise ValueError("系统不支持目录锁，请在支持 flock 的工作树重试")
    try:
        mode = fcntl.LOCK_EX if exclusive else fcntl.LOCK_SH
        fcntl.flock(fd, mode | fcntl.LOCK_NB)
    except BlockingIOError:
        raise ValueError("归档锁占用，等待另一个进程结束后重试") from None
    except OSError as exc:
        raise ValueError(f"无法保证互斥，目录锁不可用 {exc}") from exc


@contextmanager
def lock(gitdir, *, exclusive=True):
    """Writers keep the original lock. Readers can also detect a draining old writer."""
    with directory(gitdir) as admin:
        name = "spec-archive.lock"
        info = info_at(admin, name)
        if info is None and not exclusive:
            yield
            if info_at(admin, name) is not None:
                raise ValueError("旧版归档锁发生变化，刷新后重试")
            return
        if info and (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1):
            raise ValueError("归档锁路径异常")
        flags = (os.O_RDWR | os.O_CREAT) if exclusive else os.O_RDONLY
        fd = os.open(name, flags | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=admin)
        try:
            acquire(fd, exclusive)

            def verify():
                current = info_at(admin, name)
                if not current or identity(os.fstat(fd)) != identity(current) or current.st_nlink != 1:
                    raise ValueError("归档锁身份变化，请重新核对")

            verify()
            yield
            verify()
        finally:
            os.close(fd)


@contextmanager
def tree_lock(root, *, exclusive=False, gitdir=None):
    """Cover discovery, evidence, pending journal and the final identity check."""
    if fcntl is None or not hasattr(os, "O_DIRECTORY") or not hasattr(os, "O_NOFOLLOW"):
        raise ValueError("系统不支持目录锁，请改用支持 POSIX 目录互斥的环境")
    root = Path(root).absolute()
    admin = registration(root, Path(gitdir).absolute() if gitdir else None)
    held = _HELD.get()
    if held and held[0] == os.getpid():
        if held[1] != admin or (exclusive and not held[2]):
            raise ValueError("禁止同时持有多树锁或升级共享锁")
        if not exclusive and os.path.lexists(admin / PENDING):
            raise ValueError("归档未完成，请先恢复")
        yield admin
        return

    with directory(admin) as fd:
        acquire(fd, exclusive)

        def check(allow_recovery=False):
            with directory(registration(root, admin)) as other:
                if identity(os.fstat(other)) != identity(os.fstat(fd)):
                    raise ValueError("工作树 Git 目录已被替换，请重试")
            if not allow_recovery and info_at(fd, PENDING) is not None:
                raise ValueError(f"上次归档中断，先按清单原参数恢复 {admin / PENDING}")

        check(exclusive)
        token = _HELD.set((os.getpid(), admin, exclusive))
        try:
            with lock(admin, exclusive=exclusive):
                yield admin
                check()
        finally:
            _HELD.reset(token)
