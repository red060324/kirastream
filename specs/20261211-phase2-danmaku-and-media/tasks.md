# Tasks: Phase 2 — Go 自研高并发弹幕引擎 + Android 120Hz 弹幕画布与 WebDAV 播放

> 实施顺序严格遵循：`Contract -> Go Core Engine -> Go WS Hub & Seeder -> Android Danmaku & WebDAV/PiP -> Verification & Handoff`。

## 1. 契约与迁移脚本 (Contracts & Migrations)

- [x] `[PRE_MERGE]` **T1.1**: 新增 `services/api/migrations/0002_init_danmaku.{up,down}.sql`
- [x] `[PRE_MERGE]` **T1.2**: 更新 `docs/api/openapi.yaml` 与 `packages/shared-types/src/index.ts`，补齐分桶弹幕、高能波浪条与 WebSocket 帧契约

## 2. Go 自研弹幕核心引擎与压测工具 (Go Backend)

- [x] `[PRE_MERGE]` **T2.1**: 实现 `internal/pkg/acfilter/ac.go`（Aho-Corasick 多模式敏感词过滤）及单测 + `BenchmarkACFilter`
- [x] `[PRE_MERGE]` **T2.2**: 实现 `internal/domain/danmaku.go`、`internal/repository/danmaku_store.go`（3 分钟分桶 + 5 秒窗口高能曲线聚合）与单测
- [x] `[PRE_MERGE]` **T2.3**: 实现 `internal/service/danmaku_service.go`（校验、过滤、入库、广播联动）与单测
- [x] `[PRE_MERGE]` **T2.4**: 实现 `internal/transport/danmaku_hub.go`（`gorilla/websocket` 剧集房间广播、慢消费者背压剔除）与 `danmaku_handler.go`，接入 `cmd/server/main.go`，补充 `-race` 并发测试
- [x] `[PRE_MERGE]` **T2.5**: 实现 `services/api/cmd/seeder/main.go`（万级高能仿真弹幕压测生成器）

## 3. Android 120Hz 弹幕引擎、WebDAV 播放与画中画 (Native Android)

- [x] `[PRE_MERGE]` **T3.1**: 实现 `data/remote/DanmakuDtos.kt`、`DanmakuApi.kt`、`DanmakuSocketClient.kt` 与 `DanmakuRepositoryImpl.kt`
- [x] `[PRE_MERGE]` **T3.2**: 实现纯 Kotlin `ui/player/danmaku/DanmakuTrackScheduler.kt`（滚动/顶/底防碰撞调度）及 JVM 单测
- [x] `[PRE_MERGE]` **T3.3**: 实现 `DanmakuOverlay.kt`（Compose Canvas 高刷渲染）、`DanmakuHeatmapBar.kt`（高能波浪条）并集成至 `PlayerScreen.kt`（含实时发弹幕与开关控制）
- [x] `[PRE_MERGE]` **T3.4**: 实现 `data/media/MediaSourceResolver.kt`（WebDAV Basic Auth Header 构造 + 本地 SAF URI 支持）、媒体库入口页 `MediaLibraryScreen.kt`、Android PiP 支持及 `MediaSourceResolverTest`

## 4. 门禁验证与交付 (Verification & Handoff)

- [x] `[PRE_MERGE]` **T4.1**: 执行 `make pre-merge` 与 `make bench-go` 全部通过（Android JVM 单测与 APK 编译同步交由 PR #3 `android-gate` CI 校验）
- [x] `[PRE_MERGE]` **T4.2**: 产出 `specs/20261211-phase2-danmaku-and-media/report.md`，推送分支并提交 PR #3
- [ ] `[FOLLOW_UP]` **T4.3**: 将 Phase 2 自研弹幕协议同步接入 `apps/desktop` 桌面端（按 `ROADMAP.md` 延后至第二梯队）
