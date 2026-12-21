"""Regression for a caller silently dropping production environment inputs."""
from pathlib import Path
import re
import subprocess
import textwrap
import unittest

from delivery_check import ENVS


WORKFLOWS = Path(__file__).resolve().parents[2] / ".github/workflows"
KEYS = ENVS["android-production"]


def check_contract(ci, release):
    before, publish = ci.split("\n  publish:\n")
    if "secrets." in before or "secrets: inherit" in ci:
        raise ValueError("unexpected credential scope")
    _, mapping = publish.split("\n    secrets:\n")
    expected = {f"      {k}: ${{{{ secrets.{k} }}}}" for k in KEYS}
    if sorted(mapping.splitlines()) != sorted(expected):
        raise ValueError("release input mismatch")
    declaration = release.split("  workflow_call:\n    secrets:\n")[1].split("\n\n")[0]
    declared = re.findall(r"^      (\w+):\n        required: true$", declaration, re.M)
    if sorted(declared) != sorted(KEYS):
        raise ValueError("workflow input mismatch")


class ReleaseInputsTest(unittest.TestCase):
    def setUp(self):
        self.ci = (WORKFLOWS / "ci.yml").read_text()
        self.release = (WORKFLOWS / "release-android.yml").read_text()

    def test_only_main_passes_named_inputs_after_checks(self):
        check_contract(self.ci, self.release)
        publish = self.ci.split("\n  publish:\n")[1]
        self.assertIn("if: github.event_name == 'push' && github.ref == 'refs/heads/main'", publish)
        self.assertIn("needs: [release-plan, pre-merge-gate, android-gate]", publish)
        self.assertIn("uses: ./.github/workflows/release-android.yml", publish)
        preflight, job = self.release.split("\n  release:\n")
        self.assertNotIn("secrets.", preflight)
        self.assertNotIn("environment:", preflight)
        self.assertIn("needs: preflight\n    environment: android-production", job)
        self.assertIn("if: needs.preflight.outputs.ship == 'true'", job)

    def test_reject_removed_or_miswired_input(self):
        for key in KEYS:
            with self.subTest(key=key), self.assertRaises(ValueError):
                check_contract(self.ci.replace("secrets."+key, "secrets.OTHER"), self.release)
            with self.subTest(key=key), self.assertRaises(ValueError):
                check_contract(self.ci, self.release.replace(key+":\n        required: true", key+":\n        required: false"))

    def test_run_actual_precheck_with_each_input_missing(self):
        check, rest = self.release.split("      - name: Check release inputs\n")[1].split("      - ", 1)
        self.assertIn("Test and sign APK", rest)
        self.assertIn("if: steps.plan.outputs.ready == 'true'", check)
        env, script = check.split("        run: |\n")
        for key in KEYS:
            self.assertIn(f"{key}: ${{{{ secrets.{key} }}}}", env)
        for resume in ("true", "false"):
            for missing in [None, *sorted(KEYS)]:
                values = {k: "fixture" for k in KEYS if k != missing}
                result = subprocess.run(["bash", "-c", textwrap.dedent(script)],
                                        env=dict(values, RESUME=resume), capture_output=True)
                allowed = missing is None or resume == "true" and missing.startswith("ANDROID_")
                self.assertEqual(result.returncode == 0, allowed, (resume, missing))
                self.assertNotIn(b"fixture", result.stdout + result.stderr)
