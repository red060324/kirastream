"""Plan, verify and publish one Android release at a trusted main commit."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit, urljoin
from urllib.request import urlopen
import zipfile

import ota

REPO = "red060324/kirastream"
CERT = "6a11cfb029f9468623dda05048736dcd0347c1b7fd2893b88441ef17af4fe3d8"
BASELINE = "1.5.11"
ANDROID_PREFIX = "android-v"
PLAN = Path("release.json")


def android_tag(ver):
    ota.version(ver)
    return ANDROID_PREFIX + ver


def parse_android_tag(tag):
    if not isinstance(tag, str):
        return None
    if tag.startswith(ANDROID_PREFIX):
        ver, prefixed = tag[len(ANDROID_PREFIX):], True
    elif tag.startswith("v"):
        ver, prefixed = tag[1:], False
    else:
        return None
    try:
        ota.version(ver)
    except ValueError:
        return None
    return ver, prefixed


def asset_name(tag):
    return f"KiraStream-{tag}.apk"


def resolve_release_tag(data):
    tag = data.get("tag") or android_tag(data["version"])
    parsed = parse_android_tag(tag)
    if not parsed or parsed[0] != data["version"]:
        raise ValueError("release metadata mismatch")
    return tag, parsed[1]


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def api(path):
    return json.loads(run("gh", "api", f"repos/{REPO}/{path}"))


def api_pages(path):
    pages = json.loads(run("gh", "api", "--paginate", "--slurp", f"repos/{REPO}/{path}"))
    items = []
    for page in pages:
        if isinstance(page, list):
            items.extend(page)
        else:
            items.append(page)
    return items


def policy(labels):
    selected = [s[8:] for s in labels if s.startswith("release:")]
    if len(selected) > 1 or any(m not in ("patch", "minor", "major", "skip") for m in selected):
        raise ValueError("选择一个 release:patch / minor / major / skip 标签")
    return selected[0] if selected else "skip"


def bump(current, code, mode):
    numbers = list(ota.version(current))
    if tuple(numbers) < ota.version(BASELINE) or not 161 <= code < 2100000000:
        raise ValueError("invalid release baseline")
    i = ["major", "minor", "patch"].index(mode)
    numbers[i] += 1
    numbers[i + 1:] = [0] * (2 - i)
    return ".".join(map(str, numbers)), code + 1


def notes(body):
    text = (body or "").replace("\r\n", "\n")
    match = re.search(r"^## 用户更新说明[ \t]*\n", text, re.M)
    if not match:
        return []
    section = re.split(r"^#{1,6} ", text[match.end():], maxsplit=1, flags=re.M)[0]
    items = [line[2:].strip() for line in section.split("\n") if line.startswith("- ")]
    for item in items:
        ota.validate(item)
    return items


def output(key, value):
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a") as f:
            print(f"{key}={value}", file=f)


def summary(message):
    print(message)
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f:
            print(message, file=f)


def latest():
    candidates = []
    for item in api_pages("releases?per_page=100"):
        if item.get("draft") or item.get("prerelease"):
            continue
        tag = item.get("tag_name")
        parsed = parse_android_tag(tag)
        if not parsed:
            continue
        ver, prefixed = parsed
        candidates.append((ota.version(ver), prefixed, tag))
    if not candidates:
        raise ValueError("no Android release found")
    return max(candidates)[2]


def metadata(tag, *, published_sha=None):
    parsed = parse_android_tag(tag)
    if not parsed:
        raise ValueError("invalid release tag")
    ver, _ = parsed
    if tag == "v" + BASELINE:
        return dict(version=BASELINE, code=161, tag=tag)
    data = json.loads(run("curl", "--proto", "=https", "--proto-redir", "=https", "-fsSL",
                          "--max-time", "30", "--retry", "3", "--retry-all-errors",
                          f"https://github.com/{REPO}/releases/download/{tag}/release.json"))
    if ver != data["version"]:
        raise ValueError("release metadata mismatch")
    if "tag" in data and data["tag"] != tag:
        raise ValueError("release metadata mismatch")
    if published_sha and data["sha"] == published_sha:
        # Publishing creates the remote tag after checkout. Check its
        # target directly without fetching or rewriting any local ref.
        verify_remote_tag(tag, published_sha)
    elif data["sha"] != run("git", "rev-parse", tag + "^{commit}"):
        raise ValueError("release metadata mismatch")
    data["tag"] = tag
    return data


def merged_pr(sha):
    matched = [p for p in api(f"commits/{sha}/pulls")
               if p["merged_at"] and p["base"]["ref"] == "main" and p["merge_commit_sha"] == sha]
    if len(matched) > 1:
        raise ValueError("ambiguous PR")
    return matched[0] if matched else None


def guard(sha):
    if (os.environ.get("GITHUB_REF") != "refs/heads/main" or
            run("git", "rev-parse", "HEAD") != sha or api("commits/main")["sha"] != sha):
        raise ValueError("release requires current main")


def bootstrap_check(base, head, mode):
    import delivery
    controller = ".github/workflows/delivery.yml"
    if run("git","ls-tree",base,"--",controller):
        return
    changed = delivery.paths(base,head)
    if controller in changed and (mode != "skip" or any(
            p == "deploy/docker-compose.ecs.yml" or p.startswith("services/api/") for p in changed)):
        raise ValueError("首次启用只能跳过发布，禁止混入 API 或 Compose")


def plan():
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    if os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch":
        import android_preview
        data, resume = android_preview.resolve()
        PLAN.write_text(json.dumps(data, ensure_ascii=False))
        output("version", data["version"])
        output("code", data["code"])
        output("ready", "true")
        output("resume", "true" if resume else "false")
        return
    if "pull_request" not in event and os.getenv("GITHUB_EVENT_NAME") == "push" and os.getenv("GITHUB_ACTIONS") == "true":
        from delivery_guard import guard as preflight
        import delivery
        approved = preflight("android")
        if approved["policy"] == "skip":
            return
        sha = os.environ["GITHUB_SHA"]
        old = metadata(latest())
        if old.get("sha") == sha:
            if (old["version"], old["code"], old["previous"], old["text"], delivery.digest(old["changes"])) != (
                    approved["version"], approved["code"], approved["previous"],
                    "；".join(old["changes"]), approved["aggregate"]):
                raise ValueError("published metadata differs from approved delivery")
            data = old
            output("resume", "true")
        else:
            rows = delivery.preview(approved, REPO, os.environ["DELIVERY_SIGNERS"], sha)
            data = dict(version=approved["version"], code=approved["code"], sha=sha,
                        previous=approved["previous"], text="；".join(rows), changes=rows)
        PLAN.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        output("version", data["version"])
        output("code", data["code"])
        output("ready","true")
        return
    preview = "pull_request" in event
    sha = os.environ["GITHUB_SHA"]
    pr = event["pull_request"] if preview else merged_pr(sha)
    mode = policy([item["name"] for item in pr["labels"]]) if pr else "skip"
    if preview and os.getenv("GITHUB_ACTIONS") == "true" and os.getenv("GITHUB_EVENT_NAME") == "pull_request":
        bootstrap_check(pr["base"]["sha"],pr["head"]["sha"],mode)
    if mode == "skip":
        summary("Android · release:skip，不创建版本或发布 APK")
        return
    tag = latest()
    old = metadata(tag)
    if not preview:
        guard(sha)
        if old.get("sha") == sha:
            PLAN.write_text(json.dumps(old), encoding="utf-8")
            output("ready", "true")
            output("resume", "true")
            summary(f"恢复 {tag} 公开附件验证和 OTA 同步")
            return
        raise ValueError("手工新发布必须核对受保护的预览审批")
    import android_preview
    import delivery
    head, base = pr["head"]["sha"], pr["base"]["sha"]
    signers = os.getenv("DELIVERY_SIGNERS", "")
    signed = delivery.intent(head, pr["head"]["ref"], base, REPO, signers)
    if signed:
        delivery.require(signed["policy"] == mode and signed["notes"] == notes(pr["body"]),
                         "PR 与签署不一致")
        rows = delivery.preview(signed, REPO, signers, head)
    else:
        rows = android_preview.snapshot(pr, base, tag, old)["changes"]
    version, code = bump(old["version"], old["code"], mode)
    summary(f"Android · {mode} · {tag} → {android_tag(version)} · versionCode {code} · {delivery.digest(rows)}")
    summary("\n".join("- " + line for line in rows))


def check_certificate(certs):
    # Build Tools 37 labels the same signing certificate by APK signature scheme.
    # Require exactly one known certificate line, even if other signers use a different scheme.
    lines = [line for line in certs.splitlines() if "certificate SHA-256 digest:" in line]
    digest = "certificate SHA-256 digest: " + CERT
    if lines not in (["Signer #1 " + digest], ["V2 Signer: " + digest]):
        raise ValueError("APK signing certificate mismatch")


def check_apk(path, data, sdk, url):
    certs = run(str(sdk / "apksigner"), "verify", "--print-certs", str(path))
    check_certificate(certs)
    badging = run(str(sdk / "aapt"), "dump", "badging", str(path))
    expected = "package: name='io.github.red060324.kirastream' versionCode='{}' versionName='{}'".format(
        data["code"], data["version"])
    if not badging.startswith(expected):
        raise ValueError("APK identity mismatch")
    parsed = urlsplit(url)
    if (parsed.scheme not in ("https", "http") or parsed.hostname in (None, "localhost", "127.0.0.1", "10.0.2.2")
            or parsed.username or parsed.query or parsed.fragment):
        raise ValueError("production API URL required")
    with zipfile.ZipFile(path) as archive:
        if not any((url.rstrip("/") + "/").encode() in archive.read(n)
                   for n in archive.namelist() if re.fullmatch(r"classes\d*\.dex", n)):
            raise ValueError("APK production API missing")


def publish(data, sdk, url):
    guard(data["sha"])
    tag = android_tag(data["version"])
    if latest() != data["previous"]:
        raise ValueError("release baseline changed")
    apk = Path(asset_name(tag))
    apk.write_bytes(Path("apps/android/app/build/outputs/apk/release/app-release.apk").read_bytes())
    check_apk(apk, data, sdk, url)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    checksum = Path(str(apk) + ".sha256")
    checksum.write_text(f"{digest}  {apk.name}\n")
    data["sha256"] = digest
    data["tag"] = tag
    PLAN.write_text(json.dumps(data, ensure_ascii=False))
    body = "\n".join("- " + line for line in data["changes"])
    # A draft can be resumed only when it belongs to this exact commit.
    drafts = [r for r in api_pages("releases?per_page=100") if r.get("tag_name") == tag]
    if run("git", "ls-remote", "--tags", "origin", "refs/tags/" + tag):
        raise ValueError("tag already exists")
    if drafts:
        if len(drafts) != 1 or not drafts[0].get("draft") or drafts[0].get("target_commitish") != data["sha"]:
            raise ValueError("conflicting release")
        run("gh", "release", "upload", tag, str(apk), str(checksum), str(PLAN), "--clobber")
    else:
        run("gh", "release", "create", tag, "--target", data["sha"], "--draft", "--title", tag,
            "--notes=" + body, str(apk), str(checksum), str(PLAN))
    guard(data["sha"])
    if latest() != data["previous"]:
        raise ValueError("another release was published")
    run("gh", "release", "edit", tag, "--target", data["sha"], "--notes=" + body, "--draft=false")


def verify_remote_tag(tag, sha):
    ref = "refs/tags/" + tag
    lines = run("git","ls-remote","--tags","origin",ref,ref+"^{}").splitlines()
    refs = {name: oid for oid, name in (line.split() for line in lines)}
    if ref not in refs or refs.get(ref+"^{}", refs[ref]) != sha:
        raise ValueError("remote tag does not resolve to approved commit")


def verify(data, sdk, url):
    tag, _ = resolve_release_tag(data)
    if latest() != tag:
        raise ValueError("not latest")
    verify_remote_tag(tag,data["sha"])
    with tempfile.TemporaryDirectory() as folder:
        name = asset_name(tag)
        for asset in (name, name + ".sha256"):
            run("curl", "--proto", "=https", "--proto-redir", "=https", "-fsSL",
                "--max-time", "90", "--retry", "3", "--retry-all-errors",
                "-o", str(Path(folder) / asset),
                f"https://github.com/{REPO}/releases/download/{tag}/{asset}")
        apk = Path(folder) / name
        digest = hashlib.sha256(apk.read_bytes()).hexdigest()
        if Path(str(apk) + ".sha256").read_text().strip() != f"{digest}  {name}":
            raise ValueError("public checksum mismatch")
        if data.get("sha256", digest) != digest:
            raise ValueError("uploaded APK mismatch")
        check_apk(apk, data, sdk, url)
    summary(f"{tag} 公开 APK 签名、版本、生产地址、SHA-256 通过 · {digest}")


def verify_ota(data, url):
    def get(path):
        with urlopen(urljoin(url.rstrip("/") + "/", path), timeout=10) as response:
            return json.load(response)
    version = data["version"]
    _, is_prefixed = resolve_release_tag(data)
    expected_url = ota.download_url(version) if is_prefixed else ota.legacy_url(version)
    info = get("api/v1/app/version")
    if (get("healthz")["status"] != "ok" or info["latestVersion"] != version or
            info["downloadUrl"] != expected_url or info["changelog"] != data.get("text", info["changelog"])):
        raise ValueError("OTA mismatch")
    summary("线上健康和 OTA 通过 · " + version)


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "plan":
        plan()
        sys.exit()
    url = os.environ["API_URL"]
    sdk = Path(os.environ.get("BUILD_TOOLS", "."))
    if cmd == "check":
        data = metadata(latest())
        verify(data, sdk, url)
        verify_ota(data, url)
        sys.exit()
    data = json.loads(PLAN.read_text())
    if cmd in ("publish", "verify") and os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch":
        import android_preview
        approved, resume = android_preview.resolve()
        if approved != data or resume != (cmd == "verify"):
            raise ValueError("手工发布输入变化")
    elif cmd in ("publish","verify") and os.getenv("GITHUB_ACTIONS") == "true":
        from delivery_guard import guard as preflight
        import delivery
        record = preflight("android")
        if (record["policy"] == "skip" or data["sha"] != os.environ["GITHUB_SHA"]
                or data["version"] != record["version"] or data["code"] != record["code"]
                or data["previous"] != record["previous"]
                or delivery.digest(data["changes"]) != record["aggregate"]
                or data["text"] != "；".join(data["changes"])):
            raise ValueError("release inputs changed")
        if cmd == "publish":
            delivery.preview(record, REPO, os.environ["DELIVERY_SIGNERS"], data["sha"])
    if cmd == "publish":
        publish(data, sdk, url)
    elif cmd == "verify":
        guard(data["sha"])
        verify(data, sdk, url)
        ota.validate(data["text"])
        output("version", data["version"])
        output("notes", base64.b64encode(data["text"].encode()).decode())
        output("script", base64.b64encode(Path(ota.__file__).read_bytes()).decode())
    elif cmd == "health":
        verify_ota(data, url)
    else:
        raise ValueError(cmd)
