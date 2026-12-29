"""CI planning and repository invariants, without network or production writes."""
from contextlib import contextmanager
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import ci_changes as ci
import ci_graph as graph

ROOT = Path(__file__).resolve().parents[2]
ANDROID = ROOT / "apps/android"
PR = "pull_request"


def git(*args, data=None):
    return subprocess.check_output(["git", *args], input=data, stderr=subprocess.DEVNULL).decode().strip()


def commit():
    git("add", "-A")
    git("commit", "-qm", "snapshot")
    return git("rev-parse", "HEAD")


def put(name, data="sample\n"):
    target = Path(name)
    target.parent.mkdir(exist_ok=True, parents=True)
    target.write_text(data, encoding="utf-8")


@contextmanager
def repository():
    with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull,
                                                          GIT_CONFIG_NOSYSTEM="1"):
        old = Path.cwd()
        try:
            os.chdir(tmp)
            git("init", "-q", "-b", "main")
            git("config", "user.name", "Tester")
            git("config", "user.email", "tester@example.org")
            for name in graph.BUILD_INPUTS:
                put("apps/android/" + name, (ANDROID / name).read_text())
            yield commit()
        finally:
            os.chdir(old)


class Impact(unittest.TestCase):
    def check(self, paths, expected, event=PR):
        result = ci.impact(paths, event)
        self.assertEqual(set(result["required"]), set(expected.split()), paths)
        self.assertFalse(result["blocked"], paths)
        self.assertEqual(set(result["reasons"]), set(ci.TARGETS))
        for name in ci.TARGETS:
            self.assertTrue(result["reasons"][name])
        return result

    def test_v1a_v1c_v2c_specific_rules_beat_extension(self):
        for path, expected in (
            ("docs/guidance/local-verification.md", ""),
            ("specs/archive/foo/.spec-receipt.json", ""),
            ("services/api/main.go", "go"),
            ("apps/admin/src/app.tsx", "ts"),
            ("packages/shared-types/src/api.ts", "ts"),
            ("package-lock.json", "ts"),
            ("tsconfig.base.json", "ts"),
            ("apps/android/app/src/main/View.kt", "android"),
            ("apps/android/app/README.md", "android"),
            ("apps/ios/README.md", "ios"),
            ("apps/android/shared-ios/src/iosMain/File.kt", "ios"),
            ("apps/android/desktop-windows/native/x.cpp", "windows"),
            ("apps/android/desktop-macos/licenses/LGPL.txt", "macos"),
            ("docs/api/openapi.yaml", "go ts android ios macos windows"),
            ("packages/brand/sync_brand_icons.py", "go ts android ios macos windows"),
        ):
            with self.subTest(path=path):
                self.check([path], expected)
        self.check(["apps/admin/src/app.tsx", "services/api/db.go"], "go ts")
        self.check(["apps/android/desktop-windows/src/main/Main.kt"], "go ts windows", "push")
        self.check(["apps/web/src/App.tsx"], "ts")
        self.check(["apps/web/package.json"], "ts")
        self.check(["apps/web/Dockerfile"], "ts")
        self.assertTrue(ci.impact([".github/workflows/ci-unregistered.yml"], PR)["unknown_paths"])

    def test_v2b_unknown_roots_cannot_hide_under_document_extensions(self):
        for path in ("unregistered/README.md", "apps/other/README.md", "apps/macos/main.swift",
                     "apps/android/other/README.rst", "packages/new/README.md", "services/new/main.go"):
            for event in (PR, "push"):
                with self.subTest(path=path, event=event):
                    plan = ci.impact([path], event)
                    self.assertEqual(plan["unknown_paths"], [path])
                    self.assertEqual(plan["required"], ci.TARGETS)
                    self.assertIn("unregistered paths", plan["blocked"])

    def test_delivery_control_cannot_be_registered_with_product_changes(self):
        for control, wanted in (
            (".github/workflows/release-android.yml", "go ts android"),
            (".agents/scripts/release.py", "go ts android"),
            (".github/workflows/release-ios.yml", "go ts ios"),
            (".github/workflows/release-windows.yml", "go ts windows"),
            (".github/workflows/release-macos.yml", "go ts macos"),
            (".agents/scripts/platform_release.py", "go ts ios windows macos"),
            (".agents/scripts/delivery_controller.py", "go ts"),
            (".agents/scripts/spec_verify.py", "go ts"),
            (".github/workflows/delivery.yml", "go ts"),
        ):
            with self.subTest(control=control):
                self.check([control], wanted)
                self.assertTrue(ci.mixed_control([control, "services/api/a.go"]))
                self.assertTrue(ci.mixed_control([control, "apps/ios/README.md"]))
                self.assertFalse(ci.mixed_control([control, "docs/guidance/ci.md", "specs/archive/x/spec.md"]))
        self.assertFalse(ci.mixed_control([".agents/scripts/ci_graph.py", "apps/android/settings.gradle.kts"]))
        self.assertTrue(ci.mixed_control([".agents/scripts/ci_graph.py", "apps/android/app/other.gradle.kts"]))

    def test_archive_namespace_aliases_do_not_bypass_review(self):
        import spec_verify
        for path in ("specs/Capabilities/play/rules/old.md", "specs/Archive/demo/spec.md",
                     "Specs/archive/demo/spec.md", "specs/capabilities", "specs/archive", "specs"):
            with self.subTest(path=path), repository() as base:
                put(path)
                put("services/api/a.go")
                head = commit()
                plan = ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=base, PR_HEAD_SHA=head))
                self.assertTrue(plan["spec_check"])
                with self.assertRaises(ValueError):
                    spec_verify.verify_objects(base, head)
        self.assertFalse(ci.touches_archive(["specs/archived/readme.md", "specs/changes/id/spec.md"]))

    def test_v5a_v5b_consumer_routes_and_source_sets(self):
        prefix = "apps/android/core-music/src/"
        for source, pr, push in (
            ("commonMain", "android windows macos", "ios android windows macos"),
            ("commonTest", "android windows macos", "ios android windows macos"),
            ("jvmCommonTest", "android windows macos", "android windows macos"),
            ("jvmCommonMain", "android windows macos", "android windows macos"),
            ("androidMain", "android", "android"),
            ("desktopTest", "android windows macos", "android windows macos"),
            ("desktopMain", "android windows macos", "android windows macos"),
            ("iosMain", "ios", "ios"),
            ("nativeTest", "ios", "ios"),
        ):
            with self.subTest(source=source):
                for event, expected in ((PR, pr), ("push", "go ts " + push)):
                    reasons = self.check([prefix + source + "/Test.kt"], expected, event)["reasons"]
                    for target in ("windows", "macos"):
                        if target in expected:
                            self.assertIn("core-music -> desktop-shared -> desktop-" + target, str(reasons[target]))
                            self.assertIn(source, str(reasons[target]))
        self.check(["apps/android/desktop-shared/src/test/X.kt"], "windows macos")
        routes = graph.consumers("core-common", graph.ALL)
        self.assertRegex(routes["android"], r"core-common -> core-(anime|music) -> app")
        self.assertEqual(routes["ios"], "core-common -> shared-ios")
        for module in ("desktop-windows", "desktop-shared", "app", "shared-ios"):
            with self.subTest(module=module), patch.dict(graph.DEPENDENCIES, {module: ()}):
                with self.assertRaises(ValueError):
                    graph.consumers("core-music", graph.ALL)

    def test_reviewed_gradle_declarations(self):
        settings = (ANDROID / "settings.gradle.kts").read_text()
        included = re.findall(r'":([a-z-]+)"', settings)
        self.assertCountEqual(included, graph.DEPENDENCIES)
        self.assertRegex(settings, r'if \(!desktopOnly\) \{\s+include\(":app", ":shared-ios"\)')
        for module, deps in graph.DEPENDENCIES.items():
            text = (ANDROID / module / "build.gradle.kts").read_text()
            self.assertEqual(set(re.findall(r'project\(":(.+?)"\)', text)), set(deps))
            if module in graph.CORE:
                for source, parent in (("androidMain", "jvmCommonMain"), ("desktopMain", "jvmCommonMain"),
                                       ("desktopTest", "jvmCommonTest"), ("androidUnitTest", "jvmCommonTest")):
                    self.assertRegex(text, rf'named\("{source}"\) \{{\s+dependsOn\({parent}\)')
                for target in ("androidTarget", 'jvm("desktop")', "iosArm64()", "iosSimulatorArm64()"):
                    self.assertIn(target, text)
        for name, blob in graph.BUILD_INPUTS.items():
            self.assertEqual(git("hash-object", str(ANDROID / name)), blob,
                             "Review Gradle inputs and update the registered graph before enabling skips: " + name)

    def test_v6a_build_inputs_and_graph_drift(self):
        for path in ("settings.gradle.kts", "build.gradle.kts", "gradle/libs.versions.toml", "gradle.properties"):
            self.check(["apps/android/" + path], "android ios windows macos")
        self.check(["apps/android/desktop-windows/build.gradle.kts"], "android windows macos")
        self.check(["apps/android/desktop-windows/build.gradle.kts"], "go ts android ios windows macos", "push")
        with repository() as base:
            self.assertTrue(graph.reviewed_tree(base))
            for action in ("dynamic", "removed", "new", "source", "cycle", "settings"):
                with self.subTest(action=action):
                    git("switch", "-qc", "test/" + action, base)
                    if action == "removed":
                        Path("apps/android/core-common/build.gradle.kts").unlink()
                    else:
                        name = {
                            "dynamic": "desktop-windows/build.gradle.kts",
                            "new": "extra/build.gradle.kts",
                            "source": "core-anime/src/newMain/Foo.kt",
                            "cycle": "core-common/build.gradle.kts",
                            "settings": "settings.gradle.kts",
                        }[action]
                        put("apps/android/" + name, 'implementation(project(":core-anime"))\n')
                    head = commit()
                    self.assertFalse(graph.reviewed_tree(head))
                    result = ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=base, PR_HEAD_SHA=head))
                    self.assertTrue(all(result[k] for k in ci.TARGETS if k != "ios"))
                    self.assertIn("Gradle", result["reason"])
                    put("docs/ok.md")
                    next_head = commit()
                    self.assertTrue(ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=head, PR_HEAD_SHA=next_head))["blocked"])

    def test_v6b_replay_historical_diffs(self):
        # Freeze the paths, including deleted files. The tests also run from a shallow checkout.
        for number, expected, count in ((80, "ios", 50), (85, "android windows macos go ts", 87),
                                        (86, "android windows macos", 117)):
            paths = (ROOT / f".agents/scripts/ci_fixtures/pr{number}.txt").read_text().splitlines()
            self.assertEqual(len(paths), count)
            self.check(paths, expected)

    def test_v2a_v2c_v6a_full_diff_and_shadow(self):
        with repository() as base:
            put("docs/api/openapi.yaml")
            put("apps/android/desktop-shared/src/main/A.kt")
            mid = commit()
            git("mv", "docs/api/openapi.yaml", "docs/资料 \n<abc>.md")
            head = commit()
            result = ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=mid, PR_HEAD_SHA=head))
            self.assertEqual(set(result["required"]), set(ci.TARGETS))
            self.assertNotIn("<abc>", result["reason"])
            self.assertIn("openapi", result["reason"].lower())
            for i in range(300):
                put(f".agents/note-{i}.md")
            destination = "apps/android/desktop-windows/src/main/B.kt"
            Path(destination).parent.mkdir(parents=True)
            git("mv", "apps/android/desktop-shared/src/main/A.kt", destination)
            moved = commit()
            with patch.object(ci, "ROLLOUT", "filter"):
                result = ci.detect_ci(dict(EVENT_NAME="push", PUSH_BEFORE=head, PUSH_SHA=moved))
                self.assertEqual(result["count"], 302)
                self.assertTrue(result["macos"])
                self.assertFalse(result["android"])
            put("docs/only.md")
            docs = commit()
            event = dict(EVENT_NAME=PR, PR_BASE_SHA=moved, PR_HEAD_SHA=docs)
            for phase in ("shadow", "verify", "filter"):
                with patch.object(ci, "ROLLOUT", phase):
                    result = ci.detect_ci(event)
                    for key in ("go", "ts", "windows", "macos"):
                        self.assertEqual(result[key], phase != "filter")
                    self.assertFalse(result["android"])
                    self.assertIn(moved, result["reason"])
                    self.assertIn(docs, result["reason"])

    def test_v2a_multiple_merge_bases_corrupt_git_output_and_shallow(self):
        with repository() as base:
            put("docs/left.md")
            left = commit()
            git("switch", "-qc", "side", base)
            put("docs/right.md")
            right = commit()
            tree = git("rev-parse", "HEAD^{tree}")
            a = git("commit-tree", tree, "-p", left, "-p", right, "-m", "first")
            b = git("commit-tree", tree, "-p", right, "-p", left, "-m", "second")
            self.assertEqual(len(git("merge-base", "--all", a, b).splitlines()), 2)
            result = ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=a, PR_HEAD_SHA=b))
            self.assertTrue(result["blocked"])
            Path(".git/shallow").write_text(base + "\n")
            result = ci.detect_ci(dict(EVENT_NAME=PR, PR_BASE_SHA=base, PR_HEAD_SHA=right))
            self.assertTrue(result["blocked"])
            self.assertIn("shallow", result["reason"])
        for data in ("partial", "x\0unclosed", "x\0\0", "/absolute\0", "missing/../name\0", "a\0a\0"):
            with self.subTest(data=data), self.assertRaises(ValueError):
                ci.path_records(data)

    def test_v7a_binary_and_kmp_checks_are_independent(self):
        with repository():
            script = ROOT / ".agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh"
            check = Path(script.relative_to(ROOT))
            check.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(script, check)
            for extension in ("DLL", "eXe", "msi", "lib"):
                name = "docs/资料 \nfile." + extension
                put(name)
                git("add", "--", name)
                proc = subprocess.run([sys.executable, "-B", str(ROOT / ".agents/scripts/ci_changes.py"),
                                       "binaries"], capture_output=True)
                self.assertNotEqual(proc.returncode, 0)
                self.assertNotIn(b"file.", proc.stderr)
                git("rm", "-qf", "--", name)
            ci.check_binaries()
            self.assertEqual(subprocess.run(["bash", check], capture_output=True).returncode, 0)
            put("apps/android/core-anime/build.gradle.kts", 'api(project(":core-music"))\n')
            self.assertNotEqual(subprocess.run(["bash", check], capture_output=True).returncode, 0)


if __name__ == "__main__":
    unittest.main()
