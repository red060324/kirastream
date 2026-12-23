# 实施选择

## 现状和证据

本方案严格对应 `research.md` 的已验证与高可信推断结论（`R-1`–`R-6`、`E-1`–`E-28`）以及已合入主干的五平台业务无关微内核架构规范（`AGENTS.md`、`ARCHITECTURE.md`、`.agents/skills/kirastream-kmp-architecture/SKILL.md`）：

- **KMP 模块与构建基线（`R-1`、`E-1`–`E-5`、`E-14`、`E-25`、`E-28`）**：`apps/android` 当前为 Kotlin 2.1.0 + AGP 8.7.3 + Ktor 3.1.0 + Okio 3.10.2 + Media3 1.5.1 + Coil 3.0.4；隔离探针已证实 `:core-common`（4 目标）← `:core-anime`（4 目标）← `:app`（Room 2.7.0 + KSP 2.1.0-1.0.29 + R8 Release）构建全绿。复用现有 `PlatformHttp`/`PlatformStorage`/`PlatformPrimitives`/`UrlUtils` 与 `KtorApiSupport`（保留原包名 `data.remote` 升 `public`）；`PlatformHtml`（`Jsoup`）与 `RuleStorageException` 隔离留存 `:core-anime`。
- **Go 后端与跨端契约基线（`R-2`、`E-6`–`E-13`、`E-26`、`E-27`）**：复用 `MultiCatalogProvider` 可选能力接口模式、`RedisCatalogStore` 显式 TTL（含既有 `SearchCacheTTL = 10m` 与 `"ks:catalog:search:"` 自动前缀）+ L1 降级架构与 `access_log.go` 路由脱敏；隔离修复默认上游顺序下详情被 `BangumiDatasetProvider` 截胡、`bgmSubjectDetail`/`bgmV0SearchSubject`/`bgmCalendarSubject` 漏解 `rank`、`SearchAnimes` 拒纯 `tag` 查询与缓存键漏 `tag`，以及客户端 `CatalogTtlCache.CachedAnime` 漏存 `rank`。
- **Android 离线下载与存储基线（`R-3`、`R-4`、`E-4`、`E-15`、`E-19`–`E-24`）**：复用现有 Media3 1.5.1 内置离线库、`WebViewStreamSniffer`、`CoverFallbackInterceptor` 与 `PosterTiming`；明确两层容器生命周期边界（进程级单锁设施归 `KiraStreamApp`，可重建网络容器归 `AppContainer`），隔离规避 `DefaultDownloaderFactory` 静态 Header/反射限制、`SimpleCache` 与 `DynamicLruCacheEvictor` 锁序死锁、`M3u8LocalRewriter` 6h 缓存淘汰、`PlayerScreen` MP4 绕过缓存与离线写历史回落第 1 话、以及默认 `SingletonImageLoader` 创建第三份内存池复活旧目录。
- **导航与详情基线（`R-5`、`E-16`–`E-18`）**：复用 `SharedTransitionLayout`、`PosterSession`、`SearchScreen` 双栏、`SourceSheet`、`PopularContinueWatchingStrip`、`WatchParty` 入口与既有设置子页（含「关于 KiraStream」与「高级网络与诊断」）；采用绞杀者模式（Strangler Fig）将重写的 `DetailScreen` 与 `SettingsStorage` 拆分为 200–450 行的可维护文件群，对稳定巨石文件 `PlayerScreen` 仅做最小安全切口。

## 最小替代与推荐

### 1. 五平台业务无关微内核 `:core-common` 与 `:core-anime` 扩展（`AC-1`）
- **模块拓扑与分层**：
  - `apps/android/settings.gradle.kts` 新增 `:core-common`，配置 4 目标（`androidTarget`、`jvm("desktop")`、`iosArm64`、`iosSimulatorArm64`），`android.namespace = "io.github.red060324.kirastream.core.common"`。
  - `:core-anime` 以 `api(project(":core-common"))` 单向依赖 `:core-common`；`:core-common` 零依赖 `:core-anime` 或任何未来域模块。
  - **包与符号下沉（零 import 震荡）**：
    - `io.github.red060324.kirastream.core`：下沉 `PlatformHttp.kt`、`PlatformStorage.kt`、`PlatformPrimitives.kt`、`UrlUtils.kt`；
    - `io.github.red060324.kirastream.data.remote`：下沉 `KtorApiSupport.kt`（将 `KtorApiJson`、`createSharedApiHttpClient`、`decodeBodyOrThrow` 提升为 `public`）；
    - 新增 `io.github.red060324.kirastream.core.domain.{model,policy,port}`：
      - `DomainId`（`@JvmInline value class DomainId(val value: String)`，正则 `^[a-z0-9_]+$` 构造校验，杜绝封闭业务枚举）；
      - `StorageTier`（`USER_LIBRARY`、`OFFLINE_MEDIA`、`STREAM_CACHE`、`META_COVER_CACHE`）、`StorageDomainRegistration`、`DomainStorageUsage`、`DomainStoragePort`（`clearTemporaryCache` 仅接受 `STREAM_CACHE`/`META_COVER_CACHE`，对受保护层显式拒绝）；
      - `DownloadState`（`QUEUED`、`RESOLVING`、`DOWNLOADING`、`PAUSED`、`COMPLETED`、`FAILED`）+ `DownloadStatePolicy.canTransition(from, to)` 完整显式合法边表（`QUEUED -> {RESOLVING, PAUSED, FAILED}`、`RESOLVING -> {DOWNLOADING, QUEUED, PAUSED, FAILED}`、`DOWNLOADING -> {PAUSED, COMPLETED, FAILED}`、`PAUSED -> {QUEUED, RESOLVING, DOWNLOADING, FAILED}`、`FAILED -> {QUEUED}`、`COMPLETED -> ∅`）；
      - `OfflineDownloadItem`（自然主键 `id: String`、`domainId: DomainId`、`groupId`/`groupTitle`/`itemKey`/`title`/`subtitle`/`coverUrl`/`state`/`downloadedBytes`/`totalBytes`/`localRef: String` 不含 `okio.Path`、`errorReason`/`updatedAtEpochMs`）、`OfflineDownloadStore`、`OfflineDownloadEngine`（通过可空注入 `OfflineDownloadEngine?` 实现 Capability by Presence，零平台布尔清单）；
      - `MediaFocusCoordinator`（极简纯状态协调接口与内存实现：`requestExclusiveForeground(ownerId)` / `release(ownerId)` / `isExclusiveForegroundActive: StateFlow<Boolean>`，M1 严禁引入 Android `AudioManager` 或 M2 音乐联动）；
      - `AppPreferences`（全局偏好窄接口：`profileId`、`apiBaseUrl`、`themeMode`、`themeSeed`、`useDynamicColor`、`pureBlackDarkTheme`、`onboardingCompleted`；Android 端由既有 `DeviceSettingsStore` 同时实现 `AppPreferences` 与番剧偏好读取，100% 沿用原 `SharedPreferences` 25 个 `KEY_*` 键）。
  - **`:core-anime` 扩展**：声明 `val AnimeDomainId = DomainId("anime")` 与 `AnimeStorageRegistration`；扩展 `AnimeSummary.rank: Int = 0`、`AnimeDetail.rank: Int = 0`、`CatalogTtlCache.CachedAnime.rank: Int = 0`；新增 `RelatedSubject`（`bgmId`/`kind: ANIME|MUSIC`/`relation`/`title`/`titleCn`/`coverUrl`）、`AnimeCharacter`（`id`/`name`/`relation`/`avatarUrl`/`cvName`）、`AnimeSearchQuery.parse(raw)`（兼容大小写与全半角冒号 `tag:` / `tag：` / `TAG:`，空标签降级普通搜索）及 `AnimeOfflinePayload`（每集 `Referer`/`User-Agent`/`Cookie` 与清单元数据序列化载荷）。遵循 T04，不新建空壳单行 `UseCase`。
  - **边界机械门禁加固**：扩展 `.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`，扫描 `:core-common/src` **全部 sourceSets** 禁止封闭域枚举/常量（`enum class .*Domain`、`\bANIME\b`、`\bMUSIC\b`）与平台布尔清单（`PlatformCapabilities`、`supports[A-Z]`），并校验 `:core-common/consumer-rules.pro` 显式含 `io.github.red060324.kirastream.core.**$$serializer` 与 `serializer(...)` 规则。

### 2. Go 云端只读元数据扩展与统一线协议契约（`AC-2`）
- **定稿线协议（Go / `docs/api/openapi.yaml` / `packages/shared-types` / `:core-anime` 完全一致）**：
  - `AnimeSummary` / `AnimeDetail` 新增 `rank?: number`（Go `Rank int \`json:"rank,omitempty"\``）；
  - `GET /api/v1/catalog/search?q=&tag=&limit=`：放宽校验要求 `strings.TrimSpace(q) != "" || strings.TrimSpace(tag) != ""`（否则 `400 ErrInvalidParam`）；响应 `SearchResponse` 为 `{ "query": string, "tag"?: string, "items": AnimeSummary[], "total": number }`；
  - `GET /api/v1/catalog/animes/{bgmId}/relations`（非法 `bgmId <= 0` 或非整数返 `400`）：响应 `RelationsResponse` 为 `{ "bgmId": number, "items": RelatedSubject[] }`，服务端仅保留 `type=2 -> kind: "anime"` 与 `type=3 -> kind: "music"`（统一小写线协议，客户端枚举显式映射 `@SerialName("anime")`/`@SerialName("music")`），字段为 `{ "bgmId", "kind", "relation", "title", "titleCn", "coverUrl" }`；
  - `GET /api/v1/catalog/animes/{bgmId}/characters`（非法 `bgmId` 返 `400`）：响应 `CharactersResponse` 为 `{ "bgmId": number, "items": AnimeCharacter[] }`，按 `主角 > 配角 > 其他` 排序并截断上限 **30 条**，字段为 `{ "id", "name", "relation", "avatarUrl", "cvName" }`。
- **上游解码、多源路由与缓存规范**：
  - `BangumiClient` 对 `bgmSubjectDetail`、`bgmV0SearchSubject` 与 `bgmCalendarSubject` **三处**均兼容解析顶层 `rank` 与 `rating.rank`（优先正整数）；新增 `FetchRelations`、`FetchCharacters` 与独立 `SearchAnimesByTag(ctx, keyword, tag, limit)`（调用 `POST /v0/search/subjects`，`filter.type=[2]`、`filter.tag=[tag]`，**严禁注入默认 `"日本"` 或 `rank` 限制**，携带合规 `User-Agent`）。
  - `MultiCatalogProvider` 新增可选能力接口（`detailPrimaryProvider` / `relationsProvider` / `charactersProvider` / `tagSearchProvider`）：
    - `FetchAnimeDetail` 优先调用 `detailPrimaryProvider`（`BangumiClient`），**仅当发生非 `domain.ErrNotFound` 的上游故障（超时/5xx/断网）时**回退至 `BangumiDatasetProvider` / AniList；对 `BangumiClient` 正常返回的冷门番 `rank == 0` 直接返回真实中文详情、绝不误降级；
    - 仅带 `q` 不带 `tag` 的普通关键词搜索保持既有 `bangumi_dataset,bangumi,anilist` 顺序（命中 `bangumi_dataset` 时允许 `rank == 0`，命中 `BangumiClient` 或回退时透传 `rank`）；带 `tag` 的搜索经 `tagSearchProvider` 直达 `BangumiClient`。
  - **Redis Key 与显式 TTL（零双前缀、严禁 TTL `0`）**：
    - `ks:catalog:detail:v2:{bgmId}`（显式 `1h` TTL，避免旧 1h 缓存短暂缺 `rank`）；
    - `ks:catalog:search:{lower(trim(q))}:{lower(trim(tag))}:{limit}`（`CatalogService` 仅传后缀键，由 `redis_cache.go` 统一拼 `"ks:catalog:search:"`，沿用既有显式 `SearchCacheTTL = 10m`）；
    - `ks:catalog:relations:{bgmId}`（显式 `24h` TTL）与 `ks:catalog:characters:{bgmId}`（显式 `24h` TTL），全部受 `singleflight` 保护与 L1 降级，路由均以 `"GET ..."` 注册确保 `WithAccessLog` 输出脱敏模板。
  - **客户端 `CatalogTtlCache` 扩展**：`CachedAnime` 新增 `rank: Int = 0` 向后兼容旧盘缓存；新增 `relations_{bgmId}.json` 与 `characters_{bgmId}.json` 盘缓存，**同步更新 `retention(name)` 返回 `7L` 并在写入时调用 `pruneLocked()`** 守住 16MB 预算。

### 3. 4-Tab 导航与 Kazumi 轻盈详情重构（`AC-3`, `AC-4`）
- **导航与上下文记忆 (`ui/navigation/KiraNavGraph.kt`)**：
  - 顶层路由切换为 4 Tab：`anime`（内含 `RECOMMEND` / `CALENDAR` 子页）、`music`（内含 `DISCOVER` / `CHARTS` 子页，M1 轻量引导）、`library`（内含 `WATCHLIST` / `PLAYLISTS` / `OFFLINE` 分段，记录 `lastMediaTab: DomainId` 实现上下文记忆）、`profile`（「我的」）；`onboarding` 完成跳转路由同步由 `"popular"` 切为 `"anime"`。
  - 番剧顶栏搜索图标导航至 `search/keyword`（默认「精确搜番名」栏），推荐页 AI 横幅导航至 `search/ai`；「推荐」保留三档排序/题材筛选/未装规则条/继续看横滑条，「每日放送」保留季度选择/行内排序/一起看；两子页通过 `key(subTab)` 与显式作用域参数（扩展 `rememberPosterKey(scope, id)` 或隔离 `rememberSaveable`）确保切子页零跨页飞跃。
  - 「我的」完整保留「影音足迹 / 观看历史与检查更新 / 内容来源（番剧规则 + 音乐音源与音质 M1 轻量引导） / 存储与离线管理 / 播放与弹幕 / 外观与主题 / 高级网络与诊断（唯一规则诊断入口）/ 关于 KiraStream（`SettingsSubRoute.ABOUT`）」。
- **详情页文件拆分（遵循 200–450 行预算）与交互状态机**：
  - 将原 1222 行 `DetailScreen.kt` 拆分为 `DetailUiState.kt`、`DetailViewModel.kt`、`DetailHeader.kt`、`DetailOverviewTab.kt`、`DetailEpisodesTab.kt`、`DetailRelationsTab.kt`、`DetailCharactersTab.kt`、`DetailScreen.kt`；
  - `DetailViewModel` 管理 `bgmId` 作用域协程（切换 `bgmId` 取消旧 `/relations` 与 `/characters` 任务防过期覆盖），`loadCharactersIfNeeded()` 仅在首次切至「角色」Tab 时执行一次（幂等防连点重发）；
  - `SearchViewModel` 接收 `prefillKeywordQuery` 并自动切至 `SearchMode.KEYWORD`，经 `AnimeSearchQuery.parse(trimmed)` 拆出 `keyword` 与 `tag` 后调用 `catalogRepository.searchAnimes(keyword, tag)`（后续普通搜番清空 `tag`）；
  - 「选集」Tab 点击 `SourceSheet` 源条目时执行单源 `fetchChapterRoads` 并回填 4 列网格（不自动跳播放器），顶部呈现「当前源 + 换源」与「批量离线」；若已有 `savedWatchRecord` 则可按需加载该单源选集；悬浮 FAB 按 `DetailFabAction` 五态矩阵响应并接收 `bottomOverlayPadding: Dp`。

### 4. 两层容器生命周期、Room 离线下载、Android 15 FGS 与纯离线播放（`AC-5`）
- **严格两层生命周期所有权（解决 `reloadContainer()` 崩溃风险）**：
  - **进程级单锁/持久化设施（全部由 `KiraStreamApp` 持有，跨 `reloadContainer()` 永不重建或关闭）**：`StandaloneDatabaseProvider`（`exoplayer_internal.db`）、`onlineAnimeCache` + `DynamicLruCacheEvictor`、`offlineAnimeCache`（`filesDir/offline/anime` + `NoOpCacheEvictor`）、`DefaultDownloadIndex`、`DownloadManager`、`KiraLocalDatabase`（`kira_local.db`）、`sharedImageMemoryCache`（25% 堆）、`animeImageLoader`（同时作为 `KiraStreamApp.newImageLoader()` 的唯一默认单例）、`musicImageLoader`、`SniffPriorityCoordinator`、`storageRegistrations`、`settingsStore`/`ruleStore`/`libraryStore`/`catalogTtlCache`。
  - **可重建网络容器（`AppContainer`，仅绑定 `apiBaseUrl`）**：Ktor `HttpClient`、4 个远程 API/Repository，以只读引用接收进程级设施。`reloadContainer()` 仅关闭旧 `HttpClient` 并重建网络容器，绝不触碰任何 `SimpleCache`/`StandaloneDatabaseProvider`/`Room`/`ImageLoader`。
- **Room 2.7.0 独立库与离线下载执行**：
  - `apps/android/app/build.gradle.kts` 配置 `ksp { arg("room.schemaLocation", "$projectDir/schemas") }` 并提交初始 schema JSON；`OfflineDownloadEntity` 使用自然主键 `id: String`、`(domainId, state)` 与 `(domainId, groupId)` 索引，完整保存 `requestUri`、`customCacheKey`、`isHls`/`mimeType`、`manifestPath`、`episodeIndex`、`episodeTitle`、`episodeId` 及封面/番名元数据，经独立 Mapper 转 `OfflineDownloadItem`（UI 不持 `@Entity`）。
  - `AndroidManifest.xml` 声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS` 与 `<service android:name="...KiraAnimeDownloadService" android:foregroundServiceType="dataSync" android:exported="false" />`；`KiraAnimeDownloadService` 覆写 `onTimeout(startId, fgsType)` 优雅暂停在途任务落盘 `PAUSED` 并 `stopSelf()`，捕获 `ForegroundServiceStartNotAllowedException` 与通知拒权做前台可见队列降级提示。
  - **自定义 `KiraAnimeDownloaderFactory`**：从 `DownloadRequest.data` 解码 `AnimeOfflinePayload` 注入每集 `Referer`/`User-Agent`/`Cookie`，使用 `DefaultDataSource.Factory(context, okHttpFactory)` 包装上游（兼容 `https://` 与 `file:///`），直接构造 `HlsDownloader` / `ProgressiveDownloader`（零反射）。
  - **本地 `file:///` 清单强制复制 + 前台优先嗅探协调**：新增 `SniffPriorityCoordinator`（`FOREGROUND` 可主动取消在途 `BACKGROUND` 协程，被抢占任务按 `RESOLVING -> QUEUED` 退回队列）；嗅探返回 `file:///` 清单时强制复制到 `filesDir/offline/anime/manifests/{downloadId}.m3u8` 后再入队 `DownloadManager`；批量入队对已存在 `QUEUED`/`RESOLVING`/`DOWNLOADING`/`COMPLETED` 的同集任务做幂等去重。
  - **异步安全删除时序**：对已入队 Media3 的任务（`DOWNLOADING`/`PAUSED`/`COMPLETED`），先调用 `DownloadManager.removeDownload(id)`，待 `DownloadManager.Listener.onDownloadRemoved` 回调完成后再删除 `manifests/{id}.m3u8` 与 Room 行；对未入队 Media3 的任务（`QUEUED`/`RESOLVING`/`FAILED`），先取消对应嗅探协程（置取消屏障防迟到写回），再直接删除清单与 Room 行。
- **`PlayerScreen` 最小安全纯离线切口**：
  - `PlaybackLaunchPayload` 新增 `offlineDownloadId`、`offlineEpisodeIndex`、`offlineEpisodeTitle`、`offlineEpisodeId`、`isOfflinePlayback`；
  - 起播前**先于 `if (rule != null && ep != null)`** 检查 `isOfflinePlayback` 或按 `(bgmId, episodeId)` 查 Room 命中 `COMPLETED` 记录（确保详情选集 `rule != null` 与离线列表 `rule == null` 两条入口均优先纯离线）；
  - 命中纯离线时：① 使用 `CacheDataSource.Factory().setCache(offlineAnimeCache).setUpstreamDataSourceFactory(null).setCacheWriteDataSinkFactory(null)` 并严格对齐 `DownloadRequest` 的 `uri`/`customCacheKey`（显式跳过 `WebViewStreamSniffer` 与 `ParallelRangeDataSource`）；② 禁用 `HlsParallelPrefetcher`、`autoFallbackStep` 与纯离线断网下的 `DanmakuSocketClient` 重连/弹幕 HTTP 请求；③ `persistLocalWatchSnapshot()` 优先读取离线 `episodeIndex`、`episodeTitle` 与 `episodeId` 写回精准续播历史；④ 离线读取失败展示离线专属错误提示（返回 / 前往离线管理重下或删除，不展示“切换其他线路”）。

### 5. 对称分域存储、无死锁 `DynamicLruCacheEvictor` 与 Coil 单例统一（`AC-6`, `AC-7`）
- **物理目录布局与开放配额键**：`DomainStoragePaths(filesDir, cacheDir)` 按 `DomainId` 统一派生 `filesDir/offline/{domainId}`、`cacheDir/stream/{domainId}`、`cacheDir/meta_cover/{domainId}/{catalog_ttl,covers}`；在线流缓存上限默认 `256MB`（预设档位 `128MB / 256MB / 512MB / 1GB`），统一按开放前缀键 `stream_cache_quota_${domainId.value}` 经 `:core-common` `KeyValueStore` 持久化，绝不触碰 `DeviceSettingsStore` 既有 25 个 `KEY_*` 键。
- **无死锁 `DynamicLruCacheEvictor : CacheEvictor`**：
  - `evictorLock` 仅极短时间保护内部 `TreeSet` 与 `currentSize`，**严禁在持有 `evictorLock` 时调用任何 `Cache` 方法**（消除与 `synchronized(SimpleCache)` 的 AB-BA 死锁）；
  - `updateMaxBytes(cache, newMaxBytes)` 循环在 `evictorLock` 内选取尚未在 `attempted` 集合中的最旧 `CacheSpan` → 释放锁 → 调用 `cache.removeSpan(span)`，防止被活跃读锁定的 Span 引发死循环；
  - `clearAll(cache)` 通过遍历 `cache.keys` 调用 `cache.removeResource(key)` 清理，确保清理后同一 `SimpleCache` 内存索引完好、可继续写入新分片。
- **Coil 单例统一与一次性旧目录清理**：
  - `KiraStreamApp.newImageLoader(context)` 直接返回 `animeImageLoader`（彻底移除 `kira_image_cache` 磁盘构造，杜绝漏注 `AsyncImage` 产生第三份 `MemoryCache` 或复活旧目录），音乐域子树经 `CompositionLocal` 覆盖为 `musicImageLoader`，两者共享同一 25% `MemoryCache`；
  - 首次切入新目录后后台执行严格白名单一次性清理：`cacheDir/kira_exo_media_cache`、`cacheDir/kirastream_catalog_ttl`、`cacheDir/kira_image_cache`；仅当三项均清理完成（或不存在）时才持久化迁移完成标记（部分失败保留下次重试，绝不触碰新分域目录与 `filesDir/*`）。
- **测试基础设施**：在 `apps/android/app/build.gradle.kts` `testImplementation` 引入 `org.robolectric:robolectric`（及必要时 `androidx.compose.ui:ui-test-junit4`），让 Room `inMemoryDatabaseBuilder`、`DefaultDataSource`/`SimpleCache`、双域 Coil `ImageLoader` 与关键 Compose 语义树在本地与 Ubuntu CI 无真机真实运行，杜绝以内存 Fake DAO 冒充集成测试。

## 约束与清理

- **SQL / Room**：`kira_local.db` 独立于 `installed-rules.db` 与 `kirastream_library_v1.json`；配置 `ksp { arg("room.schemaLocation", "$projectDir/schemas") }` 并提交 schema JSON；自然主键 + `(domainId, state)` / `(domainId, groupId)` 索引。
- **Redis TTL**：`ks:catalog:relations:{bgmId}`（24h）、`ks:catalog:characters:{bgmId}`（24h）、`ks:catalog:detail:v2:{bgmId}`（1h）、`ks:catalog:search:{q}:{tag}:{limit}`（既有 `SearchCacheTTL = 10m`，无双前缀），严禁 TTL `0`；500ms 超时降级 L1。
- **HTTP / OpenAPI / Shared-Types / WS / IPC**：
  - `docs/api/openapi.yaml` 为唯一真源，同步 `packages/shared-types/src/index.ts` 与 `:core-anime` DTO；
  - Go 后端严格保持 `transport -> service -> repository` 单向依赖、错误归一化与合规 Bangumi `User-Agent`；不改 WS 协议与 Electron IPC 白名单。
- **取消、过期回调与后台生命周期**：
  - 详情 4 Tab 绑定 `viewModelScope`，`bgmId` 切换取消过期请求；
  - `SniffPriorityCoordinator` 取消后台嗅探让位前台；删除进行中任务设取消屏障防迟到写回；Android 15 `onTimeout` 优雅暂停；
  - 进程级单锁设施归 `KiraStreamApp`，`reloadContainer()` 仅关旧 `HttpClient`。
- **R8 / DEX / CI / 边界机械门禁**：
  - `:core-common/consumer-rules.pro` 显式保护 `io.github.red060324.kirastream.core.**$$serializer`、`Companion`、`serializer(...)`、`StorageTier`、`DownloadState`；
  - `.github/workflows/ci.yml` 增加 `:core-common:desktopTest :core-common:testDebugUnitTest` 及 `bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`；
  - 验证 `make compliance-scan`、`npm ci && make pre-merge`、`go test -race ./...`、Gradle 4 目标编译与单测（含 `compileKotlinIosSimulatorArm64`）及带 `-PKIRASTREAM_API_URL` 的 `:app:assembleRelease`（核验 R8 `seeds.txt`/DEX 与 API URL）。
- **不适用项说明**：WebGL 纹理/Worker 清理与 Electron 206 Range 代理本次不涉及（M1 不修改 `apps/desktop` 源码）。

## 风险与回退

|风险|可见对象与发现方式|停止与保护措施|回退路径与零数据损失边界|
|---|---|---|---|
|Android 15 `dataSync` 6h 超限或后台启动限制|Android 15 真机长批量下载用户；通过 `onTimeout` 日志与 `PAUSED` 提示发现|优雅暂停在途任务并保留已下载分片，捕获后台启动异常引导回前台续传|独立于在线播放通路，可关闭下载入口不影响看番与既有数据|
|`DynamicLruCacheEvictor` 与 `SimpleCache` 并发锁序风险|边播边调流缓存上限用户；通过多线程并发压力单测（`V-17.a`）合入前拦截|严禁在持有 `evictorLock` 期间调 `Cache` 方法，并记录 `attempted` 防锁定 Span 死循环|回退至默认 256MB 配额不影响任何持久化用户数据|
|后台嗅探阻塞前台播放或删除竞态残留孤儿文件|并发下载与看番用户；通过 `V-14.a`/`V-15.b` 协程竞态单测拦截|`SniffPriorityCoordinator` 前台抢占取消后台嗅探；删除经 `onDownloadRemoved` 后再清清单与 Room|不影响在线播放，残留临时文件在下次离线对账可安全回收|
|Ubuntu CI `-Xmx2048m` 叠加三模块+KSP+Room+Robolectric+R8 峰值内存|GitHub Actions `android-gate` 日志发现|必要时调优 Gradle worker 并行度与 Robolectric 测试分叉，不降级覆盖率|按单 PR 回退，不影响主干|
|Bangumi `/v0/search/subjects` 限流或 ECS 64MB Redis 负载|Go 脱敏访问日志错误分类与 Redis 监控发现|24h 显式 TTL + `singleflight` + 角色截断 30 条 + 仅存 `anime`/`music` 关联 + 详情回退数据集|纯新增只读路由，异常时前端降级空态/重试不影响原有目录与追番|
|旧数据与升级兼容破坏|升级老用户；通过黄金样本单测（`V-20.a`）与分域清理保护单测（`V-17.b`）合入前拦截|严禁修改 `kirastream_library_v1.json`、`installed-rules.db`、`SharedPreferences` 25 键格式；旧目录清理严格限定 3 个 `cacheDir` 白名单|即使整套 M1 按 PR 回退，老用户追番、历史、规则与全部 25 项设置零损失|
