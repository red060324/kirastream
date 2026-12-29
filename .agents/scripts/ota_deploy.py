"""ECS Docker adapter. Installed by an operator, never copied by a release."""
import os
from pathlib import Path
import re
import subprocess
import time
import uuid

import ota
from ota_store import digest, read, require

REPO = "crpi-80dvxw9gjxwditzc-vpc.cn-hangzhou.personal.cr.aliyuncs.com/red-1/kirastream-api"
CONTAINER = "kirastream-api"
ROOT = Path("/var/lib/kirastream-ota")
MOUNT = "/run/kirastream-ota/"
COMPOSE = Path("/opt/kirastream/docker-compose.ecs.yml")
ENV = Path("/opt/kirastream/.env")
APP_ENV = Path("/etc/kirastream.env")


def pinned(image):
    require(re.fullmatch(re.escape(REPO) + "@sha256:[a-f0-9]{64}", image), "untrusted ECS image")
    return image


def docker(*args, **kwargs):
    return subprocess.check_output(["docker"] + list(args), timeout=kwargs.get("timeout", 15),
                                   env=kwargs.get("env"), stderr=subprocess.DEVNULL).decode("utf-8").strip()


def image_info(image, compose, sha=None):
    # The immutable registry digest must bind both the trusted build commit
    # and the exact Compose file. A caller-supplied checksum alone is insufficient.
    item, = ota.parse(docker("image", "inspect", pinned(image)))
    labels = item["Config"].get("Labels") or {}
    revision = labels.get("org.opencontainers.image.revision", "")
    require(labels.get("io.kirastream.ota-format") == "1"
            and labels.get("io.kirastream.compose-sha256") == compose
            and re.fullmatch("[0-9a-f]{40}", revision) and (sha is None or revision == sha)
            and re.fullmatch("sha256:[0-9a-f]{64}", item["Id"]), "incompatible API image")
    return item["Id"]


def configured(body, name, default=None):
    pattern = r"^\s*(?:export\s+)?" + name + r"\s*="
    rows = [line for line in body.splitlines() if re.match(pattern, line)]
    if not rows and default is not None:
        return default
    require(len(rows) == 1 and rows[0].startswith(name + "="), "ambiguous ECS environment")
    return rows[0].split("=", 1)[1]


def settings(body, image, mode):
    entries = ("KIRASTREAM_IMAGE", "KIRASTREAM_OTA_MODE")
    for name in entries:
        configured(body, name, "")
    lines = [row for row in body.splitlines() if not row.startswith(tuple(name + "=" for name in entries))]
    lines.extend(["KIRASTREAM_IMAGE=" + pinned(image), "KIRASTREAM_OTA_MODE=" + mode])
    return "\n".join(lines) + "\n"


class API:
    root = ROOT
    compose = COMPOSE
    env = ENV
    app_env = APP_ENV

    def config(self):
        return read(self.env, 128 * 1024).decode("utf-8")

    def running(self, mode, compatible=False):
        config = self.config()
        image = pinned(configured(config, "KIRASTREAM_IMAGE"))
        require(configured(config, "KIRASTREAM_OTA_MODE", "env") == mode, "OTA mode mismatch")
        item, = ota.parse(docker("inspect", CONTAINER))
        require(item["State"]["Running"] is True and item["Config"]["Image"] == image
                and re.fullmatch("sha256:[a-f0-9]{64}", item["Image"]), "unexpected running API image")
        modes = [x for x in item["Config"]["Env"] if x.startswith("KIRASTREAM_OTA_MODE=")]
        require(modes == ["KIRASTREAM_OTA_MODE=" + mode] or
                (mode == "env" and not compatible and not modes), "unexpected API mode")
        compose = digest(read(self.compose))
        if mode == "live" or compatible:
            require(image_info(image, compose) == item["Image"], "API image ID mismatch")
            require(docker("exec", CONTAINER, "id", "-u") == "10001", "invalid API UID")
            for name in ("state", "snapshots"):
                mounted = [m for m in item["Mounts"] if m["Destination"] == MOUNT + name]
                require(len(mounted) == 1 and mounted[0]["Type"] == "bind"
                        and mounted[0]["Source"] == str(self.root / name) and mounted[0]["RW"] is False,
                        "missing read-only OTA bind mount")
        return dict(image=image, imageId=item["Image"], compose=compose, container=item["Id"])

    def check_mount(self, store, key):
        for path in [store.state, store.pointer] + store.files(key):
            mounted = MOUNT + path.parent.name + "/" + path.name
            require(docker("exec", CONTAINER, "sha256sum", mounted).split()[0] == digest(read(path)),
                    "API cannot read mounted records")

    def check_reader(self, image, expected):
        # An environment-only binary could return the very same version at
        # activation. Run the candidate without legacy input or networking.
        name = "kirastream-ota-check-" + uuid.uuid4().hex
        mounts = []
        for directory in ("state", "snapshots"):
            mounts.extend(["--mount", "type=bind,src={},dst={},readonly".format(
                self.root / directory, MOUNT + directory)])
        try:
            docker("run", "-d", "--rm", "--pull", "never", "--name", name, "--network", "none",
                   "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                   "-e", "KIRASTREAM_OTA_MODE=live", "-e", "KIRASTREAM_DATA_DIR=",
                   "-e", "KIRASTREAM_LATEST_APP_VERSION=", "-e", "KIRASTREAM_RELEASE_URL=",
                   "-e", "KIRASTREAM_RELEASE_CHANGELOG=", *mounts, pinned(image))
            for _ in range(10):
                try:
                    def get(route):
                        return ota.parse(docker("exec", name, "wget", "-T", "2", "-qO-",
                                                ota.LOCAL + route, timeout=4))
                    require(get("/healthz")["status"] == "ok" and get("/api/v1/app/version") == expected,
                            "candidate is not a compatible OTA reader")
                    return
                except subprocess.CalledProcessError:
                    time.sleep(0.3)
            raise RuntimeError("candidate OTA read failed")
        finally:
            docker("rm", "-f", "-v", name)

    def pull(self, image, compose, sha):
        docker("pull", pinned(image), timeout=300)
        return image_info(image, compose, sha)

    def up(self, image, mode):
        env = dict(os.environ, KIRASTREAM_IMAGE=pinned(image), KIRASTREAM_OTA_MODE=mode)
        docker("compose", "-f", str(self.compose), "up", "-d", "--no-deps", "api", env=env, timeout=120)

    def legacy(self):
        body = read(self.app_env, 128 * 1024).decode("utf-8")
        version = configured(body, "KIRASTREAM_LATEST_APP_VERSION")
        url = configured(body, "KIRASTREAM_RELEASE_URL")
        tag = ("v" if url == ota.legacy_url(version) else "android-v") + version
        fields = ota.fields(version, tag, configured(body, "KIRASTREAM_RELEASE_CHANGELOG"))
        require(fields["downloadUrl"] == url, "unverified environment download URL")
        return fields
