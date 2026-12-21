<!-- 自动交付启用后由机器人生成受管内容，手工单不自动接管。策略标签不能代替签署，后端部署需另获许可。 -->
## 关联规范 (Spec Reference)

- **Active Spec**: `specs/archive/<id>/` (或注明旧路径、`Fast Path`)
- **Delivery Report** (Full only): `specs/archive/<id>/report.md`

- 说明删去了哪些无来源行为、必要项的删除后果及更小替代。给出调查证据、反例对应测试、独立复核及归档链接。列出严重问题的关闭依据、剩余风险及原授权范围。

## 变更摘要 (Summary)

- 简述本次 PR 解决的问题与主要架构/功能改动。

## 发布策略

选择一个 GitHub 标签 `release:skip` / `release:patch` / `release:minor` / `release:major`。无标签跳过。核对 CI 预览版本和授权后再合并。

## 用户更新说明

<!-- 用 "- " 开头的中文纯文本逐项填写。待下次发布的用户改动也请填写。纯工程改动可留空。 -->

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
- 每次推送后核对当前提交的 发布预览、PRE_MERGE 与 Android CI。合并前确认授权范围。
- 合入 main 时，services/api/**、deploy/docker-compose.ecs.yml 或后端部署工作流变更会触发 ECS 部署。记录适用的部署和健康检查结果。
- 主干自动发布后验证签名、OTA 和更新说明。同步主干并执行 make branch-check，核实本次分支与工作树收尾。
