"""Single-use authorization from a protected, read-only prerequisite in the same Actions attempt.

The transport is an explicit jobs.<id>.needs output, never an artifact or user input.
The proof is intentionally non-secret. Neither an App credential nor its token is
available to a production step. Verify the source job even on a partial rerun.
"""
import base64
from datetime import datetime
import json
import os
from pathlib import Path
import re
import sys
import time

import delivery as d
from delivery import require
import delivery_origin as origin
import delivery_queue as q
import ota
import release

# stage -> (protected job invoking the control workflow, only permitted consumer)
STAGES = {
    "ecs-push": ("permit-image", "push-image"),
    "ecs-deploy": ("permit-deploy", q.BUILD),
    "draft": ("permit-draft", "draft"),
    "public": ("permit-public", "public"),
    "ota-prepare": ("permit-prepare", "prepare"),
    "ota-recover": ("permit-prepare", "prepare"),
    "ota-confirm": ("permit-confirm", "confirm"),
}
TTL = 120
START_LIMIT = 30
HASH = re.compile("[0-9a-f]{64}")


def lane_for(stage):
    require(stage in STAGES, "未知生产阶段")
    return "ecs" if stage.startswith("ecs-") else "android"


def validate_target(stage, target, approved, *, writer):
    """Match the actual side effect to the original, still applicable intent."""
    if lane_for(stage) == "ecs":
        require(q.DIGEST.fullmatch(target) and (approved is None or approved["deploy"]), "镜像未绑定")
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
    if not writer:
        return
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


def environment_rules(api, name):
    path = "environments/" + name
    env = api.request(path)
    protection = env["deployment_branch_policy"]
    require(env["name"] == name and q.positive(env["id"]) and env["updated_at"]
            and protection["custom_branch_policies"] is True and protection["protected_branches"] is False
            and isinstance(env["protection_rules"], list)
            and all(r["type"] == "branch_policy" for r in env["protection_rules"]),
            "后续环境可能重入审批或等待")
    policies = api.pages(path + "/deployment-branch-policies", "branch_policies")
    require([(p["name"], p["type"]) for p in policies] == [("main", "branch")], "环境范围不明")
    return (env["id"], env["updated_at"], env["protection_rules"], policies)


def environment_state(api, lane, run):
    """Neither the consumer nor its final observer may enter a second waiting period."""
    writer = environment_rules(api, lane + "-production")
    observer = environment_rules(api, "delivery-control")
    history = api.request(f"actions/runs/{run}/approvals")
    pending = api.request(f"actions/runs/{run}/pending_deployments")
    require(pending == [] and isinstance(history, list) and len(history) < 100 and
            all(r["state"] == "approved" and r["user"]["id"] and r["environments"] for r in history),
            "审批历史不明或仍在等待")
    return d.digest([writer, observer, history])


def stamp(value):
    require(isinstance(value, str) and re.fullmatch(
        r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,6})?(?:Z|[+-]\d\d:\d\d)", value),
        "缺少带时区的作业时间")
    return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()


def origin_jobs(api, stage, *, proof=None):
    env = os.environ
    run, attempt = int(env["GITHUB_RUN_ID"]), int(env["GITHUB_RUN_ATTEMPT"])
    jobs = api.pages(f"actions/runs/{run}/attempts/{attempt}/jobs", "jobs")
    prefix = "publish / " if lane_for(stage) == "android" and env["GITHUB_EVENT_NAME"] == "push" else ""
    call, writer = STAGES[stage]

    def exact(name):
        matched = [j for j in jobs if j["name"] == prefix + name]
        require(len(matched) == 1 and matched[0]["run_id"] == run and matched[0]["run_attempt"] == attempt
                and matched[0]["head_sha"] == env["GITHUB_SHA"] and q.positive(matched[0]["id"]),
                "前置或写入作业身份不符")
        return matched[0]

    control = exact(call + " / authorize")
    if proof is None:
        require(control["status"] == "in_progress" and control["conclusion"] is None,
                "授权作业已不在本次尝试中")
        return control["id"]
    destination = exact(writer + (' / execute' if lane_for(stage) == 'android' else ''))
    steps = [s for s in control["steps"] if s["name"] == "Issue single-stage permit"]
    require(control["id"] == proof["source"] and control["status"] == "completed"
            and control["conclusion"] == "success" and len(steps) == 1
            and steps[0]["status"] == "completed" and steps[0]["conclusion"] == "success"
            and destination["status"] == "in_progress" and destination["conclusion"] is None,
            "授权来源或写作业状态不符")
    issued, ended, started = proof["issued"], stamp(control["completed_at"]), stamp(destination["started_at"])
    require(int(stamp(control["started_at"])) <= issued <= ended <= started <= time.time()
            and started - issued <= START_LIMIT, "授权后排队、重入等待或时间不完整")
    return control["id"]


def control_digest():
    env = os.environ
    controls = [env.get(k, "") for k in ("DELIVERY_MODE", "DELIVERY_QUEUE_MODE", "DELIVERY_QUEUE_ANCHOR",
                "DELIVERY_SIGNERS", "DELIVERY_APP_ID", "DELIVERY_STOPPED", "DELIVERY_REPLACEMENT",
                "DELIVERY_BOOTSTRAP", "DELIVERY_MANUAL_ECS", "ECS_HOST_KEY", "API_URL")]
    return d.digest(controls)


def match_image(current, digest, image_id):
    from ota_deploy import pinned
    require(current and pinned(current["image"]).endswith("@" + digest)
            and current["imageId"] == image_id, "当前 API 主机不是该次合入核验过的镜像")


def published_identity(target, content, approved):
    """Also bind the actual release and its three assets, including the full release.json."""
    sha = os.environ["GITHUB_SHA"]
    data = release.metadata(target, published_sha=sha)
    rows = data["changes"]
    require(data["tag"] == target and data["sha"] == sha and data["sha256"] == content
            and rows and data["text"] == "；".join(rows), "发布记录与原提交不符")
    if approved:
        require(all(data[k] == approved[k] for k in ("version", "code", "previous"))
                and d.digest(rows) == approved["aggregate"], "已发布版本或说明偏离签署")
    else:
        require(data["preview"] == os.environ["PREVIEW_BINDING"], "已公开记录与审批不符")
    public = release.public_record(target, rows)
    name = release.asset_name(target)
    assets = {a["name"]: a for a in public["assets"]}
    require(len(public["assets"]) == 3 and set(assets) == {name, name + ".sha256", "release.json"}
            and all(a["state"] == "uploaded" and q.DIGEST.fullmatch(a["digest"]) for a in assets.values())
            and assets[name]["digest"] == "sha256:" + content, "公开附件与原始制品不符")
    return [d.digest(data), release.draft_identity(public)]


def claims(api, policy, stage, target):
    lane = lane_for(stage)
    env = os.environ
    main, row = origin.verify(api, policy, lane)
    approved = row.data if row else None
    validate_target(stage, target, approved, writer=False)
    run = int(env["GITHUB_RUN_ID"])
    content = env["DELIVERY_CONTENT"]
    require(HASH.fullmatch(content), "缺少原始制品摘要")
    published = published_identity(target, content, approved) if stage.startswith("ota-") else None
    if lane == "ecs":
        require(target == "sha256:" + content, "镜像与原始输出不符")
    intent = approved or ({"preview": env["PREVIEW_BINDING"]} if lane == "android"
                          else {"manual": env["DELIVERY_MANUAL_ECS"]})
    deployment = None
    if row and lane == "android" and "ecs" in row.targets:
        digest, image_id = row.receipts["ecs"]
        run_info = row.runs["ecs"]
        deployment = [run_info.number, run_info.attempt, digest, image_id]
    return dict(repo=api.repo, sha=env["GITHUB_SHA"], main=main, event=env["GITHUB_EVENT_NAME"],
                intent=d.digest(intent), stage=stage, target=target, content=content, controls=control_digest(),
                deployment=deployment, baseline=release.latest() if lane == "android" else None,
                published=published,
                run=run, attempt=int(env["GITHUB_RUN_ATTEMPT"]), approval=environment_state(api, lane, run))


def issue(stage, target):
    api = origin.client()
    snapshot = q.Policy.read()
    proof = claims(api, snapshot, stage, target)
    proof["source"] = origin_jobs(api, stage)
    require(api.request("commits/main")["sha"] == proof["main"] and q.live_policy() == snapshot,
            "最后核验未通过")
    proof["issued"] = int(time.time())
    proof["expires"] = proof["issued"] + TTL
    return d.encode(proof)


def decode(grant):
    require(0 < len(grant) < 4096, "生产复核通道错误")
    proof = json.loads(base64.b64decode(grant, altchars=b"-_", validate=True))
    require(isinstance(proof, dict) and d.encode(proof) == grant and proof["stage"] in STAGES
            and q.positive(proof["source"]) and q.positive(proof["issued"])
            and proof["expires"] == proof["issued"] + TTL and proof["issued"] <= time.time() < proof["expires"],
            "过期或错阶段的写入许可")
    return proof


def prepare(policy, stage, target, *, request="apply", installed=None):
    import delivery_current
    require(not os.environ.get("DELIVERY_APP_KEY"), "写入端不得接收 App 密钥")
    proof = decode(os.environ.get("DELIVERY_GRANT", ""))
    require(proof["stage"] == stage and proof["target"] == target
            and request in dict(delivery_current.REQUESTS[stage]), "写入阶段或目标变化")
    api = origin.client()
    check_binding(proof)
    env = os.environ
    require(policy.enforced and proof["sha"] not in policy.stopped and
            api.request("commits/main")["sha"] == proof["main"], "当前交付已变化")
    origin.run_info(api)
    origin_jobs(api, stage, proof=proof)
    # The observer replays the whole ledger after preparation. The writer
    # checks the original signed inputs and the actual local files here.
    lane = lane_for(stage)
    approved = None
    if proof["event"] == "push":
        approved = q._record(api, proof["sha"], env["DELIVERY_SIGNERS"]).data
        require(d.digest(approved) == proof["intent"], "原交付意图变化")
    else:
        binding = {"preview": env["PREVIEW_BINDING"]} if lane == "android" else {"manual": env["DELIVERY_MANUAL_ECS"]}
        require(d.digest(binding) == proof["intent"], "手工输入已变化")
    validate_target(stage, target, approved, writer=True)
    if lane == "android":
        require(ota.parse(release.PLAN.read_bytes())["sha256"] == proof["content"], "实际 APK 与批准制品不一致")
        if stage.startswith("ota-"):
            require(d.digest(ota.parse(release.PLAN.read_bytes())) == proof["published"][0],
                    "写入时的发布记录已变化")
        if approved and approved["deploy"] and stage.startswith("ota-"):
            _, _, digest, image_id = proof["deployment"]
            match_image(installed, digest, image_id)
    return proof


def revalidate(api, proof):
    """Replay all mutable authorization evidence once the named submit step is running."""
    policy = q.Policy.read()
    state = claims(api, policy, proof["stage"], proof["target"])
    require(proof == dict(state, **{k: proof[k] for k in ("issued", "expires", "source")}),
            "生产准备后交付状态发生变化")
    origin_jobs(api, proof["stage"], proof=proof)
    require(api.request("commits/main")["sha"] == proof["main"] and q.live_policy() == policy,
            "写入前许可已失效")


def check_binding(proof):
    env = os.environ
    require(not env.get("DELIVERY_APP_KEY") and q.Policy.read().enforced
            and proof == decode(env["DELIVERY_GRANT"]) and proof["controls"] == control_digest()
            and proof["run"] == int(env["GITHUB_RUN_ID"]) and proof["attempt"] == int(env["GITHUB_RUN_ATTEMPT"])
            and proof["repo"] == env["GITHUB_REPOSITORY"] == release.REPO and env["GITHUB_REF"] == "refs/heads/main"
            and proof["sha"] == env["GITHUB_SHA"] and proof["content"] == env["DELIVERY_CONTENT"]
            and proof["event"] == env["GITHUB_EVENT_NAME"], "写操作不属于原许可")


def finish(proof, request):
    """Last barrier in the short submit step, after all payload preparation."""
    import delivery_current
    check_binding(proof)
    api = origin.client()
    completed = delivery_current.verify_boundary(api, proof, request)
    require(api.request("commits/main")["sha"] == proof["main"] and time.time() < proof["expires"]
            and 0 <= time.time() - completed <= delivery_current.FRESH_SECONDS,
            "复核期间主干变化或超时")
    # The output is wired to only one job. Do not let another step in it retry a request
    # whose first response may have been lost. A full new attempt obtains a different proof.
    marker = Path(os.environ["RUNNER_TEMP"], "consumed-" + d.digest([proof, request]))
    with marker.open("xb"):
        pass


if __name__ == "__main__":
    try:
        q.take_control_key()
        stage = os.environ["DELIVERY_STAGE"]
        release.output("grant", issue(stage, os.environ["DELIVERY_TARGET"]))
    except Exception:
        sys.exit("未取得本次写入许可，请核对可信控制环境、当前主干、交付记录及审批时序")
