# 实施选择

## 现状和证据

关联调研结论 `R-1` 至 `R-5` 与证据 `E-1` 至 `E-19`：
- **首包非音频拦截**（`R-1`、`E-4`、`E-11`、`E-15`）：复用了 `MusicStreamRequest` 既有禁降级重定向与 `inspectMusicRange` 校验链路，以及 `MusicOfflineManager.executeStreamingDownload` 的 Ktor `prepareGet` 流式下载循环；两者仅缺非音频响应类型与零偏移首包文本魔数拒绝逻辑。
- **解析管线架构收口**（`R-2`、`R-3`、`E-1`、`E-2`、`E-3`、`E-12`、`E-13`、`E-16`）：既有 `:core-music` 已具备 `AudioSourceProvider`、`LxScriptProvider`、`MusicPreferences`（`PlatformLock` 并发保护）与单活动槽位 `QuickJsSandboxAdapter`；而 `:app` 内的 `MusicSourceSession` 与 `MusicPlaybackController` 绕过 SPI 强绑定 `LxScriptProvider`。本次在 `:core-music` `commonMain` 新增 `AudioResolutionPipeline`，将多源排序、失败短缓存、透明顺延与单曲绑定收口至跨端核心，`:app` 的 `MusicSourceSession` 仅依赖 `AudioResolutionPipeline` 保留完整流缓存绕过、直链复用、`exactQuality` 与 `onHole` 语义。
- **默认推荐源与多源入口**（`R-3`、`E-5`、`E-10`、`E-17`）：复用 `RecommendedMusicSources.DEFAULT_REPO_URL` 与 `MusicSourceCatalogParser`（含 SHA-256 强制校验与相对路径防穿越），新增显式一键启用用例与排序/顺延设置，并联动 `MusicSearchScreen`、`RelatedOstPreviewSheet`。
- **加载防抖、加载期迷你条与统一队列语义**（`R-4`、`R-5`、`E-6`、`E-7`、`E-8`、`E-9`、`E-14`、`E-18`、`E-19`）：复用 `MusicPlaybackController` 的 `generation`/`instance` 隔离、`MiniPlayerVisibilityPolicy`、`QueueNavigationPolicy`、`MusicQueueSnapshot` (`version == 1`) 及 `MusicTrackListItem`，补齐全局轻提示宿主、随机模式插队优先消费与 5 处入口 +「播放全部」/待播队列弹窗统一。

## 最小替代与推荐

1. **假 200 非音频原地校验（`AC-1`）**：
   - 在 `:core-music` `commonMain` 新增纯函数 `AudioResponseGuard`：
     - `isRejectedContentType(contentType: String?)`: 对全部 `200`/`206` 响应生效，剥离 `;` 后参数并小写，匹配 `text/*`、`application/json`、`application/xml`、`application/xhtml+xml` 返回 `true`；`audio/*`、`video/*`、`application/octet-stream`、空串返回 `false`。
     - `isTextPayloadSignature(prefix: ByteArray, length: Int)`: **严格仅在逻辑偏移 `== 0`** 且 `contentType` 为空或 `application/octet-stream` 时调用；跳过可选 UTF-8 BOM（`0xEF 0xBB 0xBF`）与前导 ASCII 空白（`\t\r\n `）后，ASCII 忽略大小写匹配 `<!doctype`、`<html`、`<?xml`、`{"code"`、`{"msg"`、`{"error"`、`{"status"`。
   - **播放端 (`MusicStreamRequest` + `MusicStreamCache` + `KiraMusicService`)**：
     - 新增 `class MusicStreamNonAudioException(val reason: String) : IOException(reason)`。
     - `MusicStreamRequest.execute` 收到 `200`/`206` 后立即校验 `reply.header("Content-Type")`；若被拒，关闭 `reply` 并抛 `MusicStreamNonAudioException`。
     - `MusicStreamCache.Source.next()` 在 `inspectMusicRange` 之后、**写入 `entry.version` 与 `SpanWriter.create` 之前**，仅当 `position == 0L` 且 `Content-Type` 为空或 `application/octet-stream` 时，用 `PushbackInputStream(reply.body!!.byteStream(), 64)` 循环读满至多 `minOf(64L, part.end - position).toInt()` 字节做 `isTextPayloadSignature` 校验，随后立刻 `unread(buf, 0, read)` 完整回推零丢字节；若命中非音频签名，立即 `call?.cancel(); reply.close(); response = null; entry.invalid = true` 并抛 `MusicStreamNonAudioException`（零写入 `SimpleCache`、零污染 `entry.version`、零二次 HTTP 请求）。
     - `KiraMusicService.kt#L345-L355` 的 `DefaultLoadErrorHandlingPolicy.getRetryDelayMsFor` 遍历 `generateSequence<Throwable>(info.exception) { it.cause }.take(8)`，只要命中 `MusicStreamNonAudioException` 立刻返回 `C.TIME_UNSET` 跳过默认退避重试；`onPlayerError` 同样遍历 `cause` 链识别非音频异常并向控制器回调 `onBackendError(nonAudio = true)`。
   - **离线端 (`MusicOfflineManager.executeStreamingDownload`)**：
     - 收到 `200`/`206` 后先校验 `response.headers[HttpHeaders.ContentType]`；若拒收直接返回内部结果 `DownloadAttemptOutcome.NonAudioResponse(reason)`（绝不截断 `.part`，绝不标 `COMPLETED`）。
     - 对 `status == 200`（逻辑偏移 0）或 `status == 206 && resumeOffset == 0L` 且 `Content-Type` 为空或 `octet-stream`：先从 `bodyAsChannel()` 读取首块字节并在调用 `filePort.truncatePart(partName)`、提交 `DOWNLOADING` 或 `filePort.appendPart` **之前**执行 `isTextPayloadSignature` 校验；若命中非音频立即返回 `NonAudioResponse`（不提前破坏已有 `.part`）；通过后再按既有规则 `truncatePart`（仅 `200 && resumeOffset > 0`）并写入首块字节。
     - `MusicOfflineManager` 通过 `AudioResolutionPipeline` 解析与顺延：收到 `NonAudioResponse` 后通知 `pipeline.reportStreamFailure(track.key, scriptId, scriptVersion, nonAudio = true)`；若开启自动顺延且仍有未试同平台候选，在 `!isCancelledOrPaused(item.id)` 屏障下**删除旧源 `.part` 并重置 `resumeOffset = 0`、`knownTotal = 0`** 后用下一源从 0 重下（绝不拼接异源字节）；若顺延关闭或全部候选耗尽，删除残片 `.part` 并落盘 `FAILED("音源返回无效音频内容")` 且归零 `downloadedBytes = 0L`。
2. **`AudioResolutionPipeline` 收口、状态机与 `MusicSourceSession` 协同（`AC-2`）**：
   - 在 `:core-music` `commonMain` 新增 `AudioResolutionPipeline`（接口 + 默认实现 `DefaultAudioResolutionPipeline`，零平台 import）：
     - 版本哈希统一：`fun scriptVersionHash(rawScript: String): String = Base64.encode(Sha256.digest(rawScript.encodeToByteArray()))`（使用 Kotlin 标准库 `kotlin.io.encoding.Base64`，与既有 Android `ScriptRef.of` 逐字节一致，零快照升级断层）。
     - 模型：仅 `TrackSourceBinding(val scriptId: String, val scriptVersion: String, val updatedAtEpochMs: Long)` 标 `@Serializable` 并列入 `consumer-rules.pro`；`AudioResolutionCandidate`、`AudioResolutionResult` 保持普通内存 data class，不扩无谓 R8 表面积。
     - 窄契约接口方法：
       - `planCandidates(track, preferredQuality, manualOverrideScriptId, excludeScriptIds)`:
         1. 若 `manualOverrideScriptId != null`：仅返回该脚本（不顺延，仅绕过/清除该目标脚本失败缓存，不误清其他源）。
         2. 否则按序去重拼接：① 有效单曲绑定（脚本仍存在、支持 `track.key.sourceCode` 且 `scriptVersionHash == binding.scriptVersion`）；② 当前主源；③ 若 `preferences.isAutoFallbackEnabled()` 为 `true`，追加 `preferences.getScriptPriorityOrder()` 中剩余支持该平台的脚本及未在排序表中的其余已装脚本（按 `updatedAtEpochMs` 稳定排序）。
         3. 过滤 `excludeScriptIds` 与受 `PlatformLock` 保护的短期失败缓存 `(trackKey, scriptId, scriptVersion)`（5 分钟 TTL，脚本更新/删除或网络变化时清理；若所有非排除候选均在失败缓存内则清空该曲失败缓存做一轮保底尝试）。
       - `selectPinnedCandidate(track, preferredQuality, scriptId, pinnedVersion)`: 供 `onHole` 与切音质精确校验脚本身份未变。
       - `resolveCandidate(track, candidate, exactQuality)`: 调用底层 `LxScriptProvider` 执行单次解析（`exactQuality = true` 严禁静默降级）；显式重抛 `CancellationException` 且绝不计入失败缓存。
       - `preResolveForNext(track, preferredQuality)`: **严格只读**，仅取首个候选（有效单曲绑定或主源）单次调用 `preResolveStream`，绝不级联顺延、绝不写失败缓存或单曲绑定。
       - `reportStreamFailure(trackKey, scriptId, scriptVersion, nonAudio)`、`recordTrackBinding(trackKey, scriptId, scriptVersion)`、`effectiveSupportedPlatforms()`、`canPlayTrack(track)`、`observeSourceChanges(): Flow<Unit>`。
     - `MusicSourceSession` 与 `MusicPlaybackController` 仅依赖 `AudioResolutionPipeline`（彻底移除 `LxScriptProvider` 直接依赖），完整保留 `MusicStreamCache.lookup/hasPrefix` 缓存绕过、`StreamLinks`（含 `no-store` 禁复用）、`exactQuality` 切音质及 `onHole` 固定表示。
     - 控制器字段清晰分离：`manualOverrideScriptId: String?`（仅 `switchCurrentTrackScript` 写入）与 `activeScriptId: String?`（实际命中源，用于 UI 与快照）；单次播放链显式透传 `attemptedScriptIds: Set<String>` 给顺延重入的 `playAtIndex(...)`（独立于 `generation` 与 `refreshing`，仅在新点歌/切歌/手动换源时重置），完整支撑 3+ 源顺延（A→B→C）与非手动锁定时的 `retryCurrentTrack()` 顺延。
     - 手动换源 `switchCurrentTrackScript(scriptId)` 失败时不顺延，**成功起播后**调用 `pipeline.recordTrackBinding(...)` 同步更新该单曲绑定（不修改全局主源）。
     - 全局提示事件升级为 `data class NoticeEvent(val id: Long, val message: String)`，`MusicPlaybackUiState.statusNotice: NoticeEvent?`，在 `KiraNavGraph` 迷你条上方统一渲染并在 `MusicPlayerScreen` 全屏时互斥接管，自动定时消失并调用 `clearStatusNotice(event.id)`，保证列表页顺延与连续「下一首播放」均即时可见且不延迟泄漏。
     - 保持 `QuickJsSandboxAdapter` 单活动槽位与 32 MB 内存上限不变。
3. **默认推荐源一键启用与自定义配置（`AC-3`）**：
   - 在 `:core-music` 新增 `OneClickRecommendedSourceUseCase`（仅显式调用，零 `init` 自动联网）：拉取当前仓库地址（空则回落 `RecommendedMusicSources.DEFAULT_REPO_URL`）→ `MusicSourceCatalogParser.parseIndex` → 逐项经 `importFromCatalogItem`（强制 SHA-256 校验，默认仓库缺失或篡改必抛 `SecurityViolation`）安装 → 安装前 0 源时将首条成功项设为主源、其余按清单序写入 `music_script_order_json`；返回 `(installedCount, skippedCount, failures)`。
   - UI 入口与恢复路径：
     - `MusicHubScreen`、`MusicSearchScreen` 与 `RelatedOstPreviewSheet` 仅当 `installedScripts.isEmpty()` 且本会话未关闭提示时展示紧凑「一键启用推荐音源」动作条（点击加载中禁用防连点，失败展示脱敏错误 +「重试 / 前往音源配置」；`installedScripts.isNotEmpty()` 时零横幅；OST 面板关闭动作条后仍保留原「前往配置音源」入口，就地启用成功后自动递增 `retryNonce` 刷新 OST 候选并清除搜索无源提示）。
     - `MusicSourceConfigScreen` 提供「一键启用推荐音源」、「同平台自动顺延」开关（默认开启）及每张已装音源卡的「设为主源 / 上移 / 下移」按钮。
     - `LxScriptProvider.deleteScript` 同步从 `music_script_order_json` 与单曲绑定映射中移除已删脚本；若删除的是当前主源，按 `scriptOrder`（或剩余首个脚本）晋升为新主源，无剩余则置 `null`。
     - 平台放行：`RelatedOstPreviewSheet` 读 `pipeline.effectiveSupportedPlatforms()`（开顺延 = 已装源并集，关顺延 = 主源平台集）；`MusicSearchScreen` 列表点击调用 `pipeline.canPlayTrack(track)`（开顺延 = 并集，关顺延 = 主源平台集或该曲有效单曲绑定源）。
4. **300 ms 播放按钮防抖与加载期迷你条（`AC-4`）**：
   - `KiraNavGraph` 调用 `MiniPlayerVisibilityPolicy.evaluate` 时传 `isPlaying = musicState.isPlaying || musicState.isResolving || musicState.isBuffering`，确保冷播/切歌加载期迷你条保持展开 `PLAYING_PAUSE`（仅真正暂停/出错且不在加载中时落入 `PAUSED_PLAY_AND_CLOSE_X`）。
   - 抽出共享 `rememberDebouncedLoading(isBusy: Boolean, key: Any?, delayMs: Long = 300L): Boolean`（`LaunchedEffect(isBusy, key)`：`!isBusy` 立即 `false`，`isBusy` 先 `false` 满 `delayMs` 才 `true`，`key = state.instance` 变更或 `!isBusy` 立即取消重置）。
   - `MusicPlayerScreen` 主按钮与 `MiniPlayerBar` 播放按钮：当 `showSpinner == true` 渲染带专属 `testTag`（`music_player_play_spinner` / `mini_player_play_spinner`）的 `CircularProgressIndicator`；否则按 `state.isPlaying || state.isResolving || state.isBuffering` 渲染暂停图标（点击仍调 `togglePlayPause()` 立即取消加载）。
5. **五入口统一队列语义、「下一首播放」与 `SHUFFLE` 优先消费（`AC-5`）**：
   - `MusicPlaybackUiState` 新增 `val queueContextId: String? = null`；控制器内部维护 `private var pendingPlayNextCount: Int = 0`（随换队/清空归零，随删队或手动跳播校准）：
     - `schedulePreload()` 与 `skipNext(manual)`（及非 `REPEAT_ONE` 自动播完）在 `pendingPlayNextCount > 0 && queue.size >= 2` 时强制优先取 `(currentIndex + 1) % queue.size`（消费后 `pendingPlayNextCount--`），确保在 `PlayMode.SHUFFLE` 模式下「下一首播放」同样严格按预期顺序预加载并实播！
   - 控制器提供统一入口：
     - `playFromContext(contextId: String, tracks: List<AudioTrack>, clickedIndex: Int)`：
       - 异上下文或空队列：替换 `queue = tracks`，设 `queueContextId = contextId`，归零 `pendingPlayNextCount`，从 `clickedIndex` 0 秒起播。
       - 同上下文：按 `(track.key, occurrenceOrdinal)`（统计 `tracks[0..clickedIndex]` 中与目标同 key 的出现次序，再映射到当前 `queue` 中的对应次序；若已被移出队列则插回并播）精准定位 `targetIndex`——仅当 `targetIndex == currentIndex` 时判定为当前曲（播放/加载中不归零，暂停/出错则 `resume()`）；否则保留现有队列与插队项，切至 `targetIndex` 从 0 秒起播。
     - `playAllFromContext(contextId: String, tracks: List<AudioTrack>)`：始终替换队列为 `tracks`，设 `queueContextId = contextId`，归零 `pendingPlayNextCount`，从 `0` 起播。
     - `playQueueIndex(index: Int)`（供全屏 `PlaybackQueueSheet`）：保留 `queueContextId`，点 `index == currentIndex` 不归零（暂停则 `resume()`），其余从 0 秒起播。
     - `playSingleInsert(track: AudioTrack)`（供搜索与番剧 OST）：空队列建 1 首队列（`queueContextId = null`）起播；已是当前曲不归零（暂停则 `resume()`）；其余保留 `queueContextId`，移除非当前位置同 `track.key` 项（若在 `currentIndex` 之前则同步 `currentIndex--`；若命中未消费插队区则校准 `pendingPlayNextCount`），在 `currentIndex + 1` 插入并立即从 0 秒切播。
     - `playNext(track: AudioTrack)`：空队列等价 `playSingleInsert(track)`；已是当前曲发 `NoticeEvent("正在播放当前曲目")` 不重插；其余去重（同上修正前置 `currentIndex` 与 `pendingPlayNextCount`）插入 `currentIndex + 1` 并 `pendingPlayNextCount++`，不打断当前曲播放，调用 `resetPreload()`、持久化快照并发 `NoticeEvent("已添加到下一首播放")`。
   - 5 处 UI 入口统一接入：`MusicPlaylistScreens`（本地歌单 `playlist:<id>`、在线预览 `online:<source>:<listId>` 改 `itemsIndexed(..., key = { idx, t -> "$idx:${t.key.serialized}" })` 防重复崩溃、窄屏自建歌单行将「下一首播放/移出歌单」收入轻量「更多（⋮）」菜单）、`LibraryHubScreen`（离线 `offline:music`）、`MusicSearchScreen`（`playSingleInsert` + `playNext`）、`RelatedOstPreviewSheet` + `KiraNavGraph`（`playSingleInsert` + `playNext` 且点「下一首」保持弹窗打开）。

## 约束与清理

- **SQL / Room**：`kira_local.db` 严格保持 `v2`，零 schema 迁移，零新增表。
- **偏好与 R8**：`MusicPreferences` 扩展为 9 个 `music_*` 键（新增 `music_script_order_json`、`music_auto_fallback_enabled`、`music_track_source_overrides_json`），全部结构化读-改-写（含排序与 200 条 LRU 裁剪）统一受 `metaLock: PlatformLock` 保护，损坏 JSON 安全降级为空集合；`apps/android/core-music/consumer-rules.pro` 显式 `-keep` `TrackSourceBinding` 及其 `$$serializer`。
- **快照脱敏与兼容**：`MusicQueueSnapshot` 保持 `version == 1`，新增可选字段 `val queueContextId: String? = null`，`MusicQueueStore` 改用 `private val json = Json { ignoreUnknownKeys = true }` 并在 `from()` 与 `restore()` 双向执行白名单正则 `^(playlist|online|offline):[A-Za-z0-9_.:-]{1,128}$` 清洗（超长或含 `?@#` 置 `null`，零 URL/凭据落盘）。
- **HTTP / 取消 / 过期回调**：
  - 假 200 拦截立即取消/关闭 `Response` 与丢弃未提交 `SpanWriter`，不泄漏 socket/文件句柄；
  - `AudioResolutionPipeline` 协程取消显式重抛 `CancellationException`，不将取消计入失败短缓存；
  - 控制器 `generation` 守卫继续拦截切歌/暂停/进看番后的迟到解析与迟到 `onBackendError(nonAudio = true)` 回调；
  - 播放按钮 300 ms 防抖协程绑定 `LaunchedEffect(isBusy, state.instance)`，组件卸载或实例变更自动取消。
- **Redis / WS / IPC / GPU**：不适用（本次纯 `:core-music` 与 Android `:app` 改动，不涉及 Go 服务端、WebSocket 或桌面 Electron/WebGL）。
- **模块边界与合规**：`:core-common` 零改动；`:core-music` 与 `:core-anime` 零依赖；`commonMain` 零平台 import；主仓零第三方 `.js`；不改 `QuickJsSandboxAdapter` 单活动槽位与 32 MB 内存上限；Phase 2 `PipePipeExtractor` 留待 M3。

## 风险与回退

- **风险 1（个别冷门音频源返回非常规响应头）**：通过黑名单（仅拒 `text/*`、`application/json`、`application/xml`、`application/xhtml+xml` 与零偏移明确文本魔数）控制误杀；失败呈现脱敏提示并支持手动换源。
- **风险 2（单活动槽顺延切脚本冷启延迟）**：仅在前台主源失败时切备源，命中后即持久化单曲绑定，后续重播直接命中备源不反复切槽。
- **风险 3（回退至旧基线时的快照字段兼容）**：基线 `74b10c5` 的 `MusicQueueStore` 使用默认 `Json`（`ignoreUnknownKeys = false`），若直接降级回旧版且盘上快照含 `queueContextId`，旧版会安全捕获异常并降级为空队列（不崩溃）；Room `v2` 表结构、用户歌单、红心、离线文件与已装脚本全部 100% 无损保留，新增 3 个 `music_*` 键对旧版透明忽略。
- **回退方案**：
  - 用户侧：可在音源配置页随时关闭「同平台自动顺延」即时退回单主源行为；
  - 工程侧：按提交回滚本特性分支即可无损恢复至基线 `74b10c5`。
