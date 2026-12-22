# 实施选择

## 现状和证据

本计划严格对应 [research.md](research.md) 中已验证与高可信结论 `R-1`~`R-5`（含对缓存 `ktor-client-okhttp-jvm-3.1.0.jar` 与 `ktor-client-core-jvm-3.1.0.jar` 的字节码核验）：

- **模块与发布基线（`R-1`、`E-1`、`E-18`~`E-20`）**：保持 `apps/android` 为 Gradle 根工程、保持 `:app` 目录位置与 `app-release.apk` 输出路径不变，新增 `:core-anime` 子模块（独立 `android.namespace = "io.github.red060324.kirastream.core.anime"`、`compileSdk = 35`、`minSdk = 26`、`JvmTarget.JVM_17`）并由 `:app` 依赖。
- **XPath 与多端工具链（`R-2`、`R-3`、`E-4`~`E-6`、`E-21`~`E-23`）**：`fleeksoft/ksoup` 不支持 `selectXpath`；通过 `applyDefaultHierarchyTemplate()` + 共享 `jvmCommonMain` / `jvmCommonTest`（由 `androidMain`/`desktopMain` 与 `androidUnitTest`/`desktopTest` 分别共享）让 Android 与 Desktop 复用 `Jsoup` 和 Ktor `OkHttp` 引擎，同时保持 `iosMain`（Ktor `Darwin` 引擎）完整自动生成。所有 Gradle 脚本统一使用 `named(...)`/`getByName(...)`，兼容 CI（Gradle 8.10.2）与本地（Gradle 9.9.4）。
- **核心替换与零数据损失（`R-4`、`E-3`、`E-7`~`E-17`）**：完整保留 Android 既有 Media3 播放与并发加速、`WebViewStreamSniffer`、`CoverFallbackInterceptor`、`PosterTiming`、`AppUpdater` 与 33 个 `ui/**` 文件的原有视觉交互，仅调整必要的包引用、异常分类兼容与平台注入接线。

## 最小替代与推荐

### 1. 模块与源集拓扑（`apps/android`）

```text
apps/android/
├── settings.gradle.kts        # include(":app", ":core-anime")
├── gradle/libs.versions.toml  # 新增 kotlin-multiplatform、android-library、ktor 3.1.0、okio 3.10.2
├── core-anime/
│   ├── build.gradle.kts       # android.namespace = "...core.anime", compileSdk=35, minSdk=26, JVM_17
│   │                          # androidTarget + jvm("desktop") + iosArm64 + iosSimulatorArm64
│   └── src/
│       ├── commonMain/        # domain/、data/remote/（REST+WS+LoadTimings+CoverPath）、
│       │                      # data/repository/、data/rule/（核心+SniffedMediaStream+接口）、
│       │                      # data/local/（Okio缓存/库+SettingsStore逻辑）、data/media/
│       ├── jvmCommonMain/     # Jsoup HtmlXpathEngine、Ktor OkHttp 显式引擎（含 wsPingIntervalMs）、
│       │                      # isWebSocketHandshakeNotFound、Normalizer NFKC、JVM Clock/Lock/UUID、
│       │                      # InputStream(不关调用方流)/File 兼容重载
│       ├── androidMain/       # Android 轻量便捷工厂函数（如从 Context 取 Path）
│       ├── desktopMain/       # Desktop JVM 入口补全（共用 jvmCommonMain）
│       ├── iosMain/           # Ktor Darwin 显式引擎、NSString NFKC/NSUUID/Clock/Lock、
│       │                      # isWebSocketHandshakeNotFound、HtmlXpathEngine 编译级守卫占位
│       ├── commonTest/        # 纯 KMP 核心单测（kotlin.test + ktor-client-mock + Okio）
│       └── jvmCommonTest/     # 依赖 Jsoup XPath 与真实 OkHttp 本地回环 ServerSocket 的单测
└── app/                       # Android 壳：保持原目录、Media3、WebViewStreamSniffer、WebViewCookieJar、
                               # SharedPreferences/SQLite 适配器、Coil CoverFallbackInterceptor、AppUpdater、33 个 UI 文件
```

### 2. 分步实施顺序（`Contract -> Core -> Adapter -> Wiring & Verification`）

1. **契约与 Gradle 多模块骨架（T-1）**：
   - 更新 `settings.gradle.kts`、`build.gradle.kts`、`libs.versions.toml`，建立 `:core-anime` 模块（独立 `android.namespace = "io.github.red060324.kirastream.core.anime"`、`compileSdk = 35`、`minSdk = 26`、`JvmTarget.JVM_17`，4 个 target、`jvmCommonMain` + `jvmCommonTest` + `iosMain`）并配置 `:app` 依赖 `:core-anime`；
   - 在 `commonMain` 定义跨平台基础契约：`RemoteHttpException(statusCode, message)`、`RuleStorageException`、`HtmlXpathEngine`、`PlatformCookieStore`（`loadCookieHeader`、`saveSetCookies`、`getVerifiedUserAgent`、`recordVerifiedUserAgent`）、`KeyValueStore`、`RuleSnapshotStorage`（含 `loadFallbackSnapshot()`）、`createPlatformHttpClient(wsPingIntervalMs: Long? = null, ...)`、`isWebSocketHandshakeNotFound(t: Throwable)` 以及轻量平台原语（`currentTimeMillis`、`monotonicTimeMillis`、`formatClockTime`、`PlatformLock`、`normalizeNfkc`、`randomUuid`）。
2. **领域模型、严格 URL 工具与纯工具迁移（T-2）**：
   - 迁入 `domain/model/`（将 `CatalogModels.formatRating` 替换为纯 Kotlin 四舍五入实现，显式处理 `<=0.0`/`NaN`/`Infinity` 与进位如 `8.0 -> "8.0"`、`8.95 -> "9.0"`）、`domain/repository/`、`LoadTimings`（内存流与单调时钟入 `commonMain`，`PosterTiming` 留在 `:app`）；
   - 迁入 `data/media/MediaFingerprintCalculator`（`commonMain` 面向 `okio.Source` + `HashingSource.md5()`，显式说明流所有权；`jvmCommonMain` 保留既有 `computeMd5First16M(InputStream)` 重载且**不关闭**调用方输入流以保持行为兼容）；
   - 提供纯 Kotlin 跨平台 URL 工具：严格校验 scheme/host/IPv6 语法（拒绝 `""`、`"://malformed"`、未闭合 IPv6 `"http://[::1"`，服务 `QueryPage.sameQueryPage` 与 `KazumiRuleCatalogParser.validateRepoUrl`）、RFC 3986 相对路径合并（服务 `KazumiHtmlExtractor.resolveUrl` 与 `M3u8LocalRewriter.absolutizeUris`）、百分号解码（服务 `CoverUrlNormalizer` 的 `wsrv.nl/?url=` 解码），以及符合 RFC 8089 的 `file:///` URI 编码（正确转义空格/非 ASCII 字符并兼容 Windows 盘符路径）。
3. **本地存储核心迁移与零数据损失适配（T-3）**：
   - `LocalLibraryStore` 与 `CatalogTtlCache` 迁入 `commonMain`，改用 `okio.FileSystem.SYSTEM` + `okio.Path` + `PlatformLock` + `okio.ByteString`：
     - 保持原磁盘路径 `kirastream_library_v1.json`、`kirastream_catalog_ttl`、编码文件名（如 `popular_726563656e745fe799bee59088.json`）及 JSON 格式 100% 不变；
     - `LocalLibraryStore` 改用 `atomicMove` 时保留 `catch (IOException)` 回退直接覆盖写并删除 `.tmp`（防止非原子覆盖失败吞写）；
     - `CatalogTtlCache.prune()` 与 `cacheSizeBytes()` 对 `metadataOrNull(path)?.lastModifiedAtMillis` 与 `size` 做显式可空保护（不为 `null` 误当 `0L` 删除有效缓存）；
     - 不在 `:app` 强加无效次构造器，改由 `androidMain` / `:app` 工厂函数或 `KiraStreamApp` 直接传入 `okio.Path`。
   - `DeviceSettingsStore` 与 `SettingsValidator` 迁入 `commonMain`，接收 `KeyValueStore` 与显式参数 `defaultApiBaseUrl: String`（由 `:app` 传入 `BuildConfig.API_BASE_URL`）；Android 侧 `SharedPreferencesKeyValueStore` 读写原 `PREFS_NAME` `SharedPreferences`，保持全部 26 个键名（含内联 `"dm_scale"`、`"dm_speed"`、`"dm_modes"`）与默认值 100% 不变。
4. **Ktor 3 REST & WebSocket 与仓储层迁移（T-4）**：
   - 4 个 REST API（`CatalogApi`、`DanmakuApi`、`SyncApi`、`AiApi`）迁移至 Ktor 3 实现（保持原接口签名，空 Query 参数不拼接 `"null"`，非 2xx 显式抛出 `RemoteHttpException`）；由 `AppContainer` 共享单个 Ktor `HttpClient`（按单请求 `timeout {}` 配置差异超时）并提供 `close()` 供 `KiraStreamApp.reloadContainer()` 释放旧容器；在 `CatalogApi` 挂载轻量请求计时钩子向 `LoadTimings` 记录目录请求结果（格式：`目录 请求完成 Xms` / `目录 请求失败` / `目录 已取消`，注明与原 OkHttp 底层 TCP 分段文案的受控微调）。
   - `DanmakuSocketClient` 与 `WatchPartyClient` 迁至 Ktor 3：
     - **心跳双保险**：通过 `createPlatformHttpClient(wsPingIntervalMs = 30_000L)` 在 `jvmCommonMain` 直接配置 OkHttp `engine { config { pingInterval(30_000L, TimeUnit.MILLISECONDS) } }`，同时在 `commonMain` 配置 `WebSockets { pingIntervalMillis = 30_000L }` 覆盖 `Darwin`；
     - **有序出站与安全关闭**：非挂起方法（`sendSyncControl`、`sendChat`、`sendSync`）通过有界出站 `Channel<String>`（`trySend`）由当前 WS 会话协程顺序消费 `send(Frame.Text)`；修正并保留原方法名 `WatchPartyClient.disconnectRoom()` 与 `shutdown()`，`shutdown()` 在取消协程与关闭 `httpClient` 前有界等待最佳努力 `"leave"` 通知，且重复调用幂等；`WatchPartyClient.createRoom()`/`fetchRoom()` 改用 Ktor 并保证短生命周期客户端确定关闭或复用共享客户端；
     - **404 断重连**：捕获握手异常后调用 `isWebSocketHandshakeNotFound(t)`（`jvmCommonMain` 同时识别 Ktor `ResponseException`/`WebSocketException` 与 OkHttp `ProtocolException` 404 握手错误），命中 404 立即标记结束并停止重连，非 404（如 503）仍按原策略退避重连。
   - 4 个 `RepositoryImpl`（`SyncRepositoryImpl` 注入 `deviceName: String`）迁入 `commonMain`，所有捕获分支先显式 `if (e is CancellationException) throw e`，再将 `RemoteHttpException` 与 `kotlinx.io.IOException`（读取 `e.message`）归一化为既有 `CatalogError`。
5. **规则引擎与诊断核心迁移（T-5）**：
   - 将 14 个纯规则文件 + 上提的 `SniffedMediaStream` + `KazumiRuleStore` 状态核心迁入 `:core-anime` `commonMain`：
     - `KazumiRuleEngine` 改用 Ktor 3：移除受限头 `Connection: keep-alive`；在 HTML 搜索（原 L81）与 API 搜索（原 L198）**两条路径**同时设置单次 `requestTimeoutMillis = 20_000L` 与 `socketTimeoutMillis = 20_000L`（`fetchChapterRoads` 保持默认 10s）；通过 Ktor `HttpSend` 插件按每一跳重定向后的实际 `request.url` 清理旧 `Cookie` 头并经 `PlatformCookieStore` 读写 Cookie 与 `Set-Cookie`（同时保持 OkHttp 引擎默认不挂重复 `cookieJar`，彻底防止双 Cookie 或跨域名 302 泄漏）；保留 `fetchRawTextWithFallback` 的多镜像回退、UTF-8 BOM 剥离与 SHA-256 校验；
     - `KazumiHtmlExtractor` 与 `Challenge` 通过 `HtmlXpathEngine` 解耦（`jvmCommonMain` 委托 `Jsoup`，`iosMain` 显式抛 `UnsupportedOperationException("iOS XPath runtime deferred to Stage 3")`）；
     - `M3u8LocalRewriter`、`RuleUpdates`、`DiagnosticTimeline` 改用 `okio.FileSystem`/`ByteString.md5()/sha256()/hmacSha256()`、`kotlin.io.encoding.Base64`、`PlatformLock`、`formatClockTime`；`TitleTarget` 改用 `normalizeNfkc`、`lowercase()` 与 `Char.isLetterOrDigit() || it == '+'`；
     - 受控公开跨模块所需的全部 18+ 原 `internal` 符号（`TitleTarget`、`VerificationRequired`、`SearchResult`、`rankedSearch`、`searchAliases`、`sameQueryPage`、`resolveUserAgentFor`、`sourceId`、`ByteArray.sha256`、`KazumiRuleStore.snapshots`/`RuleSnapshot`/`StoredRule`/`saveManual`/`saveDownloaded`、`RuleDirectory`/`directory()`/`versionOrder()`/`download()`、`DiagnosticEvent`/`DiagnosticTimeline`/`diagnostics`、`requiresVerification`），完整保持 `KazumiRuleStore` 的 `serial`/来源/版本写保护、`readOnly` 降级与 `DiagnosticTimeline` 的脱敏/40 条有界不变量；
     - Android `:app` 保留 `WebViewStreamSniffer`、`WebViewCookieJar`（实现 `PlatformCookieStore`）、`AndroidRuleSnapshotStorage`（保留原 `SQLiteOpenHelper("installed-rules.db")`、旧 `SharedPreferences`/`assets/rules.local.json` 迁移与 `loadFallbackSnapshot()` 只读降级，写失败抛出或保留 `RuleStorageException`）。
6. **`:app` 接线、R8 规则、测试拆分与 CI 更新（T-6 ~ T-8）**：
   - 更新 `KiraStreamApp.kt` 注入 `BuildConfig.API_BASE_URL`、设备名与平台适配器并在 `reloadContainer()` 关闭旧 `AppContainer`；更新 `RuleOnboardingScreen` 异常分支识别 Ktor 超时与 `RuleStorageException`；其余 32 个 UI 文件仅对齐必要 import/工厂调用，零视觉与交互改动；
   - 按精确方法映射拆分 32 个基线单测（109 用例）并新增边界反例测试（含 `WebViewCookieJarTest`、`DeviceSettingsStoreTest`、`KazumiRuleStoreCoreTest`、真实 OkHttp 回环 404/503 stub）；
   - 更新 `proguard-rules.pro`（及 `:core-anime` `consumerProguardFiles`）保护 Ktor 3、`org.slf4j.**`、`java.lang.management.**`、`kotlinx.io.**`、`kotlin.Metadata` 与全部 42 个 `@Serializable` DTO（含私有 DTO 类与 `$$serializer`）；更新 `.github/workflows/ci.yml` 的 `android-gate` 增量执行 `:core-anime:desktopTest :core-anime:testDebugUnitTest`。

## 约束与清理

- **跨端契约与合规边界**：不修改 `services/api`（Go）、`docs/api/openapi.yaml`、`packages/shared-types` 与 `apps/desktop`（Electron）；不新增表、Redis Key 或 Electron IPC；严守端云合规红线，不内置第三方站点 URL。
- **资源生命周期与并发取消**：
  - `AppContainer` 共享 Ktor `HttpClient` 并在 `KiraStreamApp.reloadContainer()` 中关闭旧实例；
  - `DanmakuSocketClient.close()` 与 `WatchPartyClient.disconnectRoom()`/`shutdown()` 幂等关闭出站通道、有界等待 `"leave"`、取消协程并关闭 `HttpClient`；
  - `KazumiRuleEngine` 与 4 个 Repository 正确传播 `CancellationException`，不吞取消异常；
  - `LocalLibraryStore`、`CatalogTtlCache`、`KazumiRuleStore`、`DiagnosticTimeline` 共享状态继续受 `PlatformLock` 保护。
- **包名与二进制兼容**：迁入 `:core-anime` 的核心类保持既有包名 `io.github.red060324.kirastream.*`，降低 `:app` 改动面并保证现有 `proguard-rules.pro` 包路径匹配规则继续生效。

## 风险与回退

- **风险 1（Ktor 3 `ktor-client-okhttp` WS 404 与心跳行为差异）**：通过引擎层 `pingInterval` + `isWebSocketHandshakeNotFound` + 本地回环 `ServerSocket` 真实 OkHttp 测试闭环。
- **风险 2（R8 混淆裁剪私有 `@Serializable` DTO / `slf4j` / `BuildConfig.API_BASE_URL`）**：显式传引擎、补齐 `proguard-rules.pro`（含 `kotlin.Metadata` 与全量 DTO）、校验 R8 `usage.txt`/`mapping.txt` 与 `classes*.dex`，并在交付报告如实标明未做真机 Release 冷启冒烟。
- **风险 3（Gradle 8.10.2 CI vs Gradle 9.9.4 本地与 `-Xmx2048m` 堆限制）**：构建脚本禁用 Gradle 9 废弃 DSL，并在 PR CI（Ubuntu + Gradle 8.10.2）中闭环验证全部门禁与堆内存余量。
- **绝不可损失的数据**：Android 既有 `filesDir/kirastream_library_v1.json`、`cacheDir/kirastream_catalog_ttl`、`SharedPreferences` 26 键与 `installed-rules.db` SQLite 规则库；本次零磁盘格式变更，异常时可直接整 PR 回退至 `abd0389`。
