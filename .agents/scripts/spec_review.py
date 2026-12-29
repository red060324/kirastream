"""Offline evidence and review checks. Never fetch external sources or run document text."""
from pathlib import Path
import re
from urllib.parse import urlsplit

from spec_objects import blobs, git_bytes
from spec_scope import sources
from spec_format import PLACEHOLDER, content, metadata_text, research_digest, rows, safe, visible

EVIDENCE = "证据 ID|类型|位置|版本或环境|输入与操作|实际观察"
CLAIMS = "结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策"
ROUNDS = "阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论"
FINDINGS = "编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核"
ROLES = {"产品", "技术", "测试"}
KINDS = {"bug", "architecture", "performance", "ui", "feature"}


def needs_first(fields):
    return fields.get("risk") == "high" or fields.get("kind") in {"architecture", "performance"}


def ancestor(root, base, head):
    try:
        git_bytes(root, "merge-base", "--is-ancestor", base, head)
        return True
    except ValueError:
        return False


def source_exists(root, base, location):
    match = re.fullmatch(r"([^:#\\]+)#L([1-9]\d*)(?:-L([1-9]\d*))?", location)
    if not match or not base:
        return False
    path, start, end = match.groups()
    if not local(path):
        return False
    # Literal pathspecs, no replacement objects, checkout, external filters or network.
    row = git_bytes(root, "ls-tree", "-zl", "--full-tree", base, "--", path)
    if not row.startswith((b"100644 blob ", b"100755 blob ")):
        return False
    info, name = row.split(b"\t", 1)
    if name != path.encode() + b"\0":
        return False
    mode, _, obj, size = info.split()
    data = blobs(root, {path: (obj, int(size), mode)})[path]
    return b"\x00" not in data and int(start) <= int(end or start) <= len(data.splitlines())


def local(path):
    p = Path(path)
    return not p.is_absolute() and ".." not in p.parts and str(p) == path and "\\" not in path


def valid_evidence(folder, base, kind, path, version, *, root, attachments):
    if kind == "源码":
        if version in ("Base", "本地基线"):
            return source_exists(root, base, path)
        if not base or not re.fullmatch("[a-f0-9]{7,40}", version):
            return False
        ref = version + "^{commit}"
        if not ancestor(root, ref, base):
            return False
        return source_exists(root, ref, path)
    if kind in ("实验", "附件"):
        if not local(path) or not path.startswith("evidence/"):
            return False
        if attachments is not None:
            return bool(attachments.get(path))
        f = safe(folder / path)
        return f.is_file() and f.stat().st_size > 0
    if kind == "外部":
        uri = urlsplit(path)
        return (uri.scheme == "https" and uri.hostname and not uri.username
                and not uri.password and uri.path.strip("/") and not re.search(r"\s", path))
    return False


def research(folder, branch, errors, spec=None, *, root=".", head="HEAD", change=None, attachments=None):
    path = folder / "research.md"
    text = change.text("research.md") if change is not None else content(path)
    fields = metadata_text(text, path)
    lines = list(visible(text))

    def fail(n, msg):
        errors.append(f"research.md:{n} {msg}")

    if not lines:
        fail(1, "先补充调查和可复查的证据")
        return fields
    if spec is None:
        sources(lines, "research.md", errors)
    for n, line in lines:
        if PLACEHOLDER.search(line):
            fail(n, "替换占位符")
        if re.match(r"^[-* ]*OPEN-\d+\b", line):
            fail(n, "先解决影响调查的未决项")
    if fields.get("kind") not in KINDS or fields.get("risk") not in ("normal", "high"):
        fail(1, "按模板核对 Kind 和 Risk")
    if not branch or branch == "main" or fields.get("branch") != branch:
        fail(1, "核对调查分支 Branch")
    base = fields.get("base", "")
    if (not re.fullmatch("[a-f0-9]{40}", base)
            or not ancestor(root, base, head)
            or (spec is not None and base != spec.get("base"))):
        fail(1, "Base 必须在当前历史中且与方案一致")
        base = ""
    parsed = set()
    evidence = {}
    for n, (eid, kind, where, version, _, _) in rows(lines, EVIDENCE, fail):
        parsed.add(n)
        if not re.fullmatch(r"E-[1-9]\d*", eid) or eid in evidence:
            fail(n, f"{eid} 证据编号错误或重复")
        if not valid_evidence(folder, base, kind, where, version, root=root, attachments=attachments):
            fail(n, f"{eid} 核对源码行、证据附件或外部引用位置")
        if kind == "外部" and version.lower() in ("main", "master", "latest", "未知"):
            fail(n, f"{eid} 补充具体版本或观察日期")
        evidence[eid] = kind
    seen, linked = set(), set()
    for n, (cid, level, _, refs, _, critical) in rows(lines, CLAIMS, fail):
        parsed.add(n)
        if not re.fullmatch(r"R-[1-9]\d*", cid) or cid in seen:
            fail(n, f"{cid} 结论编号错误或重复")
        seen.add(cid)
        if level not in ("已验证", "高可信推断", "待验证假设", "未知") or critical not in ("是", "否"):
            fail(n, f"{cid} 核对确认程度和决策影响")
        keys = set() if refs == "无" else set(refs.split())
        if keys - evidence.keys() or (not keys and level in ("已验证", "高可信推断")):
            fail(n, f"{cid} 缺少对应证据，核对 {refs}")
        if critical == "是" and level in ("待验证假设", "未知"):
            fail(n, f"{cid} 影响决策，补实验或缩小方案范围")
        linked.update(keys)
    for n, line in lines:
        if n not in parsed and re.match(r"^\|?\s*[ER]-\d+\s*\|", line):
            fail(n, "未解析的证据或结论，检查表头和空行")
    if not seen or not evidence or not linked.intersection(evidence):
        fail(1, "需有可追溯的证据和结论，核对两张表")
    return fields


def reviews(folder, fields, errors, digest=None, scope=None, *, change=None):
    """Check only rounds that have been reached."""
    first_only = scope is None and digest is None
    required = {"调研"} if needs_first(fields) else set()
    if scope is not None:
        required.add("范围")
    if digest is not None:
        required.add("方案")
    path = folder / "review.md"
    text = change.text("review.md") if change is not None else content(path)
    lines = list(visible(text))
    meta = metadata_text(text, path)
    investigation = change.research if change is not None else research_digest(folder)
    expected = {"调研": investigation, "范围": scope, "方案": digest}
    roles = {"调研": {"调研"}, "范围": {"范围"}, "方案": ROLES}
    seen = {stage: set() for stage in roles}

    def fail(n, msg):
        errors.append(f"review.md:{n} {msg}")

    if digest is not None and (meta.get("review") != "INDEPENDENT" or meta.get("digest") != digest):
        fail(1, "需要 INDEPENDENT 独立复核并核对当前方案摘要")
    if scope is not None:
        baseline = meta.get("独立基线", "")
        if not baseline or baseline in ("无", "…", "...", "-", "待定") or PLACEHOLDER.search(baseline):
            fail(1, "先仅据原话形成独立基线，再对照候选")
    if digest is None and required and meta.get("review") != "INDEPENDENT":
        fail(1, "调研阶段需要 INDEPENDENT 独立复核")
    parsed = set()
    for n, (stage, labels, reader, sha, example, risk, verdict) in rows(lines, ROUNDS, fail):
        parsed.add(n)
        if stage not in roles:
            fail(n, "核对评审阶段")
            continue
        if (first_only and stage != "调研") or (digest is None and stage == "方案"):
            continue
        if reader.casefold() in ("self", "作者", "本人", "主代理") or verdict != "通过":
            fail(n, f"{stage} 需要独立审阅者明确通过")
        if sha != expected[stage]:
            fail(n, f"{stage} 摘要失效，请独立复审当前版本")
        if PLACEHOLDER.search(reader + example + risk):
            fail(n, f"{stage} 复核缺少实际判断")
        assigned = set(labels.split())
        if assigned - roles[stage]:
            fail(n, f"{stage} 角色不匹配")
        seen[stage].update(assigned)
    for stage in sorted(required):
        missing = roles[stage] - seen[stage]
        if missing:
            fail(1, f"{stage} 缺独立复核 " + "、".join(sorted(missing)))

    ids = set()
    for n, (key, stage, severity, _, _, _, state, basis) in rows(lines, FINDINGS, fail):
        parsed.add(n)
        if not re.fullmatch(r"REV-[1-9]\d*", key) or key in ids or stage not in roles:
            fail(n, f"{key} 核对问题编号和阶段")
        ids.add(key)
        if (first_only and stage != "调研") or (digest is None and stage == "方案"):
            continue
        if severity not in ("Blocker", "Major", "Minor", "Suggestion"):
            fail(n, f"{key} 核对严重性")
        allowed = {"已复核", "独立驳回"}
        if severity in ("Minor", "Suggestion"):
            allowed.update({"延期", "采纳", "不采纳"})
        if state not in allowed or PLACEHOLDER.search(basis):
            fail(n, f"{key} {severity} 补处理依据及独立复核")
    for n, line in lines:
        if n in parsed:
            continue
        if re.match(r"^\|?\s*(?:REV-\d+|方案|范围|调研)\s*\|", line):
            fail(n, "未解析的评审记录，核对表头和空行")
        if re.match(r"^[-*# ]*(?:Blocker|Major)\b", line, re.I):
            fail(n, "严重意见须写入评审问题表，逐项处理")
