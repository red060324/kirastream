"""Offline regression tests for multi-platform release workflows, preflight guards, and docs."""
import hashlib
import io
import json
from pathlib import Path
import plistlib
import re
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import delivery_check
import platform_release as pr

REPO_ROOT = Path(__file__).resolve().parents[2]
NEW_WORKFLOWS = {
    "ios": REPO_ROOT / ".github/workflows/release-ios.yml",
    "macos": REPO_ROOT / ".github/workflows/release-macos.yml",
    "windows": REPO_ROOT / ".github/workflows/release-windows.yml",
    "web": REPO_ROOT / ".github/workflows/release-web.yml",
}


def _run_blocks(text):
    """Extract inline and block commands without including later step-level env keys."""
    lines = text.splitlines()
    for index, line in enumerate(lines):
        match = re.match(r"^(\s*(?:-\s+)?)run:\s*(.*)$", line)
        if not match:
            continue
        indent, body = match.groups()
        block = [body]
        for rest in lines[index + 1:]:
            if rest.strip() and len(rest) - len(rest.lstrip()) <= len(indent):
                break
            block.append(rest)
        yield "\n".join(block)


def _completed(returncode=0, stdout="", stderr=""):
    return subprocess.CompletedProcess(args=["gh"], returncode=returncode, stdout=stdout, stderr=stderr)


class PlatformReleaseHelpersTest(unittest.TestCase):
    def test_macos_api_url_is_a_single_optional_argument(self):
        text = NEW_WORKFLOWS["macos"].read_text(encoding="utf-8")
        self.assertIn("KIRASTREAM_API_URL: ${{ vars.KIRASTREAM_API_URL }}", text)
        block = next(script for script in _run_blocks(text) if ":desktop-macos:packageDmg" in script)
        self.assertIn('if [[ -n "${KIRASTREAM_API_URL:-}" ]]', block)
        self.assertIn('gradle_args+=("-PKIRASTREAM_API_URL=$KIRASTREAM_API_URL")', block)
        self.assertIn('gradle "${gradle_args[@]}"', block)
        for module in ("desktop-macos", "desktop-shared"):
            root = REPO_ROOT / "apps/android" / module
            paths = [root / "build.gradle.kts"]
            for folder in ("src/main", "native/macos"):
                paths.extend(path for path in (root / folder).rglob("*")
                             if path.suffix in (".kt", ".java", ".swift", ".properties", ".c"))
            for path in paths:
                # API defaults are local. Only the project's User-Agent link may be a URL literal.
                hosts = re.findall(r"https?://([a-zA-Z0-9_.-]+)", path.read_text(encoding="utf-8"))
                self.assertFalse(set(hosts) - {"127.0.0.1", "localhost", "github.com"}, path)

    def test_run_block_boundaries(self):
        sample = ("  - run: echo ${{ inputs.key }}\n"
                  "    env:\n      KEY: ${{ vars.SAFE }}\n"
                  "  - name: Another step\n    run: >-\n      echo ${{vars.BAD}}\n")
        self.assertEqual(list(_run_blocks(sample)), ["echo ${{ inputs.key }}", ">-\n      echo ${{vars.BAD}}"])

    def test_semver_build_number_and_tag_validation(self):
        self.assertEqual(pr.format_tag("ios", "0.1.0"), "ios-v0.1.0")
        self.assertEqual(pr.format_tag("macos", "1.2.3"), "macos-v1.2.3")
        self.assertEqual(pr.format_tag("windows", "2.0.0"), "windows-v2.0.0")
        self.assertEqual(pr.format_tag("web", "0.0.1"), "web-v0.0.1")
        for bad_ver in ("", "v1.0.0", "1.0", "1.0.0-rc1", " 1.0.0", "1.0.0\nX=1"):
            with self.subTest(bad_ver=bad_ver), self.assertRaises(ValueError):
                pr.validate_semver(bad_ver)
        for bad_bn in ("", "0", "-1", "abc", "1.5"):
            with self.subTest(bad_bn=bad_bn), self.assertRaises(ValueError):
                pr.validate_build_number(bad_bn)
        self.assertEqual(pr.validate_build_number("10"), "10")
        for bad_plat in ("android", "admin", "linux", ""):
            with self.subTest(bad_plat=bad_plat), self.assertRaises(ValueError):
                pr.format_tag(bad_plat, "1.0.0")
        # macOS / Windows jpackage requires MAJOR >= 1; iOS / Web allow 0.x.y
        self.assertEqual(pr.validate_platform_version("ios", "0.1.0"), "0.1.0")
        self.assertEqual(pr.validate_platform_version("web", "0.1.0"), "0.1.0")
        self.assertEqual(pr.validate_platform_version("macos", "1.0.0"), "1.0.0")
        self.assertEqual(pr.validate_platform_version("windows", "1.0.0"), "1.0.0")
        for desktop_plat in ("macos", "windows"):
            with self.subTest(desktop_plat=desktop_plat), self.assertRaisesRegex(ValueError, "MAJOR >= 1"):
                pr.validate_platform_version(desktop_plat, "0.1.0")
            with self.subTest(preflight_plat=desktop_plat), self.assertRaisesRegex(ValueError, "MAJOR >= 1"):
                pr.preflight(desktop_plat, "0.1.0", pr.UNSIGNED_MODES[desktop_plat], False, "refs/heads/main", "a" * 40)

    def test_check_main_head_rejects_non_main_and_stale_main(self):
        sha = "a" * 40
        other = "b" * 40
        with self.assertRaisesRegex(ValueError, "refs/heads/main"):
            pr.check_main_head("refs/heads/feat/test", sha)
        with patch.object(pr, "run_cmd", return_value=_completed(0, json.dumps({"sha": other}))):
            with self.assertRaisesRegex(ValueError, "stale main HEAD"):
                pr.check_main_head("refs/heads/main", sha)
        with patch.object(pr, "run_cmd", return_value=_completed(1, "", "network error")):
            with self.assertRaisesRegex(ValueError, "failed to verify"):
                pr.check_main_head("refs/heads/main", sha)
        with patch.object(pr, "run_cmd", return_value=_completed(0, json.dumps({"sha": sha}))):
            self.assertEqual(pr.check_main_head("refs/heads/main", sha), sha)

    def test_check_tag_available_exact_matching_and_fail_closed(self):
        # 404 Not Found -> available
        not_found = "HTTP/2.0 404 Not Found\r\ncontent-type: application/json\r\n\r\n{\"message\":\"Not Found\"}"
        with patch.object(pr, "run_cmd", return_value=_completed(1, not_found, "HTTP 404")):
            self.assertTrue(pr.check_tag_available(pr.REPO, "ios-v1.0.0"))
        # 200 single dict exact match -> conflict
        exact = "HTTP/2.0 200 OK\r\n\r\n" + json.dumps({"ref": "refs/tags/ios-v1.0.0"})
        with patch.object(pr, "run_cmd", return_value=_completed(0, exact)):
            with self.assertRaisesRegex(ValueError, "tag already exists"):
                pr.check_tag_available(pr.REPO, "ios-v1.0.0")
        # 200 array with similar prefix only -> does NOT false-reject ios-v1.0.0
        similar_arr = "HTTP/2.0 200 OK\r\n\r\n" + json.dumps([{"ref": "refs/tags/ios-v1.0.0-rc1"}])
        with patch.object(pr, "run_cmd", return_value=_completed(0, similar_arr)):
            self.assertTrue(pr.check_tag_available(pr.REPO, "ios-v1.0.0"))
        # 200 array with exact match -> conflict
        conflict_arr = "HTTP/2.0 200 OK\r\n\r\n" + json.dumps([
            {"ref": "refs/tags/ios-v1.0.0-rc1"},
            {"ref": "refs/tags/ios-v1.0.0"},
        ])
        with patch.object(pr, "run_cmd", return_value=_completed(0, conflict_arr)):
            with self.assertRaisesRegex(ValueError, "tag already exists"):
                pr.check_tag_available(pr.REPO, "ios-v1.0.0")
        # 403 / 500 / network error -> fail-closed
        for code in (403, 500):
            err = f"HTTP/2.0 {code} Error\r\n\r\n{{\"message\":\"boom\"}}"
            with self.subTest(code=code), patch.object(pr, "run_cmd", return_value=_completed(1, err, "err")):
                with self.assertRaisesRegex(ValueError, "failed to check remote tag"):
                    pr.check_tag_available(pr.REPO, "ios-v1.0.0")

    def test_check_protected_environment_strict_main_only_policy(self):
        # 404 / 403 / 500
        with patch.object(pr, "run_cmd", return_value=_completed(1, "", "HTTP 404")):
            with self.assertRaisesRegex(ValueError, "missing or inaccessible"):
                pr.check_protected_environment(pr.REPO, "ios-production")
        # deployment_branch_policy null or custom_branch_policies false
        for payload in (
            {"deployment_branch_policy": None},
            {"deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": False}},
            {"deployment_branch_policy": {"protected_branches": True, "custom_branch_policies": False}},
        ):
            with self.subTest(payload=payload), patch.object(pr, "run_cmd", return_value=_completed(0, json.dumps(payload))):
                with self.assertRaisesRegex(ValueError, "custom_branch_policies"):
                    pr.check_protected_environment(pr.REPO, "ios-production")
        # custom_branch_policies=True but empty / feat/* / tag policy -> rejected
        env_ok = _completed(0, json.dumps({"deployment_branch_policy": {"custom_branch_policies": True}}))
        for bad_policies in (
            [],
            [{"name": "feat/*", "type": "branch"}],
            [{"name": "main", "type": "branch"}, {"name": "ios-v*", "type": "tag"}],
            [{"name": "main", "type": "tag"}],
        ):
            pol_res = _completed(0, json.dumps({"branch_policies": bad_policies}))
            with self.subTest(bad_policies=bad_policies), patch.object(pr, "run_cmd", side_effect=[env_ok, pol_res]):
                with self.assertRaisesRegex(ValueError, "strictly"):
                    pr.check_protected_environment(pr.REPO, "ios-production")
        # Strictly [('main', 'branch')] -> pass
        pol_ok = _completed(0, json.dumps({"branch_policies": [{"name": "main", "type": "branch"}]}))
        with patch.object(pr, "run_cmd", side_effect=[env_ok, pol_ok]):
            self.assertTrue(pr.check_protected_environment(pr.REPO, "ios-production"))

    def test_target_readiness_on_main_and_synthetic_trees(self):
        self.assertTrue(pr.check_target_readiness("ios", REPO_ROOT))
        self.assertTrue(pr.check_target_readiness("macos", REPO_ROOT))
        self.assertTrue(pr.check_target_readiness("windows", REPO_ROOT))
        self.assertTrue(pr.check_target_readiness("web", REPO_ROOT))

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # iOS missing shared-ios
            (root / "apps/ios").mkdir(parents=True)
            (root / "apps/ios/project.yml").write_text("name: KiraStreamIOS\n")
            with self.assertRaisesRegex(ValueError, "shared-ios"):
                pr.check_target_readiness("ios", root)
            # macOS missing desktop-macos vs synthetic ready
            with self.assertRaisesRegex(ValueError, "desktop-macos"):
                pr.check_target_readiness("macos", root)
            (root / "apps/android/desktop-macos").mkdir(parents=True)
            (root / "apps/android/desktop-macos/build.gradle.kts").write_text("// macos\n")
            self.assertTrue(pr.check_target_readiness("macos", root))
            # Windows missing desktop-windows vs synthetic ready
            with self.assertRaisesRegex(ValueError, "desktop-windows"):
                pr.check_target_readiness("windows", root)
            (root / "apps/android/desktop-windows").mkdir(parents=True)
            (root / "apps/android/desktop-windows/build.gradle.kts").write_text("// windows\n")
            self.assertTrue(pr.check_target_readiness("windows", root))
            # Web requires a manifest with a non-empty build script.
            manifest = root / "apps/web/package.json"
            manifest.parent.mkdir(parents=True)
            with self.assertRaisesRegex(ValueError, r"missing apps/web/package\.json"):
                pr.check_target_readiness("web", root)
            for scripts in ({}, {"build": "   "}):
                with self.subTest(scripts=scripts):
                    manifest.write_text(json.dumps({"name": "@kirastream/web", "scripts": scripts}))
                    with self.assertRaisesRegex(ValueError, r"scripts\.build"):
                        pr.check_target_readiness("web", root)
            manifest.write_text(
                json.dumps({"name": "@kirastream/web", "scripts": {"build": "vite build"}})
            )
            self.assertTrue(pr.check_target_readiness("web", root))

    def test_windows_msi_checksum_without_fcntl(self):
        # A fresh interpreter also exercises imports that the suite has already cached.
        with tempfile.TemporaryDirectory() as tmp:
            artifact = Path(tmp) / "KiraStream-windows-v1.0.0-x64.msi"
            artifact.write_bytes(b"abc")
            result = subprocess.run(
                [sys.executable, "-B", "-c",
                 "import runpy, sys; sys.modules['fcntl'] = None; "
                 "runpy.run_module('platform_release', run_name='__main__')",
                 "sha256", str(artifact)],
                cwd=REPO_ROOT / ".agents/scripts", capture_output=True, text=True,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(pr.verify_sha256(artifact), hashlib.sha256(b"abc").hexdigest())

    def test_sha256_basename_verification_and_ipa_binary_xml_plist(self):
        with tempfile.TemporaryDirectory() as tmp:
            artifact = Path(tmp) / "KiraStream-ios-v0.1.0-unsigned.ipa"
            # Binary and XML plist verification
            for fmt in (plistlib.FMT_BINARY, plistlib.FMT_XML):
                with self.subTest(fmt=fmt):
                    plist_bytes = plistlib.dumps(
                        {"CFBundleShortVersionString": "0.1.0", "CFBundleVersion": "10"},
                        fmt=fmt,
                    )
                    with zipfile.ZipFile(artifact, "w") as zf:
                        zf.writestr("Payload/KiraStreamIOS.app/Info.plist", plist_bytes)
                    self.assertEqual(pr.verify_ipa_plist(artifact, "0.1.0", "10"), ("0.1.0", "10"))
                    with self.assertRaisesRegex(ValueError, "Info.plist mismatch"):
                        pr.verify_ipa_plist(artifact, "0.2.0", "10")
            # write_sha256 uses basename only
            digest, cpath = pr.write_sha256(artifact)
            recorded = cpath.read_text(encoding="utf-8")
            self.assertEqual(recorded, f"{digest}  KiraStream-ios-v0.1.0-unsigned.ipa\n")
            self.assertNotIn(tmp, recorded)
            self.assertEqual(pr.verify_sha256(artifact, expected_digest=digest), digest)
            with self.assertRaisesRegex(ValueError, "job output sha256 mismatch"):
                pr.verify_sha256(artifact, expected_digest="0" * 64)

    def test_publish_github_release_enforces_non_latest_and_protected_placeholder_fails(self):
        sha = "c" * 40
        with patch.object(pr, "run_cmd", return_value=_completed(0, "https://example.invalid/release")) as mock_cmd:
            pr.publish_github_release("ios-v0.1.0", sha, "ios-v0.1.0", "notes.txt", "a.ipa", "a.ipa.sha256")
            args = mock_cmd.call_args.args
            self.assertEqual(args[:4], ("gh", "release", "create", "ios-v0.1.0"))
            self.assertIn("--latest=false", args)
            self.assertIn("--target", args)
            self.assertEqual(args[args.index("--target") + 1], sha)
        for plat, mode in pr.PROTECTED_MODES.items():
            with self.subTest(plat=plat), self.assertRaisesRegex(RuntimeError, "禁止假绿灯"):
                pr.protected_placeholder_fail(plat, mode)

    def test_workflow_yaml_security_contracts_and_project_yml(self):
        ci_text = (REPO_ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("needs: [release-plan, pre-merge-gate, android-gate]", ci_text)
        android_rel = (REPO_ROOT / ".github/workflows/release-android.yml").read_text(encoding="utf-8")
        for secret_name in (
            "ANDROID_KEYSTORE_BASE64",
            "ANDROID_STORE_PASSWORD",
            "ANDROID_KEY_ALIAS",
            "ANDROID_KEY_PASSWORD",
            "ECS_HOST",
            "ECS_SSH_KEY",
        ):
            self.assertIn(secret_name, android_rel)

        proj_text = (REPO_ROOT / "apps/ios/project.yml").read_text(encoding="utf-8")
        self.assertIn('MARKETING_VERSION: "1.7.0"', proj_text)
        self.assertIn('CURRENT_PROJECT_VERSION: "1"', proj_text)
        self.assertIn('CFBundleShortVersionString: "$(MARKETING_VERSION)"', proj_text)
        self.assertIn('CFBundleVersion: "$(CURRENT_PROJECT_VERSION)"', proj_text)

        seen_concurrency = set()
        for plat, wf_path in NEW_WORKFLOWS.items():
            text = wf_path.read_text(encoding="utf-8")
            with self.subTest(platform=plat):
                # Triggered only by workflow_dispatch with typed inputs
                self.assertIn("workflow_dispatch:", text)
                self.assertNotIn("pull_request:", text)
                self.assertNotRegex(text, r"(?m)^  push:")
                self.assertIn("type: choice", text)
                self.assertIn("type: boolean", text)
                self.assertIn("type: string", text)
                # Unique concurrency group
                m_conc = re.search(r"group:\s*(\S+)", text)
                self.assertIsNotNone(m_conc)
                self.assertNotIn(m_conc.group(1), seen_concurrency)
                seen_concurrency.add(m_conc.group(1))
                # Top-level minimal permissions & no secrets: inherit
                self.assertRegex(text, r"(?m)^permissions:\n  contents: read\n")
                self.assertNotIn("secrets: inherit", text)
                for block in _run_blocks(text):
                    self.assertNotRegex(block, r"\$\{\{[^}]*\b(?:inputs|vars)\s*[.\[]",
                                        f"direct inputs/vars interpolation in {wf_path.name}")
                # Split jobs
                jobs_idx = text.index("\njobs:\n")
                jobs_body = text[jobs_idx + len("\njobs:\n"):]
                job_blocks = {}
                cur_name = None
                cur_lines = []
                for line in jobs_body.splitlines():
                    m_job = re.match(r"^  ([a-z0-9-]+):\s*$", line)
                    if m_job:
                        if cur_name:
                            job_blocks[cur_name] = "\n".join(cur_lines)
                        cur_name = m_job.group(1)
                        cur_lines = []
                    elif cur_name:
                        cur_lines.append(line)
                if cur_name:
                    job_blocks[cur_name] = "\n".join(cur_lines)
                self.assertIn("preflight", job_blocks)
                self.assertIn("publish-release", job_blocks)
                # preflight has actions: read and NO environment:
                pre_blk = job_blocks["preflight"]
                self.assertNotIn("environment:", pre_blk)
                self.assertIn("actions: read", pre_blk)
                self.assertIn("timeout-minutes:", pre_blk)
                # Every job has timeout-minutes; every non-preflight job needs preflight
                for jname, jblk in job_blocks.items():
                    self.assertIn("timeout-minutes:", jblk, f"{wf_path.name}:{jname} missing timeout-minutes")
                    if jname != "preflight":
                        self.assertRegex(jblk, r"needs:\s*(?:\[[^\]]*preflight|preflight\b)")
                # publish-release double guard + TOCTOU recheck + verify-sha256 + contents: write
                pub_blk = job_blocks["publish-release"]
                self.assertIn("github.ref == 'refs/heads/main'", pub_blk)
                self.assertIn("needs.preflight.outputs.publish_release == 'true'", pub_blk)
                self.assertIn("contents: write", pub_blk)
                self.assertIn("recheck-publish", pub_blk)
                self.assertIn("verify-sha256", pub_blk)
                self.assertIn("--expected", pub_blk)
                # Protected placeholder job double guard + environment + protected-placeholder
                prot_jobs = [k for k, v in job_blocks.items() if "environment:" in v]
                self.assertEqual(len(prot_jobs), 1)
                prot_blk = job_blocks[prot_jobs[0]]
                self.assertIn(f"environment: {pr.PROTECTED_ENVS[plat]}", prot_blk)
                self.assertIn("needs.preflight.outputs.allow_protected == 'true'", prot_blk)
                self.assertIn("github.ref == 'refs/heads/main'", prot_blk)
                self.assertIn("protected-placeholder", prot_blk)
                # Toolchain pins per platform
                if plat in ("ios", "macos", "windows"):
                    self.assertIn('java-version: "17"', text)
                    self.assertIn('gradle-version: "8.10.2"', text)
                if plat == "macos":
                    self.assertIn("-Pkirastream.desktopOnly=true", text)
                    self.assertIn(":desktop-macos:packageDmg", text)
                    self.assertNotIn("e.g. 0.1.0", text)
                if plat == "windows":
                    self.assertIn("shell: bash", text)
                    self.assertIn("actions/setup-python@v5", text)
                    self.assertIn("-Pkirastream.desktopOnly=true", text)
                    self.assertIn(":desktop-windows:packageMsi", text)
                    self.assertNotIn("e.g. 0.1.0", text)
                if plat == "web":
                    self.assertIn('node-version: "22"', text)

    def test_makefile_wiring_delivery_check_and_docs_cross_links(self):
        makefile = (REPO_ROOT / "Makefile").read_text(encoding="utf-8")
        self.assertIn("test_platform_release.py", makefile)
        # delivery_check still passes when ONLY the 3 core environments exist
        self.assertEqual(set(delivery_check.ENVS), {"delivery-control", "android-production", "ecs-production"})
        # Docs existence and cross-links
        guide = REPO_ROOT / "docs/guidance/multi-platform-release.md"
        self.assertTrue(guide.is_file())
        guide_text = guide.read_text(encoding="utf-8")
        for ref in re.findall(r"(?:\.github/workflows/[a-z0-9-]+\.yml|\.agents/scripts/[a-z0-9_]+\.py)", guide_text):
            self.assertTrue((REPO_ROOT / ref).is_file(), f"broken doc reference: {ref}")
        for marker in ("v1.5.1", "v1.4.0", "desktop-macos/build.gradle.kts#L206", "desktop-windows"):
            self.assertIn(marker, guide_text)
        for doc_name in ("production-deploy.md", "push-delivery.md"):
            doc_text = (REPO_ROOT / "docs/guidance" / doc_name).read_text(encoding="utf-8")
            self.assertIn("multi-platform-release.md", doc_text)


if __name__ == "__main__":
    unittest.main()
