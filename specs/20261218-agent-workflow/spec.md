# 新会话如何接手 KiraStream

- **Spec ID**: `20261218-agent-workflow`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Branch**: `chore/agent-workflow`
- **Supersedes**: `specs/20261217-spec-gate-hooks/`（替代其状态判定规则）

## 范围

沿用仓库的三档分流、验证 Skill 和 PreInvocation 提醒。现有脚本把任意已完成的 Spec 当成本轮许可，且没有通用命令供不支持该事件的客户端使用。改动限于开发工具和文档。无需安装个人 Skill，不改全局 Git Hook、客户端配置、Actions、分支保护或业务代码。

## 验收条件

- AC-1 从 README 和 AGENTS.md 可找到唯一流程入口 kirastream-spec-flow。只读调研无需建分支。需求明确后核对主干，从 main 建独立分支，主动写 Lite 或 Full 草稿供评审。明确批准后才能改对应代码。Fast Path 限本项，需求扩展先更新 Spec 并确认变更。已有授权沿用到约定范围。
- AC-2 在干净克隆用 make agent-check 显示分支、基线、相关 Spec、缺失文件与下一步。检查未跟踪、暂存、未暂存和分支提交。草稿、状态未知、分支不符、缺少材料须明确提醒。已完成或已替代的记录不得为新任务放行。多份候选逐项显示，不代替人工确认。无法确定基线或分支时说明原因。
- AC-3 现有 Hook 和命令共用判断逻辑。Hook 在首轮注入必要提示，无弹窗、无拒绝、无自动批准。重复回调或坏输入安全退出。保留明确 Fast Path 的便利性，不因同分支旧请求永久静默。
- AC-4 PR 模板和指南区分本地证据、未测项、当前提交的 CI、合并和发布。涉及 Android 另跑 JVM 单测及双构建。未实测不得标为通过。按项目流程提 PR，CI 全绿且有合并授权再合入。发版按明确版本授权，合入后核查部署结果再同步主干。不得清理无关分支。

## 边界与回退

不涉及 SQL、OpenAPI、IPC、Redis、媒体流或渲染资源。只读 Git 命令设超时，异常转换为可读提示，不读取凭据或回传用户输入。缺少运行环境时按 Skill 人工核对。回退本分支即可恢复原 Hook。
