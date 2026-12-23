import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import branches
import release
import ota


class BranchTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        env = patch.dict(os.environ, {"HOME": tmp.name, "GIT_CONFIG_NOSYSTEM": "1"})
        env.start()
        self.addCleanup(env.stop)
        self.addCleanup(os.chdir, os.getcwd())
        Path(tmp.name, "repo").mkdir()
        os.chdir(Path(tmp.name, "repo"))
        self.git("init", "-b", "main")
        self.git("config", "user.name", "test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("commit", "--allow-empty", "-m", "start")
        self.git("switch", "-c", "feat/one")
        Path("file").write_text("one")
        self.git("add", "file")
        self.git("commit", "-m", "one")
        self.tip = self.git("rev-parse", "HEAD")
        self.git("switch", "main")
        self.git("merge", "--squash", "feat/one")
        self.git("commit", "-m", "squash")
        self.main = self.git("rev-parse", "HEAD")
        self.git("update-ref", "refs/remotes/origin/main", self.main)
        self.pr = dict(state="closed", merged_at="now", head={"sha": self.tip},
                       merge_commit_sha=self.main, base={"ref": "main"})

    def git(self, *args):
        return subprocess.check_output(["git", *args], text=True, stderr=subprocess.PIPE).strip()

    def test_squash(self):
        self.assertTrue(branches.proof("feat/one", self.tip, [self.pr]))
        self.assertFalse(branches.proof("feat/one", self.tip, []))
        self.assertFalse(branches.proof("main", self.main, []))

    def test_open_or_moved(self):
        self.assertFalse(branches.proof("feat/one", self.tip, [self.pr, {"state": "open"}]))
        self.assertFalse(branches.proof("feat/one", self.tip, [dict(self.pr, head={"sha": "changed"})]))
        self.git("switch", "feat/one")
        self.git("commit", "--allow-empty", "-m", "later")
        with self.assertRaises(RuntimeError):
            branches.remove("feat/one", self.tip, [self.pr], False)

    def test_worktree(self):
        self.git("worktree", "add", "../second", "feat/one")
        with self.assertRaises(RuntimeError):
            branches.remove("feat/one", self.tip, [self.pr], False)
        Path("../second/file").write_text("unsaved")
        with self.assertRaises(RuntimeError):
            branches.remove("feat/one", self.tip, [self.pr], True)
        self.assertEqual(Path("../second/file").read_text(), "unsaved")

    def test_clean_disposable_worktree(self):
        self.git("worktree", "add", "../second", "feat/one")
        branches.remove("feat/one", self.tip, [self.pr], True)
        self.assertFalse(Path("../second").exists())

    def test_clean(self):
        self.git("branch", "fix/ancestor", "main")
        branches.remove("fix/ancestor", self.main, [], False)
        branches.remove("feat/one", self.tip, [self.pr], False)
        self.assertEqual(self.git("branch", "--format=%(refname:short)"), "main")


class ReleaseTests(unittest.TestCase):
    def test_labels(self):
        self.assertEqual(release.policy([]), "skip")
        self.assertEqual(release.policy(["bug", "release:minor"]), "minor")
        for labels in (["release:skip", "release:patch"], ["release:any"]):
            with self.assertRaises(ValueError):
                release.policy(labels)

    def test_versions(self):
        for mode, expected in (("patch", "1.5.12"), ("minor", "1.6.0"), ("major", "2.0.0")):
            self.assertEqual(release.bump("1.5.11", 161, mode), (expected, 162))
        with self.assertRaises(ValueError):
            release.bump("1.5.11", 160, "patch")

    def test_notes(self):
        self.assertEqual(release.notes("## 用户更新说明\n- 修复播放\n## 内部\n- secret"), ["修复播放"])
        self.assertFalse(release.notes("## 用户更新说明\n<!-- placeholder -->"))
        for text in ("$(echo ok)", "a\n- `id`", "a\rX=1", "x'"):
            with self.assertRaises(ValueError):
                release.notes("## 用户更新说明\n- " + text)

    def test_skip_has_no_release_side_effects(self):
        with tempfile.TemporaryDirectory() as d, patch.dict(os.environ, GITHUB_ACTIONS="false", GITHUB_SHA="abc",
                GITHUB_EVENT_PATH=d + "/event"), patch.object(release, "latest") as latest:
            Path(d, "event").write_text('{"pull_request":{"labels":[{"name":"release:skip"}]}}')
            release.plan()
            latest.assert_not_called()

    def test_stale_main(self):
        with patch.dict(os.environ, GITHUB_REF="refs/heads/main"), patch.object(
                release, "run", return_value="old"), patch.object(release, "api", return_value={"sha": "new"}):
            with self.assertRaises(ValueError):
                release.guard("old")

    def test_apksigner_output_formats(self):
        digest = "certificate SHA-256 digest: " + release.CERT
        legacy, current = "Signer #1 " + digest, "V2 Signer: " + digest
        for line in (legacy, current):
            with self.subTest(line=line):
                release.check_certificate("Signer info\n" + line + "\n")
        for output in ("", "Unknown " + digest, current + "0", current + "\n" + current,
                       legacy + "\nSigner #2 " + digest, current + "\nV3.0 Signer: " + digest,
                       current.replace(release.CERT, "0" * 64), current.replace("certificate", "public key")):
            with self.subTest(output=output), self.assertRaisesRegex(ValueError, "certificate"):
                release.check_certificate(output)

    def test_different_certificate(self):
        with patch.object(release, "run", return_value="Signer #1 certificate SHA-256 digest: deadbeef"):
            with self.assertRaisesRegex(ValueError, "certificate"):
                release.check_apk(Path("apk"), {}, Path("."), "https://api.example/")

    def test_recovery_after_publish(self):
        old = dict(version="1.6.0", code=162, sha="same")
        pr = dict(labels=[{"name":"release:minor"}])
        with tempfile.TemporaryDirectory() as d, patch.dict(os.environ, GITHUB_ACTIONS="false", GITHUB_SHA="same",
                GITHUB_EVENT_PATH=d + "/event", GITHUB_OUTPUT=d + "/output"), patch.object(
                release, "merged_pr", return_value=pr), patch.object(release, "guard"), patch.object(
                release, "metadata", return_value=old), patch.object(release, "latest", return_value="v1.6.0"), patch.object(
                release, "PLAN", Path(d)/"release.json"):
            Path(d, "event").write_text("{}")
            release.plan()
            self.assertIn("resume=true", Path(d, "output").read_text())

    def test_failed_ota_restores_original(self):
        old = "KIRASTREAM_LATEST_APP_VERSION=1.5.11\n"
        pinned = "crpi-example/red-1/kirastream-api@sha256:" + "a" * 64
        with patch.object(Path, "read_text", return_value=old), patch.object(ota, "replace") as replace, patch.object(
                ota, "current_api_image", return_value=pinned), patch.object(
                ota.subprocess, "check_call", side_effect=[RuntimeError("failure"), None]) as call:
            with self.assertRaises(RuntimeError):
                ota.apply("1.5.12", "说明")
            self.assertEqual(replace.call_args.args[1], old)
            for c in call.call_args_list:
                self.assertEqual(c.kwargs["env"].get("KIRASTREAM_IMAGE"), pinned)

    def test_ota(self):
        old = "KIRASTREAM_LATEST_APP_VERSION=1.5.11\nKEEP=yes\n"
        result = ota.render(old, "1.5.12", "说明")
        self.assertIn("KEEP=yes", result)
        self.assertIn("releases/tag/v1.5.12", result)
        self.assertEqual(result, ota.render(result, "1.5.12", "说明"))
        with self.assertRaises(ValueError):
            ota.render(result, "1.5.11", "旧版")
        with self.assertRaises(ValueError):
            ota.render(result, "1.5.13", "a\nOTHER=1")

    def test_deploy_backend_ssh_script_env_and_syntax(self):
        import re
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/deploy-backend.yml").read_text(encoding="utf-8")
        envs_match = re.search(r"^\s*envs:\s*([A-Z0-9_,]+)\s*$", workflow, re.M)
        self.assertIsNotNone(envs_match, "missing ssh-action envs whitelist")
        passed_envs = {item.strip() for item in envs_match.group(1).split(",") if item.strip()}
        script_match = re.search(r"^\s*script:\s*\|\n((?:[ \t]+.*\n?)*)", workflow[envs_match.end():], re.M)
        self.assertIsNotNone(script_match, "missing ssh-action script block")
        raw_lines = script_match.group(1).splitlines()
        indent = min((len(line) - len(line.lstrip()) for line in raw_lines if line.strip()), default=0)
        script = "\n".join(line[indent:] for line in raw_lines) + "\n"
        # 1. Verify bash syntax
        subprocess.run(["bash", "-n"], input=script, text=True, check=True)
        # 2. Verify every referenced $VAR / ${VAR...} is either passed via envs: or defined locally
        no_single_quotes = re.sub(r"'[^']*'", "", script)
        local_vars = set(re.findall(r"(?:^|[;\s])([A-Za-z_][A-Za-z0-9_]*)=", no_single_quotes))
        local_vars |= set(re.findall(r"\bfor\s+([A-Za-z_][A-Za-z0-9_]*)\s+in\b", no_single_quotes))
        referenced = set(re.findall(r"\$\{?([A-Za-z_][A-Za-z0-9_]*)", no_single_quotes))
        unbound = referenced - passed_envs - local_vars
        self.assertEqual(unbound, set(), f"unbound vars in deploy-backend.yml SSH script: {sorted(unbound)}")
        self.assertIn("${KIRASTREAM_IMAGE%%@*}:latest", script)
        self.assertIn("chmod 600 /opt/kirastream/.env.tmp", script)


if __name__ == "__main__":
    unittest.main()
