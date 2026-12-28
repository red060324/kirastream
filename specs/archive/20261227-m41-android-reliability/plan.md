# M4.1 实施选择与工程计划

## 现状和证据

本计划严格对应已复核通过的[调研记录](research.md)（`R-1`–`R-7`、`E-1`–`E-59`）与[需求规格](spec.md)（`I-1`–`I-10`、`AC-1`–`AC-4`）：

1. **搜番（`R-1`、`E-1`–`E-4`、`E-40`、`E-47`–`E-49`）**：
   - 可复用：`AnimeSearchQuery.parse`、`CatalogRepositoryImpl`/`AiRepositoryImpl` 既有的 `CancellationException` 重抛语义（`E-48`、`E-49`）、`FeatureTimings`/`afterContentDraw` 绘制归属观测。
   - 需隔离/修正：`SearchViewModel` 缺少请求代次与在途 `Job` 管理，`setMode()` 与空串/`tag:` 校验未同步复位 `isLoading`，且 `InterruptOnExit`（`PageTimings.kt#L38-L49`）在 `ON_PAUSE`/`ON_STOP` 调 `leaveSearch()`。
2. **云端进度同步（`R-2`、`R-3`、`E-5`–`E-14`、`E-33`–`E-35`、`E-41`、`E-46`、`E-53`–`E-54`）**：
   - 可复用：Go 服务端 `PUT /api/v1/sync/progress/{episodeId}` 的 `HTTP 409` JSON 契约（`code="VERSION_CONFLICT"`, `latest`）与 `GET` 404 语义（零后端改动）、`PlaybackProgress` 目标帧确认门禁、`SyncRepository` 既有三方法签名（保护 `IosAppFacade.kt#L133-L135`）。
   - 需隔离/修正：`KtorApiSupport.decodeBodyOrThrow()` 对 409 先抛异常丢体、`WatchProgressDto` 含非空默认值配合 `KtorApiJson(coerceInputValues=true)` 无法拦截缺字段/null 快照、`SyncRepositoryImpl` 吞掉 409 与 404 区别、`PlayerScreen` 裸 `syncVersion` 受并发读写且无远端领先基准保护。
3. **双域离线恢复（`R-4`、`R-5`、`R-7`、`E-15`–`E-22`、`E-31`–`E-32`、`E-38`–`E-39`、`E-42`–`E-45`、`E-55`–`E-59`）**：
   - 可复用：`DownloadStatePolicy` 合法状态迁移（`QUEUED -> PAUSED`、`QUEUED/RESOLVING/PAUSED -> FAILED` 均已合法，零修改 `:core-common`）、`MusicOfflineManager.ensureReconciled()` 串行一次性栅栏与孤儿 `.part` 清理、Room `kira_local.db` `v2` 表结构。
   - 懒加载护栏（落实 `REV-8`）：`KiraStreamApp.kt#L273-L308` 通过懒 lambda `{ jsSandboxPort }` 保证 `jsSandboxPort` 冷启零初始化（受 `MusicSourceConfigScreenTest.kt#L80-L96` 护卫）；`AnimeOfflineDownloadTest.kt#L664-L688` 护卫详情冷读不初始化 `animeDownloadManager`。
   - 需隔离/修正：`MusicOfflineManager` 漏整理 `QUEUED` 且 Android `LibraryHubScreen`/`MusicPlayerScreen` 冷读未触发；`AnimeOfflineManager` 失败/暂停/超时存在 `pendingRequests` 误删与 `workerJob` 失唤醒/抢跑竞态，缺少空地址重启收敛，且 `LibraryHubScreen` 对无地址无请求项展示死「继续/重试」按钮。
4. **一起看播控同步（`R-6`、`E-23`–`E-29`、`E-36`、`E-50`–`E-52`）**：
   - 可复用：`WatchPartySyncController` 远端定位防回声（`STATE_READY` + 400ms + 8s 兜底）、`onLocalPauseForBackground`、`evaluateDrift`（20s / `> 2.5s`）、`reset()`、`Player.wantsPlay()` 与 `PlayerView(useController = false)`。
   - 需隔离/修正：`PlayerScreen` 在 `onIsPlayingChanged` 广播播停、`handleExitBack` 未抑制即 `pause()`、`onPlayerError` 在 `ListenerSet.flushEvents()` 内同步调用 `loadStreamWithMode` 重入改 `playWhenReady`、`STATE_ENDED` 重播不触发 `onPlayWhenReadyChanged`、`PlayerWindow`（PiP）未用 `rememberUpdatedState` 包装回调，以及本地/远端 `seek` 与 `createRoom` 读瞬态 `exoPlayer.isPlaying`。

## 最小替代与推荐

按 `Contract -> Core Engine/Domain -> Adapter -> UI Wiring` 分层落地：

### 1. 搜番归属与加载复位 (`apps/android/app/.../ui/search/SearchViewModel.kt`)
- 增加 `@Volatile private var requestGeneration: Long = 0L`（随每次 `submitSearch` 有效/无效提交、`setMode` 实际切模式及 `onCleared` 递增）与 `private var activeJob: Job? = null`。
- 保持 `leaveSearch()` **仅**中断 `pending: Measurement?`（供 `InterruptOnExit` 在 `ON_PAUSE`/`ON_STOP` 调用，不取消 `activeJob`、不递增 `requestGeneration`）；新增私有 `invalidateInFlight()` 递增 `requestGeneration`、取消 `activeJob` 并中断 `pending`，在 `submitSearch()`、`setMode()`（切模式时）与 `onCleared()` 调用。
- `setMode()` 切模式时显式复位 `isLoading = false, errorMessage = null, measurement = null`。
- `submitSearch()` 在 `viewModelScope.launch` **之前**同步完成 `trimmed.isEmpty()` 与 `parsed.isEmpty`（`"tag:"`）校验（直接置 `isLoading = false, errorMessage = ..., measurement = null`，不闪烁加载圈也不将无效 `"tag:"` 错置 `hasSearched = true`）；对有效请求则在 `viewModelScope.launch` **之前**同步写入 `isLoading = true, errorMessage = null, hasSearched = true, measurement = null`。
- 关键词与 AI 两条协程分支返回前后及 `_uiState.update` 闭包内双重校验 `gen == requestGeneration`，即使面对不配合取消的 `suspendCoroutine` 替身也零旧状态写回。
- 同步更新 `FeatureTimingDrawingTest.staleSameKeywordCannotSupplyANewerResultsFirstDraw`：验证「旧 A 在新 B 未返回前到达不可帮 B 结算绘制」，同时覆盖「B 先返回、A 迟到时 B 不被 A 覆盖且正常绘制结算」。

### 2. 云端进度 409 自愈与防覆写 (`:core-anime` `commonMain` + `PlayerScreen.kt` 生产接线)
- **严格线协议 DTO 与接口兼容（`:core-anime` `commonMain`，零平台 import）**：
  - `SyncApi.kt` 新增全可空、无默认值的 `@Serializable data class WatchProgressSnapshotDto(val profileId: String? = null, val episodeId: Long? = null, val positionMs: Long? = null, val durationMs: Long? = null, val deviceName: String? = null, val version: Long? = null)` 及 `@Serializable data class ProgressConflictResponseDto(val code: String? = null, val message: String? = null, val latest: WatchProgressSnapshotDto? = null)`（位于 `io.github.red060324.kirastream.data.remote`，自动落入 `core-anime/consumer-rules.pro` `data.**$$serializer` 保护，Release R8 `dexdump` 实测验证）。
  - `SyncApi` 以**接口默认方法**新增 `getProgressResult(episodeId, profileId): SyncProgressFetchResult`（`Found`/`NotFound`/`Failure`）与 `upsertProgressResult(episodeId, body): SyncUpsertRawResult`（`Saved`/`Conflict`/`Failure`），保护既有或自定义 `SyncApi` 实现；`KtorSyncApi` 重写两方法：404 返回 `NotFound`，409 先 `bodyAsText()` 反序列化 `ProgressConflictResponseDto` 而不先抛 `RemoteHttpException`，`200..299` 用 `WatchProgressSnapshotDto` 严格解码，全链路重抛 `CancellationException`。
  - `SyncRepository.kt` 新增领域密封类型 `SyncLoadResult`（`Found`/`NotFound`/`Failed`）与 `SyncSaveResult`（`Saved`/`Conflict(latest, missingRowCandidate)`/`Failed`），以接口默认方法新增 `loadProgress(...)`（默认委托 `getProgress`，遇 `null` **必须**返回 `SyncLoadResult.Failed`，严禁返回 `NotFound`）与 `saveProgressWithConflict(...)`（零破坏 `IosAppFacade` 及既有假实现）。
  - `SyncRepositoryImpl.kt` 仅对**请求侧** `profileId` 做归一化（`trim().ifEmpty { "default" }`，对齐 Go `sync_store.go#L35-L42`）。响应快照校验严格要求：`profileId != null && profileId.trim().isNotEmpty() && profileId.trim() == normalizedReqProfile`、`episodeId == requestedEpisodeId`、`version != null && version > 0L`、`positionMs != null && positionMs >= 0L`、`durationMs != null && durationMs >= 0L`。精确零值无行 409（`missingRowCandidate = true`）严格要求：`code == "VERSION_CONFLICT"`、`expectedVersion > 0L` 且 `latest` 全部字段显式非空且精确匹配 Go `domain.WatchProgress{}`（`profileId == "" && episodeId == 0L && positionMs == 0L && durationMs == 0L && deviceName == "" && version == 0L`），拒绝 `{"latest":{}}`、局部零值或非 `VERSION_CONFLICT`；其余异常 409 返回 `Conflict(latest = null, missingRowCandidate = false)`。
- **跨端可复用的纯状态协调器（`:core-anime` `commonMain` `io.github.red060324.kirastream.domain.sync.CloudProgressSyncCoordinator`）**：
  - 按 `(episodeId, profileId)` 实例化，内部以 `Mutex` 串行化 `syncProgress()` 与状态合并，维护 `version: Long`、`conflictRemoteFloorMs: Long` 与 `syncEpoch: Long`（每次 `syncProgress` 完成一次状态更新即递增）。
  - `loadInitial()`：在锁外捕获 `val startEpoch = stateEpoch` 并调用 `repository.loadProgress(episodeId, profileId)`（绝不跨网络 I/O 持锁阻塞定时上报），收到 `Found(remote)` 后进锁仅当 `syncEpoch == startEpoch && remote.version > version` 才更新 `version = remote.version`（既防慢 `GET` 回退高版本，也防 404 复位后被旧 `GET` 倒灌）。
  - `syncProgress(positionMs, durationMs)`（在 `Mutex` 串行保护下）：
    1. 若 `positionMs < conflictRemoteFloorMs`（严格 `<`，`positionMs == conflictRemoteFloorMs` 放行），直接返回 `SkippedBehindRemote`，不发请求。
    2. 发起 `saveProgressWithConflict(..., expectedVersion = attemptVersion)`：
       - `Saved(saved)`：`version = saved.version`、**清零 `conflictRemoteFloorMs = 0L`**（冲突已解决，恢复后续单设备正常回拉同步）、`syncEpoch++`。
       - `Conflict(latest = remote)`（经严格校验的权威快照）：若 `remote.version == attemptVersion` 视为无效重放直接返回不重试；否则直接采纳服务端当前正版本 `version = remote.version`（允许服务端删行重建后的 `5 -> 1` 恢复，不再死锁）、`conflictRemoteFloorMs = max(conflictRemoteFloorMs, remote.positionMs)`、`syncEpoch++`。若 `positionMs < conflictRemoteFloorMs` 本轮止步；若 `positionMs >= conflictRemoteFloorMs` 执行**至多 1 次**受控重试（再遇有效 409 则同样采纳最新 `version` 与 `max` 基准并本轮终止）。
       - `Conflict(latest = null, missingRowCandidate = true)`：调用 `loadProgress(episodeId, profileId)` 核验——(a) 明确 `NotFound`（HTTP 404）：复位 `version = 0L`、`conflictRemoteFloorMs = 0L`、`syncEpoch++` 并执行至多 1 次 `expectedVersion = 0L` 重试；(b) `Found(remote)`：直接采纳 `version = remote.version`、`conflictRemoteFloorMs = max(conflictRemoteFloorMs, remote.positionMs)`、`syncEpoch++`，若 `positionMs >= conflictRemoteFloorMs` 允许至多 1 次重试；(c) `Failed`（网络/5xx）：严禁改动 `version` 与 `conflictRemoteFloorMs`。
       - `Conflict(latest = null, missingRowCandidate = false)` 或 `Failed`：保持状态完全不变。
- **`PlayerScreen.kt` 生产接线（可独立 Compose 回归测试）**：
  - 抽取 `internal @Composable fun PlayerCloudSyncEffect(...)`（由 `PlayerScreen.kt` 直接调用，以 `remember(activeEpisodeId, profileId, syncRepository)` 绑定 `CloudProgressSyncCoordinator`），统一承载初始 `loadInitial()`（纯离线或一起看房间跳过）与每 2 个 5s 周期调用 `positionForSave()` 门控后的 `syncProgress()`，供 Robolectric Compose 测试直接挂载验证真实接线。

### 3. 双域离线冷启恢复与无地址任务解阻
- **音乐域（`:core-music` `MusicOfflineManager.kt` + Android 两处冷读接线）**：
  - `reconciled` 标记 `@kotlin.concurrent.Volatile`；`ensureReconciled()` 在 `withContext(Dispatchers.IO)` 中执行 `reconcileMutex.withLock { reconcileOnStartupLocked() }`，避免 Compose `LaunchedEffect` 在主线程执行同步磁盘 I/O。
  - `reconcileOnStartupLocked()` 将收敛条件从 `RESOLVING || DOWNLOADING` 扩为 `QUEUED || RESOLVING || DOWNLOADING`，继续将所有非 `COMPLETED` 行纳入 `expectedPartNames`、按 `filePort.partLength(it)` 校准 `downloadedBytes` 并保留孤儿 `.part` 清理与 `MusicDomainId` 隔离（完全兼容 iOS/Desktop）。
  - Android 在 `LibraryHubScreen.kt`（`DualDomainOfflineDownloadsTab`）与 `MusicPlayerScreen.kt`（使用 `offlineManager ?: app?.musicOfflineManager`）分别经 `LaunchedEffect(effectiveMusicOfflineManager) { effectiveMusicOfflineManager?.ensureReconciled() }` 触发一次性整理；不改动 `KiraStreamApp.onCreate()`，保 `jsSandboxPort` 冷启及冷读懒加载（`KiraStreamApp.kt#L273-L308`）。
- **番剧域（`AnimeOfflineManager.kt` + `LibraryHubScreen.kt` + `DetailScreen.kt`）**：
  - 新增 `pausedIds = ConcurrentHashMap.newKeySet<String>()`（在 `enqueueEpisodes`/`resume`/`retry`/`remove` 清除）与 `@kotlin.concurrent.Volatile private var reconciled = false` + `reconcileMutex = Mutex()`。
  - **并发安全的同进程请求保留与取消/暂停屏障**：
    - `pause(id)`：先 `ensureReconciled()`，再 `pausedIds.add(id)`，随后 `activeResolveJobs.remove(id)?.cancelAndJoin()`（等解析协程退出），若 `id !in cancelledIds` 再落盘 `PAUSED`（已交接 `DOWNLOADING` 仍调 `gateway.pauseDownload(id)`），**绝不删除 `pendingRequests[id]`**。
    - `onForegroundDataSyncTimeout()`：先 `gateway.pauseAll()`、设 notice，立即在协程中先将全部 `pendingRequests.keys` 加入 `pausedIds`，在 `queueMutex.withLock` 下取消并等待 `workerJob` 与全部 `activeResolveJobs` 停止（杜绝 Ep2 抢跑嗅探），随后单次读取 `store.observeAll(AnimeDomainId).first()` 将 `QUEUED`/`RESOLVING`/`DOWNLOADING` 迁为 `PAUSED`，**绝不删除 `pendingRequests`**。
    - `workerJob` 与失唤醒消除：循环扫描 `pendingRequests` 挑选首个满足 `id !in cancelledIds && id !in pausedIds` 且 Room 状态为 `QUEUED` 的条目；仅当 `id in cancelledIds` 或 Room 行为 `null` / `COMPLETED` / 已交接 Media3（`requestUri.isNotBlank()`）时清理 `pendingRequests[id]`，对 `QUEUED`/`RESOLVING`/`PAUSED`/`FAILED` 一律保留；当本轮未找到可运行 `QUEUED` 项时，进入 `queueMutex.withLock` 二次扫描确认仍无待执行 `QUEUED` 项才把 `workerJob = null` 并 `break`（彻底消除失唤醒竞态）。
    - `resolveAndSubmitSingle`：不误删 `PAUSED`/`FAILED`/`RESOLVING` 的 `pendingRequests`；仅在 `CandidateResult.Found` 确认 `id !in cancelledIds && id !in pausedIds` 后才移除 `pendingRequests[id]`、写 `DOWNLOADING` 并交接 Media3；在嗅探失败与异常分支同样校验 `id !in cancelledIds && id !in pausedIds`（若已被暂停或取消则清理临时清单文件且不覆写 `PAUSED`/已删状态），失败时保留 `pendingRequests[id]` 支持同进程 `retry(id)`。`processNextPendingForTest()` 同步改为挑选首个 `QUEUED` 且未暂停/未取消条目。
  - **零 Media3 唤醒的冷读收敛与界面去死按钮**：
    - `ensureReconciled()` 在 `withContext(Dispatchers.IO)` + `reconcileMutex` 内一次性执行，仅读 `store.observeAll(AnimeDomainId).first()`（**绝不访问 `gateway`**，保 Media3 懒加载），仅将 `requestUri.isBlank()` 且不在 `pendingRequests`/`activeResolveJobs`/`cancelledIds` 中的 `QUEUED`/`RESOLVING`/`PAUSED` 行复核存在性与 `DownloadStatePolicy.canTransition(..., FAILED)` 后迁为 `FAILED`（附可读说明 `ORPHANED_RESOLVE_ERROR_MESSAGE`）。`enqueueEpisodes`/`enqueue`/`pause`/`resume`/`retry`/`remove` 均先过 `ensureReconciled()`；`resume`/`retry` 对无地址无内存请求的孤儿行做兜底收敛。
    - 暴露 `fun canRetryOrResume(item: OfflineDownloadItem): Boolean`（`item.domainId == AnimeDomainId && (decodePayload(item.localRef)?.requestUri?.isNotBlank() == true || pendingRequests.containsKey(item.id))`）。
    - 在 `LibraryHubScreen.kt`（`DualDomainOfflineDownloadsTab`）与 `DetailScreen.kt` 均经 `LaunchedEffect(offlineManager) { offlineManager?.ensureReconciled() }` 触发冷读整理。
    - `LibraryHubScreen.kt` 的 `OfflineDownloadRow` 仅在 `PAUSED`/`FAILED` 且 `!canRetryOrResume` 时隐藏死「继续下载/重试下载」按钮，若 `bgmId > 0L` 则展示紧凑型操作（图标/紧凑按钮，清晰 `contentDescription = "去详情重选"` 兼顾 320dp 窄屏与大字号不挤压标题），若 `bgmId <= 0L` 仅保留「删除」；对已交接 Media3（`requestUri.isNotBlank()`）及同进程保留 `pendingRequests` 的 `PAUSED`/`FAILED` 行完整保留原「继续下载/重试下载」按钮。

### 4. 一起看明确播放意愿与抑制门控 (`WatchPartySyncController.kt`, `PlayerControls.kt`, `PlayerScreen.kt`)
- `WatchPartySyncController.kt`（保留全部既有方法签名与测试兼容）：
  - `onLocalExit()`（置位 `exiting = true`，仅 `reset()` 清除）；`inline fun <T> runProgrammatic(block: () -> T): T`（`try { programmaticDepth++; block() } finally { programmaticDepth-- }`）。
  - `shouldBroadcastLocalEvent(nowMs)`：若 `exiting || programmaticDepth > 0` 返回 `false`，其余沿用既有 `awaitingRemoteSeekReady` 与 `suppressUntilMs`。
  - `onLocalPlayWhenReadyChanged(nowMs, playWhenReady, reasonIsUserRequest, positionMs): String?`、`onLocalReplayFromEnded(nowMs, positionMs = 0L): String?`、`onLocalSeek(nowMs, wantsPlay, targetMs): String?` 三项纯决策方法，分别统一判定门控、更新 `onLocalUserEvent` 并返回待发动作。
- `PlayerControls.kt`：
  - `Player.togglePlayback(onReplayFromEnded: (() -> Unit)? = null)` 在 `playbackState == Player.STATE_ENDED` 时先记录 `val alreadyPlayWhenReady = playWhenReady`，执行 `seekTo(0L); play()`，仅当 `alreadyPlayWhenReady` 为真（即 `onPlayWhenReadyChanged` 不会触发）时调用 `onReplayFromEnded?.invoke()`（避免暂停态到达 `STATE_ENDED` 重播时双发 `"play"`）。
  - `PlayerWindow` 使用 `rememberUpdatedState(onPip)` 与 `rememberUpdatedState(onReplayFromEnded)` 包裹回调供 PiP `BroadcastReceiver` 调用，彻底消除页面内入房后捕获陈旧闭包漏发 `"play"` 的竞态；`VideoControls` 同步透传 `onReplayFromEnded`。
- `PlayerScreen.kt` 生产桥接抽出与重入修复：
  - 抽取 `internal` 生产桥接函数由 `PlayerScreen.kt` 直接调用并供单元测试与模拟器仪器测试直接复用（禁止测试复制监听器体）：`createWatchPartyPlayerListener(...)`、`performWatchPartyExitBack(...)`、`applyProgrammaticMediaLoad(...)`、`resolveWatchPartyRemoteTargetPlaying(...)`、`resolveWatchPartyCreateRoomPlaying(...)` 与 `dispatchWatchPartyReplayFromEnded(...)`。
  - **解决 Media3 1.5.1 `ListenerSet.flushEvents()` 重入**：`onPlayerError` 三处自动回退路径改为 `scope.launch { if (stillSelected()) loadStreamWithMode(...) }` 在 `ListenerSet.flushEvents()` 之外派发，且 `applyProgrammaticMediaLoad` 使用 `watchPartySyncController.runProgrammatic { ... }` 包裹媒体切换并支持在已暂停的一起看房间保持当前播放意愿（不强翻 `playWhenReady = true`）。
  - 远端 `syncEvents` 的 `else` 分支通过 `resolveWatchPartyRemoteTargetPlaying(action, needSeek, playWhenReady, wantsPlay)` 在 `needSeek` 时取 `exoPlayer.playWhenReady`（否则 `exoPlayer.wantsPlay()`），防本地先抵 `STATE_ENDED` 时误将 `refIsPlaying` 置假；`createRoom` 经 `resolveWatchPartyCreateRoomPlaying` 取 `exoPlayer.wantsPlay()`；`onReplayFromEnded` 直接读取 `watchPartyClient.connectedRoomCode.value != null` 再调状态机与 `sendSync`。

## 约束与清理

- **跨端契约所有权**：不修改 SQL schema、Room schema（维持 `v2`）、`docs/api/openapi.yaml`、`packages/shared-types`、Go `services/api` 或 Electron `preload.ts`；`:core-anime` 与 `:core-music` 改动严格保持与 `:core-common` 单向依赖、彼此零依赖及 `commonMain` 零平台 import，且向后兼容 `shared-ios` 与 `desktop-shared`。
- **资源与生命周期**：
  - `SearchViewModel.activeJob` 在新提交、切模式及 `onCleared()` 及时取消；`ON_PAUSE`/`ON_STOP` 仅中断观测计时。
  - `CloudProgressSyncCoordinator` 随 `(activeEpisodeId, profileId)` 切换重建并由 `PlayerCloudSyncEffect` 取消挂起请求，`loadInitial()` 不跨网络 I/O 持锁。
  - `MusicOfflineManager` 与 `AnimeOfflineManager` 的 `ensureReconciled()` 均带 `@Volatile` + `Mutex` 且在 `Dispatchers.IO` 执行一次性整理；不触碰 `KiraStreamApp.onCreate()`，守住 `jsSandboxPort`（`KiraStreamApp.kt#L273-L308`）与 `animeDownloadManager` 懒加载。
  - `WatchPartySyncController` 无后台线程或外部句柄，随 `PlayerScreen` 生命周期销毁；`onPlayerError` 异步回退绑定 `scope` 与 `stillSelected()` 校验，退出即取消。
- **边界错误归一化与 R8 守卫**：HTTP 409 与 404 均在 `:core-anime` `SyncApi`/`SyncRepositoryImpl` 边界归一化为领域密封类型，`CancellationException` 全链路显式重抛；新增 `@Serializable` `WatchProgressSnapshotDto` 与 `ProgressConflictResponseDto` 位于 `io.github.red060324.kirastream.data.remote`，已被 `apps/android/core-anime/consumer-rules.pro` 规则覆盖，Release R8 构建后经 `dexdump` 实测核验。

## 风险与回退

- **可见故障与发现方式**：通过 KMP `commonTest`、Android Robolectric（含真实 `PlayerCloudSyncEffect`、`DetailScreen`、`MusicPlayerScreen`、`LibraryHubScreen` 与 `SearchScreen` 挂载测试）、API 35 模拟器直接调用生产桥接的真 ExoPlayer 仪器回归、以及四端 KMP 编译与 Release R8 `dexdump` 检验发现回归。
- **数据保护底线**：绝不覆写已证实领先的远端云端观看进度；绝不因 5xx/断网或残缺 409 误归零版本号；绝不删除已完成离线媒体、合法 `.part` 断点或跨域 Room 记录；绝不修改用户手动暂停态或擅自启动后台下载。
- **停止与回退**：本变更纯客户端、零迁移、零后端依赖；发现异常可直接 `git revert` 对应合并提交即无损回退。
