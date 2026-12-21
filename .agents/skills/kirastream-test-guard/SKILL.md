---
name: kirastream-test-guard
description: >-
  Use when checking implementation, regressions and PRE_MERGE
  evidence for KiraStream. Use in quick mode after incremental commits to
  add and run narrow Go/Vitest tests, or in full mode before milestone delivery
  to audit git diffs for concurrency/boundary defects and run make pre-merge.
---

# KiraStream Test & Verification Guard (`kirastream-test-guard`)

100% open-source verification workflow powered by `go test -race`, `Vitest`, `TypeScript`, and [compliance_scan.sh](./scripts/compliance_scan.sh).

## 1. Execution Modes

| Mode | When to Use | Actions |
| :--- | :--- | :--- |
| **`quick`** | During implementation after completing a task or module | 1. Add/update unit tests for the touched Go package or TS module.<br>2. Run narrowest target (`go test -race ./internal/<pkg>/...` or workspace test) + `make test-quick`. |
| **`full`** | Before completing a Lite/Full Spec or milestone handoff | 1. Inspect `git diff` across 4 defect lenses: **concurrency/goroutine leaks**, **nil/empty boundary & error normalization**, **resource cleanup (stream/WebGL/Worker)**, and **optimistic-lock/version races**.<br>2. Add missing boundary tests.<br>3. Run `make pre-merge` and record output in `report.md` or the Lite results appendix. |

## 2. Testing Rules

1. **Behavior Over Mocks**: Test observable domain behavior, HTTP/WS handler contracts, Range header byte slicing, and danmaku track layout math. Do not write tautological mock assertions.
2. **No Silent Zero-Test Pass**: If `go test` outputs `[no test files]` on a changed core package (`service`, `pkg`, `proxy`, `player`), add real unit tests before claiming coverage.
3. **Compliance Gate**: Always run [compliance_scan.sh](./scripts/compliance_scan.sh) (included in `make pre-merge`) to block leftover `//nolint`, `@ts-ignore`, insecure Electron flags, or temporary test fixtures in production files.

## 3. Release verification

推送交付需运行 make test-delivery 及 actionlint。逐条记录隔离仓真实事件、签名、主干保护、断线、部署和站内通知。模拟 API 只证明分支逻辑。交付未启用、外部授权缺失或验收未完成时不得标记为已上线。

Run `make test-agent-check test-lifecycle` and lint changed Actions workflows with actionlint. Verify the unified `make task-start BRANCH=<任务分支>` cleanup entry in disposable repos with controlled PR responses while keeping manual `make branch-check` / `make branch-clean` intact.
For Android version changes verify both Gradle builds and test that an unexpected signing certificate fails.
Check skip, conflicting policies, stale main, failed OTA rollback and same-commit retries.
The public release check verifies the APK, version, SHA-256, production endpoint and OTA.
Never create a public release as a test. Distinguish local simulation from live verification in the report.

## 4. 验收证据

- 从 `make spec-diff CHANGE=<id>` 逐项对照旧行为及新场景。分别报告覆盖范围、结果正确性、实现与方案的一致性。针对一个可能错误放行的实现补失败样本，再改代码。
- 每个必测子编号各写一行环境、输入、实际值和可复查位置。区分旧版复现、静态检查、模拟器、真机与线上。命令成功、无测试、任务勾满和 CI 绿都不能替代用户行为。例中 V-1.a 截图无法证明 V-1.c 底部点击可用。
- 缺一项、只有过期证据、仍有 OPEN 或审阅缺口就写 BLOCKED。Full 使用 [报告模板](../../../docs/reference/templates/report.md)，五项分别复核。Lite 可把结果追加到 test-plan.md。重新核对摘要，禁止只换 Digest 沿用旧结果。仅本地验收齐备才标 IMPLEMENTED，再运行 `make spec-check` 与归档预览。按主干、CI 和发布授权分别收尾。

## 5. 调研与复核版本

对照 [调研](../kirastream-research/SKILL.md) 的 R 编号与原始输入，重放能推翻结论的对照，核实报告中的结果独立于预期。按 [Q 标准](../kirastream-spec-review/references/test-review.md) 给出会错误放行的实现。Full 与复杂 Lite 在验收、归档前运行 `make spec-review-check CHANGE=<id>`。对照正式批准记录、实际 diff、未结 Blocker/Major 与限界。调研附件变更重新核实两轮。不得把归档后修改的报告当成先前已经取得的证据。

## 测试边界

从必测和可选测试反查场景、验收、范围与原始依据。对同一 ID 尝试偷换行为，确认独立读者能指出差异。禁止把未确认建议或未知假设藏在断言、夹具阈值或后续任务里。保留有具体回归后果的资源释放、数据保护和边界场景。
