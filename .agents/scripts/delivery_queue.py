"""Rebuild outstanding protected writes from the first-parent graph, never event order.

The checkout and these modules are trusted main. Candidate trees are Git data only.
An explicit settled anchor is mandatory. There is no automatic advancing checkpoint.
"""
from contextlib import contextmanager
from dataclasses import dataclass, field
from http.client import HTTPException
import os
from pathlib import Path
import re
import subprocess
import tempfile

import android_notes
import ci_changes
import delivery as d
from delivery import require
import ota_actions as actions
from ota_actions import workflow_path, positive, ecs_identity, SHA, DIGEST, ECS, BUILD
import release

HISTORY_LIMIT = 32
# Controller installations and Actions runners have different REST budgets.
# Never treat the former's remaining calls as the latter's available quota.
ACTIONS_REST_LIMIT = 1000
CONTROL_RESERVE = 32
PRODUCTION_RESERVE = 120
PREFLIGHT_REQUESTS = 8
STAGE_REQUESTS = 48
STAGES = {"ecs": 2, "android": 4}
DRAFT_ASSETS = 3
CI = "ci.yml"
PRE = "publish / preflight"
# All other manual runs, including unrecognized workflows, block admission.
NON_PRODUCTION_DISPATCHES = {"delivery.yml", "android-preview.yml", "ci-ios.yml",
                             "ci-windows.yml", "ci-macos.yml"}
# Allow only paths for which neither the Android nor the ECS production tree
# changes. This narrow list is independent of general PR skip optimizations.
PRIVATE = re.compile(
    r"(?:apps/ios/Sources/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+\.swift"
    r"|apps/(?:web|admin)/src/(?:[\w-]+/)*[\w.-]+\.(?:tsx?|css)"
    r"|apps/android/desktop-(?:macos|windows)/src/main/kotlin/(?:[\w-]+/)*[\w-]+\.kt"
    r"|docs/(?:guidance|reference)/(?:[\w-]+/)*[\w.-]+\.(?:md|rst)"
    r"|README\.md|ROADMAP\.md)", re.ASCII)
ARCHIVE_DOCUMENT = re.compile(
    r"(?:(?:spec|tasks|plan|test-plan|research|review|report)\.md|\.spec-receipt\.json"
    r"|evidence/[\w-][\w.-]*\.(?:md|json|txt))", re.ASCII)
CLIENT_RULE = re.compile(
    r"specs/capabilities/(?:navigation|playback|diagnostics|resolution)/rules/[a-z][a-z0-9-]*\.md")


@dataclass(frozen=True)
class Policy:
    mode: str
    anchor: str
    stopped: frozenset
    replacement: str

    @classmethod
    def read(cls, env=None):
        if env is None:
            env = os.environ
        anchor = env.get("DELIVERY_QUEUE_ANCHOR", "")
        mode = env.get("DELIVERY_QUEUE_MODE", "") or "off"
        require(mode in ("off", "observe", "isolate", "drain"), "交付队列模式未知")
        if anchor:
            # An active anchor must keep every earlier obligation visible even
            # if someone clears the switch or selects an old rollout mode.
            mode = "isolate" if mode == "isolate" else "drain"
        elif mode == "observe":
            anchor = env.get("DELIVERY_QUEUE_OBSERVE_ANCHOR", "")
        require(mode == "off" or SHA.fullmatch(anchor), "需要已核清的队列起点")
        stopped = frozenset(env.get("DELIVERY_STOPPED", "").split())
        replacement = env.get("DELIVERY_REPLACEMENT", "")
        if mode != "off":
            require(all(SHA.fullmatch(s) for s in stopped), "停止清单无效")
            if replacement:
                require(re.fullmatch("[0-9a-f]{40}:[0-9a-f]{40}", replacement)
                        and replacement[:40] in stopped, "替代目标未绑定停止记录")
        return cls(mode, anchor, stopped, replacement)

    @property
    def enforced(self):
        return self.mode in ("isolate", "drain")


@contextmanager
def archive_repository():
    """Give the trusted object reader access to both halves of a detached checkout.

    spec_objects intentionally removes inherited Git settings. A temporary
    bare repository describes the two stores without changing A's checkout.
    """
    alternate = os.getenv("GIT_ALTERNATE_OBJECT_DIRECTORIES")
    if not alternate:
        yield Path(".")
        return
    from spec_objects import git_bytes
    stores = [Path(d.git("rev-parse", "--git-path", "objects")).resolve(strict=True),
              Path(alternate).resolve(strict=True)]
    require(all(p.is_dir() and "\n" not in str(p) and "\r" not in str(p) for p in stores),
            "原始和后继对象目录无效")
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        git_bytes(root, "init", "--bare", "-q", "--template=", ".")
        (root / "objects/info/alternates").write_text("".join(str(p) + "\n" for p in stores))
        yield root


def independent_archive(data, head, archive, rules):
    """A new client rule and its own complete receipt must be the entire spec delta."""
    from spec_objects import git_bytes
    from spec_receipt import RECEIPT, load_record
    from spec_verify import verify_objects
    if not rules or RECEIPT not in archive or not head:
        return False
    base = data["base"]
    folder = "specs/archive/" + data["task"]
    try:
        with archive_repository() as root:
            verify_objects(base, head, root)
            if git_bytes(root, "ls-tree", "-z", base, "--", folder):
                return False
            proof = load_record(git_bytes(root, "cat-file", "blob", head + ":" + folder + "/" + RECEIPT))
            return (set(proof["paths"]) == rules and
                    all(entry["op"] == "create" for entry in proof["paths"].values()))
    except (ValueError, OSError, KeyError, TypeError, subprocess.SubprocessError):
        return False


def independent(data, paths, *, head=None):
    """Both sides of a rename must qualify. Caller uses delivery.paths (--no-renames)."""
    if (not data or data.get("deploy") is not False or data.get("control") is not False or
            data.get("policy") != "skip" or not paths or d.needs_ecs(paths)):
        return False
    task = data["task"]
    if not re.fullmatch("[a-z0-9-]{1,96}", task):
        return False
    archive, rules = set(), set()
    prefix = f"specs/archive/{task}/"
    for path in paths:
        if PRIVATE.fullmatch(path):
            continue
        if path.startswith(prefix) and ARCHIVE_DOCUMENT.fullmatch(path[len(prefix):]):
            archive.add(path[len(prefix):])
        elif CLIENT_RULE.fullmatch(path):
            rules.add(path)
        else:
            return False
    if (archive or rules) and not independent_archive(data, head, archive, rules):
        return False
    # A path can be known to the old mobile classifier but still lack a
    # verified platform gate (for example, the initial Web workspace).
    info = ci_changes.impact(paths, "pull_request")
    return (not info["blocked"] and "android" not in info["required"]
            and not info["unknown_paths"] and android_notes.impact(paths) == "other")


def regular_delta(base, head, paths):
    """No symlinks, submodules, executable inputs or aliasing through non-regular names."""
    if not paths or len(paths) > 300:
        return False
    raw = d.git("diff", "--raw", "--no-renames", "--no-ext-diff", "--no-textconv",
                "-z", base, head, "--").rstrip("\0").split("\0")
    if len(raw) != 2 * len(paths) or raw[1::2] != paths:
        return False
    return all(re.fullmatch(r":(?:100644|000000) (?:100644|000000) [0-9a-f]+ [0-9a-f]+ [AMD]",
                            row) for row in raw[::2])


def checked_run(api, workflow, sha):
    rows = api.pages(f"actions/workflows/{workflow}/runs?event=push&head_sha={sha}", "workflow_runs")
    require(rows and all(positive(r.get("id")) for r in rows), "没有完整的主干运行")
    run = max(rows, key=lambda r: r["id"])
    require(sum(r["id"] == run["id"] for r in rows) == 1 and
            workflow_path(run["path"], sha) == ".github/workflows/" + workflow and run["event"] == "push" and
            run["head_sha"] == sha and run["head_branch"] == "main" and
            run["head_repository"]["full_name"] == api.repo == run["repository"]["full_name"] and
            positive(run.get("run_attempt")) and positive(run.get("workflow_id")), "主干运行身份不完整")
    identity = api.request("actions/workflows/" + workflow)
    require(identity["id"] == run["workflow_id"] and identity["path"] == ".github/workflows/" + workflow,
            "工作流身份变化")
    jobs = api.pages(f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs", "jobs")
    require(all(j.get("run_id") == run["id"] and j.get("run_attempt") == run["run_attempt"]
                and j.get("head_sha") == sha and positive(j.get("id")) for j in jobs), "作业来源或尝试不符")
    require(len(set(j["name"] for j in jobs)) == len(jobs) == len(set(j["id"] for j in jobs)),
            "作业不唯一")
    return Run(run["id"], run["run_attempt"], run["status"], run["conclusion"],
               {j["name"]: j for j in jobs}, api.repo)


class Run(actions.Run):
    def activity(self, lane):
        """Prefer the actual failed/in-flight operation to a parallel observer.

        Only locally defined labels reach notifications. An API-supplied job or
        step name must never become Markdown or a mention.
        """
        stages = ANDROID_ACTIVITY if lane == "android" else ECS_ACTIVITY
        choices = []
        for name, label in stages.items():
            job = self.jobs.get(name)
            if (not job or "status" not in job or "conclusion" not in job
                    or job["conclusion"] in ("success", "skipped")):
                continue
            priority = 0 if job["conclusion"] else 1 if job["status"] == "in_progress" else 2
            for step in self.observed_steps(name):
                if not (step.get("status") == "in_progress" or step.get("conclusion") in ("failure", "cancelled")):
                    continue
                action = step.get("name")
                if isinstance(action, str):
                    preparing = action.startswith("Ready for ")
                    detail = OPERATIONS.get(action.removeprefix("Ready for "))
                    if detail:
                        if detail == label:
                            label += "（写入前核对）" if preparing else "（执行步骤）"
                        else:
                            label += "（" + ("写入前核对" if preparing else "") + detail + "）"
                        break
            choices.append((priority, label))
        return min(choices, key=lambda item: item[0])[1] if choices else "结果核对"

    def observed_steps(self, name):
        """Incomplete job data must not prevent reporting the known history gap."""
        steps = self.jobs.get(name, {}).get("steps")
        return [step for step in steps if isinstance(step, dict)] if isinstance(steps, list) else []

    def link(self):
        url = f"https://github.com/{self.repo}/actions/runs/{self.number}/attempts/{self.attempt}"
        return f"[运行 {self.number} 第 {self.attempt} 次]({url})"

    def verified_public_assets(self):
        """A successful read can precede an OTA error. For recovery hints only."""
        for job in ("publish / release", "publish / prepare / execute", "publish / confirm / execute"):
            matches = [s for s in self.observed_steps(job) if s.get("name") == "Verify public assets before OTA"]
            if len(matches) == 1 and matches[0].get("status") == "completed" and matches[0].get("conclusion") == "success":
                return True
        return False

    def known_failure(self, writers, gates, stopped):
        active = self.status in ("queued", "in_progress", "pending", "requested") and self.result is None
        failed = self.status == "completed" and self.result == "failure"
        if not (active or failed):
            return False
        observed = False
        for name, job in self.jobs.items():
            status, result = job["status"], job["conclusion"]
            if status == "completed" and result in ("success", "skipped"):
                continue
            if active and status in ("queued", "in_progress", "pending", "requested") and result is None:
                if name not in writers and name not in gates:
                    return False
            elif status == "completed" and result == "failure":
                # A revoked permit may itself fail. Only a completed run and
                # an explicit stop can unblock its sole authorized replacement.
                if name not in writers and not (stopped and failed and name in gates):
                    return False
            else:
                return False
            observed = True
        return observed


def merged_pull(api, sha, data):
    records = api.pages(f"commits/{sha}/pulls")
    matches = [p for p in records if p.get("merged_at") and p.get("merge_commit_sha") == sha
               and p.get("base", {}).get("ref") == "main"]
    require(len(matches) == 1 and positive(matches[0]["number"]), "缺少唯一合并记录")
    pr = matches[0]
    head = d.git("rev-parse", sha + "^2")
    require(pr["base"]["repo"]["full_name"] == api.repo == pr["head"]["repo"]["full_name"]
            and pr["head"]["ref"] == data["branch"] and pr["head"]["sha"] == head
            and pr["state"] == "closed" and not pr.get("draft"), "合入归属不符")
    require([l["name"] for l in pr["labels"] if l["name"].startswith("release:")] ==
            ["release:" + data["policy"]] and release.notes(pr["body"]) == data["notes"],
            "合入后的策略或说明已变")
    return pr


def android_identity(record):
    """Check the historical tag and files. A later latest tag is allowed for history only."""
    data = record.data
    tag = release.android_tag(data["version"])
    info = release.metadata(tag, published_sha=record.sha)
    require(info["sha"] == record.sha and info["code"] == data["code"] and
            info["version"] == data["version"] and info["previous"] == data["previous"]
            and d.digest(info["changes"]) == data["aggregate"] and
            info["text"] == "；".join(info["changes"]) and
            re.fullmatch("[a-f0-9]{64}", info["sha256"]), "历史版本附件与原许可不符")
    return tag, info["sha256"]


def release_identity(record, run):
    evidence = run.receipt(r"publish / Android verified (android-v[0-9.]+) ([a-f0-9]{64})",
                           "Verify Android receipt")
    require(run.success and run.passed("publish / release") and evidence
            and evidence == android_identity(record), "发布缺少原制品或 OTA 证明")
    return evidence


@dataclass
class Record:
    sha: str
    head: str
    number: int
    data: dict
    separate: bool
    runs: dict = field(default_factory=dict)
    receipts: dict = field(default_factory=dict)
    ready: bool = False
    reason: str = ""
    replaced_by: str = ""
    replacement_verified: bool = False

    @property
    def targets(self):
        return ({"ecs"} if self.data["deploy"] else set()) | (
            {"android"} if self.data["policy"] != "skip" else set())

    @property
    def outstanding(self):
        return self.targets.difference(self.receipts)

    @property
    def settled(self):
        return self.ready and not self.outstanding and not self.reason

    def describe(self, *, stopped=False):
        parts = [f"已合入 #{self.number}"]
        for lane, title in (("ecs", "ECS"), ("android", "Android")):
            if lane not in self.targets:
                continue
            run = self.runs.get(lane)
            if not run:
                parts.append(f"{title} 未核实")
                continue
            if lane in self.receipts:
                state = "已核验 " + self.receipts[lane][0]
            else:
                outcome = ("已取消" if run.result == "cancelled" else
                           "失败" if run.status == "completed" and not run.success else
                           "进行中" if run.status == "in_progress" else "待确认")
                state = f"{run.activity(lane)} {outcome}"
            parts.append(f"{title} {state}（{run.link()}）")
        if self.replacement_verified:
            parts.append("替代已完成，核验提交 " + self.replaced_by[:9])
        elif self.replaced_by:
            parts.append(("已完成，已由 " if self.settled else "已获授权替代 ") + self.replaced_by[:9] + " 更新")
        if self.reason:
            parts.append(self.reason)
        if stopped and self.outstanding and not self.replaced_by:
            parts.append("原任务已停止，维护者请核对已写结果和指定替代任务，禁止重试原任务")
        elif self.outstanding and not self.replaced_by and not self.reason:
            active = {lane for lane in self.outstanding if lane in self.runs and self.runs[lane].status != "completed"}
            if active:
                parts.append("等待原运行结束，勿另启生产任务")
            if "ecs" in self.outstanding - active:
                parts.append("维护者请核对原运行的镜像摘要和健康结果，确认缺步后再恢复部署")
            if "android" in self.outstanding - active:
                ci = self.runs.get("android")
                if ci and ci.verified_public_assets():
                    parts.append("制品已公开，维护者请核对更新接口并从原运行恢复 OTA，勿重发")
                else:
                    parts.append("维护者请先核对原标签、草稿和公开制品，仅从原运行恢复缺步，勿重发")
        elif not self.targets:
            parts.append("无生产写入")
        return " · ".join(parts)


# A failed read-only step must not be misclassified as an independent production failure.
ANDROID_STAGES = {"draft": "草稿制品", "public": "公开制品", "prepare": "准备 OTA", "confirm": "确认 OTA"}
ANDROID_WRITERS = {"publish / release"} | {f"publish / {name} / execute" for name in ANDROID_STAGES}
ECS_WRITERS = {BUILD, "push-image", "build-image"}
ANDROID_GATES = {f"publish / permit-{stage} / authorize" for stage in ANDROID_STAGES} | {
    f"publish / {stage} / recheck / observe" for stage in ANDROID_STAGES}
ECS_GATES = {"permit-image / authorize", "permit-deploy / authorize",
             "recheck-image / observe", "recheck-deploy / observe"}
ANDROID_ACTIVITY = {
    **{f"publish / {name} / execute": title for name, title in ANDROID_STAGES.items()},
    **{f"publish / permit-{name} / authorize": title + "授权" for name, title in ANDROID_STAGES.items()},
    **{f"publish / {name} / recheck / observe": title + "复核" for name, title in ANDROID_STAGES.items()},
    "publish / release": "构建与签名", PRE: "发布预检",
}
ECS_ACTIVITY = {
    BUILD: "部署和健康核验", "push-image": "推送镜像", "build-image": "构建镜像", "preflight": "部署预检",
    "permit-image / authorize": "镜像授权", "permit-deploy / authorize": "部署授权",
    "recheck-image / observe": "镜像复核", "recheck-deploy / observe": "部署复核",
}
OPERATIONS = {
    "Reserve private draft": "创建草稿", "Attach original APK": "上传 APK",
    "Attach original checksum": "上传校验和", "Attach original metadata": "上传版本说明",
    "Verify immutable draft and publish": "公开制品", "Verify public assets before OTA": "回验公开制品",
    "Prepare OTA and check local API": "准备 OTA", "Check live API and update URL": "验证更新接口",
    "Confirm OTA after public and local checks": "确认 OTA",
    "Require matching ECS deployment when backend changed": "等待本次 ECS 部署",
    "Recheck stage and push exact digest": "推送镜像", "Deploy and verify API image": "部署和健康核验",
}


def inspect_record(api, record, *, stopped=False):
    sha = record.sha
    ci = checked_run(api, CI, sha)
    record.runs["android"] = ci
    require(all(ci.passed(job) for job in d.JOBS) and
            ci.passed(PRE), "主干核心或发布预检未完成")
    if "ecs" in record.targets:
        ecs = checked_run(api, ECS, sha)
        record.runs["ecs"] = ecs
        require(ecs.passed("preflight"), "部署预检未完成")
        if ecs.success:
            record.receipts["ecs"] = ecs_identity(ecs)
        else:
            require(ecs.known_failure(ECS_WRITERS, ECS_GATES, stopped), "部署失败原因或尝试未核实")
    if "android" in record.targets:
        if ci.success:
            require("ecs" not in record.outstanding, "混合发布缺同提交部署")
            record.receipts["android"] = release_identity(record, ci)
        else:
            require(ci.known_failure(ANDROID_WRITERS, ANDROID_GATES, stopped), "发布失败原因或尝试未核实")
    else:
        require(ci.success and not any(n in ANDROID_WRITERS and j["conclusion"] != "skipped"
                                       for n, j in ci.jobs.items()), "无发布提交主干检查未结清")
    record.ready = True


def first_parent(anchor, main):
    require(SHA.fullmatch(anchor) and SHA.fullmatch(main), "主干或启用点错误")
    if anchor == main:
        return []
    chain = d.git("rev-list", "--first-parent", "--max-count=" + str(HISTORY_LIMIT + 1),
                  anchor + ".." + main).splitlines()
    require(0 < len(chain) <= HISTORY_LIMIT and chain[0] == main
            and d.git("rev-parse", chain[-1] + "^1") == anchor, "未找到第一父链起点或历史超限")
    return list(reversed(chain))


def active_manual(api, *, current_run=None):
    """Check all live manually dispatched protected workflows before granting exclusivity."""
    # Read running jobs last so a queued -> running transition cannot evade both queries.
    for state in ("requested", "pending", "queued", "waiting", "in_progress"):
        rows = api.pages(f"actions/runs?event=workflow_dispatch&status={state}", "workflow_runs")
        for row in rows:
            require(positive(row["id"]) and row["event"] == "workflow_dispatch"
                    and row["repository"]["full_name"] == api.repo, "手工运行身份不明")
            if row["id"] == current_run:
                continue
            path = workflow_path(row.get("path"), row.get("head_sha"))
            if path.removeprefix(".github/workflows/") not in NON_PRODUCTION_DISPATCHES:
                return True
    return False


def budget(records, targets, *, extra=0, deployments=0, starting=True):
    """Reserve for both sides of each permit using the single-page REST cost.

    Five dispatch states and one main read, then PR + run + workflow + jobs
    per merge and another run/workflow/jobs per ECS deployment. Pagination,
    polling and ordinary release calls consume the reserve. Check the actual
    runner's remaining quota again at each stage because it is shared.
    """
    scans = 6 + 4 * (len(records) + extra) + 3 * (
        sum("ecs" in row.targets for row in records) + deployments)
    if not starting:
        return STAGE_REQUESTS + scans
    stages = sum(STAGES[lane] for lane in targets)
    # Each draft attachment consumes its own approval in addition to creation.
    assets = DRAFT_ASSETS if "android" in targets else 0
    # Admission is before preflight. A worker checks its actual remaining
    # quota after preflight has already read the history.
    preflight = len(targets) * (scans + PREFLIGHT_REQUESTS) if extra else 0
    return (PRODUCTION_RESERVE + preflight + stages * (2 * scans + STAGE_REQUESTS)
            + assets * (scans + STAGE_REQUESTS // 2))


@dataclass
class Ledger:
    policy: Policy
    main: str
    records: list = field(default_factory=list)
    gaps: list = field(default_factory=list)
    manual: bool = False

    @property
    def pending(self):
        return [r for r in self.records if not r.settled and not r.replaced_by]

    @property
    def clear(self):
        return not (self.gaps or self.manual or self.pending)

    @property
    def replacing(self):
        return bool(self.policy.replacement) and not any(r.replacement_verified for r in self.records)

    def room(self, data, *, available=None):
        targets = ({"ecs"} if data["deploy"] else set()) | (
            {"android"} if data["policy"] != "skip" else set())
        prior = self.pending[0] if not targets and self.pending else None
        if prior:
            targets = prior.outstanding
        # Leave a slot for a designated repair even when merging only a doc.
        # A repair itself may use that last slot. No admission limit can
        # invalidate the original worker's read of the existing chain.
        reserve = 1 if targets and not self.replacing else 0
        if len(self.records) + 1 + reserve > HISTORY_LIMIT:
            return False
        if available is not None:
            # In-flight stages already spent some quota. Only a real failure
            # or a new production task needs the full start-up estimate here.
            if not targets:
                return available >= PREFLIGHT_REQUESTS
            starting = not prior or any(prior.runs[lane].status == "completed" for lane in targets)
            required = budget(self.records, targets, extra=1, deployments=int(data["deploy"]), starting=starting)
            return available >= required + (PREFLIGHT_REQUESTS if prior else 0)
        deployments = int(data["deploy"]) + reserve * int("ecs" in targets)
        return not targets or budget(self.records, targets, extra=1 + reserve,
                                     deployments=deployments) <= ACTIONS_REST_LIMIT

    def candidate(self, head, data, paths):
        if (self.manual or self.gaps or not data or data["base"] != self.main
                or head in self.policy.stopped or not self.room(data)):
            return False
        pending = self.pending
        if not pending:
            return not self.replacing
        if len(pending) != 1 or not pending[0].ready:
            return False
        prior = pending[0]
        if prior.sha in self.policy.stopped or self.replacing:
            return (self.policy.replacement == prior.sha + ":" + head and prior.sha in self.policy.stopped
                    and all(r.status == "completed" for r in prior.runs.values()) and
                    ("ecs" not in prior.outstanding or data["deploy"]) and
                    ("android" not in prior.outstanding or data["policy"] != "skip"))
        return (self.policy.mode == "isolate" and independent(data, paths, head=head)
                and regular_delta(self.main, head, paths))

    def owner(self, sha, lane):
        require(self.policy.enforced and not self.manual and not self.gaps, "历史或手工生产状态未核实")
        require(len(self.pending) == 1 and self.pending[0].sha == sha, "不是待执行的原交付")
        row = self.pending[0]
        require(row.ready and lane in row.outstanding and sha not in self.policy.stopped
                and not self.policy.replacement.startswith(sha + ":"), "当前写入已完成、停止或被替代")
        return row

    def manual_allowed(self, sha):
        return self.main == sha and self.clear and not self.replacing and sha not in self.policy.stopped


def _successor(ledger, row):
    earlier = ledger.pending
    if not earlier:
        return
    if row.separate:
        return
    # Do not erase the old obligation on a stop message. The designated
    # replacement must have actually merged onto the precise intervening chain.
    if not ledger.gaps and len(earlier) == 1:
        old = earlier[0]
        if (ledger.policy.replacement == old.sha + ":" + row.head and old.sha in ledger.policy.stopped
                and old.ready and all(r.status == "completed" for r in old.runs.values())
                and old.outstanding.issubset(row.targets)):
            old.replaced_by = row.sha
            return
    ledger.gaps.append((row.sha, "前序交付未结，后继无法证明无关"))


def _record(api, sha, signers):
    data = d.merged_intent(sha, api.repo, signers)
    pr = merged_pull(api, sha, data)
    changes = d.paths(data["base"], sha)
    require(d.needs_ecs(changes) == data["deploy"], "部署义务与签署不符")
    separate = independent(data, changes, head=pr["head"]["sha"]) and regular_delta(data["base"], sha, changes)
    return Record(sha, pr["head"]["sha"], pr["number"], data, separate)


def rebuild(api, policy, main, signers, *, manual_run=None, manual_start=False,
            initiating=None, preview_tip=False, continuing=None):
    """Keep known rows even at an unverifiable entry. No gap is a successful checkpoint."""
    ledger = Ledger(policy, main)
    try:
        chain = first_parent(policy.anchor, main)
        if preview_tip and chain:
            # Only an unsigned, current manually previewed tip is excluded. It
            # cannot be a successor while any earlier work is outstanding.
            require(manual_run and chain.pop() == main, "预览只处理当前主干")
    except (ValueError, KeyError, TypeError, RuntimeError, subprocess.SubprocessError, OSError):
        ledger.gaps.append((main, "第一父链无法核实"))
        return ledger
    try:
        ledger.manual = active_manual(api, current_run=manual_run)
    except (ValueError, KeyError, TypeError, RuntimeError, HTTPException, OSError):
        # Keep reporting every known obligation even when dispatches are unreadable.
        ledger.gaps.append((main, "手工运行身份或状态无法核实"))

    successor = False
    for sha in chain:
        try:
            row = _record(api, sha, signers)
            _successor(ledger, row)
            ledger.records.append(row)
            if successor:
                # A's writer needs B's signed tree and proof of independence, never
                # B's own post-merge CI. Only a full controller view may admit C.
                require(row.separate and not row.targets and sha not in policy.stopped,
                        "在途任务存在非独立或已停止的后继")
                row.ready = True
            elif initiating == sha:
                # Only the original worker checking permission to schedule a build.
                # No gate, permit, receipt or production operation accepts this view.
                row.ready = True
            else:
                inspect_record(api, row, stopped=sha in policy.stopped)
            successor = successor or sha == continuing
        except (ValueError, KeyError, TypeError, AttributeError, RuntimeError, subprocess.SubprocessError, OSError):
            # Neither API errors nor PR bodies can flow into issue/comment text.
            failure = "合入身份、最新尝试或最终回读缺失，请核对原运行"
            if ledger.records and ledger.records[-1].sha == sha:
                ledger.records[-1].reason = failure
            ledger.gaps.append((sha, failure))
    for i, row in enumerate(ledger.records):
        if row.targets and row.settled:
            later = next((r for r in ledger.records[i+1:] if r.settled and r.targets & row.targets), None)
            if later:
                row.replaced_by = later.sha
    if policy.replacement:
        original = next((r for r in ledger.records if r.sha == policy.replacement[:40]), None)
        if not original or original.settled:
            ledger.gaps.append((policy.replacement[:40], "替代指令与未结历史不符"))
        elif original.replaced_by:
            # Keep the immutable A -> D binding after D finishes. Removing it
            # before advancing the verified anchor must expose the old gap.
            original.replacement_verified = any(
                r.sha == original.replaced_by and r.head == policy.replacement[41:] and r.settled
                for r in ledger.records)
    if not ledger.gaps and api.request("commits/main")["sha"] != main:
        ledger.gaps.append((main, "核对期间主干变化"))
    if not ledger.gaps and (continuing or manual_run):
        if manual_run:
            targets = {"android" if preview_tip else "ecs"}
        else:
            targets = next((r.outstanding for r in ledger.records if r.sha == continuing), set())
        remaining = getattr(api, "remaining", None)
        expected = budget(ledger.records, targets, starting=bool(initiating or manual_start))
        if not positive(remaining) or remaining < expected:
            ledger.gaps.append((main, "生产核验配额不足或未知，保留原任务，恢复后重查"))
    return ledger


def notify_ledger(ledger, notify):
    for row in ledger.records:
        # No mutable "latest" information in this result. Notification dedup
        # includes the producing attempt, so duplicate events do not repost.
        notify(row.number, row.sha, row.describe(stopped=row.sha in ledger.policy.stopped))
    if ledger.gaps:
        sha, reason = ledger.gaps[0]
        known = f"已知 {len(ledger.pending)} 笔待核实" if ledger.pending else "未结总数未知"
        notify(None, sha, "交付历史不完整，" + known + "。" + reason + "。恢复证据后重查，禁止重复发包。")


def plan_controller(controller):
    policy = Policy.read()
    if policy.mode == "off":
        return None
    ledger = rebuild(controller.api, policy, controller.base, controller.signers)
    if policy.mode == "observe":
        print("交付队列只读对照", len(ledger.records), "笔，未结", len(ledger.pending),
              "笔，缺口", len(ledger.gaps), "项")
        return None
    notify_ledger(ledger, controller.notify)
    return ledger


_control_key = None


def take_control_key():
    """Remove the app key before invoking git, gh or any advisory audits."""
    global _control_key
    _control_key = os.environ.pop("DELIVERY_APP_KEY", None)


def live_policy():
    """Compare run-start variables to a fresh restricted reading in delivery-control."""
    import json
    from pathlib import Path

    # Keep GH_TOKEN, checkout paths and caller-supplied Node options out of the broker.
    keys = ("PATH", "GITHUB_REPOSITORY", "GITHUB_REF", "DELIVERY_APP_ID")
    child = {key: os.environ[key] for key in keys}
    require(bool(_control_key), "控制侧读取权限未就绪")
    child["DELIVERY_APP_KEY"] = _control_key
    script = Path(__file__).with_name("delivery_variables.mjs").resolve()
    result = subprocess.run(["node", str(script)], cwd="/", env=child, capture_output=True, timeout=60)
    require(not result.returncode and 0 < len(result.stdout) <= 131072, "实时授权无法核实")
    live = json.loads(result.stdout)
    names = ("DELIVERY_MODE", "DELIVERY_QUEUE_MODE", "DELIVERY_QUEUE_ANCHOR",
             "DELIVERY_SIGNERS", "DELIVERY_APP_ID", "DELIVERY_BOOTSTRAP",
             "DELIVERY_STOPPED", "DELIVERY_REPLACEMENT", "DELIVERY_MANUAL_ECS")
    require(live.get("DELIVERY_MODE") == "merge" and live.get("DELIVERY_SIGNERS")
            and live.get("ECS_HOST_KEY") and live["ECS_HOST_KEY"] == os.getenv("ECS_HOST_KEY")
            and live.get("KIRASTREAM_API_URL") and live["KIRASTREAM_API_URL"] == os.getenv("API_URL")
            and all(live.get(k, "") == os.getenv(k, "") for k in names), "实时许可已变化")
    policy = Policy.read(live)
    require(policy.enforced, "未启用实时生产保护")
    return policy


def final_candidate(controller, observed, head, data, paths):
    """Repeat mutable checks just before issuing a gate, never borrow an earlier approval."""
    if observed is None:
        return False
    policy = live_policy()
    if policy != observed.policy:
        return False
    fresh = rebuild(controller.api, policy, controller.base, controller.signers)
    if not fresh.candidate(head, data, paths):
        return False
    if fresh.pending and not fresh.replacing:
        from delivery_permit import environment_state
        prior = fresh.pending[0]
        try:
            for lane in sorted(prior.outstanding):
                approval = environment_state(controller.api, lane, prior.runs[lane].number)
                if not re.fullmatch("[a-f0-9]{64}", approval):
                    return False
        except (RuntimeError, ValueError, KeyError, TypeError, OSError):
            return False
    remaining = getattr(controller.api, "remaining", None)
    if not positive(remaining) or remaining < CONTROL_RESERVE:
        return False
    actions = getattr(controller, "actions_api", None)
    if (not actions or actions.repo != controller.api.repo or policy != live_policy()
            or actions.request("commits/main")["sha"] != controller.base):
        return False
    available = getattr(actions, "remaining", None)
    return positive(available) and fresh.room(data, available=available)
