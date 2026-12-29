"""Read immutable local Git objects without checkout, external helpers or fetching."""
import os
import re
import subprocess


def commit(value):
    if not re.fullmatch(r"[a-f0-9]{40}", value):
        raise ValueError("需要完整 Git 提交号")
    return value


def git_bytes(root, *args, data=None):
    env = dict(PATH=os.environ["PATH"], LC_ALL="C", GIT_CONFIG_NOSYSTEM="1",
               GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT="0", GIT_NO_LAZY_FETCH="1",
               GIT_ALLOW_PROTOCOL="", GIT_OPTIONAL_LOCKS="0", GIT_NO_REPLACE_OBJECTS="1",
               GIT_LITERAL_PATHSPECS="1")
    command = ["git", "--no-optional-locks", "--no-pager", "-c", "core.fsmonitor=false",
               "-c", "core.hooksPath=/dev/null", "-c", "gc.auto=0", *args]
    result = subprocess.run(command, cwd=root, env=env, input=data, capture_output=True, timeout=10)
    if result.returncode:
        raise ValueError(f"无法读取 Git 对象或共同历史 {args[0]}，请补全历史")
    return result.stdout


def tree(root, ref):
    roots = git_bytes(root, "ls-tree", "--name-only", "-z", "--full-tree", commit(ref))
    if any(os.fsdecode(p).casefold() == "specs" and p != b"specs" for p in roots.split(b"\0")):
        raise ValueError("Spec 根目录大小写冲突")
    data = git_bytes(root, "ls-tree", "-rzl", "--full-tree", ref, "--", "specs")
    entries = {}
    for row in data.split(b"\0"):
        if not row:
            continue
        info, name = row.split(b"\t", 1)
        mode, kind, obj, size = info.split()
        name = os.fsdecode(name)
        parts = name.split("/")
        if len(parts) == 1 or parts[1].casefold() in ("capabilities", "archive", "changes"):
            if len(parts) < 3 or parts[1] != parts[1].casefold() or mode not in (b"100644", b"100755"):
                raise ValueError(f"{name} 非法路径、模式或链接")
            entries[name] = (obj, int(size), mode)
    return entries


def blobs(root, entries):
    """Read a catalog or one change in one bounded batch, retaining exact newlines."""
    if not entries:
        return {}
    if len(entries) > 10000 or sum(size for _, size, _ in entries.values()) > 64 * 1024**2:
        raise ValueError("规则或归档材料超限，请人工核对")
    data = git_bytes(root, "cat-file", "--batch", data=b"".join(obj + b"\n" for obj, _, _ in entries.values()))
    cursor = 0
    result = {}
    for name, (obj, size, _) in entries.items():
        header = obj + b" blob " + str(size).encode() + b"\n"
        if not data.startswith(header, cursor):
            raise ValueError(f"{name} 对象缺失或类型异常")
        cursor += len(header)
        result[name] = data[cursor:cursor + size]
        cursor += size
        if data[cursor:cursor + 1] != b"\n":
            raise ValueError(f"{name} 对象读取不完整")
        cursor += 1
    if cursor != len(data):
        raise ValueError("Git 对象数量不符")
    return result
