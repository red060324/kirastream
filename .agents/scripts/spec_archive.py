"""Local archive transaction. The durable journal is private to this worktree."""
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile

from spec_format import CHANGE, safe

RECEIPT = ".spec-receipt.json"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encoded(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=False).encode()


def materials(folder):
    files = {}
    for node in sorted(safe(folder).rglob("*")):
        safe(node)
        if node.is_dir():
            continue
        if not node.is_file():
            raise ValueError(f"{node} 仅接受普通文件")
        if node != folder/RECEIPT:
            files[str(node.relative_to(folder))] = sha(node.read_bytes())
    return sha(encoded(files))


def fingerprint(folder, changes):
    return sha(encoded([folder.name,materials(folder),{
        str(p):[sha(old.encode()),sha(new.encode())] for p,(old,new) in changes.items()}]))


def replace(path, data):
    safe(path)
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        tmp = Path(f.name)
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    try:
        if path.exists():
            tmp.chmod(path.stat().st_mode & 0o777)
        os.replace(tmp,path)
    finally:
        tmp.unlink(missing_ok=True)


@contextmanager
def lock(gitdir):
    with safe(gitdir/"spec-archive.lock").open("a") as f:
        try:
            fcntl.flock(f,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError("归档锁占用，等待另一个进程结束") from None
        yield


def same_archive(dest, expected):
    receipt = safe(dest/RECEIPT)
    if not receipt.is_file():
        return False
    stored = json.loads(receipt.read_text(encoding="utf-8"))
    return stored == {"name":dest.name,"files":materials(dest),"preview":expected} and bool(expected)


def recover(journal, name, expected):
    state = json.loads(safe(journal).read_text(encoding="utf-8"))
    if not CHANGE.fullmatch(name) or state["name"] != name or state["preview"] != expected:
        raise ValueError(f"请先按清单恢复原变更 {journal}")
    src, dest = Path("specs/changes")/name, Path("specs/archive")/name
    committed = safe(dest).is_dir() and not safe(src).exists() and same_archive(dest,expected)
    if not committed and (dest.exists() or not src.is_dir() or materials(src) != state["files"]):
        raise ValueError(f"变更目录已改动，保留现场 {src} {dest} {journal}")
    for file,(old,new) in state["paths"].items():
        if not re.fullmatch("specs/capabilities/[a-z][a-z0-9-]*/spec.md",file):
            raise ValueError(f"恢复路径非法 {file}")
        actual = safe(Path(file)).read_bytes()
        if actual != new.encode() and (committed or actual != old.encode()):
            raise ValueError(f"外部修改，停止恢复 {file}，请比对 {journal}")
    if not committed:
        receipt = safe(src/RECEIPT)
        if receipt.exists() and receipt.read_bytes()!=encoded({k:state[k] for k in ("name","files","preview")}):
            raise ValueError(f"保留被编辑的凭据 {receipt}")
        for file,(old,new) in state["paths"].items():
            if Path(file).read_bytes() == new.encode():
                replace(Path(file),old.encode())
        receipt.unlink(missing_ok=True)
        if state["created"] and dest.parent.is_dir() and not any(dest.parent.iterdir()):
            dest.parent.rmdir()
    journal.unlink()
    print("已核对完成归档" if committed else "已恢复原文，请重新预览")


def write(journal, folder, changes, expected):
    dest = safe(Path("specs/archive")/folder.name)
    receipt = safe(folder/RECEIPT)
    if dest.exists() or receipt.exists() or journal.exists() or fingerprint(folder,changes)!=expected:
        raise ValueError("材料已变化或目标已存在，重新预览")
    record = dict(name=folder.name,files=materials(folder),preview=expected)
    state = dict(record,paths={str(k):v for k,v in changes.items()},created=not dest.parent.exists())
    replace(journal,encoded(state))
    try:
        dest.parent.mkdir(exist_ok=True)
        for path,(old,new) in changes.items():
            if safe(path).read_bytes()!=old.encode():
                raise ValueError(f"写入前原文已变化 {path}")
            replace(path,new.encode())
        if materials(folder)!=record["files"] or dest.exists() or receipt.exists():
            raise ValueError("归档前目录已变化，停止写入")
        replace(receipt,encoded(record))
        folder.rename(dest)
    except Exception:
        recover(journal,folder.name,expected)
        raise
    journal.unlink()
    print(f"已归档 {dest}，请复核差异并随 PR 提交")
