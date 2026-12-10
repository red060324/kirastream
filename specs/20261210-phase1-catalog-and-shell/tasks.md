# Tasks: Phase 1 — 新番放送中心与客户端基础播放闭环

> 实施顺序严格遵循：`Contract` -> `Core Domain & Service` -> `Adapters & Electron Shell` -> `UI Wiring`。
> 所有 `[PRE_MERGE]` 任务已完成并通过 `make pre-merge` 验证。

## 1. 契约与表结构定义 (Contracts & Migrations)

- [x] `[PRE_MERGE]` **T1.1**: 新增 `services/api/migrations/0001_init_catalog.up.sql` 与 `.down.sql`（建立 `animes`、`episodes` 表及复合索引）
- [x] `[PRE_MERGE]` **T1.2**: 更新 `docs/api/openapi.yaml`，补齐 `/api/v1/catalog/{calendar,animes/:bgmId,search,sync}` 完整接口定义
- [x] `[PRE_MERGE]` **T1.3**: 更新 `packages/shared-types/src/index.ts`，补齐前后端共享的 Catalog DTO 与 Electron IPC 强类型接口

## 2. Go 后端核心与适配器 (Go Backend)

- [x] `[PRE_MERGE]` **T2.1**: 实现 `internal/domain/` 实体与标准领域错误（`ErrNotFound`、`ErrInvalidParam`、`ErrUpstreamUnavailable`）
- [x] `[PRE_MERGE]` **T2.2**: 实现 `internal/repository/bangumi_client.go`（合规 `User-Agent`、超时控制、Bangumi `/calendar` & `/v0/subjects` 解析）与单元测试
- [x] `[PRE_MERGE]` **T2.3**: 实现 `internal/repository/catalog_store.go`（显式 TTL 线程安全缓存及优雅陈旧回退适配）与单元测试
- [x] `[PRE_MERGE]` **T2.4**: 实现 `internal/service/catalog_service.go`（Cache-Aside + 泛型 Singleflight 防击穿）与 16 协程并发竞态单测
- [x] `[PRE_MERGE]` **T2.5**: 实现 `internal/transport/` REST 路由、CORS 中间件与 `cmd/server/main.go` 优雅停机组装，补充 Handler 单测

## 3. Electron 安全桌面壳与 React 19 前端 (Desktop Client)

- [x] `[PRE_MERGE]` **T3.1**: 初始化 `apps/desktop` 工程配置（Vite 6 + React 19 + TypeScript strict + Vitest + esbuild + Electron）
- [x] `[PRE_MERGE]` **T3.2**: 实现 `apps/desktop/electron/main.ts`、`preload.ts`（强制 `contextIsolation: true`、`nodeIntegration: false`、`sandbox: true` 及 `https://` 外链白名单校验）与单测
- [x] `[PRE_MERGE]` **T3.3**: 实现 React 前端 API Client（TanStack Query）、Zustand 状态与暗色流媒体 UI（每日放送时间表、搜索页、番剧详情页、内置开源演示源播放器）

## 4. 门禁验证与交付报告 (Verification & Handoff)

- [x] `[PRE_MERGE]` **T4.1**: 运行 `make pre-merge` 与前端/Electron 生产构建，确认全绿
- [x] `[PRE_MERGE]` **T4.2**: 生成 `specs/20261210-phase1-catalog-and-shell/report.md`（含 5 项 Gate Evidence Table），推送分支并准备 PR
- [ ] `[FOLLOW_UP]` **T4.3**: 打包 macOS `.dmg` 安装包（延后至核心功能齐备后统一配置 electron-builder）
