"""Runs on ECS with Python 3.6. Never execute notes as shell code."""
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.request import urlopen

LEGACY_URL = "https://github.com/red060324/kirastream/releases/tag/v"
URL = LEGACY_URL


def version(value):
    if not re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", value):
        raise ValueError("invalid version")
    return tuple(map(int, value.split(".")))


def legacy_url(ver):
    version(ver)
    return LEGACY_URL + ver


def download_url(ver):
    version(ver)
    return "https://github.com/red060324/kirastream/releases/download/android-v{0}/KiraStream-android-v{0}.apk".format(ver)


def validate(text):
    if not text or len(text) > 1200 or not text.isprintable() or any(c in text for c in "'\"`$\\#"):
        raise ValueError("invalid OTA text")


def render(old, new, text):
    validate(text)
    fields = {"KIRASTREAM_LATEST_APP_VERSION": new, "KIRASTREAM_RELEASE_URL": download_url(new),
              "KIRASTREAM_RELEASE_CHANGELOG": text}
    rows = old.splitlines()
    for key, value in fields.items():
        indices = [i for i, row in enumerate(rows) if row.startswith(key + "=")]
        if len(indices) > 1:
            raise ValueError("duplicate OTA keys")
        if key == "KIRASTREAM_LATEST_APP_VERSION":
            if not indices or version(rows[indices[0]].split("=", 1)[1]) > version(new):
                raise ValueError("missing version or downgrade")
        if indices:
            rows[indices[0]] = key + "=" + value
        else:
            rows.append(key + "=" + value)
    return "\n".join(rows) + "\n"


def replace(path, content):
    info = path.stat()
    with tempfile.NamedTemporaryFile(dir=str(path.parent), delete=False) as tmp:
        tmp.write(content.encode("utf-8"))
        os.fchown(tmp.fileno(), info.st_uid, info.st_gid)
        os.fchmod(tmp.fileno(), info.st_mode & 0o777)
    os.replace(tmp.name, str(path))


def current_api_image():
    try:
        image = subprocess.check_output(
            ["docker", "inspect", "--format", "{{.Config.Image}}", "kirastream-api"],
            timeout=10,
            stderr=subprocess.DEVNULL,
        ).decode("utf-8").strip()
        return image or None
    except Exception:
        return None


def apply(new, text):
    path = Path("/etc/kirastream.env")
    cmd = ["docker", "compose", "-f", "/opt/kirastream/docker-compose.ecs.yml",
           "up", "-d", "--force-recreate", "--no-deps", "api"]
    compose_env = os.environ.copy()
    if not compose_env.get("KIRASTREAM_IMAGE"):
        running_image = current_api_image()
        if running_image:
            compose_env["KIRASTREAM_IMAGE"] = running_image
    expected_url = download_url(new)
    old = path.read_text(encoding="utf-8")
    updated = render(old, new, text)
    replace(path, updated)
    try:
        subprocess.check_call(cmd, env=compose_env, timeout=120)
        for _ in range(20):
            try:
                def get(route):
                    with urlopen("http://127.0.0.1:8080" + route, timeout=3) as response:
                        return json.loads(response.read())
                data = get("/api/v1/app/version")
                if (get("/healthz")["status"] == "ok" and data["latestVersion"] == new
                        and data["downloadUrl"] == expected_url and data["changelog"] == text):
                    return
            except (OSError, ValueError, KeyError):
                pass
            time.sleep(2)
        raise RuntimeError("OTA health check failed")
    except Exception:
        replace(path, old)
        subprocess.check_call(cmd, env=compose_env, timeout=120)
        raise


if __name__ == "__main__":
    # Only the ECS entry point needs this POSIX lock. Windows packaging imports version().
    import fcntl

    with open("/var/lock/kirastream-ota.lock", "w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        apply(os.environ["APP_VERSION"], base64.b64decode(os.environ["NOTES64"]).decode("utf-8"))
