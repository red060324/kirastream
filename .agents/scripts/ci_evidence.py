"""Trusted CI evidence checks. Read immutable Git objects and Actions metadata only."""
from datetime import datetime
import subprocess

import ci_changes as ci
import delivery as d
from delivery import require
from ota_actions import workflow_path

DETECT = "Detect affected platform gates"
DESKTOP_DETECT = "Detect affected desktop gates"
NATIVES = {
    "ios": (d.IOS_JOB, "macos-15", (
        "Set up JDK 17", "Set up Gradle", "Require clean iOS test output",
        "Run KMP iOS Simulator Tests and Assemble Static XCFramework",
        "Verify iOS simulator core test reports", "Run Pure-Swift KiraIOSCore Unit Tests",
        "Generate Xcode Project and Run iOS 17+ Simulator XCTests",
    )),
    "windows": (d.WINDOWS_JOB, "windows-latest", (
        "Set up JDK 17 (Temurin)", "Set up Gradle 8.10.2", "Add WiX Toolset v3.14 to PATH",
        "Require clean Windows x64 test output",
        "Run KMP Core + Desktop Shared + Windows Unit Tests (including real libquickjs.dll)",
        "Verify Windows test reports",
        "Prepare LGPL libmpv-2.dll and compile MSVC /MT kira-webview2-sniffer.exe",
        "Verify kira-webview2-sniffer.exe static linking via dumpbin /dependents",
        "Ensure Microsoft Edge WebView2 Evergreen Runtime is available",
        "Run real Windows Edge WebView2 local-page E2E and JobObject cleanup tests",
        "Verify real WebView2 and process cleanup test reports",
        "Build v1.0.0 Distributable, Portable ZIP, and MSI + Run Trimmed --smoke-check",
        "Build v1.0.1 MSI and Verify Silent In-Place Upgrade + HKCU Uninstall + Data Preservation",
        "Remove CI processes, per-user MSI install and temporary files",
    )),
    "macos": (d.MACOS_JOB, "macos-15", (
        "Set up JDK 17", "Set up Gradle", "Require clean macOS arm64 test output",
        "Run KMP Core and macOS desktop tests with Swift/JNI", "Verify macOS test reports",
        "Build unsigned arm64 DMG", "Verify mounted arm64 DMG, dynamic libraries and licenses",
    )),
}


def timestamp(value):
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    require(parsed.tzinfo, "missing timestamp offset")
    return parsed.timestamp()


def positive(value):
    return type(value) is int and value > 0


def latest(runs):
    require(isinstance(runs, list) and all(
        isinstance(r, dict) and positive(r.get("id")) and positive(r.get("run_attempt")) for r in runs
    ), "unverifiable run identity")
    identities = {(run["id"], run["run_attempt"]) for run in runs}
    require(len(identities) == len(runs), "duplicate run identity")
    return max(runs, key=lambda r: (r["id"], r["run_attempt"]), default=None)


def valid_run(run, repo, workflow, event, branch, sha):
    if not isinstance(run, dict) or not all(isinstance(run.get(k), dict) for k in ("repository", "head_repository")):
        return False
    path = run.get("path")
    if branch == "main" and event in ("push", "workflow_dispatch"):
        try:
            path = workflow_path(path, sha)
        except ValueError:
            return False
    return (run.get("event") == event and run.get("head_sha") == sha
            and path == ".github/workflows/" + workflow
            and run.get("head_branch") == branch
            and run["head_repository"].get("full_name") == repo
            and run["repository"].get("full_name") == repo
            and positive(run.get("id")) and positive(run.get("run_attempt")))


def jobs_for(api, run):
    jobs = api.pages(f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs", "jobs")
    require(isinstance(jobs, list) and all(isinstance(j, dict) for j in jobs), "invalid job metadata")
    return jobs


def success(data):
    return data.get("status") == "completed" and data.get("conclusion") == "success"


def job_error(run, jobs, name, steps, runner="ubuntu-latest"):
    matches = [job for job in jobs if job.get("name") == name]
    if len(matches) != 1:
        return name + " 缺失或同名重复"
    job = matches[0]
    number = job.get("id")
    attempt = job.get("run_attempt")
    if not positive(number):
        return name + " 缺作业编号"
    if (job.get("head_sha") != run["head_sha"] or not success(job)
            or not positive(job.get("run_id")) or not positive(attempt)
            or job["run_id"] != run["id"] or attempt != run["run_attempt"]
            or job.get("labels") != [runner]):
        return f"{name} #{number} 本次提交、运行器或作业结果不符"
    for expected in steps:
        matched = [s for s in job.get("steps", []) if s.get("name") == expected]
        if len(matched) != 1 or not success(matched[0]):
            return f"{name} #{number} 缺少成功步骤 {expected}"
    return ""


def native_error(platform, run, jobs, *, repair=None):
    job, runner, steps = NATIVES[platform]
    common = ("Checkout repository", "Check KMP Architecture Boundaries")
    if repair:
        common += ("Check original main commit " + repair,)
    if platform != "ios":
        error = job_error(run, jobs, DESKTOP_DETECT,
                          ("Checkout full history for deterministic diff", "Select trusted impact policy", "Classify changed paths"))
        if error:
            return error
    return job_error(run, jobs, job, common + steps, runner)


def main_steps(required, archive=False):
    detect = ["Checkout full history for deterministic diff", "Select trusted impact policy", "Classify changed paths"]
    if archive:
        detect.append("Verify capability and archive objects with trusted base")
    common = ["Checkout repository", "Verify zero tracked native binaries in Git"]
    if ci.ROLLOUT == "filter":
        common.append("Run compliance scan")
        if "go" in required:
            common.extend(("Set up Go", "Verify Go with vet and race tests"))
        if "ts" in required:
            common.extend(("Set up Node.js", "Install JS workspace dependencies", "Verify TypeScript workspaces"))
    else:
        common.extend(("Set up Go", "Set up Node.js", "Install JS workspace dependencies",
                       "Run PRE_MERGE Verification Gate"))
    android = ["Checkout repository", "Check KMP Architecture Boundaries"]
    if "android" in required:
        android.extend(("Set up JDK 17", "Set up Gradle", "Require clean Android test output",
                        "Run Android & Shared Core Unit Tests and Build Debug/Release APKs",
                        "Verify Android and shared core test reports"))
    else:
        android.append("Skip Android Gradle build when unaffected")
    return {
        DETECT: detect,
        d.JOBS[0]: ("Test workflow tools", "Preview Android version"),
        d.JOBS[1]: common,
        d.JOBS[2]: android,
    }


def pr_run(api, pr, workflow):
    sha, branch = pr["head"]["sha"], pr["head"]["ref"]
    base, number = pr["base"]["sha"], pr["number"]
    runs = api.pages(f"actions/workflows/{workflow}/runs?event=pull_request&head_sha={sha}", "workflow_runs")
    run = latest(runs)
    if not run:
        return None
    require(valid_run(run, api.repo, workflow, "pull_request", branch, sha), "incorrect run identity")
    snapshots = run.get("pull_requests") or []
    require(len(snapshots) == 1 and snapshots[0]["number"] == number and snapshots[0]["head"]["sha"] == sha
            and snapshots[0]["base"]["sha"] == base and snapshots[0]["base"]["ref"] == "main"
            and snapshots[0]["head"]["ref"] == branch, "incorrect PR snapshot")
    require(timestamp(run["created_at"]) >= timestamp(pr["created_at"]), "stale CI run")
    title = f"PR {number} {sha} {base}"
    if workflow == "ci.yml":
        prefix = title + " "
        require(run["display_title"].startswith(prefix), "incorrect CI title")
        labels = [s for s in run["display_title"][len(prefix):].split(",") if s.startswith("release:")]
        if labels != [label["name"] for label in pr["labels"] if label["name"].startswith("release:")]:
            return None
    else:
        require(run["display_title"] == title, "incorrect native title")
    return run


def pending(run):
    return run["status"] in ("queued", "in_progress", "waiting", "requested", "pending") and not run.get("conclusion")


def describe_error(workflow, run, problem):
    return (f"{workflow} 检查失败（运行 {run['id']}，第 {run['run_attempt']} 次）"
            + (problem or "未取得成功结论"))


def native_pr(api, pr, platform, count, parent, jobs, tree_has_file):
    workflow = "ci-" + platform + ".yml"
    if not tree_has_file(pr["head"]["sha"], ".github/workflows/" + workflow):
        if platform == "ios" and not native_error("ios", parent, jobs):
            return ""
        return "PR 缺少原生工作流 " + workflow + "，请先恢复受信门禁"
    run = pr_run(api, pr, workflow)
    if not run:
        if count > 300:
            return "PR 变更超过 300 文件且缺少 " + workflow + "，请拆分为不超过 300 文件的 PR，手动运行不能替代"
        return "等待自动调度 " + workflow
    if pending(run):
        return "等待 " + workflow
    error = native_error(platform, run, jobs_for(api, run))
    return describe_error(workflow, run, error) if error or not success(run) else ""


def pr_ready(api, pr, changed, tree_has_file):
    if ci.mixed_control(changed):
        return "CI 控制变更需先独立签署并合入 --control PR，再同步业务分支"
    try:
        paths, plan = ci.verified_impact("pull_request", pr["base"]["sha"], pr["head"]["sha"])
        if (ci.ROLLOUT not in ("verify", "filter") or paths != changed or plan["blocked"]
                or plan["unknown_paths"] or pr["base"]["ref"] != "main"):
            return "无法核实 CI 影响，请核对受信配置和完整差异"
        run = pr_run(api, pr, "ci.yml")
        if not run or pending(run):
            return "等待当前 PR、基线及发布策略的主 CI"
        jobs = jobs_for(api, run)
        archive = ci.touches_archive(paths)
        for name, required in main_steps(plan["required"], archive).items():
            problem = job_error(run, jobs, name, required)
            if problem:
                return describe_error("ci.yml", run, problem)
        if not success(run):
            return describe_error("ci.yml", run, "")
        results = [native_pr(api, pr, name, len(paths), run, jobs, tree_has_file)
                   for name in NATIVES if name in plan["required"]]
        # A queued job must not conceal a definite failure on another platform.
        return next((r for r in results if r and not r.startswith("等待")), next(filter(bool, results), ""))
    except (ValueError, KeyError, IndexError, TypeError, AttributeError, OSError, RuntimeError, subprocess.SubprocessError):
        return "无法核实 CI 影响或本次运行身份，请核对提交、工作流、最新尝试及分页结果"
