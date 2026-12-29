"""Read-only KiraStream workflow advice for Make and PreInvocation."""
import json
from pathlib import Path
import re
import subprocess
import sys
import time


from spec_format import CHANGE, Change, metadata, safe, content, visible
from spec_lock import tree_lock
from spec_scope import ITEMS, Scope
from spec_review import needs_first


def evaluate(folder, fields):
    status = fields.get("status", "").upper()
    tier = fields.get("tier", "").lower()
    if status in ("IMPLEMENTED", "SUPERSEDED"):
        return status, [], True
    issues = []
    if status == "DRAFT":
        issues.append("先完成反例复核，普通消息交稿后停下等明确批准，不弹窗")
    elif status != "APPROVED":
        status = "UNKNOWN"
        issues.append("状态未知，核对 Status")
    if tier not in ("lite", "full"):
        issues.append("核对 Tier")
    required = ["tasks.md", "test-plan.md"]
    if tier == "full":
        required.append("plan.md")
    for name in required:
        file = folder / name
        if file.is_symlink() or not file.is_file() or not file.read_text(encoding="utf-8").strip():
            issues.append("缺少 " + name)
    return status, issues, False


def inspect(cwd):
    deadline = time.monotonic() + 3

    def git(*args, optional=False):
        result = subprocess.run(
            ["git", "--no-optional-locks", "-C", str(cwd), *args],
            capture_output=True, text=True, timeout=max(.01, deadline - time.monotonic()))
        if result.returncode and not (optional and result.returncode == 1):
            raise RuntimeError("Git 查询失败")
        return result.stdout.rstrip("\n")

    cwd = Path(git("rev-parse", "--show-toplevel"))
    with tree_lock(cwd):
        return inspect_locked(cwd, git, deadline)


def inspect_locked(cwd, git, deadline):
    branch = git("symbolic-ref", "-q", "--short", "HEAD", optional=True)
    base = next((ref for ref in ("origin/main", "main")
                 if git("rev-parse", "--verify", "--quiet", ref, optional=True)), "")
    lines = [f"分支 {branch or '分离 HEAD'} | 基线 {base or '基线缺失，请获取 origin/main'}"]
    if not branch or branch == "main":
        lines.append("开始新任务请用 make task-start BRANCH=<任务分支> 从最新 main 创建独立分支并自动清理已合入的空闲本地任务分支。")
    paths = set()
    if base:
        ancestor = git("merge-base", base, "HEAD", optional=True)
        if not ancestor:
            lines.append("无法确定共同基线，请补全历史。")
            base = ""
        else:
            paths.update(git("diff", "--name-only", "-z", ancestor, "HEAD", "--", "specs").split("\0"))
    paths.update(git("diff", "--name-only", "-z", "HEAD", "--", "specs").split("\0"))
    paths.update(git("ls-files", "-oz", "--exclude-standard", "--", "specs").split("\0"))
    folders = set()
    for changed in paths:
        parts = Path(changed).parts
        if len(parts) < 3 or parts[1] in ("archive", "capabilities"):
            continue
        depth = 3 if parts[1] == "changes" else 2
        if len(parts) > depth:
            folders.add(Path(*parts[:depth]))
    active = 0
    needs_review = False
    for folder in sorted(folders):
        if time.monotonic() > deadline:
            raise RuntimeError("检查超时")
        path = safe(cwd / folder)
        if path.is_symlink() or not path.is_dir():
            continue
        modern = folder.parent == Path("specs/changes")
        if modern and not CHANGE.fullmatch(folder.name):
            lines.append("非法变更目录名，请按指南核对。")
            needs_review = True
            continue
        if modern and not (path/"spec.md").exists() and safe(path/"research.md").is_file():
            research = metadata(path/"research.md")
            active += 1
            needs_review = True
            state = "分支不符，" if research.get("branch") != branch else ""
            lines.append("范围盲审只给用户原话和约束，先记录最小范围，不给候选稿。")
            lines.append(f"{folder} RESEARCH {state}先核对证据 make research-check CHANGE={folder.name}")
            if needs_first(research):
                lines.append(f"独立调研复核后运行 make spec-review-check CHANGE={folder.name} STAGE=research")
            continue
        fields = metadata(path / "spec.md")
        status, issues, historical = evaluate(path, fields)
        if modern and status != "SUPERSEDED":
            review = metadata(path/"review.md")
            independent = fields.get("tier") == "Full" or fields.get("risk") == "elevated"
            spec_lines = [line for _, line in visible(content(path/"spec.md"))]
            has_scope = any(ITEMS.replace(" ", "") in line.replace(" ", "") for line in spec_lines)
            if has_scope and status == "DRAFT" and not any(re.match(r"^\|\s*AC-\d+", line) for line in spec_lines):
                active += 1
                needs_review = True
                mode = "先据原话独立定界，再核对候选" if independent else "按原话自查范围"
                lines.append(f"{folder} SCOPE {mode}。make spec-review-check CHANGE={folder.name} STAGE=scope")
                continue
            if not has_scope or (independent and not review.get("独立基线")):
                issues.insert(0, "SCOPE 缺来源、范围或独立基线；先按原话定界")
            if independent:
                hints = []
                scope = Scope(path, hints, fields.get("tier") == "Full")
                if not hints:
                    scope.delivery(Change(path, branch, hook=True))
                if hints:
                    issues.insert(0, "SCOPE 范围或交付依据异常，核对未确认、未知与未决引用")
                issues.append(f"核对未确认扩展 make spec-review-check CHANGE={folder.name} STAGE=scope")
        if modern and status != "SUPERSEDED" and (
                fields.get("tier") == "Full" or fields.get("risk") == "elevated"):
            # Keep Git blob lookups and unbounded attachment hashing out of PreInvocation.
            if fields.get("tier") == "Full":
                info = metadata(path/"research.md")
                if not info:
                    issues.insert(0, "RESEARCH 缺 research.md，先调查与复现")
                else:
                    issues.append(f"make research-check CHANGE={folder.name}")
                    if needs_first(info):
                        issues.append("先独立调研复核")
            review = metadata(path/"review.md")
            if review.get("review") != "INDEPENDENT" or not review.get("digest"):
                issues.append("REVIEW 缺独立方案评审，仅可讨论")
            if status in ("APPROVED", "IMPLEMENTED"):
                if not review.get("approval-digest") or review.get("approval-digest") != review.get("digest"):
                    issues.append("核对用户批准版本，未确认前暂停实施")
                else:
                    issues.append("对照原会话核实范围和授权")
            issues.append(f"核对证据与当前版本 make spec-review-check CHANGE={folder.name}")
            historical = False
        elif modern and status != "SUPERSEDED":
            item = Change(path, branch)
            Scope(path,item.errors).delivery(item)
            problems = item.errors + item.warnings
            issues.extend(problems[:3])
            issues.append("涉及 " + ", ".join(item.rules) + "，运行 make spec-check CHANGE=" + folder.name)
            historical = status == "IMPLEMENTED" and not problems
        elif not historical:
            lines.append(f"{folder} 旧格式，仅核对头部和附件，语义需人工复核。")
        if historical:
            lines.append(f"{folder} {status}（历史）")
            continue
        active += 1
        expected = fields.get("branch")
        if not expected:
            issues.append("缺少 Branch，人工核对归属")
        elif expected != branch:
            issues.append("分支不符")
        if issues:
            needs_review = True
        lines.append(f"{folder} {status} {'，'.join(issues)}".rstrip())
    if not active and branch == "main":
        lines.append("手工核对或预览遗留分支仍可用 make branch-check / make branch-clean；只读问答不自动删除。")
    if not active and branch and branch != "main":
        lines.append("推送前核对交付授权，状态见 docs/guidance/push-delivery.md。开始新任务用 make task-start BRANCH=<任务分支>（核实已合入后切出并清理）；继续原任务不自动清理。")
    if not active:
        lines.append("只读咨询不改文件或发起审批。当前行为见 specs/capabilities，增量见 specs/changes。需求明确后按 kirastream-spec-flow 分档，先按原话划界并调查，再起草 Lite / Full 并等待批准。")
    elif active > 1:
        lines.append("多份候选，逐项核对任务和授权。")
    if active:
        lines.append("推送前分别核对合并、部署与版本授权。自动交付启用后，普通推送仅开单检查，未授权不发版。下次新任务用 make task-start，手工核对用 make branch-check。")
        lines.append("只实施本次明确批准且材料齐全的范围。范围变化先更新并确认 Spec。")
    quiet = bool(base and branch and branch != "main" and active == 1 and not needs_review)
    return "\n".join(lines), quiet


FAST = re.compile(r"(?:这次|本次)?\s*(?:直接改[，, ]*)?(?:走\s*)?(?:fast[ _-]*path|跳过\s*spec|skip[ _-]*spec)[。!！]?", re.I)


def hook(event):
    if not isinstance(event, dict) or event.get("invocationNum", 0) != 0:
        return {}
    paths = event.get("workspacePaths")
    cwd = event.get("cwd") or (paths[0] if isinstance(paths, list) and paths else None)
    if not isinstance(cwd, str) or not cwd:
        return {}
    prompt = event.get("lastUserInput")
    if isinstance(prompt, str) and FAST.fullmatch(prompt.strip()):
        return {}
    message, quiet = inspect(cwd)
    if quiet:
        if not isinstance(prompt, str) or not re.search(r"推送|合并|发布|发版|清理分支|新任务|新需求|切换分支|task-start|push|merge|release", prompt, re.I):
            return {}
        message = "推送前核对已批准范围及合并、部署、版本许可。按 push-delivery.md 绑定签名，GitHub 接手后勿重复建单。按需 make release-check；下次开始新任务用 make task-start BRANCH=<任务分支> 自动清理已合入旧分支，手工核对用 make branch-check。"
    if isinstance(prompt, str) and re.search("只读|不修改|为什么|为啥|仅评审", prompt):
        message = "只读咨询按问题答复，不改状态、不自动删分支、不弹窗。\n" + message
    return {"injectSteps": [{"systemMessage": {"systemMessage": message}}], "terminationBehavior": ""}


if __name__ == "__main__":
    as_hook = sys.argv[1:] == ["--hook"]
    try:
        if as_hook:
            print(json.dumps(hook(json.load(sys.stdin)), ensure_ascii=False))
        else:
            print(inspect(Path.cwd())[0])
    except (ValueError, OSError, RuntimeError, subprocess.TimeoutExpired) as exc:
        if as_hook:
            print("{}")
        else:
            print(f"无法检查 Git 或 Spec，请按 kirastream-spec-flow 人工核对。{exc}")
            sys.exit(2)
