# 实施选择

## 现状和证据

本方案基于已通过独立调研复核与独立范围复核的 [research.md](research.md)（`R-1`–`R-7`）及 [spec.md](spec.md)（各阶段权威摘要统一记录在 [review.md](review.md)，避免手工多处同步漂移）。

- **可直接复用的 `:core-*` 资产（零修改或最小扩展）**：
  - `:core-music`：`BilibiliAudioProvider`、`DefaultAudioResolutionPipeline`、`CrossPlatformTrackMatcher`、`MusicCatalogService`（`fetchDiscoverPlaylists(limit, page)`、`searchAllSources`、`searchSourcePage`、`fetchExternalPlaylist`、`fetchCharts`、`fetchChartTracks`、`ExternalPlaylistLinkParser`）、`MusicLyricsRepository` + `LrclibClient`、`LxScriptProvider`（`importFromHttpsUrl`/`importFromText`/`updateScriptInPlace`/`fetchSourceCatalog`/`installFromCatalogItem`/`probeScript`）、`OneClickRecommendedSourceUseCase`、`MusicOfflineManager`（含 `ensureReconciled()` 与 `resolutionPipeline` 参数）、`MiniPlayerVisibilityPolicy`、`QueueNavigationPolicy`、`SleepTimerPolicy`、`AudioResponseGuard`、`MusicHttpGuard`。
  - `:core-anime`：`CatalogRepositoryImpl`、`DeviceSettingsStore`（25 个既有键，含 `themeMode`/`themeSeed`/`pureBlackDarkTheme`、`resetApiBaseUrl()`）、`SettingsValidator`、`KazumiRuleStore`/`KazumiRuleEngine`。
  - `:desktop-shared`：`DesktopLocalDatabase`（`user_version = 1`，已含完整 `MusicPlaylistStore`、`LxScriptStore`、`OfflineDownloadStore`、`RuleSnapshotStorage`）、`DesktopDomainStorageManager`（已有 `getStreamQuotaBytes`/`updateStreamQuotaBytes`）、双域 Coil 3 `animeImageLoader`/`musicImageLoader`（共享 `MemoryCache`）、`material-kolor:2.0.1`（类路径已含 `com.materialkolor.ktx.themeColorOrNull`、`QuantizerCelebi` 与 `Score`，锁定 `kotlin-stdlib:2.1.0`）、`LibMpvAudioPlayer`/`LibMpvVideoPlayer`、`DesktopLocalMediaProxy`。
- **须隔离的既有行为**：
  - `:core-music` 的 769 行 `MusicPlaybackController` 正在被 iOS `:shared-ios`（`IosAppFacade.kt#L261`）消费，本轮**保持只读零改动**，避免跨端回归。
  - `:core-anime/jvmCommonMain` 当前无 `okhttp3` 依赖，本轮**不向 `:core-anime` 引入 `okhttp3` 或修改 Android `:app` 代码**；番剧 Bangumi 封面回落拦截器以洁净室桌面实现收口在 `:desktop-shared`（`DesktopBangumiCoverFallbackInterceptor`），通过 `() -> settingsStore.getApiBaseUrl()` 动态读取当前 API 地址。
  - 并行在途 `PR #76`（`feat/windows-client-shell`）与 `PR #75`（`feat/music-player-ux-and-source-switch`）在正式动手编码前须先核查合流状态；若已合入主干则先 `git merge origin/main` 对齐 `DesktopPlaybackControllers.kt`/`DesktopPlatformPorts.kt` 与 `TrialClipPolicy`，若尚未合入则保持新增/扩展的桌面接口严格向后兼容（如保留 2 参 `DesktopAudioPlayerPort.load(url, autoPlay)`、`DesktopPlayerSnapshot` 新字段均设默认值、`LibraryDesktopTab` 保留基于 `container.storageManager.hasOfflineEngine(AnimeDomainId)` 的能力门控，兼容 Windows 壳）。

## 最小替代与推荐

### 1. 音乐播放控制器架构与状态机契约（`R-4`）
- **推荐方案（采用）**：在 `:desktop-shared` 演进 `DesktopMusicPlaybackController`，直接组合 `:core-music` 的 `DefaultAudioResolutionPipeline`、`CrossPlatformTrackMatcher`、`MusicLyricsRepository`、`QueueNavigationPolicy`、`SleepTimerPolicy` 与新建的桌面原子队列持久化 `DesktopMusicQueueStore`（基于 `java.nio.file.Files` 临时文件 + `ATOMIC_MOVE` 落于 `paths.appDataRoot/music_queue_v1.json`，复用兼容 `v1` 白名单清洗规则，零直链 URL/Cookie/Token，损坏 JSON fail-closed 返回 `null`）。
- **舍弃的替代方案**：修改 `:core-music` 的 769 行 `MusicPlaybackController` 强行统一 Android/iOS/Desktop 三端。代价是触动 iOS `:shared-ios` 与 Android `:app` 1,734 行控制器，回归面过大且与在途 `PR #75` 强冲突。
- **关键状态机与并发契约**：
  1. **冷启恢复后首次起播与抢先播竞争**：`DesktopMusicQueueStore.restore()` 异步恢复队列后状态为 `PAUSED`（`prepared == false`），仅当 `generation == 0L && !hasActiveTrack` 时应用恢复快照避免覆盖用户抢先点播；当 `prepared == false` 时调用 `play()` 不空等 `audioPlayer.play()`，而是按当前曲目与恢复的 `savedPositionMs` 走标准解析并带 `startPositionMs` 起播。
  2. **事件监听与 `EOF` / `REPEAT_ONE`**：以 `collect`（严禁用 `collectLatest`，防止高频 `time-pos` 取消 `ENDED`/错误处理协程）监听 `audioPlayer.state`，按 `DesktopPlayerSnapshot.loadGeneration` 去重 `ENDED` 消费；`REPEAT_ONE` 在 `keep-open=no` 下通过重载 `audioPlayer.load(lastUrl, autoPlay = true, startPositionMs = 0L)` 实现（本地离线直读或命中 `DomainStreamCache`），避免 `seekTo(0); play()` 在卸载态静默无声。
  3. **搜索单曲插播与 `PlayNext` 队列编辑校准**：搜索单曲插播不冲毁现有队列——若点中当前在播曲目不归零，空队列则建队起播，否则在 `currentIndex + 1` 去重插入并播放；`PlayNext` 采用 LIFO（随机模式亦优先消费）；在队列抽屉中删除处于待消费 `PlayNext` 区间内的曲目时同步扣减 `pendingPlayNextCount`，删除 `currentIndex` 之前曲目时不断播并将 `currentIndex - 1`，删除当前曲目安全衔接下一首或停止，手动跳曲/替换/清空队列时归零 `pendingPlayNextCount`。
  4. **同平台顺延、代理故障分类与 `switchQuality` 并发守卫**：收到 `DesktopPlaybackState.ERROR` 时按当前 `mediaId` 调用 `mediaProxy.consumeFailure(mediaId)`——若为 `NonAudio` 则调用 `pipeline.reportStreamFailure(..., nonAudio = true)` 并在开启自动顺延时立即顺延同平台下一优先级脚本或跨平台候选；若为 `HttpStatus(401/403/410)` 触发单次过期刷新或顺延；若为本地解码/设备错误（`null` 代理故障）则走 `sourceError = false` 展示错误提示且绝不污染失败缓存或静默换源；`switchQuality` 挂入受 `generation` 保护的 `resolveJob`，并始终针对 `effectivePlaybackTrack`（替播态为实际播源曲，非失败原曲）调用 `selectPinnedCandidate`，切质失败维持当前播放流不中断；切歌自动清空跨平台替播徽章。

### 2. 窄端口隔离 OS 差异（守卫 `:desktop-shared` 零 OS 导入）
- **`DesktopWindowChromePort`**（新增可空窄端口，默认 `null`）：提供 `titleBarTopInsetDp: Float`、`captionButtonsLeadingInsetDp: Float`、`isNativeFullscreen: StateFlow<Boolean>` 及可选 `@Composable fun WindowDragArea(modifier: Modifier, content: @Composable () -> Unit)`。
  - `:desktop-macos` 提供 `MacOsWindowChromeAdapter`：严格区分 JVM System Property（`apple.awt.application.appearance=system`，在 `Main.kt` 入口 AWT Toolkit 初始化之前设置）与 4 项 `JRootPane.putClientProperty` 客户端属性（`apple.awt.fullscreenable=true`、`apple.awt.windowTitleVisible=false`、`apple.awt.fullWindowContent=true`、`apple.awt.transparentTitleBar=true`，在 `Window { ... }` 内挂到 `window.rootPane`）；**不依赖需 `--add-exports` 的 `com.apple.eawt`**，在 T-1 首日短实验中实测 Eclipse Temurin 17 / 本地 OpenJDK 17 对上述 5 项属性的兼容性及原生绿灯全屏事件观测方式（优先核实 Compose Desktop 1.7.3 `ComposeWindow.placement` / `windowState.placement`，必要时通过已有 `KiraNowPlayingBridge.swift` 监听 `NSWindowDidEnterFullScreenNotification` / `NSWindowDidExitFullScreenNotification`）；确认兼容则仅在非原生全屏时提供 `28dp` 顶距 / `80dp` 左侧红绿灯安全区，任何属性不可用或异常时自动回退标准标题栏（`inset = 0dp`）；同步修复 `Main.kt#L71-L75` 移除组合体内无条件覆写 `windowState.placement`，改为仅响应用户显式全屏按钮事件。
  - `DesktopShellApp` 与单元测试中 `windowChrome = null`，保持 `createComposeRule()` 零窗口依赖可测。
- **`DesktopFilePickerPort`**（新增可空窄端口，默认 `null`）：`suspend fun pickFile(title: String, allowedExtensions: List<String>): Path?`。
  - `:desktop-macos` 提供 `MacOsFilePickerAdapter`：使用 ownerless `java.awt.FileDialog(null as java.awt.Frame?, title, FileDialog.LOAD)` 避免非 EDT 线程引用 `ComposeWindow` 违背 AWT 单线程规则；配合 `AtomicBoolean` 单飞锁防止双击弹出双层 `NSOpenPanel`，使用 `suspendCancellableCoroutine` + `invokeOnCancellation { SwingUtilities.invokeLater { dialog.dispose() } }` 与 `try/finally { dialog.dispose() }` 保证取消协程或关窗时及时解阻塞释放对话框；`:desktop-shared` 读取本地 `.js` 之前强制校验 `Files.isRegularFile(path)` 与 `Files.size(path) <= MusicHttpGuard.MAX_BODY_BYTES (2 MB)` 防止误选大文件导致 OOM。

### 3. 桌面设计系统、Skia 动态封面取色与歌词缓存
- **主题系统**：在 `:desktop-shared/.../ui/theme/DesktopTheme.kt` 定义与 Android `Theme.kt#L19-L367` 精确对齐的 7 套 `DesktopThemePalette`（`SKY`/`SAKURA`/`MATCHA`/`VIOLET`/`TEAL`/`CRIMSON`/`AMBER` × Light/Dark + OLED PureBlack）与 `DesktopKiraTheme(settings)`，零 Android 导入，直接观察 `container.settingsStore.settingsFlow`。
- **Skia 动态封面取色（零 UAF 与正确 ARGB 像素）**：新建 `DesktopCoverColorExtractor`（在 `Dispatchers.Default` 执行，显式非 EDT/非调用线程），构造 `musicImageLoader.execute(ImageRequest.Builder(...).size(Size(128, 128)).memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.ENABLED).build())`（复用音乐域盘缓存、零共享 `MemoryCache` 缩略图污染、绝不与 `AsyncImage` 共享原生 `SkBitmap` 引用）；提取主色时直接复用类路径 `material-kolor-jvm:2.0.1` 的 `com.materialkolor.ktx.themeColorOrNull(bitmap.asComposeImageBitmap())`（内部走 `ImageBitmap.readPixels(IntArray)` -> `QuantizerCelebi` -> `Score`，天然规避 macOS `BGRA_8888` 字节序 RB 反转）；仅当位图确为本次独占分配（且 `result.dataSource != DataSource.MEMORY_CACHE`）时安全 `close()`；结果按 `coverUrl` 做有界 LRU 缓存（`maxSize = 32`）；喂给 `com.materialkolor.DynamicMaterialTheme`（`PaletteStyle.TonalSpot`, `animate = true`）并叠加暗色对比遮罩保证纯白 `#FFFFFF`/亮黄 `#FFFF00` 封面下正文 WCAG 对比度 `>= 4.5:1`，无封面或损坏/0×0 图平滑回落当前 `DesktopThemePalette`。
- **桌面歌词盘缓存**：新建 `DesktopLyricsDiskCache`（实现 `:core-music` `LyricsDiskCache`），以 SHA-256 安全文件名读写 `paths.lyricsCacheDir(MusicDomainId)`，每次 `write()` 均先 `Files.createDirectories(dir)` 再经 `.tmp` + `ATOMIC_MOVE` 落盘（防止 `META_COVER_CACHE` 清理删掉空 `lyrics/` 目录后抛 `NoSuchFileException` 或半截 JSON），所有 I/O 跑在 `Dispatchers.IO`。

### 4. 引擎、代理、容器底座修复顺序
1. **`LibMpvAudioPlayer` & `DesktopAudioPlayerPort` & `DesktopPlayerSnapshot`**：
   - `DesktopPlayerSnapshot` 增补默认字段 `isBuffering: Boolean = false`、`bufferedPositionMs: Long = 0L`、`loadGeneration: Long = 0L`（全部带默认值，完全向后兼容）。
   - `DesktopAudioPlayerPort` 保留既有 `fun load(url: String, autoPlay: Boolean = true)` 不变（保证 Windows 壳与现有测试桩零破坏），新增带默认实现的 3 参重载 `fun load(url: String, autoPlay: Boolean = true, startPositionMs: Long) = load(url, autoPlay)`（第 3 参不设默认值防歧义），由 `LibMpvAudioPlayer` 覆写。
   - `LibMpvAudioPlayer` 在 `controlLock` 下、`loadfile` 之前通过 `mpv_set_property_string(h, "start", if (startPositionMs > 0L) "+${String.format(Locale.ROOT, "%.3f", startPositionMs / 1000.0)}" else "none")` 设置起播偏移（跨 mpv 0.36–0.40+ 零 `loadfile` 参数 ABI 风险且零 `0:00` 漏音）；改用 `mpv_command_async(h, loadGen, ...)` 并引入 `MPV_EVENT_COMMAND_REPLY = 5`、`MPV_EVENT_START_FILE = 6` 与 `mpv_event_end_file.playlist_entry_id` 关联，丢弃 `confirmedGen < requestedGen` 的一切过期 `FILE_LOADED`/`END_FILE`/`PROPERTY_CHANGE` 事件；仅当 `reason == MPV_END_FILE_REASON_EOF (0)` 且命中当前代际才发 `ENDED`；新增观察 `paused-for-cache`（`isBuffering`）与 `demuxer-cache-time`（`isFinite()` 防护后映射 `bufferedPositionMs`）。
   - 首日短实验同步核实 `libmpv 0.36.0` 音频首包 `Range: bytes=0-` 行为，并同步在代理缓存判定放行完整 `206` 分片（见下）。
2. **`DesktopLocalMediaProxy`**：
   - 抽取纯函数重定向头状态机（双粘性标记 `crossOriginRedirect` + `allowHttpsSafeHeaders`，逐跳单调收敛 `effectiveHeaders`）：遇到 `currentUrl.isHttps && !nextUrl.isHttps` 直接抛 `SsrfBlockedException` 拒绝降级（零明文请求）；跨主机重定向时仅在 `allowHttpsSafeHeaders` 仍为 `true`（每跳皆 HTTPS）时保留 `Referer` + `User-Agent` 双头白名单，否则剥离全部头（始终剥离 `Cookie`/`Authorization`/`X-*`）；`executeUpstreamWithRedirects` 返回 `(response, effectiveHeaders)` 供 `serveRemoteM3u8` 透传，并统一收紧 `registerDerivedM3u8Uri` 跨主机头白名单与 `https -> http` 降级拒收（彻底堵死 `.m3u8` `A -> B -> A` 敏感头复活与降级泄漏）。
   - 在 `serveRemoteTarget` 中将 `AudioResponseGuard` 判定**前移至 `sendHeaders(...)` 之前**：仅当 `target.domainId == MusicDomainId` 且状态为 `200`/`206` 时，先校验 `AudioResponseGuard.isRejectedContentType`；若 `method != "HEAD"` 且逻辑偏移为 0（`statusCode == 200 || (statusCode == 206 && contentRangeStart == 0L)`）且 `Content-Type` 空或 `application/octet-stream`，循环预读至多 64 字节执行魔数检测（覆盖分片到达的 3B BOM + `<!doctype html>`）；命中非音频立即关闭上游、向有界 LRU 故障表记录 `ProxyUpstreamFailure.NonAudio` 并返回 `502 Bad Gateway`（`DomainStreamCache` 写入 0 字节）；未命中则先写出预读前缀字节（同步送 `conn` 与 `cacheBuffer`）再流式传输剩余字节；`AnimeDomainId`（含 `.m3u8` 及非 `.m3u8` 流）完全绕过 `AudioResponseGuard`。
   - 有界 LRU 故障分类表与 `targetRegistry` 同界绑定：`sealed interface ProxyUpstreamFailure { data object NonAudio; data class HttpStatus(val code: Int); data object SsrfBlocked; data class NetworkError(val message: String) }`，提供 `consumeFailure(mediaId)` 供 `DesktopMusicPlaybackController` 精确驱动换源或报错。
   - 完整文件流缓存判定在保留 `statusCode == 200 && rangeHeader == null` 的同时，额外支持 `rangeHeader == "bytes=0-"` 且上游返回完整 `206`（`parsedRange.start == 0L && parsedRange.total > 0L && parsedRange.end == parsedRange.total - 1L && parsedRange.total <= MAX_CACHEABLE_IN_MEMORY_BYTES` 且实际读满 `parsedRange.total` 字节），仍严格跳过 `bytes=0-1` 与非零起始 Range。
   - 构造参数新增可选窄钩子 `okHttpClientConfigurer: (OkHttpClient.Builder.() -> Unit)? = null`（零 `test-only` 分支），用于本地回环自签 HTTPS 302 集成测试注入测试信任库。
3. **`DesktopAppContainer`**：
   - 启动时从 `keyValueStore` 读取各域 `StreamCacheQuotaPresets.preferenceKey(domainId)` 夹紧后初始化 `DomainStreamCache`。
   - 保持 `reloadContainer()` 最小化：仅重建 `cloudApiHttpClient` + `CatalogRepository`；`DesktopBangumiCoverFallbackInterceptor` 通过 `() -> settingsStore.getApiBaseUrl()` 动态取当前 API 地址，热重载后自动生效。
   - **HTTP 客户端三路清晰分离（杜绝 `LxScriptProvider` 误关单例）**：
     1. `musicCatalogHttpClient`（允许正常重定向）：供 5 平台 `MusicCatalogService` 与 `LrclibClient` 使用；
     2. `musicCookieFreeClient`（长生命周期、`followRedirects = false`）：**仅**供 `BilibiliAudioProvider` 与 `MusicOfflineManager` 共用，退出 Step 8 统一关闭；
     3. `lxImportHttpClientFactory: () -> HttpClient = MusicHttpGuard::createCookieFreeClient`（构造可注入，默认按次新建客户端）：专供每次 `finally { client.close() }` 的 `LxScriptProvider` 使用，绝不返回共享单例 `musicCookieFreeClient`；
     4. 保持既有 `musicHttpClientOverride` 构造参数兼容（非空时同时覆盖 `musicCatalogHttpClient` 与 `musicCookieFreeClient`）。
   - `coilOkHttpClient` 挂载 `DesktopBangumiCoverFallbackInterceptor` 与合规通用 `User-Agent`（保护 B 站/音乐封面加载且保持双域 `ImageLoader` 盘隔离）。
   - `jsSandbox` 改为 `lazy { QuickJsSandboxAdapter() }`（`shutdown()` 仅在 `isInitialized()` 时关闭），冷启与 0-LX 退出均零初始化原生 QuickJS。
   - 装配 `BilibiliAudioProvider`、`DefaultAudioResolutionPipeline`、`CrossPlatformTrackMatcher`、`MusicLyricsRepository`、`OneClickRecommendedSourceUseCase`，为 `MusicOfflineManager` 注入 `resolutionPipeline`，并在 `appScope` 冷启触发 `musicOfflineManager.ensureReconciled()`。
4. **`DesktopKeyValueStore` & `DesktopMusicQueueStore` 异步落盘与退出顺序**：
   - 两者均实现 `AutoCloseable`，内存读写受锁保护保持同步可见；写盘使用**独立于 `appScope`** 的串行单车道 `Dispatchers.IO.limitedParallelism(1)` + `dirty` 标志 + 共享 `ioLock`（绝不在 AWT EDT 写盘）；`flush()` 停止后续异步调度、在 `ioLock` 下等待任何在途磁盘写排空并将最新快照同步原子写盘（`.tmp` -> `ATOMIC_MOVE`），保证返回后零后台写线程碰盘且零残留 `.tmp`。
   - `DesktopAppContainer.shutdown()` 严格在 Step 1 取消 `appJob` **之前**先同步调用 `musicController.savePositionSnapshot()` 锁定当前播放断点（避免 Step 2 `audioPlayer.stop()` 先将 `positionMs` 归零），在 Step 2 停播后、Step 7 `wal_checkpoint(TRUNCATE)` 关库前调用 `queueStore.flush()` 与 `keyValueStore.flush()`，Step 8 关闭 `cloudApiHttpClient`、`musicCatalogHttpClient` 与 `musicCookieFreeClient`。
5. **构建期 `-PKIRASTREAM_API_URL` 注入（fail-closed）**：
   - `apps/android/desktop-macos/build.gradle.kts` 注册生成资源任务 `generateDesktopBuildConfig`（显式声明 `inputs.property("apiBaseUrl", rawApiUrl)` 并接入 `sourceSets["main"].resources.srcDir(...)` 防增量命中过期缓存）：未传或空串时输出 `http://127.0.0.1:8080/`；显式传入非空值时严格校验 `http://`/`https://` 协议、合法主机且不含控制字符/换行并规范化末尾 `/`，**非法值直接 fail-fast 阻断构建**；`Main.kt` 读取打包 `kira-desktop-build.properties`（运行时再做二次校验，异常严格兜底 `http://127.0.0.1:8080/` 绝不回落 `10.0.2.2`）并传入 `DesktopPlatformPorts.defaultApiBaseUrl`，设置页输入框标签动态展示当前打包默认地址并提供「恢复默认」按钮（`settingsStore.resetApiBaseUrl()`）。
   - `.github/workflows/release-macos.yml` 在 `Build Unsigned macOS DMG` 步通过 `env: KIRASTREAM_API_URL: ${{ vars.KIRASTREAM_API_URL }}` 与 bash 数组安全拼接 `if [ -n "${KIRASTREAM_API_URL:-}" ]; then gradle_args+=("-PKIRASTREAM_API_URL=${KIRASTREAM_API_URL}"); fi`，零硬编码域名、零 `${{ inputs.* }}` 或 `${{ vars.* }}` 直接插值进 `run:`；同步扩展 `test_platform_release.py` 强制禁止 `run:` 出现 `${{ vars.` 并扫描桌面生产源码零硬编码生产 API 域名。

### 5. UI 模块切分与实机视觉验收
- 将原 4 个单体 UI 文件按职责重构为清晰子包 `desktop/shared/ui/`：
  - `theme/`（`DesktopTheme.kt`, `DesktopComponents.kt`, `DesktopCoverColorExtractor.kt`）
  - `shell/`（`DesktopShellUi.kt`, `DesktopNavigation.kt`, `DesktopSidebar.kt`, `DesktopMiniPlayBar.kt`；全局聚焦输入态使用带 `DisposableEffect` 卸载清理的聚焦 Token 集合，替代单布尔避免多框切焦乱序）
  - `music/`（`MusicHubDesktopScreen.kt`, `MusicCollectionPreviewScreen.kt`, `MusicSearchDesktopScreen.kt`, `MusicPlaylistsScreen.kt`, `MusicLocalPlaylistDetailScreen.kt`, `MusicFullscreenPlayerScreen.kt`, `MusicLyricsDesktopView.kt`, `MusicQueueDrawer.kt`, `MusicSourceConfigDesktopScreen.kt`, `MusicDialogs.kt`）
  - `anime/`（`AnimeDesktopTab.kt` 升级为 7 天默认当日分页 + 列表/详情卡 3:4 海报与 `rank == 0` 隐藏 + 等比 letterbox 视频播放）
  - `settings/`（`LibraryDesktopTab.kt` 基于 `hasOfflineEngine` 门控兼容 Windows 壳, `SettingsDesktopTab.kt`）
- 参照本机 `~/.agents/skills/ui-ux-pro-max`（不入仓）自查间距、层级、对比度（`>= 4.5:1`）、悬停指针手型与零 Emoji 图标；打完 `.app`/`.dmg` 后以隔离 `HOME` + 本地回环确定性 stub API / 合成 MP4+WAV 样本启动真实窗口逐页截屏核对（确认真实 `~/Library/...` 零污染）。

## 约束与清理

- **SQL / 存储**：`DesktopLocalDatabase` 严格维持 `user_version = 1` 零 schema 迁移；`DesktopMusicQueueStore` 落于 `appDataRoot/music_queue_v1.json` 属受保护 `USER_LIBRARY` 级，绝不存直链 URL/Cookie/Token；`DesktopLyricsDiskCache` 落于 `cacheRoot/meta_cover/music/lyrics/` 纳入 `META_COVER_CACHE` 清理且写入自动建目录原子替换；`MusicPreferences` 保持 9 键、`DeviceSettingsStore` 保持 25 键零污染。
- **Redis / Go API / OpenAPI / Electron IPC**：不适用（本轮零改动 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 与 Electron）。
- **HTTP / 代理 / 隐私**：`DesktopLocalMediaProxy` 仅监听 `127.0.0.1:0`、全路径脱敏日志、拒收 `https -> http`（含 `.m3u8`）、双粘性跨主机 HTTPS 白名单、`MusicDomainId` 专属 `AudioResponseGuard`；`BilibiliAudioProvider` 使用 `musicCookieFreeClient` 且 `buvid` Cookie 绝不泄漏至流头；进音源配置页/音乐页零自动联网仓库与 B 站 API。
- **并发、取消与生命周期**：
  - 所有封面取色、歌词加载、搜索分页、仓库检查、隔离测活均绑定协程作用域与代际号（切歌/切源/退出页面立即取消过期任务）；
  - `DesktopAppContainer.shutdown()` 严格遵循：锁断点 `savePositionSnapshot()` -> 取消 `appJob` -> 停双播放器/清 Now Playing -> 关代理/关已初始化的 `jsSandbox`/关双域 Coil -> 同步 `queueStore.flush()` & `keyValueStore.flush()` -> `wal_checkpoint(TRUNCATE)` 关单库 -> 关全部三类 HTTP 客户端；
  - `MacOsNowPlayingAdapter` 与 `MacOsWindowChromeAdapter` 严禁在 AWT EDT 同步等待 AppKit 主队列；`MacOsFilePickerAdapter` 使用 ownerless `FileDialog` + 单飞锁 + 取消 `dispose()` 严禁阻塞重组线程或遗留弹窗。
- **合规与模块边界**：100% MIT 洁净室原创 Kotlin 实现（零复制 `animeko`/`Kazumi`/`YesPlayMusic` 代码）；`check_kmp_boundaries.sh` 保持全绿；`kotlin-stdlib` 严格锁定 `2.1.0`；`ui-ux-pro-max` 仅留本机用户目录绝不入仓。

## 风险与回退

|风险|可见方与发现方式|停止与恢复策略|数据安全保证|
|---|---|---|---|
|Temurin 17 下 macOS 透明标题栏或无 `com.apple.eawt` 原生全屏异常（`R-5`）|用户启动 `.app` 可见红绿灯错位或全屏边距异常；T-1 首日短实验与隔离 `HOME` 截屏立即发现|`MacOsWindowChromeAdapter` 自动回落标准标题栏（`inset = 0dp`）或由 `KiraNowPlayingBridge.swift` 观测 `NSWindow` 全屏通知|零数据影响|
|`libmpv` 首包 `Range: bytes=0-` 返 `206` 导致流缓存未命中（`R-5`）|真实 `LibMpvAudioPlayer` + 代理集成测试 `V-5.c` 立即暴露|同时放行完整 `206`（`start=0, end=total-1`）落盘 `putComplete`，仍跳过 `bytes=0-1` 与非零起始 Range|不污染既有缓存目录|
|并行 `PR #75`/`PR #76` 合并冲突|编码前同步 `origin/main` 与 `git diff` 即可暴露|保持 `DesktopAudioPlayerPort` 2 参兼容、`DesktopPlayerSnapshot` 默认参数与 `LibraryDesktopTab` 能力门控|零丢历史提交与用户库|
|`AudioResponseGuard` 误拦合法流或番剧非 `.m3u8` 流|单元测试 `V-6.a` 立即暴露|严格限定 `MusicDomainId`、`method != HEAD` 且逻辑偏移 0 才做 64B 魔数嗅探，未命中完整回吐前缀字节|不破坏既有离线 `.part` 与番剧缓存|
|整单功能回退|若发布前验收出现阻塞回归，可原子回滚分支或 PR|不涉及 DB schema 迁移（仍 `v1`）及偏好键破坏，回退至 `75c9264` 后用户歌单、红心、已装脚本、离线文件与 `settings.json` 100% 完好可继续读取|绝不损失 `USER_LIBRARY` 与 `OFFLINE_MEDIA`|
