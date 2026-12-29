"""Per-worktree evidence, separate from project-wide records on the main baseline."""
from contextlib import contextmanager
from dataclasses import dataclass, field
import os
import re

import spec_archive
from spec_format import AC, CHANGE, GATE, GATES, RESULT, RULE, rows, visible
from workspace_git import Entry, MAX_TEXT, SHA, Unavailable, digest, display_path, regular_file, safe_name


CANDIDATE = re.compile(r"(specs/(?:changes/|archive/)?([a-z0-9][a-z0-9-]{0,95}))/")
SOURCE = re.compile(r"`((?:apps/android/[A-Za-z0-9._/-]+/)?[A-Za-z0-9_]+\.(?:kt|kts|swift|java))`")
CAPABILITY = re.compile(r"specs/capabilities/([a-z][a-z0-9-]*)/(?:spec\.md|rules/[a-z][a-z0-9-]*\.md)")
PLATFORMS = {
    "apps/android/app": "Android", "apps/android/desktop-windows": "Windows",
    "apps/android/desktop-macos": "macOS", "apps/android/desktop-shared": "桌面共享",
    "apps/android/shared-ios": "iOS", "apps/ios": "iOS", "apps/web": "Web",
    "apps/admin": "Admin", "services/api": "API", "packages/shared-types": "TS 共享",
    "apps/android/core-common": "KMP", "apps/android/core-anime": "KMP",
    "apps/android/core-music": "KMP", ".agents": "工程", ".github": "工程",
}
MAX_TASKS = 60
MAX_MARKS = 128
TITLE_TARGET = re.compile(r"^#\s+(?:KiraStream\s+)?(管理后台|Android|iOS|macOS|Windows|Admin|Web|API|KMP)(?![\w-])",
                          re.ASCII)
MATERIALS = {"spec.md", "research.md", "report.md", "test-plan.md"}


@contextmanager
def material_snapshot(repo, entry):
    """Use only the trusted tool's reader. Never import code from the inspected worktree."""
    admin = repo.identity(entry)
    if hasattr(spec_archive, "tree_lock"):
        try:
            with spec_archive.tree_lock(entry.root, gitdir=admin):
                yield
        except (ValueError, OSError):
            raise Unavailable("能力归档未结或共享锁不可用") from None
    else:
        # Older checkouts cannot interpret split rules. Refuse unfinished archives
        # and coordinate with newer writers through the same read-only directory.
        try:
            import fcntl
            fd = os.open(admin, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
                if os.path.lexists(admin / "spec-archive.pending"):
                    raise Unavailable("能力归档未结或共享锁不可用")
                yield
                if (not os.path.samestat(os.fstat(fd), os.stat(admin, follow_symlinks=False))
                        or os.path.lexists(admin / "spec-archive.pending")):
                    raise Unavailable("能力目录或归档状态变化")
            finally:
                os.close(fd)
        except (OSError, ImportError):
            raise Unavailable("能力归档未结或共享锁不可用") from None


def local_material(root, path):
    if CAPABILITY.fullmatch(path) and hasattr(spec_archive, "tree_lock"):
        from spec_rules import read_rule_file
        try:
            return read_rule_file(root, path, limit=MAX_TEXT)
        except (ValueError, OSError):
            raise Unavailable("能力文件模式或读取异常 " + display_path(path)) from None
    return regular_file(root, path)


def platform_names(paths):
    return sorted({label for path in paths for prefix, label in PLATFORMS.items()
                   if path.startswith(prefix + "/") and not path.endswith(".md")})


@dataclass
class Task:
    folder: str
    stage: str
    source: str
    version: str
    owner: str
    findings: list = field(default_factory=list)
    intent: dict = field(default_factory=dict)
    refs: list = field(default_factory=list)
    issue: str = ""
    target: str = ""
    indexed: bool = False
    matched: list = field(default_factory=list)

    @property
    def active(self):
        return not self.indexed and not self.folder.startswith("specs/archive/") and self.stage != "SUPERSEDED"

    @property
    def stamp(self):
        return (self.folder, self.owner, self.version)

    def summary(self):
        findings = "，".join(self.findings)
        signal = " · 报告记 BLOCKED " + findings if findings else ""
        issue = " · 待核实 " + self.issue if self.issue else ""
        match = " · 同版 " + "、".join(self.matched) if self.matched else ""
        return f"{self.folder} {self.stage}（{self.source} {self.version[:8]}）{signal}{issue}{match}"


@dataclass
class Work:
    entry: Entry
    base: str
    fork: str = ""
    changes: frozenset = frozenset()
    upstream: frozenset = frozenset()
    local: dict = field(default_factory=dict)
    status_id: str = ""
    counts: tuple = ()
    materials: dict = field(default_factory=dict)
    rule_files: dict = field(default_factory=dict)
    tasks: list = field(default_factory=list)
    gaps: list = field(default_factory=list)
    stale: bool = False
    remote: dict = field(default_factory=dict)

    @property
    def head(self):
        return self.entry.head

    @property
    def key(self):
        return self.entry.key

    @property
    def label(self):
        return self.entry.label

    @property
    def paths(self):
        return self.changes.union(self.local)

    @property
    def conflicts(self):
        return [p for p, s in self.local.items() if s == "UU"]

    def limited(self, why):
        if why not in self.gaps:
            self.gaps.append(why)

    def read(self, repo, path):
        if path not in self.local:
            return repo.text(self.head, path)
        if self.local[path] == "UU":
            raise Unavailable("材料有未解决的索引冲突")
        content = local_material(self.entry.root, path)
        version = digest(content) if content is not None else "missing"
        if self.materials.setdefault(path, version) != version:
            raise Unavailable("本地材料变化")
        return content

    def verify(self, repo):
        if not self.status_id:
            return
        try:
            with material_snapshot(repo, self.entry):
                state, _ = repo.status(self.entry)
                if (self.status_id != state or
                        any((digest(data) if (data := local_material(self.entry.root, p)) is not None else "missing") != v
                            for p, v in self.materials.items())):
                    self.invalidate("路径、索引或材料变化")
        except Unavailable as exc:
            self.invalidate(str(exc))

    def invalidate(self, reason):
        self.stale = True
        self.limited("本轮失效，" + reason + "，请重查")


def metadata(data):
    fields = {}
    for num, line in visible(data):
        if num > 20:
            break
        k, _, v = line.partition(":")
        k = k.strip("- *").lower()
        if k in ("spec id", "status", "branch", "tier"):
            if k in fields:
                raise Unavailable("标题字段重复")
            fields[k] = v.strip(" *`")
    return fields


def parse_intent(task, text):
    def error(*_):
        task.issue = "验收表异常"
    lines = list(visible(text))
    for header in (AC, AC.rsplit("|", 1)[0]):
        for num, fields in rows(lines, header, error):
            key = fields[2]
            if not RULE.fullmatch(key) or not safe_name(key) or key in task.intent:
                task.issue = "规则编号不明确"
                continue
            if len(task.intent) >= MAX_MARKS:
                task.issue = "规则条目超限"
                return
            task.intent[key] = (num, fields[1], fields[3])
    for n, line in lines:
        for match in SOURCE.finditer(line):
            path = match[1]
            if all(safe_name(p) for p in path.split("/")):
                task.refs.append((n, path))
                if len(task.refs) >= MAX_MARKS:
                    task.issue = "引用数量超限"
                    return


def parse_report(task, raw, lite):
    def error(*_):
        task.issue = "结果表异常"
    lines = list(visible(raw))
    if lite:
        start = next((n for n, line in lines if line == "## 实测结果"), None)
        if start is None:
            return
        lines = [(n, line) for n, line in lines if n > start]
    for header in (RESULT, GATE):
        for n, record in rows(lines, header, error):
            key = record[0]
            if record[-1] != "BLOCKED":
                continue
            if ((header == RESULT and re.fullmatch(r"V-[1-9]\d{0,5}(?:\.[a-z]{1,6})?", key))
                    or (header == GATE and key in GATES)):
                if len(task.findings) >= MAX_MARKS:
                    task.issue = "报告条目超限"
                    return
                task.findings.append(f"{key}@{n}")


def read_task(repo, work, folder, key, baseline, *, indexed=False):
    used = {}
    layers = set()

    def read(name):
        path = folder + "/" + name
        if indexed:
            index = work.local.staged
            data = repo.blob(index[path]) if path in index else repo.text(work.head, path)
        else:
            data = work.read(repo, path)
        if path in work.local:
            layers.add(work.local[path])
        if data is not None:
            used[path] = digest(data)
            if b"\0" in data:
                raise Unavailable("材料非文本")
            return data.decode("utf-8")
        return None

    archived = folder.startswith("specs/archive/")
    modern = folder.startswith("specs/changes/") or archived
    text = read("spec.md")
    if text is None and modern and not archived:
        research = read("research.md")
        if research:
            text, stage = research, "RESEARCH"
        else:
            return None
    elif text is None:
        return None
    else:
        stage = metadata(text).get("status", "")
        if stage not in ("DRAFT", "APPROVED", "IMPLEMENTED", "SUPERSEDED"):
            stage = "未知" if modern else "旧格式"
    fields = metadata(text)
    if baseline and stage == "SUPERSEDED":
        return None
    source = "主干" if baseline else "提交"
    if indexed:
        source = "索引·另有工作区改动"
    elif not baseline and not work.status_id:
        source = "提交·本地未知"
    if archived:
        source += "·归档"
    elif not modern:
        source += "·旧目录"
    task = Task(folder, stage, source, "", fields.get("branch", ""))
    if stage == "未知" or fields.get("spec id", key) != key:
        task.issue = "阶段或标识异常"
    if not baseline and task.owner and task.owner != work.entry.branch:
        task.issue = "声明分支不同"
    task.indexed = indexed
    heading = next((s for _, s in visible(text) if s.startswith("# ")), "")
    target = TITLE_TARGET.match(heading)
    if target:
        task.target = "Admin" if target[1] == "管理后台" else target[1]
    if task.active and stage != "RESEARCH":
        parse_intent(task, text)
    try:
        body = read("report.md")
        if body is not None:
            parse_report(task, body, False)
        elif fields.get("tier", "").lower() == "lite":
            parse_report(task, read("test-plan.md") or "", True)
    except (Unavailable, UnicodeError):
        task.issue = "报告不可读"
    if layers and not indexed:
        source = "索引·工作区" if all(s[1] == "." for s in layers) else "工作区"
        task.source = task.source.replace("提交", source, 1)
    task.version = digest(sorted(used.items()))
    return task


def collect_tasks(repo, work, paths, *, baseline=False):
    folders = set()
    for path in paths:
        if baseline and not path.startswith("specs/changes/"):
            continue
        m = CANDIDATE.match(path)
        if (m and m[2] not in ("changes", "archive", "capabilities") and
                CHANGE.fullmatch(m[2]) and safe_name(m[2])):
            folders.add(m.groups())
    if len(folders) > MAX_TASKS:
        work.limited("任务数量超限，部分未覆盖")
    split = {p.rsplit("/", 1)[0] for p, state in work.local.items()
             if state[0] not in (".", "?", "U") and state[1] != "." and p.rsplit("/", 1)[-1] in MATERIALS}
    for folder, key in sorted(folders)[:MAX_TASKS]:
        try:
            task = read_task(repo, work, folder, key, baseline)
            if task:
                work.tasks.append(task)
            elif not baseline and not any(p.startswith("specs/archive/" + key + "/") for p in paths):
                work.limited("任务材料删除或缺失")
            if folder in split:
                other = read_task(repo, work, folder, key, baseline, indexed=True)
                if other and (not task or task.version != other.version):
                    work.tasks.append(other)
                    work.limited("索引与工作区材料不同，引用按工作区核对")
        except (Unavailable, UnicodeError):
            work.limited("材料不可读 " + folder)
    for t in work.tasks:
        if any(t.folder != other.folder and t.folder.split("/")[-1] == other.folder.split("/")[-1]
               for other in work.tasks):
            t.issue = "同 ID 目录并存"
        if t.issue:
            work.limited(t.issue)


def main_tasks(repo, base):
    main = Work(Entry(repo.root, base, "main", ()), base)
    try:
        collect_tasks(repo, main, repo.tree(base), baseline=True)
    except Unavailable as exc:
        main.limited(str(exc))
    return main


def collect(repo, entry, base, main):
    work = Work(entry, base)
    flags = set(entry.flags) & {"prunable", "bare", "locked"}
    if flags:
        work.limited("仅登记信息 " + "/".join(sorted(flags)))
        return work
    if not entry.head or not SHA.fullmatch(entry.head):
        work.limited("缺少 HEAD")
    else:
        try:
            fork = repo.fork(base, entry.head)
            counts = repo.read("rev-list", "--left-right", "--count", base + "..." + entry.head)
            work.counts = tuple(map(int, counts.split()))
            work.changes = repo.delta(fork, entry.head)
            work.upstream = repo.delta(fork, base)
            work.fork = fork
        except Unavailable as exc:
            work.limited(str(exc))
    try:
        with material_snapshot(repo, entry):
            work.status_id, work.local = repo.status(entry)
            collect_tasks(repo, work, work.paths)
            # The remote recheck and cross-tree comparison must not hold a
            # writer up. Freeze the few mutable capability blobs under this lock.
            size = 0
            for path in sorted(work.local):
                if not CAPABILITY.fullmatch(path):
                    continue
                try:
                    raw = work.read(repo, path)
                    size += len(raw or b"")
                    if size > 4 * 1024 * 1024 or len(work.rule_files) >= 128:
                        work.limited("能力快照超限，部分未覆盖")
                        break
                    work.rule_files[path] = raw
                except Unavailable:
                    work.limited("能力快照受限 " + display_path(path))
    except Unavailable as exc:
        if work.status_id:
            work.invalidate(str(exc))
            return work
        work.limited(str(exc))
        collect_tasks(repo, work, work.changes)
    stamps = {t.stamp for t in main.tasks}
    work.tasks = [t for t in work.tasks if t.indexed or t.stamp not in stamps]
    return work
