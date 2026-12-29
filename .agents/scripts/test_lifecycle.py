import json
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
        old = dict(version="1.6.0", code=162, sha="same", tag="android-v1.6.0")
        pr = dict(labels=[{"name":"release:minor"}])
        with tempfile.TemporaryDirectory() as d, patch.dict(os.environ, GITHUB_ACTIONS="false", GITHUB_SHA="same",
                GITHUB_EVENT_PATH=d + "/event", GITHUB_OUTPUT=d + "/output"), patch.object(
                release, "merged_pr", return_value=pr), patch.object(release, "guard"), patch.object(
                release, "metadata", return_value=old), patch.object(release, "latest", return_value="android-v1.6.0"), patch.object(
                release, "PLAN", Path(d)/"release.json"):
            Path(d, "event").write_text("{}")
            release.plan()
            self.assertIn("resume=true", Path(d, "output").read_text())

    def test_latest_pagination_semver_and_metadata_dual_state(self):
        # 2-page --paginate --slurp payload (>100 total items) with non-Android, draft, prerelease, malformed, out-of-order
        page1 = [{"tag_name": f"ios-v0.1.{i}", "draft": False, "prerelease": False} for i in range(60)]
        page1.extend([
            {"tag_name": "ios-v99.0.0", "draft": False, "prerelease": False},
            {"tag_name": "macos-v5.0.0", "draft": False, "prerelease": False},
            {"tag_name": "android-v9.9.9", "draft": True, "prerelease": False},
            {"tag_name": "android-v9.9.8", "draft": False, "prerelease": True},
            {"tag_name": "", "draft": False, "prerelease": False},
            {"tag_name": None, "draft": False, "prerelease": False},
            {"tag_name": "android-v9.9.7-rc1", "draft": False, "prerelease": False},
            {"tag_name": "v1.5.11", "draft": False, "prerelease": False},
            {"tag_name": "v1.8.0", "draft": False, "prerelease": False},
        ])
        page2 = [{"tag_name": f"web-v0.1.{i}", "draft": False, "prerelease": False} for i in range(36)]
        calls = []

        def fake_run(*args):
            calls.append(args)
            return json.dumps([page1, page2])

        with patch.object(release, "run", side_effect=fake_run):
            self.assertEqual(release.latest(), "v1.8.0")
        self.assertTrue(any("--paginate" in c and "--slurp" in c for c in calls))
        self.assertFalse(any("releases/latest" in " ".join(c) for c in calls))

        # Numerical SemVer: 1.10.0 > 1.9.0 and prefixed android-v1.8.0 > legacy v1.8.0
        page2_new = page2 + [
            {"tag_name": "v1.9.0", "draft": False, "prerelease": False},
            {"tag_name": "android-v1.10.0", "draft": False, "prerelease": False},
        ]
        with patch.object(release, "run", return_value=json.dumps([page1, page2_new])):
            self.assertEqual(release.latest(), "android-v1.10.0")
        page2_tie = page2 + [{"tag_name": "android-v1.8.0", "draft": False, "prerelease": False}]
        with patch.object(release, "run", return_value=json.dumps([page1, page2_tie])):
            self.assertEqual(release.latest(), "android-v1.8.0")
        with patch.object(release, "run", return_value=json.dumps([[{"tag_name": "ios-v1.0.0"}]])):
            with self.assertRaisesRegex(ValueError, "no Android release found"):
                release.latest()

        # Real metadata() unmocked: BASELINE, legacy v1.8.0, new android-v1.8.1, reject ios-v1.8.0 and tampered tag
        self.assertEqual(release.metadata("v1.5.11")["tag"], "v1.5.11")
        with self.assertRaisesRegex(ValueError, "invalid release tag"):
            release.metadata("ios-v1.8.0")
        sha = "a" * 40
        with patch.object(release, "run", side_effect=[json.dumps({"version": "1.8.0", "code": 168, "sha": sha}), sha]):
            meta_legacy = release.metadata("v1.8.0")
            self.assertEqual(meta_legacy["tag"], "v1.8.0")
        with patch.object(release, "run", return_value=json.dumps({"version": "1.8.1", "code": 169, "sha": sha, "tag": "android-v1.8.1"})), \
                patch.object(release, "verify_remote_tag") as vrt:
            meta_new = release.metadata("android-v1.8.1", published_sha=sha)
            self.assertEqual(meta_new["tag"], "android-v1.8.1")
            vrt.assert_called_once_with("android-v1.8.1", sha)
        with patch.object(release, "run", return_value=json.dumps({"version": "1.8.1", "code": 169, "sha": sha, "tag": "v1.8.1"})):
            with self.assertRaisesRegex(ValueError, "metadata mismatch"):
                release.metadata("android-v1.8.1", published_sha=sha)

    def test_verify_ota_dual_state_and_mismatch(self):
        import io
        # Legacy v1.8.0 expects legacy_url; mismatch if direct .apk URL given
        def fake_open(payload):
            def _open(url, timeout=10):
                body = {"status": "ok"} if url.endswith("healthz") else payload
                return io.BytesIO(json.dumps(body).encode())
            return _open

        legacy_data = dict(version="1.8.0", tag="v1.8.0", text="说明")
        legacy_ok = dict(latestVersion="1.8.0", minSupportedVersion="0.1.0", downloadUrl=ota.legacy_url("1.8.0"), changelog="说明")
        legacy_bad = dict(legacy_ok, downloadUrl=ota.download_url("1.8.0"))
        with patch.object(release, "urlopen", side_effect=fake_open(legacy_ok)):
            release.verify_ota(legacy_data, "https://api.example.com")
        with patch.object(release, "urlopen", side_effect=fake_open(legacy_bad)):
            with self.assertRaisesRegex(ValueError, "OTA mismatch"):
                release.verify_ota(legacy_data, "https://api.example.com")

        new_data = dict(version="1.8.1", tag="android-v1.8.1", text="说明")
        new_ok = dict(latestVersion="1.8.1", minSupportedVersion="0.1.0", downloadUrl=ota.download_url("1.8.1"), changelog="说明")
        new_bad = dict(new_ok, downloadUrl=ota.legacy_url("1.8.1"))
        with patch.object(release, "urlopen", side_effect=fake_open(new_ok)):
            release.verify_ota(new_data, "https://api.example.com")
        with patch.object(release, "urlopen", side_effect=fake_open(new_bad)):
            with self.assertRaisesRegex(ValueError, "OTA mismatch"):
                release.verify_ota(new_data, "https://api.example.com")

    def test_ota_python36_syntax_and_api_compliance(self):
        import ast
        src = Path(ota.__file__).read_text(encoding="utf-8")
        tree = ast.parse(src, feature_version=(3, 6))
        self.assertNotIn("from __future__ import annotations", src)
        for forbidden in (".removeprefix(", ".removesuffix(", "text=", "capture_output="):
            self.assertNotIn(forbidden, src)
        for node in ast.walk(tree):
            if isinstance(node, ast.Subscript) and isinstance(node.value, ast.Name):
                self.assertNotIn(node.value.id, ("list", "dict", "set", "tuple"))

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
        self.assertIn(
            "https://github.com/red060324/kirastream/releases/download/android-v1.5.12/KiraStream-android-v1.5.12.apk",
            result,
        )
        self.assertEqual(result, ota.render(result, "1.5.12", "说明"))
        with self.assertRaises(ValueError):
            ota.download_url("1.5.12\nEVIL=1")
        with self.assertRaises(ValueError):
            ota.render(result, "1.5.11", "旧版")
        with self.assertRaises(ValueError):
            ota.render(result, "1.5.13", "a\nOTHER=1")

    def test_deploy_backend_uses_restricted_host_protocol(self):
        root = Path(__file__).resolve().parents[2]
        workflows = root / ".github/workflows"
        deploy = (workflows / "deploy-backend.yml").read_text()
        android = (workflows / "release-android.yml").read_text()
        for source in (deploy, android):
            for prohibited in ("appleboy/", "SCRIPT64", "username: root", "docker compose -f"):
                self.assertNotIn(prohibited, source)
            self.assertIn("ECS_HOST_KEY:", source)
        self.assertIn("ota_remote.py deploy", deploy)
        self.assertIn("org.opencontainers.image.revision=", deploy)
        self.assertIn("io.kirastream.compose-sha256=", deploy)
        self.assertLess(android.index("release.py verify"), android.index("ota_remote.py prepare"))
        self.assertLess(android.index("ota_remote.py prepare"), android.index("ota_remote.py confirm"))
        self.assertIn("OTA_RECEIPT:", android)
        compose = (root / "deploy/docker-compose.ecs.yml").read_text()
        self.assertEqual(compose.count("read_only: true"), 2)
        self.assertEqual(compose.count("create_host_path: false"), 2)
        self.assertIn("KIRASTREAM_OTA_MODE:-env", compose)
        self.assertNotIn("source: /etc", compose)

    def test_host_helpers_python36_and_windows_version_import(self):
        import ast
        folder = Path(ota.__file__).parent
        for name in ("ota.py", "ota_store.py", "ota_deploy.py", "ota_host.py"):
            src = (folder / name).read_text()
            tree = ast.parse(src, feature_version=(3, 6))
            for forbidden in (".removeprefix(", ".removesuffix(", "capture_output=", "missing_ok=",
                              "from __future__ import annotations", "subprocess.run("):
                self.assertNotIn(forbidden, src)
            self.assertFalse(any(isinstance(node, ast.Import) and
                                 any(i.name == "fcntl" for i in node.names) for node in tree.body))
        script = ("import subprocess,sys;sys.modules['fcntl']=None;import ota,platform_release;"
                  "assert ota.version('1.8.10')==(1,8,10)")
        subprocess.run([os.sys.executable, "-B", "-c", script], cwd=folder, check=True)


if __name__ == "__main__":
    unittest.main()
