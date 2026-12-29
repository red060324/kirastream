"""Offline checks and behavior diff. No shell interpretation of repository data."""
from contextlib import redirect_stdout
from io import StringIO

import spec_archive as archive
import spec_review as review
from spec_scope import Scope
import os
from pathlib import Path
import re
import subprocess
import sys

from spec_format import research_digest, CHANGE, Change, content, metadata, safe
from spec_delta import ARCHIVE, CHANGES, change_dirs, project, stage_entries
from spec_rules import worktree_files, sections  # Public reader for earlier offline comparison scripts.


def git(*args, optional=False):
    proc = subprocess.run(["git","--no-optional-locks",*args],capture_output=True,text=True,timeout=6)
    if proc.returncode and not (optional and proc.returncode == 1):
        raise ValueError("Git 无法读取基线或对象，请补全仓库历史 "+proc.stderr.strip())
    return proc.stdout.rstrip("\n")


def baseline():
    for ref in ("origin/main","main"):
        sha = git("rev-parse","--verify","--quiet",ref,optional=True)
        if sha:
            return sha
    raise ValueError("基线缺失，先获取 origin/main")


def preview(item, display):
    base = item.meta.get("base","")
    if not re.fullmatch("[a-f0-9]{40}",base):
        return {}
    main = baseline()
    if git("rev-parse","--is-shallow-repository")=="true":
        raise ValueError("浅克隆，请先补全基线历史")
    if git("merge-base",base,"HEAD",optional=True) != base:
        item.issue("spec.md",1,"Base 不属于当前历史，刷新基线")
        return {}
    head = git("rev-parse", "HEAD")
    changes = project(item, head, main, display)
    if baseline() != main or git("rev-parse", "HEAD") != head:
        raise ValueError("主干或 HEAD 已变化，重新预览")
    return changes


def show(item):
    print(f"{item.folder} {item.status} Base {item.meta.get('base','?')}")
    if item.research:
        print("Research-Digest:", item.research)
    print("Digest:",item.digest)
    for level,issues in (("WARN",item.warnings),("ERROR",item.errors)):
        for msg in issues:
            print(level,item.folder.name,item.status,msg)
    if not item.errors:
        print(f"结构检查完成，{len(item.rules)} 项行为，{len(item.scenes)} 个场景，{len(item.tests)} 条必测。另核对语义、实测与授权。")


def run(action, name, apply, expect):
    if action not in ("check", "diff", "archive", "research", "review", "rules", "rollback", "verify") or (name and not CHANGE.fullmatch(name)):
        raise ValueError("命令或 CHANGE 无效，使用小写字母、数字和连字符")
    if git("rev-parse", "--show-prefix"):
        raise ValueError("请在仓库根目录运行")
    gitdir = Path(git("rev-parse", "--absolute-git-dir"))
    write = action == "archive" and apply
    with archive.tree_lock(Path.cwd(), exclusive=write, gitdir=gitdir):
        journal = safe(gitdir / "spec-archive.pending")
        if write and journal.exists():
            archive.recover(journal, name, expect)
            return 0
        if action == "verify":
            from spec_verify import verify_objects
            verify_objects(os.getenv("SPEC_BASE", ""), os.getenv("SPEC_HEAD", ""))
            print("已核对 Git 对象中的能力与归档")
            return 0
        if action in ("rules", "rollback"):
            from spec_lookup import lookup
            return lookup(action, os.getenv("DOMAIN", ""), os.getenv("RULE", ""))
        return checked(action, name, apply, expect, journal)


def checked(action, name, apply, expect, journal):
    branch = git("branch","--show-current")
    dirs = list(change_dirs())
    if not name and action != "check":
        raise ValueError("指定 CHANGE，可选 "+", ".join(p.name for p in dirs))
    if not name:
        from spec_verify import verify_worktree
        verify_worktree(git("merge-base", baseline(), "HEAD"))
        names = [p.name for p in dirs if metadata(p/"spec.md").get("branch") in (None,branch)
                 and metadata(p/"spec.md").get("status")!="SUPERSEDED"]
        legacy = [p for p in safe(Path("specs")).glob("*/spec.md") if p.parent.name not in
                  ("archive","changes","capabilities") and metadata(p).get("branch")==branch]
        if not names and not legacy:
            print("无目标，按 Skill 确认分档")
        return max([checked("check",i,False,"",journal) for i in names+[p.parent.name for p in legacy]],default=0)
    folder = safe(CHANGES/name)
    if action == "archive":
        if git("rev-parse","--is-inside-work-tree") != "true":
            raise ValueError("归档需要工作树")
        if not folder.exists() and safe(ARCHIVE/name).exists():
            if archive.same_archive(ARCHIVE/name, expect, check_current=True):
                print("同一变更已归档，无需重复应用")
                return 0
            print("ERROR 同名档案无法核实，拒绝覆盖")
            return 1
    if not folder.is_dir():
        if action=="check" and safe(Path("specs")/name/"spec.md").is_file():
            from agent_check import evaluate
            path = Path("specs")/name
            fields = metadata(path/"spec.md")
            status, issues, _ = evaluate(path,fields)
            print(name,status,"旧格式，仅核对头部和附件。",*issues)
            return int(fields.get("branch")!=branch or any("批准" not in s for s in issues))
        raise ValueError(f"找不到 {folder}，核对 CHANGE")
    stage = os.getenv("STAGE", "spec")
    if action == "review" and stage not in ("research", "scope", "spec"):
        raise ValueError("STAGE 使用 research、scope 或 spec")
    if action == "research" or (action == "review" and stage == "research"):
        errors = []
        fields = review.research(folder, branch, errors)
        print(name, "RESEARCH")
        print("Research-Digest:", research_digest(folder))
        if action == "review":
            review.reviews(folder, fields, errors)
            if not review.needs_first(fields):
                print("普通风险可选提前独立复核，正式评审仍需单独检查")
        for err in errors:
            print("ERROR", name, err)
        if not errors:
            print("引用结构已核对，证据含义和独立性需另行核实")
        return int(bool(errors))
    if action == "review" and stage == "scope":
        errors = []
        meta = metadata(folder/"spec.md")
        full = meta.get("tier") == "Full"
        if (not branch or branch == "main" or meta.get("branch") != branch
                or meta.get("spec id") != name or meta.get("tier") not in ("Lite", "Full")
                or meta.get("format") != "2" or not re.fullmatch(r"[a-f0-9]{40}", meta.get("base", ""))
                or meta.get("status") not in ("DRAFT", "APPROVED", "IMPLEMENTED")
                or (not full and meta.get("risk", "normal") not in ("normal", "elevated"))):
            errors.append("spec.md:1 核对范围草稿的 ID、格式、基线、分支、状态、风险和档位")
        fields = review.research(folder, branch, errors, meta) if full else {}
        scope = Scope(folder, errors, full, research_digest(folder) if full else None)
        print(name, "SCOPE")
        print("Scope-Digest:", scope.digest)
        if full or meta.get("risk") == "elevated":
            review.reviews(folder, fields, errors, scope=scope.digest)
        for err in errors:
            print("ERROR", name, err)
        if not errors:
            print("范围记录已核对，请继续核对原话和最小方案，不能据此推断实施授权")
        return int(bool(errors))
    def inputs():
        return (archive.materials(folder),
                {p.name: content(p / "spec.md") for p in change_dirs() if p != folder})

    initial = inputs()
    item = Change(folder,branch)
    scope = Scope(folder, item.errors, item.full, item.research)
    scope.delivery(item)
    print("Scope-Digest:", scope.digest)
    if item.full or item.elevated:
        fields = review.research(folder, branch, item.errors, item.meta) if item.full else {}
        target = item.warnings if item.status == "DRAFT" and action != "review" else item.errors
        review.reviews(folder, fields, target, item.digest, scope.digest)
        if item.status in ("APPROVED", "IMPLEMENTED"):
            if metadata(folder/"review.md").get("approval-digest") != item.digest:
                item.issue("review.md", 1, "核对用户批准范围与 Approval-Digest，变化后须重新确认")
    changes = preview(item,action in ("diff","archive"))
    if action=="archive":
        if not item.done or not changes:
            item.issue("spec.md",1,"归档前必须完成 IMPLEMENTED 验收")
        if safe(ARCHIVE/name).exists():
            item.issue(str(ARCHIVE/name),1,"同名档案已存在，拒绝覆盖")
        if safe(folder / archive.RECEIPT).exists():
            item.issue(archive.RECEIPT, 1, "活动目录已有凭据，拒绝覆盖")
    def recheck(after):
        if (inputs() != initial or git("branch", "--show-current") != branch or
                (changes and (git("rev-parse", "HEAD") != changes.bindings["head"]
                 or baseline() != changes.bindings["main"] or stage_entries() != changes.staged
                 or worktree_files(".") != (changes.after if after else changes.before)))):
            raise ValueError("材料、候选、基线或索引已变化，重新预览")

    recheck(False)
    show(item)
    if item.errors:
        return 1
    if action == "archive":
        fp = archive.fingerprint(folder,changes)
        print(f"{folder} -> {ARCHIVE/name} EXPECT={fp}")
        if apply:
            if fp != expect:
                print("ERROR 指纹不符，重新预览")
                return 1
            archive.write(journal, folder, changes, fp, recheck=recheck)
    return 0


if __name__ == "__main__":
    try:
        # Publish only after the final identity and pending-journal checks pass.
        output = StringIO()
        with redirect_stdout(output):
            code = run(sys.argv[1] if len(sys.argv) == 2 else "", os.getenv("CHANGE", ""),
                       os.getenv("APPLY") == "1", os.getenv("EXPECT", ""))
        print(output.getvalue(), end="")
        sys.exit(code)
    except (ValueError,OSError,subprocess.TimeoutExpired) as exc:
        print("ERROR",exc)
        sys.exit(2)
