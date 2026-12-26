# 实施选择

> 本计划基于用户已明确拍板的四项核心决策（`U-4`–`U-6`：**路线 A KMP Compose Multiplatform Desktop + 先行落地 `:desktop-shared` 与 `client-windows` 对齐 + 双桌面统一合规 LGPL `libmpv` 播放内核 + 首期最小双域核心闭环**）展开，仍处于 `DRAFT` 待用户批准最终摘要后方可启动实施。

## 现状和证据

关联调研结论与实证基础：
- **核心可复用资产（`R-1`、`E-1`、`E-7`–`E-11`）**：`apps/android/{core-common,core-anime,core-music}` 共 12,898 行生产 Kotlin 代码已配 `jvm("desktop")` 目标，在 macOS ARM64 实测跑通 25 套件 / 109 项 `desktopTest`（含原生 QuickJS、`Jsoup` XPath、`Ktor` OkHttp REST/WS、五平台目录、LRCLIB 与 `JvmMusicOfflineFilePort`）。注：远端 `origin/main` 已前移至 `bdd9d49`（合入 PR #63–#67，含 QuickJS `Unit` 修复、`:core-music` `AudioResolutionPipeline`/`AudioResponseGuard` 与 `MusicPorts` 扩展），实施首步（`T-1`）须先同步/变基最新 `origin/main` 并复核接口对齐。
- **既有资产隔离边界（`R-1`、`R-2`、`E-12`、`E-13`、`E-20`、`E-21`、`F-7`）**：
  - Android 壳 `:app`（22,535 行）及 `ci.yml` `android-gate`（`ubuntu-latest` + Gradle `8.10.2`）、`release-android.yml` 原样保留零修改；主仓 `kotlin-stdlib` 严格锁死 `2.1.0`；
  - `apps/desktop/`（13 源码文件 1,015 行 Electron 种子）冻结保留不删不改，确保 `make pre-merge` 全绿；
  - Go 后端 `services/api` 与 `docs/api/openapi.yaml` 零修改；
  - 严禁创建或改动任何 `:desktop-windows` 文件，仅按与 `client-windows` 达成的 7 项对齐契约先落 `:desktop-shared` 骨架。
- **实证 LGPL `libmpv`、SQLite JDBC、NIO 断连与打包基础（`R-3`、`R-5`、`R-6`、`E-2`–`E-6`、`E-25`、`E-26`）**：
  - 实证 AGP `8.7.3` + `compose-bom:2025.01.01` + `org.jetbrains.compose:1.7.3` 同仓共存与 `-Pkirastream.desktopOnly=true` 无 `ANDROID_HOME` 桌面构建；
  - 实证 `media-kit/libmpv-darwin-build` `v0.7.3` `macos-arm64-video-full` 18/18 `.dylib`（SHA-256 `9bb168ec908b4801f4231f411e3278a0aea644a2b03ce375c880d2813ab7f949`）全量剥离 `libmpv`/`libfreetype` `/nix/store` `LC_RPATH` 并补齐 `@loader_path` 重签后零环境变量加载，双向实证 `mpv` `-Dgpl=false`（LGPLv2.1+）+ FFmpeg 6.0 `LGPL version 3 or later`（`--enable-mbedtls --enable-version3`，零 `--enable-gpl`/`--enable-nonfree`），实证 `ao=null` 0.5s WAV HTTP 206 解码、真实红色 H.264 `.mp4` `videotoolbox-copy` -> `SW "bgr0"` 输出 `(B=24,G=22,R=205,X=255)` 全帧非零像素与无死锁释放；
  - 实证 `org.xerial:sqlite-jdbc:3.49.1.0` 保持 `kotlin-stdlib:2.1.0` 运行 SQLite `3.49.1`（`FK=1`/`CASCADE`/`WAL`/`user_version=1`/`wal_checkpoint(TRUNCATE)`），规避 `sqlite-bundled:2.5.0` 的 `kotlin-stdlib:2.1.10` 升级冲突；
  - 实证 JDK 17 NIO `ServerSocketChannel + Selector` 基础事件机制，以及无 Xcode CommandLineTools Swift/JNI 桥接（AppKit Thread-0 主线程红线、`MPNowPlayingInfoCenter.playbackState`）与 `jpackage` `.app`/`.dmg` 基础打包能力。

## 最小替代与推荐

### 1. 模块拓扑与并行 `client-windows` 对齐契约（`R-1`、`R-2`、`F-7`）

- **Gradle 拓扑与构建隔离**：在 `apps/android/` KMP Gradle 根新增 `:desktop-shared` 与 `:desktop-macos`（保留 `:desktop-windows` 注册槽位但不创建其目录/文件），`apps/android/settings.gradle.kts` 支持 `-Pkirastream.desktopOnly=true` 跳过 `:app` 供无 Android SDK 机器独立编译；锁定 **`org.jetbrains.compose:1.7.3`**（避免 `1.8.0` 升级 `kotlin-stdlib:2.1.10`）且严禁将其应用于 Android `:app`；`:desktop-macos` 全部原生编译/RPATH 修补/打包任务**惰性注册**，在非 macOS（含 `ubuntu-latest` CI）配置期零探测 `swiftc`/macOS SDK。
- **边界脚本扩展**：扩展 `.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`（严格限定扫描 `apps/android/desktop-shared/src/main` 避免测试自检字面量误报，并校验 `desktop-shared/build.gradle.kts` 零依赖 `:desktop-macos`/`:desktop-windows`/`:app`）及 `:desktop-shared:test` 边界单测，强制禁止 `:desktop-shared` 生产源码出现任何 OS 专属 import 或硬编码原生库名（`com.sun.jna.platform.win32`、`com.apple.`、`android.`、`androidx.`、`libmpv-2.dll`、`libmpv.dylib`）。
- **`:desktop-shared`（`org.jetbrains.kotlin.jvm` + `org.jetbrains.kotlin.plugin.compose` + `org.jetbrains.compose:1.7.3`）**：
  - 依赖：`:core-common`、`:core-anime`、`:core-music`、`coil-compose:3.0.4`、`coil-network-okhttp:3.0.4`、`material-kolor:2.0.1`、`org.xerial:sqlite-jdbc:3.49.1.0`、`net.java.dev.jna:jna:5.15.0`。
  - 冻结跨双桌面端窄契约 **`DesktopPlatformPorts`**（全部可选能力端口均采用可空注入，贯彻能力即注册）：
    - `DesktopAppDirsPort(appDataRoot: Path, cacheRoot: Path)`：仅暴露 2 个严格互斥根目录；由 `:desktop-shared` 统一 `DesktopStoragePaths` 派生 `kira_local.db`、`settings.json`、`kirastream_library_v1.json`、`offline/{domainId}/`、`stream/{domainId}/`、`meta_cover/{domainId}/{catalog_ttl,covers,lyrics}` 与 `sqlite-native/`。macOS 映射 `~/Library/Application Support/KiraStream` 与 `~/Library/Caches/KiraStream`；Windows 侧按 `F-7` 对齐映射 `%LOCALAPPDATA%\KiraStream\data` 与 `%LOCALAPPDATA%\KiraStream\cache`（绝不写入漫游 `%APPDATA%`）。
    - `DesktopNativeMediaHost`：由平台壳提供规范绝对路径 `libmpvPath: Path`（防 Windows CWE-427 DLL 劫持与 macOS 路径污染）、同目录 `avcodecPath: Path?`（用于运行期 FFmpeg 许可证自检）与进程级幂等 `ensureCLocale()`（`setlocale(LC_NUMERIC, "C")`，macOS 调 `libc`，Windows 侧覆盖 `ucrtbase` + `msvcrt`）。
    - `DesktopSystemMediaSessionPort? = null`：Now Playing / SMTC 元数据与远控回调（macOS 经精简 Swift/JNI 实现；Windows MVP 或无头测试可传 `null`）。
    - `DesktopTrayPort? = null`：系统托盘与关闭到托盘行为（macOS 首期传 `null` 保持关闭即退出；Windows 侧按需装配）。
    - `DesktopSingleInstancePort? = null`：单实例文件锁与回环唤醒（macOS 首期传 `null`；Windows 侧按需装配）。
    - `DesktopWebViewSnifferPort? = null`：无头 WebView 番剧嗅探扩展位（首期传 `null`）。
    - `DesktopAudioPlayerPort` & `DesktopVideoPlayerPort`：保持窄接口抽象，首期在 `:desktop-shared` 由共享 JNA `libmpv` 双实例内核唯一实现，避免跨端重复维护播放逻辑。
  - **共享 JNA `libmpv` 双实例播放内核（已确认 `I-10`）**：
    - 每次 `mpv_create()` / `mpv_initialize()` 前均**幂等调用 `DesktopNativeMediaHost.ensureCLocale()`**（防御 AWT/AppKit 初始化重置 `LC_NUMERIC` 致 `mpv_initialize()` 返回 `MPV_ERROR_UNSUPPORTED`），并以规范绝对路径加载 `libmpv`；提供正式无副作用的双向无 GPL 诊断校验（读取 `mpv-configuration` 断言含 `-Dgpl=false` 无 `-Dgpl=true`；经 `avcodecPath` 读取 `avcodec_license()` 断言以 `LGPL` 开头、`avcodec_configuration()` 不含 `--enable-gpl` 与 `--enable-nonfree`）；
    - `LibMpvAudioPlayer`（音乐实例：`vid=no`，macOS `ao=coreaudio` / 无音频设备测试允许注入 `ao=null`）：加载本地回环代理 URL 或规范编码的离线 `file://` URI（`Path.toUri().toASCIIString()` 处理 `Application Support` 空格），支持播停、跳转、音量与事件线程状态流（倍速 UI 仅限番剧视频播放页）；
    - `LibMpvVideoPlayer`（视频实例：`vo=libmpv`、`hwdec=auto-copy`、`MPV_RENDER_API_TYPE_SW` `"bgr0"`）：
      - 以受锁保护的可复用 **堆外 Ping-Pong 双缓冲**（配对可复用 Skia `Bitmap` 前后台交换，与 Compose 绘制线程互斥，避免每帧 8MB 堆分配、撕裂与 ABR 销毁 UAF）接收 `mpv_render_context_render` 输出，显式传入 `stride = width * 4` 兼容非 64 字节对齐宽度（如 854×480），按 Skia `ColorType.BGRA_8888` + `ColorAlphaType.OPAQUE` 合成至 Compose `Canvas`（杜绝 `SwingPanel` 重量级遮挡与红蓝通道反转）；HLS ABR 或源分辨率变化时在锁保护下安全重建缓冲并设最大帧尺寸上限防 OOM；
      - 内嵌 ASS 软字幕由 `libmpv` 直接随视频帧合成（严禁增加弹幕覆盖层或字幕轨二级管理 UI）；
      - 在 Kotlin 对象强引用 JNA `mpv_render_update_fn` Callback 直至 `mpv_render_context_free` 完成后才置空；**回调内仅发轻量信号唤醒渲染线程，严禁重入任何 `mpv_*` API**（防 `libmpv/render.h` 死锁）；
      - **无死锁释放时序**：`closed.set(true)` -> `mpv_render_context_set_update_callback(ctx, null, null)` -> 唤醒并 `join` 渲染线程 -> `mpv_render_context_free(ctx)` -> `mpv_wakeup(mpv)` 并 `join` 事件线程 -> `mpv_terminate_destroy(mpv)` -> 锁保护下释放堆外缓冲与 Skia `Bitmap`；
      - 显式全格式矩阵：MP3、AAC、M4A、FLAC、ALAC、OGG、Opus、WAV、MP4（H.264/HEVC）、MKV、WebM、HLS（`.m3u8`）与内嵌 ASS 软字幕；对损坏/极端不支持编码归一化为可读领域错误不崩溃。
  - **`DesktopAppContainer`**：
    - 显式向 `DeviceSettingsStore` 注入桌面默认 `defaultApiBaseUrl = "http://127.0.0.1:8080/"`（严禁落回 Android 模拟器 `10.0.2.2:8080`）；桌面 `KeyValueStore`（承接 `settings.json`）加锁保护并 `.tmp -> atomic rename` 原子落盘；同步 `KazumiRuleStore` 的初始化与增删统一调度在 `Dispatchers.IO` 避免阻塞 Compose EDT；
    - `reloadContainer(newApiBaseUrl)` 受单锁保护原子切换，**仅关闭并重建 Go 云端 API `HttpClient`**，绝不关闭音乐直连/`MusicOfflineManager`/`QuickJsSandboxAdapter` 独立 `HttpClient`，绝不中断当前播放、不重建单锁 SQLite、磁盘缓存与播放控制器；
    - **`shutdown()` 确定性无竞态回收顺序**（须在非 AWT EDT 协程/后台线程执行，防阻塞 UI）：
      1. 停止接收新任务，暂停/取消 `MusicOfflineManager` 活跃下载并取消 `appScope`（有界等待在途协程排空）；
      2. 停止并按无死锁时序释放 `LibMpvVideoPlayer` 与 `LibMpvAudioPlayer`；
      3. 清空 `DesktopSystemMediaSessionPort`（可选 <= 100ms 非 EDT 有界屏障确认 Now Playing 清空）并注销按句柄隔离的远控目标；
      4. 停止 `DesktopLocalMediaProxy`；
      5. 关闭 `QuickJsSandboxAdapter`；
      6. 调用双域 Coil 3 `ImageLoader.shutdown()` 释放 Okio `journal` 句柄与后台协程；
      7. 在 `dbLock` 下置 `closed = true`、执行 `PRAGMA wal_checkpoint(TRUNCATE)` 并关闭 `DesktopLocalDatabase`；
      8. 关闭全部剩余 `HttpClient`（Go 云端与直连/音乐客户端）。
  - **`DesktopLocalDatabase`（`org.xerial:sqlite-jdbc:3.49.1.0`）**：
    - 建连前设置 `System.setProperty("org.sqlite.tmpdir", cacheRoot.resolve("sqlite-native").toString())`；
    - 每次建连强制通过 `SQLiteConfig` 设置 `enforceForeignKeys(true)`、`setBusyTimeout(5000)`，并执行 `PRAGMA journal_mode=WAL` 与 `PRAGMA user_version = 1`（桌面独立初始 5 表版本：对齐 Android v2 四表 `offline_downloads`、`music_playlists` 含 `"system:favorites"` 种子、`music_playlist_tracks` 级联外键、`music_lx_scripts` + 单表 `kazumi_rule_snapshot`，**零 `installed-rules.db` 遗留双库**）；
    - 单一 `ReentrantLock` 保护连接，全部 DB I/O 运行在 `Dispatchers.IO`，所有写事务采用 `BEGIN IMMEDIATE ... COMMIT/ROLLBACK`；同步 `RuleSnapshotStorage` 直接复用该锁且严禁在持 DB 锁期间回调外部锁；表失效事件经**单调递增 `MutableStateFlow<Long>`** 广播；退出执行 `PRAGMA wal_checkpoint(TRUNCATE)` 后关闭连接。
  - **`DesktopDomainStorageManager`**：
    - 实现 `:core-common` `DomainStoragePort`，基于 `StorageDomainRegistration` 驱动双域计量与安全清理，按 `requireTemporaryStorageTier` 硬拒绝 `USER_LIBRARY` 与 `OFFLINE_MEDIA`；
    - `STREAM_CACHE` 清理经 `DomainStreamCache` 协调器原子执行，遇活动句柄登记或不可删文件记录并返回 `ClearCacheResult.PartialFailure`（含 `freedBytes`、`remainingBytes`、`reason`）而不中断其余文件清理或崩溃；
    - 双域 Coil 3 `ImageLoader` 物理隔离磁盘目录并共享单一 `MemoryCache`（硬上限 `min(25% maxHeap, 256 MB)`）；清理 `META_COVER_CACHE` 调用 `imageLoader.diskCache?.clear()` 并跳过原始删除 `covers/` 目录以保护 Okio `journal` 与 Windows 句柄。
  - **`DesktopLocalMediaProxy`（JDK 17 NIO `ServerSocketChannel + Selector`）**：
    - 详细安全、DNS 防重绑定、半关闭/背压与缓存契约见下文「约束与清理」。
  - **`DesktopMusicPlaybackController` & `DesktopAnimePlaybackController`**：
    - 复用 `:core-common` `MediaFocusCoordinator`（进入番剧独占前景自动暂停后台音乐、隐藏底部音乐播控条；独占期间顶栏播停/裸 `Space`/远控播停跳转统一路由至前景番剧，顶栏或远控上下曲与任何外部复播请求严禁恢复后台音乐；退出番剧返回详情释放独占焦点且不自动续播音乐）；按代际 `generation` 取消并丢弃过时解析回调；`DesktopAnimePlaybackController` 在 `webViewSniffer == null` 且命中 `useWebview=true` 非直链时返回明确能力降级提示；音乐离线复用 `:core-music` `MusicOfflineManager` + `JvmMusicOfflineFilePort`，已下载音频以 `Path.toUri().toASCIIString()` 本地 `file://` URI 直接起播（物理绕过代理、在线流缓存与脚本解析）。
  - **最小双域 Compose Desktop 4-Tab UI**：宽屏 `NavigationRail`（番剧 / 音乐 / 收藏 / 设置），严守 `I-2` 封顶（无测试源、无暂缓项二级管理面/歌单 CRUD/弹幕/字幕轨管理/托盘控件）。
- **`:desktop-macos`（macOS 独占薄壳，依赖 `:desktop-shared`）**：
  - `MacOsAppDirsAdapter`：`~/Library/Application Support/KiraStream` 与 `~/Library/Caches/KiraStream`。
  - `MacOsNativeMediaHost`：由惰性 Gradle 任务支持本地缓存与 `-Pkirastream.libmpvArchive=<path>` 离线覆盖，按固定 SHA-256 校验拉取并全量修复 18 个 LGPL `libmpv` `.dylib`（全部产物仅落 `build/`，严禁提交进 Git）；运行期提供规范绝对路径并经 JNA `libc` 幂等调用 `setlocale(LC_NUMERIC = 4, "C")`。
  - `MacOsNowPlayingAdapter`（精简 CommandLineTools Swift/JNI 桥接，仅编译 `libkira_swift_core.dylib` + `libkira_jni_bridge.dylib` 落于 `build/`，强制 `-target arm64-apple-macosx13.0` 与 `-mmacosx-version-min=13.0`，零 `/opt/homebrew`）：
    - 仅负责 `MPNowPlayingInfoCenter`（显式维护 `.playing`/`.paused`/`.stopped` 与退出 `nowPlayingInfo = nil`）、`MPRemoteCommandCenter`（每实例分配单调 `handleId` 并捕获各自 `targetToken` 列表，绝不调 `removeTarget(nil)` 误删新实例；JNI 回调经 `GetEnv` 条件 `AttachCurrentThreadAsDaemon`/`DetachCurrentThread`，统一 `ExceptionCheck`/`ExceptionClear`；`release(handleId)` 置 `DEAD`、排空该句柄在途回调后 `DeleteGlobalRef`，再异步移除对应 `targetToken`）与 `MacOsMainThreadGuard`（`DispatchQueue.main.async` 优先，**严禁在 AWT EDT 上调用 `DispatchQueue.main.sync`** 防双向死锁）。
  - `MacOsMenuBarShell`：顶栏 `MenuBar`（播放/暂停 `Cmd+Option+P`、上一首 `Cmd+Option+Left`、下一首 `Cmd+Option+Right`、搜索 `Cmd+F`、设置 `Cmd+,`、退出 `Cmd+Q`），**绝不绑定裸 `Space` 或 `Cmd+Left`/`Cmd+Right`**（裸 `Space` 播停仅在非文本输入聚焦且非 IME 组合态生效）；窗口关闭（含 `Cmd+W`）派发至非 EDT 后台协程执行 `DesktopAppContainer.shutdown()` 后退出；正式产品支持标准 CLI `--diagnostics`（或只读诊断入口）输出环境、桥接库、双向 LGPL、`QuickJs`、`sqlite-jdbc`、`GBK` 与 TLS 自检结果后退出（零 `test-only` 分支）。
  - Apple Silicon `jpackage` 打包配置：`packageName = "KiraStream"`、`bundleID = "io.github.red060324.kirastream.macos"`、`minimumSystemVersion = "13.0"`、`targetFormats(TargetFormat.Dmg)`；定制 `jlink` 模块清单至少包含 `jdk.charsets`、`jdk.crypto.ec`、`java.sql`、`java.desktop`、`java.logging`、`java.naming`、`jdk.unsupported`（打包实测若需要 `jdk.zipfs`/`java.management` 等隐式模块同步补齐）；JVM 启动参数固定传 `-Dfile.encoding=UTF-8` 与 `-Djna.encoding=UTF-8`；`appResourcesRootDir` 嵌入精简 Swift/JNI `.dylib`、18 个去 `/nix/store` + 补 `@loader_path` + 重签的 `libmpv` `.dylib` 与 `LGPL-2.1.txt`、`LGPL-3.0.txt`、`THIRD_PARTY_NOTICES.txt`（注明对应源码/构建配方出处 `https://github.com/media-kit/libmpv-darwin-build/releases/tag/v0.7.3` 及用户自行替换 `.dylib` 后在 macOS 重签 ad-hoc 签名的方法）。

### 2. 严格实施顺序（待用户批准最终摘要后按序推进）

1. **Contract（同步基线、契约与构建底座）**：同步最新 `origin/main`（核对 PR #63–#67）-> 新增 `:desktop-shared`/`:desktop-macos` 惰性构建骨架、`-Pkirastream.desktopOnly=true` 与扩展 `check_kmp_boundaries.sh`（扫描 `desktop-shared/src/main`）-> 立即执行 **Gradle `8.10.2` 对齐 `ci.yml` 全量 Android + 桌面联合构建**与非 macOS 配置期安全前置证伪 -> 冻结 `DesktopPlatformPorts`。
2. **Core Engine / Domain（共享桌面引擎与 `libmpv` 内核）**：落地 `DesktopLocalDatabase`（`sqlite-jdbc`/单锁/WAL/`user_version=1`/退出 `TRUNCATE`/`MutableStateFlow<Long>`）、`DesktopDomainStorageManager`（受保护层级拒绝、`PartialFailure`、共享上限 `MemoryCache` 双域 Coil 3）、`DesktopLocalMediaProxy`（NIO `Selector` 有界队列背压/自定义 `Dns` 防重绑定/半关闭保护/Range 缓存/HLS 全标签重写/忠实 `200 OK`）、共享 JNA `libmpv` 双实例播放内核（幂等 `ensureCLocale`、`SW "bgr0"` 受锁双缓冲、信号唤醒回调、无死锁释放、双向 LGPL 诊断）、双域播放控制器（含独占焦点防混音路由）与全套单测。
3. **Adapter（macOS 精简原生桥接与 `libmpv` 制品管线）**：实现 `MacOsAppDirsAdapter`、`MacOsNativeMediaHost`（支持 `-Pkirastream.libmpvArchive` 覆盖、仅输出 `build/`、全量 18 库去 `/nix/store` RPATH/补 `@loader_path`/重签的惰性任务）与精简 Swift/JNI `MPNowPlayingInfoCenter`/`MPRemoteCommandCenter` 桥接（按句柄 `targetToken` + `ExceptionClear` + 禁 EDT 同步阻塞），跑通真实 MP4/MKV(含 ASS)/OGG/HLS/WAV 回路与 854×480/1080p 端到端帧率回收压测。
4. **UI Wiring（最小双域 4-Tab 桌面界面）**：装配宽屏 4-Tab 导航、最小合规番剧与音乐起播/下载/播控条（看番页隐藏底栏）、离线音乐列表、对称分域存储与 API 热重载设置页、无文本/IME 冲突顶部 `MenuBar`（`Cmd+Option+P/Left/Right`）与非 EDT 退出清理。
5. **Packaging & Verification（打包、许可证核验与全量门禁）**：构建 Apple Silicon `.app`/`.dmg`，执行全量 20 个 `.dylib` `file`/`lipo`/`vtool`/`otool -L`/`otool -l`、三份许可证检查、`codesign`/`hdiutil`/只读挂载卷清 `DYLD_*` 正式诊断冷启校验、`check_kmp_boundaries.sh`、三核心 `desktopTest`、Android 门禁与 `make pre-merge`。

## 约束与清理

- **SQL / 存储 / 契约所有权**：
  - 不改动 Go 后端 PostgreSQL、Redis Key/TTL、HTTP/WS 契约或 `docs/api/openapi.yaml`、`packages/shared-types`；
  - 桌面单库 `kira_local.db` 声明全部主键、复合索引、外键级联、每次建连强制 `SQLiteConfig` `PRAGMA foreign_keys=ON`、`PRAGMA journal_mode=WAL`、`PRAGMA busy_timeout=5000`、`PRAGMA user_version = 1`、`BEGIN IMMEDIATE` 写事务与退出 `PRAGMA wal_checkpoint(TRUNCATE)`；
  - Electron `apps/desktop/` 与 `preload.ts` / IPC 契约原样保留不破坏。
- **JDK 17 NIO `ServerSocketChannel + Selector` 本地流媒体回环代理安全与背压（对齐 `AGENTS.md` §3 & `I-7`）**：
  - 严格绑定 `InetAddress.getLoopbackAddress()`（`127.0.0.1:0`，禁 `0.0.0.0`）；256-bit `sessionToken` 经恒定时间 `MessageDigest.isEqual` 校验，非法返 `403`；
  - `<mediaId>` 严格为服务端 `accessOrder = true` 不透明有界 LRU 映射 ID（上限 4,096 条，查找刷新访问序，禁止从路径/query 解码任意 URL 或路径）；本地文件校验经 `Path.toRealPath()` 归属边界防 `../`、UNC 与符号链接逃逸；
  - 上游 OkHttp 强制 `followRedirects(false)` 手动逐跳检查，并将构造注入的 `UpstreamAddressValidator` **直接挂接为 OkHttp 自定义 `Dns`**（单次解析校验并返回已校验 IP 列表，彻底消除 DNS 重绑定 TOCTOU）；生产默认拒绝非 `http/https`、代理自身端口以及 `isAnyLocalAddress`/`isLoopbackAddress`/`isLinkLocalAddress`/`isSiteLocalAddress`/`isMulticastAddress`、IPv4 `0.0.0.0/8`、`100.64.0.0/10`（CGNAT）、IPv6 `fc00::/7`（ULA）（单测注入白名单校验器，生产零 `test-only` 分支）；跨源（host/port 变更或 `https -> http` 方案降级）3xx 重定向与 `.m3u8` 跨主机子 URI 自动剥离 `Cookie`/`Authorization`；`.m3u8` 响应体硬上限 `2 MB`；
  - 强制按容器映射规范扩展名与准确 MIME，主/子 `.m3u8` 中分片及全部 `#` 标签 `URI="..."`（含 `#EXT-X-KEY`、`#EXT-X-MAP`、`#EXT-X-MEDIA` 独立音轨）递归重写为同 Token 本地代理路由；
  - Range 感知 `DomainStreamCache`：正确响应 `HEAD`、`Range: bytes=0-1`（绝不将 2 字节探测污染为整文件缓存）、越界 Range 返 `416 Content-Range: bytes */<total>`；上游忽略 Range 返回 `200 OK` 时忠实透传 `200 OK` 且不注入伪造 `Content-Range` 头；落盘采用 `.tmp -> atomic rename`；流缓存清理经协调器原子执行且遇占用返回 `PartialFailure`；
  - **协议自洽的 NIO 断连状态机与背压线程解耦**：绝不单独因客户端发完请求头后的 `read() == -1`（TCP FIN / 合法 HTTP/1.1 `shutdownOutput()` 半关闭）误杀合法请求；独立上游工作线程读取阻塞 OkHttp `ResponseBody` 并写入每连接有界 `ByteBuffer` 队列（如 `4 × 32 KB`）交由 `Selector` 异步 `OP_WRITE` 排出，实现真实背压（上游超前读取受有界队列硬限制）；通过三路径确定性取消上游 `Call` 并中断/唤醒上游读线程：① `channel.write()` 抛 `IOException`（`Broken pipe` / peer `RST`，覆盖持续流式传输中客户端关闭）；② `OP_READ` 抛 `IOException`（peer 带未读缓冲 `close()` 发 `RST`，覆盖 `libmpv` 拖动/关闭）；③ 上游有界 `readTimeout`（覆盖完全静默僵尸流）；
  - 全链路日志脱敏，严禁打印 `sessionToken`、`Cookie`、`Authorization` 或签名 query。
- **原生与并发资源生命周期**：
  - `libmpv` 每次建实例前幂等 `ensureCLocale()`、回调仅唤醒不重入且强引用 + 确定性无死锁释放时序 + 双缓冲与绘制线程互斥；`MacOsNowPlayingAdapter` 禁在 AWT EDT 上 `DispatchQueue.main.sync`、`GetEnv` 条件附着 + `ExceptionClear`、按 `handleId` 隔离 `targetToken` 排空释放；
  - 生产路径零 `test-only` 分支、零内置测试源、零第三方 `.js` 脚本、零硬编码源站；全量 20 个 `.dylib` 零 `/nix/store`/`/opt/homebrew`/`/usr/local`/`/Users/` 路径，自编 `.dylib` `minos == 13.0`、`libmpv` 18 库 `minos <= 13.0` 且双向无 GPL/nonfree 诊断全绿。

## 风险与回退

- **故障可见性与观测**：
  - 代理/播放/存储/原生桥接错误均归一化为领域错误并在 UI 展示脱敏提示与重试路径；打包与许可证缺陷由全量 20 库 `vtool`/`otool`/`codesign`/`hdiutil`/只读挂载 `.dmg` 正式诊断入口冷启自检在合入前拦截。
- **关键技术风险与缓解（全量覆盖 `R-7` 6 项边界）**：
  1. *1080p/4K 60fps 与 10-bit `SW "bgr0"` 吞吐*：`V-12.a` 端到端定量门禁（1080p P95 `< 16.6ms`）；若超阈值，可在保持 `DesktopVideoPlayerPort` 契约不变前提下内部演进为 `MPV_RENDER_API_TYPE_OPENGL` / Metal 渲染；
  2. *`ao=coreaudio` 与 Compose/AWT `LC_NUMERIC="C"` 共存*：在 `V-5.a`（AWT + `de_DE.UTF-8` 对照）与 `V-11.a` 实测验证；
  3. *18 库 + `JNA` + `sqlite-jdbc` + 定制 `jlink` 合一打包*：`V-11.a` 只读卷正式诊断入口首轮实测，若缺少隐式 JDK 模块（如 `jdk.zipfs`/`java.management`）立即补入 `modules(...)`；
  4. *NIO 半关闭与 `OP_WRITE` 背压*：`V-6.b` 专项覆盖延迟多块半关闭正对照、持续慢滴流主动断连与 16–32MB 慢读超前缓冲上限；
  5. *Gradle `8.10.2` 与 `ubuntu-latest` CI 兼容*：`T-1` 首步验证惰性原生任务隔离与 Gradle `8.10.2` 联合 `ci.yml` 回归；若冲突回退改用顶层桌面聚合；
  6. *并行 `client-windows` 共享层协作*：严禁触碰 `:desktop-windows`，优先合入极简 `:desktop-shared` 骨架并同步 `client-windows` 最终契约。
- **回退方案与绝不损失的数据**：
  - 新增代码全部隔离在 `:desktop-shared`、`:desktop-macos`、边界脚本最小扩展及 `settings.gradle.kts`/`libs.versions.toml` 最小声明行；回退只需撤销对应 PR 提交，Android `:app`、KMP 三核心、`apps/desktop/` 与 Go 后端零受影响；
  - **绝不损失的数据**：`~/Library/Application Support/KiraStream/` 下的 `kira_local.db`、`settings.json`、`kirastream_library_v1.json` 与 `offline/{domainId}/` 离线文件，任何缓存清理、升级或回退均严禁静默删除。
