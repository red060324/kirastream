"""Optional bounded GitHub evidence. No source of merge, deploy or release authority."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
import http.client
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parent))
from workspace_git import SHA, Unavailable, digest, run

REPO = "red060324/kirastream"
GATE = "KiraStream delivery authorization"
PIPELINES = {".github/workflows/ci.yml": "CI", ".github/workflows/ci-ios.yml": "iOS",
             ".github/workflows/ci-windows.yml": "Windows"}
STATES = {"action_required", "cancelled", "completed", "failure", "in_progress", "neutral",
          "pending", "queued", "requested", "skipped", "stale", "startup_failure", "success",
          "timed_out", "waiting"}
MAX_PAGES = 3
MAX_PRS = 12
API = re.compile(r"(?:commits/main|pulls(?:/[1-9]\d{0,18})?|actions/runs|commits/[a-f0-9]{40}/check-runs)"
                 r"(?:\?[a-zA-Z0-9_=&%.-]+)?")


def number(value):
    return value if type(value) is int and 0 < value < 10**19 else None


def oid(value):
    return value if isinstance(value, str) and SHA.fullmatch(value) else ""


def timestamp(value):
    if not isinstance(value, str) or not re.fullmatch(
            r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)", value):
        return None
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None


def get_client(token):
    def get(path):
        if not API.fullmatch(path):
            raise Unavailable("远端标识异常")
        conn = http.client.HTTPSConnection("api.github.com", timeout=6)
        try:
            conn.request("GET", f"/repos/{REPO}/" + path, headers={
                "User-Agent": "KiraStream-workspace-status", "Accept": "application/vnd.github+json",
                "Authorization": "Bearer " + token})
            with conn.getresponse() as response:
                if response.status in (403, 429):
                    raise Unavailable("权限不足或限流")
                if response.status != 200:
                    raise Unavailable("远端不可用或拒绝重定向")
                data = response.read(8 * 1024 * 1024 + 1)
                if len(data) > 8 * 1024 * 1024:
                    raise Unavailable("远端响应超限")
                return json.loads(data)
        except (OSError, ValueError, RecursionError, http.client.HTTPException):
            raise Unavailable("远端连接或响应异常") from None
        finally:
            conn.close()
    return get


def pages(get, path, field=None):
    items = []
    join = "&" if "?" in path else "?"
    total = None
    for n in range(1, MAX_PAGES + 1):
        reply = get(f"{path}{join}per_page=100&page={n}")
        if field:
            total = reply.get("total_count")
            reply = reply[field]
        if not isinstance(reply, list) or not all(isinstance(v, dict) for v in reply):
            raise Unavailable("远端清单格式异常")
        items.extend(reply)
        if len(reply) < 100:
            if total is None or total <= len(items):
                return items
            break
    raise Unavailable("分页未完整覆盖")


def identifier(pr):
    head, base = pr["head"], pr["base"]
    if (number(pr["number"]) and base["ref"] == "main" and
            (base.get("repo") or {}).get("full_name") == REPO and
            (head.get("repo") or {}).get("full_name") == REPO and
            isinstance(head["ref"], str) and head["ref"] and oid(head["sha"]) and oid(base["sha"])):
        return digest(head["ref"]), head["sha"], pr["number"]


def state(record):
    status, result = record.get("status"), record.get("conclusion")
    underway = {"in_progress", "pending", "queued", "requested", "waiting"}
    if status in underway:
        return status
    if status == "completed" and result in STATES - underway - {"completed"}:
        return result
    return "未知"


def workflows(data, pr, labels):
    head, base = pr["head"], pr["base"]
    opened = timestamp(pr.get("created_at"))
    prefix = f"PR {pr['number']} {head['sha']} {base['sha']}"
    found = {}
    for item in data:
        kind = PIPELINES.get(item.get("path"))
        if not kind or not number(item.get("id")):
            continue
        refs = item.get("pull_requests", [])
        linked = (len(refs) == 1 and number(refs[0].get("number")) == pr["number"]
                  and refs[0]["head"]["sha"] == head["sha"] and refs[0]["base"]["sha"] == base["sha"])
        title = item.get("display_title", "")
        title_ok = (kind == "Windows" or (kind == "iOS" and title == prefix) or
                    (kind == "CI" and title.startswith(prefix + " ") and
                     len(labels) == 1 and labels[0] in ("release:skip", "release:major", "release:minor",
                                                      "release:patch") and
                     tuple(s for s in title[len(prefix)+1:].split(",") if s.startswith("release:")) == labels))
        created = timestamp(item.get("created_at"))
        valid = bool(linked and title_ok and item.get("event") == "pull_request" and
                     item.get("head_sha") == head["sha"] and item.get("head_branch") == head["ref"]
                     and (item.get("head_repository") or {}).get("full_name") == REPO
                     and number(item.get("run_attempt")) and created and opened and created >= opened)
        record = (item["id"], number(item.get("run_attempt")) or 0, state(item), valid)
        if kind not in found or record[:2] > found[kind][:2]:
            found[kind] = record
        elif record[:2] == found[kind][:2]:
            found[kind] = (*record[:3], False)
    return found


def checks(data, head):
    observed = []
    for row in data:
        if row.get("name") == GATE and row.get("head_sha") == head and number(row.get("id")):
            observed.append((row["id"], number((row.get("app") or {}).get("id")), state(row)))
    return sorted(observed, key=lambda v: v[0], reverse=True)


def attempt(call):
    try:
        return call(), ""
    except Unavailable as exc:
        return None, str(exc)
    except (IndexError, KeyError, AttributeError, TypeError, ValueError, OSError, RecursionError):
        return None, "响应不完整"


def sample(get, identity):
    branch, sha, n = identity
    pr = get("pulls/" + str(n))
    if identifier(pr) != identity:
        raise Unavailable("PR 身份变化")
    labels = tuple(item["name"] for item in pr["labels"] if item["name"].startswith("release:"))
    opened = timestamp(pr.get("created_at"))
    merged_at = timestamp(pr.get("merged_at"))
    if (not isinstance(pr.get("merged"), bool) or not isinstance(pr.get("draft"), bool)
            or (pr.get("mergeable") is not None and not isinstance(pr["mergeable"], bool))
            or not opened or (pr["merged"] and
                                 (pr["state"] != "closed" or not merged_at or merged_at < opened))
            or (not pr["merged"] and pr.get("merged_at") is not None)):
        raise Unavailable("PR 状态字段不完整")
    meta = (pr["state"], pr["merged"], pr.get("mergeable"), pr["base"]["sha"],
            labels, pr["created_at"], pr.get("draft"), pr.get("merged_at"))
    if pr["state"] == "closed":
        return meta, ({}, ""), ([], "")
    if pr["state"] != "open":
        raise Unavailable("PR 状态未知")
    runs = attempt(lambda: workflows(pages(get, f"actions/runs?event=pull_request&head_sha={sha}",
                                          "workflow_runs"), pr, labels))
    gate = attempt(lambda: checks(pages(get, f"commits/{sha}/check-runs?check_name="
                                       "KiraStream%20delivery%20authorization", "check_runs"), sha))
    return meta, runs, gate


def compare(identity, first, last, main):
    _, head, n = identity
    before, error = first
    after, error2 = last
    title = f"#{n} {head[:9]}"
    if error or error2 or before[0] != after[0]:
        return {"lines": [title + " · 待核实 " + (error or error2 or "PR 状态变化，请重查")],
                "limited": True}
    meta, (runs, problem), (gate, issue) = after
    phase, merged, mergeable, base = meta[:4]
    result = {"number": n, "stamp": digest((identity, before, after)), "lines": []}
    lines = result["lines"]
    if phase == "closed":
        result["phase"] = "已合入" if merged else "已关闭"
        lines.append(title + " · " + result["phase"])
        return result
    current = main == base
    result["phase"] = "开放"
    note = "草稿" if meta[6] else "开放"
    if not current:
        note += " · 旧基线" if main else " · 主干待核实"
        result["outdated"] = bool(main)
        note += "，合并状态待核实"
        result["limited"] = True
    elif mergeable is False:
        note += " · 已确认阻塞（PR 不可合并）"
        result["blocked"] = True
    elif mergeable is None:
        note += " · 合并状态待核实"
        result["limited"] = True
    lines.append(f"{title} {note} · base {base[:9]}")
    old, old_error = before[1]
    if problem or old_error or not runs or "CI" not in runs:
        lines.append("技术检查待核实 · " + (problem or old_error or "未见对应主 CI"))
        result["limited"] = True
    for kind in sorted((runs or {}).keys() | (old or {}).keys()):
        if old_error or problem or (old or {}).get(kind) != (runs or {}).get(kind):
            lines.append(f"{kind} 记录变化，待重查")
            result["limited"] = True
            continue
        run_id, attempt_no, observed, valid = runs[kind]
        fresh = valid and current and observed != "未知"
        result["limited"] = result.get("limited", False) or not fresh
        lines.append(f"{kind} {'当前' if fresh else '仅观察'} {observed} · {run_id} 第 {attempt_no} 次")
        if fresh and observed != "success":
            result["attention"] = True
    old_gate, old_issue = before[2]
    if issue or old_issue or gate != old_gate or not gate:
        lines.append("交付检查待核实 · " + (issue or old_issue or ("记录变化" if gate != old_gate else "未见记录")))
        result["limited"] = True
    else:
        for check_id, source, value in gate[:3]:
            lines.append(f"交付检查 {value} · {check_id} 来源 {source or '未知'}（仅供参考）")
        if len(gate) > 1:
            lines.append(f"同名交付记录 {len(gate)} 项，来源待核实")
        if len(gate) != 1 or gate[0][2] != "success" or not gate[0][1]:
            result["attention"] = True
    return result


def inspect(get, targets):
    """Match locally, then only query numbers and object IDs supplied by the remote."""
    main = oid(get("commits/main")["sha"])
    if not main:
        raise Unavailable("主干响应无效")
    listing = pages(get, "pulls?state=all&base=main&sort=updated&direction=desc")
    by_branch = {}
    for item in listing:
        ident = identifier(item)
        if ident:
            by_branch.setdefault(ident[0], set()).add(ident)
    selected, reports, gaps = {}, {}, []
    for key, (branch, sha) in targets.items():
        candidates = by_branch.get(branch, set())
        exact = [c for c in candidates if c[1] == sha]
        if len(exact) != 1:
            reason = ("PR 归属不唯一" if exact else
                      "同分支远端头不同" if candidates else "未匹配同仓 PR")
            reports[key] = {"lines": [reason], "limited": bool(candidates)}
        elif len(selected) >= MAX_PRS:
            gaps.append("远端候选超限")
            reports[key] = {"lines": ["未覆盖此 PR"], "limited": True}
        else:
            selected[key] = exact[0]

    def snapshot(pool):
        futures = {ident: pool.submit(attempt, lambda obj=ident: sample(get, obj))
                   for ident in sorted(set(selected.values()))}
        return {k: f.result() for k, f in futures.items()}

    with ThreadPoolExecutor(max_workers=4) as pool:
        before = snapshot(pool)
        after = snapshot(pool)
    latest = oid(get("commits/main")["sha"])
    if main != latest:
        gaps.append("远端主干变化，请重查")
        main = ""
    for key, identity in selected.items():
        reports[key] = compare(identity, before[identity], after[identity], main)
    return {"main": main, "gaps": sorted(set(gaps)), "reports": reports}


def worker():
    token = os.getenv("GH_TOKEN") or os.getenv("GITHUB_TOKEN")
    if not token:
        gh = shutil.which("gh")
        if not gh or not os.path.isabs(gh):
            raise Unavailable("未配置 GitHub 读取工具")
        try:
            token = subprocess.check_output([gh, "auth", "token", "--hostname", "github.com"],
                                            timeout=4, stderr=subprocess.DEVNULL).decode().strip()
        except (subprocess.SubprocessError, OSError, UnicodeError):
            raise Unavailable("GitHub 未登录") from None
    if not token or not token.isascii() or re.search(r"[^A-Za-z0-9_.-]", token):
        raise Unavailable("GitHub 登录信息不可用")
    return inspect(get_client(token), json.load(sys.stdin))


def query(repo, works):
    if not repo.origin():
        raise Unavailable("未识别正式 origin，保持离线")
    targets = {w.key: [digest(w.entry.branch), w.head] for w in works
               if w.entry.branch and w.entry.branch != "main" and w.head and w.status_id}
    env = {k: v for k, v in os.environ.items() if k in
           ("HOME", "PATH", "GH_TOKEN", "GITHUB_TOKEN", "GH_CONFIG_DIR", "XDG_CONFIG_HOME")}
    env.update(GH_PROMPT_DISABLED="1", GH_HOST="github.com")
    # An isolated process also bounds DNS lookups and late responses. No token in argv.
    code, data = run([sys.executable, "-IB", str(Path(__file__).resolve())], "/", env,
                     min(repo.until - 10, time.monotonic() + 32), limit=256 * 1024,
                     data=json.dumps(targets).encode("ascii"))
    if code:
        raise Unavailable("远端读取失败")
    try:
        response = json.loads(data)
    except ValueError:
        raise Unavailable("远端数据不可用") from None
    if "error" in response:
        raise Unavailable(response["error"])
    return response


if __name__ == "__main__":
    value, problem = attempt(worker)
    print(json.dumps(value if value is not None else {"error": problem}, ensure_ascii=True))
