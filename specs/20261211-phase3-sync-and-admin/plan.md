# Technical Plan: Phase 3 — 多端进度乐观锁同步 + AC 无锁热更新 + Web 运营后台

## 1. 契约与分层设计

### 1.1 SQL Migrations & OpenAPI
- `services/api/migrations/0003_init_sync_and_fingerprints.{up,down}.sql`：建立 `watch_progress`（唯一约束 `(profile_id, episode_id)` + `version` 乐观锁列）与 `file_fingerprints`（`file_hash_16m CHAR(32)` 主键）。
- `docs/api/openapi.yaml` & `packages/shared-types/src/index.ts`：新增 Sync、Fingerprint、Admin Overview 与 Filter Words 强类型 DTO。

### 1.2 Go Backend (`services/api`)
- `internal/domain/sync.go`：新增 `ErrVersionConflict`、`WatchProgress`、`FileFingerprint`、`AdminOverview`。
- `internal/repository/sync_store.go`：线程安全乐观锁 CAS 存储（`UpsertProgress` 校验 `expectedVersion`，冲突返回当前最新记录 + `ErrVersionConflict`）与指纹映射表。
- `internal/service/danmaku_service.go`：升级为 `atomic.Pointer[acfilter.Matcher]` + 词表管理方法 `ListFilterWords / AddFilterWord / RemoveFilterWord`（写词表加互斥锁重建不可变 `Matcher` 后单次 `Store()` 原子切换，读路径 `Load()` 完全无锁！）。
- `internal/transport/sync_handler.go` & `admin_handler.go`：注册 `/api/v1/sync/*`、`/api/v1/media/fingerprints/*`、`/api/v1/admin/*`，并暴露 `DanmakuHub.Stats()` 统计活跃房间与在线连接数。

### 1.3 Native Android (`apps/android`)
- `data/remote/SyncApi.kt` & `SyncDtos.kt` & `SyncRepositoryImpl.kt`：拉取与上报播放进度（遇 `409` 自动刷新本地版本号）。
- `data/media/MediaFingerprintCalculator.kt`：按 64KB 缓冲流式读取最多 `16 * 1024 * 1024` 字节计算小写 32 位 MD5，零大内存分配。
- `PlayerScreen.kt`：接入 `SyncRepository`，进入时自动续播上次进度，每 10 秒及 `onDispose` 上报当前位置。

### 1.4 Web Admin Console (`apps/admin`)
- 标准 `Vite 6 + React 19 + TypeScript (strict) + TanStack Query + Vitest` Workspace 包（复用 `@kirastream/shared-types`）。
- 暗色控制台界面：4 张实时核心指标卡 + Bangumi 一键同步按钮 + AC 自动机敏感词标签云（新增/删除立即热生效）+ 最近观看进度同步表。

## 2. 并发与资源生命周期

| 组件 | 并发与防泄漏设计 |
| :--- | :--- |
| `atomic.Pointer[acfilter.Matcher]` | 读路径无锁（零竞争），写路径构建全新不可变对象后原子替换，旧对象由 GC 自动回收 |
| `watch_progress` CAS | `expectedVersion == current.Version` 才允许写入，防止手机与桌面端并发覆盖把进度回退 |
| Android 16MB MD5 计算 | 固定 64KB `ByteArray` 缓冲区 + `limit = 16MB` 截断读取，计算 4GB 视频内存占用恒定 `< 128KB` |

## 3. 需求追溯矩阵 (Requirement Traceability)

| 验收项 | 涉及模块 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `migrations/0003_*`, `sync_store.go`, `sync_handler.go` | `go test -race` (乐观锁 200 与 409 冲突测试) |
| `AC-2` | `sync_store.go`, `sync_handler.go` | `go test -race` (合法 32 位 MD5 与非法拦截) |
| `AC-3` | `danmaku_service.go`, `admin_handler.go` | `go test -race` (并发读写热更新 AC 自动机测试) |
| `AC-4` | `MediaFingerprintCalculator.kt`, `SyncRepositoryImpl.kt`, `PlayerScreen.kt` | JVM 单测 (`MediaFingerprintCalculatorTest`) + Android CI |
| `AC-5` | `apps/admin/*` | `make pre-merge` + `npm run build` |
