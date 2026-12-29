"""Main-only preflight before requesting a production environment."""
import os
import sys
import time

import delivery_queue as queue
import delivery_origin as origin
import delivery as d
import release
import ota
import ota_actions as actions
from delivery import require


def guard(kind):
    policy = queue.Policy.read()
    if policy.enforced:
        require(kind == "android", "生产写入必须使用单阶段许可")
        return origin.read_plan(origin.client(), policy)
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


def before_write(stage, target, *, request="apply", installed=None, payload=None):
    """Return True for an immediate strict write. Queue work always needs a separate submit step."""
    from delivery_permit import prepare, lane_for, validate_target
    lane = lane_for(stage)
    policy = queue.Policy.read()
    if policy.enforced:
        from delivery_submit import stage_request
        proof = prepare(policy, stage, target, request=request, installed=installed)
        stage_request(proof, request, payload)
        return False
    d.require(not os.environ.get("DELIVERY_GRANT"), "不可降级使用队列授权")
    approved = None
    if lane == "android" and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        android_preview.preflight()
    else:
        approved = guard(lane)
    validate_target(stage, target, approved, writer=True)
    if lane == "android":
        sha = os.environ["GITHUB_SHA"]
        if d.needs_ecs(d.paths(sha + "^1", sha)):
            image, image_id = wait_for_ecs(actions.client(), sha, attempts=1)
            if stage.startswith("ota-"):
                from delivery_permit import match_image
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


def wait_for_preflight(api, sha, attempts=90):
    """ECS may build while CI runs. Never wait for the Android writer, which needs ECS."""
    for attempt in range(attempts):
        run = actions.push_run(api, queue.CI, sha, api.pages, queue.Run)
        if run is not None:
            if (all(run.passed(n) for n in (*d.JOBS, queue.PRE)) and
                    (run.success or run.known_failure(queue.ANDROID_WRITERS, queue.ANDROID_GATES, False))):
                return
            d.require(run.status in ("requested", "queued", "waiting", "in_progress", "pending")
                      and run.result is None, "主干检查或 Android 预检未通过")
        if attempt + 1 < attempts:
            time.sleep(10)
    raise ValueError("仍在等待主干检查及发布预检")


def schedule(kind):
    policy = queue.Policy.read()
    release.output("isolated", "true" if policy.enforced else "false")
    if kind == "android" and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        android_preview.preflight()
        if policy.enforced:
            origin.verify(origin.client(), policy, kind, scheduling=True)
        release.output("ship", "true")
    elif (kind == "android" and os.environ["GITHUB_EVENT_NAME"] == "push" and
          not any(line.startswith(d.PREFIX) for line in
                  d.git("show", "-s", "--format=%B", "HEAD^2").splitlines())):
        release.summary("无签署记录，跳过自动发布")
    elif policy.enforced:
        _, row = origin.verify(origin.client(), policy, kind, scheduling=True, allow_skip=True)
        if kind == "android" and "android" in row.targets:
            release.output("ship", "true")
    else:
        guard(kind)


if __name__ == "__main__":
    if sys.argv[1] == "core":
        wait_for_preflight(origin.client(), os.environ["GITHUB_SHA"])
    elif sys.argv[1] == "dependencies":
        sha = os.environ["GITHUB_SHA"]
        d.require(queue.SHA.fullmatch(sha) and d.git("rev-parse", "HEAD") == sha, "部署检查提交不符")
        if d.needs_ecs(d.paths(sha + "^1", sha)):
            wait_for_ecs(actions.client(), sha)
    else:
        schedule(sys.argv[1])
