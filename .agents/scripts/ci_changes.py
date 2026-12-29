"""Read-only multi-platform CI path classifier and GitHub Actions changes gate."""
from functools import lru_cache
import os
import re
import subprocess
import sys

import android_notes

HEX40 = re.compile(r"^[0-9a-f]{40}$")
ZERO40 = "0" * 40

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
    ".agents/scripts/ci_changes.py",
    ".agents/skills/kirastream-kmp-architecture/**",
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
    ".agents/scripts/ci_changes.py",
    ".agents/skills/kirastream-kmp-architecture/**",
)

KNOWN_OTHER_PATHS = (
    "services/**",
    "deploy/**",
    "packages/**",
    "docs/**",
    "specs/**",
    "apps/admin/**",
    "apps/web/**",
    "apps/desktop/**",
    "apps/macos/**",
    "apps/windows/**",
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
    "**/*.md",
    "**/*.rst",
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


def _git_out(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL).decode("utf-8")


def _diff_paths(base, head):
    raw = _git_out("diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", base, head, "--")
    return [p for p in raw.split("\0") if p]


def _valid_sha(value):
    return bool(value and HEX40.fullmatch(value) and value != ZERO40)


def _write_output(key, value):
    out_path = os.environ.get("GITHUB_OUTPUT")
    if out_path:
        with open(out_path, "a", encoding="utf-8") as fh:
            print(f"{key}={value}", file=fh)


def _write_summary(message):
    print(message)
    sum_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if sum_path:
        with open(sum_path, "a", encoding="utf-8") as fh:
            print(message, file=fh)


def detect_ci(env=None):
    env = os.environ if env is None else env
    event = env.get("EVENT_NAME", "")
    reason = ""
    paths = []
    try:
        if event == "pull_request":
            base = env.get("PR_BASE_SHA", "")
            head = env.get("PR_HEAD_SHA", "")
            if not (_valid_sha(base) and _valid_sha(head)):
                reason = "invalid PR base/head SHA (fail-closed)"
            else:
                root = _git_out("merge-base", base, head).strip()
                if not _valid_sha(root):
                    reason = "unable to resolve merge-base (fail-closed)"
                else:
                    paths = _diff_paths(root, head)
                    if not paths:
                        reason = "empty PR diff (fail-closed)"
        elif event == "push":
            before = env.get("PUSH_BEFORE", "")
            sha = env.get("PUSH_SHA", "")
            if not (_valid_sha(before) and _valid_sha(sha)):
                reason = "missing, zero, or invalid push before/head SHA (fail-closed)"
            else:
                anc = subprocess.run(
                    ["git", "merge-base", "--is-ancestor", before, sha],
                    capture_output=True,
                )
                if anc.returncode != 0:
                    reason = "push before SHA is not an ancestor of head (fail-closed)"
                else:
                    paths = _diff_paths(before, sha)
                    if not paths:
                        reason = "empty push diff (fail-closed)"
        else:
            reason = f"unsupported event {event!r} (fail-closed)"
    except (subprocess.CalledProcessError, OSError, UnicodeDecodeError) as exc:
        reason = f"git diff unavailable ({type(exc).__name__}, fail-closed)"

    if reason:
        return {"android": True, "unknown": False, "count": 0, "reason": reason}

    info = classify(paths)
    has_unknown = bool(info["unknown_paths"])
    if has_unknown:
        # File names may contain markup, line breaks or runner commands.
        reason = f"unregistered paths detected ({len(info['unknown_paths'])}; fail-closed)"
    else:
        reason = (
            f"classified {len(paths)} changed file(s): "
            f"android={str(info['android']).lower()}, "
            f"ios_pr={str(info['ios_pr']).lower()}, "
            f"ios_push={str(info['ios_push']).lower()}"
        )
    return {
        "android": bool(info["android"]),
        "unknown": has_unknown,
        "count": len(paths),
        "reason": reason,
    }


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if argv != ["ci"]:
        raise SystemExit("Usage: ci_changes.py ci")
    result = detect_ci()
    _write_output("android", "true" if result["android"] else "false")
    _write_output("unknown", "true" if result["unknown"] else "false")
    _write_output("changed_count", str(result["count"]))
    _write_summary(f"CI path classification: {result['reason']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
