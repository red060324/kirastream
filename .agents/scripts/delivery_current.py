"""Last revocation check, isolated from the writer, within its exact Actions step.

The initial needs output is necessary but not sufficient. No external state store
or shared credential. The protected observer cannot write to the repository.
"""
import os
import sys
import time

from delivery import require
import delivery_origin as origin
import delivery_queue as q

# (request identity, name of the exact step observed in the producing job)
REQUESTS = {
    "draft": (("create", "Reserve private draft"), ("apk", "Attach original APK"),
              ("checksum", "Attach original checksum"), ("metadata", "Attach original metadata")),
    "public": (("apply", "Verify immutable draft and publish"),),
    "ota-prepare": (("apply", "Prepare OTA and check local API"),),
    "ota-recover": (("apply", "Prepare OTA and check local API"),),
    "ota-confirm": (("apply", "Confirm OTA after public and local checks"),),
    "ecs-push": (("apply", "Recheck stage and push exact digest"),),
    "ecs-deploy": (("apply", "Deploy and verify API image"),),
}
FRESH_SECONDS = 10


def named(records, name):
    found = [j for j in records if j["name"] == name]
    require(len(found) <= 1, "作业或步骤重名")
    return found[0] if found else None


def names(proof, request):
    import delivery_permit as p
    stage = proof["stage"]
    android = p.lane_for(stage) == "android"
    prefix = "publish / " if android and proof["event"] == "push" else ""
    permit, job = p.STAGES[stage]
    writer = prefix + job + (" / execute" if android else "")
    observer = (prefix + job + " / recheck" if android else permit.replace("permit-", "recheck-"))
    return writer, observer + " / observe", dict(REQUESTS[stage])[request]


def steps(api, proof, request, *, observer_only=False):
    writer, observer, operation = names(proof, request)
    run = proof["run"]
    jobs = api.pages(f"actions/runs/{run}/attempts/{proof['attempt']}/jobs", "jobs")
    dest, guard = named(jobs, writer), named(jobs, observer)
    for job in (dest, guard):
        if job:
            require(job["run_id"] == run and job["run_attempt"] == proof["attempt"]
                    and job["head_sha"] == proof["sha"] and q.positive(job["id"]),
                    "实时复核作业不属于本次尝试")
            if observer_only and job is dest and job["status"] == "completed" and job["conclusion"] == "failure":
                # A failed writer has no future side effects. Do not also report
                # a control outage for every remaining step in its observer.
                return None
            require(job["status"] != "completed" or job["conclusion"] == "success", "实时复核或生产操作中断")
    if dest is None or guard is None:
        return None, None
    action = named(dest.get("steps", []), operation)
    if action and action["status"] == "in_progress":
        from delivery_permit import stamp
        ready = named(dest["steps"], "Ready for " + operation)
        require(ready and ready["status"] == "completed" and ready["conclusion"] == "success"
                and ready["number"] + 1 == action["number"] and
                proof["issued"] <= stamp(ready["completed_at"]) <= stamp(action["started_at"]),
                "未完成当前写点准备")
    return action, named(guard.get("steps", []), "Authorize " + request)


def verify_boundary(api, proof, request, *, observer=False):
    """Wait on same-run job metadata only. Reject a stale, cancelled or unprovable result."""
    from delivery_permit import revalidate, stamp
    until = min(time.time() + 90, proof["expires"])
    while time.time() < until:
        pair = steps(api, proof, request, observer_only=observer)
        if pair is None:
            return
        action, check = pair
        if action and check:
            if observer:
                if action["status"] == "completed" and action["conclusion"] == "success":
                    # Idempotent no-op or prior receipt. A new write is impossible in a finished step.
                    return
                if action["status"] == "in_progress" and check["status"] == "in_progress":
                    require(action["conclusion"] is None and check["conclusion"] is None and
                            stamp(action["started_at"]) >= proof["issued"], "提前执行或时序未知")
                    revalidate(api, proof)
                    require(time.time() < until, "写入前复核已超时")
                    return
            elif check["status"] == "completed":
                now = time.time()
                completed = stamp(check["completed_at"])
                require(check["conclusion"] == "success" and action["status"] == "in_progress"
                        and action["conclusion"] is None and proof["issued"] <= stamp(action["started_at"])
                        <= completed <= now and now - completed <= FRESH_SECONDS, "撤权复核缺失或过期")
                return completed
        time.sleep(2)
    raise ValueError("无法及时核实当前写点的撤权状态")


def observe(request):
    import delivery_permit as p
    q.take_control_key()
    api = origin.client()
    proof = p.decode(os.environ["DELIVERY_GRANT"])
    os.environ["DELIVERY_CONTENT"] = proof["content"]
    run = origin.run_info(api)
    require(proof["repo"] == api.repo and proof["run"] == run["id"]
            and proof["attempt"] == run["run_attempt"] and proof["event"] == run["event"]
            and proof["sha"] == run["head_sha"] and proof["controls"] == p.control_digest(),
            "复核请求与签发时的身份不符")
    verify_boundary(api, proof, request, observer=True)


if __name__ == "__main__":
    try:
        observe(sys.argv[1])
    except Exception:
        sys.exit("当前阶段的实时撤权核对未通过，冻结后续操作")
