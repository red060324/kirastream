"""Evidence for path/section overlaps and directed workspace references."""
from collections import defaultdict
from dataclasses import dataclass
from itertools import combinations
from pathlib import PurePosixPath
import re

from spec_flow import sections
import spec_archive
from workspace_git import Unavailable, digest, display_path, safe_name
from workspace_tasks import CAPABILITY, PLATFORMS


DEPENDENCIES = {
    "desktop-macos": ("desktop-shared",), "desktop-windows": ("desktop-shared",),
    "app": ("core-anime", "core-music"),
    "shared-ios": ("core-common", "core-anime", "core-music"),
    "desktop-shared": ("core-common", "core-anime", "core-music"),
    "core-music": ("core-common",), "core-anime": ("core-common",),
}
MODULE = re.compile(r"apps/android/([a-z-]+)/")
MAX_LINKS = 300


@dataclass(frozen=True)
class Link:
    key: str
    left: str
    right: str
    summary: str
    details: str
    risk: bool = True

    def render(self, detailed):
        return f"[{self.key}] {self.summary}" + ("\n    " + self.details if detailed else "")


def relation(a, b, ref, title, details, *, directed=False, risk=True):
    right, label, sha = (b.key, b.label, b.head) if b else ("main", "主干", a.base)
    endpoints = [a.key, right] if directed else sorted([a.key, right])
    key = digest((endpoints, directed, ref))[:10]
    arrow = "→" if directed else "↔"
    return Link(key, a.key, right, f"{a.label} {arrow} {label} · {title}",
                f"{a.head[:9] or '?'} {arrow} {sha[:9] or '?'} · {details}", risk)


def frozen_rule(repo, work, path):
    if path not in work.local:
        return repo.text(work.head, path)
    if path not in work.rule_files:
        raise Unavailable("快照不完整")
    return work.rule_files[path]


def rule_blocks(path, raw):
    if raw is None:
        return {}
    text = raw.decode("utf-8")
    if hasattr(spec_archive, "tree_lock"):
        from spec_rules import parse_rule_file
        return {k: r.block for k, r in parse_rule_file(path, text).items()}
    if "/rules/" in path:
        raise Unavailable("当前工具尚未支持独立规则")
    return sections(text, CAPABILITY.fullmatch(path)[1])[1]


def capability_path(path):
    parts = path.casefold().split("/")
    return parts[0] == "specs" and (len(parts) == 1 or parts[1] == "capabilities")


def verify_catalog(repo, work, sha, local):
    """Check for an unchanged duplicate, including a traditional spec.md definition."""
    tracked = repo.tree(sha)
    paths = set(tracked).union(work.local if local else ())
    paths = sorted(p for p in paths if capability_path(p) and p != "specs/capabilities/README.md")
    for path in paths:
        if not CAPABILITY.fullmatch(path) or (path in tracked and tracked[path][0] != b"100644"):
            raise Unavailable("规则路径或模式异常 " + display_path(path))
    if not hasattr(spec_archive, "tree_lock"):
        if any("/rules/" in p for p in paths):
            raise Unavailable("当前工具尚未支持独立规则")
        return
    from spec_rules import parse_catalog, validate_references
    files, size = {}, 0
    for path in paths:
        raw = frozen_rule(repo, work, path) if local else repo.text(sha, path)
        if raw is not None:
            size += len(raw)
            if size > 8 * 1024 * 1024 or len(files) >= 2048:
                raise Unavailable("能力目录超限")
            files[path] = raw.decode("utf-8")
    validate_references(parse_catalog(files))


def rules(repo, work, main=False):
    changes = defaultdict(dict)
    paths = work.upstream if main else work.paths
    if not work.status_id or not any(map(capability_path, paths)):
        return changes
    try:
        if work.fork:
            verify_catalog(repo, work, work.fork, False)
            verify_catalog(repo, work, work.base if main else work.head, not main)
    except (ValueError, Unavailable) as exc:
        reason = str(exc) if isinstance(exc, Unavailable) else "规则解析受限，重复、非法规则或引用缺失"
        work.limited("能力目录受限 " + reason)
        return changes
    for path in sorted(paths):
        match = CAPABILITY.fullmatch(path)
        if not match:
            continue
        try:
            if not work.fork:
                raise Unavailable("规则起点未知")
            old_data = repo.text(work.fork, path)
            new_data = repo.text(work.base, path) if main else frozen_rule(repo, work, path)
            old, new = (rule_blocks(path, data) for data in (old_data, new_data))
            if len(old) + len(new) > 2048:
                raise Unavailable("规则数量超限")
            for key in sorted(old.keys() | new.keys()):
                if old.get(key) != new.get(key) and safe_name(key):
                    changes[path][key] = new.get(key)
            changes[path]  # Also retain a verified empty set.
        except (ValueError, Unavailable) as exc:
            reason = str(exc) if isinstance(exc, Unavailable) else "规则格式异常"
            work.limited("规则解析受限 " + display_path(path) + " " + reason)
    return changes


def rule_index(work, actual, main=False):
    index = defaultdict(list)
    # A failed snapshot can leave immutable HEAD facts for display, never live rule evidence.
    if not work.status_id:
        return index
    for path, changed in actual.items():
        for key, value in changed.items():
            index[key].append((display_path(path), value, False))
    if not main:
        for task in work.tasks:
            for key, (n, op, value) in task.intent.items():
                index[key].append((f"{task.folder}/spec.md:{n}", (op, value), True))
    return index


def overlap(repo, a, b, path, left_rules, right_rules):
    right = b.head if b else a.base
    local = path in a.local or (b and path in b.local)
    predicate, risk = "仅路径，未试合", True
    try:
        if not a.status_id or (b and not b.status_id):
            predicate = "本地状态未知，未试合"
        elif local:
            predicate = "本地覆盖，未试合"
        elif CAPABILITY.fullmatch(path) and (path not in left_rules or path not in right_rules):
            predicate = "规则不可解析，未试合"
        else:
            left_obj, right_obj = repo.tree(a.head).get(path), repo.tree(right).get(path)
            if left_obj == right_obj:
                predicate, risk = "共同内容", False
            elif CAPABILITY.fullmatch(path):
                bottom = repo.fork(a.head, right) if b else a.fork
                origin = repo.tree(bottom).get(path)
                if b and any(not w.fork or repo.tree(w.fork).get(path) != origin for w in (a, b)):
                    predicate = "起点不同，未试合"
                else:
                    predicate = repo.merge_text(left_obj, origin, right_obj)
                    risk = predicate != "文本干净"
    except Unavailable as exc:
        predicate = "未试合，" + str(exc)
    caption = ""
    if CAPABILITY.fullmatch(path):
        if path in left_rules and path in right_rules:
            x, y = left_rules[path], right_rules[path]
            caption = f" · 规则 {len(x)}/{len(y)}，交集 {len(x.keys() & y.keys())}"
        else:
            caption = " · 规则未知"
    return relation(a, b, ("path", path), display_path(path) + " · " + predicate + caption,
                    "分侧起点 " + (a.fork[:9] or "?") + "/" + ((b or a).fork[:9] or "?") +
                    "，核对双方增量和语义，文本结果仅限该文件", risk=risk)


def same_rule(a, b, key, first, second):
    left, first_value, draft_l = first
    right, second_value, draft_r = second
    shared = draft_l == draft_r and first_value == second_value
    state = ("拟改" if draft_l else "能力") + "/" + ("拟改" if draft_r else "能力")
    compare = "同值" if shared else ("拟改与实际需核实" if draft_l != draft_r else "不同改写")
    return relation(a, b, ("rule", key, left, right), f"规则 {key} · {state} · {compare}",
                    f"{left} ↔ {right}，核实规则归属与变更内容", risk=not shared)


def evidence(repo, consumer, provider, path):
    """Ancestry and content are independent. Neither establishes semantic compatibility."""
    head = provider.head if provider else consumer.base
    if not head or not consumer.head:
        return "版本待核实"
    if provider and path in provider.local:
        return "提供方有本地改动，内容待核实"
    left = repo.tree(consumer.head).get(path)
    right = repo.tree(head).get(path)
    prefix = "删除" if not right else "变更"
    included = repo.is_ancestor(head, consumer.head)
    result = {True: "提交已纳入", False: "提交未纳入", None: "提交关系未知"}[included]
    if path in consumer.local or not consumer.status_id or (provider and not provider.status_id):
        content = "本地覆盖或状态不全，内容待核实"
    elif left == right:
        content = "内容一致" if right else "双方均已删除"
    else:
        content = "内容不同"
    return f"{prefix} · {result} · {content}"


def file_refs(repo, work, sources):
    active = [t for t in work.tasks if t.active and t.refs]
    if not active:
        return
    files = repo.tree(work.head)
    names = defaultdict(list)
    for path in files:
        if MODULE.match(path):
            names[PurePosixPath(path).name].append(path)
    for task in active:
        for num, ref in task.refs:
            choices = ([ref] if ref in files and MODULE.match(ref) else []) if "/" in ref else names[ref]
            if len(choices) != 1:
                if choices:
                    work.limited("引用重名 " + task.folder + f":{num}")
                continue
            path = choices[0]
            if files[path][0] not in (b"100644", b"100755"):
                work.limited("引用目标非常规")
                continue
            for provider in sources(path):
                note = evidence(repo, work, provider, path)
                location = task.folder + "/spec.md:" + str(num)
                yield relation(work, provider, ("ref", location, path), f"引用 {display_path(path)} · {note}",
                               location + "，消费任务核实引用是否仍有效或需迁移，可能是历史说明",
                               directed=True)


def applicable(path, consumer):
    if not re.search(r"\.(?:kt|kts|java|pro|properties)$", path):
        return False
    if "/src/" not in path:
        return True
    layer = path.split("/src/", 1)[1].split("/", 1)[0]
    if "test" in layer.lower():
        return False
    if layer.startswith(("native", "ios", "apple")):
        return consumer == "shared-ios"
    if layer.startswith("jvmCommon"):
        return consumer != "shared-ios"
    if layer.startswith("android"):
        return consumer == "app"
    if layer.startswith("desktop"):
        return consumer == "desktop-shared"
    return True


def declaration(repo, work, module, target):
    path = f"apps/android/{module}/build.gradle.kts"
    terms = re.compile(r'^\s*(?:implementation|api)\(project\(":' + re.escape(target) + r'"\)\)\s*$')
    if not work.base or not work.status_id or path in work.local:
        return "声明待核实"
    # A change to the surrounding DSL can make an identical line conditional.
    if repo.tree(work.base).get(path) != repo.tree(work.head).get(path):
        return "声明待核实"
    text = (repo.text(work.head, path) or b"").decode("utf-8")
    lines = [i for i, s in enumerate(text.splitlines(), 1) if terms.fullmatch(s)]
    if len(lines) != 1 or "/*" in text or '"""' in text:
        return "声明待核实"
    return f"直接声明 {path}:{lines[0]}"


def module_links(repo, work, modules):
    owners = set()
    for path in work.paths:
        m = MODULE.match(path)
        if m:
            owners.add(m[1])
        if path.startswith("apps/ios/"):
            owners.add("shared-ios")
    for owner in sorted(owners):
        for target in DEPENDENCIES.get(owner, ()):
            providers = modules.get(target, {})
            if not providers:
                continue
            info = declaration(repo, work, owner, target)
            for provider, paths in providers.values():
                if provider is work:
                    continue
                reasons = defaultdict(list)
                for path in sorted(paths):
                    if applicable(path, owner):
                        reasons[evidence(repo, work, provider, path)].append(path)
                for condition, items in sorted(reasons.items()):
                    name = PLATFORMS.get("apps/android/" + owner, owner)
                    title = f"{name} 使用 {target} · {len(items)} 项 · {condition}"
                    if info == "声明待核实":
                        title = title.replace(" 使用 ", " 可能使用 ") + " · " + info
                    sample = "、".join(display_path(p) for p in items[:3])
                    if len(items) > 3:
                        sample += f" 等 {len(items)} 项"
                    yield relation(work, provider, ("module", owner, target, items), title,
                                   f"{info} · {sample}，由 {name} 核实实际使用与兼容性", directed=True)


def links(repo, workers):
    paths, edits, by_rule = defaultdict(list), {}, defaultdict(list)
    by_module = defaultdict(dict)
    active = [w for w in workers if not w.stale and w.paths]

    def add_module(index, source, path):
        m = MODULE.match(path)
        if m:
            index[m[1]].setdefault(source.key if source else "main", (source, set()))[1].add(path)

    for w in active:
        for path in sorted(w.paths):
            paths[path].append(w)
            add_module(by_module, w, path)
        edits[w.key] = rules(repo, w)
        for key, group in rule_index(w, edits[w.key]).items():
            by_rule[key].extend((w, item) for item in group)

    for path, group in paths.items():
        for a, b in combinations(group, 2):
            yield overlap(repo, a, b, path, edits[a.key], edits[b.key])
    for key, group in sorted(by_rule.items()):
        for (a, first), (b, second) in combinations(group, 2):
            if a is not b:
                yield same_rule(a, b, key, first, second)

    for w in active:
        def sources(path):
            for other in paths.get(path, []):
                if other is not w:
                    yield other
            if path in w.upstream:
                yield None

        if w.fork:
            incoming = rules(repo, w, main=True)
            for p in sorted(w.paths & w.upstream):
                yield overlap(repo, w, None, p, edits[w.key], incoming)
            for key, group in rule_index(w, incoming, main=True).items():
                for a, item in by_rule.get(key, ()):
                    if a is w:
                        for other in group:
                            yield same_rule(a, None, key, item, other)
        try:
            yield from file_refs(repo, w, sources)
            all_modules = defaultdict(dict, {k: dict(v) for k, v in by_module.items()})
            for path in w.upstream:
                add_module(all_modules, None, path)
            yield from module_links(repo, w, all_modules)
        except (Unavailable, UnicodeError):
            w.limited("依赖证据不足")


def analyze(repo, workers, problems):
    result = []
    for link in links(repo, workers):
        if len(result) >= MAX_LINKS:
            problems.append("关联数量超限，部分未覆盖")
            break
        result.append(link)
    return sorted(result, key=lambda e: (not e.risk, "文本冲突" not in e.summary,
                                         "引用 " not in e.summary, e.summary, e.key))
