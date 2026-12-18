# Test Plan: Spec-First 无弹窗 Agent 主动提醒 Hook（PreInvocation）

## 1. Hook 脚本单元测试（本地模拟 Antigravity `PreInvocation` stdin/stdout）

通过向 `.agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh` 传入模拟 `PreInvocation` JSON payload，验证 stdout 严格符合 `PreInvocationHookResult` schema：

1. **AC-1（无 Spec 且 `invocationNum == 0`）**：在临时干净 Git 仓库（`main` 分支无 `specs/*/spec.md` 变更）运行 → 输出含 `injectSteps[0].systemMessage.systemMessage` 且 `terminationBehavior == ""`。
2. **AC-2（同轮防抖 `invocationNum == 1`）**：同一仓库传入 `invocationNum: 1` → 输出 `{}`。
3. **AC-3（已有已批准 Spec）**：在临时仓库新增 `specs/20261217-demo/spec.md`（`Status: APPROVED`）后传入 `invocationNum: 0` → 输出 `{}`。
4. **AC-4（用户显式 Fast Path 跳过）**：传入 `lastUserInput: "这次直接改，走 fast path"` → 输出 `{}`；同会话同分支下一轮传入普通需求 → 仍输出 `{}`（已静默）。
5. **AC-5（异常输入容错）**：传入空字符串 / 非法 JSON → 退出码为 `0`，输出合法 `{}`。
6. **AC-6（DRAFT 未审批提醒）**：在临时仓库新增 `specs/20261217-demo/spec.md`（`Status: DRAFT`）后传入 `invocationNum: 0` → 输出含 `DRAFT` 与等待用户确认提示的 `injectSteps`。

## 2. 全仓回归门禁

- 执行 `make pre-merge`（`compliance-scan` + `vet-go` + `test-go` + `typecheck` + `test-ts`）全部通过。

## 3. 预期跳过项说明 (Expected Skips)

- 无预期跳过项。
