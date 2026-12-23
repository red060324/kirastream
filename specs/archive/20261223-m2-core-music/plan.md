# M2 实施计划：`:core-music` 四端 KMP 音乐核心与 Android 全场景音乐体验

## 现状和证据

本计划严格建立在已通过独立调研复核（`Research-Digest = 38d6e1a7`）与两轮独立范围复核（`Scope-Digest = b175f2bd`）的结论 `R-1`–`R-5` 与证据 `E-1`–`E-15` 之上：

- **可复用底座（M1 已就绪）**：
  - `:core-common`：`DomainId`、`StorageTier`、`StorageDomainRegistration`、`DomainStoragePort`、`OfflineDownloadItem`/`DownloadState`/`DownloadStatePolicy`/`OfflineDownloadStore`/`OfflineDownloadEngine`、`MediaFocusCoordinator`、`AppPreferences`、`KeyValueStore`、`PlatformHttp`、`PlatformPrimitives`（含 `randomBytes`）、`UrlUtils`、`KtorApiSupport`。
  - `:app` 进程级设施：`KiraStreamApp` 已持有单一 `standaloneDatabaseProvider`、单一 25% `sharedImageMemoryCache`、`musicImageLoader`（落盘 `cacheDir/meta_cover/music/covers/`）、`DomainStoragePaths`、`DynamicLruCacheEvictor`、`AndroidDomainStorageManager` 与 Room `KiraLocalDatabase`（`v1`，`offline_downloads` 已含 `domainId` 索引）。
  - 既有交互锚点：`PlayerScreen.kt#L238-L239` 已接入 `mediaFocusCoordinator.requestExclusiveForeground("anime_player")` / `release("anime_player")`；`DetailScreen.kt#L146` 已预留 `bottomOverlayPadding: Dp = 0.dp`；`LibraryContextPolicy` 已实现番剧/音乐上下文记忆。
- **需隔离/保护的旧行为**：
  - `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 全部 25 个既有键及 M1 流缓存配额键格式 100% 不动；
  - `offline_downloads` 原表结构与番剧离线记录 100% 不动；
  - `:core-common` 全源集零领域污染，`:core-anime` 与 `:core-music` 零互相依赖；
  - 本期不改动 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 或 `apps/desktop`。

## 最小替代与推荐

按 **`Contract / Core Engine -> Storage & Offline -> Service & Playback Adapter -> UI Wiring`** 四阶段实施，全部采用显式构造注入（`KiraStreamApp` 组合根），严禁隐藏全局可变单例或一行透传 `UseCase`（遵守 `T04` 与单文件 200–450 行拆分预算）：

### 阶段 1：四端 KMP 模块 `:core-music`（Contract & Functional Core）
1. **Gradle 与依赖对齐**（`apps/android/settings.gradle.kts`、`libs.versions.toml`、`core-music/build.gradle.kts`、`app/build.gradle.kts`）：
   - `settings.gradle.kts`：`include(":app", ":core-common", ":core-anime", ":core-music")`；
   - `libs.versions.toml` 新增经探针验证与 Kotlin `2.1.0` / Compose BOM `2025.01.01` 精确匹配的依赖：
     - `quickjs-kt = "1.0.0-alpha13"`（`io.github.dokar3:quickjs-kt`，`:core-music` `commonMain`）
     - `material-kolor = "2.0.1"`（`com.materialkolor:material-kolor`，`:app`）
     - `androidx-palette = "1.0.0"`（`androidx.palette:palette`，`:app`）
     - `androidx-media3-session = "1.5.1"`（`androidx.media3:media3-session`，`:app`）
   - `apps/android/app/build.gradle.kts` 追加 `implementation(project(":core-music"))`、`implementation(libs.material.kolor)`、`implementation(libs.androidx.palette)`、`implementation(libs.androidx.media3.session)`；
   - `:core-music` 配置 4 目标（`androidTarget`、`jvm("desktop")`、`iosArm64`、`iosSimulatorArm64`），仅 `api(project(":core-common"))`，零依赖 `:core-anime`；
   - 新增 `apps/android/core-music/consumer-rules.pro` 显式保护 `io.github.red060324.kirastream.music.**$$serializer`、`Companion`、`serializer(...)` 及领域枚举；扩展 `check_kmp_boundaries.sh` 核验 `:core-music/consumer-rules.pro` 实质规则，并在 `.github/workflows/ci.yml` 增加 `:core-music:desktopTest :core-music:testDebugUnitTest`。
2. **领域模型与纯策略（`core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/domain/`）**：
   - 域注册：`MusicDomainId = DomainId("music")`，`MusicStorageRegistration = StorageDomainRegistration(MusicDomainId, "音乐")`（`KiraStreamApp` 统一复用，消除重复硬编码）；
   - 核心值对象：`SourceProviderId(String)`、`MusicPlatform(WY, TX, KW, KG, MG)`、`AudioQuality(Q128K, Q320K, FLAC, FLAC_24BIT)`、`AudioTrackKey(providerId, sourceCode, trackId)`（自然主键，可稳定序列化为 `"${providerId.value}:$sourceCode:$trackId"`）、`AudioTrack`（含 `extra: Map<String, String>` 保存各平台必填 `songmid`/`hash`/`copyrightId`/`strMediaMid`/`albumMid`/`albumId`）、`ResolvedAudioStream(url, quality, headers, expiresAtEpochMs?)`、`MusicOfflinePayload`；
   - 歌单模型与纯策略：`PlaylistKind(FAVORITES, CUSTOM, IMPORTED_READONLY)`、`Playlist`、`PlaylistPolicy`（对 `IMPORTED_READONLY` 的 `addTrack`/`removeTrack`/`reorder`/`rename` 返回 `PlaylistMutationResult.ReadOnlyDenied`，仅放行 `refresh` 与 `forkAsCustom`；对 `FAVORITES` 固定 ID `"system:favorites"` 禁止 `delete`/`rename`）；
   - 双语歌词与解析器：`LyricsLine(timeMs, text, translation?)`、`LyricsDocument(lines, plainText, isInstrumental, sourceLabel)`、`LrcParser`（支持 `[mm:ss.SS]`/`[mm:ss.SSS]`、单行多时间戳展开、同时间戳原文+译文合并、元数据标签过滤）；
   - 播放与显隐纯策略：
     - `MiniPlayerVisibilityPolicy`：输入 `(route: String?, hasActiveTrack: Boolean, isPlaying: Boolean, dismissedWhilePlaying: Boolean, isExclusiveForegroundActive: Boolean)`；
       - 先判定强制隐藏：`!hasActiveTrack || isExclusiveForegroundActive || route == null || route == "music_player" || route == "onboarding" || route.startsWith("player/")` -> `Hidden`；
       - 播放态（`isPlaying == true`）：若 `dismissedWhilePlaying` -> `CollapsedHandle`（任意允许页面底部居中显示极简拉回指示条微胶囊，仅细横条 + 呼吸小蓝点、无文字，点击或上滑恢复展开）；否则 `Expanded(controls = PlayingPause)`（顶部细横条提示下滑、无单独下滑按钮）；
       - 暂停态（`isPlaying == false`，转入暂停由控制器自动清零 `dismissedWhilePlaying = false` 杜绝幽灵态）：仅当 `route in setOf("music", "music_search", "music_sources", "library") || route.startsWith("music_playlist/") || route.startsWith("music_discover_list/") || route.startsWith("music_chart/")` 时返回 `Expanded(controls = PausedPlayAndCloseX)`（右侧并列 `▶` 与最右侧 `X`），其余路由一律 `Hidden`；
     - `PlayMode(SEQUENTIAL, SHUFFLE, REPEAT_ONE)` 与纯队列下一首/上一首策略；
     - `SleepTimerPolicy`（`OFF` / `15m` / `30m` / `60m` / `END_OF_TRACK` 倒计时纯计算）；
     - `OstSearchQuerySanitizer`（清洗 Bangumi `RelatedSubject` 标题，去除版本括注与冗余前缀，生成有序搜索关键词候选）。
3. **窄 Port 与开放 SPI（`music/port/` & `music/provider/`）**：
   - `AudioSourceProvider` SPI（`providerId`、`displayName`、`supportedPlatforms`、`supportedQualities`、`resolveStream(track, preferredQuality)`、`resolveLyrics?(track)`）；M2 仅注册 `LxScriptProvider`（Phase 1），Phase 2 `PipePipeProvider` 留待 M3；
   - `JsSandboxPort` 与 `QuickJsSandboxAdapter`：
     - 独立单线程 `ExecutorCoroutineDispatcher` 隔离每个活动脚本实例；导入校验使用独立临时沙盒并在校验后立即释放，严禁污染活动播放沙盒；
     - 注入闭包化 `globalThis.lx`（`EVENT_NAMES`、`on`、`send`、`request` 经 JS `Map<reqId, cb>` + 宿主 `asyncFunction`，取消回调先 `delete` 映射再中止 HTTP、`utils.crypto.{md5, aesEncrypt, rsaEncrypt, randomBytes}`、`utils.buffer.{from, bufToString}`、`utils.zlib.{inflate, deflate}`、`currentScriptInfo`、`version = "2.0.0"`、`env = "mobile"`、`setTimeout`/`clearTimeout`）；
     - 活动沙盒通过 `Mutex` + `reqKey` 隔离单次并发请求，取消单次 `resolveStream` 仅取消该 `reqKey` 的 HTTP 与 `Deferred`，不关闭共享活动沙盒；执行结果经宿主同步回调 `__host_response(reqKey, ok, payload)` 完成 Kotlin `CompletableDeferred`；
     - 严格校验脚本返回 `musicUrl` 满足 `^https?://` 且长度 `<= 2048`；
     - 独立无 Cookie `HttpClient`（同时服务 `lx.request` 与 HTTPS 脚本导入）：**显式配置 `requestTimeoutMillis = 15_000L` + `socketTimeoutMillis = 10_000L`**、关闭自动跨协议重定向（手动校验每一跳均限 `http://`/`https://`，拒绝 `file://`/`content://`）、不安装 `HttpCookies`（收到 `Set-Cookie` 永不回传）、通过 `bodyAsChannel()` 流式分块读取并在累计超过 `2 MB` 时立即截断关闭连接防 OOM、异常文案脱敏 query token 与敏感头；
     - `memoryLimit = 16MB`、`maxStackSize = 512KB`、正常退出/切换脚本时成对调用 `QuickJs.close()` 与 `dispatcher.close()` 防线程泄漏；若遭遇极端同步 JS 死循环（`withTimeout` 触发而 `evaluate` 未退出），标记该槽位失联**跳过自旋 `QuickJs.close()`**、换新槽位并对该脚本触发熔断暂停（限制孤儿线程上限）；
   - `MusicCryptoPort`（`commonMain` 接口，`jvmCommonMain` 以 `javax.crypto`/`java.security`/`java.util.zip` 实现，`iosMain` 参照 `:core-anime` `PlatformHtml.ios.kt` 显式抛出 `UnsupportedOperationException` 不静默返回空字节）；
   - `MusicCatalogPlatform` SPI 与五平台适配器（`WyCatalogPlatform`、`TxCatalogPlatform`、`KwCatalogPlatform`、`KgCatalogPlatform`、`MgCatalogPlatform`）负责多源搜索、发现歌单、榜单、外部歌单 URL/ID 解析与平台原歌词，任一平台失败隔离归一化为 `MusicError`（所有 `catch` 先重抛 `CancellationException`）；
   - `LrclibClient`（`commonMain`，Ktor 3 + `ignoreUnknownKeys = true`，合规 `User-Agent: kirastream/kirastream-desktop/<version> (https://github.com/red060324/kirastream)`，先 `/api/get` 404 回退 `/api/search` 按时长容差择优，盘缓存落 `cacheDir/meta_cover/music/lyrics/`）；
   - 持久化窄接口：`MusicPlaylistStore`、`LxScriptStore`、`MusicPreferences`（仅存 `music_preferred_quality`、`music_play_mode`、`music_active_script_id` 三个 `music_*` 键于既有 `KeyValueStore`，绝不触碰既有 25 键，不做未授权冷启队列持久化）。

### 阶段 2：Room `v1 -> v2` 无损迁移与音乐离线下载引擎（Storage & Offline）
1. **Room `KiraLocalDatabase` `v1 -> v2`（`apps/android/app/src/main/java/.../data/offline/KiraLocalDatabase.kt`）**：
   - `version = 2`，`exportSchema = true`（导出 `schemas/.../2.json`）；
   - 保持 `OfflineDownloadEntity` 与 `offline_downloads` 表 0 字节改动；
   - 新增 3 张实体表与 DAO：
     - `music_playlists`（PK `id`、`name`、`kind`、`coverUrl`、`sourceCode`、`externalPlaylistId`、`externalUrl`、`lastSyncedAtEpochMs`、`createdAtEpochMs`、`updatedAtEpochMs`）
     - `music_playlist_tracks`（复合 PK `(playlistId, trackKey)`，声明 `FOREIGN KEY(playlistId) REFERENCES music_playlists(id) ON DELETE CASCADE` 与复合索引 `@Index(value = ["playlistId", "position"])`，`providerId`、`sourceCode`、`trackId`、`title`、`artist`、`album`、`coverUrl`、`durationMs`、`extraJson`、`addedAtEpochMs`）
     - `music_lx_scripts`（PK `id`、`name`、`description`、`version`、`author`、`homepage`、`rawScript`、`supportedSourcesJson`、`isActive`、`updatedAtEpochMs`）
   - 提取共享生产构造工厂 `KiraLocalDatabase.build(context)` 并注册显式 `MIGRATION_1_2`（`CREATE TABLE IF NOT EXISTS` 与外键/复合索引 DDL 与 `@Entity` 逐字一致，严禁 `fallbackToDestructiveMigration()`），供 `KiraStreamApp.localDatabase` 与 Robolectric 迁移测试共同穿透验证；
   - `RoomMusicPlaylistStore` 在初始化及读写路径幂等 `INSERT OR IGNORE` 确保 `"system:favorites"` 覆盖全新安装与升级双路径；`refreshImportedPlaylist`（校验 `IMPORTED_READONLY` 并拒收异常空响应覆盖）、`importOrRefreshReadOnly`（按 `(sourceCode, externalPlaylistId)` 幂等查重复用）与 `RoomLxScriptStore.setActiveScript`（单活切换）均走 Room `@Transaction`。
2. **KMP 可复用音乐离线引擎 `MusicOfflineManager`**：
   - 实现 `:core-common` `OfflineDownloadEngine`（`domainId = MusicDomainId`），写入既有 `OfflineDownloadStore`（Room `offline_downloads` 表 `domainId = "music"`）：
     - 键映射：`id = "music:${sha256Hex(trackKey.serialized)}"`、`groupId = trackKey.sourceCode`、`itemKey = trackKey.serialized`；
     - 文件路径：`filesDir/offline/music/tracks/${sha256Hex(trackKey.serialized)}.{ext}`（`.part` 临时文件 + 校验后原子重命名，防路径穿越），`MusicOfflinePayload.localFilePath` 存相对 `filesDir/offline/music/` 路径；
   - **完整状态、并发与完整性守卫**：
     - 并发上限：`Semaphore(2)` 控制最大并发下载；
     - 冷启串行栅栏：`ensureReconciled()`（一次性 `Mutex` 守卫）在首次 `enqueue`/`resume`/`remove`/`redownload` 前执行 `reconcileOnStartup()`——**仅过滤 `domainId = "music"`** 将僵尸 `RESOLVING`/`DOWNLOADING` 行收敛为 `PAUSED`（绝不触碰番剧行）并清理无对应 Room 记录的孤儿 `.part` 文件；
     - 取消屏障：`cancelledIds` + `cancelAndJoin()` 确保 `pause(id)` / `remove(id)` 等待 IO 协程彻底退出后再落盘状态或删文件，杜绝僵尸复活或写盘；区分用户取消 `CancellationException` 与网络故障 `IOException`；
     - 损坏重下：`redownload(id)` 先调用 `remove(id)` 清理损坏记录与残余文件再以新任务入队，100% 兼容既有 `:core-common` `DownloadStatePolicy` 零改表；
     - 短时效签名 URL 同源重解析：`resume`/`retry` 若先前 URL 失效或返回 403/410/404，按原 `AudioTrackKey` 向绑定 `AudioSourceProvider` 同源重解析（严禁跨源替换）；
     - HTTP `206` vs `200` 与 EOF 完整性：`partLen > 0` 时发 `Range: bytes=$partLen-`；响应 `206` 时校验 `Content-Range` 起点等于 `partLen`，若先前 `totalBytes == 0` 则回填总长，若先前已知 `totalBytes > 0` 且总长冲突则拒写落 `FAILED`；响应 `200 OK` 时强制截断 `.part` 从字节 `0` 重写；原子重命名前若已知 `totalBytes > 0`，必校验 `.part.length() == totalBytes` 防提前 EOF 截断音频被标 `COMPLETED`。
3. **对称存储与 `KiraStreamApp` 进程级装配**：
   - `KiraStreamApp` 进程级统一引用 `:core-music` 的 `MusicDomainId`/`MusicStorageRegistration` 并新增（`reloadContainer()` 不重建）：`onlineMusicCacheEvictor`、`onlineMusicCache`（`SimpleCache(cacheDir/stream/music, onlineMusicCacheEvictor, standaloneDatabaseProvider)`）、`musicPreferences`、`musicPlaylistStore`、`lxScriptStore`、**严格懒加载**的 `jsSandboxPort`（支持测试替身注入，严禁在 `Application.onCreate()` 触碰 `QuickJs`）、`musicCatalogService`、`lyricsRepository`、`musicOfflineManager` 与进程级 `musicPlaybackController`；
   - 将 `onlineMusicCache`、`onlineMusicCacheEvictor` 与 `musicOfflineManager` 注入 `domainStorageManager` 的 `MusicDomainId` 绑定；歌词缓存落 `cacheDir/meta_cover/music/lyrics/` 纳入 `metaCoverDir(MusicDomainId)` 自动受分域计量与安全清理。

### 阶段 3：Android 15 `MediaSessionService` 与进程级音乐播放控制器（Adapter）
1. **`AndroidManifest.xml`、`MainActivity` 与 `KiraMusicService`**：
   - `AndroidManifest.xml` 新增 `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />` 与 `<service android:name=".data.music.KiraMusicService" android:exported="true" android:foregroundServiceType="mediaPlayback">` + `androidx.media3.session.MediaSessionService` intent-filter；
   - `KiraMusicService` 构造配置 `AudioAttributes(USAGE_MEDIA, CONTENT_TYPE_MUSIC)` + `handleAudioFocus = true` 的 `ExoPlayer`，以自定义 `ForwardingPlayer` 包装后挂入 `MediaSession`：
     - `ForwardingPlayer` 对外声明队列级 `COMMAND_SEEK_TO_NEXT` / `COMMAND_SEEK_TO_PREVIOUS`，将锁屏/通知/蓝牙切歌与 `STATE_ENDED` 回调给 `MusicPlaybackController` 触发按需直链解析与切曲；
     - `MediaSession` 配置携带 `EXTRA_RESTORE_MUSIC_PLAYER = true` 的 `sessionActivity` PendingIntent 指向 `MainActivity`；
     - `MainActivity.onCreate()` / `onNewIntent()` 解析该 Extra 发射恢复事件给 `KiraNavGraph` -> `MusicPlaybackController.restoreFromDismissed()`（若当前路由为 `player/*` 看番则仅清标记不抢占打断看番画面）；
     - `KiraMusicService.onDestroy()` 仅释放 `ExoPlayer` 与 `MediaSession`，**绝不调用 `app.onlineMusicCache.release()`**；控制器自动处理 `MediaController` 断连重建。
   - **按曲目构造独立 `MediaSource`**：
     - 在线曲目使用携带该曲 `headers`、`app.onlineMusicCache` 与稳定 `customCacheKey = "music:${key.providerId.value}:${key.sourceCode}:${key.trackId}:${quality.code}"` 的 `CacheDataSource.Factory` + `ProgressiveMediaSource.Factory`；
     - 命中已完成离线记录且本地文件可读时，直接以 `file:///` URI 经 `DefaultDataSource.Factory(context)` + `ProgressiveMediaSource.Factory` 播放，**物理绕过 `CacheDataSource`**（`onlineMusicCache` 写入字节为 0）与脚本解析；若离线文件缺失或损坏，发出离线专属恢复态。
2. **进程级 `MusicPlaybackController`**：
   - 订阅 `app.mediaFocusCoordinator.isExclusiveForegroundActive`：变为 `true` 时立即暂停音乐（且清零 `dismissedWhilePlaying`）；独占焦点激活期间拒绝外部复播请求；释放焦点后保持暂停不突兀自动复播；
   - 使用单调递增 `resolveGeneration` + 活跃 `resolveJob` 取消机制保护切曲、切音质与换源，彻底杜绝旧异步解析乱序覆盖；
   - 在线切音质成功后 `seekTo(previousPositionMs)` 保留播放进度，目标音质不支持或失败保持原音频不断播；离线态切音质只读提示不中断；
   - 进程级 `SleepTimer` 协程支持 `15m`/`30m`/`60m`/`END_OF_TRACK`/`OFF`；`END_OF_TRACK` 在 `PlayMode.REPEAT_ONE` 下拦截 `onMediaItemTransition(REASON_REPEAT)`（或临时压制循环）准确停播，手动切歌或 `OFF` 即取消；
   - 显式人工换源：`switchCurrentTrackScript(scriptId)`（仅作用于当前曲目、不改写全局默认激活脚本）与 `switchCurrentTrackCandidate(newTrack)`（用户手选另一 `AudioTrackKey`，红心/下载状态对应新键、不改旧歌单）。

### 阶段 4：Android UI 装配（单文件 <450 行垂直切片）
1. **音乐封面专用封装 (`MusicCoverImage.kt`)**：所有音乐 UI（发现/榜单/搜索/歌单/MiniPlayer/全屏页/音乐离线行/`RelatedOstPreviewSheet`）与 Palette 取色**强制**显式传入 `app.musicImageLoader`（绝不调裸 `AsyncImage(` 且不经 `CoverFallbackInterceptor.previewUrl`），杜绝串写 `cacheDir/meta_cover/anime/covers/`；封面抽色使用 `.allowHardware(false).size(128, 128)` 在 `Dispatchers.Default` 运行 `Palette.from(bitmap).generate()` 驱动 `DynamicMaterialTheme(seedColor, useDarkTheme = true, style = PaletteStyle.TonalSpot, animate = true)`，并叠加暗色渐变遮罩保障对比度；`MusicPlayerScreen` 以 `DisposableEffect` 在退出时还原主应用系统状态栏与导航栏图标配色。
2. **导航、全路由避让、极简文案与悬浮层 (`KiraNavGraph.kt`、`MiniPlayerBar.kt`)**：
   - 替换 `MusicPlaceholderScreen` 为 `MusicHubScreen`（「发现 | 榜单 + 搜索 + 配置齿轮」，零首屏工具方块、零顶栏额外状态文字条）；全 M2 界面遵循精简文案原则，剔除冗长解释横幅与括注说明；
   - 新增路由：`music_search`、`music_sources`、`music_playlist/{playlistId}`、`music_discover_list/{sourceCode}/{listId}`、`music_chart/{sourceCode}/{chartId}`、`music_player`；
   - 升级「我的 → 内容来源 → 音乐音源与音质」跳转 `music_sources`；
   - 在 `KiraNavGraph` 挂载 `MiniPlayerBar`（`Expanded` 态：适配 `minSdk = 26` 毛玻璃半透表面 + 细描边 + 顶部细横条提示下滑、无单独下滑按钮、副标题单行省略、垂直下滑隐藏不断歌、暂停态右侧并列 `▶` + 最右侧 `X`；`CollapsedHandle` 态：在任意允许页面底栏正上方正中显示极简无文字拉回指示条微胶囊，点击或上滑恢复展开；无底栏页按 `!showBottomBar` 叠加 `navigationBarsPadding()`），计算 `effectiveMiniPlayerHeight = when (state) { Hidden -> 0.dp; else -> measuredHeight }` 并经 `LocalMiniPlayerBottomPadding`（及 `DetailScreen(bottomOverlayPadding)`）统一透传至**所有可显示 MiniPlayer 的路由**（4 底栏 Tab、`detail/*`、`music_*`、`settings_sub/*`、`search/*`、`history`、`rules`）；
   - 在 `KiraNavGraph` 连接 `DetailScreen(onPreviewRelatedMusic = ...)` 弹出 `RelatedOstPreviewSheet`（零 `:core-anime` ↔ `:core-music` 依赖；清理 `DetailRelationsTab.kt#L221` 仅保留简短关系标签 + 播放图标；无音源简短引导跳 `music_sources`，有音源在激活脚本支持平台并发增量检索并展示候选，封面走 `MusicCoverImage`）。
3. **全屏播放页、歌单、双域离线与存储清理 (`MusicPlayerScreen.kt`、`MusicLyricsView.kt`、`MusicPlaylistsTab.kt`、`LibraryHubScreen.kt`、`StorageSettingsScreen.kt`)**：
   - `MusicPlayerScreen`：无底栏、MaterialKolor 动态主题、顶栏收起+音质胶囊+右上「更多（换源/定时关闭+倒计时提示）」、主区域点击切换封面↔沉浸双语歌词、右侧并列 `♥`/`＋`（过滤只读歌单且内嵌「＋ 新建歌单并加入」）/`⬇`（五态点击确定无误删）、进度条与播控/待播队列 Sheet；
   - `LibraryHubScreen`：`PLAYLISTS` 分段接入三类歌单与导入弹窗；`OFFLINE` 分段升级为双域视图（`番剧 | 音乐` 域切换，默认沿用 `lastMediaDomain` 上下文记忆并响应存储页定向 `DomainId` 跳转，共享 `offlineDownloadStore.observeAll()`，完整保留番剧离线并支持音乐离线直播与损坏重下）；
   - 修复 `SettingsScreen.kt#L728` 透传 `DomainId` 至 `KiraNavGraph`；拆分 `StorageSettingsScreen` 的 `hasOfflineEngine` 与 `hasStreamCache`（按 `binding.streamCache != null`），精简冗长说明文案并将历史 `"M2 ..."` 硬编码文案改为业务无关短句。

## 约束与清理

- **SQL / Room**：`kira_local.db` 通过生产共享工厂注册显式 `MIGRATION_1_2`（严禁 `fallbackToDestructiveMigration()`），导出 `2.json`，`music_playlist_tracks` 声明 `FOREIGN KEY(playlistId) ON DELETE CASCADE` + 复合索引 `(playlistId, position)`，`refreshImportedPlaylist` / `importOrRefreshReadOnly` / `setActiveScript` 均走 `@Transaction`，保留 `offline_downloads` 原表零改动。
- **Redis TTL / Go / OpenAPI / IPC / Electron**：M2 不修改 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 或 `apps/desktop`。
- **KMP 边界与 R8**：`:core-common` 保持 100% 业务无关；`:core-music` 仅依赖 `:core-common` 且 `commonMain` 零平台 import，自带 `consumer-rules.pro` 保护 `music.**` 序列化器与枚举。
- **并发、取消与后台资源生命周期**：
  - `QuickJs` 独立校验与活动沙盒，正常退出成对释放 `QuickJs.close()` + `dispatcher.close()`，失联同步死循环跳过自旋 `close()` 并触发脚本熔断；
  - `lx.request` 与 HTTPS 脚本导入共用独立无 Cookie `HttpClient`，配置 `requestTimeoutMillis` + `socketTimeoutMillis`、跨协议重定向校验、流式 `2 MB` `bodyAsChannel()` 截断与脱敏；
  - `onlineMusicCache`、`onlineMusicCacheEvictor`、`standaloneDatabaseProvider`、`sharedImageMemoryCache`、`localDatabase`、`musicPlaybackController`（含 `SleepTimer`）均归 `KiraStreamApp` 进程级持有，`reloadContainer()` 仅关闭旧 Ktor `HttpClient`，`KiraMusicService.onDestroy()` 仅释放播放器与会话；
  - `MusicOfflineManager` 配 `Semaphore(2)`、`ensureReconciled()` 串行栅栏、`cancelledIds` + `cancelAndJoin()` 取消屏障、`206`/`200`/EOF 完整性校验与防路径穿越 SHA-256 文件名；
  - 全链路异常归一化，所有 Repository `catch` 块在归一化前重抛 `CancellationException`。
- **合规礼仪**：LRCLIB 请求必须携带 `User-Agent: kirastream/kirastream-desktop/<version> (https://github.com/red060324/kirastream)`；仓库严禁内置第三方版权 `.js` 脚本。

## 风险与回退

- **故障可见性与发现**：
  - 沙盒/脚本错误与死循环熔断通过脱敏领域错误在音源配置页与播控提示栏可见；
  - 五平台单源目录失败仅隔离在对应平台标签并给出重试入口；
  - 离线下载失败/损坏在「收藏 → 离线下载」与全屏页 `⬇` 清晰呈现恢复动作；
  - 架构边界、零裸 `AsyncImage`、Room 迁移与 R8 回归由自动化测试与 Release 门禁在合入前拦截。
- **停止与回退**：
  - M2 在独立分支 `feat/m2-core-music` 开发，合入前若发现阻塞问题可直接中止不合入；
  - 因既有 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 25 键与 `offline_downloads` 原表格式未改变，且 `services/api` 无变更，若发版后需回退，只需回滚该次 PR/版本（设备已升至 Room `v2` 后不可直接覆盖降级安装旧版 APK 属 Android 数据库常规约束，故合入前须通过生产路径 `MIGRATION_1_2` 全量自动化与真机冒烟严格把关）；
  - 绝不损失的数据：用户追番、观看历史、已装番剧规则、25 既有设置键、已下载番剧离线剧集、红心歌单、自建/导入歌单、已导入洛雪脚本与已下载音乐离线文件。
