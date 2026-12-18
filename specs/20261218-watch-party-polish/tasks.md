# Tasks: 一起看体验打磨——重连状态 UI、远程 Seek 状态机防回声与 20 秒大偏差校准（v1.5.8）

> 实施分支：`feat/watch-party-polish`

## 1. 同步状态机与单测 (Core State Machine & Unit Tests)

- [x] `[PRE_MERGE]` **T1.1**: 新增 `apps/android/.../ui/player/WatchPartySyncController.kt`，实现远程 Seek `awaitingRemoteSeekReady` 防回声状态机（含 8 秒安全超时与 400ms Ready 稳定期）以及保守的 `> 2.5s` 大偏差校准判定
- [x] `[PRE_MERGE]` **T1.2**: 新增 `WatchPartySyncControllerTest.kt`，覆盖 AC-1（弱网缓冲防回声）、AC-2（8 秒超时自愈）、AC-3（2.5s 阈值与暂停/缓冲跳过）以及 `reset()` 清理

## 2. 播放页接线与重连 UI 提示 (PlayerScreen Integration)

- [x] `[PRE_MERGE]` **T2.1**: 在 `PlayerScreen.kt` 用 `WatchPartySyncController` 替换裸时间戳 `suppressSyncUntilMs`，在 `onPlaybackStateChanged(STATE_READY)` 通知状态机、在 `LaunchedEffect(connectedRoomCode, exoPlayer)` 中接入每 20 秒大偏差校准循环，并在退出房间时 `reset()`
- [x] `[PRE_MERGE]` **T2.2**: 在 `PlayerScreen.kt` 订阅 `watchPartyClient.isReconnecting`，为「一起看」Tab 胶囊与房间头部栏添加橙色呼吸点 `重连中…` 状态指示

## 3. 版本号与全仓门禁验证 (Release & Verification)

- [x] `[PRE_MERGE]` **T3.1**: 升级 `apps/android/app/build.gradle.kts` 至 `1.5.8`（`versionCode = 158`），跑通 `make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon`
