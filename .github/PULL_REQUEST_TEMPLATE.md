## 关联规范 (Spec Reference)

- **Active Spec**: `specs/YYYYMMDD-<feature-name>/` (或注明 `Fast Path`)
- **Delivery Report** (Full only): `specs/YYYYMMDD-<feature-name>/report.md`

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
| Android JVM + Debug / Release | | `PASS` / `BLOCKED` / `N/A` |

## 验收与后续

- 列出各 AC 的实测结果、未验证场景和风险。必测项缺少证据时填写 BLOCKED，N/A 说明原因。
- 每次推送后核对当前提交的 PRE_MERGE 与 Android CI。合并前确认授权范围。
- 合入 main 时，services/api/**、deploy/docker-compose.ecs.yml 或后端部署工作流变更会触发 ECS 部署。记录适用的部署和健康检查结果。
- v* 标签触发 Android 发布，仅按已授权版本执行。手动触发工作流也须符合授权范围。
