#!/usr/bin/env python3
"""Antigravity PreInvocation hook for KiraStream Spec-First workflow.

Reminds the agent (without popping up any permission modal) to:
1. Draft a Spec under specs/YYYYMMDD-<feature>/spec.md before editing production code.
2. Wait for explicit human approval (Status: APPROVED) when an active Spec is still DRAFT.
"""

import json
import os
import re
import subprocess
import sys
from pathlib import Path

SKIP_PATTERN = re.compile(
    r"(fast[\s_-]*path|跳过\s*spec|不用写\s*spec|不写\s*spec|直接改|skip[\s_-]*spec)",
    re.IGNORECASE,
)
STATUS_PATTERN = re.compile(
    r"^\s*[-*]\s*\*\*Status\*\*\s*:\s*`?([A-Za-z_]+)`?",
    re.IGNORECASE | re.MULTILINE,
)


def emit(payload: dict) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False))
    sys.stdout.write("\n")
    sys.exit(0)


def run_git(repo_dir: str, args: list[str]) -> str:
    try:
        res = subprocess.run(
            ["git", "-C", repo_dir, *args],
            capture_output=True,
            text=True,
            timeout=2,
            check=False,
        )
        if res.returncode != 0:
            return ""
        return res.stdout
    except Exception:
        return ""


def is_spec_file(rel_path: str) -> bool:
    p = rel_path.strip().replace("\\", "/")
    return p.startswith("specs/") and p.endswith("/spec.md")


def find_active_spec_files(repo_dir: str) -> list[str]:
    found: list[str] = []
    seen: set[str] = set()

    # 1. Working tree (staged, unstaged, untracked)
    status_out = run_git(repo_dir, ["status", "--porcelain", "--untracked-files=all", "--", "specs"])
    for line in status_out.splitlines():
        if len(line) < 4:
            continue
        code = line[:2]
        if "D" in code:
            continue
        path_part = line[3:].strip()
        if " -> " in path_part:
            path_part = path_part.split(" -> ", 1)[1].strip()
        path_part = path_part.strip('"')
        if is_spec_file(path_part) and path_part not in seen:
            seen.add(path_part)
            found.append(path_part)

    # 2. Branch diff relative to main (when working on a feature branch)
    branch = run_git(repo_dir, ["rev-parse", "--abbrev-ref", "HEAD"]).strip()
    if branch and branch != "main" and branch != "HEAD":
        diff_out = run_git(repo_dir, ["diff", "--name-only", "--diff-filter=AM", "main...HEAD", "--", "specs"])
        for line in diff_out.splitlines():
            p = line.strip()
            if is_spec_file(p) and p not in seen:
                seen.add(p)
                found.append(p)

    return found


def read_spec_status(repo_dir: str, rel_path: str) -> str:
    try:
        full_path = Path(repo_dir) / rel_path
        if not full_path.is_file():
            return "UNKNOWN"
        head_text = full_path.read_text(encoding="utf-8", errors="ignore")[:1024]
        match = STATUS_PATTERN.search(head_text)
        if match:
            return match.group(1).strip().upper()
    except Exception:
        pass
    return "UNKNOWN"


def load_state(state_path: Path) -> dict:
    try:
        if state_path.exists():
            data = json.loads(state_path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return data
    except Exception:
        pass
    return {}


def save_state(state_path: Path, data: dict) -> None:
    try:
        state_path.parent.mkdir(parents=True, exist_ok=True)
        state_path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception:
        pass


def main() -> None:
    raw = sys.stdin.read().strip()
    if not raw:
        emit({})

    try:
        event = json.loads(raw)
    except Exception:
        emit({})

    if not isinstance(event, dict):
        emit({})

    # Only evaluate once per user turn (invocationNum == 0) to avoid repeated injections.
    invocation_num = event.get("invocationNum", 0)
    if invocation_num != 0:
        emit({})

    # Resolve repository root from cwd or workspacePaths.
    repo_dir = str(event.get("cwd") or "").strip()
    if not repo_dir:
        ws = event.get("workspacePaths")
        if isinstance(ws, list) and ws:
            repo_dir = str(ws[0]).strip()
    if not repo_dir or not os.path.isdir(repo_dir):
        emit({})

    git_root = run_git(repo_dir, ["rev-parse", "--show-toplevel"]).strip()
    if not git_root:
        emit({})

    branch = run_git(git_root, ["rev-parse", "--abbrev-ref", "HEAD"]).strip() or "unknown"
    conv_id = str(event.get("conversationId") or "default").strip()
    artifact_dir = str(event.get("artifactDirectoryPath") or "").strip()
    state_key = f"{conv_id}::{branch}"
    state_path = Path(artifact_dir) / "scratch" / ".kirastream_spec_reminder.json" if artifact_dir else None

    active_specs = find_active_spec_files(git_root)
    if active_specs:
        statuses = [(p, read_spec_status(git_root, p)) for p in active_specs]
        # Any approved/implemented spec on this branch satisfies the Spec-First gate.
        if any(st in ("APPROVED", "IMPLEMENTED") for _, st in statuses):
            if state_path is not None:
                state = load_state(state_path)
                if state_key in state:
                    state.pop(state_key, None)
                    save_state(state_path, state)
            emit({})

        # Active spec exists but is still DRAFT / unapproved -> remind agent to wait for human approval.
        draft_paths = ", ".join(f"`{p}` ({st})" for p, st in statuses)
        reminder = (
            f"[KiraStream Spec 审批提醒] 当前分支（{branch}）的活跃 Spec（{draft_paths}）仍处于未批准状态（`DRAFT`）。"
            "若本轮用户尚未明确批准该 Spec，请先向用户确认（不要直接修改生产代码）；"
            "若本轮用户已明确同意执行，请先将 Spec 状态更新为 `APPROVED` 后再按任务清单开始编码。"
        )
        emit({
            "injectSteps": [
                {
                    "systemMessage": {
                        "systemMessage": reminder,
                    }
                }
            ],
            "terminationBehavior": "",
        })

    # Respect explicit Fast Path / skip-spec user intent for this conversation + branch.
    last_input = str(event.get("lastUserInput") or "")
    if state_path is not None:
        state = load_state(state_path)
        if SKIP_PATTERN.search(last_input):
            state[state_key] = "fast_path"
            save_state(state_path, state)
            emit({})
        if state.get(state_key) == "fast_path":
            emit({})
    elif SKIP_PATTERN.search(last_input):
        emit({})

    reminder = (
        f"[KiraStream Spec-First 提醒] 当前分支（{branch}）尚未检测到活跃的 `specs/YYYYMMDD-*/spec.md`。"
        "如果本轮用户请求涉及功能开发、行为变更或架构调整，请先读取 `.agents/skills/kirastream-spec-flow/SKILL.md`，"
        "并在对话中主动提醒用户：按规范应先起草 Spec 经确认后再修改生产代码（或在用户明确选择 Fast Path 后再直接改）。"
        "如果本轮只是纯问答、代码阅读或文档/测试调整，则正常回复即可，无需额外打扰。"
    )

    emit({
        "injectSteps": [
            {
                "systemMessage": {
                    "systemMessage": reminder,
                }
            }
        ],
        "terminationBehavior": "",
    })


if __name__ == "__main__":
    main()
