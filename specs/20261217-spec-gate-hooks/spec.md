# Spec: Spec-First 无弹窗 Agent 主动提醒 Hook（PreInvocation）

- **Spec ID**: `20261217-spec-gate-hooks`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

- 解决 `AGENTS.md` 与 `kirastream-spec-flow` 仅靠静态文档软约束导致在 `v1.2.1` ~ `v1.5.6` 连续跳过「先写 Spec 再写生产代码」的问题。
- 通过 Antigravity 工作区生命周期钩子（`.agents/hooks.json` + `.agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh`），在**不弹打扰性确认弹窗**的前提下，让 Agent 在每轮对话入口自动检测当前分支是否已有活跃 Spec，并在未建 Spec 时于对话中主动提醒用户先按 `kirastream-spec-flow` 写 Spec。

## 2. 非目标 (Non-Goals)

- **不添加 GitHub Actions CI `spec-gate` 门禁**（用户明确确认本次不做）。
- **不使用弹窗拦截（`PreToolUse` `ask`）或硬拒绝（`deny`）**，避免打断正常问答与紧急小修体验。
- 不修改业务端（Go / Android / Desktop / Admin）任何运行时代码或接口契约。
- 不为历史已合入版本（`v1.2.1` ~ `v1.5.6`）补写旧 Spec。

## 3. 澄清记录与假设 (Clarifications & Assumptions)

- 用户于 2026-12-17 明确确认：
  1. 不要弹窗，改为由 **Agent 主动提醒**；
  2. 不需要增加 GitHub Actions CI `spec-gate`。
- **活跃 Spec 与审批状态判定规则**：
  - 仅在 `invocationNum == 0`（每轮用户发言首次调用模型前）执行检测；后续同轮工具回调（`invocationNum > 0`）直接返回 `{}`，零重复注入。
  - 检索当前工作区（已暂存 / 未暂存 / 未跟踪）与当前分支相对 `main`（`git diff --name-only main...HEAD`）中新增/修改的 `specs/*/spec.md`，并解析其头部 `Status` 字段：
    - **无活跃 `spec.md`** → 注入「尚未起草 Spec」提醒；
    - **存在活跃 `spec.md` 且 `Status` 为 `DRAFT`（或未标明已批准）** → 注入「当前 Spec 仍为 `DRAFT`，尚未经用户批准，禁止修改生产代码，请先等待用户确认并将状态更新为 `APPROVED`」提醒；
    - **存在活跃 `spec.md` 且 `Status` 为 `APPROVED` 或 `IMPLEMENTED`** → 彻底静默返回 `{}`。
  - 若 `lastUserInput` 显式包含跳过意图（如 `fast path`、`跳过 spec`、`跳过spec`、`不用写 spec`、`不用写spec`、`直接改`），在 `artifactDirectoryPath/scratch/.kirastream_spec_reminder.json` 中记录当前 `conversationId` + 分支的豁免状态并返回 `{}`，本会话该分支后续不再重复提醒。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（首轮无 Spec 注入提醒）**：当 `invocationNum == 0` 且当前分支/工作区无新增或修改的 `specs/*/spec.md` 时，`check_spec_reminder.sh` 输出合法 protojson，包含非空的 `injectSteps[0].systemMessage.systemMessage` 且 `terminationBehavior` 为 `""`。
- **AC-2（同轮防抖）**：当 `invocationNum > 0` 时，脚本立即输出 `{}` 且不注入重复提醒。
- **AC-3（已有已批准 Spec 自动静默）**：当当前分支相对 `main` 或工作区存在新增/修改的 `specs/*/spec.md` 且 `Status` 为 `APPROVED` 或 `IMPLEMENTED` 时，脚本输出 `{}`（并清理该分支旧的跳过缓存）。
- **AC-4（用户显式 Fast Path 静默）**：当 `lastUserInput` 包含“跳过 spec / fast path / 直接改”等明确指令时，脚本记录会话+分支豁免状态并输出 `{}`，同会话同分支下一轮同样输出 `{}`。
- **AC-5（异常输入容错）**：当 `stdin` 为空、非法 JSON 或 `git` 不可用时，脚本退出码为 `0` 且输出合法 `{}`，不崩溃、不破坏主流程。
- **AC-6（DRAFT 未审批提醒）**：当当前分支/工作区存在新增/修改的 `specs/*/spec.md` 但 `Status` 仍为 `DRAFT` 时，脚本输出含 `DRAFT` 未审批警告的 `injectSteps`，提醒 Agent 先等待用户批准再改生产代码。
