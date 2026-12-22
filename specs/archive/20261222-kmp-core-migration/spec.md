# 将 Android 客户端核心层重构迁移为 KMP 多模块 `commonMain` 架构

Format: 2
Spec ID: 20261222-kmp-core-migration
Tier: Full
Status: IMPLEMENTED
Branch: chore/kmp-core-migration
Base: abd0389787fac9ee4b45601a057aece631d8710a

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|在 `apps/android` 原位升级为 KMP 多模块工程，新增 `:core-anime`（声明 Android、Desktop JVM 与 iOS arm64/Simulator arm64 目标）并由 `:app` 依赖，保留 `:app` 目录与发版入口路径不变|U-1 U-2|无法建立面向四端的 KMP 编译隔离边界，后续扩展仍会耦合 Android SDK|仅单模块分包整理无法通过编译器强制隔离 Android/JVM 依赖|无|
|I-2|USER|将核心领域与网络/规则/存储层（`domain/`、`data/remote/` REST 与 WS、`data/repository/`、`data/rule/` 核心、`data/local/` 核心、`data/media/` 指纹计算）迁入 `:core-anime` `commonMain`：在 `:core-anime` 内以 Ktor 3 替代 Retrofit/OkHttp（`:app` 既有 `Media3`/`Coil`/`CoverFallbackInterceptor`/`AppUpdater` 保持不动），以 `Okio` 及纯 Kotlin 替代 `java.io.File`/哈希/`Base64`/`String.format`，并将 HTML/XPath 评估抽象为跨平台接口（Android/Desktop 保留 `Jsoup`，iOS 提供编译级占位）|U-1 U-2|未完成用户选定的档位 2 跨平台 `commonMain` 迁移，老核心层仍无法跨向 iOS 与桌面端|档位 1 纯 JVM 抽离已被用户舍弃，无法通过 iOS target 编译|无|
|I-3|REQUIRED|清理跨模块反向耦合与平台边界：将纯数据模型 `SniffedMediaStream` 上提至共享层；抽象 Cookie/已验证 UA、键值设置、规则快照存储与轻量平台原语的注入边界；通过受控公开 API 暴露 `:app` 所需的 15+ 原 `internal` 规则与诊断能力而不削弱既有写保护与脱敏不变量；由 `:app` 显式注入 `BuildConfig.API_BASE_URL` 并保留目录请求耗时写入 `LoadTimings`|I-1 I-2 I-4 I-5 R-1|删除后 `:app` 无法编译，验证后 Cookie/UA 复用与设置页目录耗时失效，且会触发 `release.py` 对 DEX 生产 API URL 的发布校验失败|直接放开全部内部符号或硬编码 URL 会破坏规则写保护、模块封装及发版校验|无|
|I-4|EXISTING|保持既有 Android 功能、全部页面 UI/交互、Media3 播放与并发加速、`WebViewStreamSniffer` 核心零改动，以及老用户本地持久化格式（`kirastream_library_v1.json`、`kirastream_catalog_ttl`、`SharedPreferences` 与 `installed-rules.db` SQLite 迁移路径）100% 无损兼容，既有 32 个单测全部等价通过|F-1 F-3 F-4 F-5|违背将导致老用户升级丢失收藏、历史、设置或已装规则，或引入未授权的行为与 UI 退化|无更小替代，纯重构迁移必须以行为与数据等价为底线|无|
|I-5|EXISTING|保持既有 Android CI、自动发版/OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）、`:app:assembleRelease` R8 混淆产物可运行、`release.py` DEX 生产 URL 校验及 `make pre-merge`（含现有 `apps/desktop` Electron）不受破坏|F-1 F-2|违背将导致自动发版失败、Release APK 异常或破坏既有仓级门禁|无更小替代，所有既有构建与发版契约均需原样保持|无|
|I-6|REQUIRED|补齐拆分 `:core-anime` 与引入 Ktor/Okio 所需的两项构建门禁配套：① 更新 `proguard-rules.pro` 保护 Ktor/Okio 及迁移后序列化 DTO，保障 `:app:assembleRelease` R8 混淆产物正常运行；② 在 `.github/workflows/ci.yml` 的 `android-gate` 增量执行 `:core-anime:desktopTest :core-anime:testDebugUnitTest`，承接迁出 `:app` 的核心单测并验证 Desktop JVM 目标|I-1 I-2 I-4 I-5 R-1 R-3|删除后 CI 将静默漏跑迁出 `:app` 的核心单测，且 Release APK 在 R8 混淆下可能发生运行期引擎或序列化崩溃|仅跑 `:app:testDebugUnitTest` 会遗漏共享模块单测回归；不补 R8 规则无法守住 Release 产物可用性|无|

## 现场与判断

当前主干基线为 `abd0389787fac9ee4b45601a057aece631d8710a`（含已上线 Android v1.5.14 与 PR #48 流程升级）。`apps/android` 为单模块 Gradle 工程（78 个生产 `.kt` 文件、32 个单测套件共 109 个 `@Test` 用例，无 Robolectric），业务核心、网络库（Retrofit/OkHttp）、HTML/XPath 评估（Jsoup）和本地存储全部位于 `:app`。详见 [research.md](research.md)（`E-1`~`E-23`、`R-1`~`R-5`）：

- 已证实 `fleeksoft/ksoup` 不支持 `selectXpath`（`R-2`），不可强行平替 `Jsoup`，必须在 `commonMain` 抽象 HTML/XPath 边界、Android/Desktop 保留 `Jsoup`、iOS 提供编译级占位；
- 已在本机替代环境（macOS ARM64、OpenJDK 17、Gradle 9.9.4、无 Xcode）通过隔离探针证实 `Kotlin 2.1.0 + AGP 8.7.3 + Ktor 3.1.0（含 websockets/mock/okhttp/darwin）+ Okio 3.10.2` 与共享 `jvmCommonMain`/`iosMain` 共存并通过四端编译与 Android/Desktop 单测（`R-3`）；
- 已核实 Ktor 3.1.0 `ktor-client-okhttp` 字节码细节：OkHttp 引擎会丢弃 WS HTTP 404 `Response`（抛 `ProtocolException`）且跳过插件 `pingIntervalMillis`，因此须在引擎层显式配置 30s 心跳并对 404 握手错误做跨引擎归一化（`R-4`）；
- 已盘点 18+ 跨模块 `internal` 引用、两处反向耦合（`SniffedMediaStream`、`WebViewCookieJar` Cookie+已验证 UA）、`BuildConfig.API_BASE_URL` 发版 DEX 校验、Ktor 受限头 `Connection: keep-alive`、HTML/API 双路径 20s `request+socket` 超时与 Release R8 混淆保护（`R-1`、`R-4`）；
- iOS 运行时与模拟器测试需完整 Xcode、Android 真机冷启与真 SQLite/SharedPreferences 驱动需真机环境，均在验证计划与后续交付报告中如实区分未测边界（`R-5`）。

## 产品结果

本次为**纯内部架构重构迁移**，对现有 Android 最终用户而言应当做到**“零感知”**：

- 用户从原入口打开 App 后，所有页面布局、视觉样式、交互路径、追番收藏与播放历史、设备设置、已安装规则库与来源标记、目录缓存、规则搜索与网站验证恢复、目录耗时与规则诊断、弹幕与一起看、Media3 播放与并发加速均保持原样；
- 老用户从 v1.5.14 升级安装新构建 APK 后，既有本地数据（`kirastream_library_v1.json`、`kirastream_catalog_ttl`、`SharedPreferences`、`installed-rules.db` SQLite 含只读降级路径）无缝可读可写，不清空、不降级、不要求重新引导；
- 面向后续四端扩展（Android / iOS / macOS / Windows），仓库在 `apps/android` 内拥有独立且通过四端编译检验的 KMP 核心模块 `:core-anime`，后续音乐模块与桌面/iOS 壳可直接建立在同一 KMP 架构之上。

## 改动边界与选择

- **纳入范围**：`I-1`~`I-6` 全部条目——`apps/android` 多模块与 KMP 配置、`:core-anime` `commonMain` 与平台适配器迁移、`:app` 依赖切换与受控门面衔接、32 个单测（109 用例）精确拆分与边界补测、R8/ProGuard 规则补齐、`.github/workflows/ci.yml` 增量执行 `:core-anime` 单测。
- **明确非目标（严格排除）**：
  - 不新增任何音乐功能、音乐模块、音乐占位入口或新 UI；
  - 不修改任何现有页面 UI 样式、导航或用户交互逻辑；
  - 不改动 Android `Media3` 播放与并发加速（`ParallelRangeDataSource`、`HlsParallelPrefetcher`、`KiraMediaCache`）、不改动 `WebViewStreamSniffer` 核心与 `AppUpdater`；
  - 不引入 `libmpv` 或 Robolectric，不创建可运行 iOS App 工程或 `:desktop` 应用壳，不迁移 Compose UI 到 CMP；
  - 不改动 `apps/desktop`（Electron）、`services/api`（Go）、`docs/api/openapi.yaml`、`packages/shared-types` 或 `.github/workflows/release-android.yml` / `.agents/scripts/release.py` 发布流程；
  - 不改变既有 Android 本地数据的磁盘路径、JSON 结构、26 个设置键名或 SQLite 表结构。
- **已舍弃方案**：档位 1（仅抽纯 JVM 模块、保留 Retrofit/OkHttp/Jsoup/File）无法为 iOS 目标建立 `commonMain` 编译边界，已由用户明确舍弃。
- **回退策略**：全量改动集中在独立分支 `chore/kmp-core-migration` 与新增 `:core-anime` 模块，不涉及磁盘数据格式不可逆变更，出现任何异常可直接整 PR 回退至 `abd0389`。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|workflow.kmp-module-boundary|`apps/android` 在保留 `:app` 目录位置、包名与 APK 输出路径不变的前提下配置为 KMP 多模块 Gradle 工程并新增 `:core-anime`（独立 `android.namespace` 与 `JVM_17`），同时声明 `androidTarget`、`jvm("desktop")`、`iosArm64` 与 `iosSimulatorArm64` 四个目标，由 `:app` 依赖 `:core-anime`，且 `:core-anime` 在 macOS 本地可独立通过四端编译检查、在 Android 与 Desktop JVM 上独立运行单测|I-1|
|AC-2|ADDED|resolution.core-anime-commonmain|核心领域与数据层（`domain/`、`data/remote/` 4 个 REST API 与 2 个 WebSocket 客户端、`data/repository/`、`data/rule/` 核心逻辑、`data/local/` 核心逻辑与 `data/media/` 指纹计算）迁入 `:core-anime` 的 `commonMain`，不引用任何 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*`；网络层以 Ktor 3 替代（保留 400/404/5xx/断网错误归一化且重抛 `CancellationException`、HTML/API 双路径 20s `request+socket` 搜索超时、双 WebSocket 引擎层 30s 心跳与跨引擎 404 断重连、有序出站通道与释放、不发受限头 `Connection`），文件/哈希/编码、严格 URL 与格式化以 `Okio` 和纯 Kotlin 替代，HTML/XPath 评估通过 `commonMain` 抽象在 Android/Desktop 保留 `Jsoup`、在 `iosMain` 提供编译级占位；`:app` 中既有的 `Media3`/`Coil`/`CoverFallbackInterceptor`/`AppUpdater` 保持不动|I-2|
|AC-3|ADDED|resolution.platform-adapters|跨模块边界通过显式接口与受控公开 API 解耦：`SniffedMediaStream` 上提至 `:core-anime` `commonMain`；逐跳 Cookie 读写（含 `Set-Cookie` 持久化与防跨域重定向泄漏）及已验证 User-Agent 复用经 `PlatformCookieStore` 由 Android `WebViewCookieJar` 注入；设置、规则快照存储（含失败只读降级）与轻量平台原语经注入边界桥接；`:app` UI 与诊断所需的既有规则、快照与时间线能力通过受控公开 API 暴露且不削弱 `KazumiRuleStore` 原子写保护与 `DiagnosticTimeline` 脱敏/有界不变量；`:app` 显式注入 `BuildConfig.API_BASE_URL`、`KiraStreamApp.reloadContainer()` 释放旧容器资源并保留 `CatalogApi` 目录耗时写入 `LoadTimings`|I-3|
|AC-4|ADDED|resolution.android-parity-and-data|重构迁移后 Android 客户端零新增功能、零 UI 与交互变更，保留 Media3 播放与并发加速及 `WebViewStreamSniffer` 核心不变；既有本地数据路径与格式（`filesDir/kirastream_library_v1.json`、`cacheDir/kirastream_catalog_ttl`、`SharedPreferences` 全部 26 键、`installed-rules.db` SQLite 及旧版规则迁移/只读回退路径）保持 100% 兼容不丢失；原有 32 个单测套件（109 个 `@Test` 用例）对应的全部覆盖点（迁移至 `:core-anime` 与留存 `:app` 的总和）全部通过且无静默删减|I-4|
|AC-5|ADDED|workflow.ci-release-and-r8-gates|保持既有 Android 自动发版与 OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）及 `make pre-merge`（含现有 `apps/desktop` Electron）零退化；`proguard-rules.pro` 补齐 Ktor/`slf4j`/`kotlinx.io`/`kotlin.Metadata` 与全部迁移后 DTO 保护规则，使 `:app:assembleRelease` R8 混淆构建成功、R8 映射核验关键序列化器与 `KiraSniffJsBridge` 留存、且 Release APK 的 `classes*.dex` 仍包含注入的生产 API URL；`.github/workflows/ci.yml` 的 `android-gate`（由 `release-android.yml` `publish.needs` 依赖）在 Ubuntu 宿主机增量运行 `:core-anime:desktopTest :core-anime:testDebugUnitTest` 与既有 `:app` 任务|I-5 I-6|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|`apps/android` 已新增 `:core-anime` KMP 模块并由 `:app` 依赖|在 macOS 本地执行 `:core-anime` Android/Desktop/iOS 四端编译与 Android/Desktop 单测，并检查 `:app` 构建|四端编译任务与 Android/Desktop 单测均成功，`:app` 产出路径保持 `apps/android/app/build/outputs/apk/release/app-release.apk`|
|S-2|AC-1|边界|某开发者在 `:core-anime/src/commonMain` 中误引入 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*`|执行 `commonMain` 多目标编译（含 Desktop / iOS）与静态边界扫描|编译器与静态扫描立即报错阻止合入，确保共享层隔离边界不可被静默穿透|
|S-3|AC-2|正常|Ktor 3 REST 与规则引擎客户端接管 `CatalogApi`/`DanmakuApi`/`SyncApi`/`AiApi`、`WatchPartyClient` HTTP 及 `KazumiRuleEngine`|使用 `ktor-client-mock` 穿透真实 Ktor 实现测试目录/弹幕/同步/AI/一起看房间、HTML XPath 搜索与选集、API 规则、`fetchRawTextWithFallback` 及 Okio 缓存与指纹计算|所有路径/查询/响应解析、`formatRating` 边界、MD5/SHA-256/HMAC、RFC 8089 `file:///` 与 XPath 提取均与基线等价，不携带受限头 `Connection`|
|S-4|AC-2|失败|Ktor 3 客户端遭遇 HTTP 400、404、500、网络 `IOException`、协程取消、HTML/API 搜索慢响应（>10s 但 <20s）或真实 OkHttp 引擎 `WatchPartyClient` 握手返回 HTTP 404 / 503|调用 4 个 Repository、`KazumiRuleEngine`、`WatchPartyClient` 与 `DanmakuSocketClient`|400/404/5xx/断网准确归一化且协程取消不被吞掉；HTML 与 API 双搜索路径均配置 20s `request+socket` 超时；真实 OkHttp WS 收到 404 握手失败立即停止重连、收到 503 正常重连并在 `disconnectRoom`/`shutdown` 后释放|
|S-5|AC-2|边界|`iosMain` 仅提供 `HtmlXpathEngine` 编译级占位|在 `commonMain` 下编译 `iosArm64` 与 `iosSimulatorArm64` 目标并核查 `iosMain` 源码|iOS 目标编译通过且不依赖 `org.jsoup.*`；未就绪的 iOS XPath 入口显式抛出 `UnsupportedOperationException` 而非静默返回伪成功|
|S-6|AC-3|正常|Android 端站点验证页写入新的 Cookie 与已验证 User-Agent，存在 302 跨域名重定向与 `Set-Cookie` 响应，同时目录请求完成|触发 `KazumiRuleEngine` 搜索与设置页读取 `LoadTimings` 并验证 `DiagnosticTimeline`|`KazumiRuleEngine` 经 `HttpSend` 逐跳读写 Cookie（不跨域泄漏）并按优先级复用已验证 UA；`LoadTimings` 记录目录耗时与失败/取消；`DiagnosticTimeline` 仅输出脱敏进程别名与 40 条有界记录|
|S-7|AC-3|失败|规则批量更新、手动导入或只读模式遇到版本降级、来源冲突、`addOnly` 冲突、旧快照 `serial` 冲突或损坏正文|通过受控公开 API 调用 `KazumiRuleStore` 与 `RuleDirectory`|既有原子快照写保护与 `readOnly` 禁写全部生效，拒绝冲突或旧版本覆盖，不损坏已安装规则与历史关联|
|S-8|AC-4|保留|磁盘上已存在由 v1.5.14 写出的 `kirastream_library_v1.json`、`kirastream_catalog_ttl` 缓存（含编码文件名）、26 个设置键值与 `RuleSnapshot` 黄金样本|初始化迁移后的 `LocalLibraryStore`、`CatalogTtlCache`、`DeviceSettingsStore`、`KazumiRuleStore` 并执行连续二次覆盖写入与全量单测|全部既有数据无损读出并可连续写回原格式，Media3/播放与 UI 行为零变更，32 套基线测试（>=109 非重复用例）覆盖点全部通过|
|S-9|AC-5|正常|传入带正式域名 `-PKIRASTREAM_API_URL=https://api.example.com/` 执行 `:app:assembleRelease` 并运行 `make pre-merge`|检查 Release APK 构建、R8 `usage.txt`/`mapping.txt`、`classes*.dex` 与 `make pre-merge`|R8 混淆构建成功且关键 DTO 序列化器与 `KiraSniffJsBridge` 留存，`classes*.dex` 包含 `https://api.example.com/`，`make pre-merge` 全绿|
|S-10|AC-5|保留|在 Ubuntu Linux CI（`android-gate`）环境下执行 `.github/workflows/ci.yml` 配置的 Gradle 任务集合|核查 `ci.yml` 任务配置并在本地预演相同命令序列|`:core-anime:desktopTest`、`:core-anime:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:assembleRelease` 全部执行且不在 Linux 强跑 iOS 编译任务|

## 自审反例

1. **反例 1（假迁移：把核心塞进 `:core-anime` 的 `androidMain` 却声称完成四端 `commonMain`）**：
   - 若把代码放进 `androidMain` 而 `commonMain` 几乎为空，`:app:assembleDebug` 仍能通过。
   - **排除方式**：强制验证 `commonMain` 源码静态零禁入依赖，且 `:core-anime:desktopTest`（纯 JVM 非 Android 环境）与 `:core-anime:compileKotlinIosArm64` / `:core-anime:compileKotlinIosSimulatorArm64` 均实际编译/运行核心逻辑（`V-1.a`、`V-2.a`）。
2. **反例 2（Ktor 3 `ktor-client-okhttp` 丢弃 WS 404 Response & 跳过心跳，且 `MockEngine` 测不出来）**：
   - 仅靠 `MockEngine` 测试 `WatchPartyClient` 会漏掉 OkHttp 引擎真实握手 404 抛 `ProtocolException` 的线上死循环重连，也会漏掉 OkHttp 忽略 `WebSockets { pingIntervalMillis }` 导致无心跳断连。
   - **排除方式**：在 `jvmCommonTest` 起本地回环 `ServerSocket` 用真实 `HttpClient(OkHttp)` 实测 404 断重连与 503 重连，并断言 OkHttp 引擎 `pingIntervalMillis == 30_000`（`V-4.b`）。
3. **反例 3（R8 裁剪私有 `@Serializable` DTO 序列化器，或 DEX 里有 URL 但 `DeviceSettingsStore` 实际没用它）**：
   - 仅看 `:app:assembleRelease` 退出码 0 无法发现 R8 裁剪 `WatchPartyInboundDto$$serializer`/`LibraryEnvelope$$serializer`；仅扫 DEX 字节串无法发现 `DeviceSettingsStore` 回退硬编码本地地址。
   - **排除方式**：`V-9.a` 直接校验 R8 `usage.txt`/`mapping.txt` 确认关键 DTO 序列化器与 `KiraSniffJsBridge` 留存并扫描 `classes*.dex`；`V-8.a` 通过 `DeviceSettingsStoreTest` 验证 `defaultApiBaseUrl` 注入与 `resetApiBaseUrl()` 真实生效（同时在 `report.md` 如实标注未做真机 Release 冷启冒烟）。
4. **反例 4（拆分单测时静默删掉冲突用例，或 `ci.yml` 漏跑迁出单测）**：
   - `ResolutionTest` 含 `KiraSniffJsBridge` 用例、`LocalLibraryAndUpdaterTest` 含 4 个混合测试，若粗暴删除或忘记加进 `ci.yml`，单测仍显示绿灯却丢失回归保护。
   - **排除方式**：按方法级精确拆分并补 `WebViewCookieJarTest`，以基线 JUnit XML 109 个 `@Test` 为底线强制核对非重复用例总数 `>= 109` 且 `ci.yml` 显式运行 `:core-anime:desktopTest :core-anime:testDebugUnitTest`（`V-8.b`、`V-10.a`）。
