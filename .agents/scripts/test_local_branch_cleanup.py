"""End-to-end verification for 20261221-local-branch-cleanup (V-1 through V-6, V-8 manual)."""
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
MAKEFILE = ROOT / "Makefile"
REPO_URL = "https://github.com/red060324/kirastream.git"
REPO_FULL = "red060324/kirastream"


def _make_pr(number, branch, head_sha, merge_sha, *,
             state="closed", merged_at="2026-12-21T00:00:00Z",
             head_repo=REPO_FULL, base_repo=REPO_FULL, base_ref="main"):
    return {
        "number": number,
        "state": state,
        "merged_at": merged_at,
        "merge_commit_sha": merge_sha,
        "head": {
            "ref": branch,
            "sha": head_sha,
            "repo": {"full_name": head_repo} if head_repo is not None else None,
        },
        "base": {
            "ref": base_ref,
            "repo": {"full_name": base_repo} if base_repo is not None else None,
        },
    }


GIT_SHIM = """#!/bin/sh
REAL_GIT="__REAL_GIT__"
if [ -n "$FAKE_ORIGIN_BARE" ]; then
  case "$1" in
    fetch|ls-remote|push)
      exec "$REAL_GIT" -c "url.${FAKE_ORIGIN_BARE}.insteadOf=https://github.com/red060324/kirastream.git" "$@"
      ;;
  esac
fi
exec "$REAL_GIT" "$@"
"""

GH_SHIM = """#!/usr/bin/env python3
import json, os, subprocess, sys, time
from pathlib import Path

cfg_path = os.environ.get("FAKE_GH_CONFIG", "")
if not cfg_path or not Path(cfg_path).is_file():
    sys.stderr.write("missing FAKE_GH_CONFIG\\n")
    sys.exit(2)

cfg = json.loads(Path(cfg_path).read_text(encoding="utf-8"))
head = ""
args = sys.argv[1:]
for i, a in enumerate(args):
    if a == "-f" and i + 1 < len(args) and args[i + 1].startswith("head="):
        head = args[i + 1].split("=", 1)[1]
branch = head.split(":", 1)[1] if ":" in head else head

counter_file = Path(cfg_path + ".counts")
counts = json.loads(counter_file.read_text(encoding="utf-8")) if counter_file.is_file() else {}
call_no = counts.get(branch, 0) + 1
counts[branch] = call_no
counter_file.write_text(json.dumps(counts), encoding="utf-8")

entry = cfg.get(branch, {"pages": [[]]})
if isinstance(entry, list):
    idx = min(call_no - 1, len(entry) - 1)
    spec = entry[idx]
else:
    spec = entry

delay = float(spec.get("sleep", 0))
if delay > 0:
    time.sleep(delay)

if spec.get("side_effect"):
    se = spec["side_effect"]
    subprocess.check_call(se["cmd"], cwd=se["cwd"])

if spec.get("partial_fail"):
    sys.stdout.write(json.dumps(spec.get("pages", [[]]))[:-1])
    sys.stderr.write("page 2 failed\\n")
    sys.exit(1)

if spec.get("exit_code", 0) != 0:
    sys.stderr.write(spec.get("stderr", "gh failed") + "\\n")
    sys.exit(int(spec["exit_code"]))

sys.stdout.write(json.dumps(spec.get("pages", [[]])))
"""


class LocalBranchCleanupTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.bare = self.root / "origin.git"
        self.repo = self.root / "repo"
        self.bin_dir = self.root / "bin"
        self.bin_dir.mkdir()
        self.real_git = subprocess.check_output(["which", "git"], text=True).strip()
        self.git_path = self.bin_dir / "git"
        self.git_path.write_text(GIT_SHIM.replace("__REAL_GIT__", self.real_git), encoding="utf-8")
        self.git_path.chmod(self.git_path.stat().st_mode | stat.S_IXUSR)
        self.gh_path = self.bin_dir / "gh"
        self.gh_path.write_text(GH_SHIM, encoding="utf-8")
        self.gh_path.chmod(self.gh_path.stat().st_mode | stat.S_IXUSR)
        self.gh_cfg = self.root / "gh_config.json"
        self.gh_cfg.write_text("{}", encoding="utf-8")

        self.env = {
            "HOME": str(self.root / "home"),
            "PATH": f"{self.bin_dir}:{os.environ['PATH']}",
            "GIT_CONFIG_NOSYSTEM": "1",
            "FAKE_GH_CONFIG": str(self.gh_cfg),
            "FAKE_ORIGIN_BARE": str(self.bare),
        }
        Path(self.env["HOME"]).mkdir()

        self.repo.mkdir()
        self._run(["git", "init", "--bare", "-b", "main", str(self.bare)], cwd=self.root)
        self.git("init", "-b", "main")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("remote", "add", "origin", REPO_URL)
        (self.repo / "base.txt").write_text("base\n", encoding="utf-8")
        self.git("add", "base.txt")
        self.git("commit", "-m", "initial")
        self.git("push", "-u", "origin", "main")
        self.base_sha = self.git("rev-parse", "HEAD")

    def _run(self, cmd, *, cwd=None, env=None, check=True):
        res = subprocess.run(
            cmd,
            cwd=cwd or self.repo,
            env=env or self.env,
            capture_output=True,
            text=True,
        )
        if check and res.returncode != 0:
            raise AssertionError(f"cmd failed: {cmd}\nstdout:\n{res.stdout}\nstderr:\n{res.stderr}")
        return res

    def git(self, *args, cwd=None, check=True):
        return self._run(["git", *args], cwd=cwd, check=check).stdout.strip()

    def set_gh(self, mapping):
        self.gh_cfg.write_text(json.dumps(mapping), encoding="utf-8")
        counts = Path(str(self.gh_cfg) + ".counts")
        if counts.exists():
            counts.unlink()

    def run_task_start(self, branch, *, cwd=None, env_extra=None):
        env = dict(self.env)
        if env_extra:
            env.update(env_extra)
        return self._run(
            ["make", "-sf", str(MAKEFILE), "task-start", f"BRANCH={branch}"],
            cwd=cwd or self.repo,
            env=env,
            check=False,
        )

    def refs_snapshot(self):
        local = self.git("for-each-ref", "--format=%(refname) %(objectname)", "refs/heads")
        tags = self.git("for-each-ref", "--format=%(refname) %(objectname)", "refs/tags")
        remote = self.git("for-each-ref", "--format=%(refname) %(objectname)", "refs/heads", cwd=self.bare)
        return local, tags, remote

    def _create_merged_branch(self, name, filename, content, *, squash=False, keep_local_main_behind=False):
        saved_main = self.git("rev-parse", "main")
        self.git("switch", "-c", name, "origin/main")
        (self.repo / filename).write_text(content, encoding="utf-8")
        self.git("add", filename)
        self.git("commit", "-m", f"work on {name}")
        tip = self.git("rev-parse", "HEAD")
        self.git("switch", "main")
        self.git("reset", "--hard", "origin/main")
        if squash:
            self.git("merge", "--squash", name)
            self.git("commit", "-m", f"squash {name}")
        else:
            self.git("merge", "--no-ff", name, "-m", f"merge {name}")
        merge_sha = self.git("rev-parse", "HEAD")
        self.git("push", "origin", "main")
        if keep_local_main_behind:
            self.git("reset", "--hard", saved_main)
        return tip, merge_sha

    def test_v1_normal_and_squash_from_behind_main(self):
        """V-1 (S-1): local main behind origin/main; clean normal + squash merged branches; preserve main/non-task/tags."""
        tip_norm, merge_norm = self._create_merged_branch("feat/norm", "norm.txt", "n\n", squash=False)
        tip_sq, merge_sq = self._create_merged_branch("fix/sq", "sq.txt", "s\n", squash=True)
        # Advance origin/main one more commit while local main stays behind at base_sha.
        self.git("switch", "main")
        (self.repo / "ahead.txt").write_text("remote-new\n", encoding="utf-8")
        self.git("add", "ahead.txt")
        self.git("commit", "-m", "remote advance")
        latest_main = self.git("rev-parse", "HEAD")
        self.git("push", "origin", "main")
        self.git("reset", "--hard", self.base_sha)
        # Non-task branch and tag must remain untouched.
        self.git("branch", "release/keep", self.base_sha)
        self.git("tag", "v1.5.14-test", self.base_sha)

        _, tags_before, remote_before = self.refs_snapshot()
        self.set_gh({
            "feat/norm": {"pages": [[_make_pr(101, "feat/norm", tip_norm, merge_norm)]]},
            "fix/sq": {"pages": [[_make_pr(102, "fix/sq", tip_sq, merge_sq)]]},
        })

        res = self.run_task_start("feat/next-work")
        self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/next-work")
        self.assertEqual(self.git("rev-parse", "HEAD"), latest_main)
        # No inherited upstream tracking on new branch.
        self.assertNotEqual(self._run(["git", "config", "--local", "--get", "branch.feat/next-work.remote"], check=False).returncode, 0)
        self.assertNotEqual(self._run(["git", "config", "--local", "--get", "branch.feat/next-work.merge"], check=False).returncode, 0)

        heads = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertEqual(heads, {"main", "release/keep", "feat/next-work"})
        self.assertIn("feat/norm", res.stdout)
        self.assertIn("PR #101", res.stdout)
        self.assertIn(tip_norm[:7], res.stdout)
        self.assertIn("fix/sq", res.stdout)
        self.assertIn("PR #102", res.stdout)
        self.assertIn(tip_sq[:7], res.stdout)

        _, tags_after, remote_after = self.refs_snapshot()
        self.assertEqual(tags_before, tags_after)
        self.assertEqual(remote_before, remote_after)

    def test_v2_switch_before_delete_and_failure_preserves_old(self):
        """V-2 (S-2): start from verified merged old branch; target exists & switch failure preserve old; success switches before delete."""
        tip_prev, merge_prev = self._create_merged_branch("fix/prev", "prev.txt", "p\n", squash=True)
        self.git("branch", "feat/existing", "main")
        self.git("switch", "fix/prev")

        self.set_gh({
            "fix/prev": {"pages": [[_make_pr(201, "fix/prev", tip_prev, merge_prev)]]},
        })

        # 1) Target branch already exists -> fail, no delete.
        res_exists = self.run_task_start("feat/existing")
        self.assertNotEqual(res_exists.returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "fix/prev")
        self.assertEqual(self.git("rev-parse", "refs/heads/fix/prev"), tip_prev)

        # 2) Switch fails due to untracked ignored conflict or locked target ref -> fail, no delete, file intact.
        lock_file = self.repo / ".git/refs/heads/feat"
        lock_file.mkdir(parents=True, exist_ok=True)
        (lock_file / "blocked.lock").write_text("", encoding="utf-8")
        res_fail = self.run_task_start("feat/blocked")
        (lock_file / "blocked.lock").unlink()
        self.assertNotEqual(res_fail.returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "fix/prev")
        self.assertEqual(self.git("rev-parse", "refs/heads/fix/prev"), tip_prev)

        # 3) Success: switches to feat/after-prev first, then deletes fix/prev.
        res_ok = self.run_task_start("feat/after-prev")
        self.assertEqual(res_ok.returncode, 0, res_ok.stderr + res_ok.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/after-prev")
        heads = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertNotIn("fix/prev", heads)
        self.assertIn("feat/after-prev", heads)
        self.assertIn("已开始 feat/after-prev", res_ok.stdout)
        self.assertIn("已清理 fix/prev", res_ok.stdout)
        self.assertLess(res_ok.stdout.index("已开始 feat/after-prev"), res_ok.stdout.index("已清理 fix/prev"))

    def test_v3a_dangerous_states_and_worktree_occupancy(self):
        """V-3.a (S-3): dirty/untracked/ignored-conflict/rebase/detached/unmerged-current/ahead-main/other-worktree."""
        tip_occ, merge_occ = self._create_merged_branch("feat/occupied", "occ.txt", "o\n", squash=True)
        self.set_gh({
            "feat/occupied": {"pages": [[_make_pr(301, "feat/occupied", tip_occ, merge_occ)]]},
        })

        # 1) Dirty tracked file
        (self.repo / "base.txt").write_text("dirty\n", encoding="utf-8")
        self.assertNotEqual(self.run_task_start("feat/t1").returncode, 0)
        self.assertEqual((self.repo / "base.txt").read_text(encoding="utf-8"), "dirty\n")
        self.git("checkout", "--", "base.txt")

        # 2) Untracked file
        (self.repo / "untracked.txt").write_text("keep-me\n", encoding="utf-8")
        self.assertNotEqual(self.run_task_start("feat/t2").returncode, 0)
        self.assertEqual((self.repo / "untracked.txt").read_text(encoding="utf-8"), "keep-me\n")
        (self.repo / "untracked.txt").unlink()

        # 3) Ignored file conflict with remote origin/main
        self.git("switch", "main")
        (self.repo / ".gitignore").write_text("local.cfg\n", encoding="utf-8")
        self.git("add", ".gitignore")
        self.git("commit", "-m", "add gitignore")
        self.git("push", "origin", "main")
        base_with_ignore = self.git("rev-parse", "HEAD")
        # Push a remote main commit that tracks local.cfg while local main stays before it with ignored local.cfg
        self.git("add", "-f", ".gitignore")
        (self.repo / "local.cfg").write_text("from-remote\n", encoding="utf-8")
        self.git("add", "-f", "local.cfg")
        self.git("commit", "-m", "track local.cfg")
        self.git("push", "origin", "main")
        self.git("reset", "--hard", base_with_ignore)
        (self.repo / "local.cfg").write_text("my-local-secret\n", encoding="utf-8")
        res_ign = self.run_task_start("feat/t3")
        self.assertNotEqual(res_ign.returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "main")
        self.assertEqual((self.repo / "local.cfg").read_text(encoding="utf-8"), "my-local-secret\n")
        (self.repo / "local.cfg").unlink()
        self.git("reset", "--hard", "origin/main")

        # 4) Current worktree in rebase
        (self.repo / ".git/rebase-merge").mkdir()
        self.assertNotEqual(self.run_task_start("feat/t4").returncode, 0)
        (self.repo / ".git/rebase-merge").rmdir()

        # 5) Detached HEAD
        self.git("switch", "--detach", "HEAD")
        self.assertNotEqual(self.run_task_start("feat/t5").returncode, 0)
        self.git("switch", "main")

        # 6) Unmerged current task branch
        self.git("switch", "-c", "feat/wip", "origin/main")
        (self.repo / "wip.txt").write_text("wip\n", encoding="utf-8")
        self.git("add", "wip.txt")
        self.git("commit", "-m", "wip")
        self.assertNotEqual(self.run_task_start("feat/t6").returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/wip")
        self.git("switch", "main")

        # 7) Local main ahead of origin/main
        (self.repo / "local-main.txt").write_text("ahead\n", encoding="utf-8")
        self.git("add", "local-main.txt")
        self.git("commit", "-m", "local main commit")
        self.assertNotEqual(self.run_task_start("feat/t7").returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "main")
        self.git("reset", "--hard", "origin/main")

        # 8) Another clean worktree occupies feat/occupied -> keep it; after removing worktree -> clean on next run
        wt2 = self.root / "wt-occupied"
        self.git("worktree", "add", str(wt2), "feat/occupied")
        res_occ = self.run_task_start("feat/t8-first")
        self.assertEqual(res_occ.returncode, 0, res_occ.stderr + res_occ.stdout)
        heads = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertIn("feat/occupied", heads)
        self.assertIn("其他工作树正在使用", res_occ.stdout)

        # Free the worktree, switch back to main, and run next task -> now cleaned!
        self.git("worktree", "remove", str(wt2))
        self.git("switch", "main")
        res_after = self.run_task_start("feat/t8-second")
        self.assertEqual(res_after.returncode, 0, res_after.stderr + res_after.stdout)
        heads_after = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertNotIn("feat/occupied", heads_after)
        self.assertIn("已清理 feat/occupied", res_after.stdout)

    def test_v3b_other_worktree_rebase_conflict_detached_head(self):
        """V-3.b (S-3): another worktree rebasing candidate branch hits conflict (detached HEAD); must not switch or delete until aborted & freed."""
        self.git("switch", "--no-track", "-c", "feat/rebased", "origin/main")
        (self.repo / "base.txt").write_text("branch-side\n", encoding="utf-8")
        self.git("add", "base.txt")
        self.git("commit", "-m", "work on feat/rebased")
        tip_rb = self.git("rev-parse", "HEAD")
        self.git("switch", "main")
        self.git("reset", "--hard", "origin/main")
        # Squash merge with adjusted content so patch-id differs and rebase hits a real conflict.
        (self.repo / "base.txt").write_text("main-squashed-different\n", encoding="utf-8")
        self.git("add", "base.txt")
        self.git("commit", "-m", "squash feat/rebased")
        merge_rb = self.git("rev-parse", "HEAD")
        self.git("push", "origin", "main")

        wt_rb = self.root / "wt-rebase"
        self.git("worktree", "add", str(wt_rb), "feat/rebased")
        # Start rebase onto origin/main in wt_rb -> hits conflict, HEAD becomes detached while feat/rebased tip stays tip_rb.
        rb = self._run(["git", "rebase", "origin/main"], cwd=wt_rb, check=False)
        self.assertNotEqual(rb.returncode, 0)
        wt_porcelain = self.git("worktree", "list", "--porcelain")
        self.assertNotIn("branch refs/heads/feat/rebased", wt_porcelain)
        self.assertEqual(self.git("rev-parse", "refs/heads/feat/rebased"), tip_rb)

        self.set_gh({
            "feat/rebased": {"pages": [[_make_pr(302, "feat/rebased", tip_rb, merge_rb)]]},
        })

        res_blocked = self.run_task_start("feat/after-rb")
        self.assertNotEqual(res_blocked.returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "main")
        self.assertEqual(self.git("rev-parse", "refs/heads/feat/rebased"), tip_rb)
        self.assertNotIn("feat/after-rb", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        # Conflict state in wt_rb remains intact.
        self.assertTrue((Path(self.git("rev-parse", "--git-dir", cwd=wt_rb)) / "rebase-merge").exists())

        # Abort rebase and remove wt_rb -> now cleanup succeeds.
        self.git("rebase", "--abort", cwd=wt_rb)
        self.git("worktree", "remove", str(wt_rb))
        res_ok = self.run_task_start("feat/after-rb")
        self.assertEqual(res_ok.returncode, 0, res_ok.stderr + res_ok.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/after-rb")
        self.assertNotIn("feat/rebased", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

    def test_v4_evidence_matrix(self):
        """V-4 (S-4): 11 invalid/ambiguous branches + 1 valid branch; only the valid branch is deleted with reasons for all others."""
        tip_valid, merge_valid = self._create_merged_branch("feat/valid-merged", "v.txt", "ok\n", squash=True)
        main_sha = self.git("rev-parse", "origin/main")

        # 1. No PR but equal to main (reproduces ancestor false positive!)
        self.git("branch", "feat/no-pr-ancestor", main_sha)

        # 2. Closed without merge
        tip_closed = self.base_sha
        self.git("branch", "feat/closed-only", tip_closed)

        # 3. Open PR
        self.git("branch", "feat/open-pr", tip_closed)

        # 4. Extra local commit after merge
        tip_extra_merged, merge_extra = self._create_merged_branch("feat/extra-commit", "e.txt", "e1\n", squash=True)
        self.git("switch", "feat/extra-commit")
        (self.repo / "e.txt").write_text("e2\n", encoding="utf-8")
        self.git("add", "e.txt")
        self.git("commit", "-m", "extra commit")
        self.git("switch", "main")

        # 5. Multiple PRs with same branch name
        tip_multi, merge_multi = self._create_merged_branch("feat/multi-pr", "m.txt", "m\n", squash=True)

        # 6. Fork PR (different head repo)
        tip_fork, merge_fork = self._create_merged_branch("feat/fork-pr", "f.txt", "f\n", squash=True)

        # 7. Wrong base branch (not main)
        tip_base, merge_base = self._create_merged_branch("feat/wrong-base", "b.txt", "b\n", squash=True)

        # 8. Merge commit SHA not in origin/main
        self.git("switch", "-c", "feat/orphan-merge", "origin/main")
        (self.repo / "o.txt").write_text("o\n", encoding="utf-8")
        self.git("add", "o.txt")
        self.git("commit", "-m", "orphan")
        tip_orphan = self.git("rev-parse", "HEAD")
        self.git("switch", "main")

        # 9. Remote branch with same name still exists
        tip_rem, merge_rem = self._create_merged_branch("feat/remote-alive", "r.txt", "r\n", squash=True)
        self.git("push", "origin", "feat/remote-alive:refs/heads/feat/remote-alive")

        # 10. Symbolic ref pointing to another branch (even with matching PR, must neither delete symref nor dereference target)
        tip_sym_target, merge_sym_target = self._create_merged_branch("feat/sym-target", "st.txt", "st\n", squash=True)
        self.git("symbolic-ref", "refs/heads/feat/sym-alias", "refs/heads/feat/sym-target")

        # 11. Other upstream configured (non-origin remote)
        tip_up, merge_up = self._create_merged_branch("feat/other-upstream", "u.txt", "u\n", squash=True)
        self.git("config", "--local", "branch.feat/other-upstream.remote", "upstream")

        # 12. Other upstream merge target configured (origin/develop)
        tip_upm, merge_upm = self._create_merged_branch("feat/other-merge-up", "um.txt", "um\n", squash=True)
        self.git("config", "--local", "branch.feat/other-merge-up.remote", "origin")
        self.git("config", "--local", "branch.feat/other-merge-up.merge", "refs/heads/develop")

        self.set_gh({
            "feat/valid-merged": {"pages": [[_make_pr(400, "feat/valid-merged", tip_valid, merge_valid)]]},
            "feat/no-pr-ancestor": {"pages": [[]]},
            "feat/closed-only": {"pages": [[_make_pr(401, "feat/closed-only", tip_closed, None, merged_at=None)]]},
            "feat/open-pr": {"pages": [[_make_pr(402, "feat/open-pr", tip_closed, None, state="open", merged_at=None)]]},
            "feat/extra-commit": {"pages": [[_make_pr(403, "feat/extra-commit", tip_extra_merged, merge_extra)]]},
            "feat/multi-pr": {"pages": [[
                _make_pr(404, "feat/multi-pr", tip_multi, merge_multi),
                _make_pr(405, "feat/multi-pr", self.base_sha, None, merged_at=None),
            ]]},
            "feat/fork-pr": {"pages": [[_make_pr(406, "feat/fork-pr", tip_fork, merge_fork, head_repo="other/kirastream")]]},
            "feat/wrong-base": {"pages": [[_make_pr(407, "feat/wrong-base", tip_base, merge_base, base_ref="develop")]]},
            "feat/orphan-merge": {"pages": [[_make_pr(408, "feat/orphan-merge", tip_orphan, tip_orphan)]]},
            "feat/remote-alive": {"pages": [[_make_pr(409, "feat/remote-alive", tip_rem, merge_rem)]]},
            "feat/sym-alias": {"pages": [[_make_pr(411, "feat/sym-alias", tip_sym_target, merge_sym_target)]]},
            "feat/sym-target": {"pages": [[]]},
            "feat/other-upstream": {"pages": [[_make_pr(410, "feat/other-upstream", tip_up, merge_up)]]},
            "feat/other-merge-up": {"pages": [[_make_pr(412, "feat/other-merge-up", tip_upm, merge_upm)]]},
        })

        res = self.run_task_start("feat/matrix-next")
        self.assertEqual(res.returncode, 0, res.stderr + res.stdout)
        heads = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertNotIn("feat/valid-merged", heads)
        expected_kept = {
            "main", "feat/matrix-next",
            "feat/no-pr-ancestor", "feat/closed-only", "feat/open-pr",
            "feat/extra-commit", "feat/multi-pr", "feat/fork-pr",
            "feat/wrong-base", "feat/orphan-merge", "feat/remote-alive",
            "feat/sym-alias", "feat/sym-target", "feat/other-upstream", "feat/other-merge-up",
        }
        self.assertEqual(heads, expected_kept)
        self.assertEqual(self.git("symbolic-ref", "refs/heads/feat/sym-alias"), "refs/heads/feat/sym-target")
        for kept in expected_kept - {"main", "feat/matrix-next"}:
            self.assertIn(f"保留 {kept}，", res.stdout)

    def test_v5a_error_injection_from_clean_main(self):
        """V-5.a (S-5): wrong origin & fetch failure block start; gh missing/timeout/page-2-fail still start from clean main without deleting."""
        tip_ok, merge_ok = self._create_merged_branch("feat/err-test", "err.txt", "e\n", squash=True)
        self.set_gh({"feat/err-test": {"pages": [[_make_pr(501, "feat/err-test", tip_ok, merge_ok)]]}})

        # 1) Wrong origin -> fail, no branch created, no delete
        self.git("remote", "set-url", "origin", "https://github.com/other/repo.git")
        self.assertNotEqual(self.run_task_start("feat/bad-origin").returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "main")
        self.assertIn("feat/err-test", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.git("remote", "set-url", "origin", REPO_URL)

        # 2) Fetch failure -> fail, no branch created, no delete
        res_bad_fetch = self.run_task_start("feat/bad-fetch", env_extra={"FAKE_ORIGIN_BARE": str(self.root / "missing.git")})
        self.assertNotEqual(res_bad_fetch.returncode, 0)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "main")
        self.assertIn("feat/err-test", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

        # 3) gh unavailable -> clean main still starts new task, old branch retained
        # Build a clean PATH containing our git shim, python3, make, sh, uname, etc., but NOT gh.
        clean_bin = self.root / "no-gh-bin"
        clean_bin.mkdir()
        (clean_bin / "git").symlink_to(self.git_path)
        for tool in ("python3", "make", "sh", "bash", "uname"):
            found = subprocess.check_output(["which", tool], text=True).strip()
            (clean_bin / tool).symlink_to(found)
        res_nogh = self.run_task_start("feat/no-gh", env_extra={"PATH": str(clean_bin)})
        self.assertEqual(res_nogh.returncode, 0, res_nogh.stderr + res_nogh.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/no-gh")
        self.assertIn("feat/err-test", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.git("switch", "main")

        # 4) Page 2 failure -> clean main starts new task, old branch NOT deleted on partial page 1
        self.set_gh({
            "feat/err-test": {"pages": [[_make_pr(501, "feat/err-test", tip_ok, merge_ok)]], "partial_fail": True},
        })
        res_p2 = self.run_task_start("feat/p2-fail")
        self.assertEqual(res_p2.returncode, 0, res_p2.stderr + res_p2.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/p2-fail")
        self.assertIn("feat/err-test", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.git("switch", "main")

        # 5) Query timeout (via direct module call with short timeout to keep test fast)
        self.set_gh({"feat/err-test": {"sleep": 2.0, "pages": [[_make_pr(501, "feat/err-test", tip_ok, merge_ok)]]}})
        script = (
            f"import sys; sys.path.insert(0, {str(ROOT / '.agents/scripts')!r}); "
            "import branches; branches.task_start('feat/timeout-main', timeout=0.2)"
        )
        res_to = self._run(["python3", "-B", "-c", script], check=False)
        self.assertEqual(res_to.returncode, 0, res_to.stderr + res_to.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/timeout-main")
        self.assertIn("feat/err-test", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

    def test_v5b_current_task_query_timeout_preserves_everything(self):
        """V-5.b (S-5): on clean merged old task, main fetch succeeds, current branch PR query times out -> no switch, no create, no delete."""
        tip_cur, merge_cur = self._create_merged_branch("fix/cur-timeout", "ct.txt", "c\n", squash=True)
        self.git("switch", "fix/cur-timeout")
        before_local, before_tags, before_remote = self.refs_snapshot()

        self.set_gh({"fix/cur-timeout": {"sleep": 2.0, "pages": [[_make_pr(502, "fix/cur-timeout", tip_cur, merge_cur)]]}})
        script = (
            f"import sys; sys.path.insert(0, {str(ROOT / '.agents/scripts')!r}); "
            "import branches; branches.task_start('feat/should-not-exist', timeout=0.2)"
        )
        res = self._run(["python3", "-B", "-c", script], check=False)
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("无法确认当前任务", res.stderr + res.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "fix/cur-timeout")
        after_local, after_tags, after_remote = self.refs_snapshot()
        self.assertEqual(before_local, after_local)
        self.assertEqual(before_tags, after_tags)
        self.assertEqual(before_remote, after_remote)

    def test_v6_post_check_mutations_and_concurrency(self):
        """V-6 (S-6): mutations between check and delete (tip, main, new worktree, open PR) + two concurrent runs + follow-up run."""
        # Subcase 1: tip changed after initial check
        tip1, merge1 = self._create_merged_branch("feat/race-tip", "rt.txt", "1\n", squash=True)
        self.set_gh({
            "feat/race-tip": [
                {
                    "pages": [[_make_pr(601, "feat/race-tip", tip1, merge1)]],
                    "side_effect": {"cwd": str(self.repo), "cmd": ["git", "update-ref", "refs/heads/feat/race-tip", self.base_sha]},
                },
                {"pages": [[_make_pr(601, "feat/race-tip", tip1, merge1)]]},
            ]
        })
        res1 = self.run_task_start("feat/r1")
        self.assertEqual(res1.returncode, 0, res1.stderr + res1.stdout)
        self.assertEqual(self.git("rev-parse", "refs/heads/feat/race-tip"), self.base_sha)
        self.git("switch", "main")
        self.git("branch", "-D", "feat/race-tip")

        # Subcase 2: new worktree added after initial check
        tip2, merge2 = self._create_merged_branch("feat/race-wt", "rw.txt", "2\n", squash=True)
        wt_race = self.root / "wt-race"
        self.set_gh({
            "feat/race-wt": [
                {
                    "pages": [[_make_pr(602, "feat/race-wt", tip2, merge2)]],
                    "side_effect": {"cwd": str(self.repo), "cmd": ["git", "worktree", "add", str(wt_race), "feat/race-wt"]},
                },
                {"pages": [[_make_pr(602, "feat/race-wt", tip2, merge2)]]},
            ]
        })
        res2 = self.run_task_start("feat/r2")
        self.assertEqual(res2.returncode, 0, res2.stderr + res2.stdout)
        self.assertIn("feat/race-wt", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertTrue(wt_race.is_dir())
        self.git("switch", "main")
        self.git("worktree", "remove", str(wt_race))
        self.git("branch", "-D", "feat/race-wt")

        # Subcase 3: open PR appears before reverify
        tip3, merge3 = self._create_merged_branch("feat/race-open", "ro.txt", "3\n", squash=True)
        self.set_gh({
            "feat/race-open": [
                {"pages": [[_make_pr(603, "feat/race-open", tip3, merge3)]]},
                {"pages": [[
                    _make_pr(603, "feat/race-open", tip3, merge3),
                    _make_pr(604, "feat/race-open", tip3, None, state="open", merged_at=None),
                ]]},
            ]
        })
        res3 = self.run_task_start("feat/r3")
        self.assertEqual(res3.returncode, 0, res3.stderr + res3.stdout)
        self.assertIn("feat/race-open", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.git("switch", "main")
        self.git("branch", "-D", "feat/race-open")

        # Subcase 4: main advances on origin after initial check -> entire delete round aborts
        tip4a, merge4a = self._create_merged_branch("feat/race-main-a", "rma.txt", "4a\n", squash=True)
        tip4b, merge4b = self._create_merged_branch("feat/race-main-b", "rmb.txt", "4b\n", squash=True)
        self.set_gh({
            "feat/race-main-a": [
                {
                    "pages": [[_make_pr(605, "feat/race-main-a", tip4a, merge4a)]],
                    "side_effect": {"cwd": str(self.bare), "cmd": ["git", "update-ref", "refs/heads/main", self.base_sha]},
                },
                {"pages": [[_make_pr(605, "feat/race-main-a", tip4a, merge4a)]]},
            ],
            "feat/race-main-b": {"pages": [[_make_pr(606, "feat/race-main-b", tip4b, merge4b)]]},
        })
        res4 = self.run_task_start("feat/r4")
        self.assertEqual(res4.returncode, 0, res4.stderr + res4.stdout)
        heads4 = set(self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertIn("feat/race-main-a", heads4)
        self.assertIn("feat/race-main-b", heads4)
        # Restore bare main to merge4b
        self.git("update-ref", "refs/heads/main", merge4b, cwd=self.bare)
        self.git("switch", "main")
        self.git("branch", "-D", "feat/race-main-a")
        self.git("branch", "-D", "feat/race-main-b")

        # Subcase 5: Two concurrent task-start invocations + third follow-up run
        tip_c, merge_c = self._create_merged_branch("feat/concurrent-old", "conc.txt", "c\n", squash=True)
        wt_b = self.root / "wt-b"
        self.git("worktree", "add", "--detach", str(wt_b), "origin/main")
        self.git("switch", "-c", "fix/wt-b-old", "origin/main", cwd=wt_b)
        tip_b = self.git("rev-parse", "HEAD", cwd=wt_b)
        self.set_gh({
            "feat/concurrent-old": {"sleep": 0.25, "pages": [[_make_pr(607, "feat/concurrent-old", tip_c, merge_c)]]},
            "fix/wt-b-old": {"sleep": 0.1, "pages": [[_make_pr(608, "fix/wt-b-old", tip_b, merge_c)]]},
        })

        p1 = subprocess.Popen(
            ["make", "-sf", str(MAKEFILE), "task-start", "BRANCH=feat/conc-1"],
            cwd=self.repo, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )
        p2 = subprocess.Popen(
            ["make", "-sf", str(MAKEFILE), "task-start", "BRANCH=feat/conc-2"],
            cwd=wt_b, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )
        out1, err1 = p1.communicate(timeout=30)
        out2, err2 = p2.communicate(timeout=30)
        self.assertEqual(p1.returncode, 0, err1 + out1)
        self.assertEqual(p2.returncode, 0, err2 + out2)
        cleaned_count = (out1 + out2).count("已清理 feat/concurrent-old")
        self.assertEqual(cleaned_count, 1, f"expected exactly 1 deletion:\nP1:\n{out1}\nP2:\n{out2}")
        self.assertNotIn("feat/concurrent-old", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())
        self.assertNotIn("fix/wt-b-old", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

        # Follow-up run proves lock was released and state stays consistent.
        self.git("switch", "main")
        res_next = self.run_task_start("feat/conc-3")
        self.assertEqual(res_next.returncode, 0, res_next.stderr + res_next.stdout)
        self.assertEqual(self.git("symbolic-ref", "--short", "HEAD"), "feat/conc-3")
        self.assertNotIn("已清理 feat/concurrent-old", res_next.stdout)

    def test_v8_manual_branch_check_and_clean_preserved(self):
        """V-8 (S-8): manual branch-check preview and explicit branch-clean with TIP check still work."""
        tip_m, merge_m = self._create_merged_branch("feat/manual-one", "man.txt", "m\n", squash=True)
        self.set_gh({
            "feat/manual-one": {"pages": [[_make_pr(801, "feat/manual-one", tip_m, merge_m)]]},
        })

        # Manual preview does not delete
        res_preview = self._run(["make", "-sf", str(MAKEFILE), "branch-check"], check=False)
        self.assertEqual(res_preview.returncode, 0, res_preview.stderr + res_preview.stdout)
        self.assertIn("feat/manual-one", res_preview.stdout)
        self.assertIn("feat/manual-one", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

        # Wrong TIP rejected
        res_wrong = self._run(
            ["make", "-sf", str(MAKEFILE), "branch-clean", "BRANCH=feat/manual-one", "TIP=deadbeef", "APPLY=1"],
            check=False,
        )
        self.assertNotEqual(res_wrong.returncode, 0)
        self.assertIn("feat/manual-one", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())

        # Correct TIP succeeds
        res_ok = self._run(
            ["make", "-sf", str(MAKEFILE), "branch-clean", "BRANCH=feat/manual-one", f"TIP={tip_m}", "APPLY=1"],
            check=False,
        )
        self.assertEqual(res_ok.returncode, 0, res_ok.stderr + res_ok.stdout)
        self.assertNotIn("feat/manual-one", self.git("for-each-ref", "--format=%(refname:short)", "refs/heads").splitlines())


if __name__ == "__main__":
    unittest.main()
