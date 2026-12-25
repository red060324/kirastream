# 实施选择

## 现状和证据

关联已获独立复核通过的调研结论 `R-1`–`R-6`（[research.md](research.md)）及实测证据 [evidence/m3-source-probe.txt](evidence/m3-source-probe.txt)：
- **可复用底座**：`SourceProviderId`、`AudioTrackKey(providerId, sourceCode, trackId)`、`RoomMusicPlaylistStore` / `MusicRoomEntities`（`v2` 已用开放字符串存 `providerId`/`sourceCode`）、`MusicHttpGuard`、`AudioResponseGuard`、`MusicStreamCache`、`MusicLyricsRepository`（自然回退 `LrclibClient`）、`MiniPlayerBar` 与 M2.5 统一队列语义。
- **已核查的 iOS 兼容**：`origin/main`（PR #68）已基于 Apple `CoreCrypto`（`CC_MD5`/AES/RSA/zlib）完整实现 `MusicCryptoPort.ios.kt`，本次保留主干 `MusicCryptoPort.ios.kt` 零改动，并在 `:core-music` `commonMain` 新增纯 Kotlin RFC 1321 `Md5` 供 `BilibiliWbiSigner` 跨四端复用。
- **必须隔离保护的旧行为**：`MusicPlatform` 五平台枚举（`WY/TX/KW/KG/MG`）、`QuickJsSandboxAdapter` 单槽 32 MB 契约、`MusicPreferences` 精确 9 键（显式撤回调研原提议的第 10 键与配置页开关）、`MusicHubScreen`（含 0 LX 脚本空态条）、`RelatedOstPreviewSheet`、`MusicSourceConfigScreen`、`ManualSourceSwitchSheet`、以及既有 LX 同平台多脚本顺延/失败短缓存/单曲绑定。

## 最小替代与推荐

严格按 **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** 顺序实施，遵循 T04 克制原则（所有 Bilibili 代码放在 `:core-music` `commonMain` 内部包，不新建 Gradle 模块，零新增第三方依赖）：

1. **开放式多 Provider 契约与路由（`:core-music` `commonMain`）**：
   - `MusicModels.kt`：在 `SourceProviderId.Companion` 新增 `val BILIBILI = SourceProviderId("bilibili")`。
   - `MusicPorts.kt`：在 `AudioSourceProvider` 增加带默认实现的窄方法（零破坏既有实现）：
     - `fun sourceDisplayName(sourceCode: String): String = MusicPlatform.fromCode(sourceCode)?.displayName ?: sourceCode`
     - `fun preferredFileExtension(quality: AudioQuality): String = quality.preferredExtension`
     - `fun preferredMimeType(quality: AudioQuality): String = if (preferredFileExtension(quality) == "flac") "audio/flac" else "audio/mpeg"`
     - `fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality): AudioQuality = preferred`（同步方法，保持 `MusicOfflineManager.buildDownloadItem` 非挂起签名 100% 兼容既有单测；`BilibiliAudioProvider` 覆写映射至 `[Q128K, Q320K]`）
     - `suspend fun resolveStreamExactQuality(track: AudioTrack, exactQuality: AudioQuality, overrideScriptId: String? = null): ResolvedAudioStream`（参数名精确对齐 `LxScriptProvider.kt#L126` 并在 `LxScriptProvider` 加 `override`；默认先校验 `exactQuality in supportedQualities(track.key.sourceCode)` 否则抛 `UnsupportedQuality`，再调 `resolveStream`）。
   - 新增开放搜索源接口 `MusicSearchSource`（`providerId: SourceProviderId`, `sourceCode: String`, `displayName: String`, `suspend fun searchTracks(query: String, limit: Int = 20): List<AudioTrack>`）与结果模型 `MusicSourceSearchResult(providerId, sourceCode, displayName, tracks, error)`；`MusicCatalogService` 构造器追加 `extraSearchSources: List<MusicSearchSource> = emptyList()`，初始化时校验并拒绝 `extraSearchSources` 与 `MusicPlatform.ALL_CODES` 或彼此间的重复 `sourceCode`，新增 `availableSearchSources()` 与 `searchAllSources(query, limitPerSource)`（并发检索、单源异常隔离、透传 `CancellationException`），完全保留既有 `searchAcrossPlatforms(List<MusicPlatform>)` 与 `MusicSearchResult` 零破坏。
   - `AudioResolutionPipeline` / `DefaultAudioResolutionPipeline`：
     - 构造器追加 `additionalProviders: List<AudioSourceProvider> = emptyList()`，初始化严格 `require` 拒绝含 `SourceProviderId.LX_SCRIPT` 或重复 `providerId` 的注册项；内部 `providersById = additionalProviders.associateBy { it.providerId }`；新增 `providerFor(providerId: SourceProviderId): AudioSourceProvider?`（`LX_SCRIPT` 返回 `scriptProvider`，其余查 `providersById`）与 `sourceDisplayName(sourceCode: String): String`。
     - **全路径前置非 LX 路由**（置于 `planCandidates`、`selectPinnedCandidate`、`resolveCandidate` 最顶端，早于 `manualOverrideScriptId` 与 `LxScriptStore`）：
       - 当 `track.key.providerId != SourceProviderId.LX_SCRIPT`：查 `providersById[track.key.providerId]`，不存在则抛 `MusicDomainException(MusicError.UnsupportedPlatform(track.key.sourceCode, "当前音源不可用"))`；
       - 稳定虚拟候选：`scriptId = "provider:${provider.providerId.value}"`、`scriptName = provider.displayName`、`scriptVersion = "builtin:v1"`、`isFallback = false`、`isPrimary = true`、`fromTrackBinding = false`；
       - `planCandidates`：若 `scriptId in excludeScriptIds` 返回空列表；按 `AudioQuality.fallbackOrderFrom(preferredQuality)` 在 `provider.supportedQualities(sourceCode)` 选定目标 `quality`（保证 `candidate.quality == resolved.quality`）；
       - `selectPinnedCandidate`：校验 `scriptId == "provider:${provider.providerId.value}"` 与 `pinnedVersion == null || pinnedVersion == "builtin:v1"`，在 `provider.supportedQualities(sourceCode)` 中匹配最接近音质（切至 `FLAC`/`FLAC_24BIT` 时因返回 `Q320K != targetQuality`，触发控制器精确切音质拒绝且保持原音质不降级）；
       - `resolveCandidate`：按 `track.key.providerId` 路由，非 LX 直接调用 `provider.resolveStreamExactQuality(track, candidate.quality)`（`exactQuality == true`）或 `provider.resolveStream(track, candidate.quality)`；
       - `verifyScriptUnchanged(scriptId, expectedVersion)`：`scriptId.startsWith("provider:")` 时校验对应 `SourceProviderId` 在 `providersById` 且 `expectedVersion == "builtin:v1"`；
       - `peekPrimaryCandidate` 与 `preResolveForNext`：非 LX 曲目**均返回 `null`**（彻底杜绝 `MusicSourceSession.prefetch` 经预热 `StreamLinks` 触发后台 CDN 预拉流）；
       - `recordTrackBinding`：在管线领域边界直接守卫 `if (trackKey.providerId != SourceProviderId.LX_SCRIPT || scriptId.startsWith("provider:")) return`；
       - `canPlayTrack(track)` 与 `effectiveSupportedPlatforms()`：移除 `scripts.isEmpty()` 早退，合并 `additionalProviders` 支持平台（0 LX 脚本下 Bilibili 曲目 `canPlayTrack == true`）。

2. **纯 KMP `commonMain` 净室原创 Bilibili 音源包（`apps/android/core-music/.../provider/bilibili/`）**：
   - `Md5.kt`（`commonMain` 纯 Kotlin RFC 1321，~60 行，参照同模块 `Sha256` 风格，供 `BilibiliWbiSigner` 跨四端调用；保留 `origin/main` PR #68 已实现的 `MusicCryptoPort.ios.kt` 零改动）。
   - `BilibiliWbiSigner.kt`（纯函数）：
     - 实现 64 位 WBI mixin 置换表、先剔除参数值 `!'()*`、再使用自研 `commonMain` RFC 3986 编码器（空格编为 `%20`、大写十六进制、仅保留 `A-Za-z0-9-_.~`）、按 key 字典序拼接查询串并用 `Md5.hex(query + mixinKey)` 生成 `w_rid`，同一编码串直接作为最终请求 URL 查询串（逐字节一致，彻底避免空格 `+` 导致中文/多词 `-403`）；
     - 标题 HTML 清洗：先剥 `<[^>]+>` 标签，再解码 `&lt;`/`&gt;`/`&quot;`/`&#39;`/`&#x27;`/`&apos;`/`&nbsp;` 及常见十进制/十六进制实体，**最后解码 `&amp;`** 防二次反转义；
     - 封面规范化：`//` -> `https://`、`http://` -> `https://`，剥离 `?` 与 `#` 尾部参数；
     - 时长解析（`mm:ss` / `hh:mm:ss` -> 毫秒）与 `deadline` 参数解析（`min(deadlineSec * 1000L - 5min, now + 30min)`，下限 `now + 60s`）。
   - `BilibiliSessionManager.kt`：受 `Mutex` 保护的纯内存懒加载会话（缓存 `buvid3`/`buvid4` 与 WBI `mixinKey`，TTL 30 分钟，零磁盘/偏好落盘）；提供比较刷新 `getSession(staleMixinKey: String? = null)`（仅在 `cached == null || now >= expiresAt || (staleMixinKey != null && cached.mixinKey == staleMixinKey)` 时请求 `/x/frontend/finger/spi` 与 `/x/web-interface/nav`，防止双协程遇 `-403` 重复惊群刷新）；使用 `followRedirects = false` 且限制响应 `<= 2MB` 的受控 API 客户端（仅允许 `https://api.bilibili.com`），严防自动跳转携带 `buvid` Cookie 跨源泄漏。
   - `BilibiliAudioProvider.kt`（同时实现 `AudioSourceProvider` 与 `MusicSearchSource`）：
     - `providerId = SourceProviderId.BILIBILI`、`sourceCode = "bili"`、`displayName = "Bilibili"`、`preferredFileExtension = "m4a"`、`preferredMimeType = "audio/mp4"`、`supportedQualities = [Q128K, Q320K]`；
     - 内部有界 64 条内存 LRU（受 `PlatformLock` 保护）缓存 `bvid -> cid`；
     - `searchTracks(query, limit, page)`：调 `/x/web-interface/wbi/search/type?search_type=video&keyword=...&page=<safePage>&page_size=...`，附匿名 `buvid3; buvid4` Cookie（仅限 API 请求）与 `Referer`/`User-Agent`；遇 `-403`/`-352` 调用 `getSession(staleMixinKey)` 重试最多 1 次；空作者兜底 `"Bilibili"`，过滤空 `bvid` 条目，产出 `AudioTrack(key = AudioTrackKey(BILIBILI, "bili", bvid), ..., extra = mapOf("bvid" to bvid))`；
     - `resolveStream(track, preferredQuality, overrideScriptId)`：优先读 `track.extra["cid"]` 或 LRU 缓存，缺失时调 `/x/web-interface/view?bvid=$bvid` 取 P1 `cid`；WBI 签名调 `/x/player/wbi/playurl?bvid=$bvid&cid=$cid&fnval=16&fnver=0&fourk=0`（`-403`/`-352` 最多比较刷新重试 1 次）；仅筛选 `mimeType == "audio/mp4"` 且 `codecs` 以 `"mp4a."` 开头的 AAC-LC 流；`Q320K` 优先 `id == 30280` 否则最高 `bandwidth`，`Q128K` 优先 `id == 30232` 否则 `id == 30216` 否则最低 `bandwidth`；按 `baseUrl` -> `backupUrl` 依次经 `MusicHttpGuard.validateHttpUrl(url, requireHttps = true)` 且显式拒收含 `userinfo`（`Url(url).user != null || password != null`）校验，首个合法地址构造 `ResolvedAudioStream(url, quality = chosenQuality, headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to BILIBILI_UA), expiresAtEpochMs = computedExpiry)`（**严格不含 `Cookie`**）；全链非法/风控/无可用流均归一化抛出脱敏 `MusicError.NetworkFailure`。

3. **安全跨主机 HTTPS 重定向、有界 Seek 恢复、队列快照与离线下载（`:app` & `:core-music`）**：
   - `MusicStreamRequest.kt`（OkHttp）与 `MusicOfflineManager.kt`（Ktor）：
     - 共享严格重定向契约：仅跟随 `{301, 302, 303, 307, 308}`，最多 5 跳；显式解析相对/协议相对 `//`/根相对 `/` `Location`（路径相对时清旧 query/fragment），每跳拒收缺失 `Location`、含 `userinfo`、`https -> http` 降级、非 HTTP(S) 协议及超长 URL（经 `MusicHttpGuard.validateResolvedStreamUrl`）；
     - 粘性标记 `crossOriginRedirect = crossOriginRedirect || !sameOrigin(current, next)`（比较小写协议、小写主机与有效端口），保证 `A -> B -> A` 永不重新附带敏感头；
     - 仅当 `crossOriginRedirect && current.isHttps && next.isHttps` 时按**严格双头白名单**透传 `Referer` 与 `User-Agent`（大小写不敏感匹配），跨源 `http -> http` 全剥头；始终严厉剥离 `Authorization`、`Cookie`、`X-*` 及所有其他头；
     - `MusicOfflineManager.executeStreamingDownload` 采用迭代跟跳（退出 `execute {}` 关闭 3xx 响应后再发下一跳，且每跳保持 `Range: bytes=$resumeOffset-`），落盘前保留既有 `AudioResponseGuard`（含偏移 0 分片 64B 魔数嗅探先于 `truncatePart`）。
   - `MusicOfflineManager.buildDownloadItem` & `runPipelineManagedDownload`：
     - 保持 `buildDownloadItem` 非挂起签名不变，入队时通过同步 `provider.normalizeOfflineQuality(track.key.sourceCode, quality)` 预先归一为 Provider 支持音质（如 `FLAC` -> Bilibili `Q320K`），写入 `.m4a`、`audio/mp4` 与 `groupTitle = "Bilibili"`；
     - `runPipelineManagedDownload` 拿到实际 `resolved` 写入 `COMPLETED` 前，若 `resolved.quality != payload.quality` 同步更新 `localRef` 中的 `payload.quality`，彻底杜绝离线错标 `FLAC`。
   - `MusicPlaybackController.kt`：
     - `playAtIndex` 错误分支（`#L1142`）与绑定写入（`#L1184`）均限定 `track.key.providerId == SourceProviderId.LX_SCRIPT`；
     - `safeError`（`#L1210`）对 `MusicError.UnsupportedPlatform` 保留脱敏后的非空 `error.userMessage`（空时回退默认文案）；
     - 保持既有 `refreshing` 仅服务于过期 `401/403/410` 的单次刷新语义不变（100% 保护 `MusicServiceAndControllerTest.kt#L483-L492` 零改动全绿）；将 `versionChanged` 恢复解耦为独立有界计数：`consecutiveVersionRecoveries`（上限 1，仅在用户显式调用 `seekTo(...)` 或 `playAtIndex(..., recovery = false)` 时归零，绝不在 `onBackendIsPlayingChanged(true)` 归零）与 `totalVersionRecoveries`（单曲总上限 3，仅在 `playAtIndex(..., recovery = false)` 时归零，在 `recovery = true` 时保留并递增）；版本变更恢复调用 `playAtIndex(..., startPositionMs = position, retry = true, recovery = true)` 绕过脏直链并在原位置续播。
   - `MusicQueueSnapshot.kt`：
     - `safeProviderOrSource = Regex("^[a-z0-9_]{1,32}$")`；`ids` 白名单增加 `"bvid"`, `"cid"`；
     - 写入端 `from(state)` 经 `safe()` 清洗 `?@#` 封面与非白名单 `extra`；读取端 `restore()` 将 `it.platform == null || it.key.providerId != SourceProviderId.LX_SCRIPT` 替换为 `!safeProviderOrSource.matches(it.key.providerId.value) || !safeProviderOrSource.matches(it.key.sourceCode)`，严格维持 `it != safe(it) -> return null` 的 fail-closed 完整性校验。

4. **装配与最小 UI 接线（`:app`）**：
   - `KiraStreamApp.kt`：创建单一 `BilibiliAudioProvider`（API 请求使用 `MusicHttpGuard.createCookieFreeClient()` 或等价 `followRedirects = false` 受控客户端，避免复用 `followRedirects = true` 的 `musicCatalogHttpClient` 导致 `buvid` Cookie 跨源跳转），注入 `MusicCatalogService(extraSearchSources = listOf(bilibiliProvider))` 与 `DefaultAudioResolutionPipeline(additionalProviders = listOf(bilibiliProvider))`；`jsSandboxPort` 继续保持严格懒加载。
   - `MusicSearchScreen.kt` & `MusicSearchViewModel.kt`：
     - 升级 `MusicSearchStateHolder` / `MusicSearchUiState` 为开放 `sourceCode`（兼容 `selectedPlatform`/`platforms` 只读视图与既有 `MusicPlatform` 重载），调用 `catalogService.searchAllSources` 与 `searchSourcePage` 实现五平台 + Bilibili + 未来开放源的统一分页、滚动位置保持与并发防重；
     - 使用 `catalogService.availableSearchSources()` 动态渲染顶部芯片（五平台 + Bilibili）；
     - 初始空态文案更新为中立的 `"输入关键词搜索曲库"`；
     - 唯一锁定空态条展示条件：`EmptySourceQuickEnableBar` 仅在 `installedScripts.isEmpty() && selectedSource.providerId == SourceProviderId.LX_SCRIPT && !emptySourceDismissed` 时展示（默认选 `wy`，与既有 0 脚本测试完全兼容；切至 `Bilibili` 芯片自动隐藏并执行 `playHint = null`）；
     - 精准区分 `onPlay` 阻断提示：1) 先调 `resolutionPipeline?.canPlayTrack(track)`（Bilibili 0 LX 脚本直接放行；LX 曲目遵循 `v1.8.1` 自动顺延策略）；2) 若不可播：`track.key.providerId == SourceProviderId.LX_SCRIPT && installedScripts.isEmpty()` 提示 `"尚未配置音源脚本"`，`track.key.providerId == SourceProviderId.LX_SCRIPT` 其余情况保持 `"当前可用音源不支持${selectedSource.displayName}"`，非 LX 未注册提示 `"当前音源不可用"`。
   - 严守不改动 `MusicHubScreen`、`RelatedOstPreviewSheet`、`MusicSourceConfigScreen`、`ManualSourceSwitchSheet`。

## 约束与清理

- **SQL / Room**：Room `kira_local.db` 保持 `v2` 零 schema 迁移。
- **Preferences**：`MusicPreferences` 保持精确 9 键零新增（`ALL_KEYS` 不变），与 25 旧键零交集。
- **云端 / Redis / WS / IPC**：本次不涉及 Go 后端、OpenAPI、Redis、WebSocket 或 Electron IPC。
- **资源生命周期与安全**：`BilibiliSessionManager` 纯内存 `Mutex` 比较刷新缓存、零磁盘 Cookie、API 客户端 `followRedirects = false` 且限制 `<= 2MB`；`bvid -> cid` 有界 64 条 LRU；302 重定向迭代关响应且最多 5 跳、粘性双头白名单；取消协程均透传 `CancellationException`；所有错误在 adapter 边界归一化脱敏。
- **R8 与合规**：`core-music/consumer-rules.pro` 显式保护 `music.provider.bilibili.**` 序列化器并于 `T-5` 通过 `$ANDROID_HOME/build-tools/*/dexdump` 实证；`commonMain` 零平台 import；严禁 `test-only` 分支或硬编码 Mock；纯净室 MIT 原创严禁复制 GPL-3.0 代码。

## 风险与回退

- **故障可见性**：B 站搜索报错仅在 Bilibili 标签展示；解析/风控报错经控制器脱敏提示；离线下载失败经 `OfflineDownloadItem.errorReason` 展示并清理残片。
- **Media3 fMP4 与多次 Seek 实测**：在 `T-5` 本地 Android 16 AVD 通过确定性 `ExoPlayer` 连接测试与安装烟雾实证 fMP4 起播、时长、Seek 与离线 `.m4a` 回放；若实网观察到同一 `MediaSource` 连续 Range 频繁 302 落至不同边缘主机导致恢复频繁触发，先补充记录并按需更新 Spec。
- **安全回退**：从 `KiraStreamApp` 移除 `BilibiliAudioProvider` 注册即可立即下线，Room `v2`、9 键偏好与历史 LX 队列快照零受损，含旧 B 站曲目的快照恢复不崩溃、点播提示 `"当前音源不可用"`。
