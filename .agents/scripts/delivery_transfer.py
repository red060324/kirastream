"""Retrieve only the immutable encrypted artifact named by the protected build job."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

from delivery import require
import release

MAX = 512 * 1024 * 1024


def receive(lane):
    env = os.environ
    require(lane in ("android", "ecs") and env["GITHUB_REPOSITORY"] == release.REPO
            and env["GITHUB_REF"] == "refs/heads/main" and env["ARTIFACT_ID"].isascii()
            and env["ARTIFACT_ID"].isdigit() and int(env["ARTIFACT_ID"]) > 0, "无效中转输入")
    run, attempt = int(env["GITHUB_RUN_ID"]), int(env["GITHUB_RUN_ATTEMPT"])
    path = "actions/artifacts/" + env["ARTIFACT_ID"]
    record = release.api(path)
    require(record["id"] == int(env["ARTIFACT_ID"]) and record["expired"] is False and
            record["workflow_run"]["id"] == run and record["workflow_run"]["head_sha"] == env["GITHUB_SHA"]
            and record["name"] == f"{lane}-{run}-{attempt}" and 0 < record["size_in_bytes"] <= MAX + 65536,
            "中转作业或尝试不匹配")
    with tempfile.TemporaryDirectory() as folder:
        archive = Path(folder, "candidate.zip")
        with archive.open("xb") as out:
            subprocess.run(["gh", "api", f"repos/{release.REPO}/{path}/zip"], stdout=out, check=True, timeout=90)
        require(archive.stat().st_size == record["size_in_bytes"], "中转文件不完整")
        name = lane + ".sealed"
        with zipfile.ZipFile(archive) as source:
            require(source.namelist() == [name] and 412 < source.getinfo(name).file_size <= MAX,
                    "中转归档格式变化")
            result = source.read(name)
        require(hashlib.sha256(result).hexdigest() == env["SEALED_SHA"], "中转摘要不符")
        with Path(env["RUNNER_TEMP"], name).open("xb") as out:
            os.fchmod(out.fileno(), 0o600)
            out.write(result)


if __name__ == "__main__":
    try:
        receive(sys.argv[1])
    except Exception:
        sys.exit("无法验证原始加密制品，请从原任务完整恢复")
