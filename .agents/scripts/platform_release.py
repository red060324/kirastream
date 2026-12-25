"""Shared offline-testable preflight, checksum, plist, and non-latest release helpers for non-Android platforms."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import subprocess
import sys
import zipfile

import ota

REPO = "red060324/kirastream"
PLATFORMS = ("ios", "macos", "windows", "web")
PROTECTED_ENVS = {
    "ios": "ios-production",
    "macos": "macos-production",
    "windows": "windows-production",
    "web": "web-production",
}
PROTECTED_MODES = {
    "ios": "testflight",
    "macos": "notarized-dmg",
    "windows": "signed",
    "web": "deploy",
}
UNSIGNED_MODES = {
    "ios": "unsigned-ipa",
    "macos": "unsigned-dmg",
    "windows": "unsigned-msi",
    "web": "package",
}


def run_cmd(*args):
    return subprocess.run(list(args), text=True, capture_output=True)


def validate_semver(value):
    if not isinstance(value, str) or value != value.strip():
        raise ValueError("invalid semver version")
    ota.version(value)
    return value


def validate_platform_version(platform, value):
    validate_semver(value)
    if platform in ("macos", "windows") and int(value.split(".", 1)[0]) < 1:
        raise ValueError(
            f"{platform} Compose Desktop / jpackage requires MAJOR >= 1 (got {value!r}; e.g. 1.0.0)"
        )
    return value


def validate_build_number(value):
    text = str(value)
    if not re.fullmatch(r"[1-9][0-9]*", text):
        raise ValueError("build_number must be a positive integer")
    return text


def format_tag(platform, version):
    if platform not in PLATFORMS:
        raise ValueError(f"unsupported platform: {platform}")
    validate_semver(version)
    return f"{platform}-v{version}"


def _parse_http_status_and_body(raw_output):
    sep = "\r\n\r\n" if "\r\n\r\n" in raw_output else "\n\n"
    if sep not in raw_output:
        return None, raw_output
    head, body = raw_output.split(sep, 1)
    first = head.splitlines()[0] if head.splitlines() else ""
    match = re.match(r"^HTTP/\S+\s+(\d{3})\b", first)
    return (int(match.group(1)) if match else None), body.strip()


def check_main_head(ref, sha, repo=REPO):
    if ref != "refs/heads/main":
        raise ValueError(f"release requires refs/heads/main (got {ref!r})")
    if not re.fullmatch(r"[0-9a-f]{40}", sha or ""):
        raise ValueError("invalid commit SHA")
    res = run_cmd("gh", "api", f"repos/{repo}/commits/main")
    if res.returncode != 0:
        raise ValueError(f"failed to verify remote main HEAD: {res.stderr.strip()}")
    try:
        remote_sha = json.loads(res.stdout)["sha"]
    except (ValueError, KeyError, TypeError) as exc:
        raise ValueError("malformed remote main response") from exc
    if remote_sha != sha:
        raise ValueError(f"stale main HEAD: expected {remote_sha}, got {sha}")
    return remote_sha


def check_tag_available(repo, tag):
    if not re.fullmatch(r"(?:ios|macos|windows|web)-v(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", tag):
        raise ValueError(f"invalid platform tag: {tag}")
    res = run_cmd("gh", "api", "-i", f"repos/{repo}/git/ref/tags/{tag}")
    status, body = _parse_http_status_and_body(res.stdout)
    if res.returncode != 0:
        if status == 404 and "Not Found" in body:
            return True
        raise ValueError(f"failed to check remote tag {tag} (status={status}): {res.stderr.strip() or body}")
    if status != 200:
        raise ValueError(f"unexpected HTTP status {status} while checking tag {tag}")
    try:
        payload = json.loads(body) if body else None
    except ValueError as exc:
        raise ValueError(f"malformed git ref payload for {tag}") from exc
    expected_ref = f"refs/tags/{tag}"
    if isinstance(payload, dict):
        if payload.get("ref") == expected_ref:
            raise ValueError(f"tag already exists: {tag}")
        return True
    if isinstance(payload, list):
        if any(isinstance(item, dict) and item.get("ref") == expected_ref for item in payload):
            raise ValueError(f"tag already exists: {tag}")
        return True
    raise ValueError(f"unexpected git ref response for {tag}")


def check_protected_environment(repo, env_name):
    res = run_cmd("gh", "api", f"repos/{repo}/environments/{env_name}")
    if res.returncode != 0:
        raise ValueError(
            f"protected environment {env_name!r} is missing or inaccessible; "
            "create it manually with main-only branch protection first"
        )
    try:
        env_data = json.loads(res.stdout)
    except ValueError as exc:
        raise ValueError(f"malformed environment response for {env_name}") from exc
    policy = env_data.get("deployment_branch_policy")
    if not isinstance(policy, dict) or policy.get("custom_branch_policies") is not True:
        raise ValueError(
            f"protected environment {env_name!r} must enable custom_branch_policies restricted to main"
        )
    pol_res = run_cmd("gh", "api", f"repos/{repo}/environments/{env_name}/deployment-branch-policies")
    if pol_res.returncode != 0:
        raise ValueError(f"failed to read deployment branch policies for {env_name!r}")
    try:
        pol_data = json.loads(pol_res.stdout)
        policies = pol_data["branch_policies"]
    except (ValueError, KeyError, TypeError) as exc:
        raise ValueError(f"malformed branch policy list for {env_name!r}") from exc
    actual = [(p.get("name"), p.get("type")) for p in policies if isinstance(p, dict)]
    if actual != [("main", "branch")]:
        raise ValueError(
            f"protected environment {env_name!r} branch policies must be strictly [('main', 'branch')], got {actual!r}"
        )
    return True


def check_target_readiness(platform, repo_root):
    root = Path(repo_root)
    if platform == "ios":
        required = [
            root / "apps/ios/project.yml",
            root / "apps/android/shared-ios/build.gradle.kts",
        ]
        missing = [str(p.relative_to(root)) for p in required if not p.is_file()]
        if missing:
            raise ValueError(f"iOS target not ready; missing: {', '.join(missing)}")
        return True
    if platform == "macos":
        marker = root / "apps/android/desktop-macos/build.gradle.kts"
        if not marker.is_file():
            raise ValueError(
                "macOS Compose Desktop module not yet merged on main "
                "(missing apps/android/desktop-macos/build.gradle.kts; wait for PR #69)"
            )
        return True
    if platform == "windows":
        marker = root / "apps/android/desktop-windows/build.gradle.kts"
        if not marker.is_file():
            raise ValueError(
                "Windows KMP/CMP Desktop module not yet merged on main "
                "(missing apps/android/desktop-windows/build.gradle.kts)"
            )
        return True
    if platform == "web":
        pkg = root / "apps/web/package.json"
        if not pkg.is_file():
            raise ValueError(
                "Web client is still a placeholder on main (missing apps/web/package.json)"
            )
        try:
            data = json.loads(pkg.read_text(encoding="utf-8"))
        except ValueError as exc:
            raise ValueError("apps/web/package.json is not valid JSON") from exc
        build_script = (data.get("scripts") or {}).get("build")
        if not isinstance(build_script, str) or not build_script.strip():
            raise ValueError("apps/web/package.json is missing a non-empty scripts.build entry")
        return True
    raise ValueError(f"unsupported platform: {platform}")


def sha256_file(artifact_path):
    h = hashlib.sha256()
    with Path(artifact_path).open("rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def write_sha256(artifact_path):
    path = Path(artifact_path)
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError(f"artifact missing or empty: {path}")
    digest = sha256_file(path)
    checksum_path = Path(str(path) + ".sha256")
    checksum_path.write_text(f"{digest}  {path.name}\n", encoding="utf-8")
    return digest, checksum_path


def verify_sha256(artifact_path, expected_digest=None):
    path = Path(artifact_path)
    checksum_path = Path(str(path) + ".sha256")
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError(f"artifact missing or empty: {path}")
    if not checksum_path.is_file():
        raise ValueError(f"checksum file missing: {checksum_path}")
    actual = sha256_file(path)
    expected_line = f"{actual}  {path.name}"
    recorded = checksum_path.read_text(encoding="utf-8").strip()
    if recorded != expected_line:
        raise ValueError(f"checksum file mismatch: recorded={recorded!r} expected={expected_line!r}")
    if expected_digest is not None:
        if not re.fullmatch(r"[0-9a-f]{64}", expected_digest) or actual != expected_digest:
            raise ValueError(f"job output sha256 mismatch: expected={expected_digest!r} actual={actual!r}")
    return actual


def verify_ipa_plist(ipa_path, expected_version, expected_build_number):
    validate_semver(expected_version)
    validate_build_number(expected_build_number)
    with zipfile.ZipFile(ipa_path) as archive:
        plist_members = [
            name for name in archive.namelist()
            if re.fullmatch(r"Payload/[^/]+\.app/Info\.plist", name)
        ]
        if len(plist_members) != 1:
            raise ValueError(f"expected exactly one Payload/*.app/Info.plist, found {plist_members!r}")
        info = plistlib.loads(archive.read(plist_members[0]))
    short_ver = str(info.get("CFBundleShortVersionString", ""))
    bundle_ver = str(info.get("CFBundleVersion", ""))
    if short_ver != expected_version or bundle_ver != str(expected_build_number):
        raise ValueError(
            f"IPA Info.plist mismatch: expected {expected_version} ({expected_build_number}), "
            f"got {short_ver} ({bundle_ver})"
        )
    return short_ver, bundle_ver


def publish_github_release(tag, sha, title, notes_file, *assets):
    if not assets:
        raise ValueError("at least one asset is required for GitHub release")
    cmd = [
        "gh", "release", "create", tag,
        "--target", sha,
        "--latest=false",
        "--title", title,
        "--notes-file", str(notes_file),
        *[str(a) for a in assets],
    ]
    res = run_cmd(*cmd)
    if res.returncode != 0:
        raise ValueError(f"gh release create failed for {tag}: {res.stderr.strip()}")
    return res.stdout.strip()


def protected_placeholder_fail(platform, mode):
    raise RuntimeError(
        f"受保护环境与凭据预检占位（{platform}/{mode}）："
        "真实签名上传、公证或前端部署尚未在本阶段完成专项实测接入，禁止假绿灯退出。"
    )


def _write_github_output(values):
    out_path = os.environ.get("GITHUB_OUTPUT")
    if not out_path:
        return
    with open(out_path, "a", encoding="utf-8") as f:
        for k, v in values.items():
            f.write(f"{k}={v}\n")


def preflight(platform, version, mode, publish_release, ref, sha, repo=REPO, repo_root=".", build_number=None):
    if platform not in PLATFORMS:
        raise ValueError(f"unsupported platform: {platform}")
    validate_platform_version(platform, version)
    if platform == "ios":
        validate_build_number(build_number or "1")
    allowed_modes = (UNSIGNED_MODES[platform], PROTECTED_MODES[platform])
    if mode not in allowed_modes:
        raise ValueError(f"invalid mode {mode!r} for {platform}; expected one of {allowed_modes}")
    is_protected = (mode == PROTECTED_MODES[platform])
    tag = format_tag(platform, version)
    check_target_readiness(platform, repo_root)
    if publish_release or is_protected:
        check_main_head(ref, sha, repo)
        check_tag_available(repo, tag)
    if is_protected:
        check_protected_environment(repo, PROTECTED_ENVS[platform])
    result = {
        "tag": tag,
        "version": version,
        "mode": mode,
        "publish_release": "true" if (publish_release and not is_protected) else "false",
        "allow_protected": "true" if is_protected else "false",
    }
    if platform == "ios":
        result["build_number"] = validate_build_number(build_number or "1")
    _write_github_output(result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description="KiraStream multi-platform release helper")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_pre = sub.add_parser("preflight")
    p_pre.add_argument("--platform", required=True, choices=PLATFORMS)
    p_pre.add_argument("--version", required=True)
    p_pre.add_argument("--mode", required=True)
    p_pre.add_argument("--publish-release", default="false")
    p_pre.add_argument("--build-number", default=None)
    p_pre.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", REPO))
    p_pre.add_argument("--ref", default=os.environ.get("GITHUB_REF", ""))
    p_pre.add_argument("--sha", default=os.environ.get("GITHUB_SHA", ""))
    p_pre.add_argument("--repo-root", default=".")

    p_sha = sub.add_parser("sha256")
    p_sha.add_argument("artifact")

    p_vsha = sub.add_parser("verify-sha256")
    p_vsha.add_argument("artifact")
    p_vsha.add_argument("--expected", default=None)

    p_ipa = sub.add_parser("verify-ipa")
    p_ipa.add_argument("ipa")
    p_ipa.add_argument("--version", required=True)
    p_ipa.add_argument("--build-number", required=True)

    p_recheck = sub.add_parser("recheck-publish")
    p_recheck.add_argument("--tag", required=True)
    p_recheck.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", REPO))
    p_recheck.add_argument("--ref", default=os.environ.get("GITHUB_REF", ""))
    p_recheck.add_argument("--sha", default=os.environ.get("GITHUB_SHA", ""))

    p_pub = sub.add_parser("publish")
    p_pub.add_argument("--tag", required=True)
    p_pub.add_argument("--sha", required=True)
    p_pub.add_argument("--title", required=True)
    p_pub.add_argument("--notes-file", required=True)
    p_pub.add_argument("assets", nargs="+")

    p_prot = sub.add_parser("protected-placeholder")
    p_prot.add_argument("--platform", required=True, choices=PLATFORMS)
    p_prot.add_argument("--mode", required=True)

    args = parser.parse_args(argv)
    if args.cmd == "preflight":
        pub = str(args.publish_release).lower() == "true"
        res = preflight(
            platform=args.platform,
            version=args.version,
            mode=args.mode,
            publish_release=pub,
            ref=args.ref,
            sha=args.sha,
            repo=args.repo,
            repo_root=args.repo_root,
            build_number=args.build_number,
        )
        print(json.dumps(res, ensure_ascii=False))
    elif args.cmd == "sha256":
        digest, cpath = write_sha256(args.artifact)
        _write_github_output({"sha256": digest, "artifact_name": Path(args.artifact).name})
        print(f"{digest}  {Path(args.artifact).name} -> {cpath}")
    elif args.cmd == "verify-sha256":
        digest = verify_sha256(args.artifact, args.expected)
        print(f"verified {Path(args.artifact).name}: {digest}")
    elif args.cmd == "verify-ipa":
        sv, bv = verify_ipa_plist(args.ipa, args.version, args.build_number)
        print(f"verified IPA Info.plist: {sv} ({bv})")
    elif args.cmd == "recheck-publish":
        check_main_head(args.ref, args.sha, args.repo)
        check_tag_available(args.repo, args.tag)
        print(f"recheck ok for {args.tag} @ {args.sha}")
    elif args.cmd == "publish":
        out = publish_github_release(args.tag, args.sha, args.title, args.notes_file, *args.assets)
        print(out)
    elif args.cmd == "protected-placeholder":
        protected_placeholder_fail(args.platform, args.mode)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        sys.exit(1)
