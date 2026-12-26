# 实施选择

## 现状和证据

本方案基于已通过独立调研复核并更新纳入用户 `U-5` 全部 7 项拍板决议的 [research.md](research.md)（`R-1`–`R-7`）与 [windows-baseline-and-toolchain-audit.txt](evidence/windows-baseline-and-toolchain-audit.txt)：
- **可复用核心（`R-1`、`R-2`）**：`apps/android/{core-common,core-anime,core-music}` 已含 12,754 行 `commonMain`+`jvmCommonMain` 代码，均已声明 `jvm("desktop")` 目标并在本地通过 109/109 `desktopTest`。
- **工具链精确对齐（`R-2`）**：在不升级仓库 Kotlin `2.1.0` 的前提下，桌面依赖锁定为 `org.jetbrains.compose:1.7.3`、`io.coil-kt.coil3:coil-compose-jvm:3.0.4` + `coil-network-okhttp-jvm:3.0.4`、`org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.1`、`org.xerial:sqlite-jdbc:3.49.1.0`、`net.java.dev.jna:jna-platform:5.19.1` 及 JDK 17 内置 NIO `ServerSocketChannel`/`Selector`、`javax.net.ssl.SSLServerSocket` 与 `java.awt.SystemTray`；显式避开不兼容 Kotlin `2.1.0` 的 Compose `1.8.0`、`androidx.sqlite:sqlite-bundled:2.5.0`、`mediamp-mpv:0.6.0` 及 Maven Central 缺失的 `JMTC`。
- **应隔离的既有资产与边界（`R-3`、`R-5`、`R-6`）**：
  - `apps/desktop/` Electron 种子（606 行）保持原位只读不动，确保根 `npm run typecheck`/`test` 与 `make pre-merge` 零回归；
  - `org.jetbrains.compose:1.7.3` 插件**严禁应用到 Android `:app`**，确保 `:app` 继续使用 `androidx-compose-bom:2025.01.01` 且不污染 R8/DEX；
  - `KazumiRule.useWebview` 默认 `true` 且 `:core-anime` 无纯 HTTP 播放器提取器；已按 `U-5` 首期纳入 Windows 原生 Edge WebView2 进程外嗅探助手（`I-9`），以 `DesktopStreamSnifferPort` 窄接口注入；
  - `M3u8LocalRewriter` 仅用于嗅探/播放期远端绝对 URL 临时缓存改写，不用于离线 HLS 分片存储；首期在线播 `.m3u8` 完整支持、音乐离线全功能、桌面番剧离线仅覆盖直连单文件 MP4 并对 `.m3u8` 明确拒收提示。

## 最小替代与推荐

### 1. 模块拓扑、跨桌面共享边界与网络容器（协同并行 `client-macos`）
在 `apps/android/settings.gradle.kts` 增量挂载两个同级 JVM 模块（与并行 `client-macos` 的 `:desktop-macos` 对称并列，支持 `-Pkirastream.desktopOnly=true` 与惰性注册 OS 任务；若 `client-macos` 先行向 `main` 合入极简 `:desktop-shared` 骨架，则 `client-windows` 刷新基线后直接复用并增量补齐 Windows 所需窄端口）：
- **`:desktop-shared`**（纯跨桌面 JVM + Compose Desktop `1.7.3`，零 OS 独占 import）：
  - 窄平台端口：`DesktopPathsPort`（Windows 映射 `appDataRoot = %LOCALAPPDATA%\KiraStream\data`、`configRoot = %LOCALAPPDATA%\KiraStream\config`、`cacheRoot = %LOCALAPPDATA%\KiraStream\cache`，严格互不相交且不落漫游 `%APPDATA%`）、`DesktopTrayPort?`、`DesktopMediaControlPort?`（首期 Windows 显式注入 `null`）、`DesktopStreamSnifferPort?`（首期 Windows 注入 `WindowsWebView2SnifferAdapter`）、`DesktopSingleInstancePort?` 与 `DesktopNativeMediaHost`（平台提供 `libmpv` 规范绝对路径与原生 `LC_NUMERIC="C"` 初始化钩子）；
  - `DesktopAppContainer`：显式区分进程级单锁设施（SQLite 连接管理、`DesktopKeyValueStore`、`DesktopRuleSnapshotStorage`、`DesktopCookieStore`、`LocalLibraryStore`、`CatalogTtlCache`、双域 Coil 3 `ImageLoader`、`DesktopDomainStorageManager`、`MusicOfflineManager`、`DesktopAnimeOfflineManager`、`InMemoryMediaFocusCoordinator`、`LocalMediaProxyServer`、`DesktopMediaEngine`）与可重建网络容器（`defaultApiBaseUrl` 显式注入 `http://127.0.0.1:8080/` 或构建参数 `-PKIRASTREAM_API_URL`，绝不回落 Android 模拟器 `10.0.2.2:8080`；修改 API 地址触发 `reloadContainer()` 时仅关闭旧 Ktor `HttpClient`，绝不重建本地单锁设施）；
  - 响应式 4-Tab 左侧 `NavigationRail` Compose UI（番剧 / 音乐 / 收藏 / 我的）、显式本地视频/直链播放入口、视频帧画布 + 降级弹幕叠层 + 倍速/进度控制、底部悬浮音乐播控条（无会话与视频页内严格隐藏）与双域离线/存储管理。
- **`:desktop-windows`**（薄 Windows 入口、WebView2 原生助手与打包模块，依赖 `:desktop-shared`；所有 Windows DLL 拉取/校验、MSVC 助手编译与 WiX 路径逻辑严格置于**执行期 Task**，确保 Linux/macOS 下配置期零副作用）：
  - `WindowsPathsAdapter`：优先经 `jna-platform:5.19.1` 的 `Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)`（内部自动 `CoTaskMemFree` 防泄漏）解析，失败时回退 `%LOCALAPPDATA%` 环境变量，并保留测试根目录覆写入口；
  - `WindowsSingleInstanceGuard`：在 `%LOCALAPPDATA%\KiraStream\app.lock` 持有 OS 级 `FileChannel.tryLock()`；获锁成功后在 `127.0.0.1:0` 启动轻量鉴权唤醒监听器并将 `port + 256-bit random token` 原子写入 `app.lock.wake`（限当前用户权限）；二次启动获锁失败时发送带令牌唤醒信号恢复置前主窗（含托盘态）后退出；强杀崩溃后 OS 自动释放文件锁，新实例自愈重获锁；
  - `WindowsTrayAdapter`：基于 `java.awt.SystemTray`；当 `SystemTray.isSupported()` 为真时点击窗口 `X` 默认最小化至托盘继续播歌（右键播停/上曲/下曲/恢复主窗/彻底退出）；当 `!SystemTray.isSupported()`（`trayPort == null`）时关闭窗口强制走彻底退出，杜绝窗口失联；
  - `WindowsKeyBindings`：窗口聚焦内标准媒体快捷键（空格播停、方向键快进退/音量、上/下一曲），首期 `:desktop-windows` 将 `DesktopMediaControlPort` 显式注入为 `null`，严禁调用 `RegisterHotKey` / `SetWindowsHookEx`；
  - `WindowsWebView2SnifferAdapter` + `native/webview2-sniffer`（见第 3 节专项设计）；
  - `compose.desktop` + `jpackage` + WiX v3 Windows x64 用户级（`perUserInstall = true`）打包配置与 `--smoke-check`（含 `--print-version`）无头启动探针入口。

### 2. 非阻塞 `HTTP 206 Range` 回环代理与 `libmpv` 双实例内核
- **非阻塞本地 `HTTP 206 Range` 回环代理 (`LocalMediaProxyServer`)**：
  - 采用 JDK 17 内置 **NIO `ServerSocketChannel` + `Selector` 非阻塞事件循环**（绑定 `InetAddress.getLoopbackAddress()` 与随机端口 `0`，零额外三方依赖），单流与全局并发均设有界上限；
  - **毫秒级断连取消**：Selector 持续注册 `OP_READ` 监听客户端 TCP FIN/RST（`channel.read(...) == -1`），即使慢速上游正阻塞静默未发字节，一旦下游断开立即回调 `upstreamCall.cancel()` 并回收连接与缓冲区；按 `streamId` 登记活跃上游 `Call` 集合，切集、注销流或停机时批量 `cancel()`；
  - **安全鉴权与防 SSRF**：进程内生成 256-bit 随机令牌，路径段携带并经 `MessageDigest.isEqual` 常量时间比对（非法/缺失令牌返 `403`）；流注册表支持显式 `unregister(streamId)` + LRU 上限；通过构造注入窄接口 `UpstreamAddressValidator`（生产默认实现严格拦截回环/链路本地/私有代理自身端口，测试注入受控实现避免生产路径 `test-only` 分支）；代理专用 OkHttp 客户端强制 `followRedirects(false)` + `followSslRedirects(false)`，手动逐跳校验 `http`/`https`（最多 5 跳）并跨 origin 剥离 `Cookie`/`Authorization`；本地文件条目强制 `toRealPath()` 规范化并校验落于允许的离线根目录或临时嗅探清单目录内（拦截 `../`、`..\`、UNC 与符号链接穿越）；全日志与 `502`/`504` 响应严格脱敏不含 Token/`Cookie`；
  - **完整 Range 与 HLS 协议矩阵**：同时支持远端流与本地离线/临时嗅探清单文件的 `HEAD`（无正文、`Accept-Ranges: bytes`、`Content-Length`）、闭区间 `bytes=start-end`、开放区间 `bytes=start-`、后缀区间与越界 `416 Range Not Satisfiable`；上游忽略 Range 返回 `200 OK` 时忠实透传 `200 OK` 与原始字节流（绝不伪造 `206`）；防盗链 `.m3u8` 派生子条目改写**同时作用于远端 `.m3u8` 响应与已注册的本地嗅探 `.m3u8` 文件**（将相对/绝对分片、子清单与 `#EXT-X-KEY` URI 统一改写为同会话受控派生子条目，继承源流 headers、设单清单派生上限与 TTL，彻底解决 POST/Blob 嗅探经 `M3u8LocalRewriter` 落盘后分片绕过代理 `403` 的问题）。
- **LGPL `libmpv-2.dll` 双实例 JNA 引擎**：
  - **防劫持绝对路径加载与降级**：Windows 侧经 `$APPDIR/native/libmpv-2.dll`（开发态支持显式 `-Dkira.mpv.path`）按规范绝对路径加载，禁止隐式 CWD/`%PATH%` 搜索防 CWE-427 劫持；加载失败不引发进程崩溃，进入受控降级态并在播放触发时呈现修复提示；
  - **编码与原生区域守卫**：`jpackage` 强制注入 `-Dfile.encoding=UTF-8` 与 `-Djna.encoding=UTF-8`；`mpv_create()` 前由平台宿主将原生 C 区域置为 `LC_NUMERIC="C"`（Windows 侧覆盖 `ucrtbase.dll` 与 `msvcrt.dll` 的 `setlocale`）；
  - **视频实例**：显式设置 `vo=libmpv`、`hwdec=auto-copy`、`cache-on-disk=no`（有界内存缓冲），创建 `MPV_RENDER_API_TYPE_SW` 渲染上下文；`SW_FORMAT` 使用 `"bgr0"` 并以 Skia `ColorType.BGRA_8888` + `ColorAlphaType.OPAQUE` 绘入 Compose `ImageBitmap`；预分配可复用堆外双缓冲并在分辨率动态变化（带安全上限防畸形头 OOM）时受控重分配；`mpv_render_update_fn` 回调仅置 `AtomicBoolean` 脏标记并唤醒独立渲染线程（严禁回调内调任何 `mpv_*` API），强持有 `Callback` 引用直至渲染上下文释放完成；预留内部 `DesktopVideoSurfaceBackend` 策略接口供后续演进 OpenGL/`wid` 与 Anime4K；
  - **音乐实例**：独立无画面实例（`vid=no`、`cache-on-disk=no`），直接读取本地离线 `file:///` 或受控代理流，订阅 `MediaFocusCoordinator.isExclusiveForegroundActive` 进看番立即暂停、退番不自动续播；
  - **无死锁原子释放序列**：全部原生调用受 `closed: AtomicBoolean` 守卫（事件等待 `mpv_wait_event` 不持有阻塞关闭的读锁）；切集/切曲/退出严格按顺序执行：`closed.set(true)` → `mpv_render_context_set_update_callback(ctx, null, null)` → 取消并 `join` 渲染工作线程 → `mpv_render_context_free(ctx)` → `mpv_wakeup(handle)` 并 `join` 事件轮询线程 → `mpv_terminate_destroy(handle)` → 释放堆外双缓冲并清空 `Callback` 强引用；
  - **MIT 兼容 LGPL 供应策略**：不向 Git 提交大体积 `.dll`；由执行期构建脚本从本仓库镜像/固定发布资产（源自 `-Dgpl=false` 交叉编译或镜像自 `zhongfly/mpv-winbuild` `mpv-dev-lgpl-x86_64`）拉取并强制校验固定 SHA-256；安装目录产出松散可替换的 `native/libmpv-2.dll` 及 `THIRD_PARTY_LICENSES/LGPL-2.1.txt` 与对应上游源码提交/构建参数说明；`--smoke-check` 读取 `mpv-configuration` 属性机械断言不含 `--enable-gpl`。

### 3. Windows 原生 Edge WebView2 进程外嗅探助手设计（`I-9` 已确认）
- **组件与编译落位（静态 CRT + 固定 SHA-256 供应链）**：
  - C++ 源码置于 `apps/android/desktop-windows/native/webview2-sniffer/`（CMake + MSVC，强制启用 **`/MT` 静态 CRT**；通过执行期 Task 在 `windows-latest` 拉取固定版本 `Microsoft.Web.WebView2` `.nupkg` 并**校验固定 SHA-256**，静态链接 `WebView2LoaderStatic.lib` 及 `version.lib`/`shlwapi.lib`/`ole32.lib`/`user32.lib`，产出单一轻量 `$APPDIR/native/kira-webview2-sniffer.exe`，CI 以 `dumpbin /dependents` 机械断言导入表不含 `WebView2Loader.dll`/`VCRUNTIME140*.dll`/`MSVCP140*.dll`；不向 Git 提交 `.exe`/`.lib` 二进制，同时从 NuGet 包提取许可声明写入 `THIRD_PARTY_LICENSES/WebView2-SDK-License.txt`）；
  - Kotlin 侧 `WindowsWebView2SnifferAdapter` 定义结构化桌面结果 `DesktopSniffResult`（明确区分 `Found(CandidateResult.Found)`、`Missing`/`TimedOut`/`PageFailure`、`RuntimeMissing(downloadUrl)` 与 `HelperFailure(reason)`，避免现有封闭四分支 `CandidateResult` 吞掉 Runtime 缺失态），通过窄接口 `WebView2ProcessRunner` 启动绝对路径 `$APPDIR/native/kira-webview2-sniffer.exe`（跨平台 JVM 单测可注入假 `WebView2ProcessRunner` 完整验证协议、超时、抢占取消、换集隔离、管道防死锁与降级）。
- **单会话协议、私有不可继承协议句柄、真实隐藏窗口与输入安全防线**：
  - 启动参数模式一：`--check-runtime`（直接调用 `GetAvailableCoreWebView2BrowserVersionString(nullptr, &ver)` 输出 `{"status":"ok","version":"..."}` 或 `{"status":"runtime_missing"}` 后秒退，供 `--smoke-check` 与运行期实时自检；Kotlin 侧**严禁永久缓存 `RUNTIME_MISSING`**，用户安装完 Runtime 点重试立即重新探测）；
  - 启动参数模式二：`--sniff`（通过 `stdin` 接收单行 JSON 请求 `{sessionId, episodePageUrl, referer, userAgent, userDataDir, adBlockerEnabled, useLegacyParser, timeoutMs}`，通过私有协议句柄输出单行 JSON 响应 `{sessionId, status: "found"|"runtime_missing"|"timeout"|"error", streamUrl, method, m3u8Body, isHls, cookieHeader, cookieTargetUrl, errorSummary}`）；
  - **私有不可继承协议输出句柄与 `stderr` 防死锁**：助手启动初期即经 `DuplicateHandle(..., bInheritHandle = FALSE)` 保留私有不可继承协议写句柄，并在调用 `CreateCoreWebView2EnvironmentWithOptions` 前将标准 `STD_OUTPUT_HANDLE`/`STD_ERROR_HANDLE` 重定向至 `NUL`，彻底防止 `msedgewebview2.exe` 子进程输出诊断日志污染 JSON-Lines 协议或填满 Windows 4 KB 管道缓冲死锁；Kotlin `ProcessBuilder` 同步将子进程 `stderr` 重定向 `DISCARD`（或独立协程有界排空）；
  - **输入与输出安全防线**：Kotlin 与 C++ 助手双端校验 `episodePageUrl` 仅允许 `http://`/`https://`、剔除 `referer`/`userAgent` 中的 `\r`/`\n` 防 CRLF 注入；在 `ICoreWebView2::add_NavigationStarting` 仅放行 `http:`/`https:`/`about:blank`/`blob:` 导航；将 `m3u8Body` 硬上限锁定为 `2 MB`（对齐 `MusicHttpGuard.MAX_BODY_BYTES`）；Kotlin 侧严格忽略任何非 `http(s)://` 或不含 `#EXTM3U` 正文的 `blob:` 嗅探回传；
  - **真实隐藏顶层窗口（严禁 `HWND_MESSAGE`）、静音禁弹窗与每会话目录**：助手主线程调用 `CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED)` 创建**无 `WS_VISIBLE` 的真实隐藏顶层 `HWND`（`WS_POPUP`/`WS_OVERLAPPED`，严禁 `HWND_MESSAGE`）**，创建控制器后设置 `put_IsVisible(FALSE)` 与非零虚拟视口 `put_Bounds({0, 0, 1280, 720})`（防 H5 播放器在 `0x0` 容器下拒绝拉流）；通过 `ICoreWebView2EnvironmentOptions::put_AdditionalBrowserArguments` 注入 `--autoplay-policy=document-user-gesture-required --mute-audio --disable-background-timer-throttling --disable-renderer-backgrounding --disable-backgrounding-occluded-windows --disable-gpu`（对齐 Android `mediaPlaybackRequiresUserGesture=true` 并防无 GPU CI 环境崩溃与后台节流）；显式配置 `ICoreWebView2_8::put_IsMuted(TRUE)`、`put_IsWebMessageEnabled(TRUE)`、`put_AreDefaultScriptDialogsEnabled(FALSE)`、`put_IsStatusBarEnabled(FALSE)`、`put_AreDevToolsEnabled(FALSE)`、`put_AreDefaultContextMenusEnabled(FALSE)`，并注册 `add_NewWindowRequested`（`put_Handled(TRUE)`）、`add_DownloadStarting`（`put_Cancel(TRUE)`）与 `add_PermissionRequested`（拒绝），彻底杜绝弹窗、自动下载与后台爆音；每次嗅探分配独立目录 `%LOCALAPPDATA%\KiraStream\cache\webview2\sessions\<sessionId>\`（不触碰用户个人 Edge 配置，根除快速换集 Chromium `Lockfile` 竞争与跨站串染）；
  - **嗅探对齐 Android `WebViewStreamSniffer` 与同源 Cookie 回填**：导航前通过 `ICoreWebView2Settings2::put_UserAgent` 设置自定义 UA 并通过 `ICoreWebView2Environment2::CreateWebResourceRequest` + `ICoreWebView2_2::NavigateWithWebResourceRequest` 携带自定义 `Referer`；经 `AddScriptToExecuteOnDocumentCreated` 注入对齐 `KAZUMI_UNIFIED_HOOK_SCRIPT` 的嗅探脚本（将 `window.KiraSniff.on*` 统一桥接至 `window.chrome.webview.postMessage`），同时监听主框架 `ICoreWebView2::add_WebMessageReceived` 与子框架 `ICoreWebView2_4::add_FrameCreated` → `QueryInterface(ICoreWebView2Frame2)::add_WebMessageReceived`（确保嵌套 `<iframe>` 完整回传），并注册非阻塞快返的 `AddWebResourceRequestedFilter` 拦截网络层 `.m3u8`/`.mp4` 与屏蔽广告域；捕获首个有效流后按 `cookieTargetUrl`（`streamUrl` 为 `http(s)://` 时取自身，为 `blob:`/非 HTTP 时回退 `episodePageUrl`）调用 `ICoreWebView2_2::get_CookieManager` → `ICoreWebView2CookieManager::GetCookies(cookieTargetUrl)` 等待异步回调完成后随 JSON 返回并优雅关闭退出；
  - **抢占式换集（零队头阻塞）、不可继承 `JobObject` 原子回收与目录退避清理**：助手在创建 WebView2 环境前以 **`bInheritHandle = FALSE`** 创建 `CreateJobObjectW` + `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`（不设 `BREAKAWAY_OK`）并加入自身，同时运行后台 `stdin`-EOF/硬超时看门狗线程（无论取消、超时还是父 JVM 崩溃断开管道即退出进程关闭 Job 句柄，由内核原子终止整棵 `msedgewebview2.exe` 进程树）；Kotlin 侧持有原子 `activeSession` 引用，新集到达时**在获取 `sniffMutex` 之前立即抢占关闭旧进程 `stdin` 并调用 `destroyForcibly()`**（彻底避免 15 秒队头阻塞），仅接收与当前 `sessionId` 严格匹配的响应；会话清理先等待 `process.descendants()` 退出并对 `sessions/<sessionId>` 做有界退避删除（如 5 次退避共 `<= 1s`），异常残余由适配器初始化启动清扫与 `clearTemporaryCache` 兜底清除；对 POST/Blob `.m3u8` 调用 `M3u8LocalRewriter.writeLocalPlaylist` 写入临时目录并注册入 `LocalMediaProxyServer`（代理本地 `.m3u8` 分支同步执行分片派生改写带头回源）。

### 4. 本地 SQLite、对称离线与 Coil 缓存细节
- **SQLite (`org.xerial:sqlite-jdbc:3.49.1.0`)**：
  - 入口启动即设置 `org.sqlite.tmpdir` 指向 `%LOCALAPPDATA%\KiraStream\cache\sqlite-native\`；
  - 统一经 `SQLiteConfig`（`enforceForeignKeys(true)`、`busyTimeout(5000)`、`setJournalMode(WAL)`）创建连接，确保每条连接均生效外键级联删除与锁超时；库路径 `%LOCALAPPDATA%\KiraStream\data\kira_local.db`，写入 `PRAGMA user_version = 2` 对齐 Android Room `v2` 四表结构并幂等初始化 `"system:favorites"`；彻底退出时执行 `PRAGMA wal_checkpoint(TRUNCATE)` 并关闭连接；
  - 全部 JDBC 读写强制在 `Dispatchers.IO` 执行，写入经单写者 `Mutex` 序列化并在事务提交后递增单调 `MutableStateFlow<Long>` 驱动各仓库 `Flow` 刷新；
  - `DesktopKeyValueStore` 落盘 `%LOCALAPPDATA%\KiraStream\config\settings.json`（单锁 + 三级原子写降级）；`DesktopRuleSnapshotStorage` 落盘 `%LOCALAPPDATA%\KiraStream\data\installed-rules.db`。
- **对称双域离线与 Coil 3 隔离**：
  - 音乐离线完整复用 `:core-music` `MusicOfflineManager` + `JvmMusicOfflineFilePort`，落盘 `data/offline/music/tracks/`；
  - 新增直连单文件 `DesktopAnimeOfflineManager`（复用 `offline_downloads` 表 `domainId = "anime"`，落盘 `data/offline/anime/episodes/`）：对称落实启动期分域对账（仅收敛 `anime` 行不误伤 `music` 行）、`Semaphore(2)` 并发上限、防 SSRF 校验、自定义头注入、`206` 续传/`200` 截断重写/提前 EOF 校验、三级原子重命名、屏障取消删除、显式拒收 `.m3u8` 及需经 WebView2 嗅探的未解析社区播放页（绝不调用也不抢占前台 WebView2 嗅探）与本地损坏检测/重下；
  - 双域 Coil 3 `ImageLoader` 共享单一进程级 `MemoryCache`，磁盘缓存物理分目录于 `cache/meta_cover/{anime,music}/covers/`；清理 `META_COVER_CACHE` 强制调用 `imageLoader.diskCache?.clear()` 并跳过 `covers/` 子目录保护 Windows 活体 `journal`，并同步清扫 `cache/webview2/` 闲置临时目录（若存在活跃锁定会话目录则安全跳过/返回 `PartialFailure` 不崩溃）；`STREAM_CACHE` 清理遇文件锁返回 `ClearCacheResult.PartialFailure`。

### 5. Windows x64 打包、`jlink` 清单与 CI 验证闭环
- **`jlink` 必选模块与混淆策略**：显式声明 `modules("java.desktop", "java.logging", "java.naming", "java.sql", "jdk.charsets", "jdk.crypto.ec", "jdk.unsupported")`；首期锁定 `proguard.isEnabled.set(false)`；
- **MSI 规范与便携 `.zip`**：采用 3 段数值版本（`MAJOR >= 1`，如 `1.0.0` 起步）、固定 `upgradeUuid`、`perUserInstall = true`、`menu = true`、`shortcut = true`，JVM 参数强制 `-Dfile.encoding=UTF-8` 与 `-Djna.encoding=UTF-8`；同步将 `createDistributable` 产物打成便携 `.zip`；
- **`--smoke-check` 裁剪运行时无头探针与 CI WebView2 运行时准备**：在 `windows-latest` CI 以 MSVC `/MT` 编译完 `kira-webview2-sniffer.exe` 后先执行 `dumpbin /dependents` 机械断言不含 `WebView2Loader.dll`/`VCRUNTIME140*.dll`/`MSVCP140*.dll`，再调用 `--check-runtime` 检测 Windows Server Runner 是否预装 Evergreen Runtime（若缺失则静默安装官方 Evergreen 引导器以确保后续真实本地页嗅探冒烟可执行），随后执行裁剪后 `KiraStream.exe --smoke-check --print-version`，逐项实测：(1) 输出版本号；(2) `Charset.defaultCharset() == UTF_8` 与 `Charset.forName("GB18030")`；(3) 三核心 `@Serializable` JSON 往返；(4) 使用 `java.base`+`jdk.crypto.ec` 内置 `javax.net.ssl.SSLServerSocket` + `SSLSocket` 完成本地自签 ECDSA 证书 TLS 握手（零依赖已移除的 `jdk.httpserver`、零外网抖动）；(5) 非阻塞 `LocalMediaProxyServer` 启动与 Range 响应；(6) `sqlite-jdbc` WAL + `foreign_keys` 建表读写；(7) `libquickjs.dll` 执行合成脚本；(8) JNA 规范绝对路径加载松散 `native/libmpv-2.dll`（`vo=null, ao=null`），验证版本、`mpv-configuration` 不含 `--enable-gpl`、`MPV_RENDER_API_TYPE_SW` 创建与无死锁释放；(9) 调用松散 `native/kira-webview2-sniffer.exe --check-runtime` 严格断言返回 `"status":"ok"` 且 `"version"` 非空；
- **实施顺序**：`T-1`（Gradle 骨架 + `check_kmp_boundaries.sh` + Gradle `8.10.2` 共存验证）→ `T-2`（窄端口 + 非阻塞 `LocalMediaProxyServer`）→ `T-3`（SQLite/离线/Coil/存储）→ `T-4`（LGPL `libmpv` 双实例 JNA 引擎）→ `T-5`（Windows 路径/单实例唤醒/托盘/快捷键）→ `T-6`（Windows Edge WebView2 进程外助手与 `WindowsWebView2SnifferAdapter`）→ `T-7`（4-Tab 双域 UI、社区站嗅探播放与焦点互斥）→ `T-8`（Windows x64 打包 + `--smoke-check` + `ci-windows.yml`）。

## 约束与清理

- **跨端契约所有权**：本期不改动云端 PG Schema、Redis TTL、`docs/api/openapi.yaml`、`packages/shared-types` 或 Electron `preload.ts`；桌面新增仅限 KMP JVM 端侧窄端口、端侧 `kira_local.db`（`user_version = 2`）与本地 `stdin`/`stdout` 嗅探 JSON 协议。
- **资源生命周期**：
  - `LocalMediaProxyServer`：Selector 监听下游关闭毫秒级 `Call.cancel()`，停机取消全部活跃 `Call` 并关闭 Selector/ServerSocketChannel；
  - `libmpv` 双实例：无死锁顺序释放渲染上下文、事件线程、引擎句柄、堆外双缓冲与 `Callback` 强引用；
  - `WindowsWebView2SnifferAdapter`：单会话 `Mutex` + `JobObject(KILL_ON_JOB_CLOSE)` 保证取消/超时/换集/彻底退出原子回收助手与全部 `msedgewebview2.exe` 子进程；
  - `QuickJsSandboxAdapter`：沿用单线程槽隔离与 `sandbox.close()`；`%TEMP%\quickjs*.tmp` 若启动清理仅限超 24h 未加锁文件；
  - `DanmakuSocketClient` / `WatchPartyClient`：随播放页 `DisposableEffect.onDispose` 调用 `close()` / `shutdown()`；
  - `WindowsTrayAdapter` / `WindowsSingleInstanceGuard` / SQLite：彻底退出时终止活跃嗅探进程、移除托盘图标、停唤醒监听器、执行 `PRAGMA wal_checkpoint(TRUNCATE)` 并关闭数据库、释放 OS 文件锁；
  - Coil 3：双域共享单一 `MemoryCache`，`clearTemporaryCache` 经 `diskCache.clear()` 清理且跳过 `covers/` 目录。
- **合规与安全**：全仓 MIT 合规（机械验证 `libmpv-2.dll` 不含 `--enable-gpl`、附 `LGPL-2.1.txt` 与源码构建说明及 Microsoft WebView2 SDK 许可声明、Git 零大二进制）；规范绝对路径加载 DLL 与启动助手防 CWE-427；代理禁自动重定向防 SSRF、常量时间令牌校验、脱敏日志；禁用 `RegisterHotKey`/`SetWindowsHookEx`。

## 风险与回退

- **主要风险与观测/处置**：
  1. **Ubuntu `android-gate`（Gradle `8.10.2`）插件共存风险**：`T-1` 先行实证 `org.jetbrains.compose:1.7.3` 不影响 `:app` 依赖树、APK 路径与 R8/DEX，且 `:desktop-windows` 无配置期副作用；遇冲突可退回独立 `apps/desktop-kmp/` 拓扑。
  2. **Windows `libmpv` `SW` 1080p60 性能与音画同步风险**：真机记录 FPS/丢帧/CPU%/音画偏移，超标时依托预留的 `DesktopVideoSurfaceBackend` 演进 OpenGL 离屏纹理或 `wid`。
  3. **Edge WebView2 精简系统缺失与复杂站点风控**：缺失 Evergreen Runtime 时结构化返回 `runtime_missing` 给出官方安装指引不崩溃；进程外 `JobObject` 隔离防站点崩溃或死循环拖垮主进程。
  4. **未签名 MSI SmartScreen 与杀软拦截**：同步交付便携 `.zip`、`perUserInstall` 免 UAC、受控 `org.sqlite.tmpdir` 与固定 `upgradeUuid` 覆盖升级保数据。
- **绝不能损失的数据**：`%LOCALAPPDATA%\KiraStream\data\` 下的 `kirastream_library_v1.json`、`kira_local.db`、`installed-rules.db` 与 `offline/{anime,music}/` 已完成离线文件；以及仓库内 Android、Go 后端与 `apps/desktop/` 全部既有资产。
- **回退策略**：全部变更位于新增 `:desktop-shared`、`:desktop-windows` 与 `.github/workflows/ci-windows.yml`，零触碰 Android `:app`、Go 后端与 `apps/desktop/` 种子，支持单 PR 零副作用完整撤回。
