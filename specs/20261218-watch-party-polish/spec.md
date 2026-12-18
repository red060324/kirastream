# Spec: 一起看体验打磨——重连状态 UI、远程 Seek 状态机防回声与 20 秒大偏差校准（v1.5.8）

- **Spec ID**: `20261218-watch-party-polish`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

在 `v1.5.6` 完成一起看 Redis 持久化与自动重连底座后，补齐客户端播放同步与状态反馈的 3 处边界体验（纯 Android 端优化，不改动后端接口与房间协议）：

1. **断线重连态 UI 可视化**：将 `WatchPartyClient.isReconnecting` 接入播放页「一起看」入口胶囊与房间顶部栏，弱网或从 QQ 切回恢复连接期间显示橙色呼吸点 `重连中…`，恢复后自动回到正常在线人数展示。
2. **远程 Seek 状态机防回声（参考 Jellyfin SyncPlay）**：抽离纯状态机 `WatchPartySyncController`，在收到远程 `seek` / `room_state` 跳转指令时立起 `awaitingRemoteSeekReady` 标记（带 8 秒安全兜底），直到 ExoPlayer 真正缓冲完毕进入 `STATE_READY` 后再解除防回声，彻底解决弱网缓冲超过 1.2 秒时误广播冗余 `play` 事件的问题。
3. **保守的 20 秒大偏差自动校准**：仅在播放中且非缓冲态下，每 20 秒比对「本地进度 vs 房间基准时钟」；偏差 `<= 2.5 秒` 完全不动（零倍速变调/卡顿干扰），仅当偏差 `> 2.5 秒` 时执行一次静默对齐并提示 `"已自动对齐房间进度"`。

## 2. 非目标 (Non-Goals)

- **不做激进的倍速微调（`1.05x/0.95x`）**：参考 Jellyfin SyncPlay 默认关闭 `enableSyncCorrection` 的经验，避免在部分 Android 机型上引入音频重采样发飘或频繁加减速。
- **不强行细分「分享直链过期 vs 线路受限」**：用户明确要求保持简单，沿用现有清晰的房间 404 与播放错误重试/切线路提示。
- **不修改 Go 后端（`services/api`）任何接口、Redis 结构或 WebSocket 协议**。

## 3. 代码证据分类与设计方案 (Code-Grounded Design)

### 3.1 现有代码分类
- **可复用标准（直接沿用）**：
  - `apps/android/.../data/remote/WatchPartyClient.kt`：已完整暴露 `connectedRoomCode`、`isReconnecting`、`initialRoomState`、`syncEvents` 与 `reconnectIfNeeded()`。
- **需清理的现有技术债（禁止照抄）**：
  - `PlayerScreen.kt` 第 229、460、476、599 行使用单一裸时间戳 `suppressSyncUntilMs`（900ms / 1200ms）防回声，弱网下远程 Seek 缓冲超过 1.2 秒即失效；同时未订阅 `watchPartyClient.isReconnecting`，也没有周期性大偏差校准。

### 3.2 核心异常与降级路径
- **弱网长期卡缓冲**：`awaitingRemoteSeekReady` 绑定 `8_000ms` 安全超时上限；若流加载超时未进入 `STATE_READY`，超期后自动解除拦截，不影响用户手动暂停/切线路。
- **单人暂停 / 缓冲态不误校准**：当房间处于暂停态（`refIsPlaying == false`）、本机暂停或正在 `STATE_BUFFERING` 时，20 秒校准直接跳过，绝不在缓冲期间反复 Seek。
- **切后台/退房清理**：退出房间时调用 `syncController.reset()` 清空基准时钟与待决标记，防止残留状态污染后续单人播放。

### 3.3 架构不变量核对
- **跨端契约一致**：纯 Android 端内部逻辑与 UI 优化，不改任何 OpenAPI / WebSocket / IPC 契约。
- **资源生命周期**：20 秒校准协程绑定 `LaunchedEffect(connectedRoomCode, exoPlayer)`，退房或离页自动取消；呼吸点动画由 Compose `rememberInfiniteTransition` 托管自动回收。
- **边界错误归一化**：沿用既有 `WatchPartyClient` 错误处理。
- **合规纯净**：不新增任何外部 URL 或违规依赖。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（远程 Seek 弱网缓冲防回声）**：当 `WatchPartySyncController.onRemoteSyncApplied(nowMs = 1000, isPlaying = true, positionMs = 60_000, didSeek = true)` 被调用后，在 `nowMs = 3500`（已超过旧 1200ms 窗口、但尚未收到 `STATE_READY`）时，`shouldBroadcastLocalEvent(3500)` 仍返回 `false`；收到 `onPlaybackReady(3500)` 并度过 `400ms` 稳定期后（`nowMs = 4000`），`shouldBroadcastLocalEvent(4000)` 返回 `true`。
- **AC-2（8 秒安全超时自愈）**：当 `didSeek = true` 后一直未收到 `onPlaybackReady`，在 `nowMs = 1000 + 8001` 时 `shouldBroadcastLocalEvent` 自动恢复返回 `true`，不会永久锁死本地操作同步。
- **AC-3（20 秒大偏差校准阈值）**：房间基准时钟为 `t = 0, pos = 10_000ms, isPlaying = true`；在 `t = 20_000ms`（预期 `30_000ms`）：
  - 若本地进度为 `28_000ms`（偏差 `2_000ms <= 2_500ms`），`evaluateDrift(...)` 返回 `null`；
  - 若本地进度为 `26_000ms`（偏差 `4_000ms > 2_500ms`）且未缓冲、播放中，`evaluateDrift(...)` 返回 `30_000L`；
  - 若本地正在缓冲（`localIsBuffering = true`）或房间处于暂停态，`evaluateDrift(...)` 始终返回 `null`。
- **AC-4（重连中 UI 状态指示）**：`PlayerScreen` 订阅 `watchPartyClient.isReconnecting`，当 `connectedRoomCode != null && isPartyReconnecting == true` 时，在「一起看」入口胶囊与房间头部展示橙色呼吸点与 `"重连中…"` 文案；`isPartyReconnecting == false` 时恢复正常房间号与在线人数展示。
- **AC-5（全仓门禁通过）**：`make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon` 全部通过，Android 版本升至 `1.5.8`（`versionCode = 158`）。
