# M2：`:core-music` 四端 KMP 音乐核心、洛雪音源与 LRCLIB、悬浮/全屏播放器、三类歌单及对称离线存储

Kind: architecture
Risk: high
Branch: feat/m2-core-music
Base: cac436a655a9cd905edaff0cdf72c940a4da5f4d

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|新增四端 KMP 模块 `:core-music`（仅单向依赖 `:core-common`，与 `:core-anime` 零依赖），实现 Phase 1 洛雪脚本协议兼容（`quickjs-kt` 跑社区 `.js` 源，支持网易/QQ/酷我/酷狗/咪咕五平台，不做暗箱跨源替换）与 LRCLIB 歌词；Phase 2 `PipePipeExtractor` 留待 M3|当前会话 2026-12-23 用户 M2 核心产品共识|
|U-2|目标|实现 MiniPlayer 毛玻璃悬浮（副标题单行省略、下滑隐藏不断歌、暂停仅在音乐/收藏显示右侧变 X、进看番自动暂停音乐）与全屏播放页（无突兀底栏、封面↔沉浸双语歌词、MaterialKolor 动态取色、顶部音质胶囊、右上更多含换源/定时关闭、右侧并列 ♥/＋/⬇）|当前会话 2026-12-23 用户 M2 核心产品共识|
|U-3|目标|实现三类歌单权限（`FAVORITES` / `CUSTOM` / `IMPORTED_READONLY` 只读同步不可加歌，支持刷新与复制为自建），以及音乐发现、榜单、多源搜索与音源配置|当前会话 2026-12-23 用户 M2 核心产品共识|
|U-4|目标|实现番剧详情关联 OP/ED/OST 直连试听，以及音乐离线下载接入现有 Room `offline_downloads` 与对称存储|当前会话 2026-12-23 用户 M2 核心产品共识|
|U-5|限制|严格遵守 `AGENTS.md`、`ARCHITECTURE.md`、`kirastream-spec-flow`、`kirastream-kmp-architecture` 与 `kirastream-research`；`:core-common` 保持业务无关微内核，`:core-music` 仅单向依赖 `:core-common`、与 `:core-anime` 零依赖；不做暗箱跨源替换；Phase 2 `PipePipeExtractor` 留待 M3；未获用户批准前严禁写生产代码|当前会话 2026-12-23 用户要求及仓库规范 `AGENTS.md`、`ARCHITECTURE.md`、`.agents/skills/kirastream-kmp-architecture/SKILL.md`|
|U-6|限制|保持既有持久化数据零损兼容（`filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 25 既有键及流缓存配额键、Room `offline_downloads` 既有番剧离线记录）与全部非占位番剧/通用能力及基线测试（45 测试文件 / 151 `@Test`）与 CI/Release 门禁不退化；4 项 M1 占位/库版本能力（`navigation.tab-shell`、`navigation.anime-detail`、`playback.domain-storage`、`resolution.android-parity-and-data`）在后续 Spec 中显式以 `MODIFIED` 升级替代|仓库规范 `AGENTS.md`、`specs/capabilities/README.md`、`specs/archive/20261222-m1-anime-redesign-storage/spec.md`|
|F-1|现状|`apps/android` 当前包含 `:core-common`、`:core-anime`（均为 Android/Desktop/iOS Arm64/iOS Sim 四目标）与 `:app`（`minSdk = 26`、`targetSdk = 35`），工具链为 AGP `8.7.3`、Kotlin `2.1.0`、Compose BOM `2025.01.01`、Media3 `1.5.1`、Room `2.7.0`、KSP `2.1.0-1.0.29`；`network_security_config.xml` 允许 HTTP 明文；`check_kmp_boundaries.sh` 与 `.github/workflows/ci.yml` 当前覆盖 `:core-common`/`:core-anime`/`:app`，基线测试共 45 个测试文件 / 151 个 `@Test` 用例|`apps/android/settings.gradle.kts#L1-L24`、`apps/android/gradle/libs.versions.toml#L1-L81`、`apps/android/app/build.gradle.kts#L1-L129`、`apps/android/app/src/main/res/xml/network_security_config.xml#L1-L5`、`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L1-L72`、`.github/workflows/ci.yml#L78-L88`|
|F-2|现状|`:core-common` 微内核已就绪开放 `DomainId`、`StorageTier`、`StorageDomainRegistration`、`DomainStoragePort`、`OfflineDownloadItem`/`DownloadState`/`OfflineDownloadStore`/`OfflineDownloadEngine`、`MediaFocusCoordinator` 与 `AppPreferences`；`KiraStreamApp` 已持有进程级单一 `standaloneDatabaseProvider`、单一 25% `sharedImageMemoryCache`、已分域的 `musicImageLoader` 与 `MUSIC_DOMAIN_ID = DomainId("music")`，`SingletonImageLoader` 默认返回 `animeImageLoader`，`domainStorageManager` 已注册音乐域但 `streamCache`/`streamEvictor`/`offlineEngine` 尚为 `null`|`apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/core/domain/port/DomainStoragePort.kt#L1-L35`、`apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/core/domain/port/OfflineDownloadPort.kt#L1-L27`、`apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/core/domain/port/MediaFocusCoordinator.kt#L1-L44`、`apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L155-L394`|
|F-3|现状|Room 数据库 `kira_local.db` 当前 `version = 1`（导出 schema `1.json`），仅含通用表 `offline_downloads`（以 `(domainId, state)` 与 `(domainId, groupId)` 建索引）；`AnimeOfflineManager` 与 `KiraAnimeDownloadService`（`dataSync`）基于 `DefaultDownloadIndex(standaloneDatabaseProvider)` 实现番剧离线下载|`apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/KiraLocalDatabase.kt#L1-L140`、`apps/android/app/schemas/io.github.red060324.kirastream.data.offline.KiraLocalDatabase/1.json#L1-L130`、`apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/KiraAnimeDownloadService.kt#L1-L133`|
|F-4|现状|`PlayerScreen` 已在 `DisposableEffect` 中调用 `app.mediaFocusCoordinator.requestExclusiveForeground("anime_player")` / `release("anime_player")`；`DetailScreen` 已预留 `bottomOverlayPadding: Dp = 0.dp` 避让槽位；`DetailRelationsTab` 已展示 `RelatedSubject(kind = MUSIC)` 但点击仅弹 M2 占位提示；`KiraNavGraph` 中的 `MusicPlaceholderScreen`、`LibraryHubScreen`（`PLAYLISTS` 占位与仅硬编码 `AnimeOfflineManager` 的 `OFFLINE` 列表）及 `SettingsScreen`（「音乐音源与音质」占位，且 `SettingsScreen.kt#L728` 丢弃了 `StorageSettingsContent` 传入的 `DomainId` 回调参数）均待 M2 接管改造|`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L230-L245`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L135-L155`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailRelationsTab.kt#L130-L185`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlaceholderScreen.kt#L1-L158`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/library/LibraryHubScreen.kt#L68-L296`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L230-L280`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L720-L735`|
|F-5|现状|`AndroidManifest.xml` 仅声明 `INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS` 与 `KiraAnimeDownloadService`，尚无 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 权限及 `MediaSessionService` 声明；`libs.versions.toml` 尚未引入 `quickjs-kt`、`material-kolor`、`palette` 与 `media3-session`|`apps/android/app/src/main/AndroidManifest.xml#L1-L42`、`apps/android/gradle/libs.versions.toml#L1-L81`|

## 用户现场与影响

M1（v1.6.0，`cac436a`）已交付业务无关四端微内核 `:core-common`、4-Tab 导航壳（番剧/音乐占位/收藏/我的）、番剧详情四 Tab 重构、番剧离线下载与对称分域存储框架。M2 作为第二个平等垂直域里程碑，负责在不触碰 `:core-anime` 领域依赖且零污染 `:core-common` 的前提下，完整点亮音乐域核心与 Android 端体验。

受影响对象：
- `apps/android` 新增四端 KMP 模块 `:core-music`（`androidTarget`、`jvm("desktop")`、`iosArm64`、`iosSimulatorArm64`，仅 `api(project(":core-common"))`，自带 `consumer-rules.pro` 保护 `music.**` 序列化器与枚举）；
- `apps/android/app` 装配音乐播放后台服务（Media3 `MediaSessionService` + 音乐独立在线流缓存）、悬浮毛玻璃 `MiniPlayer`、全屏播放页（MaterialKolor 动态取色 + 沉浸双语歌词 + 音质/换源/定时关闭/♥＋⬇）、音乐发现/榜单/多源搜索/音源配置、收藏歌单三类权限、收藏离线下载双域统一视图、番剧详情关联 OP/ED/OST 壳层直连试听，以及 Room `kira_local.db` 无损 `v1 -> v2` 迁移；
- `.github/workflows/ci.yml` 增加 `:core-music:desktopTest` 与 `:core-music:testDebugUnitTest`，`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh` 覆盖 `:core-music` 序列化器混淆守卫；
- 本期不涉及 Go 云端服务 `services/api`、`docs/api/openapi.yaml` 或 `packages/shared-types` 的契约修改（音乐流与公开元数据均遵循客户端本地直连原则，不经 Go 服务器中转）。

受影响的既有能力对照（正式 Spec 必须显式标注）：
- **须标注 `MODIFIED` 并 `处置` 旧占位场景（4 项）**：
  1. `navigation.tab-shell`（`specs/capabilities/navigation/spec.md#L33-L37`）：将音乐 Tab、收藏「歌单」与我的「音乐音源与音质」从 M1 占位升级为真实音乐发现/榜单/搜索/音源配置与歌单管理，并在壳层挂载悬浮 `MiniPlayer` 与全屏播放页；
  2. `navigation.anime-detail`（`specs/capabilities/navigation/spec.md#L39-L43`）：将关联 Tab 中 OP/ED/OST 从 M1 占位提示升级为经平台壳衔接音乐引擎直连试听；
  3. `playback.domain-storage`（`specs/capabilities/playback/spec.md#L41-L45`）：将音乐域从 M1 `offlineEngine == null` 占位升级为真实音乐在线流缓存、音乐离线引擎与分域「管理离线」定向跳转；
  4. `resolution.android-parity-and-data`（`specs/capabilities/resolution/spec.md#L84-L86`）：将 Room `kira_local.db` 由 `v1` 经显式 `MIGRATION_1_2` 无损升级至 `v2`，并守住 M1 全部持久化用户数据与 45 测试文件 / 151 `@Test` 基线不退化。
- **零改动保留（不退化）**：`navigation.poster`/`card-date`/`settings-entry`/`update-notes`、`playback.range-read`/`resume-result`/`startup-check`/`speed-picker`/`anime-offline`、`resolution.search`..`catalog-metadata-api`、`diagnostics.*`。

环境区分与限制：
- **本地替代环境**：macOS Apple Silicon，OpenJDK `17.0.21.1`，Gradle `9.9.4`，Android SDK 位于 `$HOME/Library/Android/sdk`（`compileSdk = 35`），无完整 Xcode（可编译 iOS `klib` 不可跑 iOS 运行期单测），无真机连接。
- **CI 原始环境**：GitHub Actions `ubuntu-latest`，JDK 17，Gradle `8.10.2`（`-Xmx2048m`），执行 `check_kmp_boundaries.sh`、`desktopTest`、`testDebugUnitTest`、`assembleDebug`、`assembleRelease`。

## 当前实现和替代解释

为避免版本不兼容、JS 沙盒暗坑、Room 迁移破坏、Coil 跨域串写或音频/离线资源冲突，我们逐项进行了 Maven 元数据核查、Media3 与 QuickJS 字节码反编译、官方 LX 源码对照、LRCLIB 实测及完整隔离 Gradle 探针实验：

### 1. M2 关键依赖与 Kotlin 2.1.0 工具链实证（避开 3 个重大版本雷区）
Maven Central / Google Maven `.module` 实测（`E-9`）与隔离多模块探针（`E-8`）揭示了三个仅凭文档极易踩中的版本陷阱：
- **`io.github.dokar3:quickjs-kt`**：最新 `1.1.4` 编自 `kotlin-stdlib:2.4.21`，`1.0.1` 起即跃升至 `kotlin-stdlib:2.3.0`，均与仓库 Kotlin `2.1.0` 元数据不兼容；**唯一且完整覆盖四端（Android / JVM / `iosArm64` / `iosSimulatorArm64`）并兼容 Kotlin `2.1.0` 的版本为 `1.0.0-alpha13`**（编自 `kotlin-stdlib:2.0.0`）。其 Android AAR 含四 ABI `libquickjs.so`（合计 3.07 MB 原尺寸，压缩后约 1.2 MB）并自带 `proguard.txt` 保护 `com.dokar.quickjs.*` JNI 类。
- **`com.materialkolor:material-kolor`**：`6.x`/`3.x` 依赖 Kotlin `2.2+` 与 Compose `1.9+`，`2.1.x` 编自 Kotlin `2.1.20`，`2.0.2` 编自 Kotlin `2.1.10`；**与仓库 Kotlin `2.1.0` + Compose BOM `2025.01.01`（Compose `1.7.6`）精确匹配的版本为 `2.0.1`**（编自 Kotlin `2.1.0` + Compose `1.7.3`），API 为 `DynamicMaterialTheme(seedColor, useDarkTheme, style = PaletteStyle.TonalSpot)`。
- **`androidx.palette:palette`**：`1.1.0` 编自 `kotlin-stdlib:2.2.20` 不兼容 Kotlin `2.1.0`；应采用纯 Java 稳定版 **`androidx.palette:palette:1.0.0`**，配合 Coil 3 图片请求设置 `.allowHardware(false)` + 下采样（如 `128x128`）在 `Dispatchers.Default` 提取主色/活力色。
- **`androidx.media3:media3-session:1.5.1`**：与仓库现有 `media3 = "1.5.1"` 完全对齐。

### 2. `quickjs-kt` 沙盒字节码限制、LX Music v2 协议边界与安全红线
结合 `lyswhut/lx-music-mobile` 固定提交 `c7ea485b`（`user-api-preload.js`、`src/utils/musicSdk/{wy,tx,kw,kg,mg}`）一手源码（`E-10`、`E-12`）、本地 `quickjs-kt-jvm-1.0.0-alpha13.jar` 字节码审计（`E-10`）及隔离探针运行结果（`E-8`）：
- **架构分层事实**：LX 社区 `.js` 自定义源脚本**只实现 `EVENT_NAMES.request` 的 `action = "musicUrl"`（及可选 `lyric`/`pic`）播放地址解析**，**不提供**搜索、发现歌单、榜单或外部歌单导入！因此 `:core-music` 必须清晰分离两层可插拔 SPI：
  1. **播放解析 SPI (`AudioSourceProvider`)**：M2 注册 `LxScriptProvider`（`SourceProviderId("lx_script")`），通过 `JsSandboxPort` 驱动 `quickjs-kt` 沙盒运行用户导入的 `.js` 脚本；M3 无缝追加 `PipePipeProvider`（`SourceProviderId("pipepipe")`）而不改现有契约。严格禁止暗箱跨源替换——每首歌由自然主键 `AudioTrackKey(providerId, sourceCode, trackId)` 唯一标识，换源始终是用户显式选择新脚本或新 `AudioTrackKey`。
  2. **五平台公开元数据目录 SPI (`MusicCatalogPlatform`)**：在 `:core-music` 内实现网易（`wy`）、QQ（`tx`）、酷我（`kw`）、酷狗（`kg`）、咪咕（`mg`）五平台公开目录适配器，覆盖多源搜索、发现歌单、榜单、外部歌单 URL/ID 解析及平台原歌词，并在 `AudioTrack.extra` 中完整保留各平台 LX 脚本必填标识（`wy`: `songmid`；`tx`: `songmid`/`songId`/`strMediaMid`/`albumMid`；`kw`: `songmid`；`kg`: `hash`/`songmid`/`albumId`；`mg`: `copyrightId`/`songmid`）。
- **探针与字节码实证的 5 个 `quickjs-kt` 运行期/测试期约束**：
  1. **解构闭包约束**：社区脚本普遍解构 `const { EVENT_NAMES, on, send, request } = globalThis.lx`，`globalThis.lx` 的 `on`/`send`/`request` 若引用 `this` 会抛出 `TypeError: not a function`，必须全部使用闭包词法变量；
  2. **Promise 回调桥约束**：`QuickJs.evaluate<String?>("(async () => ...)()")` 返回 Promise 文本 `"Promise { <state>: \"fulfilled\" }"` 而非解包值，必须通过宿主同步回调 `__host_response(reqKey, ok, payload)` 完成 Kotlin `CompletableDeferred`；同理 `lx.request(url, opts, callback)` 在 JS 侧须以 `Map<reqId, callback>` 登记并由宿主在 Ktor 响应完成后回调 JS 路由函数（严禁跨挂起直接持有 JS 函数引用）；
  3. **同步死循环不可抢占与 `close()` 自旋锁红线（字节码实证）**：`javap -c` 证实 `quickjs-kt:1.0.0-alpha13` **无 `JS_SetInterruptHandler` 接口**，且 `QuickJs.close()` 对 `jobsMutex`/`jsMutex` 使用 `while (!mutex.tryLock()) {}` 忙等自旋。因此 `withTimeout(15_000)` + `lx.request` 取消仅保障 **异步/I/O 挂起超时**；面对极端同步死循环脚本（`while (true) {}`），必须使用独立单线程 Dispatcher 隔离且**严禁对仍持有 `jsMutex` 的失联实例调用 `close()`**（仅在 `evaluate` 正常返回/异常退出后才调用 `close()`），避免把宿主线程锁死在 100% CPU；同时设置 `memoryLimit`（16 MB）与 `maxStackSize`（512 KB）；
  4. **`lx.request` 安全红线**：仅放行 `http://` 与 `https://` 协议（硬拒 `file://`/`content://` 等本地协议），绑定独立无 Cookie Ktor 客户端（严禁共享 `WebViewCookieJar` 或 KiraStream 后端凭据），强制响应体大小上限（如 2 MB）与 URL/Header 脱敏；
  5. **宿主机 JVM 与 Robolectric 懒加载约束**：`quickjs-kt-android` 仅打包 Android Bionic `.so`，不含 macOS/Linux 宿主机原生库；故 `:core-music:commonTest` 必须基于假 `JsSandboxPort`、原生 QuickJS 实测放 `:core-music:desktopTest`，且 **`KiraStreamApp` 必须严格懒加载 `JsSandboxPort`（严禁在 `Application.onCreate()` 触发 `QuickJs` 类初始化）并支持测试替身**，确保 `:app:testDebugUnitTest`（Robolectric）既有 45 套测试零崩溃。
- **加解密原语落位**：`randomBytes` 已在 `:core-common`；音乐专用 `MusicCryptoPort`（`md5`、`sha1`、`aes-128-cbc`/`aes-128-ecb`、`rsaEncrypt NoPadding`、`zlib`）放在 `:core-music` 的 `jvmCommonMain`（`javax.crypto`/`java.security`/`java.util.zip`）与 `iosMain`（编译对齐），严禁污染 `:core-common`。

### 3. LRCLIB 双语歌词解析与礼仪
真实请求 `https://lrclib.net/api/search`（`E-10`、`E-11`）验证：
- 必须携带合规 `User-Agent: kirastream/kirastream-desktop/1.6.0 (https://github.com/red060324/kirastream)`（由平台壳注入当前版本号）；
- 响应包含 `syncedLyrics`、`plainLyrics`、`instrumental`、`duration`（浮点秒）及新增扩展字段（`hasWordSync`、`lyricsfile`），故 DTO 必须开启 `ignoreUnknownKeys = true`；
- 优先级策略：优先尝试当前平台/LX 源自带双语歌词（如网易 `lrc` + `tlyric`），缺失或为空时回退 LRCLIB（先 `/api/get` 精确匹配 `track_name` + `artist_name` + `album_name` + `duration`，404 时降级 `/api/search` 按曲名/歌手/时长容差择优），歌词磁盘缓存归属 `cacheDir/meta_cover/music/lyrics/` 受分域清缓存覆盖；纯 Kotlin LRC 解析器支持 `[mm:ss.SS]`/`[mm:ss.SSS]`、单行多时间戳展开、同时间戳双语合并（原文 + 译文）以及纯文本/纯音乐降级态。

### 4. Android 15 后台音频服务、焦点联动、MiniPlayer 显隐、Coil 隔离与全屏播放页
- **`MediaSessionService` 字节码约束与生命周期归属**：反编译 `media3-session:1.5.1` 的 `MediaNotificationManager.startForeground()`（`E-10`）证实其硬编码调用 `Util.setForegroundServiceNotification(..., 2 /* FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK */, "mediaPlayback")`。因此 `AndroidManifest.xml` 必须新增 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 权限并注册 `KiraMusicService`（`android:exported="true"`、`android:foregroundServiceType="mediaPlayback"`、`androidx.media3.session.MediaSessionService` intent-filter）。关键生命周期归属：
  - 单锁 `onlineMusicCache`（`cacheDir/stream/music/`）与 `onlineMusicCacheEvictor` 由进程级 `KiraStreamApp` 唯一持有（与 `onlineAnimeCache` 共享唯一 `standaloneDatabaseProvider`，且 `reloadContainer()` 不重建）；
  - 在线音乐 `MediaItem` 必须显式设置稳定 `customCacheKey = "music:${providerId}:${sourceCode}:${trackId}:${quality}"`（防止每次签名 URL 变动导致 0% 缓存命中并撑爆磁盘）；本地 `file:///` 离线起播必须绕过 `CacheDataSource` 直读文件，避免将离线音频重复拷贝到在线流缓存；
  - `KiraMusicService` 创建/释放 `ExoPlayer` 与 `MediaSession`（配置 `sessionActivity` PendingIntent 返回 `MainActivity`），`SleepTimer`（定时关闭）协程归属进程级 `MusicPlaybackController` 而非全屏页 UI/ViewModel，确保离开全屏页后定时关闭仍准确生效。
- **跨领域焦点零耦合联动**：`PlayerScreen.kt#L238-L239` 已调用 `app.mediaFocusCoordinator.requestExclusiveForeground("anime_player")` / `release("anime_player")`（且番剧 `ExoPlayer` 未开启系统音频焦点抢占）。M2 的 `MusicPlaybackController` 订阅 `mediaFocusCoordinator.isExclusiveForegroundActive`——变为 `true` 时立刻暂停音乐（退出看番不自动恢复播放，且看番期间若外部蓝牙/通知触发恢复，优先遵守焦点让出）；同时音乐 `ExoPlayer` 配置 `AudioAttributes(USAGE_MEDIA, CONTENT_TYPE_MUSIC)` + `handleAudioFocus = true` 正确响应来电/其他 App 抢焦。
- **MiniPlayer 纯状态机、`minSdk = 26` 毛玻璃与避让**：在 `:core-music` `commonMain` 定义纯函数 `MiniPlayerVisibilityPolicy(route, hasActiveTrack, isPlaying, dismissedWhilePlaying, isExclusiveForegroundActive)`：
  - `player/*`、`music_player`、`onboarding` 或 `isExclusiveForegroundActive == true` 或无曲目 -> 隐藏；
  - 播放中且未下滑隐藏 -> 悬浮显示毛玻璃胶囊（适配 `minSdk = 26`：半透明着色表面 + 细描边 + 柔化背景层，避免在 API 26–30 误糊前景文字；副标题 `maxLines = 1, Ellipsis`，右侧播放/暂停键；下滑手势仅置 `dismissedWhilePlaying = true` 隐藏 UI，不断歌；点击音乐顶栏紧凑「正在播放」状态胶囊、点击系统播放通知或切换新曲目均可一键拉回显示）；
  - 暂停态 -> **仅在音乐或收藏相关路由**（`music`、`library` 及音乐子页）显示且右侧图标切换为 **`X`（关闭/清除 MiniPlayer 会话）**，在番剧/我的/番剧详情等路由自动隐藏；
  - `KiraNavGraph` 将 MiniPlayer 动态占用高度向下透传给 `DetailScreen(bottomOverlayPadding = ...)` 及底部 Tab 内容区，防止遮挡列表末项与番剧详情右下 FAB。
- **Coil 3 音乐封面防串写与 Palette 内存守卫**：源码实证 `KiraStreamApp.kt#L370` 的 `SingletonImageLoader` 返回 `animeImageLoader`，`KiraNavGraph.kt#L354` 的 `library` 路由注入 `animeImageLoader`，且裸 `AsyncImage` 不读 `LocalDomainImageLoader`。因此所有音乐封面渲染（发现/榜单/搜索/歌单/MiniPlayer/全屏页/音乐离线行）及 Palette 取色**必须经专用封装显式传入 `app.musicImageLoader`**（落盘 `cacheDir/meta_cover/music/covers/`，共享单一 25% `sharedImageMemoryCache`），绝不串写番剧缓存目录；Palette 取色强制 `.allowHardware(false).size(128, 128)` 下采样并在 `Dispatchers.Default` 执行，避免软件大图挤爆内存池。
- **番剧详情关联 OP/ED/OST 直连试听（零兄弟模块依赖）**：`:core-anime` 与 `:core-music` 彼此零依赖。`DetailScreen` 新增壳层回调 `onPreviewRelatedMusic: (RelatedSubject) -> Unit`，由 `KiraNavGraph` 桥接至音乐域——点击关联原声条目时以清洗后的曲名/专辑名触发音乐多源检索并直连试听或展示候选列表（若尚未导入可用洛雪音源脚本，明确提示并一步直达音源配置页，绝不伪播放）。

### 5. 三类歌单权限、Room `v1 -> v2` 无损迁移与音乐离线下载对称存储
- **三类歌单权限纯策略 (`PlaylistPolicy`)**：在 `:core-music` `commonMain` 强约束 `PlaylistKind`（`FAVORITES` 固定 ID `"system:favorites"`、`CUSTOM`、`IMPORTED_READONLY`）：对 `IMPORTED_READONLY` 执行 `addTrack`/`removeTrack`/`reorder`/`rename` 一律在领域层返回 `PlaylistMutationError.ReadOnlyDenied`（UI 加入歌单弹窗同步排除/禁用只读歌单），仅允许 `refresh`（从原平台外部歌单重新拉取覆盖曲目列表并更新 `lastSyncedAtEpochMs`）与 `forkAsCustom`（深拷贝为独立 UUID 的 `CUSTOM` 可编辑歌单）。
- **Room `kira_local.db` 无损 `v1 -> v2` 迁移与双路径种子初始化**：
  - 保留既有 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 25 既有键及 `offline_downloads` 表结构 100% 不动；
  - 将 `KiraLocalDatabase` 升级至 `version = 2`（导出 `2.json` 并提供显式非破坏性 `MIGRATION_1_2`，严禁 `fallbackToDestructiveMigration()`），新增 3 张独立音乐表：`music_playlists`、`music_playlist_tracks`（为 `playlistId` 显式建 `@Index`）、`music_lx_scripts`；
  - `"system:favorites"`（`FAVORITES`）通过仓库初始化/读取路径幂等 `INSERT OR IGNORE` 确保存在（同时覆盖全新 `v2` 安装与 `v1 -> v2` 升级双路径）；迁移验证在 `:app:testDebugUnitTest` 中利用 Robolectric + 原生 `SQLiteDatabase` 按 `1.json` DDL 写入 v1 番剧离线数据后以真实 Room 执行 `MIGRATION_1_2` 实测零丢失；
  - 音乐偏好（默认音质、播放模式、激活脚本 ID、最近队列快照）存入既有 `KeyValueStore` 的 `music_*` 独立前缀键，与既有 25 键零冲突。
- **音乐离线下载（复用 `offline_downloads` 表 + HTTP Range 断点续传直存 + 壳层缺口补齐）**：
  - 字节码审计（`E-10`）证实另开第二个 Media3 `DownloadManager` 存在 `ExoPlayerDownloads` 表冲突且无法跨端复用；因此音乐离线采用 `:core-music` `commonMain` 可复用的 **HTTP Range 断点续传文件引擎**（写 `.part` 临时文件 + 原子重命名为 `filesDir/offline/music/tracks/{safeId}.{ext}`），元数据与状态写入既有 Room `offline_downloads` 表（`domainId = "music"`，独立 `MusicOfflinePayload` 序列化入 `localRef`），实现 `:core-common` `OfflineDownloadEngine` 并注入 `KiraStreamApp.domainStorageManager`；
  - **关键完整性与生命周期守卫**：
    1. **冷启僵尸态收敛**：启动初始化时自动将 Room 中 `domainId = "music"` 且处于 `RESOLVING`/`DOWNLOADING` 的残余行收敛为 `PAUSED`，并清理无对应 Room 记录的孤儿 `.part` 文件；
    2. **短时效签名 URL 重解析与 `206`/`200` 守卫**：`resume`/`retry` 若遇原签名 URL 过期/403/410/404，自动按原 `AudioTrackKey` 向绑定 `AudioSourceProvider` 重新解析同源直链（严禁跨源替换）；发 `Range: bytes=<partLen>-` 后若响应 `206` 须校验 `Content-Range` 起点匹配后追加，若响应 `200 OK`（上游忽略 Range）则强制截断 `.part` 从 0 重写，杜绝静默损坏音频；
    3. **Android 15 后台存活边界**：单曲音频（3–30 MB）在前台或 `KiraMusicService` `mediaPlayback` 前台服务活跃期间持续下载；若无播歌且退后台被系统挂起断链，优雅捕获落盘 `PAUSED` 保留 `.part` 断点以供回前台一键续传（不增第二个竞争 `dataSync` 服务）；
    4. **补齐 M1 壳层遗留耦合**：修复 `SettingsScreen.kt#L728` 丢弃 `DomainId` 的回调使其定向传递至 `KiraNavGraph`，并将 `LibraryHubScreen.kt#L168-L296` 的离线列表升级为基于 `offlineDownloadStore.observeAll()` 的双域分栏/筛选管理视图（支持番剧与音乐离线直连播放及本地文件缺失/损坏专属恢复提示）。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/settings.gradle.kts#L1-L24|Base|核对现有 Gradle 模块与仓库配置|含 `:app`、`:core-common`、`:core-anime`，仓库为 `google()` + `mavenCentral()`|
|E-2|源码|apps/android/gradle/libs.versions.toml#L1-L81|Base|核对既有依赖版本基线|AGP `8.7.3`、Kotlin `2.1.0`、Compose BOM `2025.01.01`、Media3 `1.5.1`、Room `2.7.0`、KSP `2.1.0-1.0.29`、Coil `3.0.4`；尚无 `quickjs-kt`/`material-kolor`/`palette`/`media3-session`|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L155-L394|Base|核查进程级单锁设施、Coil 默认加载器与音乐域预留绑定|已持有唯一 `standaloneDatabaseProvider`、唯一 25% `sharedImageMemoryCache`、`musicImageLoader` 与 `MUSIC_DOMAIN_ID`，`newImageLoader` 返回 `animeImageLoader`，`domainStorageManager` 中音乐域 `streamCache`/`streamEvictor`/`offlineEngine` 为 `null`|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/KiraLocalDatabase.kt#L1-L140|Base|核查 Room 数据库版本与表结构|`kira_local.db` `version = 1` 仅含 `offline_downloads` 表（含 `domainId`/`groupId`/`itemKey`/`localRef`）并已开启 `exportSchema = true`|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L230-L245|Base|核查番剧播放器焦点协调现状|`PlayerScreen` 已在 `DisposableEffect` 中调用 `app.mediaFocusCoordinator.requestExclusiveForeground("anime_player")` 与 `release("anime_player")`|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailRelationsTab.kt#L130-L185|Base|核查番剧详情关联原声与避让槽位|`DetailRelationsTab` 已拆分 `ANIME`/`MUSIC` 并渲染 `RelatedSubject(kind = MUSIC)` 占位提示；`DetailScreen.kt#L135-L155` 已预留 `bottomOverlayPadding: Dp = 0.dp`|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/library/LibraryHubScreen.kt#L68-L296|Base|核查收藏页歌单、离线列表与存储页跳转耦合|`PLAYLISTS` 为 M1 占位；`OFFLINE` 硬编码仅依赖 `AnimeOfflineManager` 与 `AnimeOfflinePayload`；`SettingsScreen.kt#L720-L735` 丢弃了 `StorageSettingsContent` 的 `DomainId` 参数|
|E-8|实验|evidence/m2-gradle-quickjs-probe.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Gradle 9.9.4 无 Xcode|隔离工程验证 `:core-music`（4 目标 + `quickjs-kt:1.0.0-alpha13` 真实执行 LX v2 异步脚本与异常隔离）+ `:app`（`material-kolor:2.0.1` + `palette:1.0.0` + `media3-session:1.5.1` + Room `2.7.0` v2 + R8 Release）|149 任务全部 `BUILD SUCCESSFUL`（33s）；实证 4 个 `quickjs-kt` 运行期/测试期坑点（解构闭包、`Promise` 回调桥、`testDebugUnitTest` 无宿主机原生库、四 ABI `libquickjs.so` 3.07 MB 与内置 `proguard.txt`）|
|E-9|外部|https://repo1.maven.org/maven2/io/github/dokar3/quickjs-kt/1.0.0-alpha13/quickjs-kt-1.0.0-alpha13.module|Maven Central，2026-12-23 实测拉取|核对 `quickjs-kt`、`material-kolor` 与 `androidx.palette` 各版本 `.module` 元数据的 `kotlin-stdlib`/Compose 目标版本|`quickjs-kt:1.0.0-alpha13` 为 Kotlin `2.0.0`（`1.0.1+` 跳至 `2.3.0+`）；`material-kolor:2.0.1` 为 Kotlin `2.1.0` + Compose `1.7.3`；`androidx.palette:1.1.0` 为 Kotlin `2.2.20`（须选 `1.0.0`）|
|E-10|实验|evidence/m2-baseline-and-protocol-audit.txt|本地替代环境：Base `cac436a`，macOS ARM64 + `javap -c` + `curl`|运行 `make test-quick`、边界脚本、测试计数、Media3 `1.5.1` 与 `quickjs-kt:1.0.0-alpha13` 字节码审计、LRCLIB 实测及 LX 官方源码对照|基线全绿（45 测试类 / 151 `@Test`）；实证 `MediaNotificationManager` 硬编码 `mediaPlayback`（类型 2）、`DefaultDownloadIndex` 默认表名冲突风险、`QuickJs` 无同步中断且 `close()` 忙等自旋、LRCLIB 响应格式及 LX v2 协议分层|
|E-11|外部|https://lrclib.net/docs|LRCLIB Public API，2026-12-23 检索并实测 `/api/search`|核对 `/api/get`、`/api/search` 参数、响应字段与客户端 `User-Agent` 规范|要求携带应用名/版本/主页 `User-Agent`；返回 `syncedLyrics`、`plainLyrics`、`instrumental`、`duration`（秒）|
|E-12|外部|https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/android/app/src/main/assets/script/user-api-preload.js|LX Music Mobile `c7ea485b`，2026-12-23 源码核对|核对 `globalThis.lx`、`EVENT_NAMES`、`lx.request`、`lx.utils.{crypto,buffer}` 与 `src/utils/musicSdk/{wy,tx,kw,kg,mg}` 接口|确认自定义 `.js` 脚本仅负责 `musicUrl`（可选 `lyric`/`pic`），五平台搜索/榜单/歌单导入需独立元数据适配并透传各平台 `songmid`/`hash`/`copyrightId`|
|E-13|源码|.github/workflows/ci.yml#L78-L88|Base|核对 CI Android 门禁命令|CI 在 `ubuntu-latest` + Gradle `8.10.2` 下运行边界脚本及 `:core-common`/`:core-anime`/`:app` 单测与打包，尚无 `:core-music`|
|E-14|源码|apps/android/app/src/main/AndroidManifest.xml#L1-L42|Base|核对权限与 Service 注册现状|尚缺 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 与 `MediaSessionService` 声明|
|E-15|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L720-L735|Base|核对存储页「管理离线」回调参数传递|`SettingsScreen.kt#L728` 将 `StorageSettingsContent` 的 `onOpenOfflineDownloads: (DomainId) -> Unit` 写为 `{ onOpenOfflineDownloads() }` 丢弃了 `DomainId`|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|在本地替代环境（macOS + Gradle 9.9.4 + Kotlin 2.1.0 + AGP 8.7.3）下，选用 `quickjs-kt:1.0.0-alpha13`、`material-kolor:2.0.1`、`androidx.palette:palette:1.0.0` 与 `media3-session:1.5.1` 可通过 `:core-music` 四端 KMP 编译、`desktopTest` 原生 QuickJS 执行 LX v2 异步脚本、`:core-music:testDebugUnitTest`（假沙盒 Port）及 `:app` Room v2 + KSP + R8 Release 打包；同时实证 `quickjs-kt:1.0.0-alpha13` 无同步中断 API 且 `close()` 存在自旋锁，以及 `KiraStreamApp` 必须严格懒加载 `JsSandboxPort` 以保护 Robolectric 单测|E-1 E-2 E-8 E-9 E-10 E-13|实施阶段在 `:core-music` 配独立 `consumer-rules.pro` 保护 `music.**` 序列化器，隔离单线程执行器并禁止对失联死循环实例调 `close()`，在 Ubuntu CI Gradle `8.10.2`/`-Xmx2048m` 验证 4 模块全量单测与 R8 Release 构建|是|
|R-2|已验证|LX Music v2 社区 `.js` 脚本协议（`globalThis.lx`，`c7ea485b`）仅负责 `musicUrl`（及可选 `lyric`/`pic`）解析，不含搜索/榜单/歌单目录；LRCLIB 实测要求合规 `User-Agent` 且返回含浮点 `duration` 与扩展字段的 JSON；故 `:core-music` 须解耦 `AudioSourceProvider`（M2 仅注册 `LxScriptProvider`，不做暗箱跨源替换）与五平台公开目录适配，并落实 `lx.request` 仅放行 HTTP(S)、无 Cookie 客户端与大小上限红线|E-10 E-11 E-12|实施阶段在 `desktopTest` 以真实 `QuickJs` 跑通含 `lx.request` 回调映射、加解密与超时/协议拦截的 LX 脚本用例，在 `commonTest` 以 `ktor-client-mock` 验证 LRCLIB 与双语 LRC 解析|是|
|R-3|已验证|Media3 `1.5.1` 字节码证实 `MediaNotificationManager.startForeground()` 硬编码 `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK (2)` / `"mediaPlayback"`，`DefaultDownloadIndex` 默认共用 `ExoPlayerDownloads` 表；同时源码实证 `PlayerScreen` 已接 `MediaFocusCoordinator`、`DetailScreen` 已预留 `bottomOverlayPadding`、`KiraStreamApp` 已提供单一 `standaloneDatabaseProvider` 与共享 25% `MemoryCache` 的 `musicImageLoader`，且裸 `AsyncImage` 默认走 `animeImageLoader`、`SettingsScreen.kt#L728` 丢弃 `DomainId`、`LibraryHubScreen` 硬编码仅番剧离线|E-3 E-4 E-5 E-6 E-7 E-10 E-14 E-15|实施阶段补齐 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 与 `KiraMusicService` 声明、显式 `musicImageLoader` 封面封装与 `128x128` 软件 Bitmap Palette 抽色、稳定 `customCacheKey`、进程级 `onlineMusicCache`/`SleepTimer` 与 `SettingsScreen`/`LibraryHubScreen` 双域改造|是|
|R-4|高可信推断|五平台公开目录适配器（`wy`/`tx`/`kw`/`kg`/`mg`）结合 `MusicCryptoPort`、`KiraLocalDatabase` 无损 `MIGRATION_1_2`（新增 3 张音乐表 + 幂等 `system:favorites` + 保留 `offline_downloads` 原表）以及 KMP 可复用的 HTTP Range 断点续传音乐离线引擎（含冷启僵尸态收敛、签名 URL 过期重解析、`206`/`200` 完整性校验与 `domainId="music"` 对称存储），可在零损失 M1 数据且不触碰 `:core-anime` 依赖的前提下闭环 M2 全部产品目标，并在正式 Spec 中显式以 `MODIFIED` 升级 4 项 M1 占位/库版本能力|E-3 E-4 E-7 E-10 E-12 E-15|实施阶段以 Robolectric + 原生 `SQLiteDatabase` 实测 `MIGRATION_1_2` 零损迁移，覆盖冷启收敛/`206` vs `200`/清缓存保离线与歌单/五平台模拟解析测试|是|
|R-5|未知|极端恶意社区 `.js` 脚本触发同步死循环（`quickjs-kt:1.0.0-alpha13` 缺少原生中断钩子）、第三方五平台公开目录接口及反爬签名策略线上变动、用户自导入社区 `.js` 脚本线上可用性、Android 15 无播歌退后台大体积 FLAC 下载被 App Freezer 挂起的真机表现、锁屏/蓝牙媒体键交互与国产 ROM 后台保活、Ubuntu CI `-Xmx2048m` 下 4 模块 + `quickjs-kt` + Room v2 + R8 峰值内存，以及无 Xcode 下的 iOS 运行期 `QuickJs`/音频行为均属自动化未测边界|无|在正式方案与交付报告中诚实标注上述线上/真机/CI/沙盒同步死循环边界；五平台目录适配与外部脚本解析均需单源失败隔离与清晰错误恢复文案，不承诺第三方上游永久可用|否|

## 选择与限制

- **采用方案（M2 独立可验收架构）**：
  1. **四端 KMP `:core-music` 模块**：仅单向 `api(project(":core-common"))`（与 `:core-anime` 零依赖），注册 `MusicDomainId = DomainId("music")` 与 `MusicStorageRegistration`，自带 `consumer-rules.pro` 保护 `io.github.red060324.kirastream.music.**` 序列化器与枚举。内部按 Functional Core / Imperative Shell 划分：`AudioTrackKey`/`AudioQuality`/`AudioTrack`/`ResolvedAudioStream`/`Playlist`/`PlaylistPolicy`/`LyricsDocument`/`LrcParser`/`MiniPlayerVisibilityPolicy`/`SleepTimerPolicy` 全放 `commonMain`；`AudioSourceProvider` SPI 注册 `LxScriptProvider`（Phase 1，经 `JsSandboxPort` 驱动 `quickjs-kt:1.0.0-alpha13`，闭包隔离 + 回调桥 + 单线程隔离防自旋锁 + `lx.request` 协议/Cookie/大小安全红线，严禁暗箱跨源替换）；五平台公开目录适配（`wy`/`tx`/`kw`/`kg`/`mg`）与 `LrclibClient` 放 `commonMain`（加密原语经 `MusicCryptoPort` 在 `jvmCommonMain` 实现，iOS 提供编译对齐实现）。
  2. **本地持久化与对称离线存储**：`KiraLocalDatabase` 显式 `MIGRATION_1_2` 升级至 `v2`（保留 `offline_downloads` 零改表，新增 `music_playlists`/`music_playlist_tracks`[带 `playlistId` 索引]/`music_lx_scripts`，幂等确保 `"system:favorites"`）；音乐偏好存 `KeyValueStore` 的 `music_*` 键（不碰既有 25 键与旧番剧库文件）；音乐在线流缓存由 `KiraStreamApp` 持有（`cacheDir/stream/music/` + `DynamicLruCacheEvictor` + 唯一 `standaloneDatabaseProvider` + 稳定 `customCacheKey`）；音乐离线下载采用 HTTP Range 断点续传直存 `filesDir/offline/music/tracks/`（含冷启收敛、签名 URL 重解析、`206`/`200` 守卫、离线 `file:///` 直读绕过在线缓存）并写入既有 `offline_downloads`（`domainId = "music"`），绑定 `KiraStreamApp.domainStorageManager`，同时修复 `SettingsScreen` 透传 `DomainId` 并在「收藏 → 离线下载」呈现番剧与音乐双域离线管理。
  3. **Android 播放服务与全场景 UI**：`KiraMusicService`（Media3 `MediaSessionService`，声明 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` + `mediaPlayback` + `sessionActivity`）承载后台音频播放、锁屏/通知控制、系统音频焦点与 `MediaFocusCoordinator` 进看番自动暂停联动；`KiraStreamApp` 严格懒加载 `JsSandboxPort` 保护 Robolectric 单测；进程级控制器持有 `SleepTimer`；`KiraNavGraph` 挂载 `minSdk=26` 兼容毛玻璃悬浮 `MiniPlayer`（下滑隐藏不断歌 + 音乐顶栏/通知恢复入口）并透传 `bottomOverlayPadding`；所有音乐封面与 `128x128` 软件 Bitmap Palette 抽色显式经 `app.musicImageLoader` 防串写番剧盘缓存；完整落地发现/榜单/多源搜索/音源配置、三类歌单、全屏播放页（MaterialKolor `2.0.1` + 封面↔双语歌词 + 顶部音质胶囊 + 右上更多含换源/定时关闭 + 右侧并列 ♥/＋/⬇）及壳层关联 OP/ED/OST 直连试听。
- **拒绝的替代方案**：
  - 拒绝升级 `quickjs-kt` 至 `1.0.1+`/`1.1.4`、`material-kolor` 至 `2.0.2+`/`6.x` 或 `palette` 至 `1.1.0`（均经 `.module` 证实与当前 Kotlin `2.1.0` 工具链不兼容）；
  - 拒绝把音乐元数据或音频流经由 Go 后端 `services/api` 中转（违背本地直连原则且增加 ECS 带宽与版权风险）；
  - 拒绝在音乐离线下载中另建第二个 Media3 `DownloadManager` + `DownloadService`（存在 `ExoPlayerDownloads` 表冲突、重复 `dataSync` 前台服务复杂性且无法跨 Desktop/iOS 复用）；
  - 拒绝使用 `fallbackToDestructiveMigration()` 或改动既有 `filesDir/kirastream_library_v1.json`/`installed-rules.db`/`SharedPreferences` 25 键。
- **明确非目标（留待 M3+）**：
  - 不引入 `PipePipeExtractor`（Phase 2 YouTube/B站视频音轨提取严格留待 M3）；
  - 不修改 Go 后端 `services/api`、`docs/api/openapi.yaml` 或 `packages/shared-types`；
  - 不做暗箱跨源自动替换（音源无链接时清晰提示并由用户主动换源或切音质）；
  - 不实现 Desktop / iOS / Web 端音乐 UI 界面（仅保证 `:core-music` 四端 KMP 编译与 `commonTest`/`desktopTest` 通过）。
