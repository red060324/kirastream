"""Offline pure-stdlib regression suite for multi-platform CI split & workflow contracts."""
import ast
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest

import android_notes
import ci_changes
import ci_graph
import delivery as d

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = REPO_ROOT / ".github/workflows"


def tracked_files(root):
    raw = subprocess.check_output(["git", "ls-files", "-z"], cwd=root)
    return [part.decode("utf-8") for part in raw.split(b"\0") if part]


def _strip_yaml_comment(line):
    in_single = False
    in_double = False
    i = 0
    while i < len(line):
        ch = line[i]
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            if i == 0 or line[i - 1] != "\\":
                in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if i == 0 or line[i - 1].isspace():
                return line[:i].rstrip()
        i += 1
    return line.rstrip()


def _unquote(scalar):
    s = scalar.strip()
    if len(s) >= 2 and s[0] == s[-1] and s[0] in ("'", '"'):
        return s[1:-1]
    return s


def _parse_inline_list(text):
    inner = text.strip()[1:-1].strip()
    if not inner:
        return []
    return [_unquote(part) for part in inner.split(",")]


def parse_yaml_subset(text):
    """Strict pure-stdlib indentation-tree parser for GitHub Actions workflow YAML."""
    raw_lines = text.splitlines()
    entries = []
    idx = 0
    while idx < len(raw_lines):
        raw = raw_lines[idx]
        if not raw.strip() or raw.lstrip().startswith("#"):
            idx += 1
            continue
        indent = len(raw) - len(raw.lstrip(" "))
        if raw[indent:].startswith("\t"):
            raise ValueError(f"Tab indentation forbidden at line {idx + 1}")
        cleaned = _strip_yaml_comment(raw)
        if not cleaned.strip():
            idx += 1
            continue
        entries.append((idx + 1, indent, cleaned[indent:]))
        idx += 1

    def parse_block(pos, min_indent):
        if pos >= len(entries) or entries[pos][1] < min_indent:
            return None, pos
        base_indent = entries[pos][1]
        is_list = entries[pos][2].startswith("- ") or entries[pos][2] == "-"
        if is_list:
            items = []
            while pos < len(entries) and entries[pos][1] == base_indent:
                lineno, ind, body = entries[pos]
                if not (body.startswith("- ") or body == "-"):
                    break
                rest = body[2:].strip() if body.startswith("- ") else ""
                pos += 1
                if not rest:
                    val, pos = parse_block(pos, base_indent + 1)
                    items.append(val)
                elif ":" in rest and not rest.startswith(("'", '"')) and not rest.startswith("${{"):
                    k, _, v = rest.partition(":")
                    key = _unquote(k)
                    v = v.strip()
                    item = {}
                    if v in ("|", ">", ">-", "|-"):
                        block_lines = []
                        while pos < len(entries) and entries[pos][1] > base_indent:
                            block_lines.append((entries[pos][1], entries[pos][2]))
                            pos += 1
                        item[key] = _fold_block(v, block_lines)
                    elif v.startswith("[") and v.endswith("]"):
                        item[key] = _parse_inline_list(v)
                    elif v == "":
                        nested, pos = parse_block(pos, base_indent + 2)
                        item[key] = nested
                    else:
                        item[key] = _unquote(v)
                    if pos < len(entries) and entries[pos][1] > base_indent:
                        extra, pos = parse_block(pos, base_indent + 1)
                        if isinstance(extra, dict):
                            if key in extra:
                                raise ValueError(f"Duplicate step key {key!r} at line {lineno}")
                            item.update(extra)
                    items.append(item)
                else:
                    items.append(_unquote(rest))
            return items, pos

        mapping = {}
        while pos < len(entries) and entries[pos][1] == base_indent:
            lineno, ind, body = entries[pos]
            if body.startswith("- "):
                break
            if ":" not in body:
                raise ValueError(f"Expected mapping key at line {lineno}: {body!r}")
            k, _, v = body.partition(":")
            key = _unquote(k)
            if key in mapping:
                raise ValueError(f"Duplicate YAML key {key!r} at line {lineno}")
            v = v.strip()
            pos += 1
            if v in ("|", ">", ">-", "|-"):
                block_lines = []
                while pos < len(entries) and entries[pos][1] > base_indent:
                    block_lines.append((entries[pos][1], entries[pos][2]))
                    pos += 1
                mapping[key] = _fold_block(v, block_lines)
            elif v.startswith("[") and v.endswith("]"):
                mapping[key] = _parse_inline_list(v)
            elif v == "{}":
                mapping[key] = {}
            elif v == "":
                if pos < len(entries) and entries[pos][1] > base_indent:
                    val, pos = parse_block(pos, base_indent + 1)
                    mapping[key] = val
                else:
                    mapping[key] = None
            else:
                mapping[key] = _unquote(v)
        return mapping, pos

    def _fold_block(style, block_lines):
        if not block_lines:
            return ""
        min_ind = min(ind for ind, _ in block_lines)
        lines = [(" " * (ind - min_ind)) + txt for ind, txt in block_lines]
        if style.startswith(">"):
            return " ".join(s.strip() for s in lines)
        return "\n".join(lines)

    tree, end = parse_block(0, 0)
    if end != len(entries):
        raise ValueError(f"Unparsed YAML trailing content at line {entries[end][0]}")
    if not isinstance(tree, dict):
        raise ValueError("Top-level workflow YAML must be a mapping")
    return tree


BOUNDARY_COMMAND = "bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh"


def required_steps(job, allow_conditions=False):
    if "if" in job or "permissions" in job or "continue-on-error" in job:
        raise ValueError("required job cannot be conditional, override permissions or ignore failure")
    steps = job.get("steps") or []
    if not steps or any("continue-on-error" in s or ("if" in s and not allow_conditions) for s in steps):
        raise ValueError("missing, skipped or non-blocking steps in required job")
    return steps


def validate_ci_ios_yaml(text):
    if "secrets." in text or "secrets: inherit" in text:
        raise ValueError("ci-ios.yml must not reference secrets")
    tree = parse_yaml_subset(text)
    if tree.get("name") != "KiraStream iOS CI":
        raise ValueError("unexpected workflow name")
    run_name = tree.get("run-name") or ""
    expected_run_name = (
        "${{ github.event_name == 'pull_request' && "
        "format('PR {0} {1} {2}', github.event.pull_request.number, "
        "github.event.pull_request.head.sha, github.event.pull_request.base.sha) || "
        "(github.event_name == 'push' && format('Main {0}', github.sha) || "
        "format('Manual {0} {1}', github.ref_name, github.sha)) }}"
    )
    if run_name != expected_run_name:
        raise ValueError("wrong PR, main or manual run-name expression")
    on_block = tree.get("on") or {}
    pr = on_block.get("pull_request") or {}
    push = on_block.get("push") or {}
    if set(on_block) != {"push", "pull_request", "workflow_dispatch"}:
        raise ValueError("unexpected iOS triggers")
    if pr.get("branches") != ["main"] or push.get("branches") != ["main"]:
        raise ValueError("branches must target [main]")
    if pr.get("types") != ["opened", "synchronize", "reopened", "ready_for_review"]:
        raise ValueError("pull_request.types must exclude metadata events")
    pr_paths = pr.get("paths")
    push_paths = push.get("paths")
    if not isinstance(pr_paths, list) or not isinstance(push_paths, list):
        raise ValueError("pull_request.paths and push.paths must be lists")
    for p in pr_paths + push_paths:
        if "{" in p or "}" in p:
            raise ValueError(f"brace expansion unsupported in GitHub Actions paths: {p}")
    if len(pr_paths) != len(set(pr_paths)) or set(pr_paths) != set(ci_changes.IOS_PR_PATHS):
        raise ValueError("ci-ios.yml pull_request.paths diverges from ci_changes.IOS_PR_PATHS")
    if len(push_paths) != len(set(push_paths)) or set(push_paths) != set(ci_changes.IOS_PUSH_PATHS):
        raise ValueError("ci-ios.yml push.paths diverges from ci_changes.IOS_PUSH_PATHS")
    if tree.get("permissions") != {"contents": "read"}:
        raise ValueError("ci-ios.yml permissions must be strictly contents: read")
    conc = tree.get("concurrency") or {}
    expected_group = (
        "${{ github.event_name == 'pull_request' && format('ci-ios-pr-{0}', "
        "github.event.pull_request.number) || format('ci-ios-{0}-{1}', "
        "github.event_name, github.run_id) }}"
    )
    if conc.get("group") != expected_group:
        raise ValueError("ci-ios.yml concurrency.group mismatch")
    if conc.get("cancel-in-progress") != "${{ github.event_name == 'pull_request' }}":
        raise ValueError("ci-ios.yml cancel-in-progress must be pull_request only")
    jobs = tree.get("jobs") or {}
    if set(jobs.keys()) != {"ios-gate"}:
        raise ValueError("ci-ios.yml must contain only ios-gate job")
    job = jobs["ios-gate"]
    if job.get("name") != d.IOS_JOB or job.get("runs-on") != "macos-15":
        raise ValueError("ios-gate name or runner mismatch")
    if not job.get("timeout-minutes"):
        raise ValueError("ios-gate missing timeout-minutes")
    steps = required_steps(job)
    checkout = steps[0]
    if (checkout.get("with") or {}).get("persist-credentials") != "false":
        raise ValueError("ios-gate checkout must set persist-credentials: false")
    joined_runs = "\n".join(str(st.get("run") or "") for st in steps)
    if "${{ github.event." in joined_runs:
        raise ValueError("direct github.event interpolation in run block")
    # Match executable lines, not echo messages containing e.g. "swift test".
    commands = set()
    for step in steps:
        script = str(step.get("run") or "").replace("\\\n", " ")
        for line in script.splitlines():
            commands.add((step.get("working-directory"), " ".join(line.split())))
    expected = {
        (None, BOUNDARY_COMMAND),
        ("apps/android", "gradle :core-common:iosSimulatorArm64Test :core-anime:iosSimulatorArm64Test "
                         ":core-music:iosSimulatorArm64Test :shared-ios:assembleKiraStreamKitXCFramework --no-daemon"),
        ("apps/android", 'test -d "$XCF/ios-arm64/KiraStreamKit.framework"'),
        ("apps/android", 'test -d "$XCF/ios-arm64-simulator/KiraStreamKit.framework"'),
        ("apps/ios/Packages/KiraIOSCore", "swift test"),
        ("apps/ios", "xcodegen generate"),
        ("apps/ios", "xcodebuild test -project KiraStreamIOS.xcodeproj -scheme KiraStreamIOS "
                     '-destination "id=$SIM_UDID" CODE_SIGNING_ALLOWED=NO'),
    }
    if not expected.issubset(commands):
        raise ValueError(f"ios-gate missing required commands: {expected - commands}")
    cache_paths = [str((st.get("with") or {}).get("path") or "") for st in steps]
    if "~/.konan" not in cache_paths or "apps/ios/Packages/KiraIOSCore/.build" not in cache_paths:
        raise ValueError("ios-gate missing Konan or SwiftPM cache")
    return tree


def validate_ci_yml(text):
    tree = parse_yaml_subset(text)
    if "concurrency" in tree:
        raise ValueError("ci.yml must not declare top-level concurrency")
    if tree.get("permissions") != {"contents": "read", "pull-requests": "read"}:
        raise ValueError("ci.yml top-level permissions mismatch")
    on_block = tree.get("on") or {}
    pr = on_block.get("pull_request") or {}
    if (set(on_block) != {"push", "pull_request"} or on_block.get("push") != {"branches": ["main"]}
            or set(pr) != {"branches", "types"} or pr.get("branches") != ["main"]):
        raise ValueError("ci.yml must always run on main pushes and PRs targeting main")
    if pr.get("types") != [
        "opened", "synchronize", "reopened", "ready_for_review", "labeled", "unlabeled", "edited"
    ]:
        raise ValueError("ci.yml must keep all 7 pull_request.types including unlabeled")
    jobs = tree.get("jobs") or {}
    if "ios-gate" in jobs:
        raise ValueError("ios-gate must be removed from ci.yml")
    if list(jobs.keys())[-1] != "publish":
        raise ValueError("publish must remain the last job in ci.yml")
    expected_job_names = {
        "release-plan": d.JOBS[0],
        "pre-merge-gate": d.JOBS[1],
        "android-gate": d.JOBS[2],
    }
    for jid, jname in expected_job_names.items():
        if (jobs.get(jid) or {}).get("name") != jname:
            raise ValueError(f"job {jid} name mismatch")

    # changes job contract
    changes = jobs.get("changes") or {}
    if not changes.get("timeout-minutes"):
        raise ValueError("changes job missing timeout-minutes")
    c_steps = required_steps(changes, allow_conditions=True)
    c_checkout = next((s for s in c_steps if str(s.get("uses", "")).startswith("actions/checkout")), None)
    if not c_checkout or "if" in c_checkout or (c_checkout.get("with") or {}).get("fetch-depth") != "0" or (
        c_checkout.get("with") or {}
    ).get("persist-credentials") != "false":
        raise ValueError("changes checkout must set fetch-depth: 0 and persist-credentials: false")
    policy = c_steps[1]
    if ("if" in policy or policy.get("env") != {"POLICY_SHA": "${{ github.event.pull_request.base.sha || github.sha }}"}
            or 'git checkout -q --detach "$POLICY_SHA" --' not in policy.get("run", "").splitlines()):
        raise ValueError("checkout must switch to the trusted base before running the policy")
    detect = next((s for s in c_steps if s.get("run") == "python3 -B .agents/scripts/ci_changes.py ci"), None)
    if not detect or "if" in detect or not detect.get("id"):
        raise ValueError("changes job missing detect step with id")
    if "${{ github.event." in str(detect.get("run") or ""):
        raise ValueError("changes step must pass github.event values via env:, not run:")
    if detect.get("env") != {
        "EVENT_NAME": "${{ github.event_name }}",
        "PR_BASE_SHA": "${{ github.event.pull_request.base.sha }}",
        "PR_HEAD_SHA": "${{ github.event.pull_request.head.sha }}",
        "PUSH_BEFORE": "${{ github.event.before }}",
        "PUSH_SHA": "${{ github.sha }}",
    }:
        raise ValueError("changes step must bind the correct event and SHAs")
    step_id = detect["id"]
    for key in ("android", "go", "ts", "filter", "blocked"):
        if (changes.get("outputs") or {}).get(key) != f"${{{{ steps.{step_id}.outputs.{key} }}}}":
            raise ValueError("changes outputs must bind to detect step id")
    verify = next((s for s in c_steps if s.get("run") == "python3 -B .agents/scripts/spec_flow.py verify"), {})
    if (verify.get("if") != "github.event_name == 'pull_request' && steps.detect.outputs.spec_check == 'true'"
            or verify.get("env") != {"SPEC_BASE": "${{ github.event.pull_request.base.sha }}",
                                    "SPEC_HEAD": "${{ github.event.pull_request.head.sha }}"}):
        raise ValueError("trusted archive verification must bind both Git objects")
    if not any(s.get("name") == "Record push ${{ github.event.before }}..${{ github.sha }}"
               and s.get("if") == "github.event_name == 'push'" for s in c_steps):
        raise ValueError("missing exact push range")

    release_steps = required_steps(jobs["release-plan"], allow_conditions=True)
    if not any(s.get("run") == "make test-agent-check test-lifecycle" and "if" not in s for s in release_steps):
        raise ValueError("release-plan must run workflow tests")

    # Missing outputs always select full verification. Only an affirmative PR result can split it.
    pm = jobs["pre-merge-gate"]
    if pm.get("needs") != ["changes"]:
        raise ValueError("pre-merge-gate must consume verified outputs")
    pm_steps = required_steps(pm, allow_conditions=True)
    filtered = "github.event_name == 'pull_request' && needs.changes.outputs.filter == 'true'"
    full = "github.event_name != 'pull_request' || needs.changes.outputs.filter != 'true'"
    for command, condition in (
        ("python3 -B .agents/scripts/ci_changes.py binaries", None),
        ("make compliance-scan", filtered),
        ("make vet-go test-go", filtered + " && needs.changes.outputs.go != 'false'"),
        ("make typecheck test-ts", filtered + " && needs.changes.outputs.ts != 'false'"),
        ("make pre-merge", full),
        ("exit 1", "needs.changes.outputs.blocked == 'true'"),
    ):
        if [s.get("if") for s in pm_steps if s.get("run") == command] != [condition]:
            raise ValueError("invalid PRE_MERGE action or condition: " + command)
    for name, key in (("Set up Go", "go"), ("Set up Node.js", "ts"), ("Install JS workspace dependencies", "ts")):
        if [s.get("if") for s in pm_steps if s.get("name") == name] != [
                full + f" || needs.changes.outputs.{key} != 'false'"]:
            raise ValueError("invalid tool setup: " + name)
    publish = jobs["publish"]
    secrets = ("ANDROID_KEYSTORE_BASE64", "ANDROID_STORE_PASSWORD", "ANDROID_KEY_ALIAS",
               "ANDROID_KEY_PASSWORD", "ECS_HOST", "ECS_SSH_KEY")
    if (publish.get("needs") != ["release-plan", "pre-merge-gate", "android-gate"]
            or publish.get("if") != "github.event_name == 'push' && github.ref == 'refs/heads/main'"
            or publish.get("uses") != "./.github/workflows/release-android.yml"
            or publish.get("secrets") != {key: "${{ secrets." + key + " }}" for key in secrets}
            or text.count("secrets.") != len(secrets)):
        raise ValueError("publish inputs or dependencies changed")

    # android-gate fail-closed step gating
    ag = jobs["android-gate"]
    if "if" in ag:
        raise ValueError("android-gate must never declare job-level if:")
    if ag.get("needs") != ["changes"]:
        raise ValueError("android-gate must declare needs: [changes]")
    a_steps = required_steps(ag, allow_conditions=True)
    boundary = next((s for s in a_steps if s.get("run") == BOUNDARY_COMMAND), None)
    if not boundary or "if" in boundary:
        raise ValueError("check_kmp_boundaries.sh must run unconditionally in android-gate")
    expected_if = "needs.changes.outputs.android != 'false'"
    for uses_prefix in ("actions/setup-java", "gradle/actions/setup-gradle"):
        st = next((s for s in a_steps if str(s.get("uses", "")).startswith(uses_prefix)), None)
        if not st or st.get("if") != expected_if:
            raise ValueError(f"{uses_prefix} must use fail-closed if: {expected_if}")
    gradle_step = next((s for s in a_steps if "assembleRelease" in str(s.get("run") or "")), None)
    if not gradle_step or gradle_step.get("if") != expected_if:
        raise ValueError(f"Gradle build step must use fail-closed if: {expected_if}")
    expected_args = [
        "gradle",
        ":core-common:desktopTest",
        ":core-common:testDebugUnitTest",
        ":core-anime:desktopTest",
        ":core-anime:testDebugUnitTest",
        ":core-music:desktopTest",
        ":core-music:testDebugUnitTest",
        ":app:testDebugUnitTest",
        ":app:assembleDebug",
        ":app:assembleRelease",
        "--no-daemon",
    ]
    if gradle_step.get("working-directory") != "apps/android" or gradle_step["run"].split() != expected_args:
        raise ValueError("android-gate must execute the full Gradle command")
    for suffix in (" --fresh", ""):
        command = "python3 -B .agents/scripts/ci_results.py android" + suffix
        if [s.get("if") for s in a_steps if s.get("run") == command] != [expected_if]:
            raise ValueError("mobile test reports must prove execution")
    skip_step = next((s for s in a_steps if s.get("if") == "needs.changes.outputs.android == 'false'"), None)
    if not skip_step:
        raise ValueError("android-gate missing explicit skip summary step guarded by == 'false'")
    return tree


def eval_gha_expr(expr, ctx):
    """Evaluate a pure GitHub Actions boolean expression (==, !=, &&, ||, parens) for truth-table testing."""
    tokens = re.findall(r"\(|\)|&&|\|\||==|!=|'[^']*'|[\w.-]+", expr)
    pos = [0]

    def peek():
        return tokens[pos[0]] if pos[0] < len(tokens) else None

    def take(expected=None):
        tok = peek()
        if expected and tok != expected:
            raise ValueError(f"expected {expected}, got {tok}")
        pos[0] += 1
        return tok

    def parse_or():
        val = parse_and()
        while peek() == "||":
            take("||")
            rhs = parse_and()
            val = bool(val) or bool(rhs)
        return val

    def parse_and():
        val = parse_cmp()
        while peek() == "&&":
            take("&&")
            rhs = parse_cmp()
            val = bool(val) and bool(rhs)
        return val

    def parse_cmp():
        left = parse_atom()
        if peek() in ("==", "!="):
            op = take()
            right = parse_atom()
            return (left == right) if op == "==" else (left != right)
        return left

    def parse_atom():
        if peek() == "(":
            take("(")
            val = parse_or()
            take(")")
            return val
        tok = take()
        if tok.startswith("'") and tok.endswith("'"):
            return tok[1:-1]
        return ctx[tok]

    result = parse_or()
    if pos[0] != len(tokens):
        raise ValueError(f"unconsumed tokens: {tokens[pos[0]:]}")
    return bool(result)


class CiChangesAndWorkflowTest(unittest.TestCase):
    def test_staged_activation_and_registered_workflows(self):
        self.assertIn(ci_changes.ROLLOUT, ("shadow", "verify", "filter"))
        if ci_changes.ROLLOUT != "shadow":
            self.assertTrue(ci_changes._valid_sha(ci_changes.AUDIT_BASE))
        self.assertCountEqual(ci_changes.CI_WORKFLOWS, [p.name for p in WORKFLOWS.glob("ci*.yml")])

    def test_v1a_classify_full_path_matrix_and_empty_fail_closed(self):
        # Every IOS_PR_PATHS entry has a concrete representative that triggers ios_pr & ios_push
        ios_pr_samples = [
            "apps/ios/Sources/App/AnimeViews.swift",
            "apps/android/shared-ios/src/iosMain/kotlin/IosAppFacade.kt",
            "apps/android/core-music/build.gradle.kts",
            "apps/android/core-common/src/iosMain/kotlin/A.kt",
            "apps/android/core-common/src/iosTest/kotlin/A.kt",
            "apps/android/core-anime/src/iosArm64Main/kotlin/A.kt",
            "apps/android/core-anime/src/iosArm64Test/kotlin/A.kt",
            "apps/android/core-music/src/iosSimulatorArm64Main/kotlin/A.kt",
            "apps/android/core-music/src/iosSimulatorArm64Test/kotlin/A.kt",
            "apps/android/core-common/src/appleMain/kotlin/A.kt",
            "apps/android/core-common/src/appleTest/kotlin/A.kt",
            "apps/android/core-common/src/nativeMain/kotlin/A.kt",
            "apps/android/core-common/src/nativeTest/kotlin/A.kt",
            "apps/android/settings.gradle.kts",
            "apps/android/build.gradle.kts",
            "apps/android/gradle.properties",
            "apps/android/gradle/libs.versions.toml",
            "apps/android/buildSrc/src/main/kotlin/Build.kt",
            ".github/workflows/ci-ios.yml",
            ".github/workflows/release-ios.yml",
            ".agents/scripts/platform_release.py",
            ".agents/scripts/ci_changes.py",
            ".agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh",
            "docs/api/openapi.yaml",
            "packages/brand/sync_brand_icons.py",
            ".agents/scripts/ci_graph.py",
            ".agents/scripts/ci_results.py",
            ".agents/scripts/android_notes.py",
            ".agents/skills/kirastream-test-guard/scripts/compliance_scan.sh",
            "Makefile",
        ]
        self.assertEqual(len(ios_pr_samples), len(ci_changes.IOS_PR_PATHS))
        for pat, sample in zip(ci_changes.IOS_PR_PATHS, ios_pr_samples):
            with self.subTest(pattern=pat, sample=sample):
                self.assertTrue(ci_changes.glob_match(sample, pat))
                res = ci_changes.classify([sample])
                self.assertTrue(res["ios_pr"])
                self.assertTrue(res["ios_push"])
                self.assertEqual(res["unknown_paths"], [])

        # Extra IOS_PUSH_PATHS samples (commonMain, commonTest, cross-module build.gradle.kts)
        for sample in (
            "apps/android/core-music/src/commonMain/kotlin/Playback.kt",
            "apps/android/core-music/src/commonTest/kotlin/PlaybackTest.kt",
            "apps/android/desktop-macos/build.gradle.kts",
            "apps/android/desktop-windows/build.gradle.kts",
            "apps/android/app/build.gradle.kts",
        ):
            with self.subTest(ios_push_sample=sample):
                res = ci_changes.classify([sample])
                self.assertTrue(res["android"])
                self.assertFalse(res["ios_pr"])
                self.assertTrue(res["ios_push"])
                self.assertEqual(res["unknown_paths"], [])

        # shared-ios/build.gradle.kts triggers BOTH Android (Linux Gradle config) AND iOS PR
        shared_ios_gradle = ci_changes.classify(["apps/android/shared-ios/build.gradle.kts"])
        self.assertEqual(
            shared_ios_gradle,
            {"android": True, "ios_pr": True, "ios_push": True, "unknown_paths": []},
        )

        # PR #75 realistic Android + core-music commonMain set
        pr75 = ci_changes.classify([
            "apps/android/app/src/main/java/App.kt",
            "apps/android/core-music/src/commonMain/kotlin/TrialClipPolicy.kt",
            "apps/android/core-music/src/commonTest/kotlin/TrialClipPolicyTest.kt",
            "specs/capabilities/playback/spec.md",
        ])
        self.assertEqual(pr75, {"android": True, "ios_pr": False, "ios_push": True, "unknown_paths": []})

        # Existing Windows CI and desktop sources stay independent of mobile gates.
        for sample in (
            "services/api/cmd/server/main.go",
            "apps/admin/src/App.tsx",
            "apps/web/README.md",
            "docs/guidance/multi-platform-release.md",
            "apps/android/README.md",
            "apps/android/core-music/README.md",
            "apps/android/desktop-shared/src/main/kotlin/Shell.kt",
            "apps/android/desktop-macos/src/main/kotlin/Main.kt",
            "apps/android/desktop-windows/src/main/kotlin/Main.kt",
            ".github/workflows/ci-windows.yml",
            "apps/android/core-common/src/macosMain/kotlin/Platform.kt",
            "apps/android/core-common/src/wasmJsMain/kotlin/Platform.kt",
            "apps/android/core-common/src/jsMain/kotlin/Platform.kt",
            "apps/android/core-common/schemas/1.json",
        ):
            with self.subTest(other_sample=sample):
                res = ci_changes.classify([sample])
                self.assertEqual(
                    res,
                    {"android": False, "ios_pr": False, "ios_push": False, "unknown_paths": []},
                )

        # Pure apps/ios or iosMain skips Android Gradle
        for sample in (
            "apps/ios/Sources/App/AnimeViews.swift",
            "apps/ios/README.md",
            "apps/android/core-common/src/iosMain/kotlin/Platform.ios.kt",
        ):
            with self.subTest(pure_ios=sample):
                res = ci_changes.classify([sample])
                self.assertEqual(
                    res,
                    {"android": False, "ios_pr": True, "ios_push": True, "unknown_paths": []},
                )

        # Empty paths fail-closed
        self.assertEqual(
            ci_changes.classify([]),
            {"android": True, "ios_pr": False, "ios_push": False, "unknown_paths": []},
        )

    def test_v2b_glob_match_edges_and_schemas_boundary(self):
        # Escaped dot, * never crosses /, dir/** never prefix-matches
        self.assertFalse(ci_changes.glob_match("axkt", "a.kt"))
        self.assertTrue(ci_changes.glob_match("a.kt", "a.kt"))
        self.assertFalse(
            ci_changes.glob_match("apps/android/core-music/sub/build.gradle.kts", "apps/android/core-*/build.gradle.kts")
        )
        self.assertFalse(ci_changes.glob_match("apps/ios-extra/A.swift", "apps/ios/**"))
        self.assertFalse(
            ci_changes.glob_match("apps/android/core-music/src/iosMainExtra/A.kt", "apps/android/core-*/src/iosMain/**")
        )
        # Leading **/ matches root and nested paths + dotfiles
        self.assertTrue(ci_changes.glob_match("README.md", "**/*.md"))
        self.assertTrue(ci_changes.glob_match("apps/android/README.md", "**/*.md"))
        self.assertTrue(ci_changes.glob_match("a/.hidden.md", "**/*.md"))
        # Mid /**/ matches zero and multiple intermediate segments
        self.assertTrue(
            ci_changes.glob_match("apps/android/core-common/schemas/1.json", "apps/android/core-*/schemas/**/*.json")
        )
        self.assertTrue(
            ci_changes.glob_match("apps/android/core-common/schemas/v2/1.json", "apps/android/core-*/schemas/**/*.json")
        )
        # Braces rejected
        with self.assertRaises(ValueError):
            ci_changes.glob_match("apps/ios/A.swift", "apps/{ios,android}/**")
        # Schemas boundary vs android_notes
        self.assertEqual(
            ci_changes.classify(["apps/android/core-common/schemas/foo.gradle.kts"]),
            {"android": True, "ios_pr": False, "ios_push": False, "unknown_paths": []},
        )
        unknown_schema = ci_changes.classify(["apps/android/schemas/1.json"])
        self.assertTrue(unknown_schema["android"])
        self.assertEqual(unknown_schema["unknown_paths"], ["apps/android/schemas/1.json"])
        for path in ("apps/android/unknown-mod/Foo.kt", "apps/android/core-common/src/newMain/Foo.kt"):
            with self.subTest(unregistered=path):
                self.assertEqual(ci_changes.classify([path])["unknown_paths"], [path])
        self.assertTrue(ci_changes.glob_match("apps/ios/资料\nA.swift", "apps/ios/**"))
        self.assertFalse(ci_changes.glob_match("a.md\n", "**/*.md"))

    def test_v2c_android_notes_client_implies_android_and_no_unknown(self):
        client_samples = [
            "apps/android/app/src/main/java/App.kt",
            "apps/android/app/build.gradle.kts",
            "apps/android/core-common/src/commonMain/kotlin/Core.kt",
            "apps/android/core-common/src/androidMain/kotlin/Core.android.kt",
            "apps/android/core-anime/src/jvmCommonMain/kotlin/Anime.kt",
            "apps/android/core-music/src/main/kotlin/Legacy.kt",
            "apps/android/core-music/src/release/kotlin/Rel.kt",
            "apps/android/settings.gradle.kts",
            "apps/android/build.gradle.kts",
            "apps/android/extra.gradle",
            "apps/android/gradle.properties",
            "apps/android/gradle/libs.versions.toml",
            "apps/android/buildSrc/src/main/kotlin/Deps.kt",
            "apps/android/core-music/consumer-rules.pro",
            "apps/android/core-music/build.gradle",
            "apps/android/core-music/gradle.properties",
            "apps/android/core-common/schemas/foo.gradle.kts",
            "apps/android/config.gradle.kts",
            "apps/android/core-common/extra.gradle.kts",
            "apps/android/core-common/config/nested/lint.gradle",
            "apps/android/core-common/schemas/1/gradle.properties",
            "apps/android/core-common/config/shrinker.pro",
            "apps/android/feature/src/commonMain/Feature.kt",
            "apps/android/feature/src/main/Feature.kt",
        ]
        for path in client_samples:
            with self.subTest(path=path):
                self.assertEqual(android_notes.impact([path]), "client")
                res = ci_changes.classify([path])
                self.assertTrue(res["android"], f"{path} must trigger android-gate")
                self.assertEqual(res["unknown_paths"], [], f"{path} must not be unknown")

    def test_v2a_isolated_git_cli_pr_push_rename_unicode_and_repo_files(self):
        # Verify every currently tracked file in the real repository is registered
        tracked = tracked_files(REPO_ROOT)
        self.assertGreater(len(tracked), 500)
        self.assertEqual(ci_changes.classify(tracked)["unknown_paths"], [])

        script = str(REPO_ROOT / ".agents/scripts/ci_changes.py")
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            repo.mkdir()

            def git(*args):
                return subprocess.check_output(
                    ["git", *args],
                    cwd=repo,
                    env=dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1"),
                    text=True,
                ).strip()

            def run_ci(env_extra):
                out_file = Path(tmp) / "gh_output.txt"
                sum_file = Path(tmp) / "gh_summary.txt"
                out_file.write_text("", encoding="utf-8")
                sum_file.write_text("", encoding="utf-8")
                env = dict(
                    os.environ,
                    GIT_CONFIG_GLOBAL=os.devnull,
                    GIT_CONFIG_NOSYSTEM="1",
                    GITHUB_OUTPUT=str(out_file),
                    GITHUB_STEP_SUMMARY=str(sum_file),
                    **env_extra,
                )
                proc = subprocess.run([sys.executable, "-B", script, "ci"], cwd=repo, env=env, capture_output=True, text=True)
                self.assertEqual(proc.returncode, 0, proc.stderr)
                parsed = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines() if "=" in line)
                return parsed, sum_file.read_text(encoding="utf-8")

            git("init", "-q", "-b", "main")
            git("config", "user.name", "tester")
            git("config", "user.email", "tester@example.org")
            (repo / "docs").mkdir()
            (repo / "apps/android/app/src/main").mkdir(parents=True)
            for name in ci_graph.BUILD_INPUTS:
                source = REPO_ROOT / "apps/android" / name
                local = repo / "apps/android" / name
                local.parent.mkdir(parents=True, exist_ok=True)
                local.write_bytes(source.read_bytes())
            (repo / "docs/a.md").write_text("init\n", encoding="utf-8")
            (repo / "apps/android/app/src/main/A.kt").write_text("class A\n", encoding="utf-8")
            git("add", ".")
            git("commit", "-qm", "init")
            base_sha = git("rev-parse", "HEAD")

            # Branch modifying only docs + Chinese/space doc filename while main advances with Android code
            git("switch", "-c", "docs/only")
            (repo / "docs/中文 指南.md").write_text("hi\n", encoding="utf-8")
            git("add", ".")
            git("commit", "-qm", "docs update")
            docs_head = git("rev-parse", "HEAD")
            self.assertIn("docs/中文 指南.md", tracked_files(repo))
            self.assertEqual(ci_changes.classify(tracked_files(repo))["unknown_paths"], [])

            git("switch", "main")
            (repo / "apps/android/app/src/main/MainOnly.kt").write_text("class MainOnly\n", encoding="utf-8")
            git("add", ".")
            git("commit", "-qm", "main android")
            main_head = git("rev-parse", "HEAD")

            # 1) PR merge-base..head ignores main's Android commit -> android=false
            out, _ = run_ci({"EVENT_NAME": "pull_request", "PR_BASE_SHA": main_head, "PR_HEAD_SHA": docs_head})
            self.assertEqual(out["android"], "false")
            self.assertEqual(out["unknown"], "false")

            # 2) git mv Android file -> docs (--no-renames catches old Android path -> android=true)
            git("switch", "-c", "chore/rename-out", base_sha)
            git("mv", "apps/android/app/src/main/A.kt", "docs/moved_a.md")
            git("commit", "-qm", "move out")
            mv_head = git("rev-parse", "HEAD")
            out, _ = run_ci({"EVENT_NAME": "pull_request", "PR_BASE_SHA": base_sha, "PR_HEAD_SHA": mv_head})
            self.assertEqual(out["android"], "true")

            # 3) push: main valid ancestor docs-only -> android=false; Android -> android=true
            git("switch", "main")
            (repo / "docs/b.md").write_text("doc\n", encoding="utf-8")
            git("add", ".")
            git("commit", "-qm", "main docs")
            main_docs = git("rev-parse", "HEAD")
            out, _ = run_ci({"EVENT_NAME": "push", "PUSH_BEFORE": main_head, "PUSH_SHA": main_docs})
            self.assertEqual(out["android"], "false")
            out, _ = run_ci({"EVENT_NAME": "push", "PUSH_BEFORE": base_sha, "PUSH_SHA": main_head})
            self.assertEqual(out["android"], "true")

            # 4) push fail-closed: zero before, non-ancestor before, option-injection SHA, empty diff
            for label, env_case in (
                ("zero_before", {"EVENT_NAME": "push", "PUSH_BEFORE": "0" * 40, "PUSH_SHA": main_docs}),
                ("non_ancestor", {"EVENT_NAME": "push", "PUSH_BEFORE": docs_head, "PUSH_SHA": main_docs}),
                ("option_injection", {"EVENT_NAME": "push", "PUSH_BEFORE": "--all", "PUSH_SHA": main_docs}),
                ("empty_diff", {"EVENT_NAME": "push", "PUSH_BEFORE": main_docs, "PUSH_SHA": main_docs}),
            ):
                with self.subTest(case=label):
                    out, summary = run_ci(env_case)
                    self.assertEqual(out["android"], "true")
                    self.assertIn("fail-closed", summary)

            # 5) Unknown paths fail-closed with returncode 0
            git("switch", "-c", "feat/unknown", main_docs)
            (repo / "unknown_dir").mkdir()
            (repo / "unknown_dir/foo.txt").write_text("x\n", encoding="utf-8")
            (repo / "unknown_dir/@user\n<markup>.txt").touch()
            (repo / "apps/android/unknown-mod").mkdir(parents=True)
            (repo / "apps/android/unknown-mod/Foo.kt").write_text("class Foo\n", encoding="utf-8")
            git("add", ".")
            git("commit", "-qm", "unknown")
            unk_head = git("rev-parse", "HEAD")
            out, summary = run_ci({"EVENT_NAME": "pull_request", "PR_BASE_SHA": main_docs, "PR_HEAD_SHA": unk_head})
            self.assertEqual(out["android"], "true")
            self.assertEqual(out["unknown"], "true")
            self.assertIn("unregistered", summary)
            self.assertNotIn("@user", summary)
            self.assertNotIn("<markup>", summary)

    def test_v1b_v4b_v10a_ci_ios_yaml_contract_parity_and_mutations(self):
        raw = (WORKFLOWS / "ci-ios.yml").read_text(encoding="utf-8")
        validate_ci_ios_yaml(raw)

        mutations = {
            "commented_out_path": raw.replace('- "apps/ios/**"', '# - "apps/ios/**"', 1),
            "brace_in_path": raw.replace('"apps/android/core-*/src/iosMain/**"', '"apps/android/core-*/src/{iosMain,appleMain}/**"'),
            "wrong_cancel": raw.replace("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", "cancel-in-progress: true"),
            "missing_pr_number_group": raw.replace("ci-ios-pr-{0}", "ci-ios-global"),
            "trailing_space_run_name": raw.replace("format('PR {0} {1} {2}',", "format('PR {0} {1} {2} ',"),
            "metadata_event_reintroduced": raw.replace(
                "types: [opened, synchronize, reopened, ready_for_review]",
                "types: [opened, synchronize, reopened, ready_for_review, edited]",
            ),
            "paths_under_wrong_key": raw.replace("  workflow_dispatch:\n", "  workflow_dispatch:\n    paths:\n      - 'apps/ios/**'\n").replace('      - "apps/ios/**"\n', "", 1),
            "dropped_swift_test": raw.replace("          swift test\n", "          echo skip\n"),
            "wrong_pr_run_name": raw.replace("github.event_name == 'pull_request'", "github.event_name == 'push'", 1),
            "skip_xcode": raw.replace("        working-directory: apps/ios\n", "        if: false\n        working-directory: apps/ios\n"),
            "skip_slice": raw.replace('test -d "$XCF/ios-arm64/', 'echo "$XCF/ios-arm64/'),
            "weaken_job_permissions": raw.replace("    runs-on: macos-15", "    permissions: write-all\n    runs-on: macos-15"),
            "ignore_swift_failure": raw.replace("        working-directory: apps/ios/Packages/", "        continue-on-error: true\n        working-directory: apps/ios/Packages/"),
            "skipped_kmp_tests": raw.replace("          gradle ", "          echo gradle "),
        }
        for label, broken in mutations.items():
            self.assertNotEqual(raw, broken, label)
            with self.subTest(mutation=label), self.assertRaises(ValueError):
                validate_ci_ios_yaml(broken)

    def test_v3a_v11a_ci_yml_contract_mutations_and_independent_windows(self):
        raw = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")
        jobs = validate_ci_yml(raw)["jobs"]
        self.assertNotIn("ci-windows.yml", raw)
        self.assertNotIn("windows-desktop-gate", jobs)
        self.assertEqual(jobs["publish"]["needs"], ["release-plan", "pre-merge-gate", "android-gate"])

        mutations = {
            "bool_true_footgun": raw.replace("needs.changes.outputs.android != 'false'", "needs.changes.outputs.android == true", 1),
            "inverted_condition": raw.replace("needs.changes.outputs.android != 'false'", "needs.changes.outputs.android == 'false'", 1),
            "gated_kmp_boundaries": raw.replace(
                "      - name: Check KMP Architecture Boundaries\n        run:",
                "      - name: Check KMP Architecture Boundaries\n        if: needs.changes.outputs.android != 'false'\n        run:",
            ),
            "top_level_concurrency": raw.replace("permissions:\n", "concurrency:\n  group: ci\n  cancel-in-progress: true\npermissions:\n"),
            "job_level_if_android": raw.replace(
                "    needs: [changes]\n    runs-on: ubuntu-latest",
                "    needs: [changes]\n    if: needs.changes.outputs.android != 'false'\n    runs-on: ubuntu-latest",
            ),
            "dropped_unlabeled": raw.replace(", unlabeled,", ","),
            "skip_pre_merge": raw.replace("        run: make pre-merge", "        if: false\n        run: make pre-merge"),
            "omit_tool_tests": raw.replace("make test-agent-check test-lifecycle", "echo skip"),
            "wrong_pr_input": raw.replace("github.event.pull_request.head.sha }}", "github.event.pull_request.base.sha }}"),
            "ignore_build_failure": raw.replace("        run: gradle ", "        continue-on-error: true\n        run: gradle "),
            "skip_gradle": raw.replace("        run: gradle ", "        run: echo gradle "),
            "drop_apk": raw.replace(":app:assembleRelease ", ""),
            "remove_api_input": raw.replace("      ECS_HOST: ${{ secrets.ECS_HOST }}\n", ""),
            "inherit": raw.replace("    secrets:\n", "    secrets: inherit\n"),
            "omit_binary_scan": raw.replace("ci_changes.py binaries", "ci_changes.py ci"),
            "invert_pr_go": raw.replace("needs.changes.outputs.go != 'false'", "needs.changes.outputs.go == 'false'"),
            "drop_ts": raw.replace("make typecheck test-ts", "make typecheck"),
            "switch_pr_tool": raw.replace("github.event.pull_request.base.sha || github.sha", "github.sha"),
            "omit_archive_verify": raw.replace("spec_flow.py verify", "spec_flow.py check"),
            "missing_release_name": raw.replace(d.JOBS[0], "other"),
            "drop_analytics": raw.replace("Record push", "Push"),
            "limit_main_ci_paths": raw.replace("  push:\n", "  push:\n    paths: [docs/**]\n"),
        }
        for label, broken in mutations.items():
            self.assertNotEqual(raw, broken, label)
            with self.subTest(mutation=label), self.assertRaises(ValueError):
                validate_ci_yml(broken)

    def test_v6a_delivery_yml_job_concurrency_and_if_truth_table(self):
        raw = (WORKFLOWS / "delivery.yml").read_text(encoding="utf-8")
        tree = parse_yaml_subset(raw)
        self.assertNotIn("concurrency", tree, "delivery.yml concurrency must be job-level, not top-level")
        triggers = tree["on"]
        self.assertIn("workflow_dispatch", triggers)
        self.assertTrue(any(item.get("cron") for item in triggers.get("schedule") or []))
        self.assertEqual(triggers["workflow_run"]["types"], ["completed"])
        self.assertEqual(
            triggers["workflow_run"]["workflows"],
            ["Delivery signal", "KiraStream CI", "KiraStream iOS CI", "KiraStream Windows CI",
             "KiraStream macOS CI", "Deploy Backend to ECS"],
        )
        coord = (tree.get("jobs") or {}).get("coordinate") or {}
        self.assertEqual(
            coord.get("concurrency"),
            {"group": "trusted-delivery", "cancel-in-progress": "false"},
        )
        expr = coord.get("if") or ""
        # A completed run can expose run-name as name. Both push workflows
        # use the same title for a given SHA, but have distinct file paths.
        main_title = "Main " + "a" * 40
        base_ctx = {
            "github.repository": "red060324/kirastream",
            "github.ref": "refs/heads/main",
            "vars.DELIVERY_MODE": "merge",
            "github.event_name": "workflow_run",
            "github.event.workflow_run.head_repository.full_name": "red060324/kirastream",
            "github.event.workflow_run.event": "push",
            "github.event.workflow_run.name": main_title,
            "github.event.workflow_run.path": ".github/workflows/ci.yml",
            "github.event.workflow_run.conclusion": "success",
        }
        ios = {"github.event.workflow_run.path": ".github/workflows/ci-ios.yml"}
        cases = [
            ("schedule_main", {"github.event_name": "schedule"}, True),
            ("dispatch_main", {"github.event_name": "workflow_dispatch"}, True),
            ("signal_push", {"github.event.workflow_run.name": "Delivery signal",
                             "github.event.workflow_run.path": ".github/workflows/delivery-signal.yml"}, True),
            ("ci_push_success", {}, True),
            ("ci_pr_success", {"github.event.workflow_run.event": "pull_request"}, True),
            ("ecs_push_success", {"github.event.workflow_run.name": "Deploy Backend to ECS",
                                  "github.event.workflow_run.path": ".github/workflows/deploy-backend.yml"}, True),
            ("ios_pr_success", {**ios, "github.event.workflow_run.event": "pull_request"}, True),
            ("ios_pr_failure", {**ios, "github.event.workflow_run.event": "pull_request",
                                "github.event.workflow_run.conclusion": "failure"}, True),
            ("ios_push_failure", {**ios, "github.event.workflow_run.conclusion": "failure"}, True),
            ("ios_push_cancelled", {**ios, "github.event.workflow_run.conclusion": "cancelled"}, True),
            ("ios_push_dynamic_name_skipped", ios, False),
            ("ios_push_static_name_skipped", {**ios, "github.event.workflow_run.name": "KiraStream iOS CI"}, False),
            ("ios_workflow_dispatch_skipped", {**ios, "github.event.workflow_run.event": "workflow_dispatch",
                                               "github.event.workflow_run.conclusion": "failure"}, False),
            ("fork_rejected", {"github.event.workflow_run.head_repository.full_name": "attacker/kirastream"}, False),
            ("mode_off_rejected", {"vars.DELIVERY_MODE": "off"}, False),
            ("non_main_rejected", {"github.ref": "refs/heads/feat/x"}, False),
        ]
        for platform in ("windows", "macos"):
            for kind, status, allowed in (("pull_request", "success", True), ("pull_request", "failure", True),
                                          ("push", "success", False), ("push", "failure", True),
                                          ("workflow_dispatch", "success", False)):
                cases.append((platform + "_" + kind + "_" + status, {
                    "github.event.workflow_run.path": ".github/workflows/ci-" + platform + ".yml",
                    "github.event.workflow_run.event": kind,
                    "github.event.workflow_run.conclusion": status,
                }, allowed))
        for label, overrides, expected in cases:
            with self.subTest(case=label):
                ctx = dict(base_ctx, **overrides)
                self.assertIs(eval_gha_expr(expr, ctx), expected)

    def test_v14a_ios_core_isolation_and_bridge_test_contract(self):
        sources_root = REPO_ROOT / "apps/ios/Packages/KiraIOSCore/Sources"
        swift_files = list(sources_root.rglob("*.swift"))
        self.assertGreater(len(swift_files), 0)
        forbidden = re.compile(r"^\s*import\s+(KiraStreamKit|UIKit|AVAudioSession)\b", re.M)
        for sf in swift_files:
            content = sf.read_text(encoding="utf-8")
            self.assertIsNone(forbidden.search(content), f"Forbidden import in {sf}")
        bridge_tests = (REPO_ROOT / "apps/ios/Tests/KiraStreamIOSTests/KiraStreamIOSBridgeTests.swift").read_text(encoding="utf-8")
        self.assertIn("testFlowWatcher_dispatchesOnMainThread_andStopsImmediatelyOnCancel", bridge_tests)
        self.assertIn(".github/workflows/ci-ios.yml", bridge_tests)

    def test_v15a_docs_and_makefile_contracts(self):
        guide = (REPO_ROOT / "docs/guidance/multi-platform-release.md").read_text(encoding="utf-8")
        self.assertIn(".github/workflows/ci-ios.yml", guide)
        self.assertIn(".agents/scripts/ci_changes.py", guide)
        self.assertIn("ci-windows.yml", guide)
        self.assertNotIn(".github/workflows/ci-windows.yml", guide)
        self.assertNotIn("待 PR #69 合入主干", guide)
        self.assertNotIn("在途 Windows", guide)
        self.assertNotIn("待 KMP/CMP Windows", guide)
        self.assertIn("3,000", guide)

        local_ver = (REPO_ROOT / "docs/guidance/local-verification.md").read_text(encoding="utf-8")
        self.assertIn(".github/workflows/ci-ios.yml", local_ver)
        self.assertIn(".agents/scripts/ci_changes.py", local_ver)
        for document in (guide, local_ver):
            self.assertIn("ci-impact.md", document)
        impact = (REPO_ROOT / "docs/guidance/ci-impact.md").read_text()
        for item in ("shadow", "verify", "filter", "repair_sha", "desktop-shared", "jvmCommonTest",
                     "docs/api/openapi.yaml", "3,000", "300", "AUDIT_BASE", "ci-windows.yml", "ci-macos.yml"):
            self.assertIn(item, impact)

        ios_readme = (REPO_ROOT / "apps/ios/README.md").read_text(encoding="utf-8")
        self.assertIn(".github/workflows/ci-ios.yml", ios_readme)

        makefile = (REPO_ROOT / "Makefile").read_text(encoding="utf-8")
        self.assertIn("unittest discover -s .agents/scripts -p 'test_ci*.py'", makefile)
        self.assertIn("pre-merge: compliance-scan vet-go test-go typecheck test-ts", makefile)

        # Verify delivery_controller.settled() never references ci-ios.yml
        ctrl_src = (REPO_ROOT / ".agents/scripts/delivery_controller.py").read_text(encoding="utf-8")
        tree = ast.parse(ctrl_src)
        settled_node = next(
            node for node in ast.walk(tree)
            if isinstance(node, ast.FunctionDef) and node.name == "settled"
        )
        settled_src = ast.get_source_segment(ctrl_src, settled_node) or ""
        self.assertNotIn("ci-ios", settled_src)
        self.assertNotIn("IOS_WORKFLOW", settled_src)


if __name__ == "__main__":
    unittest.main()
