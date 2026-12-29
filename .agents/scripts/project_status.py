"""Local project progress and evidence for parallel work. Never a delivery gate."""
import argparse
from collections import Counter
from datetime import datetime
import os
from pathlib import Path
import signal
import sys

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parent))
from workspace_git import MAX_TREES, Repository, Unavailable, digest, display_path
from workspace_tasks import MATERIALS, Work, collect, main_tasks, platform_names
import workspace_remote

MAX_REPORT = 512 * 1024


def bounded_report(lines):
    length = 0
    for index, line in enumerate(lines):
        length += len(line.encode("utf-8")) + 1
        if length > MAX_REPORT:
            lines[index:] = ["覆盖受限 · 输出达到上限，后续工作区或关联未完整列出，请缩小改动后重查"]
            break
    return "\n".join(lines)


def summarize(work, baseline_changed, links):
    if work.stale:
        return ("待核实", ["本轮证据失效，请重新查询"])
    todo = []
    if work.conflicts:
        todo.append("处理索引冲突")
    if work.remote.get("blocked"):
        todo.append("核对 PR 合并冲突")
    blocked = bool(todo)
    if work.remote.get("outdated"):
        todo.append("核对与新主干的差异")
    if work.gaps or (work.remote.get("limited") and not work.remote.get("outdated")) or baseline_changed:
        todo.append("复核缺口")
    if any(t.findings for t in work.tasks):
        todo.append("复查报告时点")
    if any(t.active and t.stage in ("DRAFT", "RESEARCH") for t in work.tasks):
        todo.append("审阅提案")
    if work.remote.get("attention"):
        todo.append("核实检查")
    if links:
        todo.append("核对关联 " + "、".join(links[:3]) + (f" 等 {len(links)} 项" if len(links) > 3 else ""))
    if todo:
        return ("阻塞" if blocked else "待核实"), todo
    if work.paths:
        return "有独有改动", ["核对本地改动" if work.local else "核对任务交接"]
    return "无独有改动", ["保留记录"]


def work_lines(w, state, actions, detail, baseline_changed):
    if w.stale:
        return [f"[待核实] {w.label} · " + "，".join(w.gaps)]
    tasks = [t for t in w.tasks if not baseline_changed or any(
        p.startswith(t.folder + "/") for p in w.local)]
    targets = set(platform_names(w.local if baseline_changed else w.paths))
    targets.update(t.target for t in tasks if t.target and t.active)
    platforms = "/".join(sorted(targets)) or "未知"
    if not platform_names(w.local if baseline_changed else w.paths) and targets and any(
            t.active and not t.target for t in tasks):
        platforms += "/其他任务归属未知"
    flags = "".join(" " + flag for flag in w.entry.flags)
    who = (platforms if platforms != "未知" or not tasks else tasks[0].folder.split("/")[-1])
    if len(tasks) > 1:
        who = "对应任务"
    head = w.head[:9] or "未知"
    unique = str(len(w.changes)) if w.fork and not baseline_changed else "未知"
    total = str(len(w.local)) if w.status_id else "未知"
    lines = [f"[{state}] {w.label}{flags} · {platforms} · 头 {head} · 独有 {unique} 路径 · 本地 {total}"]
    if w.counts and not baseline_changed:
        if detail or w.counts[1]:
            lines.append(f"起点 {w.fork[:9]} · 独有提交 {w.counts[1]} · 主干独有 {w.counts[0]}")
        elif w.counts[0]:
            lines.append(f"提交已在缓存主干 · 主干另有 {w.counts[0]} 次提交")
    if w.local:
        counts = Counter(w.local.values())
        staged = sum(n for s, n in counts.items() if s[0] not in ".?U")
        unstaged = sum(n for s, n in counts.items() if s[1] not in ".?U")
        lines.append(f"暂存 {staged} · 未暂存 {unstaged} · 未跟踪 {counts['??'] + counts['D?']} · 未合并 {counts['UU']}")
        if len(w.conflicts) > 5:
            lines.append("未解决路径仅列前 5 项")
        for p in w.conflicts[:5]:
            lines.append("未解决 " + display_path(p))
    for task in tasks:
        lines.append(task.summary())
    if w.remote:
        lines.extend(w.remote["lines"])
    elif "detached" in w.entry.flags:
        lines.append("分离头，PR 归属未知")
    if w.gaps:
        more = f" 等 {len(w.gaps)} 项" if len(w.gaps) > 6 else ""
        lines.append("受限 · " + "，".join(w.gaps[:6]) + more)
    if actions:
        lines.append(f"下一步 · {who} " + "，".join(actions))
    return lines


def match_main(repo, main, works):
    """A declared branch is only a hint. Require the same versions of the actual files."""
    for task in main.tasks:
        paths = {task.folder + "/" + name for name in MATERIALS}
        for w in works:
            if (w.stale or not w.status_id or not w.head or not task.owner or task.owner != w.entry.branch
                    or paths.intersection(w.local)):
                continue
            try:
                if all(repo.tree(main.head).get(p) == repo.tree(w.head).get(p) for p in sorted(paths)):
                    task.matched.append(w.label)
            except Unavailable:
                w.limited("无法对照主干活动记录")


def scan(repo, *, offline=False, compare=True, detail=False):
    start = datetime.now().astimezone()
    registry = repo.registration()
    if not registry or len({e.key for e in registry}) != len(registry):
        raise Unavailable("无法唯一识别工作区")
    gaps = []
    try:
        base, label = repo.base()
    except Unavailable as err:
        base, label = "", str(err)
    if not base:
        gaps.append(label)
    main = main_tasks(repo, base)
    gaps.extend(main.gaps)
    works = [collect(repo, e, base, main) for e in registry[:MAX_TREES]]
    if len(registry) > MAX_TREES:
        gaps.append("工作区上限，未扫描 " + str(len(registry)-MAX_TREES) + " 项")
        for entry in registry[MAX_TREES:]:
            works.append(Work(entry, base, gaps=["仅登记，超过预算"]))
    remote = ""
    remote_note = "离线，未查 PR"
    if not offline:
        try:
            result = workspace_remote.query(repo, works)
            remote = result["main"]
            gaps.extend(result["gaps"])
            remote_note = remote[:9] or "未知"
            if base and remote and base != remote:
                lag = repo.is_ancestor(base, remote)
                remote_note += " 缓存滞后" if lag else " 基线不同"
            for w in works:
                w.remote = result["reports"].get(w.key, {})
        except Unavailable as exc:
            remote_note = "远端受限 " + str(exc)
            gaps.append("在线信息不足，保留本地结果")
    links = []
    if compare:
        from workspace_links import analyze
        links = analyze(repo, works, gaps)
    else:
        gaps.append("依赖未检查")
    for w in works:
        w.verify(repo)
    # Mutable identity is checked again after all slow work, including network access.
    try:
        final = repo.registration()
        final_map = {e.root: e for e in final}
        for w in works:
            if final_map.get(w.entry.root) != w.entry:
                w.invalidate("登记或提交变化")
        initial = {e.root for e in registry}
        for e in final:
            if e.root not in initial:
                works.append(Work(e, base, stale=True, gaps=["新增登记，未覆盖，请重查"]))
        base_changed = repo.base() != (base, label)
    except Unavailable:
        base_changed = True
        for w in works:
            w.invalidate("无法复查登记")
    if base_changed:
        gaps.append("基线变化，主干和依赖比较失效，请重查")
        links = []
        main.tasks.clear()
    stale = {w.key for w in works if w.stale}
    if stale:
        gaps.append("工作区变化，相关判断失效")
        links = [link for link in links if not stale.intersection((link.left, link.right))]
    match_main(repo, main, works)
    seen = {w.remote["number"]: w.remote.get("phase") for w in works
            if not w.stale and "number" in w.remote}
    assessments = {}
    for w in works:
        keys = [l.key for l in links if l.risk and w.key in (l.left, l.right)]
        assessments[w.key] = summarize(w, base_changed, keys)
    states = ("阻塞", "待核实", "有独有改动", "无独有改动")
    works.sort(key=lambda w: (states.index(assessments[w.key][0]), w.label))
    counts = Counter(v[0] for v in assessments.values())
    stamp = digest((base, label, remote_note, gaps, [(t.stamp, t.matched) for t in main.tasks],
                    [(w.key, w.entry, w.fork, w.status_id, sorted(w.materials.items()),
                      [t.stamp for t in w.tasks], w.gaps, w.remote, w.stale) for w in works], links))[:16]
    end = datetime.now().astimezone()
    lines = ["多工作区依赖检查" if detail else "项目进度总览",
             f"{start:%Y-%m-%d %H:%M:%S} 至 {end:%Y-%m-%d %H:%M:%S %z} · 证据版本 {stamp}",
             f"基线 {label} {base[:9]} · GitHub 主干 {remote_note}",
             f"工作区 {len(works)} · " + " · ".join(f"{s} {counts[s]}" for s in states)
             + (f" · 匹配开放 PR {list(seen.values()).count('开放')}" if remote else ""),
             "覆盖本仓登记与可见材料，不含子模块内部。仅供核实，不判定授权。"]
    if gaps:
        lines.append("覆盖受限 · " + "，".join(gaps))
    if compare and links:
        conflicts = sum("文本冲突" in link.summary for link in links)
        refs = sum(" · 引用 " in link.summary for link in links)
        lines.append(f"需复核的线索 · 单文件文本冲突 {conflicts} 项 · 文件引用 {refs} 项 · 详见末尾关联键")
    if main.tasks:
        lines.append("\n主干活动记录 · " + str(len(main.tasks)))
        for t in main.tasks:
            lines.append("  主干 · " + t.summary() +
                         (" · 下一步 由该任务复查报告时点" if t.findings else " · 核对当前阶段"))
    if not main.tasks and all(not w.paths and w.status_id and w.fork for w in works) and not gaps:
        lines.append("无可见任务")
    for w in works:
        group = work_lines(w, *assessments[w.key], detail, base_changed)
        lines.extend(["", group[0], *["  " + text for text in group[1:]]])
    if compare:
        lines.append(f"\n关联 {len(links)} 项 · ↔ 双方对照 · → 消费任务指向提供方")
        lines.extend(link.render(detail) for link in links)
        if not detail:
            lines.append("运行 make parallel-check 按键查看依据，重查请核对证据版本。")
        elif links:
            lines.append("单文件文本检查仅限能力文档。模块或历史引用不能单独证明阻塞或已兼容。")
    return bounded_report(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("view", choices=("status", "parallel"))
    args = parser.parse_args()
    try:
        detail = args.view == "parallel"
        text = scan(Repository("."), detail=detail, offline=os.getenv("OFFLINE") == "1",
                    compare=detail or os.getenv("DEPENDENCIES") != "0")
        print(text, flush=True)
    except (KeyboardInterrupt, BrokenPipeError):
        print("查询中断，未完成", file=sys.stderr)
        return 130
    except (Unavailable, OSError, ValueError) as err:
        print("查询未完成 · " + (str(err) if isinstance(err, Unavailable) else "无法读取仓库"), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    sys.exit(main())
