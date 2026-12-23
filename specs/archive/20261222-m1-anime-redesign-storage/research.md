# M1：KMP `:core-common` 底座拆分、4-Tab 导航与番剧详情重构、番剧离线下载及对称分域存储

Kind: architecture
Risk: high
Branch: feat/music-ui-redesign
Base: a80b79fba8b881af972a5b98f5ae9b175f23890f

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|将底部导航重构为 4 个对等 Tab：番剧（顶栏「推荐 \| 每日放送」+ 搜索图标）、音乐（顶栏「发现 \| 榜单」+ 搜索图标 + 低调配置齿轮，无首屏工具方块，M1 直接切至 4-Tab 骨架）、收藏（顶部分段「追番 \| 歌单 \| 离线下载」，支持上下文记忆）、我的（影音足迹 + 历史/OTA + 内容来源 + 通用「存储与离线管理」+ 播放弹幕/外观/网络）|当前会话 2026-12-22 交接定稿与用户拍板：“4 选直接切 4-Tab，开始 M1 调研”|
|U-2|目标|将番剧详情页重构为 Kazumi 轻盈风格：顶部大标题 + 大海报 + 右侧「放送开始 / 人数评分五星 / Bangumi Ranked」+ 胶囊追番按钮 + 右下悬浮「开始观看/继续看」FAB（预留音乐播放时上移避让 MiniPlayer）；四 Tab 为概览（点标签跳现有 SearchScreen 普通搜番并填入 `tag:<标签>`，保留普通搜番与 AI 语义搜番两栏，不建第 3 搜索 Tab、不加多余以图搜番）、选集（4 列网格 + 线路 + 批量离线下载）、关联（Bangumi `/v0/subjects/{id}/subjects` 同时呈现系列番剧互跳 + OP/ED/OST 音乐关联）、角色（懒加载）|当前会话 2026-12-22 交接定稿共识|
|U-3|目标|在 M1 拆出四端 KMP `:core-common` 模块承载共享平台原语、开放式域标识与业务无关离线/存储/协调抽象；通过 `services/api` 新增只读 Bangumi 公开元数据接口（`rank`、关联条目、角色、`tag` 搜索）并同步跨端契约；引入 Android Room 承接离线下载索引，保持旧持久化数据 100% 兼容|当前会话 2026-12-22 用户拍板：“1/2/3 都按推荐，4 选直接切 4-Tab，开始 M1 调研”|
|U-4|目标|扩展现有 `SettingsSubRoute.STORAGE` 为通用对称「存储与离线管理」：番剧存储与音乐存储物理目录完全隔离——各自独立管理离线下载（`filesDir/offline/{anime\|music}`）、在线流缓存上限（`cacheDir/stream/{anime\|music}`）、封面与目录缓存（`cacheDir/meta_cover/{anime\|music}`），清理缓存绝不删除追番、历史、红心与歌单|当前会话 2026-12-22 交接定稿共识|
|U-5|限制|新增 Redis Key 必须声明显式 TTL、保持既有 Android 发版 APK 路径/DEX API URL 校验/CI 门禁与本地解析/播放/导航既有能力不退化|仓库规范 `AGENTS.md`、`specs/capabilities/navigation/spec.md`、`specs/capabilities/resolution/spec.md`、`specs/capabilities/playback/spec.md`、`specs/capabilities/diagnostics/spec.md`|
|U-6|限制|`:core-common` 保持面向五平台（Android/iOS/macOS/Windows/Web）的业务无关微内核，严禁包含单业务域概念、封闭业务枚举或中心化平台布尔能力清单；垂直业务插件彼此零依赖、仅单向依赖 `:core-common`；平台差异优先通过窄 Port 构造注入（Capability by Presence）|当前会话 2026-12-22 用户架构拍板与已合入主干规范 `AGENTS.md`、`ARCHITECTURE.md`、`.agents/skills/kirastream-kmp-architecture/SKILL.md`|
|F-1|现状|`apps/android` 当前包含 `:app`（`targetSdk = 35`）与 `:core-anime`（4 目标：Android/Desktop/iOS Arm64/iOS Sim），Kotlin 2.1.0 + AGP 8.7.3 + Ktor 3.1.0 + Okio 3.10.2 + Media3 1.5.1 + Coil 3.0.4；`PlatformHttp`/`PlatformStorage`/`PlatformPrimitives`/`UrlUtils` 位于 `:core-anime` 的 `core` 包，`KtorApiSupport` 位于 `data.remote` 包且为 `internal`；`proguard-rules.pro` 与 `core-anime/consumer-rules.pro` 仅保护 `data.**` 未保护 `core.**`|`apps/android/settings.gradle.kts#L1-L24`、`apps/android/gradle/libs.versions.toml#L1-L71`、`apps/android/core-anime/build.gradle.kts#L1-L110`、`apps/android/app/build.gradle.kts#L1-L20`、`apps/android/core-anime/consumer-rules.pro#L1-L27`|
|F-2|现状|Go 后端 `CatalogHandler`/`CatalogService`/`BangumiClient` 与 `openapi.yaml`/`shared-types`/`:core-anime`（含 `CatalogTtlCache.CachedAnime`）均缺少 `AnimeSummary.rank`、`/relations` 与 `/characters` 路由；`CatalogService.SearchAnimes` 强制要求 `q != ""` 且缓存键不含 `tag`；`main.go` 默认上游顺序为 `bangumi_dataset,bangumi,anilist`，其中 `BangumiDatasetProvider` 不含 Bangumi `rank`、`tag` 搜索、关联与角色且返回英文类型与合成选集|`services/api/internal/domain/catalog.go#L14-L55`、`services/api/internal/repository/bangumi_client.go#L51-L116`、`services/api/internal/service/catalog_service.go#L135-L161`、`services/api/internal/transport/catalog_handler.go#L56-L62`、`services/api/cmd/server/main.go#L24-L54`|
|F-3|现状|`KiraNavGraph` 当前底栏为 4 个旧路由（`popular`/`calendar`/`favorites`/`settings`），使用 `SharedTransitionLayout`、`PosterSession` 与固定 `barHeight`；`PopularScreen` 顶栏有「AI 找番」按钮且列表顶部含未装规则提示、继续看横滑条、排序/题材筛选与 AI 导视横幅；`CalendarScreen` 顶栏承载季度选择与「一起看」入口及行内排序；`DetailScreen` 当前为单列滚动页，活跃快捷操作为「追番 / 找相似番 / 复制番名」（`showDiagnosticsDialog` 为不可达死代码，真实规则诊断位于「我的 → 高级网络与诊断」），点击标签误跳 AI 找番，选集不内嵌于详情页；`SettingsScreen` 另含「关于 KiraStream」子页|`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L172-L246`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/popular/PopularScreen.kt#L177-L385`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/calendar/CalendarScreen.kt#L202-L254`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L1030-L1200`|
|F-4|现状|当前 Android 缓存未分域且流缓存上限写死：目录缓存 `cacheDir/kirastream_catalog_ttl`（16MB）、单一 Coil `SingletonImageLoader`（占 25% 堆内存 + 100MB 盘缓存 `cacheDir/kira_image_cache`，全仓 `Poster`/`PreloadPosters`/`AsyncImage` 共用）、单一 ExoPlayer `SimpleCache` `cacheDir/kira_exo_media_cache`（硬编码 256MB）；持久化用户数据位于 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db` 与 `SharedPreferences`（`DeviceSettingsStore` 实际为 25 个 `KEY_*` 持久化键）；`AndroidManifest.xml` 仅声明 `INTERNET`|`apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L149-L186`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/KiraMediaCache.kt#L47-L106`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L688-L725`、`apps/android/app/src/main/AndroidManifest.xml#L1-L35`|
|F-5|现状|番剧视频流通过 `WebViewStreamSniffer`（全局单 `sniffMutex` + `Application` 上下文离屏 WebView）嗅探得到含 `Referer`/`User-Agent`/`Cookie` 的 `SniffedMediaStream`（POST/Blob m3u8 由 `:core-anime` 的 `M3u8LocalRewriter` 改写为本地 `file:///` 清单写入 `cacheDir/kira_sniffed_playlists/` 并带 6 小时自动淘汰）；`PlayerScreen` 对非 HLS MP4 走 `ParallelRangeDataSource` 绕过 `SimpleCache`，起播就绪后启动 `HlsParallelPrefetcher`，出错时触发 `autoFallbackStep` 在线回退|`apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L40-L125`、`apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/M3u8LocalRewriter.kt#L55-L79`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L329-L456`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L600-L660`|

## 用户现场与影响

本项目在 PR #49（`a80b79f`）已完成 Android 核心层向 KMP `:core-anime` 的迁移。基于该四端底座，用户决定分四期（M1→M4）落地「番剧体验重构 + 音乐扩展」双核架构，并已拍板本轮 M1 的四项关键决策：① 在 M1 拆出 `:core-common`；② 番剧 `rank`、关联、角色与 `tag:` 搜索由 Go 后端 `services/api` 新增只读公开元数据接口并同步跨端契约；③ 从 M1 离线下载索引起引入 Room，旧持久化数据原封不动；④ 底栏直接切换为最终 4-Tab（番剧 / 音乐 / 收藏 / 我的），音乐 Tab 在 M1 仅呈轻量占位引导（不引入 `:core-music` 或音频播放）。

受影响对象横跨：
- Go 云端服务 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types`（新增只读 Bangumi 公开元数据字段/路由与显式 Redis TTL）；
- `apps/android` KMP 模块结构（新增 `:core-common`、扩展 `:core-anime`、更新 `.github/workflows/ci.yml` 与 R8 混淆保护）；
- `:app` 导航壳、番剧首页/时间表合并、番剧详情页四 Tab 重构、搜索页 `tag:` 承接、番剧批量离线下载服务与离线播放通路、对称分域存储与缓存管理及 Room 本地库。

环境区分与限制：
- **本地替代环境**：macOS Apple Silicon，OpenJDK 17.0.21.1，Gradle 9.9.4，Android SDK 位于 `$HOME/Library/Android/sdk`；无完整 Xcode（可编 iOS `klib`，不可跑 iOS 模拟器测试），无 Robolectric 与连接真机；当前新 worktree 尚未执行 `npm ci`，因此 TS typecheck 需在执行 `npm ci` 后复验。
- **CI 原始环境**：GitHub Actions `ubuntu-latest`，Go 1.22，Node 22，Temurin JDK 17，Gradle 8.10.2（`-Xmx2048m`），运行 `pre-merge-gate` 与 `android-gate`（不跑 iOS 编译任务）；发版工作流 `.github/workflows/release-android.yml` 在后端文件变更时要求匹配 `deploy-backend.yml` 成功并检查 Release APK `classes*.dex` 含生产 API URL。

## 当前实现和替代解释

为避免“假可行”与隐蔽回归，我们逐模块追踪了入口、异常出口、资源生命周期、已有能力契约与 Media3 字节码，并做了隔离 Gradle 探针实验：

### 1. `:core-common` 拆分、包归属、R8 保护与 Room 2.7.0 / KSP 兼容性
- **精确包与符号边界**：全仓审计证实：
  - `io.github.red060324.kirastream.core` 下仅 `PlatformHtml.kt`（依赖 `Jsoup`）和 `RuleStorageException` 属于番剧规则专属，留存 `:core-anime`；其余 `PlatformHttp.kt`（含同模块 `internal` 辅助函数 `isCommonWebSocketNotFound`/`isCommonTimeoutException`）、`PlatformStorage.kt`、`PlatformPrimitives.kt`、`UrlUtils.kt` 均完全领域无关，原包名下沉至 `:core-common`。
  - `KtorApiSupport.kt` 实际位于 `io.github.red060324.kirastream.data.remote` 包且 `KtorApiJson`/`createSharedApiHttpClient`/`decodeBodyOrThrow` 为 `internal`（`KtorApiSupport.kt#L1-L35`）。迁入 `:core-common` 时**保持 `io.github.red060324.kirastream.data.remote` 包名不变并提升为 `public`**，从而零改写 `CatalogApi`/`DanmakuApi`/`SyncApi`/`AiApi` 的 import。
  - `LoadTimings.kt` 在 `:core-anime`（纯 KMP 内存日志流）与 `:app`（`HttpTiming`/`PosterTiming`）的分工保持不动。
- **R8 / ProGuard 保护盲区（关键核查）**：`apps/android/app/proguard-rules.pro#L6-L14` 与 `apps/android/core-anime/consumer-rules.pro#L6-L13` 当前**仅保护 `io.github.red060324.kirastream.data.**`** 的序列化器与 `Companion`，未覆盖 `io.github.red060324.kirastream.core.**`。`:core-common` 新增的 `@Serializable` 业务无关模型与枚举（`DomainId`、`StorageTier`、`StorageDomainRegistration`、`OfflineDownloadItem`、`DownloadState` 及离线每集请求头载荷）必须由新增的 `:core-common/consumer-rules.pro` 显式 `-keep` `io.github.red060324.kirastream.core.**$$serializer`、`Companion`、`serializer(...)` 及枚举，并在实施阶段核验 Room 2.7.0 consumer proguard rules 与 R8 `mapping.txt`/`usage.txt` 留存。
- **Room 2.7.0 + KSP 兼容性探针**：Room `2.6.1` 在 Kotlin 2.1.0 + KSP `2.1.0-1.0.29` 下存在元数据版本兼容风险，而 **Room `2.7.0`** 原生适配 Kotlin 2.1.0 + KSP `2.1.0-1.0.29`。隔离探针（`evidence/m1-gradle-room-probe.txt`）已在本地替代环境验证 `:core-common`（4 目标）← `:core-anime`（4 目标）← `:app`（Room 2.7.0 + KSP `2.1.0-1.0.29` + Media3 1.5.1 + Coil 3.0.4 + R8 `assembleRelease`）编译与打包全绿（203 任务，1m 26s）。

### 2. Go 后端 `MultiCatalogProvider` 路由、`rank` 字段位置、`tag` 搜索契约与缓存穿透
- **Bangumi `rank` 字段真实位置**：核对 Bangumi OpenAPI v0 规范与示例（`E-8`、`E-27`）证实，`POST /v0/search/subjects` 响应条目将 `rank` 置于**顶层字段 `rank`**（`rating` 内仅含 `score`/`total`/`count`），而 `/v0/subjects/{id}` 亦返回 `rating.rank`（或顶层 `rank`）。因此 `BangumiClient` 解码 `bgmSubjectDetail` 与 `bgmV0SearchSubject` 必须**同时解析顶层 `rank` 与 `rating.rank`**（优先非零值），避免搜索/推荐/榜单结果静默丢 `rank`。
- **生产上游路由与详情降级策略**：`services/api/cmd/server/main.go#L24-L54` 默认 `KIRASTREAM_CATALOG_ORDER = "bangumi_dataset,bangumi,anilist"`（且 `deploy/docker-compose.ecs.yml` 未覆写）。`BangumiDatasetProvider.FetchAnimeDetail`（`L514-L573`）不仅无 `rank`，还返回英文 AniList 类型与假造的 `Episode 1..48`；若只以 `rank == 0` 触发补查，会导致确实无排名的冷门番每次都重复回源。更干净的策略是：**详情查询链路优先使用 `BangumiClient`（提供真实中文标签、真实分集与 `rank`），仅当 `BangumiClient` 不可用/超时时回退 `BangumiDatasetProvider`/AniList**；同时升级后 Redis 旧缓存 `ks:catalog:detail:{bgmId}`（1h TTL）自然过期或通过键版本隔离，UI 在 `rank <= 0` 时隐藏 `Ranked` 徽章而不展示 `#0`。
- **纯 `tag:` 搜索与现行参数/缓存键冲突**：
  - 当前 `CatalogService.SearchAnimes`（`catalog_service.go#L135-L161`）强制要求 `q != ""`（否则返回 `400 ErrInvalidParam`）且 `cacheKey` 为 `strings.ToLower(q):limit`（不含 `tag`）；`BangumiClient.SearchAnimes`（`L369`）走旧版 `GET /search/subject/{keyword}`（不支持 `filter.tag`）；而 `FetchPopular` 的 `POST /v0/search/subjects` 强加了 `tag=["日本"]` 与 `rank` 区间过滤，不可直接复用。
  - 因此 M1 必须：① 放宽 `GET /api/v1/catalog/search` 允许 `q` 与 `tag` **至少其一非空**（同时保留仅传 `q` 的向后兼容），缓存键升级为含 `tag` 的归一化键（如 `search:{lower(q)}:{lower(tag)}:{limit}`）；② 在 `BangumiClient` 新增专门的带 `tag` 搜索方法（调用 `POST /v0/search/subjects`，**不注入默认 `"日本"` 或 `rank` 限制**），经 `MultiCatalogProvider` 可选能力接口直达 `BangumiClient`。
- **客户端与服务端缓存对齐及安全日志**：
  - 客户端 `CatalogTtlCache.kt#L48-L58` 的 `CachedAnime` 必须同步新增 `rank: Int = 0`（默认 `0` 向后兼容旧磁盘缓存），否则详情页命中本地 24h 缓存后 `Ranked` 会静默消失；
  - `FetchRelations`（`GET /v0/subjects/{id}/subjects`）与 `FetchCharacters`（`GET /v0/subjects/{id}/characters`）经 `MultiCatalogProvider` 可选接口直达 `BangumiClient`，服务端 `RedisCatalogStore` 与 `MemoryCatalogStore` 新增显式 TTL（24h，严禁 `0`）与 `singleflight`，客户端 `CatalogTtlCache` 增加对应 7 天 TTL 盘缓存；`access_log.go#L35-L49` 对新路由自动脱敏记录模板。

### 3. 导航合并、番剧详情四 Tab 重构与既有能力基线对照
- **既有 UI 入口完整去向（防误删回归）**：
  - `PopularScreen`（`PopularScreen.kt#L177-L385`）合并进「番剧 → 推荐」子页后：顶栏收敛为「推荐 | 每日放送 + 搜索图标」，点击搜索图标进入保留双栏（`AI 语义导视 | 精确搜番名`）的 `SearchScreen`；列表顶部的**未装规则提示条**、**「继续看」横滑条（`PopularContinueWatchingStrip`）**与**轻量「AI 语义导视」入口横幅**在「推荐」子页内继续保留（不丢 AI 搜番与续看触达）。
  - `CalendarScreen`（`CalendarScreen.kt#L202-L254`）合并进「番剧 → 每日放送」子页后：原顶栏的季度选择器与**「一起看」按钮**完整保留在「每日放送」子页顶部工具行中。
  - `DetailScreen`（`DetailScreen.kt#L1052-L1200`）重构为 Kazumi 轻盈 4 Tab（`概览 | 选集 | 关联 | 角色`）后：顶部保留大标题 + 大海报（点击放大与 `PosterSession` 共享过渡）+ 右侧「放送开始 / 评分五星+人数 / Bangumi Ranked」+ 胶囊追番按钮；既有活跃快捷操作**「找相似番（AI）」「复制番名」**保留在概览操作条中不丢失（源码复核证实 `DetailScreen.kt#L199` 的 `showDiagnosticsDialog` 为从未置真的死代码，真实规则诊断入口位于「我的 → 高级网络与诊断」并原样保留）；**概览 Tab 标签点击**从原误跳 AI 找番（`L1163`）修正为跳转现有 `SearchScreen` 普通搜番栏并自动填入 `tag:<标签>` 检索。
- **既有能力基线冲突显式盘点**：
  - `resolution.source-order`（`specs/capabilities/resolution/spec.md#L35-L42`）规定“每源默认预览最可信一条，可展开手选，点击才获取该条选集”。因此「选集」Tab 保留静默并发预检与 `SourceSheet`，不未经选择擅自批量抓全部规则选集：若已有 `savedWatchRecord` 或用户已选源，直接在选集 Tab 展示 4 列网格 + 线路切换 + 批量离线下载；未选源时展示预检状态/「选择播放源」条与 Bangumi 放送章节 4 列网格（点击触发选源）。
  - `navigation.poster`（`specs/capabilities/navigation/spec.md#L5-L12`）：合并「推荐 | 每日放送」至同一顶层 Tab（如子页切换或 Pager）时，两子页各自保持独立 `rememberPosterKey` 且切换子页不触发跨页共享元素飞跃。
  - `resolution.android-parity-and-data`（`specs/capabilities/resolution/spec.md#L89-L93`）：原基线规定 `cacheDir/kirastream_catalog_ttl` 路径不变且零 UI 改动（并误将 `DeviceSettingsStore` 25 个 `KEY_*` 记为 26 键）；M1 正式 Spec 中将对该能力显式标注 `MODIFIED`，明确仅迁移临时目录缓存路径与重构导航/详情 UI，持久化用户数据（`kirastream_library_v1.json`、`installed-rules.db`、`SharedPreferences` 全部 25 键）继续 100% 兼容。

### 4. 番剧批量离线下载、Android 15 FGS 约束与 `PlayerScreen` 离线通路
- **Android 15（`targetSdk = 35`）前台下载服务硬约束（字节码实证）**：`apps/android/app/build.gradle.kts#L13` 声明 `targetSdk = 35`。对本地 Media3 1.5.1 `DownloadService$ForegroundNotificationUpdater.update()` 字节码反编译证实，其硬编码调用 `Util.setForegroundServiceNotification(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC (1), "dataSync")`。因此 `AndroidManifest.xml` 必须声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS` 与 `<service android:foregroundServiceType="dataSync" />`，并显式处理 Android 15 `dataSync` 6 小时前台限时（超限优雅暂停并保留断点续传）及后台启动受限异常（`ForegroundServiceStartNotAllowedException`）。
- **自定义 `KiraAnimeDownloaderFactory` 与 `file:///` 本地表强制持久化**：
  - Media3 1.5.1 `DefaultDownloaderFactory` 使用单一静态 `CacheDataSource.Factory` 且通过反射构造 `HlsDownloader`，无法按集注入不同番剧规则的 `Referer`/`User-Agent`/`Cookie` 且存在 R8 反射裁剪风险；因此必须实现 `KiraAnimeDownloaderFactory`，从 `DownloadRequest.data` 解码每集请求头、**以 `DefaultDataSource.Factory(context, okHttpFactory)` 包装上游（保证可同时读取 `https://` 与本地 `file:///` 清单）**、绑定 `filesDir/offline/anime` 的 `SimpleCache(NoOpCacheEvictor())`，并直接显式实例化 `HlsDownloader` / `ProgressiveDownloader`。
  - 因 `M3u8LocalRewriter.kt#L63-L70` 会对 `cacheDir/kira_sniffed_playlists/` 执行 6 小时自动淘汰且会被清缓存删除，嗅探得到本地 `file:///` 清单时**必须强制复制持久化到 `filesDir/offline/anime/manifests/`** 后再入队，不可跳过复制。
  - **嗅探优先级与单一数据库提供器**：后台批量离线嗅探与 `PlayerScreen` 共用 `WebViewStreamSniffer.sniffMutex`，下载调度器须串行逐集嗅探并在前台播放请求到来时主动让出/取消当前后台嗅探；`StandaloneDatabaseProvider`（字节码证实固定打开 `exoplayer_internal.db`）须全进程**共享单一实例**供给在线 `SimpleCache`、离线 `SimpleCache` 与 `DefaultDownloadIndex`，防止多 SQLiteOpenHelper 实例锁争用。
- **`PlayerScreen` 离线起播全链路断点补齐**：
  - 实查 `PlayerScreen.kt#L357,L420,L612-L660`：非 HLS MP4 在线播放走 `ParallelRangeDataSource`（绕过 `SimpleCache`）；就绪后自动启动 `HlsParallelPrefetcher`；出错时触发 `autoFallbackStep` 在线回退；且当从「收藏 → 离线下载」进入或规则已删/飞行模式时 `payload.rule` 可能为空。
  - 因此离线播放必须通过明确的 `PlaybackLaunchPayload`（携带 `offlineDownloadId` / `offlineCacheKey` / `isOfflinePlayback` 或在起播前按 `(bgmId, episodeId)` 查 Room `OfflineDownloadDao` 命中 `COMPLETED` 记录）：① 无论 HLS 还是 MP4 均走绑定 `offlineAnimeCache` 且 `upstreamDataSourceFactory = null` 的纯离线 `CacheDataSource.Factory`（显式绕过 `ParallelRangeDataSource` 与 WebView 嗅探）；② 禁止启动 `HlsParallelPrefetcher` 与 `autoFallbackStep` 在线重试；③ 保持 `resolveEpisode` 的 `episodeId` 与本地播放进度续播记录一致，断网时弹幕/云同步静默降级不阻断起播。

### 5. 对称分域存储、`DynamicLruCacheEvictor`、Coil 共享内存池与旧缓存迁移
- **物理目录对称隔离与旧目录一次性清理**：
  - 持久化离线目录：`filesDir/offline/anime/` 与 `filesDir/offline/music/`；
  - 在线流缓存目录：`cacheDir/stream/anime/` 与 `cacheDir/stream/music/`；
  - 封面与目录缓存目录：`cacheDir/meta_cover/anime/{catalog_ttl,covers}` 与 `cacheDir/meta_cover/music/{catalog_ttl,covers}`；
  - 首次切换新目录后，后台异步执行一次性孤儿清理，回收旧版 `cacheDir/kira_exo_media_cache`、`cacheDir/kirastream_catalog_ttl` 与 `cacheDir/kira_image_cache`（合计最多约 372MB 残留空间），且绝不触碰 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 25 键与 `kira_local.db`。
- **`SimpleCache` 动态上限**：`LeastRecentlyUsedCacheEvictor.maxBytes` 为 `final` 且同目录不可双开 `SimpleCache`；通过实现公开接口 `CacheEvictor` 的 `DynamicLruCacheEvictor`，可在不重建 `SimpleCache` 的前提下运行时调整在线流缓存上限并立即驱逐超出部分，清理时遍历 `cache.keys` 调用 `removeResource`。
- **Coil 双域封面隔离且防 OOM**：实查 `KiraStreamApp.kt#L172` 与 `Poster.kt#L77,L96,L97,L117`，全仓图片均用单一 `SingletonImageLoader`（占 25% 堆内存）。若按域拆分 `animeImageLoader`（盘缓存 `cacheDir/meta_cover/anime/covers`）与 `musicImageLoader`（盘缓存 `cacheDir/meta_cover/music/covers`），**两个 `ImageLoader` 必须共享同一个 `MemoryCache` 实例**（维持总内存上限 25% 不翻倍），并通过 `CompositionLocal` 注入 `Poster` / `PosterZoom` / `PreloadPosters` / `KiraBackdropHeader` 等组件，避免内存翻倍 OOM 并保留 `CoverFallbackInterceptor` 与 `PosterTiming`。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/settings.gradle.kts#L1-L24|Base|核对模块声明与 Maven 仓库|仅包含 `:app`、`:core-anime`，仓库为 `google()` + `mavenCentral()`|
|E-2|源码|apps/android/core-anime/build.gradle.kts#L1-L110|Base|核对 KMP 目标、依赖与 `jvmCommonMain`/`iosMain` 配置|已配 4 目标、`applyDefaultHierarchyTemplate()`、`Ktor 3.1.0`、`Okio 3.10.2`、`Jsoup 1.18.3`|
|E-3|源码|apps/android/gradle/libs.versions.toml#L1-L71|Base|核对工具链与库版本|Kotlin 2.1.0、AGP 8.7.3、Media3 1.5.1、Coil 3.0.4，无 Room/KSP|
|E-4|实验|evidence/m1-baseline-audit.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Gradle 9.9.4 Base|运行合规扫描、Go `-race`、`:core-anime`/`:app` 单测、符号/ProGuard 审计与 Media3 1.5.1 `javap -c` 字节码核查|Go 6 包与 Android/KMP 3 组单测全绿（74/74/52）；确认 `KtorApiSupport` 在 `data.remote` 且 `proguard`/`consumer-rules` 未保护 `core.**`；实证 `DownloadService` 硬编码 `dataSync` 前台类型、`StandaloneDatabaseProvider` 固定开 `exoplayer_internal.db`、`DefaultDownloaderFactory` 反射与静态 Header 限制及 `CacheEvictor` 为公开接口|
|E-5|实验|evidence/m1-gradle-room-probe.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Gradle 9.9.4 无 Xcode|隔离工程验证 `:core-common`（4 目标）← `:core-anime`（4 目标）← `:app`（Room 2.7.0 + KSP 2.1.0-1.0.29 + Media3 1.5.1 + Coil 3.0.4 + R8 Release）|203 任务全部 `BUILD SUCCESSFUL`（1m 26s），涵盖 `:core-common`/`:core-anime` 四端编译、Android/Desktop 单测及 `:app` KSP/R8 Release 打包|
|E-6|源码|services/api/cmd/server/main.go#L24-L54|Base|核查生产目录上游组合顺序|默认 `KIRASTREAM_CATALOG_ORDER="bangumi_dataset,bangumi,anilist"`，`BangumiDatasetProvider` 位于 `BangumiClient` 之前|
|E-7|源码|services/api/internal/repository/bangumi_dataset_provider.go#L443-L573|Base|核查 `BangumiDatasetProvider` 搜索与详情实现|本地子串搜索不支持 `tag` 过滤；详情无 `rank`、返回英文类型与合成 `Episode 1..48`|
|E-8|源码|services/api/internal/repository/bangumi_client.go#L51-L116|Base|核查 Bangumi DTO 定义|`bgmRating` 仅含 `score`/`total`，`bgmV0SearchSubject` 仅含 `score` 均未解析 `rank`；无 `/subjects/{id}/subjects` 与 `/characters`|
|E-9|源码|services/api/internal/repository/multi_catalog_provider.go#L116-L163|Base|核查多源可选能力路由模式|`FetchPopular` 与 `FetchSeasonCalendar` 通过可选接口跳过 `BangumiDatasetProvider` 直达 `BangumiClient`|
|E-10|源码|services/api/internal/service/catalog_service.go#L135-L161|Base|核查 `SearchAnimes` 参数校验与缓存键|当前要求 `q != ""`（否则 400），缓存键为 `lower(q):limit` 不含 `tag`|
|E-11|源码|services/api/internal/repository/redis_cache.go#L1-L94|Base|核查 Redis 目录缓存键与 TTL 实现|所有 Redis Key 均带显式 TTL 与 500ms 超时，失败降级至 L1 `MemoryCatalogStore`|
|E-12|源码|services/api/internal/transport/access_log.go#L35-L49|Base|核查安全路由日志匹配规则|所有带 HTTP 方法前缀注册的 `ServeMux` 路由自动脱敏输出路由模板|
|E-13|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/local/CatalogTtlCache.kt#L48-L58|Base|核查本地目录缓存模型|`CachedAnime` 无 `rank` 字段，直接复用会令缓存命中后丢失 `Ranked`|
|E-14|源码|apps/android/core-anime/consumer-rules.pro#L1-L27|Base|核查 `:core-anime` R8 消费者规则|仅保护 `io.github.red060324.kirastream.data.**`，未覆盖 `core.**`|
|E-15|源码|apps/android/app/build.gradle.kts#L1-L20|Base|核查 Android 编译与目标 SDK 版本|`compileSdk = 35`、`minSdk = 26`、`targetSdk = 35`（受 Android 15 FGS `dataSync` 规则强约束）|
|E-16|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L172-L246|Base|核查当前底栏与共享过渡布局|当前为 `popular`/`calendar`/`favorites`/`settings` 4 Tab，由 `SharedTransitionLayout` + `PosterSession` + `barHeight` 保护|
|E-17|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/popular/PopularScreen.kt#L177-L385|Base|核查「推荐」页现有入口与横幅|顶栏含搜索胶囊+「AI 找番」，列表顶含未装规则提示、`PopularContinueWatchingStrip` 与 AI 导视横幅|
|E-18|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L1030-L1200|Base|核查当前详情页结构与标签行为|单列滚动，含追番/找相似番/复制番名快捷栏；L1163 点击标签跳 AI 找番而非普通搜番 `tag:`；选集未内嵌|
|E-19|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/KiraMediaCache.kt#L47-L106|Base|核查 ExoPlayer 流缓存实现|硬编码 `DISK_CACHE_BYTES = 256MB`、固定目录 `cacheDir/kira_exo_media_cache`、单 `SimpleCache` 实例|
|E-20|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L350-L660|Base|核查播放器 MP4/HLS 起播与嗅探分支|非 HLS MP4 走 `ParallelRangeDataSource` 绕过 `SimpleCache`；`rule != null && ep != null` 进入嗅探，L612 就绪启动 `HlsParallelPrefetcher`|
|E-21|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L149-L186|Base|核查 Coil 3 全局图片缓存配置|单一 `SingletonImageLoader`（25% 内存 + `cacheDir/kira_image_cache` 100MB 盘缓存），番剧与音乐未物理隔离|
|E-22|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/M3u8LocalRewriter.kt#L55-L79|Base|核查本地重写 m3u8 路径与清理逻辑|写入 `cacheDir/kira_sniffed_playlists/` 并每次自动删除超 6 小时旧文件|
|E-23|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L123-L125|Base|核查离屏流媒体嗅探并发模型|使用全局单一 `sniffMutex` 串行执行 `Application` 上下文离屏 WebView 嗅探|
|E-24|源码|apps/android/app/src/main/AndroidManifest.xml#L1-L35|Base|核查 Android 清单权限与服务注册|仅声明 `INTERNET` 与 `MainActivity`，尚无前台下载服务权限与 `DownloadService` 声明|
|E-25|源码|.github/workflows/ci.yml#L61-L87|Base|核查 CI Android 门禁命令|`ubuntu-latest` + Gradle 8.10.2 执行 `:core-anime:desktopTest :core-anime:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`|
|E-26|源码|.github/workflows/release-android.yml#L85-L105|Base|核查后端变更联动发布门禁|修改 `services/api/` 时发布工作流自动等待同提交 `deploy-backend.yml` 成功后才打正式 APK|
|E-27|外部|https://bangumi.github.io/api/|Bangumi OpenAPI v0，2026-12-22 检索核对|核实 `/v0/subjects/{subject_id}/subjects`、`/v0/subjects/{subject_id}/characters` 与 `POST /v0/search/subjects` 响应结构|关联含 `id/type(2=动画,3=音乐)/name/name_cn/relation/images`；角色含 `id/name/relation/images/actors`；`POST /v0/search/subjects` 返回顶层 `rank` 与 `rating.score`/`rating.total`|
|E-28|外部|https://developer.android.com/jetpack/androidx/releases/room|Room 2.7.0 + KSP 2.1.0-1.0.29，2026-12-22 检索核对|核实 Kotlin 2.1.0 与 Room 版本匹配|Room 2.7.0 适配 Kotlin 2.1.0 与 KSP 2.1.0-1.0.29（规避 Room 2.6.1 元数据不兼容风险）|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|在本地替代环境（macOS + Gradle 9.9.4 + 无 Xcode）下，`:core-common`（4 目标）← `:core-anime`（4 目标）← `:app`（Room 2.7.0 + KSP `2.1.0-1.0.29` + Media3 1.5.1 + Coil 3.0.4）可通过四端编译、Android/Desktop 单测及 R8 Release 打包；且源码审计证实 `PlatformHtml`/`RuleStorageException` 留 `:core-anime`、`KtorApiSupport` 保留 `data.remote` 包名提升 `public`、`:core-common` 须自配 `consumer-rules.pro` 保护 `core.**` 序列化器|E-1 E-2 E-3 E-4 E-5 E-14 E-25 E-28|实施阶段须验证 R8 `mapping.txt`/`usage.txt` 留存 `:core-common` 序列化器与 Room 生成类，并在 Ubuntu CI Gradle 8.10.2/-Xmx2048m 实测三模块构建与单测|是|
|R-2|高可信推断|在 Go 后端同时兼容解析顶层 `rank` 与 `rating.rank`、详情优先 `BangumiClient`（失败回退 `BangumiDatasetProvider`）、放宽 `/api/v1/catalog/search` 允许 `q`/`tag` 至少其一非空并将 `tag` 纳入缓存键、新建无默认 `"日本"`/`rank` 限制的 `POST /v0/search/subjects` 能力接口、新增显式 24h TTL 的 `relations`/`characters` 路由并同步更新 `openapi.yaml`/`shared-types` 与客户端 `CatalogTtlCache.CachedAnime.rank`，可打通 M1 番剧详情与 `tag:` 搜索全链路|E-6 E-7 E-8 E-9 E-10 E-11 E-12 E-13 E-26 E-27|实施阶段以 Go `-race`（覆盖默认上游顺序下的详情/`rank`/纯 `tag` 搜索/组合搜索/显式 Redis TTL/脱敏访问日志）与 KMP `CatalogRepositoryTest`/`CatalogTtlCacheTest` 验证零串台与旧缓存兼容|是|
|R-3|已验证|Media3 1.5.1 字节码实证：`media3-exoplayer`/`hls`/`datasource`/`database` 已内置离线组件与公开 `CacheEvictor` 接口；`DownloadService` 在 `targetSdk = 35` 下强制使用 `dataSync` 前台服务类型；`DefaultDownloaderFactory` 存在反射与静态 Header 限制；`StandaloneDatabaseProvider` 固定打开 `exoplayer_internal.db`；`M3u8LocalRewriter` 写入 `cacheDir` 且带 6 小时淘汰|E-4 E-15 E-19 E-22 E-24|无反例推翻既有字节码事实，所有离线下载与存储方案须严格满足上述硬约束|是|
|R-4|高可信推断|采用自定义 `KiraAnimeDownloaderFactory`（解码每集 Header、`DefaultDataSource` 包装、零反射）、强制将本地 `file:///` 清单复制到 `filesDir/offline/anime/manifests/`、全进程共享单一 `StandaloneDatabaseProvider`、`DynamicLruCacheEvictor` 实时限额、`PlayerScreen` 离线直读通路（绕过 `ParallelRangeDataSource`、禁预取与在线回退）、双域 Coil `ImageLoader` 共享单一 `MemoryCache` 及一次性清理三大旧缓存目录，可在零数据损失与不翻倍内存下实现番剧离线下载与对称分域存储|E-4 E-15 E-19 E-20 E-21 E-22 E-23 E-24|实施阶段通过 JVM 单测验证 `DynamicLruCacheEvictor`、物理目录隔离、清缓存保离线/库数据、离线播放分支路由与嗅探让出；真机 FGS `dataSync` 行为按 `R-6` 单独追踪|是|
|R-5|高可信推断|在保留 `PopularScreen` 既有续看/未装规则/AI 导视横幅、`CalendarScreen`「一起看」、`DetailScreen` 既有找相似番/复制番名/诊断入口、`PosterSession` 独立 key 与 `resolution.source-order`（点击源条目才抓选集）的前提下，可切至 4-Tab（番剧/音乐占位/收藏/我的）与番剧详情 4 Tab 重构，并在正式 Spec 对 `resolution.android-parity-and-data` 显式声明 `MODIFIED`|E-16 E-17 E-18|正式方案阶段逐条核对 `navigation/spec.md`、`resolution/spec.md` 与 `playback/spec.md` 的 `MODIFIED`/`ADDED` 处置，测试计划覆盖横竖屏、大字体、关闭动画与子页切换|是|
|R-6|未知|Android 15 真机 `dataSync` 6h 超时/后台启动限制与国产 ROM 后台 WebView 嗅探冻结表现、Bangumi v0 `/v0/search/subjects` 线上限流与 ECS（256MB 内存 / 64MB Redis）负载表现、Ubuntu CI `-Xmx2048m` 下三模块+KSP+Room+R8 实际峰值内存，以及 iOS 运行时行为（无 Xcode）均属自动化未测边界|无|在正式方案与交付报告中诚实标注真机/线上/CI 验证边界，不在无实测前承诺下载提速百分比|否|

## 选择与限制

- **采用方案（M1 独立可验收架构）**：
  1. **KMP 底座**：新增业务无关微内核 `:core-common`（4 目标，`android.namespace = "io.github.red060324.kirastream.core.common"`，自配 `consumer-rules.pro` 保护 `core.**` 序列化器与枚举），下沉 `PlatformHttp`/`PlatformStorage`/`PlatformPrimitives`/`UrlUtils`（保 `core` 包）与 `KtorApiSupport`（保 `data.remote` 包并提升 `public`），新增开放式域标识 `DomainId`、`StorageTier`、`StorageDomainRegistration`/`DomainStorageUsage`/`DomainStoragePort`、`OfflineDownloadItem`/`DownloadState`/`OfflineDownloadStore`/`OfflineDownloadEngine`、`MediaFocusCoordinator` 与全局偏好窄接口 `AppPreferences`（零封闭业务枚举、零平台布尔能力清单）；`:core-anime` 以 `api(project(":core-common"))` 衔接并注册 `AnimeDomainId = DomainId("anime")`，新增 `AnimeSummary.rank`、`RelatedSubject`、`AnimeCharacter`、`AnimeSearchQuery`（解析 `tag:`）及 `CatalogTtlCache.CachedAnime.rank`。
  2. **云端公开元数据与跨端契约**：在 `services/api` 补齐 `rank`（兼容顶层 `rank` 与 `rating.rank`，详情链路优先 `BangumiClient` 并在不可用时回退 `BangumiDatasetProvider`）、`GET /api/v1/catalog/animes/{bgmId}/relations`、`GET /api/v1/catalog/animes/{bgmId}/characters` 与放宽 `q`/`tag` 二选一非空的 `GET /api/v1/catalog/search`（含 `tag` 缓存键与不注入默认 `"日本"`/`rank` 限制的 `POST /v0/search/subjects` 能力接口），所有新 Redis Key 配显式 TTL（24h），同步更新 `docs/api/openapi.yaml`、`packages/shared-types/src/index.ts`。
  3. **Android 端离线下载与对称存储**：引入 Room `2.7.0` + KSP `2.1.0-1.0.29` 仅持久化新增的离线下载表（`kira_local.db`），既有 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 25 键原封不动；全进程共享单一 `StandaloneDatabaseProvider`；物理隔离 `filesDir/offline/{anime|music}`、`cacheDir/stream/{anime|music}`（`DynamicLruCacheEvictor`）与 `cacheDir/meta_cover/{anime|music}`（双域 Coil `ImageLoader` 共享单一 `MemoryCache` + TTL 目录），并一次性回收三大旧缓存目录；番剧离线下载采用合规 `dataSync` 前台 `DownloadService` + 自定义 `KiraAnimeDownloaderFactory`（`DefaultDataSource` 包装、零反射）+ `file:///` 清单强制持久化复制 + 前台播放优先嗅探协调 + `PlayerScreen` 纯离线播放通路（绕过 `ParallelRangeDataSource`、禁预取与在线回退）。
  4. **4-Tab 导航与 Kazumi 轻盈详情重构**：直接切至 4-Tab（番剧[推荐\|每日放送] / 音乐[M1 轻量占位，无首屏工具方块] / 收藏[追番\|歌单占位\|离线下载，带上下文记忆] / 我的[影音足迹+历史/OTA+内容来源+存储与离线管理+播放弹幕/外观/网络与诊断/关于]），保留所有既有活跃入口（继续看/未装规则提示/AI 导视横幅/推荐排序筛选/每日放送季度与一起看/详情找相似番与复制番名/我的网络诊断与关于）；番剧详情页重构为 Kazumi 4 Tab（概览 `tag:` 跳现有 `SearchScreen` 普通搜番、选集 4 列网格+线路+批量离线、关联含系列番剧互跳+OP/ED/OST 展示、角色懒加载），右下 FAB 预留底部避让槽位。
- **拒绝的替代方案**：
  - 拒绝把共享原语留在 `:core-anime` 让未来 `:core-music` 反向依赖 `:core-anime`（领域倒置且引入 `Jsoup` 污染）；
  - 拒绝客户端直连 `api.bgm.tv` 绕过 `services/api`（国内直连不稳定且丢失封面加速、单飞缓存与跨端契约一致性）；
  - 拒绝用 Media3 `DefaultDownloaderFactory` 或与在线流共用同一 LRU `SimpleCache`（无法透传每集规则 Header、存在 R8 反射风险且在线流驱逐会误删离线剧集）；
  - 拒绝双域 Coil `ImageLoader` 各自维护独立 25% `MemoryCache`（堆内存翻倍至 50% 存在 OOM 风险）；
  - 拒绝使用 Room `2.6.1`（与 Kotlin 2.1.0 + KSP 2.1.0 存在元数据兼容隐患）。
- **明确边界与非目标（严格留待 M2–M4）**：
  - M1 不引入 `:core-music`、`quickjs-kt`、`PipePipeExtractor`、`MaterialKolor` 或 `MediaSessionService` 音乐播放引擎；详情页「关联」中的 OP/ED/OST 条目与底部「音乐」Tab/收藏「歌单」分段在 M1 仅呈受控元数据/轻量引导占位，不提供伪播放；
  - 不改写既有 `LocalLibraryStore`/`KazumiRuleStore`/`DeviceSettingsStore` 存储格式，不删除或破坏既有 `apps/desktop`（Electron）与 `release.py` 发版校验。
