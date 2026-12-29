"""Project a single approved change onto exact positions in a validated catalog."""
from collections import defaultdict
from pathlib import Path
import re

from spec_format import AC, CHANGE, content, metadata, rows, safe, visible
from spec_objects import git_bytes, tree
from spec_rules import CAP, CAPABILITY, REFERENCE, object_files, parse_catalog, rule_path, validate_references, worktree_files

CHANGES = Path("specs/changes")
ARCHIVE = Path("specs/archive")


class Delta(dict):
    def __init__(self, base, head, main, targets):
        super().__init__()
        self.bindings = dict(base=base, head=head, main=main, targets=sorted(targets))


def change_dirs():
    if safe(CHANGES).exists():
        for p in sorted(CHANGES.iterdir()):
            if safe(p).is_dir():
                if not CHANGE.fullmatch(p.name):
                    raise ValueError(f"非法变更 ID {p}")
                yield p


def competing(item):
    for other in change_dirs():
        if other == item.folder:
            continue
        path = other / "spec.md"
        if metadata(path).get("status") == "SUPERSEDED":
            continue

        def bad(n, msg):
            item.issue(str(path), n, msg)

        for header in (AC, AC.rsplit("|", 1)[0]):
            for n, row in rows(visible(content(path)), header, bad):
                key = row[2]
                if key in item.rules:
                    bad(n, f"{item.folder.name} 与 {other.name} 冲突 {key}，合并需求或撤销一方")


def stage_entries():
    entries = {}
    for row in git_bytes(".", "ls-files", "--stage", "-z", "--", str(CAP)).split(b"\0"):
        if row:
            info, path = row.split(b"\t", 1)
            mode, obj, stage = info.split()
            entries[path.decode()] = (obj, mode) if stage == b"0" else None
    return entries


def staged_catalog(staged, head_entries, head_files):
    """Read changed blobs only. A new ID can be staged in either layout."""
    files, changed = {}, {}
    for path, entry in staged.items():
        if path == str(CAP / "README.md"):
            continue
        if not entry:
            raise ValueError(f"{path} 仍有未解决的索引冲突")
        info = head_entries.get(path)
        if info and entry == (info[0], info[2]):
            files[path] = head_files[path]
        else:
            changed[path] = entry
    if changed:
        objects = b"".join(obj + b"\n" for obj, _ in changed.values())
        sizes = git_bytes(".", "cat-file", "--batch-check=%(objectname) %(objecttype) %(objectsize)",
                          data=objects).splitlines()
        if len(sizes) != len(changed):
            raise ValueError("索引对象数量不符")
        entries = {}
        for (path, (obj, mode)), line in zip(changed.items(), sizes):
            fields = line.split()
            if len(fields) != 3 or fields[:2] != [obj, b"blob"]:
                raise ValueError(f"{path} 索引对象缺失或类型异常")
            entries[path] = (obj, int(fields[2]), mode)
        files.update(object_files(".", entries))
    rules = parse_catalog(files)
    validate_references(rules)
    return rules


def definition(rule):
    return (rule.path, rule.block) if rule else None


def render(key, text, scenes):
    formatted = [" | ".join(cell.replace("|", r"\|") for cell in s) for s in scenes]
    return f"### {key}\n{text}\n" + "\n".join("- " + s for s in formatted), formatted


def check_scenes(item, n, key, prior, proposed, display):
    for i, scene in enumerate(prior.scenes if prior else (), 1):
        if scene in proposed:
            if display:
                print("保留", scene)
            continue
        prefix = f"处置 {key}#{i} "
        reasons = [line[len(prefix):] for _, line in item.files["spec.md"] if line.startswith(prefix)]
        match = re.fullmatch(r"(退役|S-[1-9]\d*) (.+)", reasons[0]) if len(reasons) == 1 else None
        if not match or (match[1] != "退役" and match[1] not in item.scenes):
            item.issue("spec.md", n, f"{scene} 未保留，补充 {prefix}替代场景编号或退役及理由")
        elif display:
            print(prefix + reasons[0])


def check_migration(item, key, text, n, files, final):
    for ref in REFERENCE.findall(text):
        domain = str(CAP / ref.partition(".")[0] / "spec.md")
        if (domain in files or "[[" + ref + "]]" in text) and ref not in final:
            item.issue("spec.md", n, f"{key} 迁移指向不存在的 {ref}")


def project(item, head, main, display):
    base = item.meta["base"]
    competing(item)
    files = worktree_files(".")
    current = parse_catalog(files)
    validate_references(current)
    catalogs, revisions = {}, {}
    for ref in dict.fromkeys((base, head, main)):
        entries = tree(".", ref)
        committed = object_files(".", entries)
        rules = parse_catalog(committed)
        validate_references(rules)
        catalogs[ref] = rules
        revisions[ref] = (entries, committed)

    staged = stage_entries()
    head_entries, head_files = revisions[head]
    try:
        indexed = staged_catalog(staged, head_entries, head_files)
    except ValueError as exc:
        item.issue("spec.md", 1, f"索引核对失败，{exc}")
        return {}
    edits = defaultdict(list)
    result = Delta(base, head, main, item.rules)
    for key, (op, text, ac, n) in item.rules.items():
        prior = current.get(key)
        path = prior.path if prior else str(rule_path(key))
        domain = str(CAP / key.partition(".")[0] / "spec.md")
        if domain not in files or domain not in staged or any(domain not in docs for _, docs in revisions.values()):
            item.issue("spec.md", n, f"{key} 所属域或索引未登记，先核对并提交 {domain}")
        if any(definition(prior) != definition(rules.get(key)) for rules in catalogs.values()):
            item.issue("spec.md", n, f"{key} 与 Base、HEAD 或主干冲突，核对原位置与内容")
        info = head_entries.get(path)
        if (definition(prior) != definition(indexed.get(key)) or
                files.get(path) != head_files.get(path) or
                (path in staged and (not info or staged[path] != (info[0], info[2]))) or
                (info and path not in staged)):
            item.issue(path, 1, f"{key} 目标或索引有改动，先核对、保存并提交")
        if bool(prior) == (op == "ADDED"):
            item.issue("spec.md", n, f"{key} 核对目标是否存在及操作 {op}")
            continue

        block, scenes = render(key, text, (s[1:] for s in item.scenes.values() if s[0] == ac))
        if display:
            print(f"{path} {ac} {op} {key}\n原文 {prior.block if prior else '无'}\n提案 {block}")
        check_scenes(item, n, key, prior, scenes if op != "REMOVED" else (), display)
        if not prior:
            result[Path(path)] = (None, block + "\n")
        elif not CAPABILITY.fullmatch(path)[2]:
            eol = "\r\n" if "\r\n" in prior.block else "\n"
            edits[path].append((prior.start, prior.end, "" if op == "REMOVED" else block.replace("\n", eol)))
        elif op == "REMOVED":
            result[Path(path)] = (files[path], None)
        else:
            edits[path].append((prior.start, prior.end, block))
    for path, replacements in edits.items():
        data = files[path]
        for start, end, replacement in sorted(replacements, reverse=True):
            data = data[:start] + replacement + data[end:]
        result[Path(path)] = (files[path], data)

    projected = dict(files)
    for path, (_, new) in result.items():
        if new is None:
            projected.pop(str(path))
        else:
            projected[str(path)] = new
    if not item.errors:
        try:
            final = parse_catalog(projected)
            validate_references(final)
            # Both main and the index may add a consumer of a removed rule.
            for other in (catalogs[main], indexed):
                merged = dict(other)
                for key in item.rules:
                    if key in final:
                        merged[key] = final[key]
                    else:
                        merged.pop(key, None)
                validate_references(merged)
            for key, (op, text, _, n) in item.rules.items():
                if op == "REMOVED":
                    check_migration(item, key, text, n, files, final)
        except ValueError as exc:
            item.issue("spec.md", 1, str(exc))
    if files != worktree_files(".") or staged != stage_entries():
        raise ValueError("能力文件或索引已变化，重新预览")
    result.before = files
    result.after = projected
    result.staged = staged
    return result
