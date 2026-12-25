"""Run on trusted main only. GitHub is the durable record, signal payloads are hints."""
import json
import os
import re
import subprocess
from urllib.parse import quote

import delivery as d
from delivery import require
from delivery_api import Api
import release

GATE = "KiraStream delivery authorization"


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


def latest_run(api, workflow, sha, event):
    runs = api.pages(f"actions/workflows/{workflow}/runs?event={event}&head_sha={sha}", "workflow_runs")
    return max((r for r in runs if r["head_sha"] == sha and r["event"] == event
                and r["path"] == ".github/workflows/"+workflow
                and r["head_repository"]["full_name"] == api.repo),
               key=lambda r:r["id"], default=None)


def run_state(run):
    if not run or run["status"] != "completed":
        return "等待"
    return "通过" if run["conclusion"] == "success" else "失败"


def pr_ready(api, pr):
    sha = pr["head"]["sha"]
    run = latest_run(api, "ci.yml", sha, "pull_request")
    if not run or run["head_branch"] != pr["head"]["ref"]:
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
    jobs = api.pages(f"actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs", "jobs")
    if run_state(run) != "通过" or not d.check_jobs(jobs,sha):
        details = []
        for name in d.JOBS:
            matches = [j for j in jobs if j.get("name") == name]
            if not matches:
                details.append(f"{name} 缺失")
            for job in matches:
                reason = ("同名重复" if len(matches) > 1 else
                          "提交不匹配" if job.get("head_sha") != sha else
                          "未完成" if job.get("status") != "completed" else
                          job.get("conclusion") or "无结果")
                if reason != "success":
                    details.append(f"{name} #{job.get('id', '?')} {reason}")
        return (f"PR 检查失败（运行 {run['id']}，第 {run['run_attempt']} 次，{run['conclusion']}）"
                + "、".join(details))
    return ""


class Controller:
    def __init__(self, api):
        self.api = api
        self.call = api.request
        self.repo = api.repo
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
        if any(x["user"]["login"] == self.bot and marker in (x.get("body") or "") for x in records):
            return
        link = f"https://github.com/{self.repo}/actions?query=sha%3A{sha}"
        payload = dict(body=f"{marker}\n@{self.maintainer} {state} · [{sha[:9]} 的检查记录]({link})")
        if not number:
            payload["title"] = "交付协调失败 "+sha[:9]
        self.call(path,"POST",payload)

    def gate(self, sha, ok, reason):
        runs = self.api.pages(f"commits/{sha}/check-runs?check_name={quote(GATE)}","check_runs")
        result = "success" if ok else "action_required"
        own = [x for x in runs if str(x["app"]["id"]) == os.environ["DELIVERY_APP_ID"]]
        if own and own[0]["conclusion"] == result:
            return
        self.call("check-runs","POST",dict(name=GATE, head_sha=sha,status="completed",
                  conclusion=result,output=dict(title=reason,summary=reason)))

    def status(self, run, required_job):
        status = run_state(run)
        if status != "通过":
            return status
        jobs = self.api.pages(f"actions/runs/{run['id']}/jobs","jobs")
        matches = [j for j in jobs if j.get("name") == required_job]
        if len(matches) != 1 or (matches[0].get("head_sha") != self.base or
                matches[0].get("status") != "completed" or matches[0].get("conclusion") != "success"):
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
        if pr and ((pr.get("user") or {}).get("login") != self.bot or pr["draft"] or pr["head"]["sha"] != sha):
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
        result = pr_ready(self.api, pr)
        if result:
            if not result.startswith("等待"):
                stop(result+"，请修复后推送或重跑完整检查")
            return
        if not settled and not replacement_allowed(self.base,sha):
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
                or pr_ready(self.api,fresh)):
            return stop("合入条件已变化，等待重新校验")
        try:
            d.preview(data,self.repo,self.signers,sha)
        except ValueError:
            return stop("版本或说明已过期，请核对基线并重签")
        self.gate(sha,True,"授权与检查通过")
        try:
            merged = self.call(f"pulls/{n}/merge","PUT",dict(sha=sha,merge_method="merge"))
            require(merged["merged"], "未合入")
        except RuntimeError:
            current = self.call(f"pulls/{n}")
            if not current["merged"]:
                if current["head"]["sha"] != sha:
                    return stop("合入请求期间提交已变化，等待重新校验")
                raise
        return True

    def run(self):
        require(re.fullmatch("[a-f0-9]{40}",os.getenv("DELIVERY_BOOTSTRAP","")), "缺少启用基线")
        try:
            done = self.settled()
        except Exception:
            self.notify(None,self.base,"主干状态核验失败，请核对发布、部署及修复许可")
            raise
        errors = []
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
        require(not errors,"交付协调失败")


def replacement_allowed(base, head):
    return (base in os.getenv("DELIVERY_STOPPED","").split()
            and bool(re.fullmatch("[a-f0-9]{40}",head))
            and os.getenv("DELIVERY_REPLACEMENT") == base+":"+head)


if __name__ == "__main__":
    repo = os.environ["GITHUB_REPOSITORY"]
    require(repo == release.REPO and os.environ["GITHUB_REF"] == "refs/heads/main", "非生产主干")
    Controller(Api(repo, os.environ["GH_TOKEN"])).run()
