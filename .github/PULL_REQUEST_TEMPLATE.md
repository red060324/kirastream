## 关联规范 (Spec Reference)

- **Active Spec**: `specs/YYYYMMDD-<feature-name>/` (或注明 `Fast Path`)
- **Delivery Report**: `specs/YYYYMMDD-<feature-name>/report.md`

## 变更摘要 (Summary)

- 简述本次 PR 解决的问题与主要架构/功能改动。

## PRE_MERGE 门禁核验表 (Gate Evidence)

| Gate 检查项 | 证据 / 命令结果 | Status |
| :--- | :--- | :--- |
| Authoritative Spec Alignment | | `PASS` / `BLOCKED` |
| `PRE_MERGE` Tasks Completion | | `PASS` / `BLOCKED` |
| Compliance & Resource Lifecycle | `make compliance-scan` | `PASS` / `BLOCKED` |
| Go & TS Automated Checks | `make pre-merge` | `PASS` / `BLOCKED` |
| Stream / Media / UI Verification | | `PASS` / `BLOCKED` / `N/A` |
