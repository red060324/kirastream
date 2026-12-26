# 实施选择（Stage 1）

## 现状和证据

本方案基于已通过独立复核的调研文档 `research.md`（`Research-Digest: b65434fa`）与用户 2026-12-25 最终拍板（`U-5`/`U-6`/`U-7`：按两阶段独立验收先交付 **Stage 1**、最低版本 **iOS 17.0+**、确认纳入四 Tab 番剧详情含关联 OP/ED/OST 试听与全屏音乐封面动态主色主题，功能与 Android 同步并严守架构边界）：
- **工具链与三层解耦（`R-1`、`E-9`、`E-12`）**：本机无 Xcode（CommandLineTools + Swift 6.3.3 + Gradle 9.9.4）可 47s 编译三模块 6 项 KMP `ios*` `.klib` 并跑纯 Swift `swift test`，但任何 Mach-O 链接（`XCFramework`、`iosSimulatorArm64Test`、`xcodebuild`）均硬依赖完整 Xcode，必须由 CI `macos-15`（对齐 `Gradle 8.10.2`、与 Android `publish` 解耦）闭环。
- **聚合导出与边界守卫（`R-2`、`E-1`、`E-2`、`E-9`）**：三模块无跨模块 Obj-C 顶层类名冲突；`check_kmp_boundaries.sh#L34-L42` 禁止 `core-*` 模块互相依赖，故聚合导出模块定名为 `:shared-ios`（`apps/android/shared-ios`），且不应用 `android.library` 插件以确保 Ubuntu `android-gate` 配置期零影响。
- **四处 `iosMain` 缺口与 `QuickJs` 现状（`R-3`、`R-4`、`E-3`–`E-6`、`E-10`、`E-11`）**：`MusicCryptoPort.ios.kt`、`MusicOfflineFilePort.ios.kt`、`PlatformHtml.ios.kt` 均抛未实现异常；`PlatformHttp.ios.kt` 未禁 Darwin `HTTPCookieStorage`/`NSURLCache`；`quickjs-kt:1.0.0-alpha13` 已内置 `libquickjs_ios_{aarch64,simulator_aarch64}.a`（2.39MB 纯 CInterop），但 `QuickJsRuntimeFactory` 存在仅针对 JVM JNI 的重锚点兜底。
- **Stage 1 与 Stage 2 清晰边界（`R-5`、`E-7`、`E-8`）**：Stage 1 完整交付 KMP iOS 底座、`MusicPlaybackController` 并发安全上提、`:shared-ios`、4-Tab 导航与四 Tab 番剧详情（含壳层桥接 OP/ED/OST 试听）、音乐全能力（后台播歌/锁屏/悬浮/全屏封面动态主色/三类歌单/音乐离线与对称存储）及 `macos-15` `ios-gate`；番剧视频播控（`AVPlayerLayer`+PiP）、受控 `127.0.0.1` 回环 HLS 代理、番剧离线下载与 `WKWebView` 嗅探/挑战验证页留待 Stage 2 独立 Spec（Stage 1 番剧域遵循能力即注册传入 `offlineEngine = null`、`streamCache = null`）。

## 最小替代与推荐

按 **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** 分五阶段落地 Stage 1：

### 阶段 1：KMP `iosMain` 补齐与 `MusicPlaybackController` 并发安全上提（`apps/android/`）
1. **`:core-common` (`PlatformHttp.ios.kt`)**：
   - 在 `HttpClient(Darwin)` 的 `engine { configureSession { ... } }` 显式设 `setHTTPShouldSetCookies(false)`、`setHTTPCookieAcceptPolicy(NSHTTPCookieAcceptPolicyNever)`、`setHTTPCookieStorage(null)`、`setURLCache(null)` 与 `setRequestCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)`，保持 `followRedirects = false` 透传与显式 `User-Agent` 不被覆盖；
   - `wsPingIntervalMs` 由既有 Ktor Darwin `WebSockets { pingIntervalMillis = ... }` 承接（已核验 `ktor-client-darwin-3.1.0.klib` 支持 `sendPingWithPongReceiveHandler`）；
   - `isNetworkTimeoutException` 显式解包 Ktor `DarwinHttpRequestException.origin`（`NSError`），识别 `domain == NSURLErrorDomain && code == NSURLErrorTimedOut (-1001)`。
2. **`:core-anime` (`PlatformHtml.ios.kt`)**：
   - 保持 `HtmlXpathEngine.parse` 在未注册后端时抛 `UnsupportedOperationException`；新增窄接口 `interface IosHtmlParserBackend { fun parse(html: String, baseUri: String): HtmlNode }` 与 `PlatformLock` 保护的 `registerBackend(backend: IosHtmlParserBackend)`（零自定义 CInterop，守住无 Xcode 本机 klib 编译）。
3. **`:core-music` (`MusicCryptoPort.ios.kt`、`MusicOfflineFilePort.ios.kt`、`QuickJsSandboxAdapter.kt`、`MusicPlaybackController.kt`)**：
   - `MusicCryptoPort.ios.kt`：
     - 全部 5 方法先处理 `data.isEmpty()` 避免 Kotlin/Native `pinned.addressOf(0)` 越界崩溃；
     - `md5Hex`：`CC_MD5`（空输入返回 `"d41d8cd98f00b204e9800998ecf8427e"`）；
     - `aesEncrypt`：校验密钥长度严格为 16/24/32 字节；ECB 用 `kCCOptionPKCS7Padding or kCCOptionECBMode`（传 `iv = null`，不触碰空 `iv` 数组）；CBC 将 `iv` 零填充/截断至 16 字节并用 `kCCOptionPKCS7Padding`；空明文传 `dataIn = null, dataInLength = 0u` 产出标准 16 字节填充块；
     - `rsaEncrypt`：内置轻量 ASN.1 DER 剥离器，完整解析短长度与多字节 DER 长度（`0x81`/`0x82`）并剥离 SPKI 外层 `SEQUENCE` + RSA OID (`1.2.840.113549.1.1.1`) + `BIT STRING` 前导 `0x00`，同时兼容 `BEGIN PUBLIC KEY` 与 `BEGIN RSA PUBLIC KEY`；调用 `SecKeyCreateWithData` + `SecKeyCreateEncryptedData(..., kSecKeyAlgorithmRSAEncryptionPKCS1, ...)`，全路径（含异常分支）经 `CFRelease` 释放 `SecKeyRef`/`CFDictionaryRef`/`CFDataRef`/`CFErrorRef`；
     - `zlibInflate` / `zlibDeflate`：调用 Konan 实际导出符号 `inflateInit_(strm, ZLIB_VERSION, sizeOf<z_stream>().toInt())` 与 `deflateInit_(strm, Z_DEFAULT_COMPRESSION, ZLIB_VERSION, sizeOf<z_stream>().toInt())`，`finally` 必调 `inflateEnd`/`deflateEnd`；`zlibInflate(ByteArray(0))` 显式短路返回 `ByteArray(0)`，`zlibDeflate(ByteArray(0))` 以 `next_in = null, avail_in = 0u` + `Z_FINISH` 产出合法 8 字节 RFC 1950 空流；设解压膨胀硬上限 `16 MB` 且遇损坏/截断流确定性抛错不死循环。
   - `MusicOfflineFilePort.ios.kt`：复用 `:core-common` `okio.FileSystem.SYSTEM` + POSIX `rename(2)` 实现 11 个文件方法（路径穿越拦截 `/`、`\`、`..`、`appendPart` 守卫 `length <= 0 || bytes.isEmpty()`），在 `ensureTracksDir()` 对 `offline/music` 根目录与 `tracks` 子目录均设 `NSURLIsExcludedFromBackupKey = true`；
   - `QuickJsSandboxAdapter.kt`：新增 `internal expect val needsJniReanchorWorkaround: Boolean`（`jvmCommonMain = true`、`iosMain = false`），仅在 JVM 启用 `jniReanchorRuntime`；
   - `MusicPlayerBackend` + `MusicPlaybackUiState` + `MusicPlaybackController` 迁入 `:core-music` `commonMain`（Android `:app` 在原包保留 `typealias` 与 `fun MusicPlaybackController.onServiceAttached(service: KiraMusicService)` 扩展，7 处调用与 `MusicServiceAndControllerTest` 原断言零削弱）：
     - 以 `PlatformLock` **原子包裹**「递增 `resolveGeneration` + 取消旧任务 + 以 `CoroutineStart.LAZY` 创建并登记 4 个 `Job?`（`resolveJob`/`lyricsJob`/`sleepTimerJob`/`progressJob`）」，在**锁外**调用 `.start()`；
     - **锁序红线**：严禁在持有 `PlatformLock` 期间调用任何 `backend.*`、`preferences.*` 或 `suspend` 回调，杜绝 TOCTOU 与 AB-BA 死锁。

### 阶段 2：单一静态聚合导出模块 `:shared-ios`（`apps/android/shared-ios/`）
- 在 `apps/android/settings.gradle.kts` 追加 `include(":shared-ios")`（避开 `core-*` 前缀，**不应用 `android.library` 插件**且不在配置期调用任何 macOS/Xcode 工具，保证 Ubuntu `android-gate` 配置期零回归）；
- 配置 `iosArm64()` 与 `iosSimulatorArm64()`，声明 `XCFramework("KiraStreamKit")`（`baseName = "KiraStreamKit"`、`isStatic = true`，`export(project(":core-common"))`、`export(project(":core-anime"))`、`export(project(":core-music"))`）；
- **双向薄桥接**：
  1. `FlowWatcher<T>`（Kotlin → Swift）：在独立 `SupervisorJob() + Dispatchers.Main.immediate` 上收集 `Flow`/`StateFlow` 回调 Swift 闭包，返回 `CancellableHandle { fun cancel() }`；
  2. **Kotlin 侧反向响应式存储适配器（Swift → Kotlin）**：提供 `IosOfflineDownloadStoreAdapter`、`IosMusicPlaylistStoreAdapter`、`IosLxScriptStoreAdapter`、`IosDomainStoragePortAdapter`，暴露纯 `String` CRUD Delegate 协议给 Swift 实现，Kotlin 侧持有 `MutableStateFlow` 并在每次写操作后同步刷新——原生兼容 `MusicOfflineManager.observeAll(MusicDomainId).first()`，避免 Swift 实现 `Flow` 触发取消挂起或 `DomainId?` 错配；
  3. **`IosAppFacade`**：以纯 `String` 路径收口 `LocalLibraryStore` 与 `CatalogTtlCache`（绝不向 Swift 暴露 `okio.Path`），分离网络容器重载生命周期——`reloadNetworkContainer(apiBaseUrl)` 仅关闭重建网络 `HttpClient` 与 API 仓库，绝不重建 SQLite、`MusicPlaybackController`、`MusicOfflineManager`、`MediaFocusCoordinator` 或 `SharedMemoryImageCache`。

### 阶段 3：纯 Swift 本机可测核心包 `KiraIOSCore`（`apps/ios/Packages/KiraIOSCore/`）
- 独立 Swift Package（`Package.swift`，仅导入 `Foundation`、`SQLite3`、系统 `libxml2` 模块映射与 `CoreGraphics`/`ImageIO` 可移植子集，**严禁导入 `KiraStreamKit`/`UIKit`/`AVAudioSession`**），支持无 Xcode 本机执行 `swift test`：
  1. **`SQLiteLocalStore`**：基于系统 `libsqlite3`，创建与 Android Room `v2` 语义对称的 4 张表（`offline_downloads`、`music_playlists`、`music_playlist_tracks`[FK `ON DELETE CASCADE` + 复合索引 `(playlistId, position)`]、`music_lx_scripts`），开启 `PRAGMA foreign_keys=ON`、`PRAGMA journal_mode=WAL` 与 `sqlite3_busy_timeout(db, 5000)`；**全部语句与显式 `BEGIN IMMEDIATE ... COMMIT/ROLLBACK` 事务均在单一串行 `DispatchQueue` 执行**；初始化幂等 `INSERT OR IGNORE` `"system:favorites"`；
  2. **`Libxml2HtmlParser`**：封装系统 `<libxml2/libxml/HTMLparser.h>`（`HTML_PARSE_RECOVER | HTML_PARSE_NOERROR | HTML_PARSE_NOWARNING`）与 `<libxml2/libxml/xpath.h>`——以引用计数 `XmlDocBox` 共享 `xmlDocPtr` 杜绝 UAF，`isolate()` 使用 `xmlCopyNode(node, 1)` 深拷贝入独立 `xmlNewDoc` 防止 `(//a)[1]` 逃逸，`hasAncestorMatching` 映射为 `ancestor-or-self::*`，全路径在 `defer`/`deinit` 显式释放原生对象；
  3. **`ThreadSafeCookieJar`**：纯 Swift `NSLock` 保护的域名/路径/过期匹配 Cookie 存储，提供同步 `loadCookieHeader` / `saveSetCookies` / `verifiedUserAgent`（零 `WKWebView` 依赖）；
  4. **`ProgressiveAudioPolicy` & `CoverColorExtractor`**：
     - `ProgressiveAudioPolicy`：识别 `.ogg`/`.ape` 等 `AVPlayer` 不支持音频格式、映射精确 UTI（含 FLAC `org.xiph.flac`、MP3 `public.mp3`、M4A `public.mpeg-4-audio`）与 `206`/`200 OK`/无 `Content-Length` 顺序流缓存降级策略；
     - `CoverColorExtractor`：对封面图片数据以 `CGImageSourceCreateThumbnailAtIndex` 下采样至最大 `128x128` 像素提取主色（纯 CPU 量化 + WCAG 深色背景对比度安全收敛，输出动态背景渐变色组与可读前景色，无图片或解析失败返回默认主题种子色）——可直接在无 Xcode 本机 `swift test` 校验下采样边界、主色提取与对比度！
  5. **`DomainStorageLayout` & `LruDiskCache`**：映射 iOS `Application Support`（`USER_LIBRARY`、`OFFLINE_MEDIA`）与 `Caches`（`STREAM_CACHE`、`META_COVER_CACHE`），对 `offline/` 根目录设 `NSURLIsExcludedFromBackupKey = true`、对 `USER_LIBRARY`/`OFFLINE_MEDIA` 硬抛 `ProtectedStorageTierException`、`128MB–1GB` 配额夹紧与即时 LRU 驱逐。

### 阶段 4：iOS 17.0+ 跨语言桥接层 `KiraIOSBridge` 与 SwiftUI 壳 `KiraStreamIOS`（`apps/ios/`）
- **工程组织**：采用 `XcodeGen`（`apps/ios/project.yml`，`deploymentTarget: "17.0"`）+ 本地 SPM（`Packages/KiraIOSCore`），目录分为 `Sources/Bridge/`（`KiraIOSBridge`）与 `Sources/App/`（`KiraStreamIOS`）：
  1. **`KiraIOSBridge`**：
     - 将 `KiraIOSCore` 接入 `:shared-ios` 反向存储适配器与窄端口（`UserDefaultsKeyValueStore`、`AtomicJsonRuleSnapshotStorage`、`Libxml2HtmlBackend`、`ThreadSafeCookieStore`、`IOSLyricsDiskCache`）；
     - **`SharedMemoryImageCache`（双域封面隔离 + 单一 25% 内存池）**：全进程共享单一受内存上限约束的内存缓存，按 `DomainId` 物理隔离磁盘目录（`Caches/meta_cover/anime/covers` vs `Caches/meta_cover/music/covers`）；所有音乐视图、OP/ED/OST 候选面板与全屏封面动态取色均显式指定 `MusicDomainId`，严禁串写番剧封面盘缓存；
     - **`ProgressiveAssetResourceLoader`（`AVAssetResourceLoaderDelegate`）**：处理在线渐进式音乐流自定义 Scheme（精确 UTI 含 `org.xiph.flac`、每曲自定义头、`206`/`200 OK` 降级、音乐 `STREAM_CACHE`、`resourceLoader(_:didCancel:)` 立即取消 `URLSessionDataTask`）；
     - **`AVMusicPlayerBackend`**：实现 `:core-music` `MusicPlayerBackend`，管理 `AVAudioSession(.playback)`、`UIBackgroundModes = ["audio"]`、拔耳机暂停与来电中断三态恢复（仅打断前播中 + `.shouldResume` + 非独占焦点时恢复）、`MPNowPlayingInfoCenter`（点 `X` 关闭会话置 `nil`）与 `MPRemoteCommandCenter`（独占焦点期间拒绝远程复播）；`isOfflineLocalFile == true` 统一用 `URL(fileURLWithPath: uri)` 构造本地文件 URL 绕过在线缓存；`currentPositionMs()`/`currentDurationMs()` 读取周期观察者原子缓存值（零主队列同步阻塞）；`REPEAT_ONE` 将 `seek(to: .zero)` 与 `play()` 经 `completionHandler` 串联。
  2. **`KiraStreamIOS`（iOS 17.0+ `@Observable` SwiftUI 薄壳）**：
     - 4-Tab 根导航（番剧 / 音乐 / 收藏 / 我的）+ `lastMediaDomain` 收藏上下文记忆（经我的中转保持不变）；
     - **番剧视图**：推荐、每日放送、关键词搜索（支持 `tag:`）、规则源管理与**四 Tab 番剧详情**（概览含 Ranked 隐藏与 `tag:` 跳搜索、选集含 Stage 2 播控/离线非崩溃提示、关联含系列番剧互跳 + 壳层桥接 `RelatedOstPreviewSheet`[显式走音乐域缓存、未装音源引导、`:core-anime` 零依赖 `:core-music`]、角色懒加载含换番取消过期任务）；
     - **音乐视图**：极简顶栏发现/榜单与在线预览、五平台搜索、洛雪音源配置（含自托管推荐仓库与一键测活）、三类歌单与离线下载页、全局悬浮 `MiniPlayer`（SwiftUI 路由枚举与 `MiniPlayerVisibilityPolicy` 1:1 映射、下滑无文字拉回条、转暂停清零隐藏、暂停白名单 `▶`+`X` 清锁屏）与无底栏**动态主题全屏音乐播放页**（后台下采样提取封面主色 + 暗色对比遮罩、封面↔双语歌词、音质胶囊、显式换源、定时关闭、`♥`/`＋`/`⬇`、待播队列）；
     - **我的视图**：观看历史、来源配置、服务地址诊断与分域存储管理（番剧域 Stage 1 按能力即注册呈现业务无关降级说明）。

### 阶段 5：macOS CI `ios-gate` 门禁（`.github/workflows/ci.yml`）
- 新增独立作业 `ios-gate`（`runs-on: macos-15`，**不纳入** `publish.needs` 以与 Android 发版解耦）：
  1. 配置 JDK 17、Gradle `8.10.2`（`gradle/actions/setup-gradle@v4`）与 `~/.konan` / SPM 缓存，并记录冷/热构建耗时基线；
  2. 运行 `bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`；
  3. 在 `apps/android` 运行 `gradle :core-common:iosSimulatorArm64Test :core-anime:iosSimulatorArm64Test :core-music:iosSimulatorArm64Test :shared-ios:assembleKiraStreamKitXCFramework --no-daemon`；
  4. 在 `apps/ios/Packages/KiraIOSCore` 运行 `swift test`；
  5. 运行 `command -v xcodegen || brew install xcodegen && xcodegen generate`，动态探测可用 iOS 17+ Simulator `-destination` 执行 `xcodebuild test`（`CODE_SIGNING_ALLOWED=NO`）。

## 约束与清理

- **SQL / 存储契约**：不修改 Android Room `kira_local.db` `v2` schema（`apps/android/app/schemas/.../2.json` 零变动）；iOS `kira_local.sqlite` 严格在单一串行队列开启 `PRAGMA foreign_keys=ON`、`WAL`、`busy_timeout` 与显式事务；离线目录根与子目录必设 `NSURLIsExcludedFromBackupKey = true`。
- **Go / OpenAPI / Redis / Electron IPC**：本期零触碰 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types`、`apps/desktop`（不适用 Redis TTL 与 Electron IPC 变更）。
- **取消、过期回调与原生内存释放**：
  - `MusicCryptoPort.ios.kt`：全路径释放 `SecKeyRef`/`CFDictionaryRef`/`CFDataRef`/`CFErrorRef`，`z_stream` 必在 `finally` 调 `inflateEnd`/`deflateEnd`；
  - `Libxml2HtmlParser`：`XmlDocBox` 引用计数释放 `xmlDocPtr`，`xmlXPathContextPtr`/`xmlXPathObjectPtr` 在 `defer` 释放；
  - `FlowWatcher`：视图/ViewModel 销毁必调 `CancellableHandle.cancel()`；
  - `ProgressiveAssetResourceLoader`：`didCancel` 立即 `cancel()` 底层 `URLSessionDataTask`；
  - 番剧详情角色懒加载与 OP/ED/OST 候选检索：换番或关闭面板时立即取消过期 Task；
  - `MusicPlaybackController`：`PlatformLock` 原子保护 `resolveGeneration` 与 4 个 `Job?`，严禁持锁调后端。
- **合规与安全红线**：主仓零第三方 `.js` 与源站硬编码；`PlatformHttp.ios.kt` 禁用隐式 Cookie 与 `NSURLCache`；外部开放 API（Bangumi/LRCLIB）保持合规 `User-Agent`；生产路径零 `test-only` 或跳过注解。

## 风险与回退

- **故障可见性与探测**：KMP 编译、边界与纯 Swift 核心逻辑由本机即时暴露；XCFramework 链接、原生加密/`QuickJs` 模拟器运行期与 SwiftUI/Bridge 签名由 `macos-15` `ios-gate` 在 PR 阶段阻断暴露；若 `ios-gate` 实测 `quickjs-kt:1.0.0-alpha13` 在 `iosSimulatorArm64` 存在不可解原生崩溃或死锁，立即停止合入并回报用户评估 `JavaScriptCore` 备选实现。
- **停止、回退与不可损数据保护**：新增 `:shared-ios`、`apps/ios/` 与独立 `ios-gate` 完全隔离，可整 PR 回退而不影响 Android/Go/Desktop 主干与发版；严禁损失 Android 既有持久化数据与 `schemas` 及 iOS `USER_LIBRARY`/`OFFLINE_MEDIA`。
