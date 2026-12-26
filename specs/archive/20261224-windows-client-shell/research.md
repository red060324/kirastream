# Windows 客户端壳架构调研与技术路线选型

Kind: architecture
Risk: high
Branch: feat/windows-client-shell
Base: 21b78dc3946e8d4e405777a009589570274d5f92

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|作为 KiraStream 方向 C（Windows 客户端壳）负责人，完成 Windows 客户端壳深度技术调研与架构选型评估，重点对比 KMP Compose Desktop 直接复用 `:core-common`/`:core-anime`/`:core-music` 与现有 Electron `apps/desktop` 复用共享层的可行性与代价|当前会话 2026-12-24 用户任务指令|
|U-2|目标|明确与并行 macOS 工作树 `client-macos` 的跨桌面端共享边界，以及 Windows 端核心能力架构方案：视频/音频播放内核与本地 HTTP 206 代理、Windows 媒体键/托盘、离线存储与安装包打包验证方案|当前会话 2026-12-24 用户任务指令|
|U-3|目标|调研复核通过后整理关键决策点与 Full Spec 草稿向用户交稿，形成可独立验收、可验证与可回退的 Windows 客户端壳首期交付方案|当前会话 2026-12-24 用户任务指令|
|U-4|限制|严格遵守 `AGENTS.md`、`ARCHITECTURE.md`、`kirastream-spec-flow`、`kirastream-kmp-architecture` 与 `kirastream-research`；`:core-common` 保持业务无关微内核，`:core-anime` 与 `:core-music` 彼此零依赖；遵守仓库 MIT 许可证合规；不破坏既有 Android 打包/R8/CI 与 `make pre-merge` 门禁；未获用户批准前严禁写生产代码|当前会话 2026-12-24 用户任务指令及仓库规范 `AGENTS.md`、`ARCHITECTURE.md`、`LICENSE`、`.agents/skills/kirastream-kmp-architecture/SKILL.md`|
|U-5|确认|用户明确批复 7 项决策并确认首期纳入提议 `I-9`（Windows 原生 Edge WebView2 社区站网页嗅探）：“1、用推荐（KMP Compose Desktop，保留 apps/desktop/ 不动）；2、要做的（首期纳入 Edge WebView2 嗅探）；3、随包（固定 SHA-256 随包分发 LGPL libmpv-2.dll）；4、浅一些（窗口聚焦快捷键 + 托盘播控，WinRT SMTC 留二期）；5、默认是最小化至系统盘；6、最小闭环慢慢来吧（OP/ED/OST 试听与全屏双语歌词留二期）；7、1按推荐来 2推荐来（首期 SW 软渲染无 Anime4K、番剧离线先单文件直链，在线播 .m3u8 正常、音乐离线全功能）”|当前会话 2026-12-25 用户两次明确回复原话|
|F-1|现状|主干 `21b78dc` 已交付 M1（`:core-common` 微内核、4-Tab 导航、番剧详情与离线存储）、M2（`:core-music` 四端 KMP 音乐核心、洛雪 QuickJS 沙盒、悬浮/全屏播放器、三类歌单与对称离线存储）及洛雪社区源兼容/自托管推荐仓库/测活闭环；三核心模块合计 12,754 行 `commonMain`+`jvmCommonMain` 代码均已声明 `jvm("desktop")` 目标且本地 `desktopTest` 109/109 全绿（注：`specs/capabilities/README.md` 索引头仍注 `5bc5abdf`，但 `specs/capabilities/{navigation,playback,resolution,workflow}/spec.md` 已包含 M1/M2/v1.7.0 归档能力）|`apps/android/core-common/build.gradle.kts#L1-L109`、`apps/android/core-anime/build.gradle.kts#L1-L102`、`apps/android/core-music/build.gradle.kts#L1-L100`、`apps/android/gradle/libs.versions.toml#L1-L88`|
|F-2|现状|仓库现有 `apps/desktop/` 为 Phase 1 种子工程（Electron `34.2.0` + React `19.0.0` + Vite `6.1.0` + Zustand `5.0.3`），全部 TS/TSX 源码合计 606 行（含 `src/env.d.ts` 8 行）：`electron/main.ts` 仅 2 个 IPC 处理器，`VideoPlayer.tsx` 仅为裸 HTML5 `<video>` 占位；尚无 HTTP 206 代理、无弹幕引擎、无 WebGL2 Anime4K、无 Kazumi 规则、无音乐域、无离线存储与 Windows 打包脚本；当前由根 `npm run typecheck`/`test` 及 `make pre-merge` 覆盖（4 个 Vitest 用例）|`apps/desktop/package.json#L1-L33`、`apps/desktop/electron/main.ts#L1-L65`、`apps/desktop/electron/preload.ts#L1-L10`、`apps/desktop/src/App.tsx#L1-L306`、`apps/desktop/src/components/VideoPlayer.tsx#L1-L55`、`apps/desktop/src/env.d.ts#L1-L8`|
|F-3|现状|云端契约 `docs/api/openapi.yaml` 与 `packages/shared-types` 已完整覆盖番剧日历/详情/关联/角色/搜索/弹幕分桶/高能曲线/进度同步/16MB 文件指纹/AI 推荐与 WebSocket 房间接口；所有媒体直连流、Kazumi 规则、五平台音乐目录与洛雪音源均遵循客户端本地直连原则，不经 Go 服务端中转；但源码核实 `KazumiRule.useWebview` 默认为 `true`，且 `:core-anime` 中不存在纯 HTTP HTML 播放器直链后备提取器|`docs/api/openapi.yaml#L1-L586`、`packages/shared-types/src/index.ts#L1-L230`、`apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/KazumiRule.kt#L15-L120`、`apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L440-L465`|
|F-4|现状|仓库根目录为 MIT `LICENSE`；既有 KMP 工具链为 Kotlin `2.1.0`、AGP `8.7.3`、JDK 17、Ktor `3.1.0`、Coroutines `1.10.1`、Coil `3.0.4`、MaterialKolor `2.0.1`、`quickjs-kt:1.0.0-alpha13`；`check_kmp_boundaries.sh` 当前仅扫描 `apps/android/core-*`，`.github/workflows/ci.yml` 锁定 Gradle `8.10.2` 且仅覆盖 `pre-merge-gate` 与 `android-gate`；并行工作树 `client-macos` 位于同基线 `21b78dc` 尚未提交桌面代码|`LICENSE#L1-L21`、`apps/android/settings.gradle.kts#L1-L24`、`.github/workflows/ci.yml#L1-L106`、`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L1-L78`|

## 用户现场与影响

KiraStream 在 Android 端（M1/M2 及 v1.7.0 洛雪生态闭环）已沉淀完整的业务无关微内核与番剧/音乐双业务域 KMP 核心。现在开启多端并行演进（方向 A iOS、方向 B macOS、方向 C Windows），需要为 Windows 桌面端做出一次**长期可维护、代码零分裂、播放解码可靠、合规清晰、且与并行 `client-macos` 协同最小化冲突**的架构选型与首期 Full Spec 设计。

用户已于 2026-12-25 明确批复全部 7 项架构与产品决策（`U-5`），其中包括**首期纳入 Windows 原生 Edge WebView2 嗅探桥接**以补齐 `KazumiRule.useWebview = true` 社区站看番主链路；为此本调研补充了 Windows Edge WebView2 进程外原生嗅探助手的专项技术可行性核查。

受影响对象：
- **桌面端新模块与构建体系**：新增桌面共享壳模块（可与并行 `client-macos` 协同复用的 `:desktop-shared`）与 Windows 入口/薄平台适配层（`:desktop-windows`，含极简原生 C++ Edge WebView2 嗅探助手 `kira-webview2-sniffer.exe`），扩展边界检查守卫桌面共享层，并新增独立 GitHub Actions `windows-latest` 验证与安装包构建门禁；
- **既有仓库资产保护**：
  - `apps/android/{core-common,core-anime,core-music}` 保持业务无关与彼此零依赖，Android `:app` 包名、APK 输出路径、R8/DEX 门禁、`androidx-compose-bom:2025.01.01` 依赖解析与既有测试零退化；
  - `apps/desktop/` 既有 Electron 种子工程保持原位可构建，确保 `make pre-merge`（`npm run typecheck && npm run test`）零退化；
  - `services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 本期零改动（完全复用既有云端 REST/WS 契约与客户端直连媒体原则）。

环境区分与限制：
- **本地替代环境**：macOS Apple Silicon，OpenJDK `17.0.21.1`，Node `v26.0.0`，**Gradle `9.9.4`**（而 CI `.github/workflows/ci.yml#L77` 锁定 **Gradle `8.10.2`** 且仓库未检入 `gradlew`）。本地可运行 Go/TS `make pre-merge`、KMP `desktopTest`（109 用例）、字节码审计与跨平台 JVM 单元测试，但**无本地 Windows 宿主机**，也无法用 Gradle 9.9.4 替代 Gradle 8.10.2 对新插件共存的实证。
- **目标生产/验证环境**：Windows 10/11 x64（及 Windows 11 ARM64 经 Prism 运行 x64）与 GitHub Actions `windows-latest`（`windows-2025`/`windows-2022`，预装 Temurin JDK 17、Gradle `8.10.2`、WiX Toolset v3.14、Visual Studio/MSVC `cl.exe`、CMake 与 NuGet）。所有依赖真实 Windows GUI/D3D11/Edge WebView2 运行时/托盘/SmartScreen 及 Gradle 8.10.2 插件共存的行为在本阶段明确标注为“本地未测、须经 Windows/Ubuntu CI 及真机实测”。

## 当前实现和替代解释

为避免仅凭直觉在“Compose Desktop vs Electron”或“libmpv 软渲染 vs 硬解 vs vlcj vs HTML5”或“进程内 COM vs 进程外 WebView2 助手”间站队，我们对仓库源码、测试基线、`quickjs-kt` 字节码、Maven `.module` 元数据及外部一手资料进行了逐项核实与反证分析：

### 1. 技术路线三方案对比（KMP Compose Desktop vs 纯 Electron 重写 vs Electron + JVM Sidecar）

| 维度 | 路线 A：KMP Compose Multiplatform Desktop（推荐且已确认） | 路线 B：延续 `apps/desktop` Electron 34 + 纯 TS 重写 | 路线 C：Electron UI + 内嵌 KMP JVM Sidecar |
| :--- | :--- | :--- | :--- |
| **共享核心复用度** | **100% 源码直链**（直接依赖 `:core-common` 833 行 + `:core-anime` 5,439 行 + `:core-music` 6,482 行 = **12,754 行**，109 `desktopTest` 已全绿） | **0% 代码复用**（现有 `apps/desktop` 仅 606 行 Phase 1 种子；需用 TS 重写 Kazumi XPath、挑战恢复、五平台音乐目录、LX 沙盒、离线续传、WS 弹幕/一起看） | **间接触达**：经本地 HTTP/IPC 序列化桥接复用 `:core-*`，但 UI 状态流与错误模型须双份维护 |
| **架构符合度** | 100% 符合 `ARCHITECTURE.md` 与 `kirastream-kmp-architecture`（四原生端代码级复用、Web 契约级复用） | 背离四原生端代码复用原则，造成 Android/iOS 与桌面端长期双份逻辑漂移 | 架构复杂度最高，引入双进程守护、端口鉴权与孤儿进程清理风险 |
| **与 `client-macos` 协同** | **极高**：Windows 与 macOS 同属 Compose Desktop JVM 目标，可通过公共 `:desktop-shared` 共享 ~85% UI/ViewModel/存储/HTTP 206 代理/libmpv 编排；仅 ~15% 薄 OS 适配按平台分离 | 若 macOS 选 Compose Desktop 或原生 SwiftUI，则与 Windows Electron 完全割裂、无法复用 UI 或核心 | 同上，且每个平台都要打包 Chromium + JRE 双运行时 |
| **视频/音频解码与超分** | 经 JNA 绑定 LGPL `libmpv-2.dll`（~25–35 MB，内置 FFmpeg + `libass`）：原生通吃 H.264/HEVC/AV1/MKV/MP4/HLS/FLAC/ASS 字幕。首期采用路径 A1（`MPV_RENDER_API_TYPE_SW` + `hwdec=auto-copy`）换取零 Z-Order 穿透、**不含 `glsl-shaders`/Anime4K**；预留路径 A2（OpenGL 离屏纹理/`wid`）演进接口 | Chromium 默认含 H.264/AAC，支持 WebGL2 `Anime4K`；但 **Windows 无 HEVC 软解**（强依赖微软商店 HEVC 扩展与 GPU 硬解），MKV/AC3/外挂 ASS 字幕支持弱，HLS 需额外 `hls.js` | 继承 Electron Chromium 播放限制，或仍需额外嵌入 mpv/ffmpeg |
| **Kazumi 网页嗅探 (`useWebview`)** | 源码实证 `KazumiRule.useWebview` 默认 `true` 且 `:core-anime` 无纯 HTTP 播放器提取器（`E-16`、`E-17`）。通过约 200 KB 的**进程外原生 Edge WebView2 嗅探助手**（静态链接 `WebView2LoaderStatic.lib`，复用 Win10/11 预装 Evergreen Runtime，零捆绑 200 MB JCEF）即可安全补齐社区站看番主链路 | 内置 Chromium `BrowserWindow` + `webRequest`，天然支持复杂 JS 站点嗅探 | 保留 Electron 内置 Chromium 嗅探优势 |
| **安装包与内存成本** | `jpackage` 裁剪 JRE (~45 MB) + Compose Skiko (~15 MB) + LGPL `libmpv-2.dll` (~30 MB) + WebView2 助手 (<0.5 MB) ≈ **90–110 MB** 安装包 | Electron Chromium (~95 MB) + Node 生态 ≈ **100–130 MB**；多进程常驻 200–400 MB 内存 | **最重**：Chromium (~95 MB) + JRE (~45 MB) + 媒体内核 ≈ **160–200 MB**，双运行时内存叠加 |

### 2. 工具链与字节码实证（排除 4 个隐蔽构建/运行期雷区）
通过本地 `javap -c -v`、`jar tvf` 及 Maven Central / Google Maven `.module` 实测（`E-9`、`E-10`）：
1. **`quickjs-kt:1.0.0-alpha13` Windows 原生支持实证**：
   - `quickjs-jvm.jar` 已内嵌 `jni/windows_x64/libquickjs.dll`（828,928 字节），`Platform_jvmKt.loadNativeLibrary` 在 Windows `amd64`/`x86_64` 下精确加载 `/jni/windows_x64/libquickjs.dll`；
   - **关键限制**：该 JAR **不含 `windows_aarch64` DLL**，且字节码对非 `x64` Windows 显式抛 `IllegalStateException("Unsupported OS and arch")`。因此 Windows 发行包**必须绑定 Windows x64 JRE**（Win11 ARM64 自动经 Prism 兼容运行）；此外 `Files.createTempFile("quickjs", null)` + `deleteOnExit()` 在 Windows DLL 映射锁定下可能遗留 `%TEMP%\quickjs*.tmp` 文件，启动期可按需仅清理超 24 小时且未加锁的残留文件。
2. **与仓库 Kotlin `2.1.0` 精确对齐的 Desktop JVM 依赖栈（零 Kotlin 升级风险）**：
   - **兼容（已核验 `.module`/`.pom`）**：`org.jetbrains.compose:1.7.3`（`kotlin-stdlib:1.9.24`）、`coil-compose-jvm:3.0.4`（`2.0.21`）、`material-kolor-jvm:2.0.1`（`2.1.0`）、`kotlinx-coroutines-swing:1.10.1`（`2.1.0`）、`org.xerial:sqlite-jdbc:3.49.1.0`（纯 Java + 全平台原生 SQLite DLL）、`net.java.dev.jna:jna-platform:5.19.1`（纯 Java）、JDK 17 内置 NIO `ServerSocketChannel`/`Selector` 与 `java.awt.SystemTray`。
   - **严禁误选（已核验不兼容或缺失）**：`org.jetbrains.compose:1.8.0`（需 `kotlin-stdlib:2.1.10`）、`androidx.sqlite:sqlite-bundled:2.5.0`（需 `kotlin-stdlib:2.1.10`）、`org.openani.mediamp:mediamp-mpv:0.6.0`（需 `kotlin-stdlib:2.3.10`）、`io.github.selemba1000:JMTC`（Maven Central 查无此坐标）。

### 3. 跨桌面端共享边界与 Gradle 拓扑（与并行 `client-macos` 协同）
`git worktree list` 核实并行工作树 `client-macos`（`feat/macos-client-shell`）当前位于同一基线 `21b78dc` 且尚未提交代码（`E-9`）。
- **推荐拓扑**：在 `apps/android/settings.gradle.kts` 中纳入同级桌面模块 `:desktop-shared` 与 `:desktop-windows`（与 `client-macos` 的 `:desktop-macos` 并列），支持 `-Pkirastream.desktopOnly=true` 与惰性注册 OS 打包任务；`org.jetbrains.compose:1.7.3`（搭配既有 `org.jetbrains.kotlin.plugin.compose:2.1.0`）**严禁作用于 Android `:app`**（保持 `:app` 继续使用 `androidx-compose-bom:2025.01.01`）；同步扩展 `check_kmp_boundaries.sh` 扫描 `:desktop-shared` 严禁 OS 独占 import，并在实施首步于 Gradle `8.10.2` 验证与 `AGP 8.7.3` + `:app:assembleRelease` R8 共存零回归。
- **共享 vs 平台薄适配职责划分**：
  - **`:desktop-shared`**：装配三核心的 `DesktopAppContainer`（单锁 SQLite 存储、Coil 3 分域 `ImageLoader` 共享单一 `MemoryCache`、Okio 本地库/TTL 缓存、`MusicOfflineManager`、`DesktopAnimeOfflineManager`、`MediaFocusCoordinator`、NIO 非阻塞 `LocalMediaProxyServer`）、响应式 4-Tab Compose UI、统一 JNA `libmpv` 双实例封装与窄平台端口（`DesktopPathsPort`、`DesktopTrayPort?`、`DesktopMediaControlPort?`、`DesktopStreamSnifferPort?`、`DesktopSingleInstancePort?`、`DesktopNativeMediaHost`）。
  - **`:desktop-windows`**：`WindowsPathsAdapter`（遵循 Microsoft Known Folders 规范 `%LOCALAPPDATA%\KiraStream\{data,config,cache}\`，严禁落漫游 `%APPDATA%` 或硬编码 `C:\Users\...`）、`WindowsSingleInstanceGuard`（OS 文件锁 + 本地鉴权唤醒主窗）、`WindowsTrayAdapter`（AWT `SystemTray` 默认点 `X` 最小化后台播歌、无托盘环境强退、右键播控/恢复/彻底退出）、`WindowsKeyBindings`（窗口聚焦快捷键，首期 `DesktopMediaControlPort = null` 严禁 `RegisterHotKey`）、`WindowsWebView2SnifferAdapter`（驱动进程外 `kira-webview2-sniffer.exe` 实现 `DesktopStreamSnifferPort`）与 Windows x64 `jpackage`/WiX v3 打包配置。

### 4. Windows Edge WebView2 社区站嗅探桥接方案比选（对应 `U-5` / `I-9`）
为落实用户拍板纳入首期的社区番剧站 `useWebview=true` 嗅探能力，我们对两种 Windows 原生 Edge WebView2 桥接形态及 JCEF 进行了对比核查（`E-16`、`E-17`、`E-21`、`E-22`、`E-23`、`E-24`）：
- **方案 W1（推荐）：进程外极简原生 C++ 助手（`kira-webview2-sniffer.exe`，MSVC 编译 + 静态链接 `WebView2LoaderStatic.lib` + Windows `JobObject` + `stdin`/`stdout` JSON-Lines）**：
  1. **100% 崩溃隔离**：WebView2 渲染器或恶意站点触发原生异常仅终止短生命周期子进程，绝不拖垮主 JVM 进程；
  2. **独立 Win32 COM STA 线程与消息泵**：助手进程主线程原生执行 `CoInitializeEx(COINIT_APARTMENTTHREADED)` 与隐藏消息窗口（`HWND`）消息循环，彻底避开与 Swing/Compose EDT 争抢消息泵及手写脆弱 JNA COM vtable；
  3. **零孤儿 `msedgewebview2.exe` 进程与无锁换集隔离**：通过 Windows Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）绑定助手与全部 Chromium 子进程，并内置后台 `stdin`-EOF/硬超时看门狗线程（无论主进程正常取消、`destroyForcibly()` 还是主 JVM 突发崩溃，管道断开即退出进程关闭 Job 句柄，由 Windows 内核原子回收整棵进程树）；每次会话使用独立子目录 `%LOCALAPPDATA%\KiraStream\cache\webview2\sessions\<sessionId>\` 并在进程树退出后立即回收（启动期与清缓存同步清扫遗留旧目录），根除快速换集时的 Chromium `Lockfile` 竞争与跨站 DOM/Cookie 串染；
  4. **单文件免 DLL、MIT 友好且 CI 原生可编**：固定版本拉取 `Microsoft.Web.WebView2` NuGet 包并静态链接 `WebView2LoaderStatic.lib`（配合 `version.lib`/`shlwapi.lib`/`ole32.lib`/`user32.lib`；SDK 许可允许免版税再分发且包内自带 `LICENSE.txt`，无 GPL 传染，`E-23`），且 `windows-latest`（`windows-2025`）已预装 Visual Studio Enterprise 2022（MSVC `cl.exe`）、CMake `3.31.6` 与 NuGet `8.0.1`（`E-24`），编译产物仅约 150–300 KB，不向 Git 提交二进制；
  5. **完整对齐 Android `WebViewStreamSniffer` 能力与降级**：
     - 启动前调用 `GetAvailableCoreWebView2BrowserVersionString` 检测系统 Evergreen Runtime，缺失时返回结构化 `RUNTIME_MISSING` JSON，UI 给出非破坏性安装引导不崩溃；
     - 通过 `ICoreWebView2Settings2::put_UserAgent` 与 `CreateWebResourceRequest` + `NavigateWithWebResourceRequest` 准确携带规则自定义 `User-Agent` 与 `Referer`；
     - 经 `AddScriptToExecuteOnDocumentCreated` 注入与 Android 对齐的 Kazumi 嗅探脚本（拦截 `fetch`/`XMLHttpRequest`/`Blob` `#EXTM3U`、`<video>` 与 `<iframe>`，同时注册主框架 `ICoreWebView2::add_WebMessageReceived` 与子框架 `FrameCreated` → `ICoreWebView2Frame::add_WebMessageReceived` 接收嵌套 `<iframe>` 回传）并配合 `AddWebResourceRequestedFilter` 捕获网络层 `.m3u8`/`.mp4` 及广告过滤；
     - 经 `ICoreWebView2CookieManager::GetCookies` 提取同源 Cookie 回填 `:desktop-shared` `PlatformCookieStore`（严防跨域泄漏）；POST/Blob `.m3u8` 经既有 `:core-anime` `M3u8LocalRewriter` 改写后经本机代理播放；
     - 纯 `stdin`/`stdout` 单向 JSON-Lines 协议（零监听网络端口，经窄接口 `WebView2ProcessRunner` 在 macOS/Linux/Windows 跨平台 JVM 单测中完整覆测超时/取消/过期会话丢弃/缺失降级）。
- **拒绝方案 W2（进程内 JNI/JNA COM DLL）**：需在 JVM 内维护独立 COM STA 线程与隐藏窗口消息泵，COM 崩溃直接杀穿主进程，且超时中断无法保证清理底层 `msedgewebview2.exe` 渲染子进程。
- **拒绝方案 W3（捆绑 JCEF/KCEF）**：额外增加 ~150–250 MB Chromium 分发体积与初始化复杂度，违背利用 Windows 10/11 预装 Edge WebView2 Evergreen Runtime 的轻量原则。

### 5. Windows 播放内核、代理、离线存储与打包验证关键约束
- **`libmpv` 双实例与 MIT 合规**：视频采用 `vo=libmpv` + `MPV_RENDER_API_TYPE_SW`（`"bgr0"` + `hwdec=auto-copy` + 复用堆外双缓冲输出至 Skia 不透明 `BGRA_8888`，零 Z-Order 穿透，首期不含 Anime4K GLSL，预留 OpenGL/`wid` 演进接口）；音乐采用独立 `vid=no` 实例经 `MediaFocusCoordinator` 互斥；强制原生 `LC_NUMERIC="C"`（覆盖 Windows `ucrtbase`/`msvcrt`）、`-Djna.encoding=UTF-8`、规范绝对路径 `$APPDIR/native/libmpv-2.dll` 防 CWE-427 劫持、无死锁原子释放序列与强引用 `Callback`；随包仅使用固定 SHA-256 校验的 LGPLv2.1+ 构建（`-Dgpl=false`，附 `LGPL-2.1.txt` 与对应源码说明，松散可替换，`--smoke-check` 校验 `mpv-configuration` 不含 `--enable-gpl`）。
- **非阻塞 `127.0.0.1:0` `HTTP 206` 代理**：基于 JDK 17 NIO `ServerSocketChannel` + `Selector` 监听 `OP_READ` TCP FIN/RST，确保慢速上游停顿时下游断连毫秒级 `Call.cancel()`；256-bit 常量时间令牌、`followRedirects(false)` 手动逐跳防 SSRF 与跨源剥离凭据、`toRealPath()` 拦截 Windows `..\`/UNC 穿越、防盗链 `.m3u8` 受控派生子条目改写、忠实透传上游 `200 OK` 不伪造 `206`。
- **离线、SQLite、编码、单实例与打包**：`M3u8LocalRewriter`（`E-19`）仅作远端绝对 URL 临时缓存改写，首期音乐完整复用 `MusicOfflineManager` + `JvmMusicOfflineFilePort`，番剧离线仅支持直连单文件 MP4；SQLite（`org.xerial:sqlite-jdbc:3.49.1.0`）统一 `SQLiteConfig` 每连接 `foreign_keys=ON`/`busy_timeout=5000`/WAL、`user_version=2`、退出 checkpoint、单写者 `MutableStateFlow` 广播与受控 `org.sqlite.tmpdir`；Coil 清理强制 `diskCache.clear()` 跳过 `covers/` 护 `journal`；`jpackage` + WiX v3（显式写入 `GITHUB_PATH`）锁定 `perUserInstall = true`、3 段版本 `>=1.0.0`、固定 `upgradeUuid`、`-Dfile.encoding=UTF-8`、显式 `jlink` 模块（含 `jdk.charsets`/`jdk.crypto.ec`/`java.sql`/`java.desktop`）与首期 `proguard.isEnabled=false`，同步产出 `.msi`、便携 `.zip` 与裁剪产物 `--smoke-check`。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/desktop/package.json#L1-L33|Base|核对现有 `apps/desktop` 依赖与脚本|Electron `34.2.0` + React `19.0.0` + Vite `6.1.0` + Vitest `3.0.5`，无打包工具、无媒体/音乐/规则依赖|
|E-2|源码|apps/desktop/electron/main.ts#L1-L65|Base|核对 Electron 主进程实现|仅建窗口及 `APP_GET_INFO`/`SHELL_OPEN_EXTERNAL` 两个 IPC，无 HTTP 206 代理、无托盘/媒体键|
|E-3|源码|apps/desktop/src/components/VideoPlayer.tsx#L1-L55|Base|核对桌面播放器现状|仅含裸 `<video controls>` 占位，弹幕与 Anime4K 均为静态徽章文字|
|E-4|源码|apps/android/core-common/build.gradle.kts#L1-L109|Base|核对 `:core-common` KMP 目标与源集|已配置 `jvm("desktop")` + `jvmCommonMain`（OkHttp/Ktor/Okio/Serialization），JVM 17|
|E-5|源码|apps/android/core-anime/build.gradle.kts#L1-L102|Base|核对 `:core-anime` KMP 目标与源集|已配置 `jvm("desktop")` + `jvmCommonMain`（Jsoup XPath），仅单向依赖 `:core-common`|
|E-6|源码|apps/android/core-music/build.gradle.kts#L1-L100|Base|核对 `:core-music` KMP 目标与源集|已配置 `jvm("desktop")` + `quickjs-kt`，仅单向依赖 `:core-common`，与 `:core-anime` 零依赖|
|E-7|源码|apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/core/UrlUtils.kt#L244-L262|Base|核对 `pathToFileUri` Windows 路径适配|已支持反斜杠归一与盘符 `C:/... -> file:///C:/...` 编码|
|E-8|源码|apps/android/core-music/src/jvmCommonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineFilePort.jvm.kt#L67-L89|Base|核对音乐离线文件原子移动实现|已内置 `ATOMIC_MOVE -> REPLACE_EXISTING -> delete+renameTo` 三级降级兼容 Windows 文件锁|
|E-9|实验|evidence/windows-baseline-and-toolchain-audit.txt|本地替代环境：macOS ARM64 OpenJDK 17.0.21.1 Node v26 Gradle 9.9.4|运行 `make agent-check`、`make pre-merge`、`check_kmp_boundaries.sh`、三核心 `desktopTest`、行数统计、`quickjs-jvm.jar` 字节码审计与并行工作树核查|`make pre-merge` 全绿；109/109 `desktopTest` 全绿；KMP 共享核心 12,754 行 vs Electron 种子 606 行；`quickjs-jvm.jar` 含 `windows_x64/libquickjs.dll` (829KB) 但无 `windows_aarch64`|
|E-10|外部|https://repo1.maven.org/maven2/org/jetbrains/compose/runtime/runtime-desktop/1.7.3/runtime-desktop-1.7.3.module|Maven Central，2026-12-24 实测拉取|核对 Compose Desktop `1.7.3` vs `1.8.0`、Coil `3.0.4`、MaterialKolor `2.0.1`、`sqlite-jdbc:3.49.1.0`、`jna-platform:5.19.1`、`mediamp-mpv:0.6.0` 与 `sqlite-bundled:2.5.0` 元数据|Compose `1.7.3`（`1.9.24`）、Coil `3.0.4`（`2.0.21`）、MaterialKolor `2.0.1`（`2.1.0`）、`sqlite-jdbc`/`jna-platform` 均兼容 Kotlin `2.1.0`；Compose `1.8.0`、`sqlite-bundled:2.5.0`、`mediamp-mpv:0.6.0` 不兼容；Maven Central 无 `JMTC`|
|E-11|外部|https://github.com/mpv-player/mpv/blob/v0.39.0/libmpv/render.h|mpv `v0.39.0`，2026-12-24 查阅|核对 `libmpv` `MPV_RENDER_API_TYPE_SW` 渲染接口与限制|确认 `SW` 后端基于软件帧缓冲（`SW_SIZE`/`SW_FORMAT`/`SW_STRIDE`/`SW_POINTER`）可避开 HWND Z-Order，但无 GPU 上下文不支持 `glsl-shaders` 且硬解需 `auto-copy` 回拷|
|E-12|外部|https://learn.microsoft.com/en-us/windows/win32/shell/knownfolderid|Microsoft Learn Win32 Known Folders，2026-12-24 查阅|核对 Windows 应用数据目录 `FOLDERID_LocalAppData` 与 `FOLDERID_RoamingAppData` 规范|大文件/SQLite/离线媒体/缓存必须放 `LOCALAPPDATA`（非漫游）并按应用名分目录隔离，禁止硬编码用户路径|
|E-13|外部|https://github.com/actions/runner-images/blob/main/images/windows/Windows2025-Readme.md|GitHub Actions `windows-2025`/`windows-latest`，2026-12-24 核查|核对 Windows CI Runner 预装 JDK 17 与 WiX Toolset v3.14 环境及 PATH 行为|`windows-latest`/`windows-2025` 预装 Temurin JDK 17 与 WiX v3.14（`C:\Program Files (x86)\WiX Toolset v3.14\bin`），但需显式写入 `GITHUB_PATH` 后 `jpackage` 方可调用 `candle.exe`/`light.exe`|
|E-14|源码|.github/workflows/ci.yml#L1-L106|Base|核对现有 CI 门禁与 Gradle 版本|当前仅含 `ubuntu-latest` 三项任务且 `android-gate` 锁定 Gradle `8.10.2`，尚无 Windows 验证或打包任务|
|E-15|源码|docs/api/openapi.yaml#L1-L586|Base|核对云端 REST/WS 契约覆盖面|已完整提供目录/详情/关联/角色/搜索/弹幕/高能曲线/进度同步/文件指纹/AI 检索，Windows 壳无需修改后端契约|
|E-16|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/KazumiRule.kt#L15-L120|Base|核对 Kazumi 规则 `useWebview` 默认值|数据模型与解析器默认 `useWebview = true`，表明社区规则站默认依赖 WebView 嗅探播放地址|
|E-17|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L121-L260|Base|核对 Android Kazumi 统一嗅探脚本与单文档生命周期隔离|确认脚本拦截 `fetch`/`XHR`/`Blob` `#EXTM3U`、`<video>`、`<iframe>` 及广告过滤，且强调每文档独立生命周期防旧会话串台；结合 `#L440-L465` 核实无嗅探器时非直链返 `CandidateResult.Missing`|
|E-18|源码|LICENSE#L1-L21|Base|核对仓库开源许可证|仓库采用 MIT License，同进程 JNA 分发原生库须规避 GPLv3 传染冲突|
|E-19|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/M3u8LocalRewriter.kt#L51-L78|Base|核对 `M3u8LocalRewriter` 实际语义|仅将相对路径改写为远端绝对 HTTP URL 并存 6 小时 TTL 临时缓存目录，并非离线 HLS 分片持久化器|
|E-20|外部|https://github.com/zhongfly/mpv-winbuild/releases|zhongfly/mpv-winbuild LGPL 发布页，2026-12-24 核查|核查 Windows x64 LGPL `libmpv-2.dll` 预编译源与 `-Dgpl=false` 构建配置|存在持续维护的 `mpv-dev-lgpl-x86_64-*.7z`（`-Dgpl=false`），可经固定版本镜像 + SHA-256 校验获取以兼容 MIT 仓库分发，亦可由自建 CI 交叉编译替代|
|E-21|外部|https://learn.microsoft.com/en-us/microsoft-edge/webview2/concepts/distribution|Microsoft Edge WebView2 官方文档，2026-12-24 核查|核查 Windows 10/11 Edge WebView2 Evergreen Runtime 预装与分发策略|Win11 原生预装、Win10 消费版普遍推送，可作为轻量 Windows 嗅探底座（无需捆绑 200 MB JCEF），企业精简版需检测缺失并引导安装 Evergreen Runtime|
|E-22|外部|https://learn.microsoft.com/en-us/microsoft-edge/webview2/reference/win32/webview2-idl|Microsoft Learn WebView2 Win32 API，2026-12-25 实测 HTTP 200|核对 `GetAvailableCoreWebView2BrowserVersionString`、`CreateCoreWebView2EnvironmentWithOptions`、`ICoreWebView2Frame` 与 Win32 接口清单|确认可在启动前检测 Evergreen Runtime 缺失、指定隔离 `userDataFolder`、在文档与子 `<iframe>` 创建时注入脚本并经 `WebMessageReceived` 回传消息|
|E-23|外部|https://learn.microsoft.com/en-us/microsoft-edge/webview2/how-to/static|Microsoft Learn WebView2 Static Linking，2026-12-25 实测 HTTP 200|核对 `Microsoft.Web.WebView2` NuGet 的 `<WebView2LoaderPreference>Static</WebView2LoaderPreference>` 与 `WebView2LoaderStatic.lib` 静态链接机制|确认 MSVC 支持静态链接 `WebView2LoaderStatic.lib`（配合 `version.lib` 等系统库）产出单一独立 `.exe` 免附 `WebView2Loader.dll`，且 NuGet 包内附免版税再分发许可无 GPL 传染|
|E-24|外部|https://github.com/actions/runner-images/blob/main/images/windows/Windows2025-Readme.md|GitHub Actions `windows-2025` 工具清单，2026-12-25 核查|核对 Windows CI Runner 预装 Visual Studio/MSVC、CMake、NuGet 与 Edge/WebView2 状态|确认预装 Visual Studio Enterprise 2022 (`17.14`)、CMake `3.31.6`、NuGet `8.0.1`、WiX `3.14.1` 与 Microsoft Edge `159.0`；README 未单列独立 WebView2 Runtime，故 CI 执行本地页实测前需先以 `--check-runtime` 核验并在缺失时按需安装官方 Evergreen 引导器|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|现有 KMP 三核心（`:core-common`/`:core-anime`/`:core-music`）已具备 12,754 行 JVM Desktop 共享代码与 109 个全绿 `desktopTest`，而现有 `apps/desktop` Electron 种子仅 606 行占位代码；选型 **KMP Compose Multiplatform Desktop (`1.7.3`)** 可实现 100% 业务核心复用并与 `client-macos` 共享 ~85% 桌面壳代码|E-1 E-2 E-3 E-4 E-5 E-6 E-9 E-10|用户已确认采用路线 A（`U-5`）|是|
|R-2|已验证|`quickjs-kt:1.0.0-alpha13` 已内置 `windows_x64/libquickjs.dll` (829KB) 但不支持 `windows_aarch64`；Compose `1.7.3` + Coil `3.0.4` + MaterialKolor `2.0.1` + `sqlite-jdbc:3.49.1.0` + `jna-platform:5.19.1` + JDK 17 NIO/`SystemTray` 均在不升级 Kotlin `2.1.0` 的前提下兼容（须避开 Compose `1.8.0`/`sqlite-bundled:2.5.0`/`mediamp-mpv:0.6.0`）|E-9 E-10|在 Gradle `8.10.2` 下实证插件与 `AGP 8.7.3` 共存，并在 `windows-latest` x64 运行 `:core-music:desktopTest` 实证 `libquickjs.dll` 加载|是|
|R-3|已验证|源码实证 `KazumiRule.useWebview` 默认 `true` 且 `:core-anime` 无纯 HTTP 播放器直链提取器；`M3u8LocalRewriter` 仅做远端绝对 URL 临时缓存改写并非离线 HLS 下载器。用户已确认首期纳入 Windows 原生 Edge WebView2 嗅探补齐社区站看番主链路，并将桌面番剧离线首期收窄至直连单文件|E-16 E-17 E-19 E-21|通过进程外 `kira-webview2-sniffer.exe` 落地社区站嗅探，离线仅放行直连单文件并明确拒收 `.m3u8`|是|
|R-4|高可信推断|采用单一 LGPL `libmpv-2.dll` 双实例（视频 `vo=libmpv` + `MPV_RENDER_API_TYPE_SW` `"bgr0"` + `hwdec=auto-copy` 复用堆外双缓冲输出至 Skia，首期不含 Anime4K GLSL；音乐 `vid=no` 独立后台实例）配合 JDK 17 NIO 非阻塞 `127.0.0.1:0` `HTTP 206` 代理，可在 MIT 许可合规下通吃 HEVC/MKV/HLS/ASS/FLAC 并预留后续 OpenGL/`wid` 演进接口|E-10 E-11 E-15 E-18 E-20|在 Windows 真机实测 1080p60 `SW` 渲染 CPU/帧率/音画同步；若负载过高可启用预留接口切换 OpenGL/`wid`|是|
|R-5|高可信推断|采用「`:desktop-shared` + `:desktop-windows`」同级 Gradle 模块（`org.jetbrains.compose:1.7.3` 仅限桌面模块，不污染 `:app`），辅以 `%LOCALAPPDATA%\KiraStream\` 隔离路径、OS 单实例锁+鉴权唤醒、`-Dfile.encoding=UTF-8`/`-Djna.encoding=UTF-8`、SQLite `SQLiteConfig`+单写者状态流+`org.sqlite.tmpdir`、`jlink` 显式模块清单（含 `jdk.charsets`）、WiX v3 PATH 与 `--smoke-check` 探针，可在最小冲突下协同 `client-macos` 并守住 `make pre-merge` 与 `android-gate` 零回归|E-4 E-5 E-6 E-7 E-8 E-9 E-12 E-13 E-14|在实施首步于 Ubuntu Gradle `8.10.2` 验证 `android-gate` 共存、于 `windows-latest` 验证 `--smoke-check` 与 `packageMsi`|是|
|R-6|高可信推断|Windows 原生 Edge WebView2 嗅探采用**进程外极简 MSVC C++ 助手（`kira-webview2-sniffer.exe` + 静态链接 `WebView2LoaderStatic.lib` + Windows `JobObject(KILL_ON_JOB_CLOSE)` + `stdin`/`stdout` JSON-Lines）**，相比进程内 COM DLL 具备 JVM 崩溃隔离、独立 COM STA 消息泵、零孤儿 `msedgewebview2.exe` 进程、零 200 MB JCEF 包体膨胀与 `windows-latest` CI 现场编译优势，且完全符合 MIT 仓库合规|E-17 E-21 E-22 E-23 E-24|在 `windows-latest` CI 实测 MSVC 编译、`--check-runtime` 检测及本地测试页真实嗅探捕获 `.m3u8`/`.mp4` 与超时杀树清理|是|
|R-7|未知|本地无 Windows 宿主机且本地 Gradle 为 `9.9.4`（CI 为 `8.10.2`），以下运行期项待 CI 与 Windows 10/11 真机实测闭环：(1) Gradle `8.10.2` 下 `org.jetbrains.compose:1.7.3` + `AGP 8.7.3` 实测共存；(2) `libmpv` `SW` 1080p60 真实帧率、CPU 占用与音画同步；(3) `kira-webview2-sniffer.exe` 在真实 Windows 10/11 Edge WebView2 下对复杂混淆站点的实际嗅探成功率与内存释放；(4) WiX v3 `.msi` 静默安装/覆盖升级保数据及未签名 SmartScreen 拦截体验；(5) Windows 下 `libquickjs.dll` / `sqlite-jdbc` DLL 释放与杀软兼容性|无|纳入独立 `ci-windows.yml` 门禁（含裁剪运行时探针与本地测试页 WebView2 冒烟）与 Windows 真机验收清单，不提前承诺未实测性能数据|否|

## 选择与限制

1. **已由用户确认的 7 项核心路线与产品边界（`U-5`）**：
   - 技术路线：采用 **KMP Compose Multiplatform Desktop (`1.7.3`, JDK 17, Windows x64)**，在 `apps/android/settings.gradle.kts` 增量挂载 `:desktop-shared` + `:desktop-windows`，原位保留 `apps/desktop/` Electron 种子；
   - 社区番剧嗅探：首期**纳入 `I-9`**，采用进程外原生 MSVC `kira-webview2-sniffer.exe`（静态链接 `WebView2LoaderStatic.lib` + `JobObject`）接入 Windows 预装 Edge WebView2 Evergreen Runtime；
   - `libmpv-2.dll` 分发：**随包分发**固定 SHA-256 校验的 MIT 兼容 LGPLv2.1+ 构建（附许可与可替换路径）；
   - Windows 媒体键：**浅方案**（窗口聚焦快捷键 + 托盘播控，`I-10` WinRT SMTC 留二期）；
   - 关闭主窗 `X` 默认动作：**默认最小化至系统托盘**继续后台播歌（无托盘环境强退，彻底退出走托盘右键）；
   - 双域粒度：**最小可用闭环**（`I-11` 关联 OP/ED/OST 试听与全屏双语歌词留二期）；
   - 视频渲染与离线：视频首期 `MPV_RENDER_API_TYPE_SW`（零 Z-Order 穿透、无 Anime4K GLSL，预留演进接口），音乐离线全功能 + 番剧离线首期仅直连单文件（在线播 `.m3u8` 正常，`.m3u8` 番剧离线留二期）。
2. **保留既有资产与回退边界**：
   - `apps/desktop/` Electron 种子、Android `:app`、Go 云端服务、`docs/api/openapi.yaml`、`packages/shared-types` 与并行 `client-macos` 均零改动零回归；全部新增内容位于 `:desktop-shared`、`:desktop-windows` 与 `.github/workflows/ci-windows.yml`，支持单 PR 零副作用完整撤回。
