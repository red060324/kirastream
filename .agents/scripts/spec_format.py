"""Format 2. Only declared tables and task lines carry machine-readable data."""
import hashlib
import json
import re

CHANGE = re.compile(r"[a-z0-9][a-z0-9-]{0,95}")
RULE = re.compile(r"[a-z][a-z0-9-]*\.[a-z][a-z0-9-]*")
AC = "AC|操作|能力 ID|行为全文|范围 ID"
SCENE = "场景 ID|AC|类型|前提|触发|预期"
TEST = "测试 ID|场景 ID|方法|输入|可观察断言|级别"
RESULT = "测试 ID|环境|输入|实际输出|证据|结果"
GATE = "门禁|证据|结果"
GATES = {"规格对齐", "合入任务", "需求追踪", "合规与资源", "验证执行"}
PLACEHOLDER = re.compile(r"\b(?:TODO|TBD|FIXME|XXX)\b|待填写|待补充|<[^<>\n]+占位[^<>]*>", re.I)


def safe(path):
    for part in (*reversed(path.parents), path):
        if part.is_symlink():
            raise ValueError(f"{part} 符号链接，改用仓库内真实路径")
    return path


def content(path):
    safe(path)
    return path.read_text(encoding="utf-8") if path.is_file() else ""


def visible(text):
    fence = ""
    comment = False
    for n, line in enumerate(text.splitlines(), 1):
        raw = line.strip()
        if fence:
            if re.fullmatch(fence[0] + "{%d,}" % len(fence), raw):
                fence = ""
            continue
        start = re.match(r"`{3,}|~{3,}", raw)
        if start and not comment:
            fence = start[0]
            continue
        parts = []
        while raw:
            left, marker, raw = raw.partition("-->" if comment else "<!--")
            if not comment:
                parts.append(left)
            if marker:
                comment = not comment
        yield n, "".join(parts).strip()


def appendix(lines):
    """Only visible results below the heading count. Preserve their document line numbers."""
    remaining = iter(lines)
    for _, line in remaining:
        if line == "## 实测结果":
            break
    return list(remaining)


def metadata(path):
    return metadata_text(content(path), path)


def metadata_text(text, path):
    fields = {}
    for n, line in visible(text):
        if n > 20:
            break
        key, sep, value = line.partition(":")
        if sep:
            key = key.strip(" -*").lower()
            if key in fields and key in ("status","tier","spec id","format","base","branch","digest","review","risk","kind","approval-digest","独立基线"):
                raise ValueError(f"{path}:{n} 重复字段 {key}")
            fields[key] = value.strip().strip("`")
    return fields


def cells(line):
    return [s.strip().replace(r"\|", "|") for s in re.split(r"(?<!\\)\|", line[1:-1])]


def rows(lines, header, error):
    keys = header.split("|")
    active = separator = False
    for n, line in lines:
        if not line.startswith("|"):
            active = False
            continue
        values = cells(line)
        if values == keys:
            active = separator = True
            continue
        if values[0] in ("测试 ID", "场景 ID", "AC", "门禁", "来源 ID", "范围 ID", "证据 ID", "结论 ID"):
            active = False
        if not active:
            continue
        if separator:
            separator = False
            if len(values) == len(keys) and all(re.fullmatch(":?-{3,}:?", x) for x in values):
                continue
            error(n, "修正表头分隔行 " + header)
        if len(values) != len(keys) or not line.endswith("|"):
            error(n, "列数错误，使用 \\| 转义或补齐 " + header)
        else:
            if any(v in ("", "-", "…", "...", "待定", "试一下") for v in values):
                error(n, f"{values[0]} 补齐 {header}，不得留空或写占位")
            yield n, values


def research_digest(folder):
    files = [safe(folder / "research.md")]
    evidence = safe(folder / "evidence")
    if evidence.exists() and not evidence.is_dir():
        raise ValueError("evidence 应为目录")
    for path in evidence.rglob("*"):
        if safe(path).is_dir():
            continue
        if not path.is_file():
            raise ValueError(f"仅接受普通附件 {path}")
        files.append(path)
    hashes = {}
    for path in files:
        if path.is_file():
            h = hashlib.sha256()
            with path.open("rb") as stream:
                for chunk in iter(lambda: stream.read(65536), b""):
                    h.update(chunk)
            hashes[str(path.relative_to(folder))] = h.hexdigest()
    return research_fingerprint(hashes)


def research_fingerprint(hashes):
    return hashlib.sha256(json.dumps(hashes, sort_keys=True).encode()).hexdigest()


DESIGN = ("spec.md", "plan.md", "tasks.md", "test-plan.md")


def digest(folder, investigation=None):
    return digest_texts({name: content(folder / name) for name in DESIGN}, investigation)


def digest_texts(documents, investigation=None):
    h = hashlib.sha256()
    if investigation:
        h.update(investigation.encode())
    for name in DESIGN:
        text = documents[name].replace("\r\n", "\n").replace("\r", "\n")
        if name == "spec.md":
            text = re.sub(r"(?im)^([- *]*status[* ]*:).*", r"\1", text)
        if name == "tasks.md":
            text = re.sub(r"(?m)^- \[[xX]\]", "- [ ]", text)
        if name == "test-plan.md" and not investigation:
            text = text.split("\n## 实测结果\n")[0]
        h.update((name + "\0" + text.rstrip() + "\0").encode())
    return h.hexdigest()


class Change:
    def __init__(self, folder, branch, hook=False, *, documents=None, investigation=None):
        self.folder = folder
        self.documents = documents
        self.meta = metadata_text(self.text("spec.md"), folder/"spec.md")
        self.status = self.meta.get("status", "UNKNOWN")
        self.full = self.meta.get("tier") == "Full"
        self.done = self.status == "IMPLEMENTED"
        self.errors, self.warnings, self.files = [], [], {}
        self.rules, self.scenes, self.tests = {}, {}, {}
        self.scope_links = {}
        self.elevated = not self.full and self.meta.get("risk") == "elevated"
        self.research = None
        if self.full and not hook:
            self.research = research_digest(folder) if documents is None else investigation
            if not self.research:
                raise ValueError("归档缺少调研指纹")
        self.digest = digest_texts({name: self.text(name) for name in DESIGN}, self.research)
        self.read(branch)

    def text(self, name):
        """An object-backed change never fills a missing document from the checkout."""
        if self.documents is None:
            return content(self.folder/name)
        return self.documents.get(name, "").replace("\r\n", "\n").replace("\r", "\n")

    def issue(self, file, n, message, warn=False):
        (self.warnings if warn else self.errors).append(f"{file}:{n} {message}")

    def table(self, file, header, pattern, lines=None):
        seen = set()
        for n, row in rows(self.files[file] if lines is None else lines, header, lambda i,m: self.issue(file,i,m)):
            key = row[0]
            if key in seen or not re.fullmatch(pattern, key):
                self.issue(file, n, f"{key} 编号重复或错误，请修正")
            seen.add(key)
            yield (n, *row)
        if not seen:
            self.issue(file, 1, f"补充表格 {header}")

    def read(self, branch):
        spec, tasks, tests = "spec.md", "tasks.md", "test-plan.md"
        draft = self.status == "DRAFT"
        for key, valid in {
            "format": self.meta.get("format") == "2",
            "spec id": self.meta.get("spec id") == self.folder.name,
            "branch": branch and branch != "main" and self.meta.get("branch") == branch,
            "tier": self.meta.get("tier") in ("Lite", "Full"),
            "status": self.status in ("DRAFT","APPROVED","IMPLEMENTED"),
            "base": re.fullmatch("[0-9a-f]{40}",self.meta.get("base",""))
        }.items():
            if not valid:
                self.issue(spec,1,f"核对 {key} 与当前分支 {branch}、目录和模板")
        names = [spec,tasks,tests]
        if self.full:
            names.append("plan.md")
        if self.full or self.elevated:
            names.append("review.md")
        has_report = (self.folder/"report.md").exists() if self.documents is None else "report.md" in self.documents
        report = "report.md" if self.full or has_report else tests
        if self.done and report != tests:
            names.append(report)
        for name in names:
            lines = self.files[name] = list(visible(self.text(name)))
            if not any(s and not s.startswith("#") for _,s in lines):
                self.issue(name,1,"补齐正文或缺失文件")
            for n, line in lines:
                if PLACEHOLDER.search(line):
                    self.issue(name,n,"用具体内容替换占位符")
                if re.search(r"(?<![a-zA-Z0-9_])OPEN-\d+(?![a-zA-Z0-9_])",line) or re.match(r"^[-* ]*OPEN\b", line):
                    self.issue(name,n,f"解决待决项后再批准 {line[:72]}",draft)
        if not self.full and not any("反例" in s and not s.startswith("#") for _,s in self.files[spec]):
            self.issue(spec,1,"补充 Lite 自审反例")
        if not self.full and self.meta.get("risk", "normal") not in ("normal", "elevated"):
            self.issue(spec,1,"高风险改用 Full，复杂 Lite 写 Risk: elevated")
        acs = {}
        for n, ac, op, key, text, refs in self.table(spec, AC, r"AC-[1-9]\d*"):
            if not RULE.fullmatch(key) or key in self.rules or op not in ("ADDED","MODIFIED","REMOVED"):
                self.issue(spec,n,f"{ac} 修正操作或重复、非法能力 ID {key}")
                continue
            if op == "REMOVED" and not re.search("迁移|替代",text):
                self.issue(spec,n,f"{key} 写明迁移或替代")
            self.rules[key] = (op,text,ac,n)
            self.scope_links[ac] = refs.split()
            acs[ac] = key
        types = set()
        for n,sid,ac,kind,given,when,then in self.table(spec,SCENE,r"S-[1-9]\d*"):
            if ac not in acs or kind not in ("正常","边界","失败","保留"):
                self.issue(spec,n,f"{sid} 修正类型或引用 {ac}")
            types.add(kind)
            self.scenes[sid] = (ac,kind,given,when,then)
        if not types & {"边界","失败"} or not {"保留","正常"} <= types:
            self.issue(spec,1,"覆盖正常、边界或失败、保留场景")
        assigned, ids = set(), set()
        for n,line in self.files[tasks]:
            if not line.startswith("- ["):
                if re.search(r"\[(?:PRE_MERGE|FOLLOW_UP)\]|^(?:[-+*]|\d+[.)])\s*\[[ xX]\]", line):
                    self.issue(tasks, n, "任务必须单行使用标准列表格式 - [ ] [阶段] T-编号 AC-编号")
                continue
            m = re.fullmatch(r"- \[([ xX])\] \[(PRE_MERGE|FOLLOW_UP)\] (T-[1-9]\d*) ((?:AC-\d+ )+)(.+)",line)
            if not m or m[3] in ids:
                self.issue(tasks,n,f"修正任务格式或重复 ID {line[:55]}")
                continue
            tick, stage, tid, refs, action = m.groups()
            ids.add(tid)
            for ref in refs.split():
                if ref not in acs:
                    self.issue(tasks,n,f"{tid} 修正孤立引用 {ref}")
                if stage == "PRE_MERGE":
                    assigned.add(ref)
                    if self.done and tick == " ":
                        self.issue(tasks,n,f"{tid} 完成必做任务")
        for ac in acs:
            if ac not in assigned or not any(s[0]==ac for s in self.scenes.values()):
                self.issue(spec,self.rules[acs[ac]][3],f"{ac} 需场景及 PRE_MERGE 任务，核对 tasks.md")
        if not self.full:
            appendix = self.text(tests).partition("\n## 实测结果\n")[2]
            if any(re.match(r"^\|\s*(?:测试 ID\s*\|\s*场景 ID|V-\d+(?:\.\w+)?\s*\|\s*S-\d+\s*\|)", row)
                   for _,row in visible(appendix)):
                self.issue(tests,1,"实测附录不得追加测试设计，移入正文重审")
        for n,vid,sid,method,_,_,level in self.table(tests,TEST,r"V-[1-9]\d*(?:\.[a-z]+)?"):
            if sid not in self.scenes or level not in ("必测","可选"):
                self.issue(tests,n,f"{vid} 核对 {sid} 与级别")
            if level == "必测":
                self.tests[vid] = (sid,method)
        for sid in self.scenes:
            if not any(t[0]==sid for t in self.tests.values()):
                self.issue(tests,1,f"{sid} 缺少必测断言，补充方法、输入和结果")
        if self.done:
            self.proof(report)

    def proof(self, report):
        lines = self.files[report]
        if report == "test-plan.md":
            lines = appendix(lines)
        if not any(line == "Digest: " + self.digest for _, line in lines):
            self.issue(report,1,"重新核验当前材料并更新 Digest")
        passed = set()
        for n,vid,env,data,actual,link,status in self.table(report, RESULT, r"V-\d+(?:\.[a-z]+)?", lines):
            if (vid not in self.tests or status != "PASS" or
                re.search("旧版失败|未测|跳过|no test files|静态检查|SKIP|BLOCKED|N/A",env+actual+link,re.I)):
                self.issue(report,n,f"{vid} 需有效必测编号与实测 PASS 证据")
            else:
                passed.add(vid)
        for key in sorted(self.tests.keys()-passed):
            self.issue(report,1,f"{key} 补齐实测结果")
        if self.full:
            gates = list(self.table(report,GATE,".+"))
            gate = {k for _,k,_,status in gates if status == "PASS"}
            if len(gates) != len(GATES) or gate != GATES:
                self.issue(report,1,"补齐五项 PASS 门禁 "+str(GATES-gate))
