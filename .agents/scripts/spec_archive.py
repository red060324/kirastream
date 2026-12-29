"""Worktree-local durable archive transaction. The directory move is the commit point."""
import os
from pathlib import Path
import re

import spec_staging as staging
from spec_files import directory, identity, info_at, read_at, read_file, regular_files
from spec_format import CHANGE, safe
from spec_rules import CAPABILITY, parse_catalog, validate_references, worktree_files
from spec_lock import lock, tree_lock
from spec_receipt import (RECEIPT, encoded, endpoint, load_record, operation, receipt, sha,
                          validate_paths, validate_receipt)

ARCHIVE = Path("specs/archive")
CHANGES = Path("specs/changes")
JOURNAL_VERSION = 3


def materials(folder):
    files = {}
    for node in regular_files(folder):
        if node != folder / RECEIPT:
            value = read_file(node)
            if not value:
                raise ValueError(f"材料消失 {node}")
            files[str(node.relative_to(folder))] = sha(value[0])
    return sha(encoded(files))


def directory_id(path):
    try:
        with directory(path) as fd:
            return list(identity(os.fstat(fd)))
    except FileNotFoundError:
        return None


def snapshot(path):
    value = read_file(path)
    if value is None:
        return None
    return endpoint(value[0].decode("utf-8"), value[1])


def prepare(folder, changes):
    if (folder.parent != CHANGES or not CHANGE.fullmatch(folder.name)
            or not all(CAPABILITY.fullmatch(str(path)) for path in changes)):
        raise ValueError("变更或能力目标非法")
    state = dict(format=JOURNAL_VERSION, name=folder.name, files=materials(folder),
                 bindings=getattr(changes, "bindings", None), paths={},
                 source=directory_id(folder), parents={}, created={})
    for path, (old, new) in sorted(changes.items()):
        before = snapshot(path)
        if old != (None if before is None else before["text"]):
            raise ValueError(f"写入前原文已变化 {path}")
        after = endpoint(new, before["mode"] if before else 0o644)
        state["paths"][str(path)] = dict(op=operation(before, after), old=before, new=after)
    validate_paths(state["paths"], journal=True)
    state["preview"] = receipt(state)["preview"]
    for parent in sorted({ARCHIVE, *(path.parent for path in changes)}):
        state["parents"][str(parent)] = directory_id(parent)
        if state["parents"][str(parent)] is None and parent != ARCHIVE and parent.name != "rules":
            raise ValueError(f"禁止创建未登记目录 {parent}")
    return state


def fingerprint(folder, changes):
    return prepare(folder, changes)["preview"]


def replace(path, prepared):
    """Both journal and proof arrive with a single no-replace rename."""
    source, data, expected = prepared
    staging.publish_file(source, path, data, 0o600, expected, None)


def remove(path, expected):
    with directory(path.parent) as fd:
        if read_at(fd, path.name) != expected:
            raise ValueError(f"外部修改，停止移除 {path}")
        os.unlink(path.name, dir_fd=fd)
        os.fsync(fd)


def install(path, before, after, *, staged, target_id=None):
    actual = read_file(path)
    if (endpoint(actual[0].decode("utf-8"), actual[1]) if actual else None) != before:
        raise ValueError(f"外部修改，停止写入 {path}")
    if target_id is not None and (not actual or list(actual[2]) != target_id):
        raise ValueError(f"目标身份已变化，保留现场 {path}")
    if after is None:
        remove(path, actual)
    else:
        data, mode = after["text"].encode(), after["mode"]
        source, expected = staged
        staging.publish_file(source, path, data, mode, expected, actual)


def same_archive(dest, expected, *, check_current=False):
    data = read_file(dest / RECEIPT)
    if not data or not expected:
        return False
    try:
        record = load_record(data[0])
        validate_receipt(record, dest.name, materials(dest), expected)
        if check_current and "paths" in record:
            from spec_rules import worktree_catalog
            worktree_catalog(Path.cwd())
            for path, change in record["paths"].items():
                value = snapshot(Path(path))
                if value:
                    del value["text"]
                if value != change["new"]:
                    return False
    except ValueError:
        return False
    return True


def check_dirs(state):
    parents = {str(ARCHIVE), *(str(Path(p).parent) for p in state["paths"])}
    if (not isinstance(state["parents"], dict) or not isinstance(state["created"], dict)
            or set(state["parents"]) != parents or not state["created"].keys() <= parents):
        raise ValueError("恢复目录清单非法")
    for name in parents:
        path = Path(name)
        original = state["parents"][name]
        if not original and path != ARCHIVE and path.name != "rules":
            raise ValueError(f"禁止创建未登记目录 {path}")
        if name in state["created"] and original:
            raise ValueError(f"禁止清理既有目录 {path}")
        expected = original or state["created"].get(name)
        actual = directory_id(path)
        # A prior recovery may already have removed an empty directory it created.
        if actual != expected and (actual or original):
            raise ValueError(f"归档目录身份变化 {path}，保留现场")
        if actual and not original:
            allowed = ({state["name"]} if path == ARCHIVE else
                       {Path(p).name for p in state["paths"] if Path(p).parent == path})
            with directory(path) as fd:
                if set(os.listdir(fd)) - allowed:
                    raise ValueError(f"新建目录出现未知内容 {path}，保留现场")


def create_parents(journal, state):
    for tag, path in staging.missing_parents(state):
        temp = staging.slot(journal.parent, state["preview"], tag)
        previous = read_file(journal)
        if not previous or previous[0] != encoded(state):
            raise ValueError("归档日志发生外改，停止写入")
        with directory(journal.parent) as src, directory(path.parent) as dst, directory(temp) as child:
            if list(identity(os.fstat(child))) != state["created"][str(path)] or os.listdir(child):
                raise ValueError(f"暂存目录身份或内容变化 {temp}")
            staging.rename_exclusive(src, temp.name, dst, path.name)
            os.fsync(dst)
            os.fsync(src)


def clean_parents(state):
    for name, created in reversed(list(state["created"].items())):
        path = Path(name)
        actual = directory_id(path)
        if not actual:
            continue
        if actual != created:
            raise ValueError(f"保留被替换的目录 {path}")
        with directory(path) as fd:
            if os.listdir(fd):
                raise ValueError(f"新建目录出现未知内容 {path}，保留现场")
        with directory(path.parent) as fd:
            if list(identity(info_at(fd, path.name))) != created:
                raise ValueError(f"保留被替换的目录 {path}")
            os.rmdir(path.name, dir_fd=fd)
            os.fsync(fd)


def legacy(record):
    """Validate every historical path before resolving even the first one."""
    if (set(record) != {"name", "files", "preview", "paths", "created"} or type(record["created"]) is not bool
            or not isinstance(record["paths"], dict) or not record["paths"]):
        raise ValueError("旧归档日志格式非法")
    hashes = {}
    for path, pair in record["paths"].items():
        if (not re.fullmatch(r"specs/capabilities/[a-z][a-z0-9-]*/spec\.md", path)
                or not isinstance(pair, list) or len(pair) != 2 or not all(isinstance(s, str) for s in pair)):
            raise ValueError(f"旧恢复路径或内容非法 {path}")
        hashes[path] = [sha(text.encode()) for text in pair]
    if sha(encoded([record["name"], record["files"], hashes])) != record["preview"]:
        raise ValueError("旧归档日志指纹不符")
    changes = {}
    for path, (old, new) in record["paths"].items():
        value = read_file(Path(path))
        if not value:
            raise ValueError(f"旧文件缺失 {path}")
        changes[path] = dict(old=endpoint(old, value[1]), new=endpoint(new, value[1]))
    return changes, {k: record[k] for k in ("name", "files", "preview")}


def verify_targets(paths, *, committed, staged=None):
    for i, file in enumerate(sorted(paths)):
        change = paths[file]
        current = read_file(Path(file))
        actual = endpoint(current[0].decode("utf-8"), current[1]) if current else None
        if actual != change["new"] and (committed or actual != change["old"]):
            raise ValueError(f"外部修改，停止恢复 {file}，请比对归档日志")
        if current and staged:
            allowed = []
            if actual == change["new"]:
                allowed.append(staged[f"new-{i}"])
            if actual == change["old"] and not committed:
                allowed.extend((staged[f"original-{i}"], staged[f"old-{i}"]))
            if list(current[2]) not in allowed:
                raise ValueError(f"能力文件已被替换，保留现场 {file}")


def rollback(journal, paths, staged, expected):
    # Verify all required backups before touching even one live file.
    steps = []
    for i, file in enumerate(sorted(paths)):
        path, change = Path(file), paths[file]
        old = change["old"]
        if snapshot(path) == old:
            continue
        source = None
        if old:
            tag = f"old-{i}"
            temp = staging.slot(journal.parent, expected, tag)
            if staged:
                if read_file(temp) is None:
                    raise ValueError(f"旧版副本缺失，保留现场 {path}")
                inode = staged[tag]
            else:
                # Legacy journals did not preallocate rollback files.
                inode = staging.prepare_file(temp, old["text"].encode(), old["mode"])
            source = (temp, inode)
        steps.append((path, change, source, staged.get(f"new-{i}") if staged else None))
    for path, change, source, target in reversed(steps):
        install(path, change["new"], change["old"], staged=source, target_id=target)


def recover(journal, name, expected):
    with tree_lock(Path.cwd(), exclusive=True, gitdir=journal.parent):
        return _recover(journal, name, expected)


def _recover(journal, name, expected):
    raw = read_file(journal)
    if not raw:
        raise ValueError("恢复日志缺失")
    state = load_record(raw[0])
    if (not CHANGE.fullmatch(name) or state.get("name") != name
            or state.get("preview") != expected or not re.fullmatch("[a-f0-9]{64}", expected)):
        raise ValueError(f"请先按清单恢复原变更 {journal}")
    src, dest = CHANGES / name, ARCHIVE / name
    fields = {"format", "name", "files", "preview", "bindings", "paths", "parents", "created", "source"}
    if "format" not in state:
        paths, record = legacy(state)
    elif ((state["format"] == 2 and set(state) == fields) or
          (state["format"] == JOURNAL_VERSION and set(state) == fields | {"staged"})):
        paths = state["paths"]
        validate_paths(paths, journal=True)
        record = receipt(state)
        validate_receipt(record, name, state["files"], expected)
        check_dirs(state)
        if "staged" in state:
            staging.check_private(journal.parent, state)
    else:
        raise ValueError(f"未知归档日志版本或结构，保留 {journal}")

    src_id, dest_id = directory_id(src), directory_id(dest)
    if bool(src_id) == bool(dest_id) or ("source" in state and state["source"] != (src_id or dest_id)):
        raise ValueError(f"变更目录已改动，保留现场 {src} {dest} {journal}")
    committed = bool(dest_id)
    current = dest if committed else src
    if materials(current) != state["files"]:
        raise ValueError(f"变更材料已改动，保留现场 {current} {journal}")
    proof = read_file(current / RECEIPT)
    if (committed and not proof) or (proof and proof[0] != encoded(record)):
        raise ValueError(f"归档凭据异常，保留现场 {current / RECEIPT}")
    staged = state.get("staged")
    if staged and proof and (proof[1] != 0o600 or list(proof[2]) != staged["proof"]):
        raise ValueError("归档凭据已被替换，保留现场")
    verify_targets(paths, committed=committed, staged=staged)
    if not committed:
        rollback(journal, paths, staged, expected)
        if proof:
            remove(current / RECEIPT, proof)
        if "format" in state:
            clean_parents(state)
        elif state["created"] and directory_id(ARCHIVE):
            # A v1 journal had no inode. Only the fixed, empty archive root qualifies.
            with directory(ARCHIVE) as fd:
                if not os.listdir(fd):
                    ARCHIVE.rmdir()
        for file, change in paths.items():
            if snapshot(Path(file)) != change["old"]:
                raise ValueError(f"恢复时发生外改，保留现场 {file}")
    if state.get("bindings"):
        validate_references(parse_catalog(worktree_files(".")))
    if staged:
        staging.check_private(journal.parent, state, clean=True)
    remove(journal, raw)
    print("已核对完成归档" if committed else "已恢复原文，请重新预览")


def commit_folder(folder, dest, source_id):
    with directory(folder.parent) as src, directory(dest.parent) as dst:
        if info_at(dst, dest.name) or list(identity(info_at(src, folder.name))) != source_id:
            raise ValueError("归档前目录已变化，停止写入")
        staging.rename_exclusive(src, folder.name, dst, dest.name)
        os.fsync(dst)
        os.fsync(src)


def write(journal, folder, changes, expected, *, recheck=None):
    with tree_lock(Path.cwd(), exclusive=True, gitdir=journal.parent):
        return _write(journal, folder, changes, expected, recheck)


def _write(journal, folder, changes, expected, recheck):
    dest = safe(ARCHIVE / folder.name)
    proof = folder / RECEIPT
    state = prepare(folder, changes)
    if (dest.exists() or read_file(proof) or read_file(journal) or state["preview"] != expected):
        raise ValueError("材料已变化或目标已存在，重新预览")
    if recheck:
        recheck(False)
    prepared, receipt_file = staging.prepare(journal.parent, state)
    replace(journal, prepared)
    try:
        create_parents(journal, state)
        check_dirs(state)
        for i, file in enumerate(sorted(state["paths"])):
            change = state["paths"][file]
            tag = f"new-{i}"
            source = (staging.slot(journal.parent, expected, tag), state["staged"].get(tag))
            install(Path(file), change["old"], change["new"], staged=source,
                    target_id=state["staged"].get(f"original-{i}"))
        verify_targets(state["paths"], committed=True, staged=state["staged"])
        if materials(folder) != state["files"] or dest.exists() or read_file(proof):
            raise ValueError("归档前目录已变化，停止写入")
        replace(proof, receipt_file)
        check_dirs(state)
        if recheck:
            recheck(True)
        commit_folder(folder, dest, state["source"])
    except Exception:
        recover(journal, folder.name, expected)
        raise
    # The normal and interrupted commit paths must check the same durable evidence.
    recover(journal, folder.name, expected)
    print(f"已归档 {dest}，请复核差异并随 PR 提交")
