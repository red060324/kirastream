"""One capability parser for Git objects, working files and proposal previews."""
from dataclasses import dataclass, field, replace
import os
from pathlib import Path
import re
import stat

from spec_files import directory, info_at, read_file
from spec_format import RULE
from spec_objects import blobs, tree

CAP = Path("specs/capabilities")
DOMAIN = re.compile(r"[a-z][a-z0-9-]*")
CAPABILITY = re.compile(r"specs/capabilities/([a-z][a-z0-9-]*)/(?:spec\.md|rules/([a-z][a-z0-9-]*)\.md)")
REFERENCE = re.compile(r"(?<![A-Za-z0-9_.-])(" + RULE.pattern + r")(?![A-Za-z0-9_-]|\.[A-Za-z0-9_-])")


@dataclass(frozen=True)
class Rule:
    key: str
    path: str
    line: int
    block: str
    scenes: tuple
    references: tuple
    # Offsets are for a surgical splice. Moving a neighboring paragraph is not a new definition.
    start: int = field(compare=False)
    end: int = field(compare=False)


def rule_path(key):
    if not RULE.fullmatch(key):
        raise ValueError(f"非法能力 ID {key}")
    domain, name = key.split(".")
    return CAP / domain / "rules" / (name + ".md")


def parse_rule_file(path, text):
    """Parse a single *present* file. Absence must be represented by its caller."""
    path = str(path)
    match = CAPABILITY.fullmatch(path)
    if not match or not isinstance(text, str) or "\x00" in text or text.startswith("\ufeff"):
        raise ValueError(f"{path} 非法能力路径或非 UTF-8 正文")
    domain, slug = match.groups()
    if not text.strip():
        raise ValueError(f"{path} 能力文件为空")
    marks = list(re.finditer(r"(?m)^[ \t]*###.*$", text))
    if slug and (len(marks) != 1 or text[:marks[0].start()].strip()):
        raise ValueError(f"{path} 独立规则须且仅有一个三级标题")
    rules = {}
    for index, heading in enumerate(marks):
        line = text.count("\n", 0, heading.start()) + 1
        key = heading[0].rstrip("\r").removeprefix("### ")
        if (not RULE.fullmatch(key) or key.partition(".")[0] != domain
                or (slug and key != f"{domain}.{slug}")):
            raise ValueError(f"{path}:{line} 能力标题、域或文件名不符 {key}")
        if key in rules:
            raise ValueError(f"{path}:{line} 重复能力 {key}，首次定义于 {path}:{rules[key].line}")
        stop = marks[index + 1].start() if index + 1 < len(marks) else len(text)
        block = text[heading.start():stop].rstrip("\r\n")
        body = block.partition("\n")[2]
        if not any(s.strip() and not s.startswith("- ") for s in body.splitlines()):
            raise ValueError(f"{path}:{line} {key} 缺少正文")
        scenes = tuple(s[2:] for s in body.splitlines() if s.startswith("- "))
        for scene in scenes:
            cells = re.split(r"(?<!\\)\|", scene)
            if len(cells) != 4 or cells[0].strip() not in ("正常", "边界", "失败", "保留") or not all(x.strip() for x in cells):
                raise ValueError(f"{path}:{line} {key} 场景格式不符")
        refs = tuple(sorted(set(REFERENCE.findall(body))))
        rules[key] = Rule(key, path, line, block, scenes, refs, heading.start(), heading.start() + len(block))
    return rules


def sections(text, domain):
    """Compatibility for earlier tooling that only consumes domain spec.md."""
    if not text:
        return "", {}
    parsed = parse_rule_file(CAP / domain / "spec.md", text)
    start = next(iter(parsed.values())).start if parsed else len(text)
    return text[:start], {key: rule.block for key, rule in parsed.items()}


def parse_catalog(files):
    paths = {str(p): value for p, value in files.items()}
    domains = {p.split("/")[2] for p in paths if CAPABILITY.fullmatch(p) and p.endswith("/spec.md")
               and len(p.split("/")) == 4}
    rules = {}
    for path, text in sorted(paths.items()):
        if path == str(CAP / "README.md"):
            continue
        for key, rule in parse_rule_file(path, text).items():
            if key.partition(".")[0] not in domains:
                raise ValueError(f"{path} 无已登记域入口 spec.md")
            if key in rules:
                prev = rules[key]
                raise ValueError(f"{key} 重复定义 {prev.path}:{prev.line} 和 {path}:{rule.line}")
            # Restrict bare IDs to registered domains so e.g. build.gradle is not a reference.
            refs = tuple(ref for ref in rule.references if ref.partition(".")[0] in domains
                         or "[[" + ref + "]]" in rule.block)
            rules[key] = replace(rule, references=refs)
    return dict(sorted(rules.items()))


def validate_references(rules):
    for rule in rules.values():
        for ref in rule.references:
            if ref not in rules:
                raise ValueError(f"{rule.path}:{rule.line} {rule.key} 引用 {ref} 无目标，请逐项迁移")


def decode(path, data):
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValueError(f"{path} 非 UTF-8 编码") from exc


def read_rule_file(root, path, *, limit=None):
    """Read one registered path safely. Missing is distinct from an empty file."""
    if not CAPABILITY.fullmatch(str(path)):
        raise ValueError(f"{path} 非法能力文件路径")
    entry = read_file(Path(root) / path, limit=limit)
    if entry is None:
        return None
    if entry[1] & 0o7111 or not entry[1] & 0o444:
        raise ValueError(f"{path} 能力文件模式非法")
    return entry[0]


def worktree_files(root):
    """Do not guess which files are safe. Validate the whole registered namespace."""
    files = {}

    def visit(relative):
        with directory(root / relative) as fd:
            for name in sorted(os.listdir(fd)):
                path = relative / name
                info = os.stat(name, dir_fd=fd, follow_symlinks=False)
                if stat.S_ISDIR(info.st_mode):
                    if (relative == CAP and DOMAIN.fullmatch(name)) or (relative.parent == CAP and name == "rules"):
                        visit(path)
                        continue
                elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
                    if path == CAP / "README.md":
                        continue
                    if CAPABILITY.fullmatch(str(path)):
                        data = read_rule_file(root, path)
                        if data is None:
                            raise ValueError(f"{path} 读取时消失")
                        files[str(path)] = decode(path, data)
                        continue
                raise ValueError(f"{path} 能力路径、链接或文件模式非法")
            if relative.parent == CAP and str(relative / "spec.md") not in files:
                raise ValueError(f"{relative} 缺少已登记域入口 spec.md")

    root = Path(root)
    with directory(root) as fd:
        if info_at(fd, "specs") is None:
            return files
    with directory(root / "specs") as fd:
        if info_at(fd, "capabilities") is None:
            return files
    visit(CAP)
    return files


def object_files(root, entries):
    caps = {}
    for path, entry in entries.items():
        if not path.startswith(str(CAP) + "/") or path == str(CAP / "README.md"):
            continue
        if not CAPABILITY.fullmatch(path) or entry[2] != b"100644":
            raise ValueError(f"{path} 能力路径或文件模式非法")
        caps[path] = entry
    return {path: decode(path, data) for path, data in blobs(root, caps).items()}


def worktree_catalog(root):
    from spec_lock import tree_lock
    with tree_lock(root):
        files = worktree_files(root)
        rules = parse_catalog(files)
        validate_references(rules)
        if worktree_files(root) != files:
            raise ValueError("能力材料已变化，请重试")
        return rules


def git_catalog(root, ref):
    catalog = parse_catalog(object_files(root, tree(root, ref)))
    validate_references(catalog)
    return catalog
