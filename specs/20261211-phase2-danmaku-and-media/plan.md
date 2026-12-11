# Technical Plan: Phase 2 — Go 自研高并发弹幕引擎 + Android 120Hz 弹幕画布与 WebDAV 播放

## 1. 跨端契约与分层架构

### 1.1 Cloud API & WebSocket Contract (`docs/api/openapi.yaml` & `packages/shared-types`)
- **REST Endpoints**:
  - `GET /api/v1/danmaku/{episodeId}?bucket={n}` -> `DanmakuBucketResponse { episodeId, bucket, bucketSizeMs: 180000, items: DanmakuItem[] }`
  - `POST /api/v1/danmaku/{episodeId}` -> Body `{ timeMs, mode, color, content, senderName }` -> `201 Created` 返回已过滤入库的 `DanmakuItem`
  - `GET /api/v1/danmaku/{episodeId}/heatmap?durationSec={d}` -> `DanmakuHeatmapResponse { episodeId, windowSec: 5, maxCount, buckets: int[] }`
- **WebSocket Endpoint**:
  - `GET /api/v1/ws/danmaku/{episodeId}`
  - 帧格式（JSON）：
    - 下行广播：`{ "type": "danmaku", "payload": DanmakuItem }`
    - 下行心跳/人数：`{ "type": "room_stats", "onlineCount": number }`
    - 上行发弹幕：`{ "type": "send_danmaku", "payload": SendDanmakuRequest }`

### 1.2 Go Backend (`services/api`)
- `migrations/0002_init_danmaku.{up,down}.sql`：建 `danmakus` 表与 `(episode_id, time_bucket, time_ms)` 复合索引。
- `internal/pkg/acfilter/ac.go`：自研 Aho-Corasick 自动机（支持 Unicode rune、并发只读安全、`Mask(text)` 替换为 `*` + `BenchmarkACFilter`）。
- `internal/domain/danmaku.go`：弹幕实体、`DanmakuMode`（`scroll=1 / top=2 / bottom=3`）、`Heatmap` 模型与领域校验。
- `internal/repository/danmaku_store.go`：线程安全分桶存储（按 `episodeId -> bucket` 索引 + 高能热力窗口聚合 + 内置冷启动演示种子方法）。
- `internal/service/danmaku_service.go`：参数校验 $\rightarrow$ AC 自动机过滤 $\rightarrow$ 存储写入 $\rightarrow$ 触发房间广播器。
- `internal/transport/danmaku_hub.go` & `danmaku_handler.go`：
  - 每个 `episodeId` 独立房间 `map[*Client]struct{}`；
  - 严格 `readPump` / `writePump` 分离，单客户端带缓冲发送通道（容量 64，满时丢弃慢消费者防拖垮全房间）；
  - 周期 Ping/Pong 心跳与 `Context` 优雅退出。
- `cmd/seeder/main.go`：命令行压测种子生成器，可一键向指定剧集批量灌入 10,000 条仿真高能弹幕。

### 1.3 Native Android (`apps/android`)
- **弹幕网络层 (`data/remote/DanmakuApi.kt` & `DanmakuSocketClient.kt`)**：
  - Retrofit 拉取分桶弹幕与高能曲线；
  - OkHttp `WebSocketListener` 实时接收同房间弹幕并暴露 `SharedFlow<DanmakuItem>`，带退出 `close(1000, "player disposed")`。
- **弹幕调度与渲染 (`ui/player/danmaku/`)**：
  - `DanmakuTrackScheduler.kt`（纯 Kotlin 算法，无 Android 依赖，100% JVM 可测）：维护滚动弹道（多行防追尾碰撞计算）与顶部/底部固定弹道；
  - `DanmakuOverlay.kt`：Compose `Canvas` 叠加在 Media3 `PlayerView` 上方，按视频时钟 `currentPositionMs` 60/120Hz 平滑绘制；
  - `DanmakuHeatmapBar.kt`：平滑贝塞尔曲线渲染高能进度波浪。
- **WebDAV & 本地媒体 + PiP (`data/media/MediaSourceResolver.kt` & `MainActivity.kt`)**：
  - `MediaSourceResolver.kt`：支持 `https://` / `http://` WebDAV URL + Basic Auth Header 构造 Media3 `DefaultHttpDataSource.Factory`，以及 `content://` 本地 SAF URI；
  - `AndroidManifest.xml` 开启 `android:supportsPictureInPicture="true"`，播放页提供一键进入 PiP 按钮。

## 2. 存储、并发与资源生命周期

| 资源类型 | 标识 / 组件 | 容量与并发策略 | 释放与防泄漏策略 |
| :--- | :--- | :--- | :--- |
| PostgreSQL | `danmakus` (`(episode_id, time_bucket, time_ms)`) | 单集万级~十万级，每桶 ~500~2000 条 | 复合索引覆盖范围查询，避免全表扫 |
| Go WS Hub | `EpisodeHub` 房间与 `readPump/writePump` | 单连接发送队列上限 64 条（慢客户端自动剔除背压） | 客户端断连或 `SIGINT` 时关闭 `send` 通道并从房间删除，零 Goroutine 泄漏 |
| Android OkHttp WS | `DanmakuSocketClient` | 单播放会话 1 连接 | `PlayerScreen` `DisposableEffect.onDispose` 强制调用 `socket.close()` |
| Android Media3 | `ExoPlayer` + `HttpDataSource` | 单实例 | `ON_PAUSE`（非 PiP 时）暂停，`onDispose` 强制 `exoPlayer.release()` |

## 3. 需求追溯矩阵 (Requirement Traceability)

| 验收项 | 涉及模块与文件计划 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `migrations/0002_init_danmaku.up.sql`, `internal/repository/danmaku_store.go`, `internal/transport/danmaku_handler.go` | `go test -race` |
| `AC-2` | `internal/pkg/acfilter/ac.go`, `internal/service/danmaku_service.go` | `go test -race` + `BenchmarkACFilter` |
| `AC-3` | `internal/transport/danmaku_hub.go`, `cmd/seeder/main.go` | `go test -race` (多客户端并发广播与断连测试) |
| `AC-4` | `apps/android/.../ui/player/danmaku/*`, `DanmakuSocketClient.kt`, `PlayerScreen.kt` | JVM 单测 (`DanmakuTrackSchedulerTest`) + Android CI |
| `AC-5` | `apps/android/.../data/media/MediaSourceResolver.kt`, `MediaLibraryScreen.kt`, `MainActivity.kt` | JVM 单测 (`MediaSourceResolverTest`) + Android CI |
| `AC-6` | `Makefile`, `.github/workflows/ci.yml`, `report.md` | `make pre-merge` + GitHub Actions 双绿 |
