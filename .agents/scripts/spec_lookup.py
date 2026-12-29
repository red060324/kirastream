"""Read-only current definitions, historical evidence and legacy layout rehearsal."""
from collections import defaultdict
import difflib
import sys

import spec_archive as archive
from spec_delta import ARCHIVE, CHANGES
from spec_files import read_file
from spec_format import AC, RESULT, RULE, SCENE, TEST, appendix, metadata_text, rows, safe, visible
from spec_rules import CAP, DOMAIN, decode, parse_catalog, validate_references, worktree_files


def optional_text(path):
    value = read_file(path)
    return decode(path, value[0]) if value else ""


def evidence(wanted):
    references = defaultdict(list)
    for parent in (CHANGES, ARCHIVE):
        if not safe(parent).is_dir():
            continue
        for folder in sorted(parent.iterdir()):
            if not safe(folder).is_dir():
                continue
            spec = folder / "spec.md"
            raw = optional_text(spec)
            lines = list(visible(raw))
            issues = []

            def bad(n, message):
                issues.append((n, message))

            relevant = [(n, row) for header in (AC, AC.rsplit("|", 1)[0])
                        for n, row in rows(lines, header, bad) if row[2] in wanted]
            if not relevant:
                continue
            status = metadata_text(raw, spec).get("status", "未知")
            receipt = "活动提案" if parent == CHANGES else "历史凭据未知"
            if status == "SUPERSEDED":
                receipt = "已撤销提案"
            if parent == ARCHIVE:
                proof = read_file(folder / archive.RECEIPT)
                if proof:
                    receipt = "凭据失配"
                    try:
                        fp = archive.load_record(proof[0]).get("preview")
                        if isinstance(fp, str) and archive.same_archive(folder, fp):
                            receipt = f"凭据 {folder / archive.RECEIPT}"
                    except ValueError:
                        pass
            tests = optional_text(folder / "test-plan.md")
            report = folder / "report.md"
            result = optional_text(report)
            if result:
                result_lines = visible(result)
            else:
                report = folder / "test-plan.md"
                result_lines = appendix(visible(tests))
            cases = defaultdict(list)
            for _, row in rows(lines, SCENE, bad):
                cases[row[1]].append(row[0])
            checks = defaultdict(list)
            for _, row in rows(visible(tests), TEST, bad):
                checks[row[1]].append(row[0])
            proof = {row[0]: (n, row[-1]) for n, row in rows(result_lines, RESULT, bad)}
            for line, row in relevant:
                ac, op, key = row[:3]
                trace = []
                for case in cases[ac]:
                    items = []
                    for test in checks[case]:
                        if test in proof and not issues and receipt != "凭据失配":
                            n, outcome = proof[test]
                            items.append(f"{test} {report}:{n} {outcome}")
                        else:
                            items.append(f"{test} 实测未知")
                    trace.append(f"{case} " + (", ".join(items) or "测试未知"))
                references[key].append(f"{spec}:{line} {status} {ac} {op} {receipt} " +
                                       (" · ".join(trace) or "场景及实测未知"))
    return references


def describe(rules, wanted, sources):
    lines = []
    incoming = defaultdict(list)
    for rule in rules.values():
        for ref in rule.references:
            incoming[ref].append(rule)
    for key in sorted(wanted):
        rule = rules.get(key)
        if rule:
            lines.append(f"{rule.path}:{rule.line}\n{rule.block}")
            if not rule.scenes:
                lines.append("现行场景未知")
            for ref in rule.references:
                target = rules[ref]
                lines.append(f"引用 {ref} → {target.path}:{target.line}")
            for source in incoming[key]:
                lines.append(f"被 {source.key} 引用 {source.path}:{source.line}")
        else:
            lines.append(f"{key} 无现行定义")
        lines.extend("来源 " + text for text in sources.get(key, ("未知",)))
    return "\n".join(lines)


def rollback_files(files):
    """Simulate the reverse migration in memory, preserving every existing domain byte."""
    rules = parse_catalog(files)
    validate_references(rules)
    restored = dict(files)
    for key, rule in rules.items():
        path = str(CAP / key.partition(".")[0] / "spec.md")
        if rule.path != path:
            value = restored[path]
            restored[path] = value + ("\n" if value.endswith("\n") else "\n\n") + restored.pop(rule.path)
    legacy = parse_catalog(restored)
    validate_references(legacy)
    if rules.keys() != legacy.keys():
        raise ValueError("回退会丢失规则，保留双读")
    for key, prior in rules.items():
        new = legacy[key]
        if (prior.block, prior.scenes, prior.references) != (new.block, new.scenes, new.references):
            raise ValueError(f"回退改变 {key} 的正文、场景或引用，保留双读")
    return restored


def rollback_patch(files, restored):
    for path, text in sorted(files.items()):
        if restored.get(path) == text:
            continue
        existed = path in restored
        yield f"diff --git a/{path} b/{path}\n"
        if not existed:
            yield "deleted file mode 100644\n"
        for line in difflib.unified_diff(text.splitlines(keepends=True), restored.get(path, "").splitlines(keepends=True),
                                         fromfile="a/" + path, tofile="b/" + path if existed else "/dev/null"):
            yield line if line.endswith("\n") else line + "\n\\ No newline at end of file\n"


def lookup(action, domain, key):
    if ((domain and not DOMAIN.fullmatch(domain)) or (key and not RULE.fullmatch(key))
            or (domain and key and not key.startswith(domain + "."))):
        raise ValueError("DOMAIN 或 RULE 格式及归属不符")
    files = worktree_files(".")
    rules = parse_catalog(files)
    validate_references(rules)
    if action == "rollback":
        restored = rollback_files(files)
        sources = evidence(rules)
        if sources != evidence(parse_catalog(restored)):
            raise ValueError("来源资料已变化，保留双读")
        message = "".join(rollback_patch(files, restored))
        print(f"只读回退预览，已逐项比对 {len(rules)} 条正文、引用、场景与来源。"
              f"独立文件 {len(files) - len(restored)} 份，仅在隔离副本复核。", file=sys.stderr)
    else:
        wanted = {key} if key else {k for k in rules if not domain or k.startswith(domain + ".")}
        sources = evidence(wanted)
        message = describe(rules, wanted, sources)
        if evidence(wanted) != sources:
            raise ValueError("来源资料已变化，请重试")
        if not wanted or (key and key not in rules and not sources.get(key)):
            print(message or "无可核实的规则")
            return 1
    if files != worktree_files("."):
        raise ValueError("能力材料已变化，请重试")
    print(message, end="" if action == "rollback" else "\n")
    return 0
