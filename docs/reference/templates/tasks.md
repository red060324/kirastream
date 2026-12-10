# Tasks: <特性名称>

> 实施顺序严格遵循：`Contract` -> `Core Engine / Domain` -> `Adapter` -> `UI Wiring`。
> 所有标记为 `[PRE_MERGE]` 的任务未完成前，严禁进入交付签收。

## 1. 契约定义 (Contracts & Migrations)

- [ ] `[PRE_MERGE]` **T1.1**: 更新 SQL 迁移脚本 / `openapi.yaml` / `packages/shared-types`

## 2. 核心领域与引擎层 (Core Domain & Engine)

- [ ] `[PRE_MERGE]` **T2.1**: 实现核心业务逻辑或渲染/流分片算法及对应单元测试

## 3. 基础设施适配层 (Adapters & IPC Bridge)

- [ ] `[PRE_MERGE]` **T3.1**: 实现 Repository / 本地流代理 / `preload.ts` 白名单桥接

## 4. 界面组装与端到端联调 (UI Wiring & Follow-ups)

- [ ] `[PRE_MERGE]` **T4.1**: 组装前端视图并完成全链路联调与 `make pre-merge`
- [ ] `[FOLLOW_UP]` **T4.2**: 后续可选优化项（不阻塞本轮合入）
