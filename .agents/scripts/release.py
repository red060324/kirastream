"""Plan, verify and publish one Android release at a trusted main commit."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from urllib.parse import urlsplit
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
    data = ota.parse(run("curl", "--proto", "=https", "--proto-redir", "=https", "-fsSL",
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
        old = metadata(latest(), published_sha=sha)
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


def signed_candidate(data, sdk, url, source):
    tag = android_tag(data["version"])
    apk = Path(asset_name(tag))
    apk.write_bytes(source.read_bytes())
    check_apk(apk, data, sdk, url)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    expected = os.getenv("DELIVERY_CONTENT")
    if expected and digest != expected:
        raise ValueError("staged APK changed")
    checksum = Path(str(apk) + ".sha256")
    checksum.write_text(f"{digest}  {apk.name}\n")
    data.update(sha256=digest, tag=tag)
    PLAN.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    return apk, checksum, PLAN


def draft_state(data):
    tag = android_tag(data["version"])
    drafts = [r for r in api_pages("releases?per_page=100") if r.get("tag_name") == tag]
    if run("git", "ls-remote", "--tags", "origin", "refs/tags/" + tag):
        raise ValueError("tag already exists")
    if not drafts:
        return None
    if (len(drafts) != 1 or drafts[0].get("draft") is not True or drafts[0].get("prerelease")
            or drafts[0].get("target_commitish") != data["sha"]):
        raise ValueError("conflicting release")
    return drafts[0]


def assets(draft, files):
    """Verify all previously uploaded assets before filling any missing one."""
    entries = draft["assets"]
    remaining = {f.name: f for f in files}
    for asset in entries:
        file = remaining.pop(asset["name"], None)
        if not file or asset["state"] != "uploaded" or asset["size"] != file.stat().st_size:
            raise ValueError("unexpected draft asset")
        digest = "sha256:" + hashlib.sha256(file.read_bytes()).hexdigest()
        if asset.get("digest") != digest:
            raise ValueError("draft asset digest mismatch or unavailable")
    return [str(f) for f in remaining.values()]


def draft_identity(draft):
    """Counters and presentation fields can change as a result of downloading an asset."""
    import delivery
    if draft is None:
        return None
    rid = draft["id"]
    url = f"https://uploads.github.com/repos/{REPO}/releases/{rid}/assets" + "{?name,label}"
    if (type(rid) is not int or rid <= 0 or draft["upload_url"] != url
            or any(type(a["id"]) is not int or a["id"] <= 0 for a in draft["assets"])
            or len(set(a["id"] for a in draft["assets"])) != len(draft["assets"])):
        raise ValueError("invalid draft identity")
    return delivery.digest([
        rid, draft["tag_name"], draft["target_commitish"], draft["draft"], draft["prerelease"],
        draft["name"], draft["body"],
        sorted([a[k] for k in ("id", "name", "state", "size", "digest")] for a in draft["assets"])])


def payload_for(data, draft):
    return dict(data=data, draft=draft_identity(draft), release_id=draft["id"] if draft else None)


def validate_operation(stage, request, tag, payload):
    data = ota.parse(PLAN.read_bytes())
    current = draft_state(data)
    if (tag != android_tag(data["version"]) or payload != payload_for(data, current)
            or (current is None) != (stage == "draft" and request == "create")):
        raise ValueError("draft changed before write")


def upload_asset(rid, path):
    """Use only the checked GitHub upload endpoint for this ID. Never follow redirects."""
    from http.client import HTTPSConnection
    from urllib.parse import urlencode
    endpoint = f"/repos/{REPO}/releases/{rid}/assets?" + urlencode({"name": path.name})
    headers = {"Authorization": "Bearer " + os.environ["GH_TOKEN"], "User-Agent": "kirastream-release",
               "Content-Type": "application/octet-stream", "Content-Length": str(path.stat().st_size)}
    conn = HTTPSConnection("uploads.github.com", timeout=90)
    try:
        with path.open("rb") as body:
            conn.request("POST", endpoint, body, headers)
        response = conn.getresponse()
        if response.status != 201:
            raise ValueError("unconfirmed attachment")
        item = json.loads(response.read(65536))
        if assets({"assets": [item]}, [path]):
            raise ValueError("unconfirmed bytes")
    finally:
        conn.close()


def send_operation(stage, request, tag, payload):
    data = payload["data"]
    rid = payload["release_id"]
    body = "\n".join("- " + row for row in data["changes"])
    if stage == "public":
        output("publication_attempted", "true")
        run("gh", "api", "--method", "PATCH", f"repos/{REPO}/releases/{rid}",
            "-f", "target_commitish=" + data["sha"], "-f", "tag_name=" + tag,
            "-f", "body=" + body, "-F", "draft=false")
    elif request == "create":
        run("gh", "release", "create", tag, "--repo", REPO, "--target", data["sha"], "--draft",
            "--title", tag, "--notes=" + body)
    else:
        name = asset_name(tag)
        file = {"apk": Path(name), "checksum": Path(name + ".sha256"), "metadata": PLAN}[request]
        upload_asset(rid, file)


def write_draft(data, files, *, part=None):
    """Each independently retryable external request gets a separate authorization."""
    from delivery_guard import before_write
    tag = android_tag(data["version"])
    actions = dict(zip(("apk", "checksum", "metadata"), files))
    if part is not None and part not in ("create", *actions):
        raise ValueError("unexpected release operation")
    for op in (("create", *actions) if part is None else (part,)):
        draft = draft_state(data)
        if draft is None and op != "create":
            raise ValueError("draft not confirmed")
        payload = payload_for(data, draft)
        if draft is not None:
            remaining = assets(draft, files)
            if op == "create" or str(actions[op]) not in remaining:
                if part is not None:
                    output("ready_key", "verified")
                continue
        if before_write("draft", tag, request=op, payload=payload):
            send_operation("draft", op, tag, payload)


def public(data, sdk, url):
    """Independently fetch and verify the original draft after the protected transition."""
    from delivery_guard import before_write
    tag = android_tag(data["version"])
    draft = draft_state(data)
    if draft is None or len(draft["assets"]) != 3:
        raise ValueError("missing original draft assets")
    with tempfile.TemporaryDirectory() as folder:
        name = asset_name(tag)
        files = [Path(folder, item) for item in (name, name + ".sha256", PLAN.name)]
        if sorted(a["name"] for a in draft["assets"]) != sorted(f.name for f in files):
            raise ValueError("unexpected draft assets")
        for item in draft["assets"]:
            if (type(item["id"]) is not int or item["id"] < 1 or
                    not 0 < item["size"] <= (300 * 1024 * 1024 if item["name"] == name else ota.MAX_BYTES)):
                raise ValueError("invalid draft asset")
            with Path(folder, item["name"]).open("xb") as out:
                subprocess.run(["gh", "api", "-H", "Accept: application/octet-stream",
                                f"repos/{REPO}/releases/assets/{item['id']}"], stdout=out, check=True, timeout=90)
        candidate = ota.parse(files[2].read_bytes())
        digest = hashlib.sha256(files[0].read_bytes()).hexdigest()
        if (assets(draft, files) or candidate != data or data.get("tag") != tag
                or data.get("sha256") != digest or files[2].read_bytes() != PLAN.read_bytes()
                or files[1].read_bytes() != f"{digest}  {name}\n".encode()):
            raise ValueError("draft approval or identity mismatch")
        check_apk(files[0], candidate, sdk, url)
        payload = payload_for(data, draft)
        if draft_identity(draft_state(data)) != payload["draft"]:
            raise ValueError("draft changed during verification")
        if before_write("public", tag, payload=payload):
            send_operation("public", "apply", tag, payload)


def publish(data, sdk, url):
    # Only the original strict path may build and publish in one job.
    import delivery_queue
    if delivery_queue.Policy.read().enforced:
        raise ValueError("individual release permits required")
    guard(data["sha"])
    if latest() != data["previous"]:
        raise ValueError("release baseline changed")
    source = Path("apps/android/app/build/outputs/apk/release/app-release.apk")
    files = signed_candidate(data, sdk, url, source)
    write_draft(data, files)
    public(data, sdk, url)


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


def verify_public_record(data):
    """A resume must match both the original approval and the public bytes."""
    import delivery
    tag, _ = resolve_release_tag(data)
    rows = data["changes"]
    if (not isinstance(rows, list) or not rows or not all(isinstance(row, str) for row in rows)
            or data["text"] != "；".join(rows) or data["sha"] != os.environ["GITHUB_SHA"]
            or not re.fullmatch("[a-f0-9]{64}", data.get("sha256", ""))):
        raise ValueError("missing original Android release proof")
    ota.validate(data["text"])
    if os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        approved, published = android_preview.resolve()
        if not published or approved != data:
            raise ValueError("published preview differs from original approval")
    else:
        from delivery_guard import guard as preflight
        signed = preflight("android")
        if (signed["policy"] == "skip" or
                (signed["version"], signed["code"], signed["previous"], signed["aggregate"]) !=
                (data["version"], data["code"], data["previous"], delivery.digest(rows))):
            raise ValueError("published notes differ from original signature")
    if latest() != tag or metadata(tag, published_sha=data["sha"]) != data:
        raise ValueError("public release metadata mismatch")
    check_public_assets(data)


def check_public_assets(data):
    """Bind the public listing to the original verified APK, checksum and release.json."""
    tag, _ = resolve_release_tag(data)
    name = asset_name(tag)
    raw = PLAN.read_bytes()
    if ota.parse(raw) != data:
        raise ValueError("public release plan changed")
    checksum = (data["sha256"] + "  " + name + "\n").encode()
    expected = {name: (None, data["sha256"]),
                name + ".sha256": (len(checksum), hashlib.sha256(checksum).hexdigest()),
                PLAN.name: (len(raw), hashlib.sha256(raw).hexdigest())}
    items = public_record(tag, data["changes"]).get("assets")
    if not isinstance(items, list) or len(items) != len(expected):
        raise ValueError("missing public release assets")
    seen = set()
    for item in items:
        asset_id, size = item.get("id"), item.get("size")
        key = item.get("name")
        if (type(asset_id) is not int or asset_id <= 0 or asset_id in seen or key not in expected
                or item.get("state") != "uploaded" or type(size) is not int or not 0 < size <= 300 * 1024 * 1024):
            raise ValueError("unexpected public release asset")
        seen.add(asset_id)
        required_size, sha = expected.pop(key)
        if (required_size is not None and size != required_size) or item.get("digest") != "sha256:" + sha:
            raise ValueError("public release asset digest or size changed")


def public_record(tag, rows):
    public = api("releases/tags/" + tag)
    if (public.get("tag_name") != tag or public.get("draft") is not False or
            public.get("prerelease") is not False or
            public.get("body") != "\n".join("- " + row for row in rows)):
        raise ValueError("public release notes mismatch")
    return public


def verify_ota(data, url):
    tag, _ = resolve_release_tag(data)
    expected = ota.fields(data["version"], tag, data.get("text"))
    ota.probe(url, expected, urlopen)
    summary("线上健康和 OTA 四字段通过 · " + data["version"])


if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "plan":
        if PLAN.exists() or PLAN.is_symlink():
            raise ValueError("refuse existing release plan")
        plan()
        if PLAN.exists():
            current = ota.parse(PLAN.read_bytes())
            output("target", resolve_release_tag(current)[0])
            if "sha256" in current:
                if not re.fullmatch("[a-f0-9]{64}", current["sha256"]):
                    raise ValueError("invalid public checksum")
                output("content", current["sha256"])
        sys.exit()
    url = os.environ["API_URL"]
    sdk = Path(os.environ.get("BUILD_TOOLS", "."))
    if cmd == "check":
        data = metadata(latest())
        verify(data, sdk, url)
        verify_ota(data, url)
        sys.exit()
    data = ota.parse(PLAN.read_bytes())
    writing = cmd in ("publish", "draft", "public")
    if (writing or cmd in ("verify", "health")) and os.getenv("GITHUB_EVENT_NAME") == "workflow_dispatch":
        import android_preview
        approved, resume = android_preview.resolve()
        actual = data if cmd != "draft" else {k: v for k, v in data.items() if k not in ("sha256", "tag")}
        if approved != actual or resume == writing:
            raise ValueError("手工发布输入变化")
    elif (writing or cmd in ("verify", "health")) and os.getenv("GITHUB_ACTIONS") == "true":
        from delivery_guard import guard as preflight
        import delivery
        record = preflight("android")
        if (record["policy"] == "skip" or data["sha"] != os.environ["GITHUB_SHA"]
                or data["version"] != record["version"] or data["code"] != record["code"]
                or data["previous"] != record["previous"]
                or delivery.digest(data["changes"]) != record["aggregate"]
                or data["text"] != "；".join(data["changes"])):
            raise ValueError("release inputs changed")
        if writing:
            delivery.preview(record, REPO, os.environ["DELIVERY_SIGNERS"], data["sha"])
    if cmd == "publish":
        publish(data, sdk, url)
    elif cmd == "draft":
        files = signed_candidate(data, sdk, url, Path(os.environ["RUNNER_TEMP"], "release.apk"))
        write_draft(data, files, part=sys.argv[2])
    elif cmd == "public":
        # Rebuild the exact manifest the original signing job uploaded. Never
        # infer the expected bytes from a potentially replaced private draft.
        import delivery_queue
        if not delivery_queue.Policy.read().enforced or not re.fullmatch("[a-f0-9]{64}", os.environ["DELIVERY_CONTENT"]):
            raise ValueError("missing original APK digest")
        data.update(sha256=os.environ["DELIVERY_CONTENT"], tag=android_tag(data["version"]))
        PLAN.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
        public(data, sdk, url)
    elif cmd == "verify":
        import delivery_queue
        if not delivery_queue.Policy.read().enforced or os.getenv("GITHUB_EVENT_NAME") != "push":
            guard(data["sha"])
        verify(data, sdk, url)
        verify_public_record(data)
        output("version", data["version"])
        output("sha256", data["sha256"])
    elif cmd == "health":
        verify_public_record(data)
        verify_ota(data, url)
    else:
        raise ValueError(cmd)
