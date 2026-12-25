# 方向 C：KiraStream iOS 原生客户端壳与 KMP XCFramework 导出架构调研

Kind: architecture
Risk: high
Branch: feat/ios-client-shell
Base: 21b78dc3946e8d4e405777a009589570274d5f92

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|作为 KiraStream 方向 C（iOS 原生客户端壳）负责人，围绕当前最新 main 已交付的 M1（`:core-common` 微内核、4-Tab 导航、番剧详情与离线存储）、M2（`:core-music` 四端 KMP 音乐核心、洛雪 QuickJS 沙盒、悬浮/全屏播放器、三类歌单与对称离线存储）及洛雪社区源兼容/自托管推荐仓库/测活闭环，设计并推进 iOS 原生客户端壳|当前会话 2026-12-24 用户方向 C 需求原话|
|U-2|目标|梳理并覆盖：SwiftUI 薄壳 + KMP XCFramework 导出架构、`AVPlayer`/`AVAssetResourceLoaderDelegate` + 画中画（PiP）、`AVAudioSession`/锁屏与控制中心后台播歌、`MusicCryptoPort` iOS 原生加密实现、4-Tab（番剧/音乐/收藏/我的）与对称离线存储，以及本机无 Xcode 时的 macOS CI 构建验证边界|当前会话 2026-12-24 用户方向 C 调研与方案重点要求|
|U-3|限制|严格遵守 `AGENTS.md`、`ARCHITECTURE.md`、`kirastream-spec-flow`、`kirastream-kmp-architecture` 与 `kirastream-research`；`:core-common` 保持业务无关微内核，垂直业务插件（`:core-anime`、`:core-music`）彼此零依赖；按 Full Spec 流程先完成深度调研与独立调研复核，再经独立范围审阅、完整草案与独立方案评审后向用户交稿，未获用户批准前严禁写生产代码|当前会话 2026-12-24 用户约束及仓库 `AGENTS.md`、`ARCHITECTURE.md`|
|U-4|限制|保持既有 Android/Go/Desktop/Web 能力、持久化数据契约、53 个既有测试文件（201 `@Test`）、`check_kmp_boundaries.sh` 边界门禁与 `make pre-merge` 零退化；主仓严禁内嵌第三方 `.js` 或硬编码第三方侵权源站|仓库 `AGENTS.md`、`specs/capabilities/README.md`、`specs/capabilities/resolution/spec.md#L120-L122`|
|U-5|确认|确认纳入可选提议：番剧详情升级为四 Tab（概览/选集/关联/角色）并经平台壳打通关联 OP/ED/OST 直连试听（`:core-anime` 与 `:core-music` 零依赖）|当前会话 2026-12-25 用户批复：「4、升级」「6、我们功能和安卓同步，记得注意项目的架构要求」|
|U-6|确认|确认纳入可选提议：全屏音乐播放页按当前封面提取主色驱动动态主题（显式走音乐域图片缓存与低内存下采样抽色）|当前会话 2026-12-25 用户批复：「5、纳入」「6、我们功能和安卓同步，记得注意项目的架构要求」|
|U-7|限制|确认按两阶段独立验收推进（本变更收窄为 Stage 1：KMP iOS 底座、原生加密与 QuickJS CInterop、XCFramework、`macos-15` CI、4-Tab 浏览含四 Tab 番剧详情与关联原声、完整音乐后台播歌/锁屏/悬浮与全屏动态主题/三类歌单/音乐离线与对称存储；番剧视频播控/PiP/回环 HLS 代理/番剧离线及网页嗅探留待 Stage 2 另立 Spec），最低支持版本定为 iOS 17.0+|当前会话 2026-12-25 用户批复：「1、A」「2、A」「6、我们功能和安卓同步，记得注意项目的架构要求」|
|F-1|现状|`apps/android` 当前包含 `:app`、`:core-common`、`:core-anime`、`:core-music`，三个 KMP 模块均声明 `iosArm64()` 与 `iosSimulatorArm64()` 目标且不含任何 `binaries.framework` 或聚合 XCFramework 模块；三模块 `commonMain` 公开顶层类型无跨模块重名冲突；`check_kmp_boundaries.sh#L34-L42` 扫描全部 `apps/android/core-*` 并禁止非 `:core-common` 的 `core-*` 模块依赖其他 `:core-*` 模块|`apps/android/settings.gradle.kts#L1-L24`、`apps/android/core-common/build.gradle.kts#L1-L109`、`apps/android/core-anime/build.gradle.kts#L1-L102`、`apps/android/core-music/build.gradle.kts#L1-L100`、`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L1-L78`、`evidence/toolchain-and-klib-probe.txt`|
|F-2|现状|`apps/ios` 目前仅含占位 `apps/ios/README.md`，无 Xcode 工程、Swift Package 或 Swift 源码；`.github/workflows/ci.yml` 仅配置 `ubuntu-latest` 作业（使用 `Gradle 8.10.2`，`publish` 依赖 `[release-plan, pre-merge-gate, android-gate]`），尚无 `macos` runner 验证 iOS 构建或测试|`apps/ios/README.md#L1-L11`、`.github/workflows/ci.yml#L1-L106`|
|F-3|现状|KMP `iosMain` 存在 4 处功能缺口或隐患：(1)`MusicCryptoPort.ios.kt` 5 个加解密/压缩方法全抛 `UnsupportedOperationException`；(2)`MusicOfflineFilePort.ios.kt` 抛 `UnsupportedOperationException`；(3)`PlatformHtml.ios.kt` 的 `HtmlXpathEngine.parse` 抛 `UnsupportedOperationException`；(4)`PlatformHttp.ios.kt` 的 `HttpClient(Darwin)` 未禁用 `NSURLSession` 默认 `HTTPCookieStorage`（违背 `MusicHttpGuard.createCookieFreeClient()` 无 Cookie 红线）与 `NSURLCache.sharedURLCache`、忽略 `wsPingIntervalMs` 参数且未识别 Darwin `NSURLErrorTimedOut`|`apps/android/core-music/src/iosMain/kotlin/io/github/red060324/kirastream/music/port/MusicCryptoPort.ios.kt#L1-L36`、`apps/android/core-music/src/iosMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineFilePort.ios.kt#L1-L4`、`apps/android/core-anime/src/iosMain/kotlin/io/github/red060324/kirastream/core/PlatformHtml.ios.kt#L1-L11`、`apps/android/core-common/src/iosMain/kotlin/io/github/red060324/kirastream/core/PlatformHttp.ios.kt#L1-L34`|
|F-4|现状|`quickjs-kt:1.0.0-alpha13` 已随 `iosArm64` 与 `iosSimulatorArm64` 的 `quickjs-cinterop-quickjs.klib` 内嵌预编译静态库（`libquickjs_ios_aarch64.a` 2.39MB、`libquickjs_ios_simulator_aarch64.a` 2.39MB，纯 CInterop 零 JNI）；`QuickJsSandboxAdapter.kt#L63-L125` 含针对 Android/JVM JNI 的 `jniReanchorRuntime` 兜底（在另一实例关闭时创建一个指向已关闭 dispatcher 的 64KB 锚点实例）|`apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L63-L125`、`evidence/quickjs-cinterop-inspect.txt`|
|F-5|现状|音乐播放核心编排 `MusicPlaybackController.kt`（679 行）及其依赖接口 `MusicPlayerBackend`（`KiraMusicService.kt#L38-L53`）目前滞留在 Android 壳层 `apps/android/app`，控制器含 1 处 `java.util.concurrent.atomic.AtomicLong`、1 个 `onServiceAttached(KiraMusicService)` 及 4 个在 UI 线程与 `Dispatchers.IO`（`KiraStreamApp.kt#L177,L316-L325`）间无锁读写的 `var *Job: Job?` 字段；同时 Android 壳层 4-Tab 导航、`LibraryContextPolicy` 与对称存储目录布局已由 `KiraNavGraph` 与 `DomainStoragePaths` 定型|`apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1-L679`、`apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L38-L53`、`apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L177-L185`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L150-L315`、`apps/android/app/src/main/java/io/github/red060324/kirastream/data/storage/DomainStoragePaths.kt#L1-L36`|
|F-6|现状|本机开发机为 macOS 26.6.2 (arm64)，已装 JDK 17.0.21.1、Homebrew `Gradle 9.9.4`（与 CI `8.10.2` 存在版本差）、Swift 6.3.3 / SPM 6.3.3 及 CommandLineTools（`MacOSX.sdk` 含 `Foundation`/`Network`/`Security`/`WebKit`/`SwiftUI`/`sqlite3.h`/`zlib.h`/`libxml2`/`CommonCrypto`，但**不含 `UIKit` 与 `AVAudioSession`**，且无 `KiraStreamKit.xcframework`）；本机**未安装完整 Xcode**（无 `xcodebuild`/`simctl`/`iphonesimulator`/`iphoneos` SDK/`xcodegen`/`pod`）；Konan 2.1.0 预置的 `ios_arm64` 平台 klib 包含 `CommonCrypto`/`Security`/`zlib`（导出 `inflateInit_`/`deflateInit_`/`ZLIB_VERSION`，不含 C 宏 `inflateInit`/`deflateInit`），但**不含 `libxml2` 或 `sqlite3`**|`evidence/toolchain-and-klib-probe.txt`|

## 用户现场与影响

当前仓库主干（`21b78dc3`，M1 + M2 + 洛雪社区源兼容/自托管仓库/测活闭环）已具备完备的跨端业务内核（`:core-common`、`:core-anime`、`:core-music`），且三个模块均已声明 `iosArm64` 与 `iosSimulatorArm64` 目标。然而 `apps/ios` 仍停留在空占位阶段，且 KMP `iosMain` 仍保留多个 `UnsupportedOperationException` 占位及 Darwin HTTP Cookie/缓存隔离缺口，导致无法产出可供 SwiftUI 消费的 XCFramework，也缺乏 iOS 原生壳与 macOS CI 构建验证链路。

受影响对象：
- **KMP 共享层（`apps/android/`）**：
  - 补齐 `:core-common` `PlatformHttp.ios.kt`（Cookie 与 `NSURLCache` 隔离、超时与 404 归一化）、`:core-music` `MusicCryptoPort.ios.kt`（原生 `CommonCrypto`/`Security`/`zlib` 实现，含空数组防卫、SPKI/PKCS#1 兼容与 `inflateInit_`/`deflateInit_`）与 `MusicOfflineFilePort.ios.kt`（`Okio`/POSIX 原子落盘与 `NSURLIsExcludedFromBackupKey=true`）、`:core-anime` `PlatformHtml.ios.kt`（可注册 `HtmlParserBackend` 窄 Port，避免引入需要 iOS SDK 的自定义 CInterop）；
  - 将 `MusicPlaybackController` + `MusicPlaybackUiState` + `MusicPlayerBackend` 并发安全地（`PlatformLock` 统一保护 `resolveGeneration` 与 4 个 `Job?`）上提至 `:core-music` `commonMain`，Android `:app` 保留包名/类型兼容薄包装与 `onServiceAttached` 扩展，53 套既有测试零退化；
  - 新增**单一聚合导出模块 `:shared-ios`**（目录 `apps/android/shared-ios`，显式避开 `core-*` 前缀以避免触发 `check_kmp_boundaries.sh` 兄弟域禁令），以静态框架（`isStatic = true`）统一 `export(:core-common, :core-anime, :core-music)` 产出单一 `KiraStreamKit.xcframework`（`iosArm64` + `iosSimulatorArm64`）并提供主队列派发 `FlowWatcher` 与 `IosAppFacade`。
- **iOS 原生薄壳三层解耦（`apps/ios/`）**：
  1. **`KiraIOSCore`（纯 Swift SPM 包，不导入 `KiraStreamKit`/`UIKit`/`AVAudioSession`）**：承载系统 `SQLite3` 存储引擎与事务（对称 Room `v2` 4 表 + `PRAGMA foreign_keys=ON` + `WAL` + 幂等 `system:favorites`）、`libxml2` HTML/XPath/Challenge 解析器、本地回环 HTTP 206/HLS 代理与渐进式 Range/缓存策略内核、对称分域存储路径/配额/保护层逻辑及纯 Swift 状态模型——**无 Xcode 本机可 100% 运行 `swift test`**；
  2. **`KiraIOSBridge`（iOS App Target 内部桥接层，同时导入 `KiraIOSCore` + `KiraStreamKit` + `AVAudioSession`/`UIKit`）**：将 `KiraIOSCore` 实现接入 KMP 端口（`OfflineDownloadStore`/`MusicPlaylistStore`/`LxScriptStore`/`HtmlParserBackend`/`MusicPlayerBackend`/`PlatformCookieStore`[含 `WKHTTPCookieStore` 无死锁内存镜像]），装配 `AVAudioSession`/`MPNowPlayingInfoCenter`/`MPRemoteCommandCenter`、`AVAssetResourceLoaderDelegate`（渐进式流）与受控本地回环 HLS 代理——**由 macOS CI `xcodebuild` 强校验**；
  3. **`KiraStreamIOS`（SwiftUI iOS App Target）**：4-Tab 导航壳（番剧/音乐/收藏/我的）+ 上下文记忆、毛玻璃悬浮 `MiniPlayer` + 全屏音乐播放页、番剧浏览/详情（含关联 OP/ED/OST 直连试听）与 `AVPlayer` + 画中画（PiP）、三类歌单与双域对称离线管理、存储设置与音源配置/仓库/测活。
- **CI 验证门禁（`.github/workflows/ci.yml`）**：
  - 新增 `ios-gate` 作业（运行于 `macos-15` + Xcode + `Gradle 8.10.2`，配 Gradle/Konan/SPM 缓存；与现有 Android `publish` 作业解耦以免误阻 Android 发版）：执行 `assembleKiraStreamKitXCFramework`、`:core-common`/`:core-anime`/`:core-music` `iosSimulatorArm64Test`（真实运行原生 `CommonCrypto`/`Security`/`zlib`/`QuickJs` CInterop 单测）、`KiraIOSCore` `swift test` 与 `xcodebuild` Simulator Debug 编译及 XCTest（`CODE_SIGNING_ALLOWED=NO`）。
- **明确不改动与范围外项（严格恪守原话授权边界）**：
  - Go 云端服务 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 零修改（媒体流严格客户端本地直连）；
  - Android 既有 Room `v2` 表结构、25 设置键、6 `music_*` 键、`kirastream_library_v1.json`、`installed-rules.db` 与 53 套测试（201 `@Test`）零破坏；
  - **明确排除在首期外（未获原话授权）**：Metal Anime4K 超分、120Hz ProMotion 弹幕画布与弹幕收发、一起看（Watch Party）与跨设备接力、WebDAV/局域网协议、App Store 证书签名与 TestFlight/Fastlane 发布自动化、iPadOS 专属分屏/CarPlay/Widgets/Live Activities/iCloud 同步。

环境边界区分：
- **本地开发机替代环境**：macOS 26.6.2 (arm64)，Homebrew `Gradle 9.9.4`、Swift 6.3.3、仅 CommandLineTools（`MacOSX.sdk`，无 Xcode / 无 iOS SDK / 无 Simulator），实证可运行 KMP 6 项 `compileKotlinIos*`、Android/Desktop JVM 单测、`check_kmp_boundaries.sh`、`make pre-merge` 及纯 Swift `KiraIOSCore` `swift test`；**不能**本地链接 `XCFramework`、验证 `KiraIOSBridge` 与 `KiraStreamKit` 跨语言签名、运行 `iosSimulatorArm64Test` 或 `xcodebuild`。
- **macOS CI 原始构建环境**：GitHub Actions `macos-15`（含 Xcode 与 iOS Simulator Runtime、对齐 `Gradle 8.10.2`），负责 `XCFramework` 链接、`iosSimulatorArm64Test` 原生实测、`KiraIOSBridge`/`KiraStreamIOS` `xcodebuild` 编译与模拟器 XCTest。
- **真机未测边界**：锁屏/AirPods/CarPlay 硬件媒体键并发、真机来电与蜂窝/Wi-Fi 切换音频焦点、画中画（PiP）跨 App 悬浮、后台 Jetsam 内存回收及非标准站点视频编码兼容，需真机验证，不得在无真机实测下宣称真机验收通过。

## 当前实现和替代解释

为避免在无 Xcode 开发机上盲目引入破坏本地编译的方案、或踩中 Apple AVFoundation / Konan / Kotlin/Native 并发暗坑，本轮调研围绕 6 个关键技术维度执行了源码审计、二进制符号核查与可证伪本地实验：

### 1. KMP XCFramework 导出架构、静态链接与边界守卫（实证）
- **必须单一聚合导出模块（Umbrella Framework）**：当前 `:core-common`、`:core-anime`、`:core-music` 各自声明了 `iosArm64()` / `iosSimulatorArm64()` 但无 `binaries.framework`（`E-1`）。若分别导出 3 个独立 framework，每个都会内嵌独立 Kotlin Runtime 并导致跨模块 Obj-C 类型身份冲突（如 `DomainId`/`AudioTrack` 成为互不兼容的类）。实测扫描三模块 `commonMain` 全部公开顶层类型，确认**零跨模块 Obj-C 类名冲突**（`E-9`），可直接聚合导出。
- **命名规避 `check_kmp_boundaries.sh` 与静态框架选型**：`check_kmp_boundaries.sh#L34-L42`（`E-2`）扫描所有 `apps/android/core-*` 并禁止非 `:core-common` 的 `core-*` 模块依赖其他 `:core-*`。故聚合模块命名为 **`:shared-ios`**（目录 `apps/android/shared-ios`，语义属平台导出壳而非领域插件），零改脚本即可通过守卫；框架配置 `isStatic = true`（静态框架可将 `quickjs-kt` 2.39MB 静态库一并链接进单一二进制，免去动态库 dyld 冷启开销与 Embed & Sign 复杂度）。
- **Swift 并发与 `FlowWatcher` 主队列派发**：Kotlin `2.1.0` 原生将 `suspend fun` 映射为 Swift `async throws`。对 `StateFlow<T>`/`Flow<T>`，在 `:shared-ios` 提供约 50 行 **`FlowWatcher<T>`（显式切回 `Dispatchers.Main` 主队列派发回调 + 返回 `Closeable` 句柄，Swift 侧封装为 `AsyncStream`）**，避免因 `CatalogRepositoryImpl`/`KazumiRuleEngine` 在 `Dispatchers.IO` 发射值导致 SwiftUI `@Observable` 后台线程修改警告，且零 SKIE 编译器插件版本耦合。
- **无 Xcode 本地编译与链接边界（实验 A vs 实验 B 实证）**：
  - 实验 A（`E-9`）：本机无 Xcode 下执行 3 模块 6 项 `compileKotlinIos{Arm64,SimulatorArm64}` 全部 `BUILD SUCCESSFUL`（47s），证实 `.klib` 编译仅依赖 Konan 2.1.0 预置平台 klib；
  - 实验 B（`E-9`）：执行 `:core-common:linkDebugTestIosSimulatorArm64` 在 17s 以 `KonanExternalToolFailure: /usr/bin/xcrun exit code 72` 失败，证实**任何 Mach-O 链接（`XCFramework`、`iosSimulatorArm64Test`、`xcodebuild`）均硬依赖完整 Xcode / iOS SDK**。

### 2. `MusicCryptoPort.ios.kt`、`MusicOfflineFilePort.ios.kt`、`PlatformHttp.ios.kt` 与 `QuickJs` CInterop
- **`MusicCryptoPort.ios.kt`（`E-4`、`E-5`、`E-9`）**：利用 Konan 2.1.0 预置的 `platform.CommonCrypto`、`platform.Security` 与 `platform.zlib` 补齐 5 个方法（零外部依赖，本机无 Xcode 可编译 klib），同时规避 4 处 Kotlin/Native 实证暗坑：
  1. **空数组 `usePinned` 防卫**：Kotlin/Native 对 `ByteArray(0)` 调用 `pinned.addressOf(0)` 会抛 `IndexOutOfBoundsException`，5 个方法均须先分支处理空输入（例如空 MD5 输出 `d41d8cd98f00b204e9800998ecf8427e`，空明文 AES PKCS#7 仍传入 `dataIn = null, dataInLength = 0u` 产出 16 字节填充块）；
  2. `md5Hex` 与 `aesEncrypt`：`CC_MD5` 输出 32 位小写 hex；`CCCrypt(kCCEncrypt, kCCAlgorithmAES, ...)` 校验合法 AES 密钥长度（16/24/32 字节），包含 `"ecb"` 用 `kCCOptionPKCS7Padding or kCCOptionECBMode`，否则 CBC 模式并将 `iv` 零填充/截断至 16 字节，与 `MusicCryptoPort.jvm.kt` 字节等价；
  3. `rsaEncrypt(data, publicKeyPem)`：`MusicCryptoPort.jvm.kt#L46-L56` 使用 `X509EncodedKeySpec`（SPKI PEM `BEGIN PUBLIC KEY`）+ `RSA/ECB/PKCS1Padding`。iOS `SecKeyCreateWithData` 需兼容 SPKI 与 PKCS#1（`BEGIN RSA PUBLIC KEY`），故内置轻量 ASN.1 DER 剥离器识别 RSA OID (`1.2.840.113549.1.1.1`) 剥出内层 `BIT STRING` 中的 PKCS#1 `RSAPublicKey`，再调 `SecKeyCreateWithData` + `SecKeyCreateEncryptedData(..., kSecKeyAlgorithmRSAEncryptionPKCS1, ...)`，并在 `finally` 显式 `CFRelease` 释放 `SecKeyRef`/`CFDictionaryRef`/`CFDataRef`；
  4. `zlibInflate` / `zlibDeflate`：源码核查 `zlib.h#L1806-L1838` 与 Konan 2.1.0 klib 证实 `inflateInit`/`deflateInit` 是 C 宏（klib 中**不存在**），必须调用实际导出符号 **`inflateInit_(strm, ZLIB_VERSION, sizeOf<z_stream>().toInt())`** 与 **`deflateInit_(strm, Z_DEFAULT_COMPRESSION, ZLIB_VERSION, sizeOf<z_stream>().toInt())`**，配合 `finally` 中 `inflateEnd`/`deflateEnd` 防 C 堆泄漏与解压膨胀硬上限防 zip bomb OOM。
- **`MusicOfflineFilePort.ios.kt`（`E-4`）**：基于 `:core-common` 已暴露的 `okio.FileSystem.SYSTEM` + POSIX `rename(2)` 实现全部 11 方法（路径穿越防卫、`.part` 追加/截断、原子重命名），并在 `ensureTracksDir()` 时对离线目录设 `NSURLIsExcludedFromBackupKey = true`（遵守 Apple iCloud 存储准则）。
- **`PlatformHttp.ios.kt` 安全与协议修复（`E-3`）**：
  - 在 `HttpClient(Darwin)` 的 `engine { configureSession { ... } }` 中同时显式禁用默认 Cookie 存储与隐式磁盘缓存：`setHTTPShouldSetCookies(false)`、`setHTTPCookieAcceptPolicy(NSHTTPCookieAcceptPolicyNever)`、`setHTTPCookieStorage(null)`、**`setURLCache(null)`**——彻底守住 `MusicHttpGuard.createCookieFreeClient()` 无 Cookie 红线并避免 `Library/Caches` 出现不受 `DomainStoragePort` 统计/清理的僵尸缓存；
  - 核查 `ktor-client-darwin-3.1.0.klib` 确认 Darwin 原生支持 `WebSocketCapability` 与 `sendPingWithPongReceiveHandler`（即 `WebSockets { pingIntervalMillis = ... }` 生效），同时在 `isNetworkTimeoutException` 补充识别 Darwin `NSURLErrorTimedOut (-1001)`。
- **`QuickJs` CInterop 与线程安全（`E-6`、`E-10`）**：
  - `quickjs-kt:1.0.0-alpha13` 已为 `iosArm64` 与 `iosSimulatorArm64` 预编内嵌 2.39MB 静态库（纯 CInterop 零 JNI）；
  - 通过 `internal expect val needsJniReanchorWorkaround: Boolean`（JVM `true`、iOS `false`）将 `QuickJsRuntimeFactory` 的 JNI `_clear_java_vm_cache()` 重锚点兜底限定在 JVM 端，避免在 iOS Native 上创建绑定到已关闭 `newSingleThreadContext` 的多余锚点实例；真实运行期行为由 macOS CI `:core-music:iosSimulatorArm64Test` 强校验。

### 3. `PlatformHtml.ios.kt` 与 `WKHTTPCookieStore` 异步/同步无死锁桥接
- **Kazumi HTML/XPath 覆盖面（`E-4`、`E-11`）**：审计证实 `:core-anime` 中仅 `KazumiHtmlExtractor.kt`（`selectXpath`/`isolate`/`text`/`attr`）与 `Challenge.kt#L15-L34`（`selectXpath`、`selectCss("button, input, iframe")`、`hasAncestorMatching("[hidden], [type=hidden], template")`、`id()`、`attr(...)`、`text()`、`page.text()`）调用 `HtmlXpathEngine`。
- **窄 Port 注入方案（避开自定义 CInterop）**：因 Konan 2.1.0 不自带 `libxml2` klib（`E-9`），在 `:core-anime` 直接加 `libxml2` `cinterop` 会强依赖 Xcode iOS SDK 导致本机无 Xcode 无法编译 klib；改为在 `PlatformHtml.ios.kt` 暴露可注册的 `HtmlParserBackend`（未注册时保持抛 `UnsupportedOperationException`），由 `KiraIOSCore` 基于系统 `<libxml2/libxml/HTMLparser.h>` + `<libxml2/libxml/xpath.h>` 实现（`MacOSX.sdk` 与 `iPhoneOS.sdk` 均内置，本机 `swift test` 可直接实测全部 XPath 与 Challenge 样本），再由 `KiraIOSBridge` 启动注入。
- **`PlatformCookieStore`（同步）↔ `WKHTTPCookieStore`（异步）无死锁镜像**：`KazumiRuleEngine` 在 `Dispatchers.IO` 同步调用 `PlatformCookieStore.loadCookieHeader(url)`，而 iOS `WKWebView` 的 `WKHTTPCookieStore.getAllCookies` 仅提供主线程异步回调——若在 `Dispatchers.IO` 用信号量同步等主线程会引发主线程死锁。必须在 `KiraIOSBridge` 实现**锁保护的内存 Cookie 镜像缓存 + `WKHTTPCookieStoreObserver` 异步双向同步**（验证页关闭或 Cookie 变更时在主线程异步刷新镜像，`PlatformCookieStore` 同步读镜像零阻塞），并在 `KiraIOSCore` 单测覆盖镜像域名/路径/过期匹配逻辑。

### 4. `AVPlayer` 媒体分层代理（渐进式 vs HLS）、画中画（PiP）与不支持容器边界
- **修正 AVFoundation 能力边界（关键技术分流）**：
  - Apple AVFoundation 的 `AVAssetResourceLoaderDelegate` 自定义 Scheme 仅支持**渐进式单文件流（MP4/MP3/M4A/FLAC）**以及 HLS 的清单（`.m3u8`）与密钥（`#EXT-X-KEY`）；**AVFoundation 原生 HLS 引擎不支持通过 `AVAssetResourceLoaderDelegate` 自定义 Scheme 拦截任意 `.ts`/`.m4s` 媒体分片**（解析到自定义 Scheme 分片 URI 会绕过 delegate 或直接报错），且自定义 Scheme / 本地回环地址均**不支持外部接收端拉流式视频 AirPlay**（如实披露，不作虚假承诺）。
  - 同时 `KazumiHtmlExtractor.kt#L27` 允许捕获 `.flv`/`.mkv`，部分音乐源可能输出 `.ogg`/`.ape`，而 `AVPlayer` 原生**仅支持 MP4/MOV/HLS(TS/fMP4)/MP3/AAC/M4A/ALAC/FLAC/WAV**，不支持 `.flv`/`.mkv`/`.ogg`/`.ape`。
- **分流播放架构（按媒体类型选择正确机制）**：
  1. **渐进式单文件（音乐 MP3/M4A/FLAC、番剧 MP4）**：
     - **在线播放**：使用 `AVAssetResourceLoaderDelegate`（自定义 Scheme `kirastream-http://`/`kirastream-https://`，无本地端口、天然适配音乐锁屏后台播歌与系统挂起恢复），填写精准 UTI（含 FLAC 的 `org.xiph.flac`）、注入每曲/每集 `Referer`/`User-Agent`/`Cookie`、读写分域 `STREAM_CACHE`（支持 `206` 分段与上游不支持 Range 返回 `200 OK` 或缺 `Content-Length` 时的顺序流降级），并在 `resourceLoader(_:didCancel:)` 立即 `cancel()` 对应 `URLSessionDataTask` 防止句柄/内存泄漏；
     - **离线播放**：已完成 `.mp3`/`.flac`/`.mp4` 直接使用原生 `file://` `AVURLAsset`（物理绕过 `AVAssetResourceLoaderDelegate` 与在线 `STREAM_CACHE`）。
  2. **HLS 流（`.m3u8`：在线带自定义 Header、`M3u8LocalRewriter` 本地重写清单，以及离线番剧本地 `.m3u8` + 本地分片）**：
     - 采用 `KiraIOSCore` 实现的**受控本地回环 HTTP 206 代理（`NWListener` 绑定 `127.0.0.1:0` 随机高端口 + 会话级随机路径 token 防本机其他进程访问 + 连接断开立即取消上游 `URLSessionDataTask` + 前后台恢复监听自动重启监听端口）**：
       - 在线 HLS：代理重写 `.m3u8` 中的相对/绝对分片与密钥 URI 指向 `http://127.0.0.1:<port>/<token>/seg?...`，统一携带 `Referer`/`User-Agent`/`Cookie` 并受控读写番剧 `STREAM_CACHE`；
       - 离线 HLS：以**纯只读模式**直接映射 `<Application Support>/offline/anime/<id>/` 下的本地 `.m3u8` 与本地分片文件（零上游网络请求、物理绕过在线 `STREAM_CACHE`）。
     - （注：纯标准无自定义 Header 的 HTTPS HLS 未来也可评估 `AVAssetDownloadURLSession`，但因 Kazumi 规则普遍需要 `Referer`/`Cookie` 及本地重写清单，受控回环代理是唯一能统一覆盖在线与离线 HLS 的方案。）
  3. **画中画（PiP）与不支持容器降级**：
     - 番剧播放器使用标准 `AVPlayerLayer` + `AVPictureInPictureController`（`AVAudioSession.setCategory(.playback, mode: .moviePlayback)`、`UIBackgroundModes = ["audio"]`、`canStartPictureInPictureAutomaticallyFromInline = true`），退出时显式停止 PiP、移除 KVO/TimeObserver、关闭代理会话并释放 `MediaFocusCoordinator("anime_player")`；
     - 检测到 `.flv`/`.mkv`/`.ogg`/`.ape` 等 `AVPlayer` 不支持容器或收到 `AVError.fileFormatNotRecognized` / `AVError.decodeFailed` 时，明确向用户提示「iOS 原生播放器不支持该封装格式，请切换其他线路/源或音质」，绝不无限转圈或静默崩溃。

### 5. `AVAudioSession`、锁屏与控制中心后台播歌及 `MusicPlaybackController` 并发安全上提
- **后台播歌与系统媒体控制**：
  - `Info.plist` 声明 `UIBackgroundModes = ["audio"]`；音乐起播前激活 `AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)` + `setActive(true)`；
  - 监听 `AVAudioSession.interruptionNotification`（来电/Siri/闹钟打断立即暂停；仅当打断前处于播放、系统标记 `.shouldResume` **且** `MediaFocusCoordinator.isExclusiveForegroundActive == false` 时恢复）与 `routeChangeNotification`（耳机/蓝牙断开 `.oldDeviceUnavailable` 立即暂停）；
  - 接入 `MPRemoteCommandCenter`（播放/暂停/切歌/进度拖动；看番独占焦点期间拒绝远程复播）与 `MPNowPlayingInfoCenter`（实时同步曲名、歌手、专辑、`MPMediaItemArtwork` 封面、时长、进度与速率）。
- **`MusicPlaybackController` 并发安全上提（`E-7` 全文审计）**：
  - 审计 `MusicPlaybackController.kt#L1-L679`、`KiraMusicService.kt#L38-L53` 与 `KiraStreamApp.kt#L177,L316-L325` 发现：`MusicPlayerBackend` 定义在 `:app` 的 `KiraMusicService.kt`；`MusicPlaybackController` 虽几乎全为跨端编排，但传入的 `scope` 运行在多线程 `Dispatchers.IO`，而 `resolveJob`/`lyricsJob`/`sleepTimerJob`/`progressJob` 4 个可变字段均**无锁读写**，在 Kotlin/Native 多线程（Swift 主线程 + Kotlin `Dispatchers.IO`）下存在真实数据竞争。
  - 上提方案：将 `MusicPlayerBackend`、`MusicPlaybackUiState` 与 `MusicPlaybackController` 同步迁入 `:core-music` `commonMain`，使用 `:core-common` 的 `PlatformLock` 统一保护 `resolveGeneration` 与全部 4 个 `Job?` 句柄的读写与替换取消；Android `:app` 保留兼容包/类型别名与 `onServiceAttached(KiraMusicService)` 扩展，确保 7 处既有调用点与 `MusicServiceAndControllerTest` 零修改或最小兼容零退化，并新增并发切歌/取消单测。

### 6. 4-Tab 导航、三层测试解耦、SQLite 持久化与对称离线存储
- **4-Tab 导航与跨端体验对称（`E-8`）**：
  - 严格对齐 `navigation.tab-shell` 既定结构：底部 4-Tab（番剧 / 音乐 / 收藏 / 我的），「收藏」遵守上下文记忆（从番剧进落「追番」、从音乐进落「歌单」、存储页「管理离线」透传 `DomainId` 精准落对应域），悬浮毛玻璃 `MiniPlayer` 直接复用 `:core-music` `MiniPlayerVisibilityPolicy`（SwiftUI `.ultraThinMaterial`，播放中下滑隐藏留底部无文字拉回条，暂停态仅在精确白名单路由显示 `▶` + `X`，进看番自动暂停且退番不自动续播），全屏音乐播放页（无底栏、封面动态配色、封面↔双语歌词、音质胶囊、显式人工换源与定时关闭、`♥`/`＋`/`⬇`）以及番剧详情四 Tab（含关联 OP/ED/OST 壳层直连试听）。
- **iOS 沙盒对称存储目录映射（4 层 Bucket）**：
  - `USER_LIBRARY`（受保护，绝不被清缓存触碰）：
    - `NSUserDefaults`（`KeyValueStore`：25 应用/番剧设置键 + 6 `music_*` 键 + 流缓存配额键）；
    - `<Application Support>/kirastream_library_v1.json`（直接复用 `:core-anime` `LocalLibraryStore`）；
    - `<Application Support>/installed-rules.json`（iOS 端对 `RuleSnapshotStorage` 接口的新建原子 JSON 实现，与 Android `installed-rules.db` 各自独立持久化但共享同一 `RuleSnapshot` 领域语义）；
    - `<Application Support>/kira_local.sqlite`（`KiraIOSCore` 基于系统 `libsqlite3` 实现，表结构与 Android Room `v2` 4 表 `offline_downloads`/`music_playlists`/`music_playlist_tracks`/`music_lx_scripts` 对称，开 `PRAGMA foreign_keys=ON`、`WAL` 模式、显式事务与幂等 `"system:favorites"` 种子）；
  - `OFFLINE_MEDIA`（受保护，绝不被清缓存触碰，且均设 **`NSURLIsExcludedFromBackupKey = true`**）：
    - `<Application Support>/offline/anime/`（渐进 MP4 文件或 HLS 本地重写 `.m3u8` + 本地分片）；
    - `<Application Support>/offline/music/tracks/`（直接复用 `:core-music` `MusicOfflineManager` + `MusicOfflineFilePort.ios.kt`）；
  - `STREAM_CACHE`（可清理，LRU 有界配额 128MB–1GB）：`<Caches>/stream/anime/`、`<Caches>/stream/music/`；
  - `META_COVER_CACHE`（可清理，分域物理隔离 + 共享单一内存缓存上限防止双域 OOM）：`<Caches>/meta_cover/anime/{catalog_ttl,covers}/`、`<Caches>/meta_cover/music/{covers,lyrics}/`。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/settings.gradle.kts#L1-L24|Base|核对现有 Gradle 模块与三模块 `build.gradle.kts` iOS 目标声明|仅含 `:app`、`:core-common`、`:core-anime`、`:core-music`；三模块均声明 `iosArm64()` 与 `iosSimulatorArm64()`，无 `binaries.framework` 或聚合 XCFramework 模块|
|E-2|源码|.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L1-L78|Base|核查 KMP 模块边界静态守卫脚本|L34-L42 扫描 `apps/android/core-*` 并禁止非 `:core-common` 的 `core-*` 模块依赖其他 `:core-*` 模块；聚合导出模块须避开 `core-*` 命名|
|E-3|源码|apps/android/core-common/src/iosMain/kotlin/io/github/red060324/kirastream/core/PlatformHttp.ios.kt#L1-L34|Base|核查 Ktor Darwin 引擎配置、Cookie/URLCache 策略、WS 心跳与超时处理|`HttpClient(Darwin)` 未禁用 `HTTPCookieStorage` 与 `NSURLCache`、忽略 `wsPingIntervalMs`、`isNetworkTimeoutException` 未覆盖 Darwin `NSURLErrorTimedOut`|
|E-4|源码|apps/android/core-music/src/iosMain/kotlin/io/github/red060324/kirastream/music/port/MusicCryptoPort.ios.kt#L1-L36|Base|核查 KMP `iosMain` 全部 `UnsupportedOperationException` 占位（含 `MusicOfflineFilePort.ios.kt#L1-L4` 与 `PlatformHtml.ios.kt#L1-L11`）|三处均抛 `UnsupportedOperationException`：`MusicCryptoPort` 5 方法、`MusicOfflineFilePort` 工厂与 `HtmlXpathEngine.parse`|
|E-5|源码|apps/android/core-music/src/jvmCommonMain/kotlin/io/github/red060324/kirastream/music/port/MusicCryptoPort.jvm.kt#L1-L119|Base|对照 JVM 参考实现确定加密/压缩行为规范|MD5 小写 32 hex、AES ECB/CBC + PKCS5/7 16 字节 IV、RSA `X509EncodedKeySpec` + `RSA/ECB/PKCS1Padding`、RFC 1950 zlib `Inflater`/`Deflater`|
|E-6|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L63-L125|Base|审计 `QuickJsRuntimeFactory` 生命周期与 JNI 兜底代码|存在针对 JNI `_clear_java_vm_cache()` 的 `jniReanchorRuntime` 创建逻辑，关闭时若仍有活实例会额外创建绑定至旧 dispatcher 的 64KB 锚点|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1-L679|Base|全量审计 `MusicPlaybackController`、`KiraMusicService.kt#L38-L53` 与 `KiraStreamApp.kt#L177-L185`|`MusicPlayerBackend` 位于 `KiraMusicService.kt`；控制器仅 1 处 `AtomicLong` 与 1 处 `onServiceAttached`，但 4 个 `Job?` 字段在 UI 与 `Dispatchers.IO` 间无锁并发读写，上提须用 `PlatformLock` 加固|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L150-L315|Base|核查 4-Tab 导航、上下文记忆、MiniPlayer 与 `DomainStoragePaths.kt#L1-L36` 存储布局|4-Tab 为番剧/音乐/收藏/我的；收藏按 `lastMediaDomain` 记忆分段；存储四层目录按 `offline/{id}`、`stream/{id}`、`meta_cover/{id}` 对称隔离|
|E-9|实验|evidence/toolchain-and-klib-probe.txt|本地替代环境：macOS 26.6.2 arm64、JDK 17.0.21.1、Gradle 9.9.4（CI 为 8.10.2）、Swift 6.3.3、无 Xcode|执行工具链探测、Konan 平台 klib 与 `zlib.h` 符号核查、跨模块类名冲突扫描、6 项 `compileKotlinIos*`（实验 A）与 `:core-common:linkDebugTestIosSimulatorArm64`（实验 B）|实验 A 47s 全绿；实验 B 以 `xcrun exit 72` 失败；Konan 含 `CommonCrypto`/`Security`/`zlib`（导出 `inflateInit_`/`deflateInit_`，无 C 宏）不含 `libxml2`/`sqlite3`；`MacOSX.sdk` 不含 `UIKit`/`AVAudioSession`；三模块无跨模块 Obj-C 类名冲突|
|E-10|实验|evidence/quickjs-cinterop-inspect.txt|本地替代环境：Gradle 缓存 `quickjs-kt:1.0.0-alpha13` 归档解析|检查 `quickjs-kt-iosarm64` 与 `quickjs-kt-iossimulatorarm64` 的 `quickjs-cinterop-quickjs.klib` 内容与 `manifest`|内置 `libquickjs_ios_aarch64.a`（2.39MB）与 `libquickjs_ios_simulator_aarch64.a`（2.39MB）静态库，纯 CInterop（`package=quickjs`）零 JNI|
|E-11|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/Challenge.kt#L1-L39|Base|核查 `:core-anime` 中 `Challenge.kt` 与 `KazumiHtmlExtractor.kt#L27-L160` 全部 `HtmlNode` 调用面与媒体扩展名|调用 `selectXpath`/`isolate`/`text`/`attr`/`id()`/`selectCss`/`hasAncestorMatching`，可由系统 `libxml2` 完整覆盖；`KazumiHtmlExtractor.kt#L27` 放行 `.m3u8`/`.mp4`/`.flv`/`.mkv`（`.flv`/`.mkv` 非 `AVPlayer` 原生容器）|
|E-12|源码|.github/workflows/ci.yml#L1-L106|Base|核查现有 CI 工作流、Gradle 版本与 `publish` 依赖关系|CI 全为 `ubuntu-latest` + `Gradle 8.10.2`，`publish` 依赖 `[release-plan, pre-merge-gate, android-gate]`，无 `macos` runner；`apps/ios/README.md#L1-L11` 仅为空占位|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|无 Xcode 本机（CommandLineTools + `Gradle 9.9.4` + Swift 6.3.3）可编译全部 6 项 KMP `ios*` `.klib`（47s），并可在 `MacOSX.sdk` 运行不依赖 `KiraStreamKit`/`UIKit`/`AVAudioSession` 的纯 Swift `KiraIOSCore` `swift test`；但任何 Mach-O 链接（`XCFramework`、`iosSimulatorArm64Test`、`KiraIOSBridge` 跨语言签名校验与 `xcodebuild`）均硬依赖 Xcode / iOS SDK，必须由 `macos-15` CI `ios-gate`（对齐 `Gradle 8.10.2`、配缓存且与 Android `publish` 解耦）闭环验证|E-1 E-9 E-12|在 CI 配置 `macos-15` `ios-gate` 实测 `XCFramework`、`iosSimulatorArm64Test` 与 `xcodebuild`；本地严禁引入调用 iOS SDK 的自定义 `cinterop`，并严格保持 `KiraIOSCore` 与 `KiraIOSBridge` 三层分离|是|
|R-2|已验证|新建单一聚合静态导出模块 `:shared-ios`（`apps/android/shared-ios`，避开 `core-*` 前缀满足 `check_kmp_boundaries.sh`，`isStatic = true`）统一 `export(:core-common, :core-anime, :core-music)` 产出 `KiraStreamKit.xcframework`（三模块无跨模块 Obj-C 顶层类名冲突），并提供主队列派发 `FlowWatcher` 与 `IosAppFacade`|E-1 E-2 E-9|实施阶段由 `check_kmp_boundaries.sh` 验证零误报，在 `macos-15` CI 实测 `assembleKiraStreamKitXCFramework` 产出与 Swift 链接|是|
|R-3|已验证|KMP `iosMain` 4 处必补与修复项已全部定型：(1)`MusicCryptoPort.ios.kt` 用 Konan `CommonCrypto`/`Security`（含 SPKI->PKCS#1 ASN.1 剥离与 `CFRelease`）/`zlib`（调用实际符号 `inflateInit_`/`deflateInit_`/`ZLIB_VERSION`，含空数组防卫、AES 密钥校验与解压上限）；(2)`MusicOfflineFilePort.ios.kt` 用 `Okio`/POSIX 原子写 + `NSURLIsExcludedFromBackupKey=true`；(3)`PlatformHttp.ios.kt` 禁 `HTTPCookieStorage` 与 `NSURLCache` 并补 `NSURLErrorTimedOut` 归一化；(4)`PlatformHtml.ios.kt` 暴露窄 Port 由 `KiraIOSCore` 系统 `libxml2` 注入，配合 `KiraIOSBridge` 无死锁 `WKHTTPCookieStore` 内存镜像桥接 `PlatformCookieStore`|E-3 E-4 E-5 E-9 E-11|实施阶段在 `macos-15` CI `iosSimulatorArm64Test` 运行加解密/zlib 空数组与跨端向量、无 Cookie/无 URLCache 单测，在本机 `swift test` 运行 `libxml2` 与 Cookie 镜像单测|是|
|R-4|已验证|`quickjs-kt:1.0.0-alpha13` 已内置 `iosArm64`/`iosSimulatorArm64` 2.39MB 静态库（纯 CInterop 零 JNI），可共享同一 `QuickJsSandboxAdapter`；同时需通过 `needsJniReanchorWorkaround` 将 JNI 锚点逻辑限定于 JVM，避免在 iOS Native 上产生绑定已关闭 dispatcher 的多余实例|E-6 E-10|在 `macos-15` CI `:core-music:iosSimulatorArm64Test` 实跑合成社区洛雪脚本初始化、解析、原生加解密与独立测活槽用例|是|
|R-5|高可信推断|将 `MusicPlayerBackend` + `MusicPlaybackController` 并发安全（`PlatformLock` 保护 `resolveGeneration` 与 4 个 `Job?`）上提至 `:core-music` `commonMain` 保留 Android 兼容薄包装；媒体代理按流类型正确分流（渐进式单文件 MP3/M4A/FLAC/MP4 在线走 `AVAssetResourceLoaderDelegate`、离线直读 `file://`；带 Header/本地重写/离线分片的 HLS 走受控 `127.0.0.1` 回环代理，明示不兼容 `.flv`/`.mkv`/`.ogg`/`.ape` 与外部拉流式视频 AirPlay 限制），配合 `AVPlayerLayer`+PiP、`AVAudioSession`+锁屏控播与 `KiraIOSCore` 系统 `SQLite3` 存储，可最小化跨端漂移并对齐 4-Tab 与对称离线存储|E-7 E-8 E-9 E-11|实施阶段以 `KiraIOSCore` `swift test` 覆盖 SQLite 事务/只读歌单/存储配额/受控回环 HLS 代理/Range 策略单测，以 Android 既有 53 套测试与新增并发单测验证上提零回归，并在 `macos-15` CI 校验 `KiraIOSBridge`/`KiraStreamIOS` 编译与模拟器测试|是|
|R-6|未知|因本机无 Xcode 且无 iOS 真机：(1)`quickjs-kt:1.0.0-alpha13` 与 `SecKeyCreateWithData` 在 `iosSimulatorArm64` 真实运行期的内存峰值/线程与无签名行为；(2)GitHub Actions `macos-15` runner 上 `Gradle 8.10.2` + `XCFramework` + Xcode 编译耗时与缓存命中率；(3)真机 `AVPictureInPictureController` 跨 App 悬浮、锁屏/AirPods/CarPlay 媒体键并发、来电/蜂窝切换、后台 Jetsam 内存回收及真实站点非标准视频编码兼容，均为当前未实测边界|无|第(1)(2)项纳入 macOS CI `ios-gate` 实测闭环（若 CI 暴露 `quickjs-kt` 不可解缺陷再按备选切换 `JavaScriptCore`）；第(3)项缩小承诺范围并在交付报告中诚实标注真机未测边界|否|

## 选择与限制

- **推荐架构路径（KMP 单一静态 XCFramework + iOS 三层解耦 + 分流媒体代理 + 建议两阶段交付）**：
  1. **KMP 共享层补齐与 `:shared-ios` 静态导出（`apps/android/`）**：
     - 补齐 `PlatformHttp.ios.kt`（禁 `HTTPCookieStorage` + 禁 `NSURLCache` + Darwin 超时归一化）、`MusicCryptoPort.ios.kt`（`CommonCrypto` + `Security` 兼容 SPKI/PKCS#1 + `zlib` `inflateInit_`/`deflateInit_` + 空数组防卫）、`MusicOfflineFilePort.ios.kt`（原子落盘 + `NSURLIsExcludedFromBackupKey=true`）、`PlatformHtml.ios.kt`（可注册 `HtmlParserBackend`）与 `QuickJsRuntimeFactory` JVM/iOS 区分；
     - 将 `MusicPlayerBackend` + `MusicPlaybackController` 经 `PlatformLock` 并发加固后上提至 `:core-music` `commonMain`（Android `:app` 保持兼容与 53 套测试零退化）；
     - 新增 `:shared-ios`（`isStatic = true`）导出 `KiraStreamKit.xcframework`（`iosArm64` + `iosSimulatorArm64`）及主队列 `FlowWatcher` / `IosAppFacade`。
  2. **iOS 壳三层解耦（`apps/ios/`）**：
     - `KiraIOSCore`（纯 Swift SPM，无 `KiraStreamKit`/`UIKit`/`AVAudioSession`，本机无 Xcode 可 `swift test`）：SQLite3 4 表存储、`libxml2` 解析、受控 `127.0.0.1` HLS 回环代理与渐进式 Range/Cache 内核、对称存储路径/配额逻辑；
     - `KiraIOSBridge`（iOS Target 桥接层，macOS CI `xcodebuild` 校验）：实现 KMP Ports、`WKHTTPCookieStore` 无死锁内存镜像、`AVAssetResourceLoaderDelegate`（渐进式流）、`AVAudioSession` + `MPRemoteCommandCenter` + `MPNowPlayingInfoCenter`；
     - `KiraStreamIOS`（SwiftUI iOS 17+ App Target）：4-Tab 导航壳 + 番剧/音乐/收藏/我的核心交互、`AVPlayerLayer` + PiP、`WKWebView` 嗅探与验证页。
  3. **分流媒体代理与透明边界**：渐进式流（MP3/M4A/FLAC/MP4）在线走 `AVAssetResourceLoaderDelegate`、离线直读 `file://`；HLS（自定义 Header / 本地重写清单 / 离线本地分片）走受控 `127.0.0.1` 回环代理；对 `.flv`/`.mkv`/`.ogg`/`.ape` 等 `AVPlayer` 不支持格式与外部拉流式视频 AirPlay 给出清晰降级与边界说明。
  4. **双轨验证（本地 + `macos-15` CI）**：本机跑边界脚本 + 6 项 KMP `compileKotlinIos*` + Android/Desktop JVM 单测 + `KiraIOSCore` `swift test` + `make pre-merge`；`macos-15` CI `ios-gate`（`Gradle 8.10.2`、配缓存、与 Android `publish` 解耦）跑 `XCFramework` 链接 + `iosSimulatorArm64Test` + `xcodebuild` Simulator 构建与 XCTest。
- **拒绝的替代方案**：
  - 拒绝用 `AVAssetResourceLoaderDelegate` 自定义 Scheme 强行拦截 HLS `.ts`/`.m4s` 分片或本地离线 HLS（违反 Apple AVFoundation 约束，实机必败）；
  - 拒绝把需要 `KiraStreamKit`/`AVAudioSession`/`UIKit` 的桥接代码混入 `KiraIOSCore`（破坏无 Xcode 本机 `swift test` 可测性）；
  - 拒绝将聚合模块命名为 `:core-ios` 或拆出 3 个独立 framework（分别触发 `check_kmp_boundaries.sh` 禁令与多 Runtime 类冲突）；
  - 拒绝在 `:core-anime` 新增依赖 iOS SDK 的 `libxml2` 自定义 `cinterop`（破坏本机无 Xcode klib 编译）；
  - 拒绝用 `JavaScriptCore` 重写洛雪沙盒（仅在 `macos-15` CI 实测 `quickjs-kt` 暴露不可解缺陷时作为退路）。
- **需用户确认的关键决策点（供 Full Spec 审批时拍板）**：
  1. **交付拆期（推荐两阶段）**：推荐拆为 **Stage 1（KMP iOS 底座 + `MusicCryptoPort`/`MusicOfflineFilePort`/`PlatformHttp` + `MusicPlaybackController` 并发安全上提 + `:shared-ios` XCFramework + `macos-15` CI `ios-gate` + `KiraIOSCore` + 4-Tab 壳与完整音乐/后台播歌/三类歌单/音乐离线/对称存储 + 番剧浏览与详情）** 与 **Stage 2（番剧 `WKWebView` 嗅探与挑战验证 + `WKHTTPCookieStore` 镜像 + 受控本地回环 HLS 代理 + `AVPlayer` PiP + 番剧离线）**，每阶段均可独立验收回退；或选择单期全量交付。
  2. **iOS 最低支持版本**：推荐 **iOS 17.0+**（原生 `@Observable`、`NavigationStack`、`.ultraThinMaterial` 与 Swift 6 并发最佳）。
  3. **Xcode 工程管理方式**：推荐 **`XcodeGen` (`project.yml`) + 本地 SPM (`KiraIOSCore`)**（零 `.pbxproj` 冲突，CI `xcodegen generate` 自动生成工程，并按需决定是否在仓库提交预生成 `.xcodeproj`）。
