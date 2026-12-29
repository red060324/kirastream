"""Pure delivery policy plus offline Git authorization. Never run code from a candidate."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

import android_notes
import ota
import release

JOBS = ("Validate release policy and workflow tools", "PRE_MERGE Gate (Compliance + Go + TypeScript)",
        "Android Native Gate (JVM Unit Tests + Debug/Release APK)")
IOS_JOB = "iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)"
WINDOWS_JOB = "Windows x64 Gate (Tests + WebView2 Helper + Smoke Check + MSI Upgrade)"
MACOS_JOB = "macOS arm64 Gate (Tests + Swift/JNI Bridge + Unsigned DMG)"
PREFIX = "Kira-Delivery: "
ECS = ("deploy/docker-compose.ecs.yml", ".github/workflows/deploy-backend.yml")
START, END = "<!-- delivery:v1 -->", "<!-- /delivery -->"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def is_task(branch):
    return bool(re.fullmatch(r"(feat|fix|docs|refactor|chore)/[A-Za-z0-9_./-]+", branch)
                and ".." not in branch and all(x and not x.startswith(".") and
                not x.endswith((".lock", ".")) for x in branch.split("/")))


def needs_ecs(paths):
    return any(p in ECS or p.startswith("services/api/") for p in paths)


def check_named_jobs(jobs, sha, expected_names):
    expected = tuple(expected_names)
    required = [j for j in jobs if j.get("name") in expected]
    return (sorted(j["name"] for j in required) == sorted(expected)
            and all(j.get("head_sha") == sha and j.get("status") == "completed"
                    and j.get("conclusion") == "success" for j in required))


def check_jobs(jobs, sha):
    return check_named_jobs(jobs, sha, JOBS)


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL).decode().rstrip("\n")


def paths(base, head):
    return [p for p in git("diff", "--no-ext-diff", "--no-renames", "--name-only", "-z",
                           base, head).split("\0") if p]


def encode(data):
    raw = json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return base64.urlsafe_b64encode(raw.encode()).decode()


def digest(value):
    return hashlib.sha256(encode(value).encode()).hexdigest()


def verify(head, signers):
    require(bool(signers.strip()), "缺少受信签署者")
    with tempfile.TemporaryDirectory() as folder:
        f = Path(folder, "allowed")
        f.write_text(signers.strip() + "\n")
        git("-c", "gpg.format=ssh", "-c", "gpg.ssh.allowedSignersFile=" + str(f),
            "verify-commit", head)


def intent(head, branch, base, repo, signers):
    lines = [s[len(PREFIX):] for s in git("show", "-s", "--format=%B", head).splitlines()
             if s.startswith(PREFIX)]
    if not lines:
        return None
    require(len(lines) == 1 and len(lines[0]) < 32768, "重复或过长的授权")
    verify(head, signers)
    data = json.loads(base64.urlsafe_b64decode(lines[0]))
    require(encode(data) == lines[0], "非规范授权")
    expected = "repo branch base target task approval deploy control policy previous version code notes evidence aggregate"
    require(set(data) == set(expected.split()), "授权字段错误")
    require(is_task(branch) and [repo, branch, base, "main"] ==
            [data[k] for k in ("repo","branch","base","target")], "授权不属于当前基线或仓库")
    require(git("merge-base", base, head) == base, "落后于主干")
    changed = paths(base, head)
    require(changed and type(data["deploy"]) is bool and data["deploy"] == needs_ecs(changed),
            "部署授权与实际路径不符")
    sensitive = any(p.startswith((".github/", ".agents/", "deploy/")) or p == "Makefile" for p in changed)
    require(type(data["control"]) is bool and (not sensitive or data["control"]), "未授权修改交付设施")
    validate(data)
    return data


def validate(data):
    require(re.fullmatch(r"[a-z0-9-]{1,96}", data["task"]) and
            re.fullmatch("[0-9a-f]{64}", data["approval"]), "缺批准依据")
    require(isinstance(data["notes"], list) and isinstance(data["evidence"], str), "说明格式错误")
    for line in [data["evidence"], *data["notes"]]:
        ota.validate(line)
        require(not any(c in line for c in "@<>"), "公开说明含非法字符")
    mode = release.policy(["release:" + data["policy"]])
    if mode == "skip":
        require(all(data[k] is None for k in ("version","code","previous","aggregate")), "跳过发布不能绑定版本")
    else:
        require(data["notes"] and type(data["code"]) is int and
                re.fullmatch("[0-9a-f]{64}", data["aggregate"]), "发布材料不全")
        ota.version(data["version"])


def merged_notes(previous_sha, base, head, current, repo, signers):
    require(git("merge-base", previous_sha, base) == previous_sha, "发布基线错误")
    history = []
    for commit in git("rev-list","--first-parent","--reverse",previous_sha+".."+base).splitlines():
        if commit == os.getenv("DELIVERY_BOOTSTRAP") or commit in os.getenv("DELIVERY_STOPPED","").split():
            continue
        prior = merged_intent(commit, repo, signers)
        require(prior["policy"] == "skip", "前序发布未结束")
        history.append((commit, android_notes.impact(paths(prior["base"], commit)), prior["notes"]))
    return android_notes.aggregate(history, android_notes.impact(paths(base, head)), current)


def merged_intent(sha, repo, signers):
    parents = git("show","-s","--format=%P",sha).split()
    require(len(parents) == 2, "需要标准 PR 合并提交")
    base, head = parents
    require(git("rev-parse",sha+"^{tree}") == git("rev-parse",head+"^{tree}"), "合并内容偏离签名")
    body = git("show","-s","--format=%B",head)
    raw = next((s[len(PREFIX):] for s in body.splitlines() if s.startswith(PREFIX)), None)
    require(raw, "合并提交缺少授权")
    branch = json.loads(base64.urlsafe_b64decode(raw))["branch"]
    return intent(head, branch, base, repo, signers)


def preview(data, repo, signers, head):
    if data["policy"] == "skip":
        return []
    tag = release.latest()
    old = release.metadata(tag)
    require(data["previous"] == tag and release.bump(old["version"], old["code"], data["policy"])
            == (data["version"], data["code"]), "版本预览已变化")
    rows = merged_notes(git("rev-parse",tag+"^{commit}"), data["base"], head, data["notes"], repo, signers)
    require(digest(rows) == data["aggregate"], "说明摘要不一致")
    return rows


def authorize():
    parser = argparse.ArgumentParser(description="Create a signed delivery commit, without pushing.")
    for field in ("repo","task","approval","evidence","key","base"):
        parser.add_argument("--"+field, required=True)
    for field in ("merge","deploy","control"):
        parser.add_argument("--"+field, action="store_true")
    parser.add_argument("--policy", choices=["skip","patch","minor","major"], default="skip")
    parser.add_argument("--version")
    parser.add_argument("--code",type=int)
    parser.add_argument("--note",action="append")
    a = parser.parse_args()
    branch = git("branch","--show-current")
    require(a.merge and is_task(branch) and not git("status","--porcelain"),"需干净任务分支及明确合并许可")
    require(a.base == git("rev-parse","origin/main") == git("merge-base","HEAD","origin/main"),"刷新主干后重新核准")
    changed = paths(a.base,"HEAD")
    require(changed and needs_ecs(changed) == a.deploy, "核对部署许可")
    notes = a.note or []
    require(a.control or not any(p.startswith((".github/", ".agents/", "deploy/")) or p=="Makefile"
                                 for p in changed), "未授权修改交付设施")
    data = dict(repo=a.repo,branch=branch,base=a.base,target="main",task=a.task,approval=a.approval,
                evidence=a.evidence,control=a.control,deploy=a.deploy,policy=a.policy,notes=notes,
                version=a.version,code=a.code,previous=None,aggregate=None)
    if a.policy != "skip":
        require(a.repo == release.REPO, "发布仓库不匹配")
        data["previous"] = release.latest()
        data["aggregate"] = digest(merged_notes(git("rev-parse",data["previous"]+"^{commit}"),a.base,
                                               "HEAD",notes,a.repo,os.environ["DELIVERY_SIGNERS"]))
        rows = preview(data,a.repo,os.environ["DELIVERY_SIGNERS"],"HEAD")
        print("；".join(rows), data["aggregate"])
    validate(data)
    require(Path(a.key).expanduser().is_absolute(),"签名密钥必须使用绝对路径")
    git("-c","gpg.format=ssh","-c","user.signingkey="+str(Path(a.key).expanduser()),"commit","--allow-empty","-S",
        "-m","chore(delivery): authorize "+a.task,"-m",PREFIX+encode(data))
    print("已绑定",git("rev-parse","HEAD"),a.policy,a.version or "")


if __name__ == "__main__":
    authorize()
