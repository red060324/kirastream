"""Advisory native push reconciliation on trusted main. Never used to authorize delivery."""
from datetime import datetime, timezone
import json
import os
import re
import signal
import subprocess
import time
from urllib.parse import quote

import ci_changes as ci
import ci_evidence as evidence
import delivery as d
from delivery import require
import release

CHECK = "KiraStream native audit (advisory)"
PERIOD_SECONDS = 30 * 60  # delivery.yml schedule at :13 and :43
PLATFORM = {"ios": "iOS", "macos": "macOS", "windows": "Windows"}


def ledger(controller, sha):
    rows = controller.api.pages(f"commits/{sha}/check-runs?check_name={quote(CHECK)}&filter=all", "check_runs")
    own = [item for item in rows if item.get("name") == CHECK and item.get("head_sha") == sha
           and str(item["app"]["id"]) == os.environ["DELIVERY_APP_ID"]
           and item["status"] == "completed" and item["conclusion"] == "neutral"]
    for record in sorted(own, key=lambda r: r["id"], reverse=True):
        data = json.loads(record["output"]["summary"])
        if data.get("anchor") == ci.AUDIT_BASE and data.get("policy") == ci.POLICY:
            return data
    return {}


def save(controller, sha, old, before, cursor, targets):
    record = dict(anchor=ci.AUDIT_BASE, policy=ci.POLICY, before=before, cursor=cursor, targets=targets)
    if record == old:
        return
    title = "独立端已对账" if cursor == sha else "独立端待核对，不阻塞发布"
    # Immutable snapshots preserve the original absence even after a manual backfill.
    controller.call("check-runs", "POST", dict(
        name=CHECK, head_sha=sha, status="completed", conclusion="neutral",
        output=dict(title=title, summary=json.dumps(record, sort_keys=True, ensure_ascii=False))))


def push_run(api, workflow, sha):
    runs = api.pages(f"actions/workflows/{workflow}/runs?event=push&head_sha={sha}", "workflow_runs")
    run = evidence.latest(runs)
    if run:
        require(evidence.valid_run(run, api.repo, workflow, "push", "main", sha)
                and run["display_title"] == "Main " + sha, "unverifiable main run")
    return run


def push_base(api, sha):
    """A CI step records the event's immutable before..sha, including multi-commit pushes."""
    run = push_run(api, "ci.yml", sha)
    if not run:
        return None
    jobs = evidence.jobs_for(api, run)
    matches = [re.fullmatch(r"Record push ([0-9a-f]{40})\.\." + sha, step["name"])
               for job in jobs if job.get("name") == evidence.DETECT for step in job.get("steps", [])]
    matches = [m for m in matches if m]
    if len(matches) != 1 or evidence.job_error(run, jobs, evidence.DETECT, (matches[0][0],)):
        return None
    return matches[0][1]


def manual_backfill(api, platform, sha, since, rank):
    """Only an explicit repair from main may close a previously observed main gap."""
    workflow = f"ci-{platform}.yml"
    cutoff = datetime.fromtimestamp(since, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    runs = api.pages(f"actions/workflows/{workflow}/runs?event=workflow_dispatch&branch=main&created=%3E%3D{cutoff}",
                     "workflow_runs")
    candidates = {}
    evidence.latest(runs)  # Reject duplicate attempt IDs before resolving the requested repair.
    attempts = {}
    for run in runs:
        if run["id"] not in attempts or attempts[run["id"]]["run_attempt"] < run["run_attempt"]:
            attempts[run["id"]] = run
    for run in attempts.values():
        origin = run["head_sha"]
        if origin not in rank or rank[origin] > rank[sha] or evidence.timestamp(run["created_at"]) < since:
            continue
        require(evidence.valid_run(run, api.repo, workflow, "workflow_dispatch", "main", origin)
                and run["display_title"] == "Manual main " + origin, "unverifiable manual repair")
        jobs = evidence.jobs_for(api, run)
        if any(step["name"] == "Check original main commit " + sha
               for job in jobs for step in job.get("steps", [])):
            candidates[(run["id"], run["run_attempt"])] = run, jobs
    if not candidates:
        return None
    run, jobs = candidates[max(candidates)]
    actor = (run.get("triggering_actor") or run.get("actor") or {}).get("login")
    if (evidence.success(run) and re.fullmatch("[A-Za-z0-9-]+", actor or "")
            and not evidence.native_error(platform, run, jobs, repair=sha)):
        return dict(state="backfill", since=since, run=run["id"], attempt=run["run_attempt"], reviewer=actor)
    return None


def native_status(api, platform, sha, prior, rank, now):
    run = push_run(api, f"ci-{platform}.yml", sha)
    if run is None:
        since = prior.get("since", now)
        if now - since >= PERIOD_SECONDS:
            repair = manual_backfill(api, platform, sha, since, rank)
            if repair:
                return repair
            return dict(state="missing", since=since)
        return dict(state="awaiting", since=since)
    source = dict(run=run["id"], attempt=run["run_attempt"])
    if evidence.pending(run):
        if prior.get("state") in ("failure", "missing", "backfill") or prior.get("recovering"):
            source["recovering"] = True
        return dict(state="running", **source)
    problem = evidence.native_error(platform, run, evidence.jobs_for(api, run))
    if problem or not evidence.success(run):
        return dict(state="failure", reason=problem or "工作流未成功", **source)
    return dict(state="success", **source)


def notify(controller, platform, sha, prior, status):
    if status == prior:
        return
    label = f"主干异步 {PLATFORM[platform]} CI"
    state = status["state"]
    if state == "missing":
        message = "缺少自动运行已满一个对账周期，请核对路径窗口和调度，可从 main 按原提交补验"
    elif state == "failure":
        message = f"失败，运行 {status['run']} 第 {status['attempt']} 次，{status['reason']}"
    elif state == "backfill":
        message = (f"原自动运行缺失，已由 {status['reviewer']} 在主干补验，"
                   f"运行 {status['run']} 第 {status['attempt']} 次，仅作主干补验")
    elif state == "success" and (prior.get("state") in ("failure", "missing", "backfill") or prior.get("recovering")):
        message = f"已恢复，自动运行 {status['run']} 第 {status['attempt']} 次"
    else:
        return
    pr = release.merged_pr(sha)
    number = pr["number"] if pr is not None else None
    require(number is None or evidence.positive(number), "unverifiable notification target")
    controller.notify(number, sha, f"{label} {message}（不阻塞 Android 和 ECS）")


def hint(rank):
    """A delayed failure can reopen a previously confirmed range. Never trust its conclusion."""
    if os.getenv("GITHUB_EVENT_NAME") != "workflow_run" or not os.getenv("GITHUB_EVENT_PATH"):
        return 0
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as source:
        run = json.load(source).get("workflow_run", {})
    return rank.get(run.get("head_sha"), 0) if run.get("event") == "push" else 0


def reconcile(controller):
    require(ci.ROLLOUT in ("verify", "filter") and ci._valid_sha(ci.AUDIT_BASE), "missing audit anchor")
    chain = d.git("rev-list", "--first-parent", controller.base).splitlines()
    require(ci.AUDIT_BASE in chain and chain[0] == controller.base, "incomplete first-parent history")
    rank = {sha: n for n, sha in enumerate(chain[:chain.index(ci.AUDIT_BASE) + 1])}
    rewind = hint(rank)
    pending = []
    current = controller.base
    while current != ci.AUDIT_BASE:
        old = ledger(controller, current)
        if pending and rank[current] > rewind and old.get("cursor") == current:
            break
        before = push_base(controller.api, current)
        if before not in rank or rank[before] <= rank[current]:
            print("::warning::native audit limited: unknown push boundary", current)
            save(controller, current, old, None, None, old.get("targets", {}))
            # Subsequent verified pushes still deserve alerts. Do not advance
            # their checkpoints over the unresolved predecessor.
            current = None
            break
        pending.append((before, current, old))
        current = before
    cursor = current
    for before, sha, old in reversed(pending):
        _, plan = ci.verified_impact("push", before, sha)
        states = {}
        for platform in evidence.NATIVES:
            if platform not in plan["required"]:
                continue
            prior = old.get("targets", {}).get(platform, {})
            try:
                status = native_status(controller.api, platform, sha, prior, rank, int(time.time()))
                notify(controller, platform, sha, prior, status)
                states[platform] = status
            except (RuntimeError, TypeError, KeyError, ValueError, OSError, subprocess.SubprocessError) as exc:
                # Preserve missing-since and retry the query/notification independently per platform.
                print("::warning::native audit limited", platform, sha, type(exc).__name__)
                states[platform] = {**prior, "limited": True}
        if (before == cursor and not plan["blocked"]
                and all(not s.get("limited") and s["state"] in ("success", "backfill") for s in states.values())):
            cursor = sha
        save(controller, sha, old, before, cursor, states)


class AuditDeadline(Exception):
    """Separate from individual network failures so one slow scan cannot hold the queue."""


def bounded_reconcile(controller):
    def deadline(*_):
        raise AuditDeadline()

    previous = signal.signal(signal.SIGALRM, deadline)
    try:
        signal.alarm(90)
        reconcile(controller)
    finally:
        signal.alarm(0)
        signal.signal(signal.SIGALRM, previous)
