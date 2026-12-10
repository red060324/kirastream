# Delivery Report: <特性名称>

- **Spec ID**: `YYYYMMDD-<feature-name>`
- **Delivered At**: `YYYY-MM-DD`

## 1. 交付门禁核验表 (Gate Evidence Table)

> 任一行状态为 `BLOCKED` 时，本特性不得标记为完成或合入主干。

| Gate 检查项 | 核验结果与证据摘要 | Status |
| :--- | :--- | :--- |
| **Authoritative Spec Alignment** | 活跃 Spec 路径、中途设计变更是否已回写 Spec | `PASS` / `BLOCKED` |
| **`PRE_MERGE` Tasks Completion** | 剩余未完成 `PRE_MERGE` 任务数（必须为 0） | `PASS` / `BLOCKED` |
| **Requirement Traceability** | `AC-1..N` 与实际改动文件/测试的一一映射 | `PASS` / `BLOCKED` |
| **Compliance & Resource Lifecycle** | 零违规硬编码源、零临时 Mock 残留、TTL/流/GPU 释放检查 | `PASS` / `BLOCKED` |
| **Verification Execution** | `make pre-merge` 及专项压测真实输出摘要与跳过说明 | `PASS` / `BLOCKED` |

## 2. 验收标准映射详情

- **AC-1**: 已实现于 `<文件路径>`，由 `<测试名或验证命令>` 验证通过。

## 3. 残余风险与后续跟进 (`FOLLOW_UP`)

- 记录延后至后续阶段的非阻塞优化项。
