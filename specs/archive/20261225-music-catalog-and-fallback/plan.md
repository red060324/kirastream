# 实施选择

## 现状和证据

关联 [research.md](research.md) 已验证结论 `R-1`–`R-5` 及证据 `E-1`–`E-14`：

- **可复用部分**：
  - `:core-music` 已有 `MusicCatalogPlatform` / `MusicCatalogService`、五平台适配器、`DefaultAudioResolutionPipeline`（含 5 分钟失败短缓存、`TrackSourceBinding` 200 条 LRU、`Base64(SHA-256)` 版本哈希）、`AudioResponseGuard`、`MusicPreferences`（9 键隔离与 `PlatformLock`）。
  - `:app` 已有 `SearchViewModel` 的 `NavBackStackEntry` 绑定范式（`KiraNavGraph.kt#L591`）、`MusicStreamCache`、`MusicSourceSession`、`MusicPlaybackController` 的 `NoticeEvent` 轻提示与代次防串台机制。
- **应隔离的旧行为**：
  - 既有 5 个测试文件中 10 处 `MusicCatalogPlatform` 桩实现及并行工作树 `m2-core-music` 的新平台实现（绝不可修改原 2 参抽象方法签名）。
  - `MusicOfflineManager` 离线下载严格不跨源替换、`MusicServiceAndControllerTest` 关闭自动顺延时的 403 不换源断言、`MusicDiscoverRefreshTest` 的单卡桩刷新/空态清旧卡断言、`M25PlaybackStreamAndQueueTest#L329` 全源失败返回 `MusicError.NetworkFailure`。

## 最小替代与推荐

### 1. 目录分页契约与五平台实现（`R-1`、`R-2`）

- **接口兼容方案（推荐）**：`MusicCatalogPlatform` 保留 `searchTracks(query: String, limit: Int = 25)` 与 `fetchDiscoverPlaylists(limit: Int = 18)` 抽象方法不变，新增两个不带默认值的默认委托重载（零 Kotlin 重载歧义、零破坏既有 10 处测试桩与并行 `m2-core-music`）：
  - `suspend fun searchTracks(query: String, limit: Int = 25, page: Int): List<AudioTrack> = if (page <= 1) searchTracks(query, limit) else emptyList()`
  - `suspend fun fetchDiscoverPlaylists(limit: Int = 18, page: Int): List<MusicDiscoverPlaylist> = fetchDiscoverPlaylists(limit)`
  - `MusicCatalogService` 新增 `searchPlatformPage(platform, query, page = 1, limit = 20): MusicSearchResult`（结果按 `track.key.serialized` 去重，防上游单页重复 ID 致 `LazyColumn` 崩溃；同步对 `searchAcrossPlatforms` 首页结果去重）与 `fetchDiscoverPlaylists(platform, limit = 18, page = 1)`（原单参/双参调用默认 `page = 1`）。
- **五平台分页参数**：
  - 搜索（`safePage = page.coerceAtLeast(1)`，`safeLimit = limit.coerceIn(1, 50)`）：WY `offset=(safePage-1)*safeLimit`、TX `page_num=safePage`、KW `pn=safePage-1`、KG `page=safePage`、MG `pageNo=safePage`。
  - 发现（`safePage = page.coerceAtLeast(1)`，`safeLimit = limit.coerceIn(1, 30)`）：WY `offset=(safePage-1)*safeLimit`、TX `sin=(safePage-1)*safeLimit`、KW `pn=safePage`、KG `page=$safePage`（截取 `take(safeLimit)`，接受服务端 30/页间隔不引入额外有状态缓冲）、MG 采集单次响应去重全集（上限 300 条防内存膨胀），**先**校验 `if (topContents.isNotEmpty() && all.isEmpty()) invalidDiscover()`，**再**按 `fromIndex = (safePage - 1) * safeLimit` 切片，越界直接返回 `emptyList()`。
- **发现页 `MusicHubScreen` 状态机**：
  - 每平台维护 `DiscoverPlatformState(items, page, hasMore, isLoadingMore, loadMoreError, pendingRefreshPage)`，统一常量 `DISCOVER_PAGE_SIZE = 18`、`MAX_DISCOVER_PAGE = 10`（顶部刷新与触底加载共享该页码上限）。
  - 仅当本次页返回 `items.size >= DISCOVER_PAGE_SIZE` 且 `page < MAX_DISCOVER_PAGE`（触底时还要求去重后新增条数 `> 0`）时 `hasMore = true`（确保 1 卡桩 `hasMore = false` 绝不误触发触底）。
  - **顶部刷新与 18 整数倍尾页回卷**：
    - 刷新失败点击「刷新失败，显示上次结果 · 点击重试」时，精准重发 `pendingRefreshPage`（不跳过页码也不回退第 1 页）。
    - 正常点击顶部刷新：若 `state.hasMore && state.page < MAX_DISCOVER_PAGE` 则请求 `targetPage = state.page + 1`；否则 `targetPage = 1`。
    - 若 `targetPage > 1` 真实返回 `emptyList()`（即平台总数恰为 18 整数倍的尾页越界），自动回卷请求一次 `page = 1` 并替换为第 1 页歌单（仅当 `page == 1` 返回 `emptyList()` 时严格清空旧卡显示「暂无推荐歌单」并置 `hasMore = false, page = 1`，100% 兼容 `MusicDiscoverRefreshTest`）。
  - **触底加载更多与显式取消**：持有显式 `loadMoreJob: Job?`，在切换平台、切换榜单 Tab 或触发顶部刷新时**立即取消 `loadMoreJob` 并复位 `isLoadingMore = false`**（防止切回原平台永久锁死）；`LazyVerticalGrid` 距末项 `<= 4` 且 `hasMore && !isLoading && !isLoadingMore && loadMoreError == null` 时加载 `page + 1`，按 ID 去重追加，返回空或新增为 0 或达 `MAX_DISCOVER_PAGE` 置 `hasMore = false`，失败保留旧卡在底部显示可点击重试项。

### 2. 搜索分页与 `MusicSearchViewModel`（`R-2`、`R-3`）

- 将搜索状态机抽为协程作用域注入的 `MusicSearchStateHolder(catalogService, scope)`，再由 `MusicSearchViewModel`（以 `viewModelScope` 托管，出栈 `onCleared()` 自动取消全部请求）持有；`MusicSearchScreen` 的 `viewModel == null` 独立单测降级路径使用 `rememberCoroutineScope()` 构造 `MusicSearchStateHolder`，彻底消除未托管 `ViewModel` 协程泄漏。
- 在 `KiraNavGraph.kt` 将 `composable("music_search")` 接线提炼为 `internal fun NavGraphBuilder.musicSearchRoute(...)`（通过 `viewModel(factory = MusicSearchViewModel.factory(app.musicCatalogService))` 绑定至 `music_search` 的 `NavBackStackEntry`），供真实应用与 `V-4.a` 导航测试共用，消除路由漏接盲区。
- 状态模型严格单一真源（移除旧 `MusicSearchScreen` 中冗余的 `rememberSaveable` `query`/`selectedPlatform`）：`MusicSearchUiState(inputQuery, committedQuery, selectedPlatform, isInitialSearching, platforms: Map<MusicPlatform, PlatformSearchState>)`，其中 `PlatformSearchState(tracks, page, hasMore, isLoadingMore, error, loadMoreError, scrollIndex, scrollOffset)`。
  - `loadNextPage(platform)` 严格使用 `committedQuery`（改输入框未提交绝不错拼新词），每次新搜索递增 `searchGeneration` 丢弃迟到响应与旧词翻页，每平台以 `isLoadingMore` 防连滑重入，首页与翻页均按 `track.key.serialized` 去重；返回空、新增为 0 或单页 `< 20` 置 `hasMore = false`。
  - 通过 `prefillQuery` 进入搜索后仅消费一次，往返 `music_player` 不重复触发首搜；在 `MusicSearchScreen` 监听 `installedScripts` 与 `resolutionPipeline.observeSourceChanges()`，音源配置变动（如去 `music_sources` 开启自动顺延）返回后自动清除过时的不支持提示条。

### 3. 全量播放失败自动换源与方案 B 跨平台换源（`R-4`、`R-5`）

- **纯函数核心下沉 `:core-music` `commonMain`（零 `java.*`/`android.*` import）**：
  - 新增无状态纯对象 `CrossPlatformTrackMatcher`：
    - 全半角转换与大小写归一化仅采用纯 Kotlin 字符运算（如 `'\uFF01'..'\uFF5E'` 减 `0xFEE0`、`'\u3000'` 转 `' '`）。
    - **差分修饰词过滤（防英文误杀）**：ASCII 敏感变体词（`dj`/`remix`/`cover`/`live`/`instrumental`/`karaoke`）在去空白前按词边界正则 `Regex("""(?<![a-z0-9])(dj|remix|cover|live|instrumental|karaoke)(?![a-z0-9])""")` 判定（确保 `"Alive"`/`"Olive"`/`"Discovery"`/`"Undercover"` 绝不误拒），CJK 变体词（`伴奏`/`纯音乐`/`翻唱`/`铃声`/`现场`）直接子串判定；**仅当原曲标题不含某变体词、而候选标题包含时才拒收**。
    - **全平台歌手分词**：按 `Regex("""[/、,&，;|]+""")` 拆分词元并做归一化交集判定（兼容 WY/TX/KW/KG/MG 全部多歌手分隔符）。
    - **时长护栏与有界排序**：排除同平台候选、空白主标题并按 `track.key.serialized` 去重；当原曲与候选 `durationMs` 均 `> 0` 且 `abs(cand.durationMs - orig.durationMs) > 15_000L` 时拒收（单边为 `0` 放行）；按「标题精确匹配 + 歌手全命中 + 时长最接近」降序截取前 `MAX_CROSS_PLATFORM_CANDIDATES = 3` 条。
  - 更新 `DefaultAudioResolutionPipeline.canPlayTrack(track)`：当 `isAutoFallbackEnabled() == true` 且 `scripts.any { it.supportedPlatformCodes.isNotEmpty() }` 时返回 `true`（仅装空平台脚本返回 `false`）；关闭自动顺延时严格保持原逻辑（主源支持平台或该曲存在有效同平台单曲绑定）。
- **白名单错误分类与快速恢复（`KiraMusicService` & `MusicSourceSession`）**：
  - `KiraMusicService.onPlayerError(error)` 采用显式**白名单**判定 `sourceError`：仅当异常 `cause` 链含 `MusicStreamHttpException` / `MusicStreamNonAudioException` / `MusicStreamVersionException` / `MusicHoleException` / `IOException`，或 `error.errorCode` 落在 `2000..2999`（IO）、`3000..3999`（Parsing）、`4001..4005`（Decoding）时为 `sourceError = true`；其余全部为 `sourceError = false`（涵盖 `4006` `DECODING_RESOURCES_RECLAIMED`、`5000..5999` 全部 `AUDIO_TRACK_*` 含 offload `5003`/`5004`、`6000..6999` 全部 `DRM_*`、`1000..1999` 运行时错误）。
  - `ServiceBackedMusicPlayerBackend` 服务绑定失败（`KiraMusicService.kt#L411`）显式调用 `onBackendError(sourceError = false)`。
  - `KiraMusicService.loadErrorHandlingPolicy()`：对 `MusicStreamNonAudioException`、`MusicStreamVersionException`、`MusicHoleException` 及 `MusicStreamHttpException(400..599)`（穿透 `cause` 链）返回 `C.TIME_UNSET` 零退避；其他 IO 异常在 `errorCount >= 2` 时返回 `C.TIME_UNSET`（即 `errorCount == 1` 允许 1 次重试、`errorCount == 2` 停止重试）。
  - `MusicSourceSession` 新增 `invalidate(identity: String)`，同步执行 `links.remove(identity)` 与 `cache?.invoke()?.invalidate(identity)`。
- **控制器全状态机与全部身份耦合收口（`MusicPlaybackController` & `KiraStreamApp`）**：
  - 构造器新增两个可选默认参数：`internal val catalogService: MusicCatalogService? = null`（`KiraStreamApp` 显式注入 `musicCatalogService`）与 `private val crossPlatformSearchTimeoutMs: Long = DEFAULT_CROSS_PLATFORM_SEARCH_TIMEOUT_MS`（默认 `5_000L`，测试可注入 `150L` 做无抖动确定性超时测试）。
  - `MusicPlaybackUiState` 新增 `val fallbackPlaybackTrack: AudioTrack? = null`、`val fallbackScriptName: String? = null` 及 `val effectivePlaybackTrack: AudioTrack? get() = fallbackPlaybackTrack ?: currentTrack`（切歌、清空会话、手动 `switchCurrentTrackScript` / `switchCurrentTrackCandidate`、错误态手动 `retryCurrentTrack` 均清零）。
  - 控制器维护当前播放轮次上下文：`currentAttemptedPairs: MutableSet<Pair<String, String>>`（`trackKey.serialized to scriptId`）、`currentAttemptedCrossTrackKeys: MutableSet<String>`、`currentCrossPlatformCandidates: List<AudioTrack>?`（单轮最多检索 1 次，截断上限 `<= 3`）、`lastFailureError: MusicError?`。
  - **双曲签名 `start(originTrack, playbackTrack = originTrack, stream, source, position, manualOverrideScriptId)`**：
    - `backend.playMedia` 恒传 `originTrack`（维持 `KiraMusicService` `mediaId` 与系统通知元数据归属原曲），而 `customCacheKey = source?.identity` 与 `lastCacheKey` 均基于 `playbackTrack` 生成，`_state` 显式写入 `fallbackPlaybackTrack = playbackTrack.takeIf { it.key != originTrack.key }`、`fallbackScriptName = source?.scriptName?.takeIf { playbackTrack.key != originTrack.key }`，并在 `playbackTrack.durationMs > 0` 时更新 `durationMs`。
  - **`onBackendError(httpCode, versionChanged, nonAudio, sourceError = true)` 决策顺序**：
    1. `!wantsPlayback || cur.isOfflinePlayback || !cur.hasActiveTrack` → 按原逻辑忽略/报错。
    2. `!sourceError` → 取消 `resolveJob`，**绝不清 `sources.links` 与 `MusicStreamCache`、绝不写失败短缓存、绝不换源**，直接 `fail(MusicError.Unexpected("音频播放异常，请重试"))`。
    3. `expired || versionChanged` 且 `!refreshing` → 执行既有 1 次同源刷新（`recovery = true`），**完整透传 `fallbackPlaybackTrack`、`currentAttemptedPairs`、`currentAttemptedCrossTrackKeys`、`currentCrossPlatformCandidates` 与 `lastFailureError`**，杜绝刷新再败回跳循环。
    4. 其余上游源错误（含 `nonAudio`、非过期 4xx/5xx、IO/解码错、二次 `expired`/`versionChanged`）：调用 `sources.invalidate(failedSelection.identity)`，上报 `reportStreamFailure(effectiveTrack.key, ref.id, ref.version, nonAudio)`，记录真实 `lastFailureError`；若 `cur.manualOverrideScriptId == null && resolutionPipeline.isAutoFallbackEnabled()`，将 `(effectiveTrack.key.serialized, failedId)` 加入 `attemptedPairs` 并重入 `playAtIndex`（透传全部本轮已试上下文与 `currentCrossPlatformCandidates`）；否则按真实错误 `fail(...)`（保持 `MusicError.NetworkFailure` 类型）。
  - **`playAtIndex` 统一顺延与全部耦合点**：
    1. 保留同曲恢复/顺延重入时已成功加载的原曲歌词（`sameOrigin && cur.lyrics != null` 不闪白重拉）。
    2. `pinnedScriptId != null` 解析期失败：若 `manualOverrideScriptId == null && resolutionPipeline.isAutoFallbackEnabled()`，当 `selectPinned` 因 `NoActiveScript`（脚本被删或版本由 `v1` 升级为 `v2`）失败时**不**报失败也不加入 `attemptedPairs`，直接落入 `planSelections` 让新版健康脚本参与；若为 `resolve` 失败或 `UnsupportedPlatform`/`UnsupportedQuality`，则报失败并加入 `attemptedPairs` 后落入顺延循环。
    3. `retryCurrentTrack()` 严格禁止把跨平台 `activeScriptId` 作为 `originTrack` 的 `pinnedScriptId`：当 `!prepared && cur.error == null && cur.manualOverrideScriptId == null && cur.fallbackPlaybackTrack != null`（服务分离恢复）时，连同 `fallbackPlaybackTrack` 一并恢复；当 `cur.error != null`（用户错误态手动重试）时，清零 `fallbackPlaybackTrack`、`currentCrossPlatformCandidates` 与已试集合从 `originTrack` 全新开始。
    4. `REPEAT_ONE` 无缓存循环重入时：若已在跨平台替播态，沿用 `effectivePlaybackTrack` 从 `0L` 重播且 `suppressFallbackNotice = true` 不重复弹切换轻提示。
    5. 跨平台兜底（同平台候选耗尽或 `UnsupportedPlatform`，且 `manualOverrideScriptId == null && resolutionPipeline.isAutoFallbackEnabled() && catalogService != null`）：
       - 若 `currentCrossPlatformCandidates == null`（本轮尚未检索）：计算 `targetPlatforms = resolutionPipeline.effectiveSupportedPlatforms() - originTrack.key.sourceCode`；若非空则发轻量过渡提示 `"原平台暂不可用，正在尝试其他平台…"`，在 `withContext(Dispatchers.IO)` + `withTimeoutOrNull(crossPlatformSearchTimeoutMs)` 内并发检索（每平台上限 5 条）并经 `CrossPlatformTrackMatcher.rankCandidates(originTrack, ...)` 过滤截断至最多 3 条存入 `currentCrossPlatformCandidates`（外层取消的 `CancellationException` 严格重抛不吞、不污染失败缓存；超时标记 `crossSearchTimedOut = true`）。
       - 遍历 `currentCrossPlatformCandidates` 中未在 `attemptedCrossTrackKeys` 的候选（强制累计跨平台尝试数 `<= 3`），对每个候选解析其平台健康脚本（按 `(candTrack.key.serialized, scriptId)` 排除已试组合）；命中后校验 `effectiveStartPos = if (candTrack.durationMs > 0 && startPositionMs >= candTrack.durationMs - 3_000L) 0L else startPositionMs`，调用双曲 `start(originTrack, candTrack, ...)`，**绝不**写 `recordTrackBinding`，非循环重播时发全局轻提示 `"原平台暂不可用，已切换至「${candPlatformName} · ${candSel.scriptName}」播放"`。
       - **双完成时序歌词回落**：若此时 `state.lyrics == null && !state.isLyricsLoading` 立即启动 `loadFallbackLyrics(gen, candTrack)`；若原曲 `lyricsJob` 尚在运行，其返回 `null` 后检查 `state.fallbackPlaybackTrack` 再启动 `loadFallbackLyrics(gen, fallback)`，全程校验 `gen == generation`。
       - **精准终态错误文案（保持 `MusicError.NetworkFailure` 类型兼容既有测试）**：超时 → `"跨平台寻源超时，请重试或手动换源"`；无匹配候选 → `"未在其他平台找到匹配曲目，请手动换源或重试"`；全候选失败 → 按 `lastFailureError` 区分非音频/权限/网络失败（不硬编码“非音频”）。
    6. **UI 闭环与其余耦合**：
       - `resolveMissingBytes()` 与 `switchQuality()` 均以 `effectiveTrack = cur.effectivePlaybackTrack` 调用 `selectPinned`/`resolve`，`switchQuality()` 成功时传双曲 `start(originTrack = cur.currentTrack, playbackTrack = effectiveTrack, ...)`。
       - `MusicQueueSnapshot` 在 `state.fallbackPlaybackTrack != null` 时写 `scriptId = null, scriptVersion = null`。
       - `MusicSourceConfigScreen` 在「自动顺延」开关旁补充简短副标题说明 `"同平台失败时自动顺延备源，全挂后自动跨平台换源"`。
       - `MusicPlayerScreen` 在 `state.fallbackPlaybackTrack != null` 期间展示常驻轻量来源标识 `testTag("music_player_fallback_badge")`；`♥`/`＋` 绑定 `state.currentTrack`；点击 `⬇` 时若 `state.fallbackPlaybackTrack != null` 且 `currentOfflineItem?.state != DownloadState.COMPLETED`，直接弹出引导提示 `"当前正由跨平台音源替播，离线下载仅支持原平台曲目；如需下载请通过「更多 → 换源」手动切换"`，绝不乐观入队也绝不触发失败重试死循环。

## 约束与清理

- **多端契约与 KMP 边界**：不修改 SQL/Room `v2` schema、后端 Go/OpenAPI/Redis 或 Electron IPC；`:core-common` 零改动；`:core-music` `commonMain` 新增的 `CrossPlatformTrackMatcher` 零平台 import；`MusicPreferences` 保持原 9 键零变更；`consumer-rules.pro` 无需新序列化器规则。
- **并发、取消与资源释放**：`MusicSearchViewModel` 经 `viewModelScope` 出栈自动取消，降级路径经 `rememberCoroutineScope()` 随组件卸载取消；`MusicHubScreen` 持显式 `loadMoreJob` 切换/刷新立即取消并复位状态；跨平台检索包在 `withContext(Dispatchers.IO)` 与 `withTimeoutOrNull` 内运行于 `resolveJob`，外部取消重抛 `CancellationException` 且经 `gen == generation` 防迟到抢播。
- **合规红线**：主仓零内嵌第三方 `.js`，全部错误文案脱敏，不触碰 `m2-core-music` 工作树。

## 风险与回退

- **故障可见性**：单平台翻页失败底部内联重试；跨平台寻源过程过渡提示、命中全局轻提示 + 全屏常驻来源标识；跨平台替播态点 `⬇` 即时引导不陷入失败死循环；全失败精准报错并保留「重试 / 手动换源」。
- **不可损数据**：用户红心、自建/导入歌单、离线已下载文件、既有 `MusicPreferences` 9 键与旧版 `v1` 播放队列快照均无破坏性修改。
- **回退方案**：全量改动收口在单一独立分支与 PR，所有新分页接口均为默认委托重载，可直接整单回滚而不影响数据库、离线文件或旧版快照兼容性。
