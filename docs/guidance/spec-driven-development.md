# Spec-Driven Development (SDD) 实施指南

在 `kirastream` 中，**Spec 是驱动跨端契约、代码实现与测试验收的唯一事实源**。

按 [流程 Skill](../../.agents/skills/kirastream-spec-flow/SKILL.md) 执行。需求明确后先建分支，Agent 主动提交草稿给用户评审。用户明确批准当前范围后，才将 `DRAFT` 改为 `APPROVED`。

### 查看当前阶段

在仓库根目录执行 `make agent-check`。只需 Git、Make 和 Python 3。命令读取本地的 origin/main（缺失时使用 main），不会联网刷新。开始新工作前先 `git fetch origin main`。检查涵盖分支提交和工作区中有变动的 Spec 目录，包括仅修改任务文件的情况。旧格式缺少 Branch 时人工核对。没有共同基线、分离 HEAD 或存在多份候选时逐项查明归属。工具只检查文件和头部，不能验证用户是否批准或测试是否执行。

客户端支持 `PreInvocation` 时，首轮回调使用同一检查。明确单独回复「走 Fast Path」或「跳过 Spec」只静默本次请求。无可用 Hook、Git 或 Python 时，按上方 Skill 和下表人工核对。用 `make test-agent-check` 在隔离仓库回归提醒行为，不修改用户 Git 配置。

## 1. 三档自适应分流规则

| 档位 | 触发条件 | 必需文件 (`specs/YYYYMMDD-feature/`) | 审批与交工 |
| :--- | :--- | :--- | :--- |
| **Fast Path** | 纯样式微调、文案、注释、无行为/契约变更的局部小修，或用户显式指定跳过 Spec | 无 | 仅本项免写 Spec，执行最小验证，保留 PR 流程 |
| **Lite Spec** | 单端内部功能（不改 SQL 表、不改 `openapi.yaml` 或 Electron IPC 接口） | `spec.md`、`tasks.md`、`test-plan.md` | 用户批准 Spec 后编码；`PRE_MERGE` 全绿后附验证证据提 PR |
| **Full Spec** | 跨端里程碑、新增表/Redis Key、变更 OpenAPI/WS/IPC 契约、播放器核心管线 | `spec.md`、`plan.md`、`tasks.md`、`test-plan.md` + 交付时生成 `report.md` | 用户批准后编码；交付时必须通过 `report.md` 5 项门禁证据表 |

## 2. 单一权威 Spec 原则

同一时间针对同一功能域只允许存在一个有效（`DRAFT` 或 `APPROVED`）的 Spec。若后续迭代覆盖了历史 Spec 的设计，需在新 Spec 头部声明 `Supersedes: specs/YYYYMMDD-old/`，并将旧 Spec 状态改为 `SUPERSEDED`。

## 3. 编码顺序与变更纪律

1. 获得用户明确批准（Approval）前，禁止修改生产业务代码。
2. 编码严格按 **`Contract -> Core Domain/Engine -> Adapter -> UI Wiring`** 推进。
3. 若编码途中发现接口、表结构或核心行为需调整，**先暂停相关编码、更新 Spec 文档，确认变更后继续实现**。
