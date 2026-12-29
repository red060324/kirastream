"""One local handoff per write. Only a digest crosses the Actions step boundary."""
import hashlib
import json
import os
from pathlib import Path
import stat
import sys

import delivery as d
from delivery import require
import delivery_current as current
import delivery_permit as permit
import release


def files_for(proof, request):
    """No filenames, commands, credentials or arbitrary destinations from step outputs."""
    stage = proof["stage"]
    if stage == "ecs-push":
        return [Path(os.environ["RUNNER_TEMP"], "image.tar")]
    if stage == "ecs-deploy":
        return [Path("deploy/docker-compose.ecs.yml")]
    files = [release.PLAN]
    if stage == "draft":
        name = release.asset_name(proof["target"])
        files.extend([Path(name), Path(name + ".sha256")])
    return files


def fingerprints(proof, request):
    hashes = []
    for path in files_for(proof, request):
        require(stat.S_ISREG(path.lstat().st_mode), "交付文件类型异常")
        digest = hashlib.sha256()
        with path.open("rb") as data:
            for chunk in iter(lambda: data.read(1024*1024), b""):
                digest.update(chunk)
        hashes.append(digest.hexdigest())
    return hashes


def stage_request(proof, request, payload):
    require(isinstance(payload, dict) and request in dict(current.REQUESTS[proof["stage"]]),
            "缺少明确写入内容")
    record = dict(proof=d.digest(proof), request=request, payload=payload, files=fingerprints(proof, request))
    raw = json.dumps(record, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
    require(0 < len(raw) <= 1024*1024, "写入内容过大")
    key = hashlib.sha256(raw).hexdigest()
    filename = Path(os.environ["RUNNER_TEMP"], "delivery-ready-" + key)
    with os.fdopen(os.open(filename, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as out:
        out.write(raw)
    release.output("ready_key", key)


def load_request(proof, request, key):
    require(permit.HASH.fullmatch(key), "缺少写入准备记录")
    filename = Path(os.environ["RUNNER_TEMP"], "delivery-ready-" + key)
    with os.fdopen(os.open(filename, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as inp:
        info = os.fstat(inp.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid() and info.st_nlink == 1
                and stat.S_IMODE(info.st_mode) == 0o600 and 0 < info.st_size <= 1024*1024, "传递文件异常")
        raw = inp.read(1024*1024 + 1)
    filename.unlink()
    require(hashlib.sha256(raw).hexdigest() == key, "写入准备记录已变化")
    saved = json.loads(raw)
    require(saved["proof"] == d.digest(proof) and saved["request"] == request
            and saved["files"] == fingerprints(proof, request), "写入声明或输入已变化")
    return saved["payload"]


def submit(operation):
    proof = permit.decode(os.environ["DELIVERY_GRANT"])
    stage = proof["stage"]
    request = operation if stage == "draft" else "apply"
    expected = request if stage == "draft" else ("ota-prepare" if stage == "ota-recover" else stage)
    require(operation == expected and request in dict(current.REQUESTS[stage]), "写入身份不符")
    key = os.environ["READY_KEY"]
    if key == "verified":
        permit.check_binding(proof)
        require(stage in ("draft", "ecs-push"), "此写点不支持跳过")
        if stage == "ecs-push":
            require(proof["target"] == "sha256:" + os.environ["DELIVERY_CONTENT"], "镜像目标有误")
            release.output("digest", proof["target"])
        return
    payload = load_request(proof, request, key)
    if stage in ("draft", "public"):
        release.validate_operation(stage, request, proof["target"], payload)
        permit.finish(proof, request)
        release.send_operation(stage, request, proof["target"], payload)
    elif stage == "ecs-push":
        import delivery_image
        require(payload == {"content": proof["content"]}, "镜像摘要已变化")
        permit.finish(proof, request)
        delivery_image.push_prepared(payload["content"])
    else:
        import ota_remote
        ota_remote.validate_request(stage, proof["target"], payload)
        if stage.startswith("ota-"):
            import ota
            release.check_public_assets(ota.parse(release.PLAN.read_bytes()))
        permit.finish(proof, request)
        ota_remote.send_prepared(payload)


if __name__ == "__main__":
    try:
        submit(sys.argv[1])
    except Exception:
        sys.exit("写入未确认。先核对原提交的授权、尝试、目标和远端结果，禁止直接补写。")
