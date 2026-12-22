# 将 Android 客户端核心层重构迁移为 KMP 多模块 `commonMain` 架构

Kind: architecture
Risk: high
Branch: chore/kmp-core-migration
Base: abd0389787fac9ee4b45601a057aece631d8710a

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|先只做纯架构重构迁移，不新增功能、不修改现有用户可见功能与交互|当前会话 2026-12-22：“我们先把之前的重构行吗；先不要动新功能/修改功能；只做重构迁移？”|
|U-2|目标|采用档位 2，将客户端核心模块迁移至面向 Android / iOS / macOS / Windows 四端通用的 KMP `commonMain` 底座（含网络与存储层跨平台化）|当前会话 2026-12-22：“档位2”、“唉我忘记说了，我还想扩展到ios来着”|
|U-3|限制|播放器沿用组合 2（Android 保留 Media3、后续 iOS 用 AVPlayer、桌面用 libmpv），本次不动播放器内核与并发加速，也不改页面 UI|当前会话 2026-12-22：“那我们先用方案2；然后后面追求极致体验再把mac/win已经用的libmpv迁移到手机行吗”|
|U-4|限制|保持现有 Android CI、自动发版、OTA 产物路径与 `make pre-merge` 门禁不被破坏，并兼容既有 Android 本地用户数据|仓库规范 `AGENTS.md`、`.github/workflows/release-android.yml`|
|F-1|现状|`apps/android` 为单模块 Gradle 工程（仅 `:app`），Kotlin 2.1.0 + AGP 8.7.3，78 个生产 `.kt` 文件（含 33 个 `ui/**` 与 2 个根目录文件）与 32 个单测文件（109 个 `@Test` 用例，无 Robolectric）|`apps/android/settings.gradle.kts#L1-L24`、`apps/android/gradle/libs.versions.toml#L1-L58`|
|F-2|现状|CI 与发布脚本固定 `working-directory: apps/android`、任务 `:app:testDebugUnitTest :app:assembleRelease`、APK 路径 `apps/android/app/build/outputs/apk/release/app-release.apk`，并扫描 `classes*.dex` 核验生产 API URL；Release 启用 R8 混淆且 `proguard-rules.pro` 仅覆盖 Retrofit/OkHttp/Jsoup/Serialization|`ci.yml#L61-L86`、`release-android.yml#L111-L146`、`release.py#L200-L235`、`proguard-rules.pro#L1-L39`|
|F-3|现状|`KazumiHtmlExtractor` 与 `Challenge` 依赖 `Jsoup.selectXpath` 评估社区 XPath 1.0 规则；`fleeksoft/ksoup` 不支持 XPath|`KazumiHtmlExtractor.kt#L35-L76`、`Challenge.kt#L1-L36`|
|F-4|现状|既有 Android 用户数据存于 `filesDir/kirastream_library_v1.json`、`cacheDir/kirastream_catalog_ttl`、`SharedPreferences`（26 个键含 `BuildConfig.API_BASE_URL` 默认值与内联 `"dm_scale"`/`"dm_speed"`/`"dm_modes"`）及 `installed-rules.db` SQLite（含只读回退旧 `SharedPreferences`）|`LocalLibraryStore.kt#L60-L75`、`CatalogTtlCache.kt#L95-L108`、`DeviceSettingsStore.kt#L1-L90`、`KazumiRuleStore.kt#L17-L92`|
|F-5|现状|`data/remote` 与 `data/repository` 耦合 Retrofit（`HttpException`、`HttpTiming`）与 OkHttp（双 30s 心跳 `WebSocket`、`Connection: keep-alive`、HTML/API 双路径 `20s` 搜索超时、`WebViewCookieJar` Cookie+已验证 UA）；`domain/model` 与 `data/rule`/`data/media` 含 `String.format`、`java.io.*`、`Normalizer`、`MessageDigest`/`Mac` 及 18+ 跨模块 `internal` 引用|`CatalogApi.kt#L1-L59`、`CatalogModels.kt#L60-L75`、`CatalogRepositoryImpl.kt#L160-L185`、`KazumiRuleEngine.kt#L25-L90`、`WatchPartyClient.kt#L1-L90`|

## 用户现场与影响

用户计划后续将 KiraStream 从 Android 原生客户端扩展至 macOS、Windows 与 iOS 四端，并新增音乐曲库及 UI 重构。为避免新旧改动混杂、同时不再增加 Android 专属技术债，用户明确要求先执行一次纯架构重构迁移（档位 2）：只重构迁移核心层为 KMP 多模块 `commonMain` 底座，**不新增任何新功能、不修改任何现有功能与 UI 表现**。

受影响对象为 `apps/android` Gradle 工程结构、核心业务代码包（`domain/`、`data/remote/`、`data/repository/`、`data/rule/`、`data/local/`、`data/media/`）、对应 32 个单元测试（109 个 `@Test`）、ProGuard/R8 混淆配置与 CI 门禁。当前主干基线为 `abd0389787fac9ee4b45601a057aece631d8710a`（含已发布的 Android v1.5.14 代码与 PR #48 流程升级）。

环境区分与限制：
- **本地替代环境**：macOS Apple Silicon，OpenJDK 17.0.21.1，PATH 上 Gradle 为 9.9.4，Android SDK 位于 `$HOME/Library/Android/sdk`；无完整 Xcode（仅 CommandLineTools，`xcodebuild` 不可用），已实测可完成四端 klib/jar 编译与 Android/Desktop 单测，但无法运行 iOS 模拟器单测。
- **CI 原始环境**：GitHub Actions `ubuntu-latest`，Temurin JDK 17，Gradle 8.10.2，运行 Android/JVM 测试与 Debug/Release APK 构建（非 macOS 宿主机，不调用 iOS 编译任务）。
- **无 Robolectric / 无自动真机**：`:app` 仅配纯 JVM `junit` + `kotlinx-coroutines-test`，无 Robolectric，纯 JVM 下无法直接运行真实 `SQLiteOpenHelper`/`SharedPreferences` 与真机 Release APK 冷启冒烟。

## 当前实现和替代解释

在起草提案前，我们对现有 78 个生产文件、32 个单测文件（109 个用例）、发版/R8 链路及缓存的 Ktor 3.1.0 字节码做了逐项核查：

- **关键发现 1（XPath 不可用 `Ksoup` 平替）**：`KazumiHtmlExtractor.kt` 与 `Challenge.kt` 直接调用 `Jsoup.selectXpath` 评估社区 XPath 1.0 规则，而 `fleeksoft/ksoup` 仅支持 CSS 选择器。必须将 HTML/XPath 解析抽象为 `commonMain` 的 `HtmlXpathEngine` 边界：Android 与 Desktop 通过 `jvmCommonMain` 共享既有的 `Jsoup` 实现（零回归），`iosMain` 先提供编译通过的清晰守卫占位（不宣称本轮支持 iOS 运行时 XPath 解析）。
- **关键发现 2（跨模块 `internal` 可见性与两处反向耦合）**：
  - `:app` 留存的 `DetailScreen`、`VerificationDialog`、`RuleManagerScreen`、`RuleOnboardingScreen`、`PlaybackDiagnostics` 与 `AndroidRuleSnapshotStorage` 直接引用了 `data/rule` 中 18+ 个 `internal` 符号（`TitleTarget`、`VerificationRequired`、`SearchResult`、`rankedSearch`、`searchAliases`、`sameQueryPage`、`resolveUserAgentFor`、`sourceId`、`ByteArray.sha256`、`KazumiRuleStore.snapshots`/`RuleSnapshot`/`StoredRule`/`saveManual`/`saveDownloaded`、`RuleDirectory`/`directory()`/`versionOrder()`/`RuleDirectory.download()`、`DiagnosticEvent`/`DiagnosticTimeline`/`KazumiRuleEngine.diagnostics`、`requiresVerification`）。拆入 `:core-anime` 后必须通过受控公开 API 暴露，同时保留既有原子写保护与脱敏/有界不变量。
  - **两处反向耦合**：① `CandidateResult.Found` 引用了定义在 Android 专属 `WebViewStreamSniffer.kt` 中的 `SniffedMediaStream`，需将纯数据类 `SniffedMediaStream` 上提至 `:core-anime` `commonMain`；② `KazumiRuleEngine.resolveUserAgentFor` 直接静态调用 `WebViewCookieJar.getVerifiedUserAgent`，且需支持逐跳重定向 Cookie 读写与 `Set-Cookie` 回写，需统一抽象 `PlatformCookieStore`（`loadCookieHeader`/`saveSetCookies`/`getVerifiedUserAgent`/`recordVerifiedUserAgent`），由 Android `WebViewCookieJar` 实现并经 Ktor `HttpSend` 逐跳拦截注入（避免重复 OkHttp `cookieJar` 或跨域名 302 泄漏 Cookie）。
- **关键发现 3（隐蔽 Android/JVM/Retrofit 耦合与零数据损失边界）**：
  1. **`BuildConfig.API_BASE_URL` 与发版 DEX 校验**：`DeviceSettingsStore` 读取 26 个持久化键（含内联 `"dm_scale"`/`"dm_speed"`/`"dm_modes"`）并依赖 `:app` 的 `BuildConfig.API_BASE_URL`，且 `release.py#L214-L216` 扫描 Release APK `classes*.dex` 核实生产 API URL 字符串存在。`:core-anime` 不引入 `BuildConfig`，由 `:app` 显式传入 `defaultApiBaseUrl = BuildConfig.API_BASE_URL`。
  2. **`data/repository` 异常模型与取消传播**：`CatalogRepositoryImpl`、`DanmakuRepositoryImpl` 与 `AiRepositoryImpl` 显式捕获 `retrofit2.HttpException`（400/404/5xx）与 `java.io.IOException`（`localizedMessage`）。Ktor 3 默认 `expectSuccess = false`，需在 `commonMain` 定义 `RemoteHttpException(statusCode, message)` 并在 4 个 Repository 中先显式重抛 `CancellationException` 再按 `RemoteHttpException`/`kotlinx.io.IOException` 归一化；同时 `RuleOnboardingScreen#L96-L105` 需兼容识别 Ktor `HttpRequestTimeoutException`/`ConnectTimeoutException` 与存储异常。
  3. **隐藏的 JVM-only API、严格 URL 与公共签名**：`CatalogModels.kt#L69` 的 `String.format("%.1f", score)` 与各处 `String.format`/`toByteArray(Charsets.UTF_8)` 改用纯 Kotlin/`encodeToByteArray()`/`okio.ByteString.hex()`；`MediaFingerprintCalculator`（`okio.Source`，`jvmCommonMain` 保留不关闭调用方流的 `InputStream` 重载）与 `M3u8LocalRewriter`（`okio.Path` + 符合 RFC 8089 的 `file:///` URI 编码）通过兼容重载衔接 `:app`；`QueryPage.sameQueryPage`、`KazumiRuleCatalogParser.validateRepoUrl`、`KazumiHtmlExtractor.resolveUrl`、`M3u8LocalRewriter.absolutizeUris` 与 `CoverUrlNormalizer` 需保持严格 URL 校验、RFC 3986 相对路径合并与 `wsrv.nl` 解码语义，不可盲信 Ktor `URLBuilder` 的宽松补全。
  4. **目录请求耗时监控**：`LoadTimings` 内存日志流迁入 `:core-anime` `commonMain`，Ktor `CatalogApi` 挂载请求耗时钩子写入目录耗时（单段总耗时/失败/取消）；`PosterTiming`（Coil）与 `CoverFallbackInterceptor`（OkHttp `Interceptor`）留在 `:app`。
  5. **Android 既有本地数据零丢失**：`LocalLibraryStore`（保留 `atomicMove` 失败覆盖回退）与 `CatalogTtlCache`（保护可空 `lastModifiedAtMillis`/`size` 元数据）切 `okio.FileSystem.SYSTEM` 保持原文件路径与 JSON 结构不变；`DeviceSettingsStore` 与 `KazumiRuleStore`（含 `RuleSnapshotStorage.loadFallbackSnapshot()` 只读回退旧 `SharedPreferences`）保留 Android 既有 `SharedPreferences` 与 `SQLiteOpenHelper("installed-rules.db")` 实现。
- **关键发现 4（Ktor 3.1.0 字节码实证的 WebSocket / 超时 / R8 陷阱与测试拆分）**：
  - **Ktor 3.1.0 `ktor-client-okhttp` WebSocket 两大实证陷阱**：核查本地缓存 `ktor-client-okhttp-jvm-3.1.0.jar` 与 `ktor-client-core-jvm-3.1.0.jar` 字节码确认：① `OkHttpWebsocketSession.onFailure` 仅对 HTTP `401` 传递 `Response`，对 HTTP `404` 丢弃 `Response` 并抛出 `java.net.ProtocolException`；② `WebSockets` 插件对 `DefaultWebSocketSession`（含 `OkHttpWebsocketSession`）直接跳过 `pingIntervalMillis` 配置。因此必须由 `createPlatformHttpClient(wsPingIntervalMs)` 在 `jvmCommonMain` 通过 OkHttp `engine { config { pingInterval(...) } }` 为 `DanmakuSocketClient` 与 `WatchPartyClient` 真实配置 30s 心跳（`commonMain` 同时配 `WebSockets { pingIntervalMillis }` 覆盖 `Darwin`），并通过 `expect fun isWebSocketHandshakeNotFound(t: Throwable): Boolean` 归一化跨引擎 404 握手错误，且用真实 `HttpClient(OkHttp)` 连接本地回环 stub 验证。
  - **受限 Header、双路径 20s 超时与 WS 并发顺序**：移除 Ktor 受限头 `Connection: keep-alive`；`KazumiRuleEngine` 的 HTML 搜索（L81）与 API 搜索（L198）两条路径均须同时设置 `requestTimeoutMillis = 20_000L` 与 `socketTimeoutMillis = 20_000L`（否则 OkHttp 10s readTimeout 会提前掐断）；非挂起 WS 发送接口改由有界出站 `Channel<String>` 顺序消费，`shutdown()` 优雅发 `"leave"` 后再取消并关闭客户端；`AppContainer` 共享 Ktor `HttpClient` 并提供 `close()` 供 `KiraStreamApp.reloadContainer()` 释放旧连接池。
  - **Release R8 / ProGuard 防护**：显式传入引擎规避 `ServiceLoader`；全仓共 42 处 `@Serializable`（含私有 DTO 如 `WatchPartyInboundDto`、`LibraryEnvelope`、`CachedCalendarPayload`、`RuleSnapshot`），`proguard-rules.pro` 须覆盖 Ktor 3、`org.slf4j.**`、`java.lang.management.**`、`kotlinx.io.**`、`kotlin.Metadata` 与全部 DTO 序列化器，并通过检查 R8 `usage.txt`/`mapping.txt` 与 `classes*.dex` 校验留存。
  - **TitleTarget 正则与 Kotlin/Native 残余风险**：`TitleTarget.kt` 将 `Locale.ROOT` 改 `lowercase()`、`NON_CORE` 改 `Char.isLetterOrDigit() || it == '+'`，其余前后行断言在 iOS 模拟器运行前记为残余风险。
  - **32 个单测（109 用例）精确拆分**：`ResolutionTest.kt` 必须拆出 `callbacksCannotMoveFromOldPageToNewSelection`（引用 `ActiveSniffSession`/`KiraSniffJsBridge`）留在 `:app`；`LocalLibraryAndUpdaterTest.kt` 含 4 个测试，其中 `LocalLibraryStore`/`KazumiHtmlExtractor`/`M3u8LocalRewriter` 迁入 `:core-anime`，`AppUpdater` 留在 `:app`；`:app` 另补 `WebViewCookieJarTest`，`:core-anime` 补 `DeviceSettingsStoreTest`（26 键）与 `KazumiRuleStoreCoreTest`（写保护），以基线 109 用例为非重复测试数底线。
  - **CI 与内存**：`:core-anime` 使用独立 `android.namespace = "io.github.red060324.kirastream.core.anime"` 与 `JvmTarget.JVM_17`；`ci.yml` 的 `android-gate`（被 `release-android.yml` `publish.needs` 强依赖）增量运行 `:core-anime:desktopTest :core-anime:testDebugUnitTest`，并关注 `-Xmx2048m` 堆内存余量。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/settings.gradle.kts#L1-L24|abd0389|阅读 Gradle 模块配置与仓库声明|仅 `include(":app")`，`dependencyResolutionManagement` 使用 `google()` 与 `mavenCentral()`|
|E-2|源码|apps/android/gradle/libs.versions.toml#L1-L58|abd0389|核对 Kotlin/AGP/依赖版本|Kotlin 2.1.0、AGP 8.7.3、kotlinx.serialization 1.7.3、coroutines 1.10.1、Coil 3.0.4、Retrofit 2.11.0、OkHttp 4.12.0、Jsoup 1.18.3|
|E-3|实验|evidence/baseline-gradle-audit.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Gradle 9.9.4 abd0389|运行 `:app:testDebugUnitTest --no-daemon` 并统计 JUnit XML 与静态审计 78 个生产文件及 32 个单测文件|基线 32 套件 109 个 `@Test` `BUILD SUCCESSFUL`（26s）；核实 33 个 `ui/**` + 2 个根文件 + 43 个核心文件，盘点 18+ 跨模块 `internal` 符号、Ktor 3.1.0 WS/OkHttp 字节码行为、`ResolutionTest`/`LocalLibraryAndUpdaterTest` 精确拆分与无 Robolectric 约束|
|E-4|实验|evidence/kmp-probe-result.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Gradle 9.9.4 无 Xcode|隔离工程验证 KMP 2.1.0 + AGP 8.7.3 + Ktor 3.1.0（含 `websockets`/`mock`/`okhttp`/`darwin`）+ Okio 3.10.2 + `jvmCommonMain`（Jsoup）+ `applyDefaultHierarchyTemplate()`|`:core:desktopTest`、`:core:testDebugUnitTest`、`:core:compileKotlinIosArm64` 与 `:core:compileKotlinIosSimulatorArm64` 全部 `BUILD SUCCESSFUL`（22s），证实 `jvmCommonMain` 与 `iosMain` 共存且显式传引擎可行|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiHtmlExtractor.kt#L35-L76|abd0389|检查 HTML 搜索与剧集提取逻辑|`parseSearchResults` 与 `parseChapterRoads` 直接调用 `Jsoup.parse` 与 `selectXpath`|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/Challenge.kt#L1-L36|abd0389|检查反爬人机验证检测|调用 `Jsoup.parse`、`selectXpath` 与 CSS `select`/`closest`|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRuleStore.kt#L17-L92|abd0389|检查规则快照模型、SQLite 持久化与只读降级|`RuleSnapshot`（L17-L44）为纯 Kotlin `@Serializable`，底层由 `SQLiteOpenHelper("installed-rules.db")` 读写并在加载失败时回退只读读取旧 `SharedPreferences`|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/local/LocalLibraryStore.kt#L60-L75|abd0389|检查追番与历史持久化|主构造器接收 `File`，`Context` 仅作 `File(context.filesDir, "kirastream_library_v1.json")` 重载|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/local/CatalogTtlCache.kt#L95-L108|abd0389|检查目录 TTL 缓存持久化|主构造器接收 `File`，`Context` 仅作 `File(context.cacheDir, "kirastream_catalog_ttl")` 重载|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/local/DeviceSettingsStore.kt#L1-L135|abd0389|检查设备设置持久化与默认值|读写 26 个 `SharedPreferences` 键（含内联 `"dm_scale"`/`"dm_speed"`/`"dm_modes"`）、`java.util.UUID` 及 `:app` 的 `BuildConfig.API_BASE_URL`（L129）|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/domain/model/CatalogModels.kt#L60-L75|abd0389|检查领域模型 JVM 依赖|`CatalogFormatters.formatRating`（L69）使用 JVM-only `String.format("%.1f", score)`|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/repository/CatalogRepositoryImpl.kt#L160-L185|abd0389|检查仓储层异常归一化|显式捕获 `retrofit2.HttpException`（400/404/5xx）与 `java.io.IOException`（`localizedMessage`）|
|E-13|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRuleEngine.kt#L25-L90|abd0389|检查规则引擎网络请求与 UA 依赖|调用 `WebViewCookieJar.getVerifiedUserAgent`，设置 `Connection: keep-alive` 并为搜索提升单请求超时至 20s|
|E-14|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/remote/CatalogApi.kt#L35-L59|abd0389|检查目录 API 与耗时监控|`CatalogApi.create` 挂载 `HttpTiming("目录")` 将耗时写入 `LoadTimings`|
|E-15|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/TitleTarget.kt#L1-L85|abd0389|检查标题归一化与正则|使用 `java.text.Normalizer.Form.NFKC`、`Locale.ROOT` 及 L77 `NON_CORE` `\p{L}\p{Nd}`|
|E-16|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/DiagnosticTimeline.kt#L52-L94|abd0389|检查诊断时间线实现|使用 `Mac(HmacSHA256)`、`SecureRandom`、`SimpleDateFormat` 与 `@Synchronized`|
|E-17|源码|apps/android/app/proguard-rules.pro#L1-L39|abd0389|检查 Release R8 混淆规则|仅保留 Retrofit/OkHttp/Jsoup/Serialization/KiraSniffJsBridge，尚无 Ktor/`slf4j`/`kotlin.Metadata` 规则|
|E-18|源码|.github/workflows/ci.yml#L61-L86|abd0389|检查 Android CI 门禁配置|`ubuntu-latest` + Gradle 8.10.2，`working-directory: apps/android`，执行 `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`（且 `publish` 依赖 `android-gate`）|
|E-19|源码|.github/workflows/release-android.yml#L111-L146|abd0389|检查 Android 自动发版流程|同目录使用 Gradle 8.10.2 执行 `:app:testDebugUnitTest :app:assembleRelease`|
|E-20|源码|.agents/scripts/release.py#L200-L235|abd0389|检查发版 APK 与 DEX 校验|读取 `apps/android/app/build/outputs/apk/release/app-release.apk` 并扫描 `classes*.dex` 核验生产 API URL|
|E-21|外部|https://github.com/fleeksoft/ksoup|2026-12-22 检索核对|核实 `ksoup` 是否支持 `selectXpath`|`ksoup` 仅支持 CSS 选择器，不支持 `selectXpath`|
|E-22|外部|https://ktor.io/docs/client-create-multiplatform-application.html|Ktor 3.1.0，2026-12-22 检索核对|核实 Ktor 3.1.0 KMP 引擎、WebSockets 与受限 Header 行为|支持 `OkHttp`/`Darwin`/`MockEngine` 与 `WebSockets`；`Connection` 属受限 Header 会抛 `UnsafeHeaderException`；实证 `ktor-client-okhttp` 丢弃 WS 404 Response 且跳过插件 `pingIntervalMillis`|
|E-23|外部|https://square.github.io/okio/multiplatform/|Okio 3.10.2，2026-12-22 检索核对|核实 Okio 多平台文件与哈希支持|`FileSystem.SYSTEM`、`ByteString.sha256()`、`hmacSha256()`、`HashingSource.md5()` 全支持 `commonMain`|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|在 `apps/android` 原位新增 `:core-anime` 子模块、保留 `:app` 路径与任务名，并由 `:app` 显式注入 `BuildConfig.API_BASE_URL`，可保住现有 CI、发版 APK 路径与 DEX 生产 URL 校验|E-1 E-10 E-18 E-19 E-20|若挪动 `:app` 或在 DEX 中丢失生产 API URL，CI 或 `release.py check_apk` 将直接失败|是|
|R-2|已验证|不能用 `fleeksoft/ksoup` 替代 `Jsoup.selectXpath`；必须将 HTML/XPath 解析抽象为 `commonMain` 边界，经 `jvmCommonMain` 为 Android/Desktop 保留 `Jsoup`，`iosMain` 提供编译级守卫占位|E-5 E-6 E-21|通过既有 `KazumiRuleEngineTest` 与 `AntiCrawlerVerificationTest` 验证 XPath 解析结果零漂移|是|
|R-3|已验证|在本地替代环境（macOS + Gradle 9.9.4 + 无 Xcode）下，KMP 2.1.0 + AGP 8.7.3 + Ktor 3.1.0（含 `websockets`/`mock`/`okhttp`/`darwin`）+ Okio 3.10.2 + `jvmCommonMain` 与 `applyDefaultHierarchyTemplate()` 共存，四端编译与 Android/Desktop 单测均通过|E-2 E-4 E-22 E-23|正式实施需避免 `by getting` 废弃语法，补验 `jvmCommonTest`，并在 CI 原始环境（Ubuntu + Gradle 8.10.2）回归 `:core-anime:desktopTest :core-anime:testDebugUnitTest`|是|
|R-4|高可信推断|将核心 REST/WS 客户端迁至 Ktor 3（显式传引擎、OkHttp 引擎层配置 30s WS 心跳、跨引擎归一化 WS 404 握手错误、移除 `Connection: keep-alive`、HTML/API 双路径设 20s `request+socket` 超时、逐跳 `HttpSend` Cookie/UA、统一 `RemoteHttpException` + 重抛 `CancellationException`）、用 `Okio`/纯 Kotlin 替换 `File`/哈希/`String.format`/URL 并保留既有 SQLite/`SharedPreferences` 适配器，可在零数据损失和 R8 Release 保护齐全的条件下完成档位 2 迁移|E-3 E-4 E-7 E-8 E-9 E-10 E-11 E-12 E-13 E-14 E-15 E-16 E-17 E-22 E-23|实施阶段必须通过全量迁移单测（含真实 OkHttp 回环 404/503 stub、>=109 基线用例）+ `:app:assembleRelease`（含 R8 `usage/mapping` 序列化器留存与 DEX URL 检查）证伪任何运行期或混淆退化|是|
|R-5|未知|iOS 端 XPath 运行时实现、Darwin 引擎真机网络/WS 行为及 `TitleTarget` 前后行断言在 Kotlin/Native 下的运行期表现需完整 Xcode 与 iOS 模拟器环境，本次仅交付编译级 `iosArm64`/`iosSimulatorArm64` 兼容底座而不交付可运行 iOS 应用，故不影响本次范围决策|无|留待后续 Stage 3 在具备 Xcode 环境时补齐 iOS 运行时实现与模拟器实测|否|

## 选择与限制

- **对比方案 1（最小纯 JVM 模块，档位 1）**：改动最小，但不替换 Retrofit/OkHttp/Jsoup/File，无法建立面向四端（含 iOS）的 `commonMain` 编译边界，用户已明确选择**档位 2**。
- **对比方案 2（采用方案：原位 KMP `:core-anime` 模块 + `commonMain` 迁移，档位 2）**：
  - 在 `apps/android` 新增 KMP 模块 `:core-anime`（独立 `android.namespace = "io.github.red060324.kirastream.core.anime"`，配置 `androidTarget()`、`jvm("desktop")`、`iosArm64()`、`iosSimulatorArm64()`，`jvmCommonMain` 承接 `Jsoup` 与 Ktor `OkHttp` 引擎，`iosMain` 承接 Ktor `Darwin` 引擎）；
  - 将 `domain/`、`data/remote/`（4 个 REST API + 2 个 WS 客户端转 Ktor，`LoadTimings` 迁入共享层并在 Ktor `CatalogApi` 保留目录耗时；OkHttp `CoverFallbackInterceptor` 与 Coil `PosterTiming` 留在 `:app`）、`data/repository/`、`data/rule/` 核心逻辑（含上提 `SniffedMediaStream` 与受控公开跨模块 API）、`data/local/` 核心逻辑与 `data/media/` 指纹计算迁入 `:core-anime` `commonMain`；
  - 严格保留 4 类平台适配器：`HtmlXpathEngine`（`jvmCommonMain` 走 `Jsoup`，`iosMain` 为编译级占位）、`PlatformCookieStore`（Android 走 `WebViewCookieJar` 经 Ktor `HttpSend` 逐跳读写 Cookie 与已验证 UA）、`KeyValueStore` / `RuleSnapshotStorage`（Android 保留原 `SharedPreferences` 与 `installed-rules.db` SQLite 含只读降级）、以及轻量平台原语（`normalizeNfkc`、`currentTimeMillis`、`monotonicTimeMillis`、`PlatformLock`、`randomUuid`、`formatClockTime`、`isWebSocketHandshakeNotFound`、`deviceName`）；
  - 显式传入 Ktor 引擎并补齐 `proguard-rules.pro` 规则（含 `slf4j`/`kotlinx.io`/`kotlin.Metadata` 与全部 DTO 序列化器），确保 `:app:assembleRelease` R8 混淆与 `release.py` DEX 生产 URL 校验稳定通过。
- **明确排除项与限制**：
  - 不新增音乐功能，不重构 UI 布局，不改动 Android `Media3` 播放与并发加速、不改 `WebViewStreamSniffer` 核心，不新增 `:desktop` / `:iosApp` 应用壳，不删除现有 `apps/desktop`（Electron），不改动 Go 后端或 OpenAPI 契约。
  - 已知环境限制：本机无 Xcode 无法运行 `iosSimulatorArm64Test`，Ubuntu CI 不执行 iOS 编译任务，`:app` 无 Robolectric 且自动化未覆盖真机 Release APK 冷启冒烟；本次在 `report.md` 如实标注已验证与未测边界。
