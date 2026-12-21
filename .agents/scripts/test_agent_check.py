"""Use disposable repositories, independent of user Git configuration."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HOOK = ROOT / ".agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh"


class Workflow(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.repo = Path(temp.name) / "repo"
        self.repo.mkdir()
        self.env = dict(HOME=temp.name, PATH=os.environ["PATH"], GIT_CONFIG_NOSYSTEM="1")
        self.git("init", "-b", "main")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("commit", "--allow-empty", "-m", "base")
        self.git("switch", "-c", "feat/test")

    def run_cmd(self, *args, stdin=None):
        return subprocess.check_output(args, cwd=self.repo, env=self.env, text=True, input=stdin, stderr=subprocess.PIPE)

    def git(self, *args):
        return self.run_cmd("git", *args)

    def check(self):
        before = self.git("status", "--porcelain")
        result = self.run_cmd("make", "-sf", ROOT / "Makefile", "agent-check")
        self.assertEqual(before, self.git("status", "--porcelain"))
        return result

    def hook(self, **kwargs):
        event = dict(cwd=str(self.repo), artifactDirectoryPath=str(self.repo), **kwargs)
        return json.loads(self.run_cmd(HOOK, stdin=json.dumps(event)))

    def spec(self, status, name="demo", tier="Lite", branch="feat/test"):
        folder = self.repo / "specs" / ("20261218-" + name)
        folder.mkdir(parents=True, exist_ok=True)
        for f in ("tasks.md", "test-plan.md"):
            (folder / f).write_text("content")
        (folder / "spec.md").write_text(
            f"- **Tier**: {tier}\n- **Status**: `{status}`\n- **Branch**: {branch}\n")
        return folder

    def test_mixed(self):
        self.spec("IMPLEMENTED", "old")
        self.spec("APPROVED", "other")
        self.spec("DRAFT")
        result = self.hook()
        self.assertIn("DRAFT", str(result))
        self.assertEqual(result["terminationBehavior"], "")
        self.assertIn("DRAFT", self.check())

    def test_fast_is_one_request_only(self):
        self.assertEqual(self.hook(lastUserInput="这次直接改，走 fast path"), {})
        self.assertIn("injectSteps", self.hook(lastUserInput="下一项需求"))
        self.assertIn("injectSteps", self.hook(lastUserInput="不要直接改"))

    def test_bad_event(self):
        self.assertEqual(self.hook(invocationNum=1), {})
        for raw in ("bad", "[]", ""):
            self.assertEqual(json.loads(self.run_cmd(HOOK, stdin=raw)), {})

    def test_staged_committed_and_modified(self):
        self.spec("APPROVED")
        self.git("add", "specs")
        self.assertIn("APPROVED", self.check())
        self.assertEqual(self.hook(), {})
        self.git("commit", "-m", "spec")
        self.assertIn("APPROVED", self.check())
        self.spec("DRAFT")
        self.assertIn("DRAFT", self.check())

    def test_missing(self):
        folder = self.spec("APPROVED", tier="Full")
        (folder / "tasks.md").unlink()
        (folder / "test-plan.md").write_text("")
        for path in ("tasks.md", "test-plan.md", "plan.md"):
            self.assertIn(path, self.check())
        self.assertIn("plan.md", str(self.hook()))

    def test_wrong_branch(self):
        self.spec("APPROVED", branch="feat/other")
        self.assertIn("分支不符", self.check())
        self.assertIn("分支不符", str(self.hook()))

    def test_unknown(self):
        self.spec("UNKNOWN")
        self.assertIn("状态未知", self.check())

    def test_history_only(self):
        self.spec("IMPLEMENTED")
        self.spec("SUPERSEDED", "old")
        self.assertIn("起草", self.check())
        self.assertIn("injectSteps", self.hook())

    def test_release_and_cleanup_advice(self):
        self.spec("APPROVED")
        self.assertIn("推送前", str(self.hook(lastUserInput="git push")))
        self.assertIn("release-check", str(self.hook(lastUserInput="准备发布")))
        self.assertEqual(self.hook(lastUserInput="检查 UI"), {})
        self.git("switch", "main")
        self.assertIn("branch-check", self.check())

    def test_multiple_approved(self):
        self.spec("APPROVED")
        self.spec("APPROVED", "other")
        self.assertIn("多份候选", str(self.hook()))

    def test_workspace_and_task_only_change(self):
        self.git("switch", "main")
        folder = self.spec("APPROVED")
        self.git("add", "specs")
        self.git("commit", "-m", "existing")
        self.git("switch", "-c", "feat/resume")
        (folder / "tasks.md").write_text("resume")
        result = self.run_cmd(HOOK, stdin=json.dumps({"workspacePaths": [str(folder)]}))
        self.assertIn("分支不符", result)

    def test_missing_spec(self):
        folder = self.spec("APPROVED")
        (folder / "spec.md").unlink()
        self.assertIn("状态未知", self.check())

    def test_baseline(self):
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("branch", "-d", "main")
        self.assertIn("origin/main", self.check())
        self.git("update-ref", "-d", "refs/remotes/origin/main")
        self.assertIn("基线缺失", self.check())

    def test_detached_and_main(self):
        self.git("switch", "main")
        self.assertIn("独立分支", self.check())
        self.git("switch", "--detach")
        self.assertIn("HEAD", self.check())

    def test_v7_unified_task_start_entry_and_hook_safety(self):
        """V-7 (S-7): main & old task branch both point to make task-start with or without Hook; docs/skills consistent; Hook does zero network/ref writes."""
        # Docs, Skills and Makefile all point to the same unified entry.
        for rel in (
            "AGENTS.md",
            "README.md",
            "Makefile",
            "docs/guidance/spec-driven-development.md",
            "docs/guidance/push-delivery.md",
            "docs/guidance/production-deploy.md",
            ".agents/skills/kirastream-spec-flow/SKILL.md",
            ".agents/skills/kirastream-test-guard/SKILL.md",
        ):
            text = (ROOT / rel).read_text(encoding="utf-8")
            self.assertIn("task-start", text, f"{rel} missing unified task-start entry")

        # Put a trap `gh` in PATH to guarantee Hook never invokes network/gh tools.
        trap_dir = self.repo.parent / "trap-bin"
        trap_dir.mkdir()
        marker = self.repo.parent / "gh-called"
        trap_gh = trap_dir / "gh"
        trap_gh.write_text(f"#!/bin/sh\ntouch {marker}\nexit 99\n", encoding="utf-8")
        trap_gh.chmod(0o755)
        self.env["PATH"] = f"{trap_dir}:{self.env['PATH']}"

        refs_before = self.git("for-each-ref", "--format=%(refname) %(objectname)")

        # From main: both agent-check (no Hook) and Hook point to task-start.
        self.git("switch", "main")
        out_main_check = self.check()
        out_main_hook = self.hook(lastUserInput="开始一个新需求")
        self.assertIn("make task-start", out_main_check)
        self.assertIn("make task-start", str(out_main_hook))
        self.assertEqual(out_main_hook["terminationBehavior"], "")

        # From clean old task branch: both agent-check and Hook point to task-start & preserve continuing old task.
        self.git("switch", "feat/test")
        out_old_check = self.check()
        out_old_hook = self.hook(lastUserInput="开始下个新需求")
        self.assertIn("make task-start", out_old_check)
        self.assertIn("make task-start", str(out_old_hook))
        self.assertIn("继续原任务不自动清理", out_old_check)
        self.assertEqual(out_old_hook["terminationBehavior"], "")

        # Quiet branch with active APPROVED spec still reminds task-start when user mentions new task.
        self.spec("APPROVED")
        out_quiet = self.hook(lastUserInput="开始新任务")
        self.assertIn("make task-start", str(out_quiet))
        self.assertEqual(out_quiet["terminationBehavior"], "")

        self.assertFalse(marker.exists(), "Hook must never invoke gh/network")
        self.assertEqual(refs_before, self.git("for-each-ref", "--format=%(refname) %(objectname)"))

    def test_v8_readonly_resume_and_hook_nonblocking(self):
        """V-8 (S-8): read-only questions, resuming current task, repeated hooks, hook timeout, and agent-check never delete any branch."""
        self.git("branch", "fix/old-one", "main")
        refs_before = self.git("for-each-ref", "--format=%(refname) %(objectname)")

        ro = self.hook(lastUserInput="为什么这个分支还在？只读回答")
        self.assertIn("不自动删分支", str(ro))
        self.assertEqual(ro["terminationBehavior"], "")

        self.spec("APPROVED")
        self.assertEqual(self.hook(lastUserInput="继续改一下按钮样式"), {})
        self.assertEqual(self.hook(invocationNum=1, lastUserInput="开始新任务"), {})
        self.check()

        # Hook timeout: a slow git command exceeds agent_check's 3s deadline -> returns {} with exit 0, non-blocking, zero deletions.
        slow_dir = self.repo.parent / "slow-git-bin"
        slow_dir.mkdir()
        slow_git = slow_dir / "git"
        slow_git.write_text("#!/bin/sh\nsleep 4\nexit 0\n", encoding="utf-8")
        slow_git.chmod(0o755)
        slow_env = dict(self.env, PATH=f"{slow_dir}:{self.env['PATH']}")
        event = json.dumps({"cwd": str(self.repo), "artifactDirectoryPath": str(self.repo), "lastUserInput": "开始新任务"})
        res_timeout = subprocess.run([str(HOOK)], cwd=self.repo, env=slow_env, input=event, text=True, capture_output=True, timeout=10)
        self.assertEqual(res_timeout.returncode, 0)
        self.assertEqual(json.loads(res_timeout.stdout), {})

        self.assertEqual(refs_before, self.git("for-each-ref", "--format=%(refname) %(objectname)"))


if __name__ == "__main__":
    unittest.main()
