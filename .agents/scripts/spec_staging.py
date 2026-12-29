"""Private, same-filesystem preparation for the archive transaction."""
import ctypes
import os
from pathlib import Path
import stat
import sys

from spec_files import directory, identity, info_at, read_at, read_file
from spec_receipt import encoded, receipt


def rename_exclusive(src, name, dst, target):
    """Publish exactly once. A check followed by plain rename can overwrite a new arrival."""
    if sys.platform == "darwin":
        symbol, flag = "renameatx_np", 4  # RENAME_EXCL
    elif sys.platform.startswith("linux"):
        symbol, flag = "renameat2", 1  # RENAME_NOREPLACE
    else:
        raise ValueError("当前平台不支持无覆盖原子移动，停止归档")
    native = getattr(ctypes.CDLL(None, use_errno=True), symbol, None)
    if native is None:
        raise ValueError("缺少无覆盖原子移动，停止归档")
    native.argtypes = (ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint)
    native.restype = ctypes.c_int
    if native(src, os.fsencode(name), dst, os.fsencode(target), flag) != 0:
        err = ctypes.get_errno()
        raise OSError(err, os.strerror(err), target)


def slot(admin, preview, tag):
    return admin / f".spec-archive-{preview}-{tag}"


def prepare_file(path, data, mode):
    """Only an exact prefix in this preview's reserved Git slot can resume a short write."""
    with directory(path.parent) as parent:
        existing = read_at(parent, path.name)
        if existing is None:
            flags = os.O_CREAT | os.O_EXCL
            written = 0
        else:
            if existing[1] not in (0o600, mode) or not data.startswith(existing[0]):
                raise ValueError(f"暂存文件内容或模式变化，保留现场 {path}")
            if existing[:2] == (data, mode):
                if info_at(parent, path.name).st_uid != os.geteuid():
                    raise ValueError(f"暂存文件所有者异常 {path}")
                os.fsync(parent)
                return list(existing[2])
            flags = os.O_APPEND
            written = len(existing[0])
        fd = os.open(path.name, flags | os.O_WRONLY | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=parent)
        with os.fdopen(fd, "ab") as stream:
            info = os.fstat(fd)
            if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_uid != os.geteuid()
                    or (existing and identity(info) != existing[2]) or info.st_size != written):
                raise ValueError(f"暂存文件身份变化，保留现场 {path}")
            stream.write(data[written:])
            stream.flush()
            os.fchmod(fd, mode)
            os.fsync(fd)
        if read_at(parent, path.name) != (data, mode, identity(info)):
            raise ValueError(f"暂存文件发生变化，保留现场 {path}")
        os.fsync(parent)
        return list(identity(info))


def publish_file(source, path, data, mode, expected, old):
    with directory(source.parent) as src, directory(path.parent) as dst:
        if (read_at(src, source.name) != (data, mode, tuple(expected))
                or read_at(dst, path.name) != old):
            raise ValueError(f"暂存文件或目标发生变化，停止写入 {path}")
        if old is None:
            rename_exclusive(src, source.name, dst, path.name)
        else:
            os.replace(source.name, path.name, src_dir_fd=src, dst_dir_fd=dst)
        os.fsync(dst)
        os.fsync(src)


def missing_parents(state):
    absent = sorted(p for p, original in state["parents"].items() if original is None)
    for i, name in enumerate(absent):
        yield f"dir-{i}", Path(name)


def items(state):
    for i, name in enumerate(sorted(state["paths"])):
        for side in ("old", "new"):
            value = state["paths"][name][side]
            if value:
                yield f"{side}-{i}", value["text"].encode(), value["mode"]
    yield "proof", encoded(receipt(state)), 0o600


def prepare(admin, state):
    """Preallocate both directions. No final name is visible until the durable journal owns it."""
    with directory(admin) as fd:
        device = os.fstat(fd).st_dev
    for name, original in state["parents"].items():
        with directory(Path(name) if original else Path(name).parent) as fd:
            if os.fstat(fd).st_dev != device:
                raise ValueError(f"归档暂存和目标须在同一文件系统 {name}")
    if state["source"][0] != device:
        raise ValueError("归档材料与管理目录不在同一文件系统")
    journal = slot(admin, state["preview"], "journal")
    # Reserve the private namespace first. Never adopt a pre-existing directory
    # or a file (even an empty one) just because its name matches a planned slot.
    if read_file(journal) is None:
        with directory(admin) as fd:
            prefix = slot(admin, state["preview"], "").name
            if any(name.startswith(prefix) for name in os.listdir(fd)):
                raise ValueError("发现未登记的暂存内容，保留现场")
        prepare_file(journal, b"{", 0o600)
    for tag, path in missing_parents(state):
        temp = slot(admin, state["preview"], tag)
        with directory(admin) as fd:
            if info_at(fd, temp.name) is None:
                os.mkdir(temp.name, mode=0o700, dir_fd=fd)
            with directory(temp) as child:
                info = os.fstat(child)
                if os.listdir(child) or info.st_uid != os.geteuid() or stat.S_IMODE(info.st_mode) != 0o700:
                    raise ValueError(f"暂存目录异常，保留现场 {temp}")
                state["created"][str(path)] = list(identity(info))
            os.fsync(fd)
    state["staged"] = {tag: prepare_file(slot(admin, state["preview"], tag), data, mode)
                       for tag, data, mode in items(state)}
    for i, key in enumerate(sorted(state["paths"])):
        if state["paths"][key]["old"]:
            current = read_file(Path(key))
            old = state["paths"][key]["old"]
            if not current or current[:2] != (old["text"].encode(), old["mode"]):
                raise ValueError(f"原文件已变化 {key}")
            state["staged"][f"original-{i}"] = list(current[2])
    data = encoded(state)
    return ((journal, data, prepare_file(journal, data, 0o600)),
            (slot(admin, state["preview"], "proof"), encoded(receipt(state)), state["staged"]["proof"]))


def check_private(admin, state, *, clean=False):
    """Only touch individually journalled, matching slots. Partial cleanup is restartable."""
    expected = state["staged"]
    names = {tag for tag, _, _ in items(state)}
    names.update(f"original-{i}" for i, key in enumerate(sorted(state["paths"])) if state["paths"][key]["old"])
    if (not isinstance(expected, dict) or set(expected) != names
            or any(not isinstance(pair, list) or len(pair) != 2 or
                   not all(type(n) is int and n >= 0 for n in pair) for pair in expected.values())
            or set(state["created"]) != {str(path) for _, path in missing_parents(state)}):
        raise ValueError("暂存身份清单不完整，保留现场")
    with directory(admin) as fd:
        for tag, data, mode in items(state):
            temp = slot(admin, state["preview"], tag)
            found = read_at(fd, temp.name)
            if found is None:
                continue
            if found != (data, mode, tuple(expected[tag])):
                raise ValueError(f"暂存文件发生变化，保留现场 {temp}")
            if clean:
                os.unlink(temp.name, dir_fd=fd)
        for tag, path in missing_parents(state):
            temp = slot(admin, state["preview"], tag)
            if info_at(fd, temp.name) is None:
                continue
            with directory(temp) as child:
                if (list(identity(os.fstat(child))) != state["created"][str(path)] or os.listdir(child)
                        or os.path.lexists(path)):
                    raise ValueError(f"暂存目录发生变化，保留现场 {temp}")
            if clean:
                os.rmdir(temp.name, dir_fd=fd)
        if clean:
            os.fsync(fd)
