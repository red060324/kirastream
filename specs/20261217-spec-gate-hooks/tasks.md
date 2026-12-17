# Tasks: Spec-First 无弹窗 Agent 主动提醒 Hook（PreInvocation）

> 实施分支：`chore/spec-gate-hooks`

## 1. Hook 配置与提醒脚本 (Hooks & Skill Integration)

- [x] `[PRE_MERGE]` **T1.1**: 创建 `.agents/hooks.json`，配置 `spec-first-reminder` 的 `PreInvocation` 钩子调用 `.agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh`
- [x] `[PRE_MERGE]` **T1.2**: 实现 `.agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh`（严格遵守 Antigravity `PreInvocation` protojson 契约、支持 `invocationNum == 0` 防抖、活跃 Spec 检测与 Fast Path 会话级静默）
- [x] `[PRE_MERGE]` **T1.3**: 更新 `.agents/skills/kirastream-spec-flow/SKILL.md` 与 `AGENTS.md`，记录无弹窗 `PreInvocation` 提醒机制及触发条件

## 2. 验证与交付 (Verification)

- [x] `[PRE_MERGE]` **T2.1**: 执行 `test-plan.md` 中的全部 5 类 `PreInvocation` 场景模拟测试（AC-1 ~ AC-5）
- [x] `[PRE_MERGE]` **T2.2**: 运行 `make pre-merge` 确认合规扫描与全仓单测全绿
