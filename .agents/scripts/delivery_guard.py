"""Main-only preflight before requesting a production environment."""
import os
import sys
import re
import time
import delivery as d
import release
import ota
import ota_actions as actions
from delivery import require


def guard(kind):
    env = os.environ
    sha = env["GITHUB_SHA"]
    d.require(env["GITHUB_REPOSITORY"] == release.REPO and env["DELIVERY_MODE"]=="merge", "交付未启用")
    release.guard(sha)
    d.require(sha not in env.get("DELIVERY_STOPPED","").split(), "已终止的交付")
    d.require(not env.get("DELIVERY_REPLACEMENT","").startswith(sha+":"), "已有替代任务")
    if env["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        d.require(kind == "ecs" and env.get("DELIVERY_MANUAL_ECS")==sha, "手工部署必须匹配主干授权")
        return
    d.require(env["GITHUB_EVENT_NAME"]=="push","非主干推送")
    data = d.merged_intent(sha,release.REPO,env["DELIVERY_SIGNERS"])
    pr = release.merged_pr(sha)
    d.require(pr and pr["head"]["sha"] == d.git("rev-parse",sha+"^2")
              and pr["head"]["ref"] == data["branch"],"合入记录不符")
    labels = [x["name"] for x in pr["labels"] if x["name"].startswith("release:")]
    d.require(labels == ["release:"+data["policy"]] and
              release.notes(pr["body"]) == data["notes"],"合入后策略或说明变化")
    if kind == "ecs":
        d.require(data["deploy"],"未获部署许可")
    elif data["policy"] != "skip":
        release.output("ship","true")
    return data


STAGES = {"ecs-push", "ecs-deploy", "draft", "public", "ota-prepare", "ota-recover", "ota-confirm"}
HASH = re.compile("[0-9a-f]{64}")


def lane_for(stage):
    require(stage in STAGES, "未知生产阶段")
    return "ecs" if stage.startswith("ecs-") else "android"


def validate_target(stage, target, approved):
    """Match the actual side effect to the original, still applicable intent."""
    if lane_for(stage) == "ecs":
        require(actions.DIGEST.fullmatch(target) and (approved is None or approved["deploy"]), "镜像未绑定")
        return
    parsed = release.parse_android_tag(target)
    require(parsed and parsed[1], "Android 目标无效")
    published = stage.startswith("ota-")
    if approved is not None:
        require(approved["policy"] != "skip" and target == release.android_tag(approved["version"]),
                "未授权版本")
        if not published:
            d.preview(approved, release.REPO, os.environ["DELIVERY_SIGNERS"], os.environ["GITHUB_SHA"])
    if published:
        require(release.latest() == target, "公开版本已变化")
    data = ota.parse(release.PLAN.read_bytes())
    require(data["sha"] == os.environ["GITHUB_SHA"] and release.resolve_release_tag(data)[0] == target
            and HASH.fullmatch(data["sha256"]) and data["text"] == "；".join(data["changes"]),
            "本地计划与实际版本不符")
    if approved is not None:
        require(data["previous"] == approved["previous"] and data["code"] == approved["code"]
                and d.digest(data["changes"]) == approved["aggregate"], "实际制品与授权不符")
    else:
        import android_preview
        frozen, resume = android_preview.resolve()
        require(resume is published and all(data.get(k) == v for k, v in frozen.items()),
                "手工预览已变化")
    if not published:
        require(release.latest() == data["previous"], "发布基线已变化")
    else:
        require(release.metadata(target, published_sha=data["sha"]) == data, "公开制品已变化")


def match_image(current, digest, image_id):
    from ota_deploy import pinned
    require(current and pinned(current["image"]).endswith("@" + digest)
            and current["imageId"] == image_id, "当前 API 主机不是该次合入核验过的镜像")


def before_write(stage, target, *, request="apply", installed=None, payload=None):
    """Recheck the original signed merge or manual approval immediately before a write."""
    lane = lane_for(stage)
    approved = None
    if lane == "android" and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        android_preview.preflight()
    else:
        approved = guard(lane)
    validate_target(stage, target, approved)
    if lane == "android":
        sha = os.environ["GITHUB_SHA"]
        if d.needs_ecs(d.paths(sha + "^1", sha)):
            image, image_id = wait_for_ecs(actions.client(), sha, attempts=1)
            if stage.startswith("ota-"):
                match_image(installed, image, image_id)
    if stage in ("draft", "public"):
        release.validate_operation(stage, request, target, payload)
    elif stage == "ecs-push":
        require(target == "sha256:" + payload["content"], "镜像清单与目标不符")
    else:
        from ota_remote import validate_request
        validate_request(stage, target, payload)
        if stage.startswith("ota-"):
            # Any deployment or external probe may have taken time. Re-read just before SSH.
            release.check_public_assets(ota.parse(release.PLAN.read_bytes()))
    return True


def wait_for_ecs(api, sha, attempts=90):
    """The API gate is independent of the Android policy. Only the matching push can satisfy it."""
    d.require(actions.SHA.fullmatch(sha), "缺少部署提交")
    for attempt in range(attempts):
        run = actions.checked_run(api, sha)
        if run is not None:
            if run.status == "completed":
                return actions.ecs_identity(run)
            d.require(run.status in ("requested", "queued", "waiting", "in_progress", "pending")
                      and run.result is None, "未知部署状态")
        if attempt + 1 < attempts:
            time.sleep(10)
    raise ValueError("仍在等待同次合入的部署和健康证明")


if __name__ == "__main__":
    if sys.argv[1] == "dependencies":
        sha = os.environ["GITHUB_SHA"]
        d.require(actions.SHA.fullmatch(sha) and d.git("rev-parse", "HEAD") == sha, "部署检查提交不符")
        if d.needs_ecs(d.paths(sha + "^1", sha)):
            wait_for_ecs(actions.client(), sha)
    elif sys.argv[1] == "android" and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        android_preview.preflight()
        release.output("ship", "true")
    elif (sys.argv[1] == "android" and os.environ["GITHUB_EVENT_NAME"] == "push"
          and not any(line.startswith(d.PREFIX) for line in
                      d.git("show", "-s", "--format=%B", "HEAD^2").splitlines())):
        release.summary("无签署记录，跳过自动发布")
    else:
        guard(sys.argv[1])
