"""Trace declared delivery items to their scope. Textual necessity is independently reviewed."""
import hashlib
import json
import re

from spec_format import PLACEHOLDER, content, metadata_text, rows, visible

SOURCES = "来源 ID|性质|原话或约束|出处"
ITEMS = "范围 ID|类型|行为|依据|删除后果|更小替代|用户确认"
TYPES = {"USER", "EXISTING", "REQUIRED", "PROPOSAL", "UNKNOWN"}
REF = re.compile(r"(?<![a-zA-Z0-9_])(OPEN|I|R|U|F)-([0-9]+)(?![a-zA-Z0-9_])")


def records(lines, header, pattern, file, errors):
    def bad(n, reason):
        errors.append(f"{file}:{n} {reason}")

    result = {}
    parsed = set()
    for n, row in rows(lines, header, bad):
        parsed.add(n)
        key = row[0]
        if not re.fullmatch(pattern + r"-[1-9]\d*", key) or key in result:
            bad(n, f"{key} 编号重复或错误")
        if any(PLACEHOLDER.search(x) for x in row):
            bad(n, f"{key} 需真实内容，替换占位")
        result[key] = (n, *row[1:])
    for n, line in lines:
        if n not in parsed and re.match(r"^\|?\s*" + pattern + r"-\d+\s*\|", line):
            bad(n, "范围或来源行脱离表格，核对表头及空行")
    if not result:
        bad(1, "缺少 " + header)
    return result


def sources(lines, file, errors):
    data = records(lines, SOURCES, "[UF]", file, errors)
    for key, (n, kind, text, location) in data.items():
        valid = {"现状"} if key.startswith("F-") else {"目标", "限制", "确认"}
        if kind not in valid or location == "无" or text == "无":
            errors.append(f"{file}:{n} {key} 需有效原话或约束、性质及出处")
    if not any(row[1] == "目标" for row in data.values()):
        errors.append(f"{file}:1 缺少用户目标，不能仅以现状或建议立项")
    return data


class Scope:
    def __init__(self, folder, errors, full=False, research=None, *, change=None):
        from spec_review import CLAIMS
        self.errors = errors
        text = change.text if change is not None else lambda name: content(folder / name)
        spec = list(visible(text("spec.md")))
        origin = "research.md" if full else "spec.md"
        raw = list(visible(text(origin)))
        self.origins = sources(raw, origin, errors)
        self.items = records(spec, ITEMS, "I", "spec.md", errors)
        self.claims = {row[0]: row[1] for _, row in rows(raw, CLAIMS, lambda n, msg: None)} if full else {}
        meta = metadata_text(text("spec.md"), folder/"spec.md")
        material = [meta.get(k) for k in ("spec id","base","branch","tier","risk")]
        if full or meta.get("risk") == "elevated":
            material.append(metadata_text(text("review.md"), folder/"review.md").get("独立基线"))
        material += [research, {k:v[1:] for k,v in self.origins.items()},
                     {k:v[1:] for k,v in self.items.items()}]
        self.digest = hashlib.sha256(json.dumps(material, sort_keys=True).encode()).hexdigest()
        self.admitted = set()
        self.validate()

    def validate(self):
        linked = set()
        decisions = set()
        for key, (n, kind, behavior, basis, loss, smaller, confirmation) in self.items.items():
            refs = set(basis.split())
            types = {self.origins[r][1] if r in self.origins else None for r in refs}
            reason = ""
            if behavior == "无" or (kind != "UNKNOWN" and basis == "无"):
                reason = "描述具体行为及依据"
            elif kind not in TYPES:
                reason = "核对来源类型"
            elif kind == "UNKNOWN":
                if confirmation != "无":
                    reason = "未知项不得直接批准，先取得事实依据"
                else:
                    continue
            elif kind == "PROPOSAL":
                if confirmation == "无":
                    continue
                if (confirmation not in self.origins or self.origins[confirmation][1] != "确认"
                        or confirmation in decisions):
                    reason = "保留提议来源，引用本项独立的用户确认记录"
                decisions.add(confirmation)
            elif confirmation != "无":
                reason = "提议获确认后仍应保留 PROPOSAL 来源"
            elif kind == "USER":
                if types != {"目标"}:
                    reason = "USER 只能引用用户目标"
                linked.update(refs)
            elif kind == "EXISTING":
                if types != {"现状"}:
                    reason = "EXISTING 需要可核实的现状出处"
            else:
                anchors = {r for r in refs if r in self.items and self.items[r][1] in ("USER","EXISTING")}
                evidence = {r for r in refs if self.claims.get(r) == "已验证"}
                if not anchors or refs != anchors | evidence:
                    reason = "REQUIRED 需直接关联 USER 或 EXISTING，额外结论必须已验证"
                elif loss in ("无","不详","不影响") or smaller in ("无","不详"):
                    reason = "说明删除会破坏什么，比较更小替代"
            if reason:
                self.errors.append(f"spec.md:{n} {key} {reason}")
            else:
                self.admitted.add(key)
        for key in sorted(self.admitted):
            n, _, behavior, *_ = self.items[key]
            self.references("spec.md", n, behavior)
        for uid, (_, kind, _, _) in self.origins.items():
            if kind == "目标" and uid not in linked:
                self.errors.append(f"spec.md:1 {uid} 用户目标尚未对应 USER 项")

    def delivery(self, item):
        used = set()
        for _, (_, _, ac, n) in item.rules.items():
            references = item.scope_links[ac]
            for ref in references:
                if ref not in self.admitted:
                    self.errors.append(f"spec.md:{n} {ac} 禁止纳入未确认、未知或无效范围 {ref}")
            used.update(references)
        for key in sorted(self.admitted - used):
            self.errors.append(f"spec.md:{self.items[key][0]} {key} 未被任何 AC 覆盖")
        for file in ("spec.md", "tasks.md", "test-plan.md"):
            in_task = False
            for n, line in item.files[file]:
                if file == "spec.md" and not re.match(r"^\|\s*(AC|S)-\d+\s*\|", line):
                    continue
                if file == "tasks.md":
                    in_task = line.startswith("- [") or (in_task and bool(line))
                    if not in_task:
                        continue
                if file == "test-plan.md" and not re.match(r"^\|\s*V-\d+", line):
                    continue
                for key in sorted(self.items.keys() - self.admitted):
                    if self.items[key][2] in line:
                        item.warnings.append(f"{file}:{n} 与 {key} 文本重合，人工核对排除项及措辞")
                self.references(file, n, line)

    def references(self, file, n, line):
        for match in REF.finditer(line):
            key = match[0]
            if key in self.admitted or self.claims.get(key) == "已验证":
                continue
            self.errors.append(f"{file}:{n} {key} 未准入，交付项只能关联已纳入的范围或已验证结论")
