"""Trusted pre-merge reader. No checkout, imports, filters or hooks from the candidate."""
from collections import defaultdict
from pathlib import Path

from spec_delta import ARCHIVE, check_migration, check_scenes, definition, render
from spec_files import read_file, regular_files
from spec_format import CHANGE, DESIGN, Change, metadata_text, research_fingerprint, safe
from spec_objects import blobs, commit, git_bytes, tree
from spec_receipt import RECEIPT, encoded, load_record, sha, validate_receipt
from spec_review import research, reviews
from spec_scope import Scope
from spec_rules import CAP, decode, object_files, parse_catalog, rule_path, validate_references, worktree_files


def archive_files(entries):
    return {p: obj for p, obj in entries.items() if p.startswith(str(ARCHIVE) + "/")}


def catalog(files):
    rules = parse_catalog(files)
    validate_references(rules)
    return rules


def declared(name, docs, before, after, new_files, root, head):
    """Recheck completion using only the bytes whose receipt was just validated."""
    texts = {p: decode(name + "/" + p, docs[p]) for p in (*DESIGN, "research.md", "review.md", "report.md") if p in docs}
    meta = metadata_text(texts.get("spec.md", ""), name)
    if meta.get("status") != "IMPLEMENTED":
        raise ValueError(f"{name} 归档声明不符")
    evidence = {p: sha(data) for p, data in docs.items() if p == "research.md" or p.startswith("evidence/")}
    item = Change(Path(name), meta.get("branch"), documents=texts, investigation=research_fingerprint(evidence))
    if item.errors:
        raise ValueError(f"{name} 归档验收未通过，{item.errors[0]}")
    scope = Scope(item.folder, item.errors, item.full, item.research, change=item)
    scope.delivery(item)
    if item.full or item.elevated:
        fields = research(item.folder, meta["branch"], item.errors, meta, root=root, head=head,
                          change=item, attachments=docs) if item.full else {}
        reviews(item.folder, fields, item.errors, item.digest, scope.digest, change=item)
        review = metadata_text(texts["review.md"], name)
        if review.get("digest") != item.digest or review.get("approval-digest") != item.digest:
            raise ValueError(f"{name} 缺少对应版本的批准记录")
    scenes = defaultdict(list)
    for ac, *scene in item.scenes.values():
        scenes[ac].append(scene)
    targets = {}
    for key, (op, text, ac, n) in item.rules.items():
        block, proposed = render(key, text, scenes[ac])
        targets[key] = (op, block)
        check_scenes(item, n, key, before.get(key), proposed if op != "REMOVED" else (), False)
        if op == "REMOVED":
            check_migration(item, key, text, n, new_files, after)
    if item.errors:
        raise ValueError(f"{name} 归档验收未通过，{item.errors[0]}")
    return meta, targets


def check_archive(name, docs, before, after, new_files, root):
    record = load_record(docs.get(RECEIPT, b"{}"))
    files = sha(encoded({key: sha(data) for key, data in docs.items() if key != RECEIPT}))
    expected = record.get("preview")
    if not isinstance(expected, str) or not record.get("bindings"):
        raise ValueError(f"{name} 缺少新版凭据，请刷新受信工具并重新预览")
    validate_receipt(record, name, files, expected)
    meta, targets = declared(name, docs, before, after, new_files, root, record["bindings"]["head"])
    if record["bindings"]["targets"] != sorted(targets) or record["bindings"]["base"] != meta.get("base"):
        raise ValueError(f"{name} 目标或基线与归档凭据不符")
    paths = set()
    for key, (op, block) in targets.items():
        prior, current = before.get(key), after.get(key)
        path = str(rule_path(key)) if op == "ADDED" else (prior.path if prior else "")
        if (bool(prior) == (op == "ADDED") or bool(current) == (op == "REMOVED")
                or (current and (current.path != path or current.block.replace("\r\n", "\n") != block))):
            raise ValueError(f"{name} {key} 规则位置、内容或场景与归档不符")
        paths.add(path)
    if paths != set(record["paths"]):
        raise ValueError(f"{name} 凭据与能力写集不符")
    return record


def changed_keys(old, new):
    return {key for key in old.keys() | new.keys() if definition(old.get(key)) != definition(new.get(key))}


def verify_baselines(root, revisions, before, snapshots):
    """Compare the archived targets at preview time, allowing unrelated branch advances."""
    if not revisions:
        return
    refs = sorted(revisions)
    result = git_bytes(root, "cat-file", "--batch-check=%(objectname) %(objecttype)",
                       data="".join(ref + "\n" for ref in refs).encode())
    if result != "".join(ref + " commit\n" for ref in refs).encode():
        raise ValueError("归档凭据基线不是可读取的 Git 提交，请补全历史或重新预览")
    # Group every archive by commit. Reuse the three trees already loaded
    # for the merge, and read each other preview snapshot at most once.
    for ref, targets in revisions.items():
        files = snapshots.get(ref)
        if files is None:
            files = object_files(root, tree(root, ref))
        prior = catalog(files)
        for key in sorted(targets):
            domain = str(CAP / key.partition(".")[0] / "spec.md")
            if domain not in files or definition(prior.get(key)) != definition(before.get(key)):
                raise ValueError(f"{key} 与归档基线 {ref} 的原位置或内容不符，请重新预览")


def verify_delta(old_files, new_files, updated, main=None, *, root=Path("."), snapshots=None):
    before, after = catalog(old_files), catalog(new_files)
    changed = changed_keys(before, after)
    declared_ids, paths = set(), defaultdict(list)
    revisions = defaultdict(set)
    for name, docs in updated.items():
        record = check_archive(name, docs, before, after, new_files, root)
        targets = set(record["bindings"]["targets"])
        for key in ("base", "head", "main"):
            revisions[record["bindings"][key]].update(targets)
        if declared_ids & targets:
            raise ValueError("多份档案同时改动 " + ", ".join(sorted(declared_ids & targets)))
        declared_ids.update(targets)
        for path, change in record["paths"].items():
            paths[path].append((change["old"] and change["old"]["sha256"],
                                change["new"] and change["new"]["sha256"]))
    verify_baselines(root, revisions, before, snapshots or {})
    if changed - declared_ids:
        raise ValueError("能力变更缺少可核实的新档案 " + ", ".join(sorted(changed - declared_ids)))
    for path, writes in paths.items():
        # Multiple independent changes can still touch different paragraphs of one legacy file.
        value = sha(old_files[path].encode()) if path in old_files else None
        while writes:
            matches = [pair for pair in writes if pair[0] == value]
            if len(matches) != 1:
                raise ValueError(f"{path} 写入链与原文不符，重新预览")
            writes.remove(matches[0])
            value = matches[0][1]
        if value != (sha(new_files[path].encode()) if path in new_files else None):
            raise ValueError(f"{path} 归档后的内容已变化")
    if main is not None:
        merged = dict(main)
        for key in declared_ids:
            if definition(before.get(key)) != definition(main.get(key)):
                raise ValueError(f"{key} 已与主干冲突，重新预览")
            if key in after:
                merged[key] = after[key]
            else:
                merged.pop(key, None)
        validate_references(merged)


def changed_archives(old, new):
    names = set()
    for path in old.keys() | new.keys():
        if old.get(path) != new.get(path):
            parts = path.split("/")
            if len(parts) < 4 or not CHANGE.fullmatch(parts[2]):
                raise ValueError(f"{path} 非法归档路径")
            names.add(parts[2])
    return sorted(names)


def verify_objects(base, head, root=Path(".")):
    """Inspect only immutable trees. A behind branch is safe for unrelated IDs."""
    commit(base)
    commit(head)
    forks = git_bytes(root, "merge-base", "--all", base, head).decode().splitlines()
    if len(forks) != 1:
        raise ValueError("缺少唯一共同基线")
    fork = forks[0]
    entries = {ref: tree(root, ref) for ref in dict.fromkeys((fork, head, base))}
    files = {ref: object_files(root, info) for ref, info in entries.items()}
    old, new = archive_files(entries[fork]), archive_files(entries[head])
    updated = {}
    for name in changed_archives(old, new):
        prefix = str(ARCHIVE / name) + "/"
        subset = {p: obj for p, obj in new.items() if p.startswith(prefix)}
        if any(p.startswith(f"specs/changes/{name}/") for p in entries[head]):
            raise ValueError(f"{name} 活动与归档目录同时存在")
        updated[name] = {p[len(prefix):]: data for p, data in blobs(root, subset).items()}
    verify_delta(files[fork], files[head], updated, catalog(files[base]), root=root, snapshots=files)


def verify_worktree(fork):
    """The local check includes untracked receipts and uses the very same rule verifier."""
    entries = tree(".", fork)
    old = blobs(".", archive_files(entries))
    current = {}
    if safe(ARCHIVE).is_dir():
        for path in regular_files(ARCHIVE):
            data = read_file(path)
            if not data:
                raise ValueError(f"{path} 读取时消失")
            current[str(path)] = data[0]
    updated = {}
    for name in changed_archives(old, current):
        prefix = str(ARCHIVE / name) + "/"
        docs = {p[len(prefix):]: data for p, data in current.items() if p.startswith(prefix)}
        # Historical notes can appear beside active drafts. They grant no rule ownership.
        if (RECEIPT not in docs and prefix + RECEIPT not in old and "spec.md" in docs and
                not metadata_text(decode(prefix + "spec.md", docs["spec.md"]), name).get("format")):
            continue
        updated[name] = docs
    original = object_files(".", entries)
    verify_delta(original, worktree_files("."), updated, snapshots={fork: original})
