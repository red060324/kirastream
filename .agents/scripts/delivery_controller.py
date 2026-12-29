"""Run on trusted main only. GitHub is the durable record, signal payloads are hints."""
from http.client import HTTPException
import json
import os
import re
import subprocess
from urllib.parse import quote

import ci_audit
import ci_changes
import ci_evidence
import delivery as d
import delivery_queue as queue
from delivery import require
from delivery_api import Api
import release

GATE = "KiraStream delivery authorization"
IOS_WORKFLOW = "ci-ios.yml"
IOS_WORKFLOW_PATH = ".github/workflows/" + IOS_WORKFLOW
NON_RETRYABLE_PREFIXES = (
    "存在未登记路径",
    "PR 变更超过 300 文件",
    "PR 删除了 .github/workflows/ci-ios.yml",
    "PR 缺少原生工作流",
    "CI 控制变更",
    "归档或能力复核",
    "无法核实 CI 影响",
)


def _sanitize_path(path):
    return re.sub(r"[^\w./-]", "?", str(path))[:80]


def _tree_has_file(sha, rel_path):
    # Only a successful, empty listing proves absence. cat-file -e cannot
    # distinguish a missing path from an unreadable commit.
    return bool(d.git("ls-tree", "--name-only", "-z", sha, "--", rel_path))


def _same_attempt(job, run):
    return (ci_evidence.positive(job.get("run_id")) and job["run_id"] == run["id"]
            and ci_evidence.positive(job.get("run_attempt")) and job["run_attempt"] == run["run_attempt"])


def _jobs_passed(jobs, run, expected_names):
    return (d.check_named_jobs(jobs, run["head_sha"], expected_names)
            and all(_same_attempt(job, run) for job in jobs if job.get("name") in expected_names))


def _job_failure_details(jobs, run, expected_names):
    details = []
    for name in expected_names:
        matches = [j for j in jobs if j.get("name") == name]
        if not matches:
            details.append(f"{name} 缺失")
        for job in matches:
            reason = ("同名重复" if len(matches) > 1 else
                      "提交不匹配" if job.get("head_sha") != run["head_sha"] else
                      "运行或尝试不匹配" if not _same_attempt(job, run) else
                      "未完成" if job.get("status") != "completed" else
                      job.get("conclusion") or "无结果")
            if reason != "success":
                details.append(f"{name} #{job.get('id', '?')} {reason}")
    return details


def managed(body, block):
    text = body or ""
    if not text:
        return block
    require(text.count(d.START) == text.count(d.END) == 1, "人工 PR 或边界冲突")
    before, _, rest = text.partition(d.START)
    old, sep, after = rest.partition(d.END)
    require(sep and "## 用户更新说明" not in before + after, "更新说明冲突")
    return before + block + after


def describe(branch, head, changed, data):
    mode = data["policy"] if data else "skip"
    docs = sorted({"/".join(p.split("/")[:3]) for p in changed
                   if re.fullmatch(r"specs/archive/[a-z0-9-]+/spec.md",p)})
    summary = "、".join(docs) or ("Fast Path" if data else "待核对")
    title = d.git("log", "-1", "--format=%s", head+"^" if data else head)
    title = re.sub(r"[^\w\u4e00-\u9fff .():/-]", "", title)[:120] or branch
    areas = sorted({p.split("/")[0] for p in changed if re.fullmatch(r"[.\w/-]+",p)})
    evidence = data["evidence"] if data else "尚未验证，等待合并授权"
    notes = data["notes"] if data else []
    target = data["version"] if data else None
    links = [f"[{p.split('/')[-1]}]({p}/spec.md)" for p in docs]
    links.extend(f"[验收报告]({p}/report.md)" for p in docs if p+"/report.md" in changed)
    lines = [d.START, "## 关联规范", " · ".join(links) or summary, "## 变更摘要", title,
             f"涉及 {len(changed)} 个文件，范围 {'、'.join(areas)[:250]}。",
             "## PRE_MERGE 门禁核验表", evidence, "提交 " + head,
             "## 发布策略", "release:" + mode + (" · " + release.android_tag(target) if target else ""),
             "后端部署" if d.needs_ecs(changed) else "无后端部署",
             "## 用户更新说明", *["- "+s for s in notes], "## 交付记录", d.END]
    return title, "\n".join(lines), "release:" + mode


def latest_run(api, workflow, sha, event, branch="main"):
    runs = api.pages(f"actions/workflows/{workflow}/runs?event={event}&head_sha={sha}", "workflow_runs")
    # The endpoint already scopes the list. Filtering records first could
    # revive an older success when the latest attempt cannot be verified.
    run = ci_evidence.latest(runs)
    if run and ci_evidence.valid_run(run, api.repo, workflow, event, branch, sha):
        return run
    return None


def run_state(run):
    if not run or run["status"] != "completed":
        return "等待"
    return "通过" if run["conclusion"] == "success" else "失败"


def pr_ready(api, pr, changed=None):
    if not changed:
        return "缺少变更路径差异，拒绝合入"
    info = ci_changes.classify(changed)
    if info["unknown_paths"]:
        shown = "、".join(_sanitize_path(p) for p in info["unknown_paths"][:5])
        return f"存在未登记路径（须先单独合入 --control PR 登记至主干 ci_changes.py 后再同步本分支）：{shown}"
    sha = pr["head"]["sha"]
    if ci_changes.touches_archive(changed):
        try:
            from spec_verify import verify_objects
            verify_objects(pr["base"]["sha"], sha)
        except (ImportError, ValueError, OSError, subprocess.SubprocessError):
            return "归档或能力复核失败，请刷新受信工具并按本次主干重新预览"
    if ci_changes.ROLLOUT != "shadow":
        return ci_evidence.pr_ready(api, pr, changed, _tree_has_file)
    run = latest_run(api, "ci.yml", sha, "pull_request", pr["head"]["ref"])
    if not run:
        return "等待 PR 检查"
    valid = any(p["number"] == pr["number"] and p["head"]["sha"] == sha
                and p["base"]["sha"] == pr["base"]["sha"] for p in run["pull_requests"])
    snapshot = f"PR {pr['number']} {sha} {pr['base']['sha']} "
    title = run["display_title"]
    expected = [x["name"] for x in pr["labels"] if x["name"].startswith("release:")]
    if (not title.startswith(snapshot) or
            [s for s in title[len(snapshot):].split(",") if s.startswith("release:")] != expected):
        return "等待当前发布策略的检查"
    if not valid or run["created_at"] < pr["created_at"]:
        return "等待当前 PR 和基线的检查"
    if run_state(run) == "等待":
        return "等待 PR 检查"
    jobs = ci_evidence.jobs_for(api, run)
    if run_state(run) != "通过" or not _jobs_passed(jobs, run, d.JOBS):
        details = _job_failure_details(jobs, run, d.JOBS)
        return (f"PR 检查失败（运行 {run['id']}，第 {run['run_attempt']} 次，{run['conclusion']}）"
                + "、".join(details))
    if info["ios_pr"]:
        try:
            has_workflow = _tree_has_file(sha, IOS_WORKFLOW_PATH)
        except (subprocess.CalledProcessError, OSError):
            return "无法核对 PR 提交树中的 iOS 工作流，拒绝合入"
        if not has_workflow:
            if _jobs_passed(jobs, run, (d.IOS_JOB,)):
                return ""
            return "PR 删除了 .github/workflows/ci-ios.yml 且 ci.yml 未通过 iOS Native Gate，拒绝合入"
        ios_run = latest_run(api, IOS_WORKFLOW, sha, "pull_request", pr["head"]["ref"])
        if not ios_run:
            if len(changed) > 300:
                return ("PR 变更超过 300 文件且未找到对应的 ci-ios.yml 运行，"
                        "请按仓库规则拆分为不超过 300 文件的 PR 后重新推送（手动运行无法替代受管 PR 门禁）")
            return "等待 iOS Native CI 检查"
        ios_valid = any(p["number"] == pr["number"] and p["head"]["sha"] == sha
                        and p["base"]["sha"] == pr["base"]["sha"] for p in ios_run["pull_requests"])
        ios_title = f"PR {pr['number']} {sha} {pr['base']['sha']}"
        if (ios_run["display_title"] != ios_title
                or not ios_valid or ios_run["created_at"] < pr["created_at"]):
            return "等待当前 PR 和基线的 iOS 检查"
        if run_state(ios_run) == "等待":
            return "等待 iOS Native CI 检查"
        ios_jobs = ci_evidence.jobs_for(api, ios_run)
        if run_state(ios_run) != "通过" or not _jobs_passed(ios_jobs, ios_run, (d.IOS_JOB,)):
            details = _job_failure_details(ios_jobs, ios_run, (d.IOS_JOB,))
            return (f"iOS Native CI 检查失败（运行 {ios_run['id']}，第 {ios_run['run_attempt']} 次，{ios_run['conclusion']}）"
                    + "、".join(details))
    return ""


class Controller:
    def __init__(self, api):
        self.api = api
        self.call = api.request
        self.repo = api.repo
        actions_token = os.environ.pop("DELIVERY_ACTIONS_READ_TOKEN", None)
        self.actions_api = Api(self.repo, actions_token) if actions_token else None
        self.bot = os.environ["DELIVERY_BOT"] + "[bot]"
        self.maintainer = os.environ["DELIVERY_MAINTAINER"]
        require(re.fullmatch("[A-Za-z0-9-]+",self.maintainer), "通知对象错误")
        self.signers = os.getenv("DELIVERY_SIGNERS","")
        self.base = self.call("commits/main")["sha"]
        require(d.git("rev-parse","HEAD") == self.base, "协调器版本已过期")

    def notify(self, number, sha, state):
        marker = "<!-- delivery-result:"+sha+":"+d.digest(state)+" -->"
        if number:
            path = f"issues/{number}/comments"
            records = self.api.pages(path)
        else:
            path = "issues"
            records = self.api.pages("issues?state=all&creator="+quote(self.bot))
        for record in records:
            # Deleted users may leave comments without an author.
            if not isinstance(record, dict) or not isinstance(record.get("user"), dict):
                continue
            body = record.get("body")
            if record["user"].get("login") == self.bot and isinstance(body, str) and marker in body:
                return
        link = f"https://github.com/{self.repo}/actions?query=sha%3A{sha}"
        payload = dict(body=f"{marker}\n@{self.maintainer} {state} · [{sha[:9]} 的检查记录]({link})")
        if not number:
            payload["title"] = "交付协调失败 "+sha[:9]
        self.call(path,"POST",payload)

    def gate(self, sha, ok, reason, *, only_existing_success=False):
        if ok:
            # A cached check list can still show a green gate we just revoked.
            return self.post_gate(sha, "success", reason)
        runs = self.api.pages(f"commits/{sha}/check-runs?check_name={quote(GATE)}","check_runs")
        own = [x for x in runs if str(x["app"]["id"]) == os.environ["DELIVERY_APP_ID"]]
        if only_existing_success and (not own or own[0]["conclusion"] != "success"):
            return
        if own and own[0]["conclusion"] == "action_required":
            return
        self.post_gate(sha, "action_required", reason)

    def post_gate(self, sha, result, reason):
        self.call("check-runs","POST",dict(name=GATE, head_sha=sha,status="completed",
                  conclusion=result,output=dict(title=reason,summary=reason)))

    def status(self, run, required_job):
        status = run_state(run)
        if status != "通过":
            return status
        jobs = ci_evidence.jobs_for(self.api, run)
        if run.get("head_sha") != self.base or not _jobs_passed(jobs, run, (required_job,)):
            return "未实际完成"
        return status

    def settled(self):
        if self.base == os.environ["DELIVERY_BOOTSTRAP"]:
            return True
        run = latest_run(self.api,"ci.yml",self.base,"push")
        states = ["主干 CI 和授权预检"+self.status(run, "publish / preflight")]
        if d.needs_ecs(d.paths(self.base+"^",self.base)):
            ecs = latest_run(self.api,"deploy-backend.yml",self.base,"push")
            states.append("ECS 部署"+self.status(ecs,"Build Go API Image & Deploy to Hangzhou ECS"))
        ok = all("通过" in s for s in states)
        if replacement_allowed(self.base,os.getenv("DELIVERY_REPLACEMENT","").split(":")[-1]):
            self.notify(None,self.base,"原交付已停止，仅允许获准的替代任务")
            return False
        if not ok and all(s.endswith(("等待","通过")) for s in states):
            return False
        pr = release.merged_pr(self.base)
        require(pr, "找不到主干 PR")
        data = d.merged_intent(self.base,self.repo,self.signers)
        if ok:
            if data["version"]:
                require(self.status(run,"publish / release") == "通过", "发布未完成")
                tag = release.android_tag(data["version"])
                require(release.latest() == tag and release.metadata(tag)["sha"] == self.base,
                        "版本附件未核实")
                states.append(f"[已发布 {tag}](https://github.com/{self.repo}/releases/tag/{tag})")
            else:
                states.append("仅合并，跳过 APK")
        else:
            if data["version"] and release.latest() == release.android_tag(data["version"]):
                states.append("GitHub 已公开，核对 OTA 和部署，恢复原任务，勿重发")
            else:
                states.append("请核对 Actions、部署和版本页，暂时故障重跑同一提交")
        self.notify(pr["number"],self.base," · ".join(states))
        return ok

    def reconcile(self, branch, sha, settled):
        refs = self.api.pages("pulls?state=all&base=main&head="+quote(self.repo.split("/")[0]+":"+branch,safe=""))
        same = [p for p in refs if p["head"]["repo"] and p["head"]["repo"]["full_name"] == self.repo
                and p["head"]["ref"] == branch]
        pr = next((p for p in same if p["state"] == "open"), None)
        if not pr and same:
            return
        if pr and ((pr.get("user") or {}).get("login") != self.bot or pr["head"]["sha"] != sha):
            return
        if pr:
            # A green authorization belongs to the previous merge request, not
            # to the head forever. Invalidate it before any wait or early exit.
            self.gate(sha, False, "重新核对当前主干、授权和最新检查", only_existing_success=True)
            if pr["draft"]:
                return
        root = d.git("merge-base",self.base,sha)
        changed = d.paths(root,sha)
        if not changed:
            return
        try:
            data = d.intent(sha,branch,self.base,self.repo,self.signers)
        except (ValueError,TypeError,KeyError,subprocess.CalledProcessError):
            data = None
        title, block, label = describe(branch,sha,changed,data)
        if not pr:
            pr = self.call("pulls","POST",dict(head=branch,base="main",title=title,body=block))
        n = pr["number"]
        def stop(reason):
            self.gate(sha,False,reason)
            self.notify(n,sha,reason)
        if pr["head"]["sha"] != sha:
            return
        body = pr["body"] or ""
        if body != block:
            try:
                replacement = managed(body,block)
            except ValueError:
                return stop("人工内容冲突，检查 PR 边界")
            if replacement != body:
                if "提交 "+sha in body:
                    return stop("说明已改变，恢复签署内容")
                fresh = self.call(f"pulls/{n}")
                if fresh["body"] != body or fresh["head"]["sha"] != sha:
                    return
                old = re.findall(r"^release:(skip|patch|minor|major)(?: · .*)?$",body,re.M)
                previous = [x["name"] for x in fresh["labels"] if x["name"].startswith("release:")]
                if len(old) != 1 or previous != ["release:"+old[0]]:
                    return stop("发布标签冲突，请核对原许可")
                self.gate(sha,False,"新提交待核验")
                self.call(f"pulls/{n}","PATCH",dict(body=replacement,title=title))
                if previous != [label]:
                    self.call(f"issues/{n}/labels/"+quote(previous[0],safe=""),"DELETE")
                    self.call(f"issues/{n}/labels","POST",dict(labels=[label]))
                return
        labels = [x["name"] for x in pr["labels"] if x["name"].startswith("release:")]
        if not labels:
            self.call(f"issues/{n}/labels","POST",dict(labels=[label]))
            return
        if labels != [label]:
            return stop("发布标签与授权冲突，核对原许可")
        if sha in os.getenv("DELIVERY_STOPPED","").split():
            return stop("授权已撤销")
        if not data:
            return stop("未获有效合并授权，核对主干并重新签署")
        if not self.call("branches/main")["protected"]:
            return stop("主干保护未开启")
        result = pr_ready(self.api, pr, changed)
        if result:
            if not result.startswith("等待"):
                if result.startswith(NON_RETRYABLE_PREFIXES):
                    stop(result)
                else:
                    stop(result+"，请修复后推送或重跑完整检查")
            return
        ledger = getattr(self, "ledger", None)
        if ledger is not None:
            if not ledger.room(data):
                return stop("交付历史或调用预算不足，核清未结任务后由维护者确认新起点")
            if not ledger.candidate(sha, data, changed):
                return stop("仍有相关生产任务、手工写入或历史证据缺口，等待核实")
        elif not settled and not replacement_allowed(self.base,sha):
            return stop("前一单未完成，核对主干交付状态")
        try:
            d.preview(data,self.repo,self.signers,sha)
        except ValueError:
            return stop("版本或说明已过期，请核对基线并重签")
        if os.getenv("DELIVERY_MODE") != "merge":
            return stop("观察模式，未自动合入")
        fresh = self.call(f"pulls/{n}")
        if (fresh["head"]["sha"] != sha or fresh["state"] != "open" or fresh["draft"]
                or fresh["base"]["ref"] != "main" or fresh["base"]["sha"] != self.base
                or fresh["body"] != body or fresh["mergeable"] is False
                or self.call("commits/main")["sha"] != self.base
                or [x["name"] for x in fresh["labels"] if x["name"].startswith("release:")] != [label]
                or pr_ready(self.api, fresh, changed)):
            return stop("合入条件已变化，等待重新校验")
        try:
            d.preview(data,self.repo,self.signers,sha)
        except ValueError:
            return stop("版本或说明已过期，请核对基线并重签")
        if ledger is not None:
            try:
                if not queue.final_candidate(self, ledger, sha, data, changed):
                    return stop("核对时前序交付或主干变化，须重查")
                final = self.call(f"pulls/{n}")
                if (final["state"] != "open" or final.get("draft") or final.get("mergeable") is not True
                        or final["body"] != body or final["head"]["sha"] != sha
                        or final["head"]["ref"] != branch or final["head"]["repo"]["full_name"] != self.repo
                        or final["base"]["ref"] != "main" or final["base"]["sha"] != self.base
                        or final["base"]["repo"]["full_name"] != self.repo
                        or [x["name"] for x in final["labels"] if x["name"].startswith("release:")] != [label]
                        or pr_ready(self.api, final, changed) or not self.call("branches/main")["protected"]):
                    return stop("合入条件已变化，等待重新校验")
                d.preview(data, self.repo, self.signers, sha)
                if self.call("commits/main")["sha"] != self.base:
                    return stop("主干变化，重新核准")
            except (RuntimeError, ValueError, OSError, KeyError, TypeError, subprocess.SubprocessError):
                return stop("实时许可或任务链无法核实，继续等待")
        try:
            self.gate(sha,True,"授权与检查通过")
            self.merge_attempted = True
            merged = self.call(f"pulls/{n}/merge","PUT",dict(sha=sha,merge_method="merge"))
            require(merged["merged"] is True, "未合入")
        except (RuntimeError, HTTPException, ValueError, TypeError, KeyError, OSError):
            # A lost response may already have committed the merge. Never
            # retry the PUT here or rely on a possibly stale list of checks.
            try:
                current = self.call(f"pulls/{n}")
                if current["merged"] is True and current["head"]["sha"] == sha:
                    return True
                reason = ("合入请求期间提交已变化，等待重新校验" if current["head"]["sha"] != sha
                          else "合入未确认，撤回本次授权检查，等待重新校验")
            except (RuntimeError, HTTPException, ValueError, TypeError, KeyError, OSError):
                self.post_gate(sha, "action_required", "合入结果未知，须核对原 PR 和当前主干")
                raise
            self.post_gate(sha, "action_required", reason)
            self.notify(n, sha, reason)
            return False
        return True

    def check_async_ios_main(self):
        if ci_changes.ROLLOUT != "shadow":
            try:
                ci_audit.bounded_reconcile(self)
            except Exception as exc:
                print("::warning::native audit limited:", type(exc).__name__)
            return
        try:
            res = self.call(f"actions/workflows/{IOS_WORKFLOW}/runs?event=push&branch=main&per_page=20")
            if not isinstance(res, dict) or not isinstance(res.get("workflow_runs"), list):
                raise ValueError("unexpected workflow_runs payload")
            by_sha = {}
            for run in res["workflow_runs"]:
                require(isinstance(run, dict) and isinstance(run.get("head_sha"), str),
                        "unexpected workflow run")
                by_sha.setdefault(run["head_sha"], []).append(run)
            if not by_sha:
                return
            ancestors = d.git("rev-list", "--first-parent", "-n", "100", self.base).splitlines()
            newest_sha = next((sha for sha in ancestors if sha in by_sha), None)
            if not newest_sha:
                return
            latest = ci_evidence.latest(by_sha[newest_sha])
            if (not ci_evidence.valid_run(latest, self.repo, IOS_WORKFLOW, "push", "main", newest_sha)
                    or latest.get("status") != "completed"):
                return
            attempt = latest["run_attempt"]
            jobs = ci_evidence.jobs_for(self.api, latest)
            if latest.get("conclusion") == "success" and _jobs_passed(jobs, latest, (d.IOS_JOB,)):
                return
            pr = release.merged_pr(newest_sha)
            target = None
            if pr is not None:
                require(isinstance(pr, dict) and type(pr.get("number")) is int and pr["number"] > 0,
                        "invalid iOS alert target")
                target = pr["number"]
            conclusion = latest.get("conclusion") or "无结果"
            self.notify(
                target,
                newest_sha,
                f"主干异步 iOS CI 失败（运行 {latest['id']}，第 {attempt} 次，结论 {conclusion}，不阻塞主干交付与 Android 发版）",
            )
        except (RuntimeError, ValueError, subprocess.CalledProcessError, OSError, HTTPException) as exc:
            print("::warning::async main iOS CI check skipped:", type(exc).__name__)

    def run(self):
        require(re.fullmatch("[a-f0-9]{40}",os.getenv("DELIVERY_BOOTSTRAP","")), "缺少启用基线")
        self.check_async_ios_main()
        try:
            self.ledger = queue.plan_controller(self)
            done = self.settled() if self.ledger is None else self.ledger.clear
        except Exception:
            self.notify(None,self.base,"主干状态核验失败，请核对发布、部署及修复许可")
            raise
        errors = []
        self.merge_attempted = False
        existing = json.loads(os.environ["DELIVERY_EXISTING"])
        require(isinstance(existing,dict), "启用前分支快照无效")
        for b in self.api.pages("branches"):
            name, sha = b["name"], b["commit"]["sha"]
            if not d.is_task(name) or existing.get(name) == sha:
                continue
            # A branch can advance after checkout but before the API lists it.
            # Its own push signal or scheduled reconciliation gets a fresh clone.
            try:
                snapshot = d.git("rev-parse","--verify","--quiet","refs/remotes/origin/"+name)
            except subprocess.CalledProcessError as exc:
                if exc.returncode != 1:
                    raise
                snapshot = None
            if snapshot != sha:
                print("Deferred until a checkout includes branch head",sha)
                continue
            try:
                if self.reconcile(name,sha,done):
                    break
            except Exception as exc:
                print("::error::",sha,type(exc).__name__)
                self.notify(None,sha,"交付协调失败，请查看 Actions 并核对权限、基线及版本")
                errors.append(sha)
            if self.merge_attempted:
                # A timed-out PUT can still complete. Rebuild on the next pass.
                break
        require(not errors,"交付协调失败")


def replacement_allowed(base, head):
    return (base in os.getenv("DELIVERY_STOPPED","").split()
            and bool(re.fullmatch("[a-f0-9]{40}",head))
            and os.getenv("DELIVERY_REPLACEMENT") == base+":"+head)


if __name__ == "__main__":
    queue.take_control_key()
    repo = os.environ["GITHUB_REPOSITORY"]
    require(repo == release.REPO and os.environ["GITHUB_REF"] == "refs/heads/main", "非生产主干")
    Controller(Api(repo, os.environ["GH_TOKEN"])).run()
