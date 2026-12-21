"""Local branch verification, explicit manual cleanup, and safe task-start auto-cleanup."""
import argparse
from contextlib import contextmanager
import fcntl
import json
import os
from pathlib import Path
import re
import subprocess
import sys

REPO = "red060324/kirastream"
OWNER = REPO.split("/", 1)[0]
TASK_BRANCH_RE = re.compile(r"(feat|fix|chore|docs|refactor)/[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)*")
NETWORK_TIMEOUT = 30
IN_PROGRESS_MARKERS = (
    "rebase-merge",
    "rebase-apply",
    "MERGE_HEAD",
    "CHERRY_PICK_HEAD",
    "REVERT_HEAD",
    "BISECT_LOG",
    "BISECT_START",
    "sequencer",
)
WORKTREE_LOCK_MARKERS = ("HEAD.lock", "index.lock", "MERGE_HEAD.lock")


class QueryError(RuntimeError):
    """Raised when GitHub PR metadata cannot be reliably fetched."""


class AbortedRoundError(RuntimeError):
    """Raised when repository identity, main snapshot, or worktree safety changed mid-round."""


def _noninteractive_env():
    env = os.environ.copy()
    env.update({
        "GIT_TERMINAL_PROMPT": "0",
        "GCM_INTERACTIVE": "never",
        "GH_PROMPT_DISABLED": "1",
    })
    return env


def _run(cmd, *, timeout=None, cwd=None, check=True):
    return subprocess.run(
        cmd,
        cwd=cwd,
        env=_noninteractive_env(),
        capture_output=True,
        text=True,
        timeout=timeout,
        check=check,
    )


def git(*args, timeout=None, cwd=None):
    res = _run(["git", *args], timeout=timeout, cwd=cwd, check=False)
    if res.returncode != 0:
        raise RuntimeError(f"git {' '.join(args[:2])} 执行失败")
    return res.stdout.strip()


def git_raw(*args, timeout=None, cwd=None):
    res = _run(["git", *args], timeout=timeout, cwd=cwd, check=False)
    if res.returncode != 0:
        raise RuntimeError(f"git {' '.join(args[:2])} 执行失败")
    return res.stdout


def ancestor(sha, target="origin/main"):
    res = _run(["git", "merge-base", "--is-ancestor", sha, target], check=False)
    return res.returncode == 0


def check_origin():
    url = git("remote", "get-url", "origin").removesuffix(".git")
    if url not in ("https://github.com/" + REPO, "git@github.com:" + REPO):
        raise RuntimeError("未知 origin，仅允许在正式仓执行")


def is_valid_task_branch(name):
    if not name or not TASK_BRANCH_RE.fullmatch(name):
        return False
    res = _run(["git", "check-ref-format", "--branch", name], check=False)
    return res.returncode == 0


def proof(branch, sha, prs):
    """Manual cleanup proof (keeps ancestor fallback for explicit branch-clean)."""
    if not re.fullmatch(r"(feat|fix|chore|docs|refactor)/[A-Za-z0-9_./-]+", branch):
        return None
    if any(pr.get("state") == "open" for pr in prs):
        return None
    if ancestor(sha):
        return "ancestor"
    for pr in prs:
        if (pr.get("merged_at") and pr["head"]["sha"] == sha and pr["base"]["ref"] == "main"
                and pr.get("merge_commit_sha") and ancestor(pr["merge_commit_sha"])):
            return "merged PR " + pr["merge_commit_sha"][:10]
    return None


def parse_worktree_entries():
    raw = git_raw("worktree", "list", "--porcelain", "-z")
    entries = []
    current = None
    for field in raw.split("\0"):
        if not field:
            continue
        if field.startswith("worktree "):
            if current is not None:
                entries.append(current)
            current = {
                "path": field[9:],
                "branch": None,
                "detached": False,
                "bare": False,
                "locked": False,
                "prunable": False,
            }
        elif current is None:
            continue
        elif field.startswith("branch refs/heads/"):
            current["branch"] = field[18:]
        elif field == "detached":
            current["detached"] = True
        elif field == "bare":
            current["bare"] = True
        elif field == "locked" or field.startswith("locked "):
            current["locked"] = True
        elif field == "prunable" or field.startswith("prunable "):
            current["prunable"] = True
    if current is not None:
        entries.append(current)
    return entries


def worktrees():
    paths = {}
    for entry in parse_worktree_entries():
        if entry["branch"]:
            paths[entry["branch"]] = entry["path"]
    return paths


def _resolve_git_dir(wt_path):
    res = _run(["git", "-C", wt_path, "rev-parse", "--git-dir"], check=False)
    if res.returncode != 0:
        return None
    raw = res.stdout.strip()
    if not raw:
        return None
    gd = Path(raw)
    if not gd.is_absolute():
        gd = Path(wt_path) / gd
    return gd


def check_all_worktrees_safe():
    """Verify every worktree's private git-dir has no in-progress operations or unknown lock state."""
    common_dir_raw = git("rev-parse", "--git-common-dir")
    common_dir = Path(common_dir_raw).resolve()
    if (common_dir / "packed-refs.lock").exists():
        return False, "公共 Git 目录存在 packed-refs.lock，锁状态不明"
    entries = parse_worktree_entries()
    if not entries:
        return False, "无法枚举工作树列表"
    for entry in entries:
        if entry["bare"]:
            continue
        wt_path = Path(entry["path"])
        if entry["prunable"] or not wt_path.is_dir():
            return False, f"工作树目录不可核实：{entry['path']}"
        git_dir = _resolve_git_dir(entry["path"])
        if git_dir is None or not git_dir.is_dir():
            return False, f"无法核实工作树管理目录：{entry['path']}"
        for marker in IN_PROGRESS_MARKERS:
            if (git_dir / marker).exists():
                return False, f"工作树存在未完成的 Git 操作（{marker}）：{entry['path']}"
        for lock_name in WORKTREE_LOCK_MARKERS:
            if (git_dir / lock_name).exists():
                return False, f"工作树锁状态不明（{lock_name}）：{entry['path']}"
    return True, ""


def _list_local_heads():
    raw = git_raw("for-each-ref", "--format=%(refname)%00%(objectname)%00%(symref)", "refs/heads")
    heads = {}
    for line in raw.splitlines():
        if not line:
            continue
        parts = line.split("\0")
        if len(parts) != 3:
            continue
        refname, sha, symref = parts
        if not refname.startswith("refs/heads/"):
            continue
        name = refname[len("refs/heads/"):]
        heads[name] = {"ref": refname, "sha": sha, "symref": symref}
    return heads


def _list_remote_heads():
    raw = git_raw("for-each-ref", "--format=%(refname)", "refs/remotes/origin")
    names = set()
    prefix = "refs/remotes/origin/"
    for line in raw.splitlines():
        if line.startswith(prefix):
            name = line[len(prefix):]
            if name != "HEAD":
                names.add(name)
    return names


def _branch_tracking_issue(branch):
    res_remote = _run(["git", "config", "--local", "--get-all", f"branch.{branch}.remote"], check=False)
    if res_remote.returncode == 0:
        remotes = [line.strip() for line in res_remote.stdout.splitlines() if line.strip()]
        if any(r != "origin" for r in remotes):
            return "跟踪其他远端上游"
    res_merge = _run(["git", "config", "--local", "--get-all", f"branch.{branch}.merge"], check=False)
    if res_merge.returncode == 0:
        merges = [line.strip() for line in res_merge.stdout.splitlines() if line.strip()]
        allowed = {f"refs/heads/{branch}", "refs/heads/main"}
        if any(m not in allowed for m in merges):
            return "跟踪其他上游分支"
    return ""


def _ignored_conflict_with_tree(target_sha):
    res_ign = _run(["git", "ls-files", "--others", "--ignored", "--exclude-standard", "-z"], check=False)
    if res_ign.returncode != 0:
        raise RuntimeError("无法检查工作区忽略文件")
    ignored = [p for p in res_ign.stdout.split("\0") if p]
    if not ignored:
        return ""
    res_tree = _run(["git", "ls-tree", "-r", "-z", "--name-only", target_sha], check=False)
    if res_tree.returncode != 0:
        raise RuntimeError("无法读取目标主干文件树")
    tree_files = set(p for p in res_tree.stdout.split("\0") if p)
    tree_dirs = set()
    for p in tree_files:
        parts = p.split("/")
        for i in range(1, len(parts)):
            tree_dirs.add("/".join(parts[:i]))
    for ign in ignored:
        if ign in tree_files or ign in tree_dirs:
            return ign
        parts = ign.split("/")
        for i in range(1, len(parts)):
            if "/".join(parts[:i]) in tree_files:
                return ign
    return ""


def fetch_prs(branch, timeout=None):
    use_timeout = NETWORK_TIMEOUT if timeout is None else timeout
    cmd = [
        "gh", "api", "--paginate", "--slurp", "-X", "GET",
        f"repos/{REPO}/pulls",
        "-f", "state=all",
        "-f", f"head={OWNER}:{branch}",
        "-f", "per_page=100",
    ]
    try:
        res = _run(cmd, timeout=use_timeout, check=False)
    except FileNotFoundError as exc:
        raise QueryError("gh 不可用，无法查询 PR 状态") from exc
    except subprocess.TimeoutExpired as exc:
        raise QueryError(f"查询 {branch} 的 PR 超时") from exc
    if res.returncode != 0:
        raise QueryError(f"查询 {branch} 的 PR 失败")
    try:
        pages = json.loads(res.stdout)
    except ValueError as exc:
        raise QueryError(f"解析 {branch} 的 PR 响应失败") from exc
    if not isinstance(pages, list) or not all(isinstance(page, list) for page in pages):
        raise QueryError(f"{branch} 的 PR 分页响应格式异常")
    prs = []
    for page in pages:
        for item in page:
            if not isinstance(item, dict):
                raise QueryError(f"{branch} 的 PR 条目格式异常")
            prs.append(item)
    return prs


def auto_proof(branch, sha, prs, main_sha, *, symref="", remote_heads=None, tracking_issue=""):
    """Strict proof required for automatic local branch deletion."""
    if not is_valid_task_branch(branch):
        return False, "非项目任务分支"
    if symref:
        return False, "符号引用"
    if tracking_issue:
        return False, tracking_issue
    if remote_heads and branch in remote_heads:
        return False, "远端同名分支仍存在"
    if not prs:
        return False, "无已合入 PR 证明"
    if any(pr.get("state") == "open" for pr in prs):
        return False, "存在开放 PR"
    if len(prs) != 1:
        return False, "存在多个同名 PR，历史有歧义"
    pr = prs[0]
    if pr.get("state") != "closed" or not pr.get("merged_at"):
        return False, "PR 仅关闭未合入"
    head = pr.get("head") if isinstance(pr.get("head"), dict) else {}
    base = pr.get("base") if isinstance(pr.get("base"), dict) else {}
    head_repo = head.get("repo") if isinstance(head.get("repo"), dict) else {}
    base_repo = base.get("repo") if isinstance(base.get("repo"), dict) else {}
    if (head_repo.get("full_name") or "").lower() != REPO.lower():
        return False, "PR 来源仓库与当前仓库不一致"
    if (base_repo.get("full_name") or "").lower() != REPO.lower():
        return False, "PR 目标仓库与当前仓库不一致"
    if head.get("ref") != branch:
        return False, "PR 来源分支与本地分支不一致"
    if base.get("ref") != "main":
        return False, "PR 目标分支非 main"
    if head.get("sha") != sha:
        return False, "最新提交与已合入 PR 不一致"
    merge_sha = pr.get("merge_commit_sha")
    if not merge_sha or not ancestor(merge_sha, main_sha):
        return False, "合入提交不在最新 origin/main 历史中"
    number = pr.get("number")
    label = f"PR #{number} 合入 main，提交 {sha[:7]} ({sha})" if number is not None else f"已合入 main，提交 {sha[:7]} ({sha})"
    return True, label


@contextmanager
def _repo_lock():
    common_dir = Path(git("rev-parse", "--git-common-dir")).resolve()
    lock_path = common_dir / "kirastream-task-start.lock"
    fd = os.open(str(lock_path), os.O_CREAT | os.O_RDWR, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        try:
            fcntl.flock(fd, fcntl.LOCK_UN)
        finally:
            os.close(fd)


def _ls_remote_heads(*refs, timeout=None):
    use_timeout = NETWORK_TIMEOUT if timeout is None else timeout
    try:
        res = _run(["git", "ls-remote", "--heads", "origin", *refs], timeout=use_timeout, check=False)
    except subprocess.TimeoutExpired as exc:
        raise QueryError("核对远端引用超时") from exc
    if res.returncode != 0:
        raise QueryError("核对远端引用失败")
    found = {}
    for line in res.stdout.splitlines():
        parts = line.split("\t")
        if len(parts) == 2:
            found[parts[1]] = parts[0]
    return found


def _delete_local_branch_ref(branch, sha):
    ref = "refs/heads/" + branch
    common_dir = Path(git("rev-parse", "--git-common-dir")).resolve()
    if (common_dir / (ref + ".lock")).exists():
        raise RuntimeError("分支引用锁状态不明")
    sym = _run(["git", "symbolic-ref", "-q", ref], check=False)
    if sym.returncode == 0:
        raise RuntimeError("符号引用，禁止删除")
    res = _run(["git", "update-ref", "--no-deref", "-d", ref, sha], check=False)
    if res.returncode != 0:
        raise RuntimeError("分支引用已变化，跳过删除")
    for key in ("remote", "merge"):
        _run(["git", "config", "--local", "--unset-all", f"branch.{branch}.{key}"], check=False)


def _reverify_and_delete(branch, expected_sha, expected_new_branch, main_sha, timeout=None):
    check_origin()
    safe, reason = check_all_worktrees_safe()
    if not safe:
        raise AbortedRoundError(reason)
    cur_res = _run(["git", "symbolic-ref", "-q", "--short", "HEAD"], check=False)
    if cur_res.returncode != 0 or cur_res.stdout.strip() != expected_new_branch:
        raise AbortedRoundError("当前分支已变化，停止清理")
    cur_main = git("rev-parse", "--verify", "refs/remotes/origin/main")
    if cur_main != main_sha:
        raise AbortedRoundError("origin/main 快照已变化，停止清理")
    remote_live = _ls_remote_heads("refs/heads/main", f"refs/heads/{branch}", timeout=timeout)
    if remote_live.get("refs/heads/main") != main_sha:
        raise AbortedRoundError("远端 main 已变化，停止清理")
    if f"refs/heads/{branch}" in remote_live:
        return False, "远端同名分支仍存在"
    if branch in worktrees():
        return False, "其他工作树正在使用"
    heads = _list_local_heads()
    info = heads.get(branch)
    if not info:
        return False, "本地分支已不存在"
    if info["symref"]:
        return False, "符号引用"
    if info["sha"] != expected_sha:
        return False, "校验后本地提交已变化"
    tracking_issue = _branch_tracking_issue(branch)
    if tracking_issue:
        return False, tracking_issue
    prs = fetch_prs(branch, timeout=timeout)
    ok, detail = auto_proof(
        branch,
        expected_sha,
        prs,
        main_sha,
        symref=info["symref"],
        remote_heads=_list_remote_heads(),
        tracking_issue=tracking_issue,
    )
    if not ok:
        return False, detail
    _delete_local_branch_ref(branch, expected_sha)
    return True, detail


def task_start(new_branch, *, timeout=None):
    """Unified entry point for starting a new task branch and cleaning verified merged branches."""
    if not new_branch:
        raise RuntimeError("请通过 BRANCH=<任务分支> 指定新任务分支")
    if not is_valid_task_branch(new_branch):
        raise RuntimeError("新任务分支名必须符合 feat/、fix/、chore/、docs/ 或 refactor/ 规范")

    with _repo_lock():
        check_origin()
        cur_res = _run(["git", "symbolic-ref", "-q", "--short", "HEAD"], check=False)
        if cur_res.returncode != 0 or not cur_res.stdout.strip():
            raise RuntimeError("当前处于分离 HEAD，禁止自动切换和清理")
        current_branch = cur_res.stdout.strip()
        if git_raw("status", "--porcelain", "-uall").strip():
            raise RuntimeError("当前工作区存在未提交改动或未跟踪文件，保持现场")
        safe, reason = check_all_worktrees_safe()
        if not safe:
            raise RuntimeError(f"检测到未完成的 Git 操作或不可核实的工作树，已停止：{reason}")

        existing_heads = _list_local_heads()
        if new_branch in existing_heads:
            raise RuntimeError(f"目标分支已存在：{new_branch}")

        use_timeout = NETWORK_TIMEOUT if timeout is None else timeout
        try:
            fetch_res = _run(["git", "fetch", "--prune", "origin"], timeout=use_timeout, check=False)
        except subprocess.TimeoutExpired as exc:
            raise RuntimeError("刷新远端 origin/main 超时，未创建分支也未清理") from exc
        if fetch_res.returncode != 0:
            raise RuntimeError("刷新远端 origin/main 失败，未创建分支也未清理")

        main_sha = git("rev-parse", "--verify", "refs/remotes/origin/main")
        conflict_path = _ignored_conflict_with_tree(main_sha)
        if conflict_path:
            raise RuntimeError(f"工作区忽略文件与目标主干冲突，保持现场：{conflict_path}")

        heads = _list_local_heads()
        if new_branch in heads:
            raise RuntimeError(f"目标分支已存在：{new_branch}")
        remote_heads = _list_remote_heads()
        cwd_resolved = Path.cwd().resolve()
        wt_entries = parse_worktree_entries()
        other_occupied = {
            entry["branch"]: entry["path"]
            for entry in wt_entries
            if entry["branch"] and Path(entry["path"]).resolve() != cwd_resolved
        }

        cur_verified_sha = ""
        if current_branch == "main":
            local_main_sha = heads.get("main", {}).get("sha", "")
            if not local_main_sha or not ancestor(local_main_sha, main_sha):
                raise RuntimeError("本地 main 领先或分叉于 origin/main，保持现场")
        else:
            cur_info = heads.get(current_branch)
            if not cur_info:
                raise RuntimeError(f"无法读取当前分支引用：{current_branch}")
            if current_branch in other_occupied:
                raise RuntimeError(f"当前分支被其他工作树占用，保持现场：{current_branch}")
            tracking_issue = _branch_tracking_issue(current_branch)
            try:
                cur_prs = fetch_prs(current_branch, timeout=use_timeout)
            except QueryError as exc:
                raise RuntimeError(f"无法确认当前任务 {current_branch} 已合入（{exc}），保持现场") from exc
            ok, detail = auto_proof(
                current_branch,
                cur_info["sha"],
                cur_prs,
                main_sha,
                symref=cur_info["symref"],
                remote_heads=remote_heads,
                tracking_issue=tracking_issue,
            )
            if not ok:
                raise RuntimeError(f"当前任务 {current_branch} 尚未确认完成（{detail}），保持现场")
            cur_verified_sha = cur_info["sha"]

        safe, reason = check_all_worktrees_safe()
        if not safe:
            raise RuntimeError(f"切换前复核工作树失败，已停止：{reason}")

        sw_res = _run(["git", "switch", "--no-track", "-c", new_branch, main_sha], check=False)
        if sw_res.returncode != 0:
            raise RuntimeError(f"创建并切换至新分支 {new_branch} 失败，已保留原分支")

        print(f"已开始 {new_branch}，基于 origin/main ({main_sha[:7]})")

        # Cleanup phase: query and reverify every candidate local branch except main and new_branch.
        heads_after = _list_local_heads()
        remote_after = _list_remote_heads()
        wt_after = worktrees()
        candidates = []
        retained = []

        for name, info in sorted(heads_after.items()):
            if name in ("main", new_branch):
                continue
            if not is_valid_task_branch(name):
                continue
            if info["symref"]:
                retained.append((name, "符号引用"))
                continue
            if name in wt_after:
                retained.append((name, "其他工作树正在使用"))
                continue
            tracking_issue = _branch_tracking_issue(name)
            if tracking_issue:
                retained.append((name, tracking_issue))
                continue
            if name in remote_after:
                retained.append((name, "远端同名分支仍存在"))
                continue
            if name == current_branch and cur_verified_sha and info["sha"] == cur_verified_sha:
                candidates.append((name, info["sha"]))
                continue
            try:
                prs = fetch_prs(name, timeout=use_timeout)
            except QueryError as exc:
                retained.append((name, f"PR 查询失败，暂保留（{exc}）"))
                continue
            ok, detail = auto_proof(
                name,
                info["sha"],
                prs,
                main_sha,
                symref=info["symref"],
                remote_heads=remote_after,
                tracking_issue=tracking_issue,
            )
            if not ok:
                retained.append((name, detail))
                continue
            candidates.append((name, info["sha"]))

        cleaned = []
        aborted_reason = ""
        for idx, (name, sha) in enumerate(candidates):
            try:
                deleted, detail = _reverify_and_delete(name, sha, new_branch, main_sha, timeout=use_timeout)
            except AbortedRoundError as exc:
                aborted_reason = str(exc)
                for rem_name, _ in candidates[idx:]:
                    retained.append((rem_name, aborted_reason))
                break
            except QueryError as exc:
                retained.append((name, f"删除前复核失败，暂保留（{exc}）"))
                continue
            except RuntimeError as exc:
                retained.append((name, str(exc)))
                continue
            if deleted:
                cleaned.append((name, detail))
            else:
                retained.append((name, detail))

        for name, detail in cleaned:
            print(f"已清理 {name}，{detail}")
        for name, reason_text in retained:
            print(f"保留 {name}，{reason_text}")
        if aborted_reason:
            print(f"清理中止：{aborted_reason}")
        return {"branch": new_branch, "main_sha": main_sha, "cleaned": cleaned, "retained": retained}


def remove(branch, sha, prs, allow_worktree):
    ref = "refs/heads/" + branch
    if git("rev-parse", "--verify", ref) != sha or not proof(branch, sha, prs):
        raise RuntimeError("分支变化或未证明合入")
    if git("branch", "--show-current") != "main" or git_raw("status", "--porcelain").strip():
        raise RuntimeError("请从干净的主工作树 main 收尾")
    path = worktrees().get(branch)
    if path:
        if not allow_worktree or Path(path).resolve() == Path.cwd().resolve():
            raise RuntimeError("工作树占用，保留")
        if git_raw("-C", path, "status", "--porcelain", "--ignored", "-uall").strip():
            raise RuntimeError("工作树含改动或未跟踪文件，保留")
        git("worktree", "remove", path)
    if branch in worktrees():
        raise RuntimeError("工作树占用，保留")
    # Compare-and-delete even for squash merges. Never force a changed ref.
    git("update-ref", "-d", ref, sha)
    # Delete only the standard tracking settings, leaving custom config intact.
    for key in ("remote", "merge"):
        _run(["git", "config", "--local", "--unset-all", f"branch.{branch}.{key}"], check=False)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", nargs="?", choices=("start",))
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--worktree", action="store_true")
    args = parser.parse_args()

    if args.action == "start":
        if args.apply or args.worktree:
            parser.error("start 模式不支持 --apply 或 --worktree")
        task_start(os.getenv("BRANCH", "").strip())
        return

    target = os.getenv("BRANCH", "")
    if args.apply and not target:
        parser.error("请指定 BRANCH")
    check_origin()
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
        prs = fetch_prs(name)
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
