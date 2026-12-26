# 实施选择

## 现状和证据

本计划严格承接已通过独立调研复审（`R-1`、`R-3`、`R-4`、`R-5`）与盲审范围复审（`I-1..I-8`，排除未确认延伸 `I-9`）的结论，落地在 `origin/main` `fb218774` 基线（完整保留 PR #74 的开放多 Provider 路由与 Bilibili 内置源隔离契约）：

- **可复用核心**：
  - `:core-music` 的 `AudioResponseGuard`、`DefaultAudioResolutionPipeline`（含 5 分钟失败短缓存与脚本优先级排序）、`CrossPlatformTrackMatcher`、`MusicPreferences`（`PlatformLock` 保护的 `music_*` 独立键集）；
  - Android `:app` 的 `MusicStreamCache`、`MusicPlaybackController` 既有同平台/跨平台自动顺延状态机、`KiraMusicService`、双域隔离 `MusicCoverImage`（绑定 `app.musicImageLoader`）与 `LyricsScrubPolicy`。
- **需隔离或修复的旧行为**：
  - `KiraMusicService.kt#L153-L202` 与 `#L457-L462` 在 `STATE_READY` 零时长校验先 `confirmAudio`、不复位上一曲 `playWhenReady = true`，且 `ServiceBackedMusicPlayerBackend.setPlayWhenReady` 直写 `exoPlayer`；
  - `MusicPlaybackController.kt#L800-L836`（`switchQuality` 提前写偏好与弹成功提示）、`#L947-L961`（`onBackendPlaybackStateChanged`）、`#L1420-L1427`（`STATE_READY` 前提前写 `TrackSourceBinding`）、`#L1643-L1655`（`samplePosition`）；
  - `CrossPlatformTrackMatcher.kt#L77-L125` 对 `durationMs == 0L` 置 `durationGap = 0L`；
  - `MusicPlayerSheets.kt#L241-L370` 平铺混合 5 平台无分组、缺专辑与时长；
  - `MusicPlayerScreen.kt#L171-L355` 根 `Box` 带系统栏 padding、单一卡片封面 + 硬切 `if (showLyrics)`，`MusicCoverImage.kt#L58-L70` 无条件绘制不透明灰底占位；
  - `MusicLyricsView.kt#L212-L360` 前景 `LazyColumn` 拦截侧边空白点击、活跃句切不同 `TextStyle` 缺图形缩放、定位框全程常驻 `76dp` 重阴影框。

## 最小替代与推荐

严格按 `Contract -> Core Engine/Domain -> Adapter -> UI Wiring` 分层并保持“解析换源子域（AC-1 / AC-2 换源）”与“播放页视觉交互子域（AC-2 封面 / AC-3 歌词）”内部解耦：

### 1. 纯函数试听截断策略与跨平台 `0L` 有界降权（`:core-music` `commonMain`）
- **新增 `TrialClipPolicy.kt`**（纯 Kotlin，零平台 import）：
  - 常量：`MIN_EXPECTED_DURATION_MS = 90_000L`、`MAX_TRIAL_CLIP_DURATION_MS = 65_000L`、`MAX_SEVERE_RATIO = 0.45`、`MIN_MISSING_DURATION_MS = 60_000L`。
  - `fun expectedDurationMs(originDurationMs: Long, effectiveDurationMs: Long): Long = effectiveDurationMs.takeIf { it > 0L } ?: originDurationMs.coerceAtLeast(0L)`。
  - `fun isSuspectedTrialClip(expectedDurationMs: Long, actualDurationMs: Long, isOffline: Boolean): Boolean`：
    - 若 `isOffline || expectedDurationMs < MIN_EXPECTED_DURATION_MS || actualDurationMs <= 0L` 返回 `false`；
    - 返回 `actualDurationMs <= MAX_TRIAL_CLIP_DURATION_MS || (actualDurationMs < (expectedDurationMs * MAX_SEVERE_RATIO).toLong() && (expectedDurationMs - actualDurationMs) >= MIN_MISSING_DURATION_MS)`。
- **更新 `CrossPlatformTrackMatcher.kt`**：
  - 保留 `cand.durationMs == 0L` 候选资格（保咪咕可用），且在 `origin.durationMs <= 0L` 时不施加任何降权；
  - 当 `origin.durationMs > 0L && cand.durationMs == 0L` 时：将 `durationGap` 置为 `Long.MAX_VALUE`（消除 `0L` 在 `.thenBy { it.durationGap }` 占优的平局缺陷），并施加**有界未知时长扣分** `UNVERIFIED_DURATION_PENALTY = 16`（严格小于精确标题与子串匹配 `100 - 60 = 40` 分档差）；
  - 保持主排序键 `compareByDescending<Scored> { it.score }.thenBy { it.durationGap }`：同质量精确匹配下任何在 ±15s 容差内的已验证完整时长候选（含 `durationBonus = 0` 的 15s 边界 `KW(298s)`）均以至少 `+16` 分严格排在 `MG(0L)` 之前，同时精确匹配的 `MG(0L)` 绝不会被子串异曲（如 `"晴天娃娃"`）反超。
- **扩展 `MusicPreferences`**（`MusicPorts.kt`）：
  - 新增第 10 键 `KEY_FULL_SCREEN_COVER_ENABLED = "music_full_screen_cover_enabled"`、`isFullScreenCoverEnabled(): Boolean`（默认 `false`）、`setFullScreenCoverEnabled(enabled: Boolean)`，并纳入 `ALL_KEYS`（10 键与 25 旧键零交集，不改 Room `v2`）。
  - **严格遵循 `Scope-Digest`**：不向 `AudioResolutionPipeline` 新增任何未授权接口（不加解绑与近期失败查询方法）。

### 2. Android 播控与服务零漏音试听拦截（`:app` `data/music`）
- **向后兼容扩展 `MusicPlayerBackend`**：
  - 保持既有 6 参抽象 `fun playMedia(...)` 签名**完全不变**（6 个既有测试桩零修改零破坏）；
  - 新增带默认委托实现的 7 参重载：
    `fun playMedia(track: AudioTrack, uri: String, headers: Map<String, String>, customCacheKey: String?, isOfflineLocalFile: Boolean, startPositionMs: Long = 0L, expectedDurationMs: Long) = playMedia(track, uri, headers, customCacheKey, isOfflineLocalFile, startPositionMs)`；
  - `ServiceBackedMusicPlayerBackend` 与新试听单测桩覆写 7 参重载。
- **`KiraMusicService` 一次性试听闸门与 `C.TIME_UNSET` 延迟确认**：
  - 增加状态字段 `trialGatePending: Boolean` 与 `audioConfirmed: Boolean`（在 `stopMedia()` 清零）；
  - 在 `playResolvedSource(..., expectedDurationMs)` 中，于 `player.setMediaSource(...)` / `player.prepare()` **之前**计算 `val needsGate = !isOfflineLocalFile && expectedDurationMs >= TrialClipPolicy.MIN_EXPECTED_DURATION_MS`，显式复位 `trialGatePending = needsGate`、`audioConfirmed = false` 与 **`player.playWhenReady = !needsGate`**（彻底清除前曲或 `switchQuality` 残留的 `playWhenReady = true`）；
  - `ServiceBackedMusicPlayerBackend.setPlayWhenReady(play)` 委托 `service.setPlayWhenReady(play)`：当 `play && trialGatePending` 时不提前改写 `exoPlayer.playWhenReady = true`，防止缓冲期暂停/恢复绕过闸门；
  - 抽取 `internal` 就绪校验入口供 `Player.Listener` 在 `onPlaybackStateChanged(STATE_READY / STATE_ENDED)` 与 `onTimelineChanged` 调用：
    1. 若 `player.duration > 0L` 且 `TrialClipPolicy.isSuspectedTrialClip(expectedDurationMs, player.duration, isOfflineLocalFile)`：跳过 `confirmAudio`，调用 `cache?.invalidate(customCacheKey)`，立即 `stopMedia()`（零漏音、阻断 `STATE_ENDED` 误切歌），回调 `controller.onBackendTrialClipDetected(instance, player.duration)`；
    2. 若 `player.duration > 0L` 且为合法完整时长：若 `!audioConfirmed && customCacheKey != null && player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)` 则调用 `cache?.confirmAudio(customCacheKey)` 并置 `audioConfirmed = true`；若 `trialGatePending` 为真，则置 `trialGatePending = false`（一次性闩锁）并仅在 `controller.acceptsStart(instance)` 时设 `player.playWhenReady = true`；
    3. 若首帧 `STATE_READY` 遇 `player.duration <= 0L`（无头分块流 `C.TIME_UNSET`）：置 `trialGatePending = false` 并在 `controller.acceptsStart(instance)` 时放行播放防死锁，但**暂不 `confirmAudio`**，等待 `onTimelineChanged` / 后续回调首次产出 `player.duration > 0L` 时再执行步骤 1 或步骤 2。
- **`MusicPlaybackController` 试听处置、延迟单曲绑定与 `PendingQualitySwitch` 回落**：
  - 保存不可变 `currentExpectedDurationMs = TrialClipPolicy.expectedDurationMs(originTrack.durationMs, playbackTrack.durationMs)`，禁止从可变 `state.durationMs` 反推预期时长；
  - 在 `onBackendTrialClipDetected(instance, actualDurationMs)`、`onBackendPlaybackStateChanged`（位于 `if (ended) onTrackEnded()` 之前，拦截 `startPositionMs >= 60s` 直达 `STATE_ENDED`）以及 `samplePosition()` 首次拿到有效 `dur > 0L` 时统一走 `handleTrialClipDetected(instance, actualDurationMs)`；
  - `handleTrialClipDetected` 强制守卫 `instance == cur.instance && prepared && !cur.isOfflinePlayback`：
    - 若 `!wantsPlayback`（缓冲期用户已暂停）：驱逐流缓存与直链、停播、清零 `pendingTrackBinding` 与 `pendingQualitySwitch`（恢复 `activeQuality`），**绝不自动顺延或起播**；
  - **延迟提交 `TrackSourceBinding`**：移除 `playAtIndex` 在 `start()` 前对 `resolutionPipeline.recordTrackBinding(...)` 的提前写入，改为仅对 `track.key.providerId == SourceProviderId.LX_SCRIPT` 暂存 `pendingTrackBinding(targetInstance, trackKey, scriptId, scriptVersion)`，仅在首次确认非试听播放（`onBackendPlaybackStateChanged` 收到非试听有效时长或 `onBackendIsPlayingChanged(true)`）时一次性提交并清零；命中试听、非 LX 曲目或出错均不写入，确保试听脚本与非 LX 曲目绝不污染持久化绑定。
  - **`PendingQualitySwitch` 完整回落闭环**：
    - 保存 `PendingQualitySwitch(targetInstance, originalQuality, targetQuality, positionMs, originTrack, effectiveTrack, pinnedId, pinnedVersion, manualOverrideScriptId, fallbackScriptName)`；若缓冲期内重复 `switchQuality`，保留已验证的 `originalQuality`（或忽略重入）；
    - 移除 `switchQuality()` 中 `start()` 前的 `preferences.setPreferredQuality(...)` 与 `start()` 后的 `emitNotice("已切换至 ...")`，统一延迟至首次确认非试听播放时一次性写入偏好并弹出 `"已切换至 ${targetQuality.shortBadge}"`，同时清零 `pendingQualitySwitch`（同时兼容仅回调 `onBackendIsPlayingChanged(true)` 的既有测试桩）；
    - 在 `handleTrialClipDetected` 与 `onBackendError` 命中 `pendingQualitySwitch?.targetInstance == cur.instance` 时：先立即清零 `pendingQualitySwitch`（杜绝循环回落）、仅调用 `sources.invalidate(failedSelection.identity)` **绝不调用 `reportStreamFailure`**（不连坐拉黑原音质脚本）；若 `wantsPlayback` 为真，按原 `(effectiveTrack, pinnedId, pinnedVersion, originalQuality, positionMs)` 执行**受限同源回落**（复用缓存或同源重解析，绝不跨平台换歌，回落失败则停播报错）并弹出对应轻提示（「切换音质失败（疑似试听片段），已保持 xx」或「切换音质失败，保持当前音质」）；
    - `playAtIndex` / `clearSession` / `fail` 均同步清零 `pendingQualitySwitch` 与 `pendingTrackBinding`。
  - **普通在线起播命中试听**：驱逐 `failedSelection.identity`（清 `StreamLinks` + `MusicStreamCache`）并 `reportStreamFailure` 写入 5 分钟失败短缓存；若 `cur.currentTrack?.key?.providerId == SourceProviderId.LX_SCRIPT && cur.manualOverrideScriptId == null && resolutionPipeline.isAutoFallbackEnabled()`，将 `(effectiveTrack.key.serialized to failedId)` 加入 `attemptedPairs` 并顺延下一同平台/跨平台候选（沿用 `MAX_CROSS_PLATFORM_CANDIDATES = 3` 有界终止）；若关顺延、手动锁源或非 LX 曲目（如 Bilibili），停播并 `fail(MusicError.NetworkFailure(userMessage = "疑似仅返回试听片段（${formatTrackDuration(actualDurationMs)}），请手动换源"))`。

### 3. 全屏封面双模式、五平台分栏手动换源与两阶段歌词交互（`:app` `ui/music`）
- **全屏封面双模式 & 边到边布局（`MusicPlayerScreen.kt`、`MusicCoverImage.kt`）**：
  - `MusicCoverImage` 新增向后兼容可选参数 `showPlaceholder: Boolean = true`（所有既有调用保持 `true`）；当 `showPlaceholder == false` 时，不渲染不透明 `surfaceContainerHigh` 底色与居中 `MusicNote` 图标，加载中或失败时保持透明透出底层渐变；
  - `MusicPlayerScreen` 增加可选参数 `preferences: MusicPreferences? = null`（内部回退 `app?.musicPreferences`），兼容 `KiraNavGraph.kt` 与既有单测；
  - 右上「更多」菜单新增封面模式切换项（`testTag("music_player_cover_mode_toggle")`，文案随当前态展示「切换为全屏封面」/「切换为经典封面」），切换即时写入 `effectivePrefs?.setFullScreenCoverEnabled(...)`；
  - 将 `.statusBarsPadding().navigationBarsPadding()` 下移至前景内容 `Column`，根 `Box` 全屏铺满 `bgGradient`；在全屏封面模式下：
    - 仅当 `!track?.coverUrl.isNullOrBlank()` 时挂载 `matchParentSize()` 的 `MusicCoverImage(shape = RectangleShape, showPlaceholder = false)`（`testTag("music_player_fullscreen_cover")`，严格走 `app.musicImageLoader`、零裸 `AsyncImage`）；空封面直接透出 `bgGradient`；
    - 叠加 `matchParentSize()` 统一暗色垂直渐变遮罩（`testTag("music_player_fullscreen_scrim")`），切入歌词态时通过 `animateFloatAsState` 平滑加深暗色遮罩（跨全部 API 26–35+ 一致，不使用 `Modifier.blur`）；
  - 中部封面↔歌词舞台改用 `AnimatedContent(targetState = showLyrics, transitionSpec = fadeIn + scaleIn togetherWith fadeOut + scaleOut)`：封面分支使用 `Modifier.fillMaxSize().clickable(enabled = !showLyrics, ...) { showLyrics = true }.testTag("music_player_cover_stage")`，经典模式下内嵌 `testTag("music_player_classic_cover")` 正方形圆角封面，全屏模式下保持透明满舞台点击热区。
- **五平台分栏「手动换源」重构（`MusicPlayerSheets.kt`）**：
  - 签名向后兼容扩展：`activeScriptId: String? = null`、`manualOverrideScriptId: String? = null`、`fallbackPlaybackTrack: AudioTrack? = null`、`hasPlaybackError: Boolean = false`；
  - 顶部保留同平台已装脚本区：仅当 `fallbackPlaybackTrack == null && script.id == activeScriptId` 时标「当前生效」，`script.id == manualOverrideScriptId` 标「手动锁定」，其余兼容标「当前默认」；
  - 下方 5 平台水平 Tab（`MusicPlatform.entries`），状态均以 `remember(currentTrack.key)` 隔离防切歌串台：
    - 确定性默认 Tab 优先级：① `fallbackPlaybackTrack?.platform` 有支持脚本 → 预选该替播平台；② 否则若 `hasPlaybackError` 或原平台无支持脚本（含 `currentTrack.platform == null` 的非五平台曲目如 Bilibili，自动隐藏顶部同平台脚本区并安全预选首个有脚本五平台） → 预选 `MusicPlatform.entries` 中首个有支持脚本的非原平台；③ 否则（原平台正常且有脚本，或无任何他平台有支持脚本）→ 预选 `currentTrack.platform ?: MusicPlatform.WY`；
    - 各 Tab 标示本机脚本可用状态；按选中 Tab 调用 `catalogService.searchPlatformPage(selectedPlatform, query, page = 1, limit = 10)`，仅在 `result.error == null` 时缓存该平台结果（来回切 Tab 零重复请求），失败展示脱敏错误与单 Tab 原地「重试」按钮，协程取消在 `finally` 复位加载态；
    - 候选行展示 `MusicCoverImage`、歌名、歌手、专辑名与 `formatTrackDuration(durationMs)`（`<= 0L` 显 `--:--`）；仅当 `track.key == currentTrack.key` 时禁用点击并标「当前曲目」（不禁用 `fallbackPlaybackTrack.key`）；
  - 严守 `I-9` 非目标边界：不包含可编辑搜索词框、「近期失败」徽标或「恢复自动换源」按钮。
- **歌词侧边点击、活跃句纯图形放大与网易云两阶段定位条（`MusicLyricsView.kt`、`LyricsScrubPolicy.kt`）**：
  - **图层顺序严格分层**（底→顶，确保细线/底条不横穿正文、前景按钮不挡中间滚动与点击）：
    1. 底层：`lyrics_blank_tap_area`；
    2. 背景居中定位层：阶段 1 渲染 `0.75.dp` 极淡水平参考线（`testTag("lyrics_scrub_hairline")`，无阴影框）；阶段 2 淡入更浅（`alpha ~0.07f`、无硬描边）、更窄（左右 `16.dp` 外边距）、更紧凑（单行 `48.dp` / 双语自适应约 `60.dp`）高亮底条（`testTag("lyrics_scrub_settled_pill")`）；
    3. 中层：`LazyColumn`（附加 `pointerInput(Unit) { detectTapGestures { ... } }` 并以 `rememberUpdatedState` 读取 `isScrubbing` 与 `onToggleBackToCover`，静置态回封面、定位态仅收起定位条）；
    4. 前景左右交互层：整体定位态挂载 `testTag("lyrics_scrub_bar")` 的不拦中区 `Row`，仅左侧 `lyrics_scrub_time_btn` 与右侧 `lyrics_scrub_play_btn` 消费点击，中间 `Spacer(weight(1f))` 透传手势给 `LazyColumn`。
  - **统一基础排版 + 纯图形缩放放大**：所有同步歌词正文统一固定 `TextStyle`（避免切换字号/字重导致折行重排抖动），通过 `animateFloatAsState(if (isActive) 1.12f else if (isFocusedInScrub) 1.04f else 1.0f)` 驱动 `graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin.Center }` 与 `animateColorAsState` 颜色渐变，同时预留水平内边距确保 `1.12f` 放大在 320dp 窄屏与 `1.3x` 大字号下不超出列表左右边界；每行暴露只读语义属性 `LyricScaleSemanticsKey` 供单测验证过渡中间帧与稳态缩放值。
  - **两阶段纯函数状态**：`LyricsScrubPolicy.scrubStage(isScrubbing, isDragging, isScrollInProgress)` 返回 `HIDDEN` / `SCROLLING_HAIRLINE` / `SETTLED_PILL`。

## 约束与清理

- **跨端契约与持久化**：不修改 SQLite/Room `kira_local.db`（保持 `v2`）、不修改 Go API / OpenAPI / Electron IPC / `apps/ios` SwiftUI 与 `:core-music` 共享 `MusicPlaybackController`；`MusicPreferences` 新增第 10 个布尔键 `music_full_screen_cover_enabled`（默认 `false`，与 25 旧键零交集，无新 `@Serializable` 类）。
- **资源生命周期与取消**：
  - `KiraMusicService` 拦截试听时先 `cache?.invalidate(customCacheKey)` + `stopMedia()` 并清零 `trialGatePending`/`audioConfirmed`；
  - `playAtIndex`/`clearSession`/`fail` 同步清零 `pendingQualitySwitch` 与 `pendingTrackBinding`；
  - `ManualSourceSwitchSheet` 关闭或 `currentTrack.key` 变化时，旧协程自动取消并在 `finally` 复位加载态；
  - 全屏封面与换源列表封面 100% 走 `MusicCoverImage`（`app.musicImageLoader`），绝不写番剧盘缓存。
- **合规与边界**：零内嵌第三方 `.js`、零 `test-only` 分支、零 `@Suppress`/`//nolint`、零跨工作树操作（绝不触碰 `m2-core-music`）。

## 风险与回退

- **故障可观测性**：试听拦截、切音质回落与全源耗尽均向用户呈现清晰脱敏文案（附实测时长如 `01:00`），流缓存与偏好落盘均有确定性单测断言。
- **不可损数据**：用户红心、本地/导入歌单、离线下载音频文件、已安装音源脚本、既有 9 项音乐偏好与 25 项番剧/应用设置绝不可损坏或丢失。
- **回退策略**：
  - `TrialClipPolicy` 为独立纯函数，且已有 `< 90s` 与 `0L` 双重安全下限，极易单点调整；
  - 全屏封面默认关闭（`false`），用户可一键切回经典封面；
  - 两阶段定位条保持全部 seek、暂停恢复播放与 3 秒自动收起语义兼容。
