# Tasks: Phase 3 — 多端进度乐观锁同步 + AC 无锁热更新 + Web 运营后台

## 1. 契约与表迁移 (Contracts & Migrations)

- [x] `[PRE_MERGE]` **T1.1**: 新增 `services/api/migrations/0003_init_sync_and_fingerprints.{up,down}.sql`
- [x] `[PRE_MERGE]` **T1.2**: 更新 `packages/shared-types/src/index.ts`（Sync、Fingerprint、Admin Overview、Filter Words）

## 2. Go 后端：乐观锁同步、指纹映射与无锁热更新 (Go Backend)

- [x] `[PRE_MERGE]` **T2.1**: 实现 `internal/domain/sync.go` 与 `internal/repository/sync_store.go`（CAS 乐观锁进度存储 + 16MB 指纹存储）
- [x] `[PRE_MERGE]` **T2.2**: 升级 `DanmakuService` 使用 `atomic.Pointer[acfilter.Matcher]` 支持无锁热更新词库，并为 `DanmakuHub` 增加 `Stats()` 方法
- [x] `[PRE_MERGE]` **T2.3**: 实现 `internal/transport/sync_handler.go` 与 `admin_handler.go`（可选 `KIRASTREAM_ADMIN_TOKEN` 保护），接入 `cmd/server/main.go`，补充 `-race` 并发单测

## 3. 原生 Android：自动续播与 16MB 指纹器 (Native Android)

- [x] `[PRE_MERGE]` **T3.1**: 实现 `SyncApi.kt`、`SyncRepositoryImpl.kt` 并接入 `PlayerScreen.kt` 自动续播与 10 秒周期乐观锁上报
- [x] `[PRE_MERGE]` **T3.2**: 实现 `data/media/MediaFingerprintCalculator.kt`（16MB 截断流式 MD5）与 JVM 单测

## 4. Web 后台管理系统 (`apps/admin`)

- [x] `[PRE_MERGE]` **T4.1**: 初始化 `apps/admin`（React 19 + Vite 6 + TS strict + Vitest + `@kirastream/shared-types`）
- [x] `[PRE_MERGE]` **T4.2**: 实现实时大盘卡片、Bangumi 一键同步、AC 敏感词热更新面板、同步历史表及核心逻辑单测

## 5. 门禁与交付 (Verification & Handoff)

- [x] `[PRE_MERGE]` **T5.1**: 执行 `make pre-merge` 与 `npm run build` 全绿，生成 `report.md` 并发起 PR #4 验证云端双 CI
