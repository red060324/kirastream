"""Manual previews run trusted main code only. Never execute the PR tree."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

import android_notes
import delivery as d
import release as r

NAME = "android-preview"
FILE = NAME + ".json"


def entry(commit, base, pr):
    changed = d.paths(base, commit)
    return dict(commit=commit, impact=android_notes.impact(changed), paths=d.digest(changed),
                pr=pr["number"], body=d.digest(pr["body"]), notes=d.digest(r.notes(pr["body"])))


def snapshot(pr, base, tag, old):
    head = pr["head"]["sha"]
    d.require(pr["base"]["ref"] == "main" and pr["head"]["repo"]["full_name"] == r.REPO
              and d.git("merge-base", base, head) == base, "手工预览必须基于当前主干")
    d.require(not any(line.startswith(d.PREFIX) for line in d.git(
        "show", "-s", "--format=%B", head).splitlines()), "签署任务请走自动发布")
    d.require(not any(p.startswith((".agents/", ".github/", "deploy/")) or p == "Makefile"
                      for p in d.paths(base, head)), "控制设施改动需单独签署授权")
    mode = r.policy([item["name"] for item in pr["labels"]])
    d.require(mode != "skip", "未选择发布版本")
    version, code = r.bump(old["version"], old["code"], mode)
    previous = d.git("rev-parse", tag + "^{commit}")
    d.require(d.git("merge-base", previous, base) == previous, "发布基线错误")
    history, records = [], []
    for sha in d.git("rev-list", "--first-parent", "--reverse", previous+".."+base).splitlines():
        prior = r.merged_pr(sha)
        d.require(prior, "历史提交缺 PR")
        record = entry(sha, sha+"^1", prior)
        records.append(record)
        history.append((sha, record["impact"], r.notes(prior["body"])))
    current = entry(head, base, pr)
    rows = android_notes.aggregate(history, current["impact"], r.notes(pr["body"]))
    return dict(repo=r.REPO, base=base, head=head, tree=d.git("rev-parse", head+"^{tree}"),
                current=current, previous=tag, previous_sha=previous, history=records,
                mode=mode, version=version, code=code, changes=rows, aggregate=d.digest(rows))


def create():
    env = os.environ
    base = env["GITHUB_SHA"]
    r.guard(base)
    number = int(env["PR_NUMBER"])
    pr = r.api(f"pulls/{number}")
    d.require(env["GITHUB_REPOSITORY"] == r.REPO and pr["number"] == number and
              pr["state"] == "open" and pr["base"]["sha"] == base, "预览来源错误")
    d.git("fetch", "--no-tags", "origin", f"refs/pull/{number}/head")
    d.require(d.git("rev-parse", "FETCH_HEAD") == pr["head"]["sha"], "PR 已变化")
    tag = r.latest()
    data = snapshot(pr, base, tag, r.metadata(tag))
    Path(FILE).write_text(json.dumps(data, ensure_ascii=False, sort_keys=True))
    r.summary(f"PR {number} · {r.android_tag(data['version'])} · {data['aggregate']}")
    r.summary("\n".join("- " + row for row in data["changes"]))


def download(artifact_id):
    return subprocess.check_output(["gh", "api", f"repos/{r.REPO}/actions/artifacts/{artifact_id}/zip"])


def approved():
    binding = os.environ.get("ANDROID_PREVIEW_APPROVAL", "")
    d.require(binding == os.environ.get("PREVIEW_BINDING") and
              re.fullmatch(r"[1-9]\d*:[1-9]\d*:[a-f0-9]{64}", binding), "缺少匹配的受保护审批")
    run_id, artifact_id, digest = binding.split(":")
    run = r.api("actions/runs/" + run_id)
    artifact = r.api("actions/artifacts/" + artifact_id)
    d.require(run["id"] == int(run_id) and run["repository"]["full_name"] == r.REPO
              and run["path"] == ".github/workflows/android-preview.yml"
              and run["head_branch"] == "main" and run["event"] == "workflow_dispatch"
              and run["conclusion"] == "success" and run["run_attempt"] == 1
              and artifact["id"] == int(artifact_id) and artifact["workflow_run"]["id"] == run["id"]
              and artifact["name"] == NAME and not artifact["expired"], "预览来源错误或已过期")
    blob = download(artifact_id)
    d.require(hashlib.sha256(blob).hexdigest() == digest, "预览产物摘要不一致")
    with zipfile.ZipFile(io.BytesIO(blob)) as archive:
        d.require(archive.namelist() == [FILE], "预览产物内容错误")
        data = json.loads(archive.read(FILE))
    d.require(data["base"] == run["head_sha"] and data["repo"] == r.REPO, "预览基线错误")
    return data


def preflight():
    env = os.environ
    sha = env["GITHUB_SHA"]
    d.require(env["GITHUB_REPOSITORY"] == r.REPO and env["DELIVERY_MODE"] == "merge"
              and env["GITHUB_EVENT_NAME"] == "workflow_dispatch"
              and sha not in env.get("DELIVERY_STOPPED", "").split()
              and not env.get("DELIVERY_REPLACEMENT", "").startswith(sha + ":"), "手工发布未获许可")
    r.guard(sha)
    d.require(r.api("branches/main")["protected"], "主干保护未开启")
    runs = r.api(f"actions/workflows/ci.yml/runs?event=push&head_sha={sha}&per_page=1")["workflow_runs"]
    d.require(runs and runs[0]["head_branch"] == "main" and runs[0]["conclusion"] == "success",
              "需要当前主干 CI 通过")
    d.require(d.check_jobs(r.api(f"actions/runs/{runs[0]['id']}/jobs")["jobs"], sha), "主干检查未通过")


def resolve():
    preflight()
    sha = os.environ["GITHUB_SHA"]
    frozen = approved()
    d.require(d.git("show", "-s", "--format=%P", sha).split() == [frozen["base"], frozen["head"]]
              and d.git("rev-parse", sha+"^{tree}") == frozen["tree"], "合并内容偏离预览")
    tag = r.latest()
    old = r.metadata(tag, published_sha=sha)
    data = {k: frozen[k] for k in ("version", "code", "previous", "changes")}
    data.update(sha=sha, text="；".join(data["changes"]), preview=os.environ["PREVIEW_BINDING"])
    if old.get("sha") == sha:
        d.require(all(old[k] == v for k, v in data.items()), "已发布元数据不一致")
        return old, True
    pr = r.merged_pr(sha)
    d.require(pr and frozen == snapshot(pr, frozen["base"], tag, old), "输入变化，请重新预览审批")
    return data, False


if __name__ == "__main__":
    create()
