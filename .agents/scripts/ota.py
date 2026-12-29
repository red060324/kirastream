"""Shared Android metadata and legacy transition path (ECS Python 3.6).

This module is also imported on Windows. Only the preinstalled host entry
point takes the POSIX lock. No code or shell fragment is supplied over SSH.
"""
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
import time
from urllib.request import urlopen

LEGACY_URL = "https://github.com/red060324/kirastream/releases/tag/v"
URL = LEGACY_URL
LOCAL = "http://127.0.0.1:8080"
MAX_BYTES = 16 * 1024


def version(value):
    if not isinstance(value, str) or not re.fullmatch(
            r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", value):
        raise ValueError("invalid version")
    return tuple(map(int, value.split(".")))


def legacy_url(ver):
    version(ver)
    return LEGACY_URL + ver


def download_url(ver):
    version(ver)
    return "https://github.com/red060324/kirastream/releases/download/android-v{0}/KiraStream-android-v{0}.apk".format(ver)


def validate(text):
    if (not isinstance(text, str) or not text.strip() or len(text) > 1200
            or not text.isprintable() or any(c in text for c in "'\"`$\\#")):
        raise ValueError("invalid OTA text")


def fields(ver, tag, notes):
    version(ver)
    validate(notes)
    if tag == "v" + ver:
        url = legacy_url(ver)
    elif tag == "android-v" + ver:
        url = download_url(ver)
    else:
        raise ValueError("invalid OTA tag")
    return dict(latestVersion=ver, minSupportedVersion="0.1.0", downloadUrl=url, changelog=notes)


def parse(raw):
    def unique(pairs):
        obj = dict(pairs)
        if len(obj) != len(pairs):
            raise ValueError("duplicate JSON key")
        return obj

    if isinstance(raw, bytes):
        raw = raw.decode("utf-8")
    return json.loads(raw, object_pairs_hook=unique)


def get_json(url, opener):
    with opener(url, timeout=5) as response:
        if getattr(response, "status", 200) != 200 or (hasattr(response, "geturl") and response.geturl() != url):
            raise ValueError("unexpected OTA HTTP status or redirect")
        raw = response.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            raise ValueError("oversized OTA response")
        result = parse(raw)
        if not isinstance(result, dict):
            raise ValueError("invalid OTA response")
        return result


def probe(base, expected, opener=None):
    root = base.rstrip("/")
    get = opener or urlopen
    info = get_json(root + "/api/v1/app/version", get)
    health = get_json(root + "/healthz", get)
    if health.get("status") != "ok" or any(
            not isinstance(info.get(k), str) or info[k] != expected[k]
            for k in ("latestVersion", "minSupportedVersion", "downloadUrl", "changelog")):
        raise ValueError("OTA mismatch")


def wait_local(expected):
    for _ in range(20):
        try:
            probe(LOCAL, expected)
            return
        except (OSError, ValueError):
            time.sleep(2)
    raise RuntimeError("OTA health check failed")


def render(old, new, text, tag=None):
    info = fields(new, tag if tag is not None else "android-v" + new, text)
    entries = {"KIRASTREAM_LATEST_APP_VERSION": new, "KIRASTREAM_RELEASE_URL": info["downloadUrl"],
               "KIRASTREAM_RELEASE_CHANGELOG": text}
    rows = old.splitlines()
    for key, value in entries.items():
        indices = [i for i, row in enumerate(rows) if re.match(r"^\s*(?:export\s+)?" + key + r"\s*=", row)]
        if len(indices) > 1 or (indices and not rows[indices[0]].startswith(key + "=")):
            raise ValueError("ambiguous OTA keys")
        if key == "KIRASTREAM_LATEST_APP_VERSION":
            if not indices or version(rows[indices[0]].split("=", 1)[1]) > version(new):
                raise ValueError("missing version or downgrade")
        if indices:
            rows[indices[0]] = key + "=" + value
        else:
            rows.append(key + "=" + value)
    return "\n".join(rows) + "\n"


def atomic(path, body, mode=0o644, owner=None):
    """Do not report a new generation until both file and directory are durable."""
    fd, name = tempfile.mkstemp(dir=str(path.parent), prefix=".kirastream-")
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(body)
            if owner is not None:
                os.fchown(out.fileno(), *owner)
            os.fchmod(out.fileno(), mode)
            out.flush()
            os.fsync(out.fileno())
        os.replace(name, str(path))
        name = None
        fd = os.open(str(path.parent), os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    finally:
        if name is not None:
            os.unlink(name)


def replace(path, content):
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
        raise ValueError("untrusted environment")
    atomic(path, content.encode("utf-8"), info.st_mode & 0o777, (info.st_uid, info.st_gid))


def current_api_image():
    return subprocess.check_output(
        ["docker", "inspect", "--format", "{{.Config.Image}}", "kirastream-api"],
        timeout=10, stderr=subprocess.DEVNULL,
    ).decode("utf-8").strip()


def apply(new, text, tag=None):
    """Only for an explicitly environment-backed host, under its bounded lock."""
    path = Path("/etc/kirastream.env")
    cmd = ["docker", "compose", "-f", "/opt/kirastream/docker-compose.ecs.yml",
           "up", "-d", "--force-recreate", "--no-deps", "api"]
    compose_env = os.environ.copy()
    pinned = current_api_image()
    if not pinned:
        raise RuntimeError("missing current API image")
    compose_env.update(KIRASTREAM_IMAGE=pinned, KIRASTREAM_OTA_MODE="env")
    expected = fields(new, tag if tag is not None else "android-v" + new, text)
    old = path.read_text(encoding="utf-8")
    updated = render(old, new, text, tag)
    if updated == old:
        try:
            probe(LOCAL, expected)
            return
        except (OSError, ValueError):
            pass
    replace(path, updated)
    try:
        subprocess.check_call(cmd, env=compose_env, timeout=120, stdout=subprocess.DEVNULL)
        wait_local(expected)
    except Exception:
        replace(path, old)
        subprocess.check_call(cmd, env=compose_env, timeout=120, stdout=subprocess.DEVNULL)
        raise


if __name__ == "__main__":
    raise SystemExit("Use the preinstalled restricted OTA host entry point.")
