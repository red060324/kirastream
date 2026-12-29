"""Read-only multi-platform CI path classifier and GitHub Actions changes gate."""
from functools import lru_cache
import os
import re
import subprocess
import sys

import android_notes
import ci_graph as graph

HEX40 = re.compile(r"^[0-9a-f]{40}$")
ZERO40 = "0" * 40
POLICY = "platform-impact-v1"
# Reviewed on main, never an input from a PR or a repository variable.
# shadow -> verify (require native evidence) -> filter (allow justified skips).
ROLLOUT = "shadow"
# Last fully verified main before native accounting starts. Set by the activation PR.
AUDIT_BASE = ""
TARGETS = ("go", "ts", "android", "ios", "windows", "macos")
CI_WORKFLOWS = ("ci.yml", "ci-ios.yml", "ci-windows.yml", "ci-macos.yml")
CROSS_PLATFORM = ("docs/api/openapi.yaml", "packages/brand/**")
SHARED_POLICY = (
    ".agents/scripts/ci_graph.py",
    ".agents/scripts/ci_results.py",
    ".agents/scripts/android_notes.py",
    ".agents/skills/kirastream-test-guard/**",
    "Makefile",
)


IOS_PR_PATHS = (
    "apps/ios/**",
    "apps/android/shared-ios/**",
    "apps/android/core-*/build.gradle.kts",
    "apps/android/core-*/src/iosMain/**",
    "apps/android/core-*/src/iosTest/**",
    "apps/android/core-*/src/iosArm64Main/**",
    "apps/android/core-*/src/iosArm64Test/**",
    "apps/android/core-*/src/iosSimulatorArm64Main/**",
    "apps/android/core-*/src/iosSimulatorArm64Test/**",
    "apps/android/core-*/src/appleMain/**",
    "apps/android/core-*/src/appleTest/**",
    "apps/android/core-*/src/nativeMain/**",
    "apps/android/core-*/src/nativeTest/**",
    "apps/android/settings.gradle.kts",
    "apps/android/build.gradle.kts",
    "apps/android/gradle.properties",
    "apps/android/gradle/**",
    "apps/android/buildSrc/**",
    ".github/workflows/ci-ios.yml",
    ".github/workflows/release-ios.yml",
    ".agents/scripts/platform_release.py",
    ".agents/scripts/ci_changes.py",
    ".agents/skills/kirastream-kmp-architecture/**",
    *CROSS_PLATFORM,
    *SHARED_POLICY,
)

IOS_PUSH_ONLY_PATHS = (
    "apps/android/core-*/src/commonMain/**",
    "apps/android/core-*/src/commonTest/**",
    "apps/android/*/build.gradle.kts",
)
IOS_PUSH_PATHS = IOS_PR_PATHS + IOS_PUSH_ONLY_PATHS

ANDROID_PATHS = (
    "apps/android/app/**",
    "apps/android/*/build.gradle.kts",
    "apps/android/*/*.gradle",
    "apps/android/*/gradle.properties",
    "apps/android/core-*/*.pro",
    "apps/android/core-*/src/commonMain/**",
    "apps/android/core-*/src/commonTest/**",
    "apps/android/core-*/src/androidMain/**",
    "apps/android/core-*/src/androidUnitTest/**",
    "apps/android/core-*/src/androidTest/**",
    "apps/android/core-*/src/jvmCommonMain/**",
    "apps/android/core-*/src/jvmCommonTest/**",
    "apps/android/core-*/src/desktopMain/**",
    "apps/android/core-*/src/desktopTest/**",
    "apps/android/core-*/src/main/**",
    "apps/android/core-*/src/release/**",
    "apps/android/core-*/src/debug/**",
    "apps/android/core-*/src/test/**",
    "apps/android/core-*/schemas/**/*.gradle.kts",
    "apps/android/core-*/schemas/**/*.gradle",
    "apps/android/core-*/schemas/**/*.pro",
    "apps/android/settings.gradle.kts",
    "apps/android/build.gradle.kts",
    "apps/android/*.gradle",
    "apps/android/*.pro",
    "apps/android/gradle.properties",
    "apps/android/gradle/**",
    "apps/android/buildSrc/**",
    ".github/workflows/ci.yml",
    ".github/workflows/release-android.yml",
    ".agents/scripts/release.py",
    ".agents/scripts/ci_changes.py",
    ".agents/skills/kirastream-kmp-architecture/**",
    *CROSS_PLATFORM,
    *SHARED_POLICY,
)

KNOWN_OTHER_PATHS = (
    "services/api/**",
    "deploy/**",
    "packages/shared-types/**",
    "docs/**",
    "specs/**",
    "apps/admin/**",
    "apps/web/README.md",
    "apps/android/*.md",
    "apps/android/*.rst",
    *(f"apps/android/{module}/*.{ext}" for module in graph.CORE for ext in ("md", "rst")),
    "apps/android/desktop-shared/**",
    "apps/android/desktop-macos/**",
    "apps/android/desktop-windows/**",
    "apps/android/core-*/src/macosMain/**",
    "apps/android/core-*/src/macosTest/**",
    "apps/android/core-*/src/wasmJsMain/**",
    "apps/android/core-*/src/wasmJsTest/**",
    "apps/android/core-*/src/jsMain/**",
    "apps/android/core-*/src/jsTest/**",
    "apps/android/core-*/schemas/**/*.json",
    ".github/**",
    ".agents/**",
    "*.md",
    "*.rst",
    "LICENSE",
    "Makefile",
    ".gitignore",
    ".gitattributes",
    ".editorconfig",
    "package.json",
    "package-lock.json",
    "tsconfig.json",
    "tsconfig.*.json",
)


@lru_cache(maxsize=None)
def _compile_glob(pattern):
    if not pattern or "{" in pattern or "}" in pattern:
        raise ValueError(f"unsupported glob pattern: {pattern!r}")
    out = []
    i = 0
    n = len(pattern)
    while i < n:
        if pattern.startswith("/**/", i):
            out.append("(?:/|/.+/)")
            i += 4
        elif i == 0 and pattern.startswith("**/"):
            out.append("(?:.+/)?")
            i += 3
        elif pattern[i:] == "/**":
            out.append("/.+")
            i = n
        elif pattern.startswith("**", i):
            out.append(".*")
            i += 2
        elif pattern[i] == "*":
            out.append("[^/]*")
            i += 1
        elif pattern[i] == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(pattern[i]))
            i += 1
    return re.compile("".join(out), re.DOTALL)


def glob_match(path, pattern):
    if not isinstance(path, str) or not path:
        return False
    return bool(_compile_glob(pattern).fullmatch(path))


def _matches_any(path, patterns):
    return any(glob_match(path, pat) for pat in patterns)


def _android_client(path):
    # Release policy also recognizes client source sets and nested Gradle scripts
    # outside today's modules. Never infer client impact merely from a directory.
    if not path.startswith("apps/android/"):
        return False
    try:
        return android_notes.impact([path]) == "client"
    except ValueError:
        return False


def classify(paths):
    if not paths:
        return {
            "android": True,
            "ios_pr": False,
            "ios_push": False,
            "unknown_paths": [],
        }
    android = False
    ios_pr = False
    ios_push = False
    unknown = set()
    for path in paths:
        if path.startswith(".github/workflows/ci") and path[len(".github/workflows/"):] not in CI_WORKFLOWS:
            unknown.add(path)
        hit_android = _matches_any(path, ANDROID_PATHS) or _android_client(path)
        hit_ios_pr = _matches_any(path, IOS_PR_PATHS)
        hit_ios_push = hit_ios_pr or _matches_any(path, IOS_PUSH_ONLY_PATHS)
        if hit_android:
            android = True
        if hit_ios_pr:
            ios_pr = True
        if hit_ios_push:
            ios_push = True
        if not (hit_android or hit_ios_push or _matches_any(path, KNOWN_OTHER_PATHS)):
            unknown.add(path)
    if unknown:
        android = True
    return {
        "android": android,
        "ios_pr": ios_pr,
        "ios_push": ios_push,
        "unknown_paths": sorted(unknown),
    }


def touches_archive(paths):
    """Namespace aliases and a file replacing a directory also require trusted tree validation."""
    for path in paths:
        parts = path.casefold().split("/")
        if parts[0] == "specs" and (len(parts) == 1 or parts[1] in ("archive", "capabilities")):
            return True
    return False


def delivery_policy(path):
    return (path.startswith((".github/workflows/", ".agents/scripts/delivery", ".agents/scripts/spec_"))
            or path in (".agents/scripts/android_preview.py", ".agents/scripts/release.py",
                        ".agents/scripts/platform_release.py"))


def is_control(path):
    return (delivery_policy(path) or _matches_any(path, SHARED_POLICY)
            or path.startswith((".agents/scripts/ci_", ".agents/skills/kirastream-kmp-architecture/")))


def mixed_control(paths):
    """A product PR cannot register its own classifier or execution proof."""
    return any(map(is_control, paths)) and any(
        not path.startswith((".github/", ".agents/", "specs/", "docs/guidance/", "docs/reference/"))
        and path not in ("Makefile", ".gitignore", ".gitattributes", ".editorconfig")
        and not (path.startswith("apps/android/") and path.removeprefix("apps/android/") in graph.BUILD_INPUTS)
        and not (path.endswith((".md", ".rst")) and not path.startswith(("apps/", "services/", "packages/")))
        for path in paths
    )


def impact(paths, event, *, drift=False):
    """Compute obligations independently of rollout. Reasons contain only trusted vocabulary."""
    mobile = classify(paths)
    obligations = {name: set() for name in TARGETS}
    blocked = set()
    ios = mobile["ios_pr" if event == "pull_request" else "ios_push"]

    def add(names, reason):
        for name in names:
            obligations[name].add(reason)

    if (not paths and event != "workflow_dispatch") or mobile["unknown_paths"]:
        add(TARGETS, "empty or unregistered diff (fail-closed)")
        if mobile["unknown_paths"]:
            blocked.add("unregistered paths")
    if event == "push":
        add(("go", "ts"), "full make pre-merge on main")
    if event == "workflow_dispatch":
        add(TARGETS, "manual verification")
    if drift:
        add(TARGETS, "unreviewed Gradle graph (fail-closed)")
        if not ios:
            blocked.add("unreviewed Gradle graph outside the iOS trigger set")
    for path in paths:
        if _matches_any(path, CROSS_PLATFORM):
            add(TARGETS, "OpenAPI contract" if path == "docs/api/openapi.yaml" else "shared brand generator inputs")
        elif path.startswith("docs/api/"):
            add(TARGETS, "unmapped contract input")
            blocked.add("register contract consumers and iOS paths")
        elif path.startswith("services/api/"):
            add(("go",), "services/api")
        elif path.startswith(("apps/admin/", "packages/shared-types/")) or _matches_any(
                path, ("package.json", "package-lock.json", "tsconfig.json", "tsconfig.*.json")):
            add(("ts",), "npm workspaces")
        elif path.startswith("apps/web/"):
            if not path.endswith((".md", ".rst")):
                add(("ts",), "Web input")
                blocked.add("Web has no verified workspace test target")
        elif path.startswith("apps/ios/"):
            add(("ios",), "iOS application")
        elif path.startswith("apps/android/"):
            relative = path[len("apps/android/"):]
            module, _, rest = relative.partition("/")
            if relative.startswith(("gradle/", "buildSrc/")) or relative.endswith(
                    (".gradle.kts", ".gradle", "gradle.properties")):
                add(graph.JVM, "Gradle configuration")
                if _matches_any(path, IOS_PUSH_PATHS if event == "push" else IOS_PR_PATHS):
                    add(("ios",), "Gradle configuration")
            elif module in graph.CORE and rest.startswith("src/"):
                source = rest.split("/")[1]
                targets = graph.SOURCE_TARGETS.get(source)
                if targets is None:
                    add(TARGETS, "unsupported source set")
                    blocked.add("unmapped Gradle source set")
                    continue
                for name, route in graph.consumers(module, targets).items():
                    if name != "ios" or ios:
                        add((name,), source + " " + route)
            elif module == "desktop-shared":
                for name, route in graph.consumers(module, graph.DESKTOP).items():
                    add((name,), route)
            elif module in graph.SHELLS:
                add((graph.SHELLS[module],), module)
            elif module not in graph.CORE and not path.endswith((".md", ".rst", ".pro")):
                add(TARGETS, "unmapped Android module")
                blocked.add("unmapped Gradle module")
        elif is_control(path):
            add(("go", "ts"), "CI policy")
            if path == ".agents/scripts/platform_release.py":
                add(("ios", *graph.DESKTOP), "native platform release checks")
            elif path in (".github/workflows/release-windows.yml", ".github/workflows/release-macos.yml"):
                add(("windows" if "windows" in path else "macos",), "desktop release workflow")
            elif path in (".github/workflows/ci-windows.yml", ".github/workflows/ci-macos.yml",
                        ".agents/scripts/ci_macos.py"):
                add(("windows" if "windows" in path else "macos",), "desktop CI workflow")
            elif path in (".github/workflows/ci-ios.yml", ".github/workflows/release-ios.yml"):
                add(("ios",), "iOS workflow")
            elif not delivery_policy(path) or path == ".github/workflows/ci.yml":
                add(graph.DESKTOP, "shared CI policy")
        elif path.startswith((".agents/scripts/", ".github/workflows/", "deploy/")):
            add(("go", "ts"), "repository tooling")
        elif path.startswith(("services/", "apps/", "packages/")):
            add(TARGETS, "unmapped build input")
            blocked.add("register build inputs and consumers")
        elif path in (".gitignore", ".gitattributes", ".editorconfig"):
            add(("go", "ts", *graph.JVM), "repository configuration")
    if mobile["android"] and not obligations["android"]:
        add(("android",), "Android client or existing Gradle safeguard")
    if ios and not obligations["ios"]:
        add(("ios",), "registered iOS workflow input")
    required = tuple(name for name in TARGETS if obligations[name])
    reasons = {name: sorted(why) if why else ["no matching consumer in complete diff"]
               for name, why in obligations.items()}
    if event == "pull_request" and not obligations["ios"] and mobile["ios_push"]:
        reasons["ios"] = ["shared input verified on main only"]
    return {**mobile, "required": required, "reasons": reasons, "blocked": sorted(blocked)}


def path_records(raw):
    if not raw:
        return []
    if not raw.endswith("\0"):
        raise ValueError("incomplete path record")
    paths = raw[:-1].split("\0")
    if len(set(paths)) != len(paths) or any(part in ("", ".", "..") for p in paths for part in p.split("/")):
        raise ValueError("invalid path record")
    return paths


def _git_out(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL).decode("utf-8")


def check_binaries():
    names = path_records(_git_out("ls-files", "-z"))
    if not names or any(name.lower().endswith((".dll", ".exe", ".msi", ".lib")) for name in names):
        raise ValueError("empty tracking list or forbidden Windows native binary")
    print("Verified all tracked paths for Windows native binaries.")


def _valid_sha(value):
    return bool(isinstance(value, str) and HEX40.fullmatch(value) and value != ZERO40)


def changes(event, base, head):
    if not (_valid_sha(base) and _valid_sha(head)):
        raise ValueError("invalid base/head SHA")
    if _git_out("rev-parse", "--is-shallow-repository") != "false\n":
        raise ValueError("shallow or unknown Git history")
    if event == "pull_request":
        roots = _git_out("merge-base", "--all", base, head).splitlines()
        if len(roots) != 1 or not _valid_sha(roots[0]):
            raise ValueError("no unique merge base")
        root = roots[0]
    elif event == "push":
        _git_out("merge-base", "--is-ancestor", base, head)
        root = base
    else:
        raise ValueError("unknown event")
    paths = path_records(_git_out("diff", "--no-ext-diff", "--no-textconv",
                                  "--no-renames", "--name-only", "-z", root, head, "--"))
    if not paths:
        raise ValueError("empty change set")
    return root, paths


def verified_impact(event, base, head):
    root, paths = changes(event, base, head)
    revisions = [base, root, head]
    if event == "push":
        # A push may contain several first-parent commits. Include paths changed
        # and then restored before the tip, and configuration at each snapshot.
        segment = _git_out("rev-list", "--first-parent", "--reverse", base + ".." + head).splitlines()
        if (not segment or segment[-1] != head or not all(map(_valid_sha, segment))
                or _git_out("rev-parse", segment[0] + "^1").strip() != base):
            raise ValueError("unverified push boundary")
        if len(segment) > 1:
            revisions = [base, *segment]
            combined = set(paths)
            for previous, tip in zip(revisions, revisions[1:]):
                combined.update(path_records(_git_out(
                    "diff", "--no-ext-diff", "--no-textconv", "--no-renames", "--name-only", "-z", previous, tip, "--")))
            paths = sorted(combined)
    # If main advanced, examine the PR's original snapshot as well as the current one.
    snapshots = [graph.reviewed_tree(sha) for sha in dict.fromkeys(revisions)]
    return paths, impact(paths, event, drift=not all(snapshots))


def detect_ci(env=None):
    env = os.environ if env is None else env
    event = env.get("EVENT_NAME", "")
    if event == "pull_request":
        base, head = env.get("PR_BASE_SHA"), env.get("PR_HEAD_SHA")
    else:
        base, head = env.get("PUSH_BEFORE"), env.get("PUSH_SHA")
    paths = []
    try:
        if event == "workflow_dispatch":
            plan = impact(paths, event)
        else:
            paths, plan = verified_impact(event, base, head)
        if ROLLOUT not in ("shadow", "verify", "filter"):
            raise ValueError("invalid policy stage")
    except (subprocess.CalledProcessError, OSError, ValueError) as exc:
        plan = impact([], "push")
        cause = "shallow history" if str(exc) == "shallow or unknown Git history" else type(exc).__name__
        plan["blocked"] = ["cannot verify complete comparison (" + cause + ", fail-closed)"]

    scheduled = set(plan["required"])
    if ROLLOUT != "filter":
        scheduled.update(("go", "ts", *graph.DESKTOP))
    safe_event = event if event in ("pull_request", "push", "workflow_dispatch") else "invalid"
    lines = [
        f"{POLICY} / {ROLLOUT} / {safe_event} / {len(paths)} path(s)",
        f"base={base if _valid_sha(base) else 'unresolved'} head={head if _valid_sha(head) else 'unresolved'}",
    ]
    for name, reasons in plan["reasons"].items():
        action = "run" if name in scheduled else "exempt"
        if name in scheduled and name not in plan["required"]:
            action = "run during rollout"
        lines.append("- " + name + " " + action + " · " + "; ".join(reasons))
    if "ts" in scheduled:
        lines.append("TS covers admin and shared-types. Web has no registered test suite.")
    if plan["blocked"]:
        lines.append("Blocked: " + ", ".join(plan["blocked"]))
    return {
        **plan, **{key: key in scheduled for key in TARGETS},
        "filter": event == "pull_request" and ROLLOUT == "filter" and not plan["blocked"],
        "unknown": bool(plan["unknown_paths"]),
        "count": len(paths), "reason": "\n".join(lines),
        "spec_check": event == "pull_request" and touches_archive(paths),
    }


def repair(env):
    """Manual backfill only. The workflow definition and verifier come from trusted main."""
    target = env.get("REPAIR_SHA")
    if not target:
        return
    origin = env.get("GITHUB_SHA")
    reviewer = env.get("GITHUB_TRIGGERING_ACTOR") or env.get("GITHUB_ACTOR")
    if (env.get("GITHUB_EVENT_NAME") != "workflow_dispatch" or env.get("GITHUB_REF") != "refs/heads/main"
            or not _valid_sha(target) or not _valid_sha(origin)
            or not re.fullmatch("[A-Za-z0-9-]+", reviewer or "")
            or _git_out("rev-parse", "--is-shallow-repository") != "false\n"
            or target not in _git_out("rev-list", "--first-parent", origin).splitlines()):
        raise ValueError("manual repair requires an original main first-parent commit and a reviewer")
    _git_out("checkout", "--detach", target, "--")
    if _git_out("rev-parse", "HEAD").strip() != target:
        raise ValueError("manual repair checkout mismatch")
    summary(f"Manual main backfill of missing native evidence · target={target} · reviewer={reviewer}")


def summary(message):
    print(message)
    if os.getenv("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as fh:
            print(message, file=fh)


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if argv == ["binaries"]:
        check_binaries()
    elif argv == ["repair"]:
        repair(os.environ)
    elif argv == ["ci"]:
        result = detect_ci()
        if os.getenv("GITHUB_OUTPUT"):
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as fh:
                for key in (*TARGETS, "filter", "unknown", "spec_check", "blocked"):
                    print(f"{key}={str(bool(result[key])).lower()}", file=fh)
                print(f"changed_count={result['count']}", file=fh)
        summary("CI path classification: " + result["reason"])
    else:
        raise SystemExit("Usage: ci_changes.py ci|binaries|repair")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
