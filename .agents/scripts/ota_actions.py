"""Read the exact backend run, attempt and health receipt associated with an Android release."""
from dataclasses import dataclass
import os
import re

import delivery as d
from delivery import require
from delivery_api import Api
import release

SHA = re.compile("[a-f0-9]{40}")
DIGEST = re.compile("sha256:[a-f0-9]{64}")
ECS = "deploy-backend.yml"
BUILD = "Build Go API Image & Deploy to Hangzhou ECS"


def workflow_path(path, sha):
    """A run path can carry a ref. Never discard an unverified suffix."""
    require(isinstance(sha, str) and re.fullmatch("[a-f0-9]{40}", sha) and isinstance(path, str), "工作流路径或提交不明")
    name, marker, ref = path.partition("@")
    require(re.fullmatch(r"\.github/workflows/[A-Za-z0-9_-][A-Za-z0-9_.-]*\.ya?ml", name)
            and (not marker or ref in ("main", "refs/heads/main", sha)), "工作流引用不符")
    return name


def client():
    return Api(release.REPO, os.environ["GH_TOKEN"])


def run_info(api):
    env = os.environ
    sha = env["GITHUB_SHA"]
    event = env["GITHUB_EVENT_NAME"]
    n, attempt = int(env["GITHUB_RUN_ID"]), int(env["GITHUB_RUN_ATTEMPT"])
    require(env["GITHUB_REPOSITORY"] == api.repo == release.REPO and env["GITHUB_REF"] == "refs/heads/main"
            and env["DELIVERY_MODE"] == "merge" and SHA.fullmatch(sha)
            and d.git("rev-parse", "HEAD") == sha and event in ("push", "workflow_dispatch")
            and n > 0 and attempt > 0, "只允许原始受保护主干任务")
    run = api.request(f"actions/runs/{n}")
    require(run["id"] == n and run["run_attempt"] == attempt and run["status"] == "in_progress"
            and run["head_sha"] == sha and run["head_branch"] == "main" and run["event"] == event
            and run["repository"]["full_name"] == api.repo == run["head_repository"]["full_name"]
            and api.request("branches/main")["protected"] is True, "生产运行身份或保护变化")
    return run


def positive(value):
    return type(value) is int and value > 0


def records(api, path, key):
    """Do not approve a truncated, changing or repeated set of run/job IDs."""
    rows, seen, expected = [], set(), None
    sep = "&" if "?" in path else "?"
    for page in range(1, 51):
        response = api.request(f"{path}{sep}per_page=100&page={page}")
        batch, count = response[key], response["total_count"]
        require(type(count) is int and count >= 0 and (expected is None or count == expected)
                and isinstance(batch, list) and len(batch) <= 100, "部署记录分页不完整")
        expected = count
        for entry in batch:
            identity = entry["id"]
            require(positive(identity) and identity not in seen, "部署记录重复或缺少编号")
            seen.add(identity)
        rows.extend(batch)
        if len(rows) == expected:
            return rows
        require(len(batch) == 100 and len(rows) < expected, "部署记录分页已截断")
    raise ValueError("部署记录超过核验上限")


def checked_run(api, sha):
    workflow = ECS
    rows = records(api, f"actions/workflows/{workflow}/runs?event=push&head_sha={sha}", "workflow_runs")
    if not rows:
        return None
    run = max(rows, key=lambda r: r["id"])
    require(sum(r["id"] == run["id"] for r in rows) == 1 and
            workflow_path(run["path"], sha) == ".github/workflows/" + workflow and run["event"] == "push" and
            run["head_sha"] == sha and run["head_branch"] == "main" and
            run["head_repository"]["full_name"] == api.repo == run["repository"]["full_name"] and
            positive(run.get("run_attempt")) and positive(run.get("workflow_id")), "主干运行身份不完整")
    identity = api.request("actions/workflows/" + workflow)
    require(identity["id"] == run["workflow_id"] and identity["path"] == ".github/workflows/" + workflow,
            "工作流身份变化")
    jobs = records(api, f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs", "jobs")
    require(all(j.get("run_id") == run["id"] and j.get("run_attempt") == run["run_attempt"]
                and j.get("head_sha") == sha and positive(j.get("id")) for j in jobs), "作业来源或尝试不符")
    require(len(set(j["name"] for j in jobs)) == len(jobs) == len(set(j["id"] for j in jobs)),
            "作业不唯一")
    return Run(run["id"], run["run_attempt"], run["status"], run["conclusion"],
               {j["name"]: j for j in jobs}, api.repo)


@dataclass(frozen=True)
class Run:
    number: int
    attempt: int
    status: str
    result: str
    jobs: dict
    repo: str

    @property
    def success(self):
        return self.status == "completed" and self.result == "success"

    def passed(self, job, step=None):
        record = self.jobs.get(job)
        if not record or record["status"] != "completed" or record["conclusion"] != "success":
            return False
        if step is None:
            return True
        steps = [s for s in record.get("steps", []) if s["name"] == step]
        return len(steps) == 1 and steps[0]["status"] == "completed" and steps[0]["conclusion"] == "success"

    def receipt(self, pattern, step):
        found = [(name, re.fullmatch(pattern, name)) for name in self.jobs]
        matches = [(name, m) for name, m in found if m]
        if len(matches) == 1 and self.passed(matches[0][0], step):
            return matches[0][1].groups()
        return ()


def ecs_identity(run):
    evidence = run.receipt(r"API verified (sha256:[a-f0-9]{64}) (sha256:[a-f0-9]{64})", "Verify deployed image")
    require(run.success and run.passed("preflight") and
            run.passed(BUILD, "Deploy and verify API image") and evidence, "部署缺少镜像及健康证明")
    return evidence
