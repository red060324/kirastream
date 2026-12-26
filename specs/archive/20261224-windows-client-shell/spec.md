# Windows 客户端壳架构与首期交付方案

Format: 2
Spec ID: 20261224-windows-client-shell
Tier: Full
Status: IMPLEMENTED
Branch: feat/windows-client-shell
Base: 21b78dc3946e8d4e405777a009589570274d5f92

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|采用 KMP Compose Multiplatform Desktop 技术路线，新增跨桌面共享模块（与并行 `client-macos` 共享业务编排、桌面 UI 与通用媒体代理）与 Windows 薄适配入口，直链既有 `:core-common`/`:core-anime`/`:core-music` 核心并通过窄平台端口隔离 OS 差异；保留既有 `apps/desktop/` Electron 种子原位不动|U-1 U-2 U-3|Windows 客户端壳无统一架构落位与跨桌面共享边界，直接复用 KMP 核心与协同 `client-macos` 的目标落空|独立 Composite Build 或 Electron 重写/Sidecar；前者增构建变体风险，后者丧失 12,754 行 KMP 复用或造成双运行时膨胀|无|
|I-2|USER|构建 Windows 桌面响应式 4-Tab 左侧导航壳（番剧/音乐/收藏/我的），复用三核心提供双域首期最小可用闭环：番剧域覆盖每日放送、推荐、搜索、详情、Kazumi 规则管理与检索、本地收藏历史，以及非 WebView 直链源、直链播放入口、本地视频文件与经 Edge WebView2 嗅探的社区站看番主链路；音乐域覆盖发现/榜单、五平台多源搜索、洛雪 QuickJS 音源导入/推荐仓库/测活、三类歌单核心管理与桌面悬浮播控条；经微内核媒体焦点协调实现看番与后台音乐零耦合互斥|U-1 U-2 U-3|Windows 桌面端无法承接仓库已交付的番剧与音乐双业务域核心能力，退化为无实质功能的空壳|仅交付单域或只读浏览页；无法满足复用双核心交付 Windows 客户端壳的最小闭环目标|无|
|I-3|USER|提供 Windows 端本地直连音视频播放能力（支持主流封装与编码及外挂字幕，视频渲染至桌面画布避免遮挡透明弹幕与控栏，首期不承诺实时超分着色器；音乐独立后台播放）与仅监听本机回环的 `HTTP 206 Range` 媒体代理（携带单会话访问令牌、每流自定义请求头注入及标准分片与 `HEAD` 响应）|U-2 U-3|Windows 端无法稳定直连播放 HEVC/MKV/MP4/HLS/FLAC 及带防盗链头的媒体源，或出现视频画面遮挡透明叠层|依赖浏览器内嵌媒体标签；在 Windows 端缺少 HEVC 软解与 ASS 字幕支持且无法直链 KMP 核心|无|
|I-4|USER|提供 Windows 桌面系统集成与对称离线存储：遵循 Windows 应用数据目录规范物理隔离持久化用户库/离线媒体与临时缓存；完整复用音乐域对称离线并支持番剧直连单文件离线，严格保护用户库与离线媒体不被清缓存误删；提供 Windows 系统托盘（点击主窗口关闭按钮默认最小化至托盘继续后台播歌，无托盘环境强制彻底退出，右键支持播控/恢复主窗与彻底退出）与窗口聚焦内媒体快捷键及托盘播控（明确不含后台全局硬件媒体键与系统媒体浮层，严禁全局抢占其他播放器媒体键）|U-2 U-3|用户缺乏桌面托盘常驻、媒体播控、对称离线存储与持久化隔离保护|仅做内存态播放与平铺缓存目录；违反存储分层底线且不满足 Windows 托盘/媒体控/离线要求|无|
|I-5|USER|提供可复现的 Windows x64 安装包构建与 CI 验证闭环：锁定单一默认 MIT 兼容 LGPL 媒体引擎随包分发策略（按固定校验和拉取并随包附带许可声明与可替换动态库路径），产出支持覆盖升级且保留用户数据的 Windows `.msi` 安装包，并建立 Windows 独立 CI 跑通三核心与桌面测试（含真实 Windows QuickJS 沙盒校验）及安装包构建校验|U-2 U-3|Windows 端缺乏可复现安装包与自动化验证闭环，本地 macOS 宿主机无法验证 Windows 打包与原生库运行|仅提供开发期源码启动；无法满足 Windows 安装包打包与验证方案要求|无|
|I-6|EXISTING|严格保留仓库既有全部资产、合规红线与门禁零回归：`:core-common` 全源集保持 100% 业务无关、`:core-anime` 与 `:core-music` 彼此零依赖；严格保持根仓库 MIT 许可证合规，严禁引入 GPL 强传染进程内依赖；Android `:app` 包名、APK 输出路径、既有 Compose 依赖、R8/DEX 门禁及 Ubuntu `android-gate` 零污染零退化；既有 `apps/desktop/` Electron 种子原位保留且 `make pre-merge` 全绿；`services/api`、`docs/api/openapi.yaml` 与 `packages/shared-types` 零改动|F-1 F-2 F-3 F-4|引入 Windows 桌面模块时破坏现有 Android 发布链路、微内核边界、MIT 许可合规、云端契约或 `make pre-merge` 门禁|无更小替代，保护既有主干基线为工程底线|无|
|I-7|REQUIRED|落实桌面资源生命周期与 Windows 运行期防回归护栏：本地 `HTTP 206` 代理采用非阻塞并发处理且下游断连立即销毁上游连接；切集/切曲/退出确定性释放原生媒体句柄并拦截无效句柄调用；双域封面缓存共享单一内存缓存防内存翻倍；Windows 运行期强制单实例锁与已有窗口唤醒、显式 UTF-8 编码与本地数据库并发写保护及受控原生临时目录|I-3 I-4 I-6 R-2|删除后将导致代理连接/原生句柄泄漏、并发 Range 卡死、多开写坏用户库或托盘隐藏后二次启动无响应、中文 Windows 乱码与数据库锁冲突|仅靠 JVM 进程退出兜底；无法在长会话与多开场景防止真实数据损坏、唤醒失效与内存泄漏|无|
|I-8|REQUIRED|落实桌面打包可用性与跨桌面边界守卫：安装包显式声明必需运行时模块与独立混淆保留边界，由 Windows CI 对裁剪后运行时产物执行无头启动探针校验并同步产出便携压缩包以缓解未签名 SmartScreen 拦截；扩展边界检查脚本守卫跨桌面共享层零 OS 独占依赖，并在实施首步验证 CI Gradle 版本与 Android 构建共存零冲突|I-1 I-5 I-6 R-1 R-2|删除后将导致裁剪运行时运行期缺类崩溃、未签名 MSI 难以在测试机验机、共享层被 Windows 独占 API 污染或破坏既有 Ubuntu CI|仅运行源码期单测与未裁剪构建；已被调研反例证实无法拦住 `jlink` 缺类与 CI 插件冲突|无|
|I-9|PROPOSAL|首期同步接入 Windows 原生 Edge WebView2 嗅探桥接，补齐 `KazumiRule.useWebview = true` 社区番剧站的播放地址嗅探主链路（采用进程外轻量原生助手隔离崩溃与子进程生命周期，复用系统 Edge WebView2 Evergreen Runtime 并在缺失时清晰引导降级）|作者提议(基于 R-3 补齐社区站嗅探)|不纳入则社区 `useWebview=true` 番剧站首期仅能搜番选集无法直接嗅探起播，仅非 WebView 直链源、直链播放入口与本地视频文件及完整音乐域可用|首期置嗅探端口为 `null`，延后至二期独立交付 WebView2 桥接|U-5|
|I-10|PROPOSAL|首期同步接入 Windows 10/11 WinRT SMTC 系统媒体控制与锁屏/音量浮层，支持窗口最小化托盘后台播歌时响应系统硬件媒体键|作者提议(补齐 U-2 后台硬件媒体键与系统媒体浮层)|不纳入则后台托盘播歌时不响应硬件媒体键且无系统媒体浮层，仅保留窗口聚焦快捷键与托盘播控|首期交付窗口快捷键与托盘播控并预留系统媒体控制端口，WinRT SMTC 留二期|无|
|I-11|PROPOSAL|首期同步纳入番剧详情关联 OP/ED/OST 壳层直连试听与全屏动态取色音乐播放页（含沉浸双语滚动歌词）|作者提议(对齐 Android M2 进阶体验)|不纳入则首期仅保留双域核心浏览、歌单与桌面悬浮播控条，不阻塞 Windows 端基础可用闭环|首期交付最小双域闭环，上述进阶体验留待桌面二期交付|无|

## 现场与判断

当前主干 `21b78dc`（v1.7.0 发布中）已验证具备 12,754 行跨平台 KMP 核心代码（`:core-common` 833 行、`:core-anime` 5,439 行、`:core-music` 6,482 行），三核心均已配置 `jvm("desktop")` 目标且本地 109 项 `desktopTest` 全绿（见 [research.md](research.md) `R-1`、`R-2`）。相比之下，现有 `apps/desktop/` Electron 种子仅含 606 行 Phase 1 占位代码。

调研与源码审计实证了三项核心约束（`R-2`、`R-3`、`R-6`）：
1. `quickjs-kt:1.0.0-alpha13` 仅打包 `windows_x64/libquickjs.dll`（不支持原生 `windows_aarch64`），因此 Windows 安装包首期锁定 **Windows x64**（Win11 ARM64 自动经 Prism 兼容运行）；
2. `KazumiRule.useWebview` 默认为 `true` 且 `:core-anime` 无纯 HTTP 播放器直链提取后备；经用户明确批复（`U-5`），首期纳入 **Windows 原生 Edge WebView2 进程外嗅探助手（`I-9`）**，通过静态链接 `WebView2LoaderStatic.lib` 与 Windows `JobObject` 实现零 200 MB JCEF 膨胀、JVM 崩溃隔离与零孤儿 `msedgewebview2.exe` 进程；
3. `M3u8LocalRewriter` 仅用于远端绝对 URL 临时缓存改写而非离线 HLS 分片下载器，因此首期在线播放 `.m3u8` 完整支持、音乐离线全功能复用、桌面番剧离线收窄至直连单文件 MP4。

本地开发环境为 macOS Apple Silicon（Gradle `9.9.4`，无 Windows 宿主机），真实 Windows GUI/Edge WebView2 实机表现、SmartScreen、MSI 升级与 Gradle `8.10.2` 插件共存均明确标记为待 CI 与 Windows 10/11 真机验证闭环（见 `research.md` `R-7`），不提前承诺未实测性能指标。

## 产品结果

1. **桌面主框架与双域核心入口（4-Tab 左侧导航）**：
   - 用户在 Windows 10/11 启动 KiraStream 后进入桌面主窗口（单实例运行：重复启动检测到已有实例时通过本地鉴权唤醒信号恢复并置前已有窗口，含从托盘最小化态恢复，不产生多开写库冲突），左侧常驻响应式 4-Tab `NavigationRail`：**番剧 / 音乐 / 收藏 / 我的**。
   - **冷启与断网可达性**：后端 API 地址未配置、不可达或处于断网状态时，番剧页展示清晰的非破坏性错误/空态及一键前往「我的」配置后端地址的入口，且严禁阻塞用户切换至「收藏」Tab 直接播放本地已离线番剧/音乐或打开本地视频文件。
   - **番剧 Tab**：支持每日放送、推荐、关键词/标签搜索、番剧详情与 Kazumi 规则管理/多源检索，保留本地追番收藏与观看历史；顶栏提供显式「打开本地视频 / 直链播放」入口（支持文件选择器选取本地视频文件或输入直链地址）；对非 WebView 直链源、直链播放入口、本地视频文件以及经 Windows Edge WebView2 嗅探的 `useWebview=true` 社区规则站均可直接进入桌面视频播放视图（含实时弹幕叠层——无弹幕或 WS 失败时优雅降级不阻断播放——以及倍速与进度控制）。
   - **Windows Edge WebView2 社区站嗅探体验（已确认纳入 `I-9`）**：
     - 用户点击 `useWebview=true` 社区番剧剧集时，界面展示清晰的「正在解析播放地址」加载态（支持随时切集或退页取消），桌面壳在后台进程外启动无界面且全程静音（`IsMuted = true`）的 Edge WebView2 嗅探会话（使用每会话隔离目录 `%LOCALAPPDATA%\KiraStream\cache\webview2\sessions\<sessionId>\`，绝不触碰用户个人 Edge 浏览器配置与登录态，同时严格拦截新窗口弹窗、脚本对话框、自动下载与权限请求，零弹窗、零后台出声、不与音乐混音），捕获真实 `.m3u8`/`.mp4` 流地址、请求头与同源 Cookie 后无缝交付给本地代理与视频播放器（对 POST/Blob `.m3u8` 自动改写为本地清单并经本地代理补头重写分片起播；嗅探起播同样遵循 `MediaFocusCoordinator` 跨域焦点互斥规则）；
     - 换集、切源或退出播放页时先抢占终止旧嗅探会话（绝不被旧会话超时阻塞）并由操作系统回收整棵 WebView2 进程树与会话临时目录，迟到的旧集回调严格丢弃绝不串台；
     - 若目标 Windows 精简/企业环境未安装 Edge WebView2 Evergreen Runtime，应用不崩溃，页面呈现清晰的缺失提示、打开微软官方 Evergreen Runtime 下载页指引与「重试」动作（点击重试实时重新探测 Runtime、绝不永久缓存缺失态，安装后点重试即可恢复），同时直链/本地视频播放与全部音乐功能（含继续或重新播歌）均不受影响；嗅探超时、助手缺失/被隔离或异常退出时给出可重试提示且不拖垮主窗口。
   - **音乐 Tab**：支持发现/榜单浏览、五平台多源搜索与洛雪自定义音源管理（支持 HTTPS/本地/文本导入、独立沙盒校验、自托管推荐仓库 SHA-256 校验订阅与单卡一键测活）；点歌遇到「未安装音源」「当前脚本不支持目标平台」或「在线解析 403/超时」时，清晰区分原因并给出非破坏性引导（一键前往音源配置 / 重试 / 切换其他已装脚本），严禁伪播放与暗箱跨源替换。
   - **桌面悬浮音乐播控条**：在存在活跃音乐会话且非视频播放页时于底部悬浮呈现（支持播放/暂停、上一首/下一首、进度拖动、切换音质、切换播放模式、查看待播队列、收藏红心及暂停态 `X` 关闭清空会话），列表与底部操作区动态留白零遮挡；无活跃会话或进入视频播放页时严格隐藏，避免遮挡视频控栏；离线播放本地音频时点切音质仅只读提示不断播，在线切音质失败保持原音频不断播。
   - **收藏 Tab**：沿用上下文默认落位（从番剧进收藏默认落「追番」、从音乐进收藏默认落「歌单」），统一承接追番、历史、三类歌单（`FAVORITES` 不可删改、`CUSTOM` 可编辑、`IMPORTED_READONLY` 只读同步支持刷新与复制为独立可编辑 `CUSTOM` 歌单）及番剧/音乐双域离线下载队列管理（进度、暂停/继续/重试/删除与断网离线直播；首期桌面番剧离线仅支持直接可获取的单文件直链，对 HLS `.m3u8` 及需经 WebView2 网页嗅探的未解析社区播放页均明确拒收并给出非破坏性提示，后台离线绝不调用也不抢占前台 WebView2 嗅探；当已完成离线文件在磁盘被外部误删或损坏时展示离线专属恢复提示并提供删除记录/重新下载操作，绝不静默走在线回退）。
   - **我的 Tab**：聚焦首期最小必需项——后端 API 地址配置（修改后仅平滑重建网络容器不销毁本地库/缓存/媒体单锁设施）与对称分域存储和离线管理（查看番剧/音乐各自离线与临时缓存占用、一键跳转「收藏 → 离线下载」对应域、仅允许清理临时缓存且硬拒绝触碰用户库与离线媒体）。
   - **跨域媒体焦点互斥**：后台播歌期间进入番剧视频播放时，经 `:core-common` `MediaFocusCoordinator` 自动暂停音乐并隐藏悬浮播控条；退出看番后音乐保持暂停不突兀自动续播。

2. **Windows 视频/音频播放与本地代理体验**：
   - 视频与音乐由独立的原生媒体引擎实例承载，视频帧渲染至桌面画布，透明弹幕层、播控栏与弹窗无遮挡穿透；切集、切曲或退出应用时即时释放音频/视频、嗅探进程、弹幕/一起看连接与上游网络资源。
   - 若随包或用户替换的 `libmpv-2.dll` 缺失或加载失败，应用不闪退崩溃，浏览、歌单与存储管理仍可正常使用，仅在触发播放时呈现清晰的引擎缺失/加载失败提示与修复指引。
   - 需要自定义 `Referer`/`User-Agent`/`Cookie` 的远端流（含防盗链 HLS `.m3u8` 清单及派生分片/密钥条目与嗅探捕获的本地重写 `.m3u8`）与本地离线媒体流经本机回环 `127.0.0.1` `HTTP 206 Range` 代理提供标准分片拖动与 `HEAD` 探测，断连立即毫秒级回收上游连接；无效令牌、非预期协议或越权路径与跨源重定向 SSRF 均被直接拒绝且错误日志脱敏。

3. **Windows 系统托盘、媒体快捷键与持久化数据安全**：
   - 系统托盘提供 KiraStream 图标与右键菜单（播放/暂停、上一首、下一首、显示/隐藏主窗口、彻底退出）；当系统支持托盘时点击主窗口关闭按钮（`X`）默认最小化至托盘继续后台播歌（托盘不支持时强制走彻底退出防窗口失联），彻底退出通过托盘右键「彻底退出」执行并完整停播、终止活跃嗅探进程、移除托盘图标、释放代理、原生句柄、数据库 WAL checkpoint 与单实例锁。
   - 窗口聚焦内支持标准媒体快捷键（空格播停、方向键快进退/音量、上/下一曲）与托盘右键播控；首期不含后台全局硬件媒体键与锁屏浮层，严禁通过全局钩子霸占其他播放器的媒体键。
   - 所有用户数据物理隔离于 `%LOCALAPPDATA%\KiraStream\`（持久化 `data/`、`config/` 与临时 `cache/` 物理分离）；便携 `.zip` 与 `.msi` 安装版共用同一 `%LOCALAPPDATA%\KiraStream\` 数据目录，`.msi` 覆盖升级与卸载默认保留用户数据目录不误删，清理临时缓存绝不损毁追番历史、歌单、已安装规则/音源脚本及已下载离线文件。

4. **既有能力保护**：
   - Android 客户端（`:app` 与 `:core-*`）、`apps/desktop/` Electron 种子、`services/api` 云端后端、`docs/api/openapi.yaml`、`packages/shared-types` 与仓库 MIT 许可及既有门禁均保持零改动零回归。

## 改动边界与选择

- **已确认的产品与架构决策（全部 7 项已由用户于 2026-12-25 拍板，见 `U-5`）**：
  1. **技术路线与落位**：采用 KMP Compose Multiplatform Desktop（在 `apps/android/settings.gradle.kts` 增量挂载 `:desktop-shared` + `:desktop-windows` 并与 `client-macos` 协同共享层，原位保留 `apps/desktop/` Electron 种子）；
  2. **社区番剧网页嗅探（`I-9`）**：**首期纳入**，采用进程外原生 MSVC `kira-webview2-sniffer.exe`（静态链接 `WebView2LoaderStatic.lib` + `JobObject`）接入系统 Edge WebView2 Evergreen Runtime；
  3. **`libmpv-2.dll` 分发**：**随包分发**固定 SHA-256 校验的 MIT 兼容 LGPLv2.1+ 构建（附许可与可替换路径）；
  4. **Windows 媒体键（`I-10`）**：**暂缓至二期**，首期仅交付窗口聚焦快捷键 + 系统托盘右键播控；
  5. **主窗关闭按钮 `X` 默认行为**：**最小化至系统托盘继续后台播歌**（无托盘环境强退，彻底退出走托盘右键）；
  6. **双域首期粒度（`I-11`）**：**最小可用闭环**，关联 OP/ED/OST 试听与全屏动态取色双语歌词留二期；
  7. **视频渲染与番剧离线边界**：首期视频渲染采用 `MPV_RENDER_API_TYPE_SW`（零 Z-Order 穿透、不含 Anime4K GLSL，预留 OpenGL/`wid` 演进接口），音乐离线全功能 + 番剧离线首期仅直连单文件（在线播 `.m3u8` 完整支持，`.m3u8` 番剧离线留二期）。
- **明确非目标（首期不做）**：
  - 不做 WebGL2/GLSL Anime4K 实时超分与 OffscreenCanvas 60fps 管线；
  - 不改动 Go 云端服务、数据库 Schema、Redis Key、`docs/api/openapi.yaml` 或 `packages/shared-types`；
  - 不修改并行工作树 `client-macos`、Android `:app` 生产代码或删除既有 `apps/desktop/` Electron 种子；
  - 不做 WinRT SMTC 系统媒体浮层（`I-10`）、关联 OP/ED/OST 试听与全屏双语歌词（`I-11`）、自动更新器、Microsoft Store/MSIX、EV 代码签名、开机自启、自定义 URL Scheme、文件格式关联、Mica/Acrylic 无边框动效、画中画 PiP、桌面悬浮歌词、多窗口、WASAPI 独占/EQ、HLS 分片番剧离线、主题外观自定义、诊断页及崩溃遥测。
- **可回退性**：新增 `:desktop-shared`、`:desktop-windows`（含 `native/webview2-sniffer` 源码）与独立 `.github/workflows/ci-windows.yml` 均为纯增量变更，如方向调整可单 PR 零副作用完整撤回。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|navigation.windows-desktop-shell|采用 KMP Compose Multiplatform Desktop 路线新增跨桌面共享模块 `:desktop-shared`（与并行 `client-macos` 共享桌面业务编排、响应式 UI 与媒体代理）与 Windows 薄适配入口 `:desktop-windows`，直链既有 `:core-common`/`:core-anime`/`:core-music` 核心并通过窄平台端口隔离 OS 差异；提供 4-Tab 左侧导航壳（番剧/音乐/收藏/我的）承接双域首期最小可用闭环——番剧域覆盖每日放送、推荐、搜索、详情、Kazumi 规则管理与检索、本地收藏/历史、显式本地视频/直链播放入口、非 WebView 直链源与经 Edge WebView2 嗅探的社区站播放（含降级弹幕叠层及倍速/进度控制；后端不可达或断网时引导配置且不阻塞离线播放）；音乐域覆盖发现/榜单、五平台多源搜索、洛雪 QuickJS 音源导入/自托管推荐仓库/测活（清晰区分无音源/不支持平台/解析失败且不做伪播放）、三类歌单权限管理（支持收藏上下文默认落位）与底部悬浮播控条（非遮挡、无会话及视频页内严格隐藏、离线只读/在线失败切音质保护与暂停态关闭）；经 `:core-common` `MediaFocusCoordinator` 实现看番与后台音乐零耦合互斥|I-1 I-2 I-9|
|AC-2|ADDED|playback.windows-media-proxy-engine|在 Windows 桌面端实现基于 MIT 兼容 LGPL `libmpv-2.dll` 的双独立媒体引擎实例（经规范绝对路径加载，加载失败不闪退仅在播放时提示修复；强制原生 C 区域 `LC_NUMERIC="C"` 与 UTF-8 JNA 编码；视频经 `vo=libmpv` 软件帧回调与可复用堆外双缓冲渲染至 Compose 画布避免遮挡透明弹幕与控栏，首期不承诺实时超分着色器；音乐经独立无画面实例后台播放；无死锁确定性顺序释放渲染上下文、事件线程、引擎句柄与强引用回调并拦截已释放句柄二次调用）与仅监听 `127.0.0.1` 动态端口的非阻塞多线程 `HTTP 206 Range` 回环代理（单会话 256-bit 随机令牌常量时间校验、每流自定义 `Referer`/`User-Agent`/`Cookie` 注入、对远端 `.m3u8` 响应与已注册本地嗅探 `.m3u8` 清单均执行受控派生子条目改写确保分片与密钥全链路带头过代理、禁用自动重定向并逐跳拦截回环/链路本地 SSRF 与跨源凭据剥离、支持远端与本地离线/临时嗅探清单文件的 `HEAD`/闭区间/开放区间 `bytes=N-`/`416` 与上游 `200 OK` 忠实透传不伪造 `206`、流注册表显式注销与上限控制、全日志脱敏，以及即使上游阻塞静默也能在下游断连时毫秒级取消上游连接）|I-3 I-7|
|AC-3|ADDED|playback.windows-tray-storage-offline|在 Windows 桌面端落实遵循 Windows 应用数据目录规范（优先 `SHGetKnownFolderPath(FOLDERID_LocalAppData)` 回退 `%LOCALAPPDATA%`）的对称分域存储与离线闭环：持久化用户库/SQLite/离线媒体、配置与临时缓存物理隔离于 `%LOCALAPPDATA%\KiraStream\`（便携 `.zip` 与 `.msi` 共用且卸载/升级保留数据）；强制 OS 级单实例文件锁与本地鉴权唤醒信号（支持从托盘恢复置前且强杀崩溃后可自愈重获锁）、显式 UTF-8 编码、每连接统一启用 `PRAGMA foreign_keys=ON`/`busy_timeout` 与 WAL、`user_version=2`、单写者状态流广播及受控 `org.sqlite.tmpdir`；完整复用 `:core-music` 音乐对称离线并实现直连单文件番剧离线（支持断点续传、异常 `200` 截断重写、提前 EOF 校验、冷启分域对账、对 HLS `.m3u8` 及需经 WebView2 嗅探的未解析社区播放页均明确拒收提示且不抢占前台嗅探、本地文件缺失/损坏专属恢复），清临时缓存硬拒绝触碰 `USER_LIBRARY`/`OFFLINE_MEDIA`、同步清扫 `cache/webview2/` 闲置目录（活跃锁定目录跳过不崩溃）且经 Coil `diskCache.clear()` 保护活体 `journal` 并共享单一内存缓存；集成 Windows 系统托盘（点击主窗关闭按钮默认最小化至托盘后台播歌、无托盘环境强制彻底退出、右键播停/切歌/恢复与彻底退出清理全部句柄/嗅探进程/锁/WAL）及窗口聚焦内媒体快捷键与托盘播控（不含后台全局硬件媒体键与系统媒体浮层，严禁使用全局抢占钩子）|I-4 I-7|
|AC-4|ADDED|workflow.windows-packaging-ci-boundaries|建立可复现的 Windows x64 安装包打包与 CI 验证闭环并守住全仓零回归：按固定 SHA-256 校验和随包分发 MIT 兼容 LGPL `libmpv-2.dll`（附 `THIRD_PARTY_LICENSES/LGPL-2.1.txt` 与源码对应信息及可替换路径，严禁向 Git 仓库提交大体积二进制，打包前/探针期校验不含 `--enable-gpl`），在 `windows-latest` 按固定 SHA-256 拉取 `Microsoft.Web.WebView2` NuGet 并以 MSVC `/MT` 静态链接 `WebView2LoaderStatic.lib` 编译打包轻量进程外 `kira-webview2-sniffer.exe`（经导入表机械断言零动态 VC++/`WebView2Loader.dll` 依赖），显式声明必需运行时模块清单（含 `jdk.charsets`/`jdk.crypto.ec`/`java.sql`/`java.desktop` 等）与锁定首期桌面混淆策略，产出固定 `upgradeUuid` 且支持覆盖升级保留用户数据的 3 段版本用户级 `.msi` 安装包与缓解未签名 SmartScreen 的便携 `.zip`；新增独立 GitHub Actions `windows-latest` 工作流（显式配置 WiX v3 PATH 与 MSVC 环境、运行三核心与桌面测试含真实 Windows `libquickjs.dll`、对裁剪后运行时执行无头 `--smoke-check` 启动探针含 `libmpv-2.dll`/ECDSA TLS/UTF-8/`GB18030`/序列化/`sqlite-jdbc`/`libquickjs.dll`/`kira-webview2-sniffer.exe`、执行打包与静默升级校验）；扩展 `check_kmp_boundaries.sh` 守卫 `:desktop-shared` 零 OS 独占依赖（含 `libmpv-2.dll` 与 `kira-webview2-sniffer.exe`）及 `:desktop-windows` 禁用全局抢占钩子，确保 `:desktop-windows` 配置期在 Linux/macOS 零副作用，并保证 `:core-common` 零业务污染、双域零互依、MIT 合规、Android `:app` 依赖树/APK 路径/R8 序列化器与 DEX URL 及 Ubuntu `android-gate`（Gradle `8.10.2`）、既有 `apps/desktop/` Electron 种子与 `make pre-merge` 及 Go 后端/OpenAPI 零回归|I-5 I-6 I-8 I-9|
|AC-5|ADDED|resolution.windows-webview2-sniffer|在 `:desktop-windows` 实现基于进程外原生助手 `kira-webview2-sniffer.exe`（MSVC `/MT` 静态链接 `WebView2LoaderStatic.lib`、独立 COM STA 线程与真实隐藏顶层窗口 `HWND` + 非零虚拟视口、不可继承私有协议输出句柄与 `stdout`/`stderr` 隔离防污染死锁、不可继承 `JobObject(KILL_ON_JOB_CLOSE)` 叠加 `stdin`-EOF/硬超时看门狗实现进程树原子清理，以及纯 `stdin`/`stdout` JSON-Lines 协议）的 `DesktopStreamSnifferPort`（返回可区分 `RuntimeMissing`/`Crash`/`CandidateResult` 的结构化桌面嗅探结果），为 `KazumiRule.useWebview = true` 社区番剧站提供流地址嗅探闭环：嗅探期展示解析加载态且全程静音、禁止自动播放/脚本对话框并拦截新窗口弹窗、自动下载与权限请求；每次会话使用隔离临时目录 `%LOCALAPPDATA%\KiraStream\cache\webview2\sessions\<sessionId>\`（不触碰用户个人 Edge 配置、等待子进程树退出后带退避重试删除并纳入启动清扫与临时缓存清理，防快速换集 `Lockfile` 竞争）；双端校验 `http(s)` 目标与剔除头换行符、拒绝非 `http(s)`/`blob` 非法结果并限制 `m3u8Body <= 2 MB`；准确携带自定义 `Referer`/`User-Agent` 导航、注入对齐 Android 的统一嗅探脚本（覆盖主框架与 `ICoreWebView2Frame2` 嵌套 `<iframe>` 消息通道）并辅以非阻塞网络层资源拦截与广告过滤（支持直接 `.m3u8`/`.mp4`、子帧动态注入与 POST/Blob `.m3u8` 经 `M3u8LocalRewriter` 落盘后由代理执行分片重写）；按 `cookieTargetUrl`（`blob:` 回退播放页）提取同源 Cookie 回填 `PlatformCookieStore`（严禁跨域泄漏）；快速换集先抢占取消旧会话绝不队头阻塞并按单会话 ID 丢弃迟到回调；超时/取消/父进程断连/退出原子终止助手与全部 `msedgewebview2.exe` 子进程防孤儿泄漏；Evergreen Runtime 缺失（支持打开官方下载指引与实时重新探测重试、不永久缓存缺失态）或助手缺失/崩溃时零闪退返回明确非破坏性降级提示且不影响直链/本地视频与音乐播放|I-9|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|Windows 桌面端首次启动，已装配 `:desktop-shared`/`:desktop-windows` 与三核心并配置可用后端、非 WebView 直链源、本地视频文件与有效洛雪音源脚本|切换 4-Tab（番剧/音乐/收藏/我的），浏览每日放送/搜索/详情、从本地视频/直链入口起播并切换弹幕开关与倍速、从番剧与音乐分别进入收藏核对默认分段、在音乐 Tab 搜歌/导入并测活音源/管理三类歌单/起播并在悬浮播控条切歌与切音质|四 Tab 与上下文分段均正确；视频弹幕与倍速可用（弹幕异常降级不中断播放）；悬浮播控条在音乐/浏览页不遮挡列表与底部操作按钮，在无会话与视频页严格隐藏，暂停态点 `X` 清空会话|
|S-2|AC-1|边界|音乐正在后台播放，用户已装直链番剧源；另构造后端不可达/断网冷启动与音乐未装音源/脚本不支持平台/403 失败及离线切音质场景|点击直链剧集进出视频播放页、在断网冷启动切至收藏离线起播、在缺源/不支持平台/403 态点歌以及离线播歌点切音质|进直链视频播放时 `MediaFocusCoordinator` 立即暂停后台音乐并隐藏悬浮条、退番后保持暂停不自动续播；断网冷启展示 API 配置引导且收藏离线播放不受阻；音乐缺源/不支持平台/403 清晰区分引导且离线切音质仅只读提示不断播（在线切音质失败保原流）|
|S-3|AC-1|失败|存在 `IMPORTED_READONLY` 歌单与 `"system:favorites"`、自托管音源仓库返回被篡改 SHA-256 的清单条目，以及一份语法损坏的洛雪 `.js` 脚本|尝试向只读歌单加删改名、尝试删改红心歌单、对只读歌单执行「复制为自建」、订阅篡改 SHA-256 清单及导入损坏脚本|领域层拒绝非法修改且 SQLite 零变动；复制生成的 `CUSTOM` 歌单独立可编辑且不影响原只读歌单；篡改 SHA-256 仓库条目被 `SecurityViolation` 拒绝写盘；损坏脚本在独立临时沙盒被拒且不污染活跃音源|
|S-4|AC-2|正常|本地非阻塞 `HTTP 206` 代理绑定 `127.0.0.1:0` 并签发 256-bit 令牌，注册含自定义头的远端流、防盗链 HLS `.m3u8` 清单、忽略 Range 返回 `200 OK` 的远端流与本地离线文件|分别对远端流与本地文件发起 `HEAD`、闭区间 `bytes=0-16383`、开放区间 `bytes=65536-`、越界 Range、并发慢流（`>=2s`）+ 快 Range、防盗链 `.m3u8` 及上游 `200 OK` 流请求，并驱动双实例起播|代理严格仅绑定回环；上游收到准确自定义头；远端与本地文件均准确返回 `HEAD`/`206`/`Content-Range`/`416`；上游 `200 OK` 忠实透传绝不伪造 `206`；`.m3u8` 相对与绝对分片经受控派生子条目补全头信息正常读取；并发快 Range `<500ms` 完成无阻塞；视频画布无遮挡穿透且音乐独立后台出声|
|S-5|AC-2|失败|代理收到缺失/错误令牌、`..\` 或 UNC 路径穿越、未注册 `file://` 目标及返回 `302 -> http://127.0.0.1:<port>` 与跨源 `302` 的恶意上游；另在慢速上游输出 16KB 后停顿期间主动关闭下游 TCP socket|发起全部越权/SSRF 请求并在上游静默阻塞态强制断开下游连接|非法令牌返 `403`、越权/SSRF 均被拒且跨源重定向剥离 `Cookie`/`Authorization`，响应与日志脱敏不含令牌/Cookie；下游断连后即使上游未继续发包，代理仍在 1 秒内触发上游 `Call.cancel()` 且活跃上游计数归零|
|S-6|AC-2|边界|原生 `libmpv` 双实例处于播放态（事件轮询线程活跃），连续快速切集/切曲、发生 720p→1080p 分辨率切换并关闭退页，随后模拟迟到回调访问已释放句柄；另模拟 `libmpv-2.dll` 缺失/加载失败|依次执行分辨率切换、快速切集/退出、迟到句柄访问、弹幕/一起看断连与 DLL 缺失冷启|初始化前完成原生 `LC_NUMERIC="C"` 设置；同分辨率复用堆外双缓冲、变分辨率安全重分配；退页无死锁完成 `callback=null` → 停止渲染 → `render_context_free` → `mpv_wakeup`+停事件线程 → `terminate_destroy` 并同步关闭 `DanmakuSocketClient`/`WatchPartyClient`；迟到调用被原子守卫拦截；DLL 缺失时应用不闪退且仅在播放时提示修复|
|S-7|AC-3|正常|Windows 存储根位于 `%LOCALAPPDATA%\KiraStream\`，本地存有追番历史、三类歌单、规则快照、已装脚本、音乐离线与番剧直连单文件离线及活体 Coil 3 双域封面缓存与 `cache/webview2/` 闲置/活跃临时目录|分别执行音乐与番剧直连单文件 40% 暂停后 `206` 断点续传（含异常 `200` 截断重写、提前 EOF 拒标完成、崩溃重启分域对账）与断网纯离线播控；对 HLS/`.m3u8` 及需经 WebView2 嗅探的未解析社区番剧播放页触发离线；外部删损已完成离线文件后断网起播；随后清理临时缓存并立即用同一活体 Coil `ImageLoader` 写入读取新封面|物理分目录隔离；双域断点续传字节完整且断网可直播，异常响应与提前 EOF 被准确拦截，崩溃对账不误伤另一域；HLS 与 `useWebview=true` 未解析社区页离线均明确拒收提示且不抢占前台嗅探；文件损坏展示离线专属恢复提示；清理临时缓存经 `diskCache.clear()` 保护 `journal` 使同一加载器立即可再读写、同步清扫 `cache/webview2/` 闲置目录（活跃锁定目录跳过/返 `PartialFailure` 不崩溃且零触碰个人 Edge 目录），用户库与离线媒体零损失，双域共享单一内存缓存|
|S-8|AC-3|边界|主实例持有 OS 级单实例锁并运行于托盘常驻态（含中文路径/歌名），另测无托盘环境与 `USER_LIBRARY`/`OFFLINE_MEDIA` 清理及修改后端 API 地址|真实子进程二次启动触发唤醒、强制杀进程模拟崩溃遗留 `app.lock` 后重启、16 协程并发 SQLite 写读与删 `CUSTOM` 歌单校验级联删除、点击 `X` 最小化托盘与右键彻底退出、无托盘环境点 `X`、以及修改 API 地址与非法清保护层|二次启动经鉴权唤醒恢复已有主窗并安全退出；强杀崩溃后新实例自愈重获 OS 锁；中文 UTF-8 零乱码；并发写零 `SQLITE_BUSY`、新连接 `foreign_keys=ON` 级联清空曲目且响应式流刷新；点 `X` 按托盘支持态正确最小化或彻底退出，彻底退出释放托盘/句柄/嗅探进程/WAL/锁；保护层清理抛拒绝异常零删文件；改 API 地址仅重建网络容器不销毁本地单锁设施|
|S-9|AC-4|正常|配置完成 `:desktop-shared`、`:desktop-windows`（含固定 SHA-256 `Microsoft.Web.WebView2` NuGet 与 MSVC `/MT` 编译 `kira-webview2-sniffer.exe` 任务）与 `ci-windows.yml`（固定 SHA-256 LGPL `libmpv-2.dll`、WiX v3 PATH、用户级 3 段版本 MSI 与 `--smoke-check`）|在 `windows-latest` 执行三核心与桌面测试、MSVC `/MT` 编译与导入表检查 `kira-webview2-sniffer.exe`、`createDistributable` 裁剪运行时 `--smoke-check`（含 `--print-version`）、`packageMsi` 与便携 `.zip` 构建|`:core-music:desktopTest` 真实加载 `libquickjs.dll` 全绿；`kira-webview2-sniffer.exe` 导入表零 `WebView2Loader.dll`/`VCRUNTIME140*.dll`/`MSVCP140*.dll` 动态依赖；裁剪运行时 `--smoke-check` 实证 `libmpv-2.dll` 无 `--enable-gpl` 加载、`kira-webview2-sniffer.exe --check-runtime` 返回 `"status":"ok"` 且版本非空、ECDSA 本地 TLS 握手（`SSLServerSocket`）、`UTF-8` 默认编码、`GB18030` 字符集、三核心 `@Serializable` 往返、非阻塞代理、`sqlite-jdbc` 与 `libquickjs.dll` 全绿；`.msi`、便携 `.zip`、松散可替换 `libmpv-2.dll` 与许可文件齐全且 `git ls-files` 零大二进制|
|S-10|AC-4|失败|在临时副本向 `:desktop-shared` 注入 Win32/`com.apple.`/反向依赖 `:desktop-windows`/硬编码 `libmpv-2.dll` 或 `kira-webview2-sniffer.exe`，向 `:desktop-windows` 注入 `RegisterHotKey`/`SetWindowsHookEx`，向 `:app` 注入 `org.jetbrains.compose`，篡改 DLL 或 WebView2 NuGet SHA-256，以及使用 `java --limit-modules` 剔除 `jdk.charsets`/`jdk.crypto.ec`/`java.sql` 运行 `--smoke-check`|依次运行 `check_kmp_boundaries.sh`、SHA-256 校验脚本与缺模块 `--smoke-check`|全部负测均确定性以非零退出码失败并报告具体违规项，无法静默放行|
|S-11|AC-4|保留|仓库并存既有 `:core-common`/`:core-anime`/`:core-music`、Android `:app`、`apps/desktop/` Electron 种子与 Go 后端/OpenAPI|执行 `make pre-merge`、`check_kmp_boundaries.sh`、Ubuntu Gradle `8.10.2` 下 `android-gate` 与显式 `:app:dependencies` + `:app:assembleRelease -PKIRASTREAM_API_URL=https://api.example.com/` 产物 DEX 校验及 `git diff` 核查|`make pre-merge` 与 `android-gate` 全绿；`:app` 依赖树零 `org.jetbrains.compose` 桌面工件且保持 `androidx-compose-bom:2025.01.01`；Release APK 固定路径与 `classes*.dex` 中 API URL 及 `$$serializer` 均保留；`services/api`/`openapi.yaml`/`shared-types`/`apps/desktop/`/`:app` 零生产代码改动|
|S-12|AC-4|边界|在 `windows-latest` CI 静默安装 `v1.0.0` `.msi` 并在 `%LOCALAPPDATA%\KiraStream\data\` 写入带校验和的用户库、SQLite 与离线样本后，覆盖安装同 `upgradeUuid` 的 `v1.0.1` `.msi`|执行 `msiexec /i ... /qn` 覆盖升级、查询 Windows `HKCU` Uninstall 注册表项（并核查 `HKLM` 无重复）并运行新版本 `--smoke-check --print-version`|升级返回成功码 `0`；系统卸载注册表仅存在唯一 1 条 KiraStream 记录且 `DisplayVersion` 更新为 `1.0.1`；新程序 `--print-version` 输出 `1.0.1`；`%LOCALAPPDATA%\KiraStream\data\` 全部预置文件 SHA-256 逐字节零变动|
|S-13|AC-5|正常|Windows 宿主机存在可用 Edge WebView2 Evergreen Runtime 且配置了 `useWebview=true` 社区番剧规则（覆盖直出 `.m3u8`/`.mp4`、子帧动态注入嵌套 `<iframe>`（URL 绝不出现在父页 HTML 或 `iframe src`）与 POST/Blob `.m3u8` 三类测试页，携带自定义 `Referer`/`User-Agent`、服务端 `Set-Cookie: HttpOnly`、以及尝试 `window.open`/`alert` 自动播广告页）|点击社区规则剧集发起嗅探并起播|嗅探期展示加载态、全程静音且零弹窗/无脚本对话框/无自动下载；进程外助手在独立会话目录 `%LOCALAPPDATA%\KiraStream\cache\webview2\sessions\<sessionId>\` 启动、准确携带 `Referer`/`User-Agent` 并捕获真实媒体流（POST/Blob `.m3u8` 经 `M3u8LocalRewriter` 改写落盘并经真实 `LocalMediaProxyServer` 触发分片派生重写带头拉取）；真实 `GetCookies(cookieTargetUrl)` 提取 `HttpOnly` 同源 Cookie 回填 `PlatformCookieStore` 零跨域泄漏；起播同步经 `MediaFocusCoordinator` 互斥暂停音乐；会话结束后退出助手进程并清理会话临时目录无残留|
|S-14|AC-5|边界|第 1 集慢嗅探（长超时）进行中用户立即切换至第 2 集或关闭播放器；另测无媒体流页面触发嗅探超时、父端关闭 `stdin` 模拟崩溃及预置历史崩溃遗留目录|快速换集、取消协程、等待超时到期、关闭父端 `stdin` 管道与重启清扫|快速换集先抢占取消第 1 集进程使第 2 集快速完成（绝不队头阻塞等待第 1 集超时）且无 `Lockfile` 冲突，第 1 集迟到回调因会话 ID 不匹配被严格丢弃不串台；取消/超时/父端 `stdin` 断开前确认关联进程树已启动，触发后原子终止计数归 `0` 零孤儿残留，会话目录与历史遗留目录均被清扫|
|S-15|AC-5|失败|模拟 Windows 精简环境缺少 Edge WebView2 Evergreen Runtime（`RUNTIME_MISSING`，随后模拟安装就绪点击重试），或模拟助手文件缺失/被隔离（`IOException`）、异常崩溃退出、截断非法 JSON、`stderr` 爆发输出 `>=128KB` 及恶意返回 `file://`/`edge://`/`javascript:` 或空 `blob:` URI|点击 `useWebview=true` 社区规则剧集、点击重试并随后切换本地视频与音乐播放|主 JVM 进程零崩溃且无 `stderr` 管道死锁；非法协议 URI 被严格忽略不交付播放器；Runtime 缺失展示官方安装指引与实时重试入口（不永久缓存缺失态，就绪后点重试立即恢复）；助手缺失/崩溃给出可重试提示；本地视频、直链与全部音乐功能（含播歌）持续正常可用|

## 自审反例

1. **反例 A（慢速上游停顿时阻塞 `HttpServer` 无法取消）**：若用阻塞式 `HttpServer` + 固定线程池，上游输出 16KB 后停顿 10s 时下游断开无法取消上游，连续拖动即饿死线程池。`S-5` 强制在慢速上游静默期断连并断言 `<1s` 取消上游，直接击穿阻塞实现。
2. **反例 B（`jlink` 漏 `jdk.charsets`/`jdk.crypto.ec` 或误引 `HttpsServer`）**：开发期全绿但打包后访问 GBK 站、ECDSA HTTPS 或中文 Windows 10 即崩。`S-9`/`S-10` 通过裁剪产物 `--smoke-check`（`SSLServerSocket` 本地 ECDSA 握手）与真实 `java --limit-modules` 负测彻底拦截。
3. **反例 C（托盘隐藏后二次启动静默失败 & 崩溃遗留僵死锁）**：无唤醒通道的 `tryLock()` 在托盘隐藏后双击快捷方式会呈现“打不开软件”，而 `createNewFile()` 假锁在强杀后会永久锁死。`S-8` 用真实子进程验证鉴权唤醒与 `destroyForcibly()` 自愈。
4. **反例 D（WebView2 嗅探超时/换集遗留孤儿 `msedgewebview2.exe` 或旧集串台）**：若未用 Windows `JobObject` 且未做单会话 ID 校验，仅杀死父包装器会留下常驻 Chromium 进程吃光内存，且第 1 集迟到流会覆盖第 2 集。`S-14` 验证进程树全量退出与会话隔离丢弃。
5. **反例 E（直接删 Coil `covers/` 破坏 Windows `journal` 句柄 / 随机 `upgradeUuid` 假绿升级）**：`S-7` 用真实活体 Coil 3 `ImageLoader` 验证清缓存后立即可写读；`S-12` 校验 `HKCU` 唯一卸载项 + 真实版本递增 + 用户数据逐字节 SHA-256。
