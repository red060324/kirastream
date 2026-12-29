"""Native workflow invariants, actual Gradle result format, and cleanup on failure."""
from contextlib import redirect_stdout
import io
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

import ci_evidence as evidence
import ci_macos
import ci_results
from test_ci_split import WORKFLOWS, REPO_ROOT, parse_yaml_subset, validate_ci_ios_yaml

IOS = validate_ci_ios_yaml((WORKFLOWS / "ci-ios.yml").read_text())
CI = parse_yaml_subset((WORKFLOWS / "ci.yml").read_text())


def validate_native(name, text):
    tree = parse_yaml_subset(text)
    if (tree.get("run-name") != IOS["run-name"] or tree.get("permissions") != {"contents": "read"}
            or tree.get("name") != "KiraStream " + {"ios": "iOS", "macos": "macOS", "windows": "Windows"}[name] + " CI"
            or any(word in text for word in ("secrets", "environment:", "continue-on-error:", "upload-artifact",
                                              "contents: write", "skipNativePrep", "signingIdentity"))):
        raise ValueError("unsafe execution or incorrect identity")
    expected_concurrency = {k: v.replace("ci-ios-", "ci-" + name + "-") for k, v in IOS["concurrency"].items()}
    if tree.get("concurrency") != expected_concurrency:
        raise ValueError("incorrect cancellation scope")
    jobs = tree["jobs"]
    if name == "ios":
        validate_ci_ios_yaml(text)
        job = jobs["ios-gate"]
    else:
        if tree["on"] != {
                "push": {"branches": ["main"]},
                "pull_request": {"branches": ["main"], "types": IOS["on"]["pull_request"]["types"]},
                "workflow_dispatch": IOS["on"]["workflow_dispatch"]}:
            raise ValueError("desktop metadata events or path window")
        job = jobs[name + "-desktop-gate"]
        changes = jobs["changes"]
        if (changes.get("runs-on") != "ubuntu-latest" or changes.get("name") != evidence.DESKTOP_DETECT
                or "if" in changes or changes.get("outputs") != {"native": "${{ steps.detect.outputs." + name + " }}"}
                or changes.get("steps") != CI["jobs"]["changes"]["steps"][:3]
                or job.get("needs") != ["changes"]
                or job.get("if") != "github.event_name == 'workflow_dispatch' || needs.changes.outputs.native != 'false'"):
            raise ValueError("untrusted or conditional desktop detection")
    expected, runner, required = evidence.NATIVES[name]
    steps = job["steps"]
    if (job.get("name") != expected or job.get("runs-on") != runner or not job.get("timeout-minutes")
            or any("permissions" in j for j in jobs.values()) or any("if" in s for s in steps[:-1])
            or steps[0].get("with") != {"persist-credentials": "false", "fetch-depth": "0"}
            or steps[1].get("name") != "Check original main commit ${{ inputs.repair_sha }}"
            or steps[1].get("env") != {"REPAIR_SHA": "${{ inputs.repair_sha }}"}
            or not steps[1].get("run", "").endswith("-B .agents/scripts/ci_changes.py repair")):
        raise ValueError("unsafe runner, checkout or backfill")
    if steps[-1].get("if") != ("always()" if name == "windows" else None):
        raise ValueError("native cleanup not guaranteed")
    for title in required:
        if [s.get("name") for s in steps].count(title) != 1:
            raise ValueError("missing named evidence: " + title)
    commands = "\n".join(s.get("run", "") for s in steps)
    for item in ("ci_results.py " + name + " --fresh", "ci_results.py " + name + "\n"):
        if item not in commands:
            raise ValueError("missing report verification")
    if name == "ios":
        markers = ("simctl create", "trap cleanup EXIT", "simctl delete")
    else:
        markers = ("-Pkirastream.desktopOnly=true", ":core-common:desktopTest", ":core-anime:desktopTest",
                   ":core-music:desktopTest", ":desktop-shared:test", f":desktop-{name}:test")
        if name == "windows":
            markers += ("prepareWindowsNativeResources", "WebView2Loader.dll", "WindowsWebView2RealIntegrationTest",
                        '"-Dkira.runRealWebView2Test=true"', "ci_results.py webview2", "packageWindowsPortableZip",
                        ":desktop-windows:packageMsi", "--smoke-check", "KIRA_WINDOWS_SMOKE_PASSED",
                        "hashesBefore", "DisplayVersion", "taskkill.exe", "/T /F", '"/x"', "Remove-Item")
        else:
            markers += ("test \"$(uname -m)\" = arm64", ":desktop-macos:buildMacosSwiftBridge",
                        ":desktop-macos:packageDmg", "python3 -B .agents/scripts/ci_macos.py")
    for marker in markers:
        if marker not in commands:
            raise ValueError("missing native check " + marker)


class NativeWorkflow(unittest.TestCase):
    def test_v3b_v4a_workflows_and_control_mutations(self):
        for host in ("windows", "macos", "ios"):
            raw = (WORKFLOWS / f"ci-{host}.yml").read_text()
            validate_native(host, raw)
            mutations = [
                ("contents: read", "contents: write"),
                ("persist-credentials: false", "persist-credentials: true"),
                ("ready_for_review]", "ready_for_review, edited]"),
                ("github.run_id", "github.ref"),
                ("PR {0} {1} {2}", "PR {0} {1} {2} "),
                ("ci_changes.py repair", "ci_changes.py ci"),
                ("--fresh", "--old"),
            ]
            if host != "ios":
                mutations += [
                    ("needs.changes.outputs.native != 'false'", "needs.changes.outputs.native == 'false'"),
                    ("-Pkirastream.desktopOnly=true", "-Pkirastream.desktopOnly=false"),
                    ("  push:\n", "  push:\n    paths: [docs/**]\n"),
                    (":core-music:desktopTest", ""),
                    (":desktop-shared:test", ""),
                ]
            mutations += {
                "windows": [('"/x"', '"/z"'), ("taskkill.exe", "Write-Host"), ("if: always()", "if: success()"),
                            (":desktop-windows:packageMsi", ":desktop-windows:assemble"),
                            ("ci_results.py webview2", "ci_results.py windows")],
                "macos": [("buildMacosSwiftBridge", "nothing"), ("ci_macos.py", "skip.py"),
                          (":desktop-macos:packageDmg", "assemble")],
                "ios": [("simctl delete", "echo"), ("trap cleanup EXIT", "true")],
            }[host]
            for old, new in mutations:
                with self.subTest(host=host, mutation=old):
                    self.assertIn(old, raw)
                    with self.assertRaises(ValueError):
                        validate_native(host, raw.replace(old, new))

    def test_v5b_no_source_skipped_stale_or_failed_test_cannot_pass(self):
        for platform in ("ios", "android", "windows", "macos", "webview2"):
            with self.subTest(platform=platform), tempfile.TemporaryDirectory() as tmp, redirect_stdout(io.StringIO()):
                root = Path(tmp)
                ci_results.verify(platform, root, fresh=True)
                files = []
                for module, task, markers in ci_results.suites(platform):
                    folder = root / module / "build/test-results" / task
                    folder.mkdir(parents=True)
                    report = ET.Element("testsuite")
                    for name, method in markers:
                        source = list((REPO_ROOT / "apps/android" / module / "src").rglob(name + ".kt"))
                        self.assertEqual(len(source), 1, name)
                        self.assertIn(method, source[0].read_text())
                        ET.SubElement(report, "testcase", classname="io.github." + name, name=method)
                    file = folder / "TEST-class.xml"
                    ET.ElementTree(report).write(file)
                    files.append(file)
                ci_results.verify(platform, root)
                with self.assertRaises(ValueError):
                    ci_results.verify(platform, root, fresh=True)
                for file in files:
                    content = file.read_bytes()
                    file.unlink()
                    with self.assertRaises(ValueError):
                        ci_results.verify(platform, root)
                    for reason in ("skipped", "failure", "error"):
                        xml = ET.fromstring(content)
                        ET.SubElement(xml[0], reason)
                        ET.ElementTree(xml).write(file)
                        with self.assertRaises(ValueError):
                            ci_results.verify(platform, root)
                    file.write_bytes(content)

    def test_v4a_dmg_must_have_unique_artifacts_real_libraries_and_licenses(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app = root / "KiraStream.app"
            files = app / "Contents/app/resources"
            for name in ("bridge", "libmpv", "licenses"):
                (files / name).mkdir(parents=True)
            (app / "Contents/MacOS").mkdir()
            (app / "Contents/MacOS/KiraStream").write_bytes(b"exe")
            for name in ci_macos.BRIDGE:
                (files / "bridge" / name).write_bytes(b"bridge")
            for name in ci_macos.LICENSES:
                (files / "licenses" / name).write_bytes(b"license")
                (root / name).write_bytes(b"license")
            for name in ("libmpv", *[str(n) for n in range(17)]):
                (files / "libmpv" / (name + ".dylib")).write_bytes(b"lib")
            with patch("subprocess.check_output", side_effect=lambda args, **kw: (
                    "arm64" if args[0] == "lipo" else "@rpath/libkira_swift_core.dylib")):
                ci_macos.validate_app(app, root)
                for path in ("bridge/libkira_jni_bridge.dylib", "libmpv/4.dylib", "licenses/LGPL-2.1.txt"):
                    target = files / path
                    original = target.read_bytes()
                    target.unlink()
                    with self.assertRaises(ValueError):
                        ci_macos.validate_app(app, root)
                    target.write_bytes(original)
            with patch("subprocess.check_output", return_value="x86_64"), self.assertRaises(ValueError):
                ci_macos.validate_app(app, root)
            (root / "one.dmg").touch()
            with self.assertRaises(ValueError):
                ci_macos.one_file(root, "*.dmg")
            for name in ("one", "two"):
                (root / (name + ".dmg")).write_bytes(b"dmg")
            with self.assertRaises(ValueError):
                ci_macos.one_file(root, "*.dmg")

    def test_v4a_dmg_detaches_even_on_interrupt(self):
        with patch("subprocess.run", return_value=SimpleNamespace(returncode=1)) as run, \
                patch.object(Path, "is_mount", return_value=True):
            with self.assertRaises(KeyboardInterrupt), ci_macos.mounted(Path("input.dmg")) as directory:
                raise KeyboardInterrupt()
            self.assertFalse(directory.exists())
            self.assertEqual([c.args[0][1] for c in run.call_args_list], ["attach", "detach", "detach"])
            self.assertIn("-force", run.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
