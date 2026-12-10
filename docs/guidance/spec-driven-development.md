# Spec-Driven Development (SDD) 实施指南

在 `kirastream` 中，**Spec 是驱动跨端契约、代码实现与测试验收的唯一事实源**。

## 1. 三档自适应分流规则

| 档位 | 触发条件 | 必需文件 (`specs/YYYYMMDD-feature/`) | 审批与交工 |
| :--- | :--- | :--- | :--- |
| **Fast Path** | 纯样式微调、文案、注释、无行为/契约变更的局部小修，或用户显式指定跳过 Spec | 无 | 跑过最小验证后直接对话交付 |
| **Lite Spec** | 单端内部功能（不改 SQL 表、不改 `openapi.yaml` 或 Electron IPC 接口） | `spec.md`、`tasks.md`、`test-plan.md` | 用户批准 Spec 后编码；`PRE_MERGE` 全绿后对话交付 |
| **Full Spec** | 跨端里程碑、新增表/Redis Key、变更 OpenAPI/WS/IPC 契约、播放器核心管线 | `spec.md`、`plan.md`、`tasks.md`、`test-plan.md` + 交付时生成 `report.md` | 用户批准后编码；交付时必须通过 `report.md` 5 项门禁证据表 |

## 2. 单一权威 Spec 原则

同一时间针对同一功能域只允许存在一个 `ACTIVE` 状态的 Spec。若后续迭代覆盖了历史 Spec 的设计，需在新 Spec 头部声明 `Supersedes: specs/YYYYMMDD-old/`，并将旧 Spec 状态改为 `SUPERSEDED`。

## 3. 编码顺序与变更纪律

1. 获得用户明确批准（Approval）前，禁止修改生产业务代码。
2. 编码严格按 **`Contract -> Core Domain/Engine -> Adapter -> UI Wiring`** 推进。
3. 若编码途中发现接口、表结构或核心行为需调整，**先暂停编码、更新 Spec 文档，再继续实现**。
