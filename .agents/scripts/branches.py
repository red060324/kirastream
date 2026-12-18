"""Explicit, local-only branch cleanup. GitHub manages PR head deletion."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

REPO = "red060324/kirastream"


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def ancestor(sha):
    return subprocess.run(["git", "merge-base", "--is-ancestor", sha, "origin/main"]).returncode == 0


def proof(branch, sha, prs):
    if not re.fullmatch(r"(feat|fix|chore|docs|refactor)/[A-Za-z0-9_./-]+", branch):
        return None
    if any(pr["state"] == "open" for pr in prs):
        return None
    if ancestor(sha):
        return "ancestor"
    for pr in prs:
        if (pr.get("merged_at") and pr["head"]["sha"] == sha and pr["base"]["ref"] == "main"
                and pr.get("merge_commit_sha") and ancestor(pr["merge_commit_sha"])):
            return "merged PR " + pr["merge_commit_sha"][:10]
    return None


def worktrees():
    paths = {}
    path = None
    for field in git("worktree", "list", "--porcelain", "-z").split("\0"):
        if field.startswith("worktree "):
            path = field[9:]
        elif field.startswith("branch refs/heads/"):
            paths[field[18:]] = path
    return paths


def remove(branch, sha, prs, allow_worktree):
    ref = "refs/heads/" + branch
    if git("rev-parse", "--verify", ref) != sha or not proof(branch, sha, prs):
        raise RuntimeError("分支变化或未证明合入")
    if git("branch", "--show-current") != "main" or git("status", "--porcelain"):
        raise RuntimeError("请从干净的主工作树 main 收尾")
    path = worktrees().get(branch)
    if path:
        if not allow_worktree or Path(path).resolve() == Path.cwd().resolve():
            raise RuntimeError("工作树占用，保留")
        if git("-C", path, "status", "--porcelain", "--ignored", "-uall"):
            raise RuntimeError("工作树含改动或未跟踪文件，保留")
        git("worktree", "remove", path)
    if branch in worktrees():
        raise RuntimeError("工作树占用，保留")
    # Compare-and-delete even for squash merges. Never force a changed ref.
    git("update-ref", "-d", ref, sha)
    # Delete only the standard tracking settings, leaving custom config intact.
    for key in ("remote", "merge"):
        subprocess.run(["git", "config", "--local", "--unset-all", f"branch.{branch}.{key}"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--worktree", action="store_true")
    args = parser.parse_args()
    target = os.getenv("BRANCH", "")
    if args.apply and not target:
        parser.error("请指定 BRANCH")
    if git("remote", "get-url", "origin").removesuffix(".git") not in (
            "https://github.com/" + REPO, "git@github.com:" + REPO):
        raise RuntimeError("未知 origin")
    git("fetch", "--prune", "origin")
    local = dict(line.split() for line in git("for-each-ref", "--format=%(refname:short) %(objectname)",
                                             "refs/heads").splitlines())
    remote = git("for-each-ref", "--format=%(refname:short)", "refs/remotes/origin")
    print("远端引用", remote.splitlines(), "工作树", worktrees())
    if target and target not in local:
        raise RuntimeError("未找到本地分支")
    for name, sha in local.items():
        if target and target != name:
            continue
        if name == "main":
            if args.apply:
                raise RuntimeError("保护 main")
            continue
        pages = json.loads(subprocess.check_output([
            "gh", "api", "--paginate", "--slurp", "-X", "GET", f"repos/{REPO}/pulls",
            "-f", "state=all", "-f", f"head=red060324:{name}", "-f", "per_page=100"]))
        prs = [p for page in pages for p in page]
        reason = proof(name, sha, prs) or "保留，未合入或有开放 PR"
        print(name, sha, reason, "工作树占用" if name in worktrees() else "")
        if args.apply:
            if os.getenv("TIP") != sha:
                raise RuntimeError("请核对预览结果并指定完整 TIP")
            remove(name, sha, prs, args.worktree)
            print("已清理本地分支", name)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, subprocess.CalledProcessError, OSError) as error:
        sys.exit(str(error))
