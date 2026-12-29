"""Local no-follow I/O shared by the capability reader and archive transaction."""
from contextlib import contextmanager
import os
import stat


def identity(info):
    return info.st_dev, info.st_ino


@contextmanager
def directory(path):
    """Pin every component before traversing it, including on case-insensitive disks."""
    if ".." in path.parts:
        raise ValueError(f"非法目录 {path}")
    path = path.absolute()
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open("/", flags)
    try:
        exact = False
        for part in path.parts[1:]:
            exact = exact or part == "specs"
            if exact and part not in os.listdir(fd):
                # A differently cased existing name is not the registered path.
                info_at(fd, part)
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def info_at(fd, name):
    try:
        value = os.stat(name, dir_fd=fd, follow_symlinks=False)
    except FileNotFoundError:
        return None
    if name not in os.listdir(fd):
        raise ValueError(f"路径大小写或拼写不符 {name}")
    return value


def read_at(fd, name, *, limit=None):
    expected = info_at(fd, name)
    if expected is None:
        return None
    if not stat.S_ISREG(expected.st_mode) or expected.st_nlink != 1:
        raise ValueError(f"{name} 仅接受普通文件，拒绝链接")
    with os.fdopen(os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd), "rb") as source:
        initial = os.fstat(source.fileno())
        if identity(initial) != identity(expected) or not stat.S_ISREG(initial.st_mode):
            raise ValueError(f"读取时身份变化 {name}")
        data = source.read() if limit is None else source.read(limit + 1)
        if limit is not None and len(data) > limit:
            raise ValueError(f"{name} 读取超限")
        final = os.fstat(source.fileno())
    if (initial.st_ctime_ns != final.st_ctime_ns or len(data) != initial.st_size
            or identity(os.stat(name, dir_fd=fd, follow_symlinks=False)) != identity(initial)):
        raise ValueError(f"读取时内容变化 {name}")
    return data, stat.S_IMODE(initial.st_mode), identity(initial)


def read_file(path, *, limit=None):
    try:
        with directory(path.parent) as fd:
            return read_at(fd, path.name, limit=limit)
    except FileNotFoundError:
        # A disappearing parent is revalidated before any write.
        return None
    except (ValueError, OSError) as exc:
        raise ValueError(f"{path} 读取失败 {exc}") from exc


def regular_files(root):
    """Enumerate recursively without glob's silent skipping of unreadable directories."""
    with directory(root) as fd:
        for name in sorted(os.listdir(fd)):
            path = root / name
            info = os.stat(name, dir_fd=fd, follow_symlinks=False)
            if stat.S_ISDIR(info.st_mode):
                yield from regular_files(path)
            elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                yield path
            else:
                raise ValueError(f"{path} 仅接受普通文件和目录，拒绝链接")
