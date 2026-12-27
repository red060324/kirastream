# 方向 C（Stage 2）：iOS 番剧视频播控/画中画、受控本地回环代理、番剧对称离线、WKWebView 嗅探与主干能力对齐调研

Kind: architecture
Risk: high
Branch: feat/ios-client-stage2
Base: a27cdd141e7dedab740d2ecb7d7e5d5db604d93a

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|方向 C（iOS 原生客户端壳）补齐 AVPlayer/画中画、对称离线存储与完整多端能力，并遵守无本地 Xcode 时的 macOS CI 验证边界|本会话初始任务指令|
|U-2|目标|采用两阶段独立验收（Stage 1 + Stage 2）、最低系统版本 iOS 17.0+，功能与 Android 同步并严格遵守项目架构要求|本会话前序批复（1-A、2-A、6）|
|U-3|目标|在 Stage 1（PR #68）、全端发布流水线（PR #73）与旧 Electron 清理（PR #77）全部合入主干后，明确指令“继续启动”开启 iOS Stage 2|本会话最新指令（“继续启动”）|
|F-1|现状|Stage 1（`specs/archive/20261224-ios-client-shell/spec.md`）已交付 4-Tab 壳、后台播歌、音乐离线与四 Tab 番剧浏览，显式留待 Stage 2 的 4 项番剧核心能力为：番剧视频播控/画中画、受控 `127.0.0.1` 回环 HTTP 206/HLS 代理、番剧对称离线（MP4/HLS）与 `WKWebView` 隐藏嗅探及人机验证页；同时主干在 PR #68 后合入了 PR #72（音乐发现/搜索分页与跨平台自动换源）和 PR #74（M3 内置 B 站音乐源）|specs/archive/20261224-ios-client-shell/spec.md、specs/capabilities/、git log `92dd4ff..a27cdd1`|
|F-2|现状|仓库宪法约束：`:core-common` 全源集业务无关，`:core-anime` 与 `:core-music` 彼此零依赖，媒体流客户端本地直连不经 Go 服务端中转，不修改 `services/api`/`docs/api/openapi.yaml`/`packages/shared-types`/Android Room `schemas/2.json`，主仓零内嵌第三方 `.js` 与源站硬编码，新端门禁不拖垮 Android `publish`，严禁自动绕过人机挑战（须由用户在可见 `WKWebView` 手动完成）|AGENTS.md、ARCHITECTURE.md、kirastream-kmp-architecture|

## 用户现场与影响

- **当前用户实际体验现状（基于 `main` `a27cdd1`）**：
  1. 在 iOS 端进入番剧详情「选集」Tab 点击「播放」或「下载」，目前仅弹出 Stage 2 预告提示框（`E-1`）；且规则预检仅请求 `container.rules.first` 单条规则，尚无多规则并发预检、换源/选线路（`fetchChapterRoads`）、观看进度退出/定时回写（`LocalLibraryStore.recordWatchProgress`）及失败重试模式（`PlaybackRetryMode`）（`E-1`、`E-22`、`E-23`）；
  2. 遇到需要 `useWebview: true` 的 Kazumi 番剧规则或触发站点人机挑战（`VerificationRequired`）时，iOS 仅提示「Stage 1 暂不支持网页验证页」（`E-2`），既无隐藏嗅探也无可见验证页与 DOM 结果直收；
  3. 在「收藏」番剧区尚无番剧离线管理入口，在「我的 → 存储管理」中番剧域卡片仍硬编码显示「当前平台版本未注册此域离线引擎 / 在线流缓存」且无定向跳转（`E-3`、`E-20`）；
  4. 音乐模块已存在真实跨领域隐患与主干分叉：`AVMusicPlayerBackend.swift#L448-L485` 的 `nextTrackCommand`/`previousTrackCommand`/`changePlaybackPositionCommand` 缺失 `isExclusiveForegroundActive()` 守卫，进入番剧播放后按耳机切歌或锁屏拖动进度会误唤醒后台音乐（`E-18`）；同时主干 PR #72/#74 新增的 M3 内置 B 站音乐源、`DefaultAudioResolutionPipeline`、`CrossPlatformTrackMatcher` 与发现/搜索分页尚未接入 iOS（`E-14`、`E-15`、`E-24`），且 `MusicViews`/`AnimeViews` 硬编码 `lxScripts.contains { $0.isActive }` 门禁（`E-25`、`E-26`）。
- **环境边界与未覆盖现场（严格区分替代环境、CI 目标环境与真机未测边界）**：
  - **本机替代环境（macOS 26.6.2 arm64 无 Xcode，CommandLineTools + Swift 6.3.3）**：已实测 `KiraIOSCore` 构建/单测、KMP 4 模块 `compileKotlinIosSimulatorArm64`（`E-27`），以及 `Network.framework` 固定 IP TLS SNI（`E-28`）、`AVPlayer` 本地回环多级 AES-128 HLS（`E-29`）、`AVURLAsset.audiovisualTypes()` 与 `.flv`/`.mkv`/`.webm` 拒播（`E-30`）、B 站 `.m4s` 容器/UTI 探针（`E-31`）与 Darwin `URLSession` 显式 `Cookie` 头透传（`E-32`）；
  - **CI 目标环境（GitHub Actions `macos-15` `ios-gate`，iOS 17+ Simulator）**：待实现阶段验证 `AVKit`/`WebKit`/`KiraStreamKit.xcframework` 链接、`WKWebView` 注入/Cookie 同步/释放、Ktor Darwin `PlatformHttpIosTest` 与模拟器 XCTest；
  - **真机未测边界**：物理真机画中画切回桌面悬浮、App 退后台挂起后的 POSIX 监听套接字失效重建、真实 Cloudflare Turnstile 站点桌面 UA 通过率、硬件解码功耗与后台 Jetsam 回收均无法在 Simulator CI 复现，须在交付报告诚实披露。

## 当前实现和替代解释

针对 Stage 2 决定架构成败的 6 项核心边界，逐一对照源码与可证伪实验核实：

1. **受控 `127.0.0.1` 回环代理在 iOS 的 4 项平台硬约束（防 DNS 重绑定、退后台 Socket 失效与 `SIGPIPE`、流式 Range 缓存替代现有 `LruDiskCache`、HLS 分片重写）**：
   - **可推翻条件**：(a) 若 Apple 平台无可行方式在不依赖 `URLSession` DNS Hook 的情况下对固定 IP 发起带正确 TLS SNI 与证书主机名校验的 HTTPS 请求，则无法对标 PR #69 的零 TOCTOU 防 DNS 重绑定；(b) 若 `AVPlayer` 无法经 `127.0.0.1` 回环加载多级 AES-128 HLS，则回环代理方案不成立。
   - **核实与实验结果**：
     - **零 TOCTOU 防 DNS 重绑定**：`URLSession` 确实无 OkHttp `.dns(validator)` 等价 Hook；但 **Probe A（`E-28`）** 在 macOS 26.6.2 实测证实：纯 Swift `KiraIOSCore` 可先经 `getaddrinfo` 解析并通过 `UpstreamAddressValidator`（`E-13`）拦截私有/回环/链路本地/v4-mapped/自身端口 IP，再用 **`Network.framework` `NWConnection` 直连校验后的字面 IP**，配合 `sec_protocol_options_set_tls_server_name(originalHost)` 与 `SecPolicyCreateSSL(true, originalHost)` 证书校验——匹配域名成功返回 `OK:SNI=pinned.kirastream.local`，域名不匹配被拒绝（`-9808`），同时天然支持手动跳重定向、跨域剥离 `Cookie`/`Authorization`、背压读取与客户端断连即刻 `conn.cancel()`。
     - **iOS 退后台挂起与 `SIGPIPE`**：所有监听与客户端 POSIX Socket 必须设 `SO_NOSIGPIPE` 防止对端断连触发 `SIGPIPE` 杀进程；App 从后台回到前台（`scenePhase == .active`）时必须执行回环端口存活探针，若监听套接字已被系统挂起回收，则原子重建 `127.0.0.1:0`、保留现有 `sessionToken` 与有界 4096 LRU `targetRegistry`，并触发活跃播放器按上次进度重建 `AVPlayerItem` URL 恢复续播。
     - **现有 `LruDiskCache` 不能直接承载视频流缓存**：核查 `DomainStorageLayout.swift#L70-L135`（`E-6`）与 `IosStoreAdapters.kt#L395-L426`（`E-17`），Stage 1 的 `LruDiskCache` 在持 `NSLock` 时直接 `Data(contentsOf:)` 整文件读入内存、无 Range 偏移读、无 `Content-Type` 元数据、无活跃文件 Pin 保护，且 `IosDomainStoragePortAdapter.clearTemporaryCache` 恒返 `Cleared`。Stage 2 须在 `KiraIOSCore` 新增文件句柄流式 `StreamingStreamCache`（锁外 `FileHandle`/`pread` 分块 Range 读、单文件缓存上限如 `<= 64 MB` 防大 MP4 占满配额与 OOM、`Content-Type` 元数据、活跃文件引用计数 Pin，清缓存遇活跃文件经 `IosDomainStorageDelegate` 返回 `ClearCacheResult.PartialFailure`）。
     - **多级 AES-128 HLS 与伪装扩展名分片**：**Probe B（`E-29`）** 在 macOS 26.6.2 用真实 `AVPlayer` + `AVPlayerItem` 实测 `127.0.0.1` 回环加载 Master -> Media `.m3u8` + `#EXT-X-KEY:METHOD=AES-128` + 加密 MPEG-TS 分片，成功触发全部 4 层请求并达 `READY loadedSec=1.858 errEvents=0`；纯 MPEG-TS 字节以 `.ts`/`video/mp2t`、`.mp4`/`video/mp4`、`.jpg`/`image/jpeg` 在 macOS 26.6.2 均达 `READY`，但对无 `#EXT-X-MAP` 的未知后缀 HLS 分片统一改写为 `.ts` (`video/mp2t`) 仍比 Desktop `.mp4` 回退更贴合 Apple HLS 规范（另如实标注：在头部插入伪造 PNG/JPEG 字节的强混淆分片属非标准源站边界）。
2. **番剧播放器/画中画与既有音乐播控、锁屏控制中心的真实冲突**：
   - **核实结果（`E-18`、`E-19`）**：
     - 现有 `AVMusicPlayerBackend.swift#L448-L485` 的 `nextTrackCommand`/`previousTrackCommand`/`changePlaybackPositionCommand` 未校验 `isExclusiveForegroundActive()`，`pauseCommand` 亦无条件暂停音乐。Stage 2 必须补齐全部远程播控守卫，并在番剧独占焦点激活/退出时与音乐端清晰交接 `MPNowPlayingInfoCenter` 所有权。
     - **架构选型（`AVPlayerLayer + AVPictureInPictureController` vs `AVPlayerViewController`）**：`AVPlayerViewController` 默认接管 `MPNowPlayingInfoCenter` 且难扩展自定义五档倍速、选集/换源/重试模式与未来弹幕层；选用自定义 `AVPlayerLayer` + `AVPictureInPictureController`，由控制器级强引用管理 PiP 会话：用户开启 PiP 并离开 `AnimePlayerView` 时，`onDisappear` **不得释放** `MediaFocusCoordinator` 独占焦点或销毁 `AVPlayer`，直至 PiP 关闭才按规则释放；并实现 `restoreUserInterfaceForPictureInPictureStopWithCompletionHandler` 回到 `.animePlayer(...)`（同步扩展 `KiraRoute`）。
3. **番剧对称离线持久化、跨语言状态同步与自研 HLS 离线协议矩阵**：
   - **核实结果（`E-5`、`E-6`、`E-8`、`E-11`、`E-16`、`E-20`）**：
     - `SQLiteLocalStore.swift#L278-L302` 的 `offline_downloads` 建表定义已通用化支持 `domainId = "anime"`，**零 SQLite 表结构迁移**；`DomainStorageLayout.offlineDir(domainId: "anime")` 自动设置 `NSURLIsExcludedFromBackupKey`。
     - **跨语言单一事实源**：`IosOfflineDownloadStoreAdapter`（`E-16`）在 Kotlin 内存缓存 `itemsFlow`，仅经其 `upsert`/`deleteById` 才刷新。因此纯 Swift `AnimeOfflineManager` 须通过窄接口 `AnimeOfflineStorePort` 持久化——在 `KiraIOSBridge` 生产装配中桥接至 `IosOfflineDownloadStoreAdapter`（并向 `IosAppFacade` 暴露 `watchAnimeOfflineDownloads`），在 `KiraIOSCore` 脱离 KMP 的纯 Swift 单测中直连 `SQLiteLocalStore`，彻底消除内存快照脱节。
     - **脱离 Media3 后的自研 HLS 离线支持矩阵**：拒绝 `AVAssetDownloadURLSession`（`.movpkg` 不可自由注入单集 `Referer`/`Cookie` 且难与 MP4 统一字节进度），自研纯 Swift `AnimeOfflineManager` 显式覆盖：(1) Master Playlist `#EXT-X-STREAM-INF` 选择最高码率变体；(2) `#EXT-X-MAP` fMP4 初始化分片本地化重写；(3) `#EXT-X-KEY` `METHOD=AES-128` 密钥本地化重写（`METHOD=SAMPLE-AES` / DRM 明确报错拒绝）；(4) `#EXT-X-BYTERANGE` 范围下载展开为独立本地分片；(5) 分片原子落盘（`.part` -> rename）实现按分片断点续传，暂停恢复不重下已完成分片；(6) 仅收敛 `domainId = "anime"` 的冷启状态（绝不误伤 `music`）、删除取消屏障与孤儿分片目录冷启清理；(7) App 重启后若签名 `requestUri` 过期（403/410），按 `AnimeOfflinePayload.ruleName` 反查 `KazumiRuleStore` 重新嗅探 `episodePageUrl`（规则已删则给出明确失败原因）。
4. **`WKWebView` 隐藏嗅探与可见人机验证页的完整闭环与 5 项 iOS 平台约束**：
   - **核实结果（`E-2`、`E-7`、`E-9`、`E-10`、`E-13b`、`E-21`、`E-22`、`E-23`）**：
     - 对照 Android `VerificationDialog.kt#L1-L146`（`E-21`）与 `DetailScreen.kt#L240-L335`（`E-22`），完整闭环不仅包含同步 Cookie，还包含 `sameQueryPage` + `tryParseHarvestedSearch` 的 1200ms DOM 收割直出搜索结果，以及验证成功后对 `verificationUrl` 与 `rule.baseURL` 双写 `recordVerifiedUserAgent`。
     - **5 项 iOS `WKWebView` 约束**：(1) 弱代理包装 `WKScriptMessageHandler` + 显式 `removeScriptMessageHandler` 防循环引用，`WKUserScript(..., forMainFrameOnly: false)` 覆盖播放器 `<iframe>`，桥接改为 `window.webkit.messageHandlers` 并附单会话 nonce 防串集；(2) 隐藏嗅探 `WKWebView` 挂载于活跃 `UIWindow` 层级内的 `1x1`（`alpha = 0.01`、禁用交互）容器防止 WebKit 挂起 `setInterval`，同时设 `mediaTypesRequiringUserActionForPlayback = .all` 与 `allowsInlineMediaPlayback = false` 防止抢占 `AVAudioSession`；(3) 扩展 `ThreadSafeCookieJar`（`E-23`）支持 `secure`/`httpOnly` 字段及结构化 `HTTPCookie` 双向同步（严格保持 `hostOnly`，绝不伪造 `Domain=`），在 `load()` 前全部 `await` `WKHTTPCookieStore.setCookie`，使用 `.default()` `WKWebsiteDataStore` 并在清缓存时提供清理能力；(4) 严格遵循系统 TLS 证书校验，**绝不照搬** Android `WebViewStreamSniffer` 的无条件 `handler.proceed()`；(5) 将 `SniffPriorityCoordinator`（`E-10`）以纯 Swift `actor` 落在 `KiraIOSCore`（不改动 Android `:app`）实现前台播放抢占后台离线嗅探与完整本地单测。
5. **`AVPlayer` 原生容器支持边界与 B 站 DASH fMP4（`.m4s`）及音乐主干分叉成本评估**：
   - **核实与实验结果（`E-14`、`E-15`、`E-16b`、`E-24`..`E-26`、`E-30`..`E-32`）**：
     - **Probe C（`E-30`）** 实测确认 macOS 26.6.2 `AVURLAsset.audiovisualTypes()`/`audiovisualMIMETypes()` 均不含 FLV、MKV/Matroska、WebM，`test.flv`/`test.mkv`/`test.webm` 均报 `-11828 (-12847)`；此外 Apple HLS 规范要求 HEVC 使用 `hvc1`（非 `hev1`）编码标签。
     - **Probe D（`E-31`）** 实测确认：B 站 `sample_bili_fmp4.m4s` 裸 URL 报 `-11828`；而无论经 `127.0.0.1` 回环 `.m4a` (`audio/mp4`) 还是经 `AVAssetResourceLoaderDelegate` 显式设 `contentType = "public.mpeg-4-audio"`，均稳定 `isPlayable=true, durationSec=8.079`；相反，现有 `ProgressiveAudioPolicy.swift#L35-L55` 将 `.m4s` 误判为 `"public.mp3"` 会导致时长错算为 `4.342s`（真实缺陷！）。
     - **Probe E（`E-32`）** 实测确认：`URLSession` 在 `httpShouldSetCookies = false`（`PlatformHttp.ios.kt#L1-L40`）下仍完整透传显式 `Cookie` 请求头且不回写/泄漏服务端 `Set-Cookie`。
     - **音乐主干分叉真实体量**：Android `:app/.../MusicPlaybackController.kt`（1734 行，`E-24`）相较 `:core-music/.../MusicPlaybackController.kt`（769 行，`E-15`）已多出约 965 行（含 `AudioResolutionPipeline`、`CrossPlatformTrackMatcher`、`MusicSourceSession`、`MusicQueueStore`、预解析与替播状态），且 iOS 侧 `MusicViews.swift#L35-L55`（`E-25`）与 `AnimeViews.swift#L680-L710`（`E-26`）硬编码了 `lxScripts.contains { $0.isActive }` 门禁。该体量信息将如实呈现于 Spec `PROPOSAL` 取舍 1，供用户知情决策是否与 Stage 2 番剧闭环一并交付或拆分独立小单。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/ios/Sources/App/AnimeViews.swift#L455-L520|Base|核查番剧详情选集页 Stage 1 占位按钮与单规则预检|L460/L503/L509 显示播放与下载均仅弹 Stage 2 预告 Alert，无选路、无续播回写、无重试模式|
|E-2|源码|apps/ios/Sources/App/AnimeViews.swift#L655-L676|Base|核查番剧规则搜索人机验证错误分支|仅用 `container.rules.first` 预检，L668 命中 `VerificationRequired` 时仅展示暂不支持验证页静态文案|
|E-3|源码|apps/ios/Sources/App/LibraryAndProfileViews.swift#L424-L454|Base|核查存储管理页番剧域存储卡片|L428-L429 硬编码「当前平台版本未注册此域离线引擎/在线流缓存」，无跳转番剧离线入口|
|E-4|源码|apps/ios/project.yml#L1-L81|Base|核查 XcodeGen 配置、Info.plist 与链接框架|已含 `UIBackgroundModes: [audio]` 与 ATS 配置，已链 `AVFoundation`/`MediaPlayer`/`sqlite3`/`xml2`，尚未链 `AVKit.framework` 与 `WebKit.framework`|
|E-5|源码|apps/ios/Packages/KiraIOSCore/Sources/KiraIOSCore/SQLiteLocalStore.swift#L278-L302|Base|核查 `offline_downloads` 实际 `CREATE TABLE` 建表定义|表结构按通用 `domainId`/`groupId`/`itemKey`/`state`/`localRef` 建模，零 schema 迁移即可承载 `anime` 域离线任务|
|E-6|源码|apps/ios/Packages/KiraIOSCore/Sources/KiraIOSCore/DomainStorageLayout.swift#L70-L135|Base|核查 `LruDiskCache` 读写与清理实现|持 `NSLock` 直接 `Data(contentsOf:)` 整文件读入内存，无 Range 读、无 `Content-Type` 元数据、无活跃文件 Pin，不可直接承载大体积视频流缓存|
|E-7|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/KazumiRuleEngine.kt#L110-L355|Base|核查 `:core-anime` 规则搜索、选集提取与 Cookie 契约|具备 `VerificationRequired`、`fetchChapterRoads` 线路选集解析，以及每跳读写 `PlatformCookieStore` 与验证 UA|
|E-8|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/model/AnimeOfflinePayload.kt#L1-L25|Base|核查番剧离线元信息模型|已定义 `@Serializable data class AnimeOfflinePayload` 承载 `bgmId`/`episodeId`/`ruleName`/`episodePageUrl`/`requestUri`/`isHls`/`manifestPath`/`headers`|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L1-L360|Base|核查 Android 嗅探会话隔离、统一 Hook 脚本与防自动播放配置|确立 `ActiveSniffSession` 防串集、`KAZUMI_UNIFIED_HOOK_SCRIPT`（fetch/XHR/Blob/video/MacPlayer/iframe）、`decodeVideoSource` 与 `mediaPlaybackRequiresUserGesture = true`|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/SniffPriorityCoordinator.kt#L1-L69|Base|核查 Android 嗅探优先级抢占契约|位于 Android `:app` 依赖 JVM `AtomicInteger`/`synchronized`，确立前台在线播放优先抢占后台离线嗅探，释放后再恢复|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/AnimeOfflineManager.kt#L140-L581|Base|核查 Android 番剧离线队列、冷启收敛与取消删除屏障核心实现|确立幂等去重、串行后台嗅探、持久化清单、`anime` 专属冷启收敛与删除取消屏障防止僵尸回写|
|E-12|源码|apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/proxy/DesktopLocalMediaProxy.kt#L150-L1182|Base|核查 PR #69 本地回环代理协议与安全实现|确立 `127.0.0.1:0`、256-bit 恒定时间 `sessionToken`、4096 LRU、跨域剥敏感头、递归 `.m3u8` 重写、`realpath` 沙盒、Range 保真与断连取消上游|
|E-13|源码|apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/proxy/UpstreamAddressValidator.kt#L1-L207|Base|核查 PR #69 SSRF 与反 DNS 重绑定地址校验实现|通过 OkHttp `Dns` 在单次解析内拦截 `0/8`、`10/8`、`127/8`、`100.64/10`、`169.254/16`、`172.16/12`、`192.168/16`、IPv6 ULA/链路本地/v4-mapped 与代理自身端口|
|E-14|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosAppFacade.kt#L219-L270|Base|核查 `IosAppFacade` 音乐装配现状|仅挂载 5 个平台目录与 `LxScriptProvider`，未注册 `BilibiliAudioProvider`、未接线 `DefaultAudioResolutionPipeline` 与分页目录|
|E-15|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/playback/MusicPlaybackController.kt#L80-L100|Base|核查 `:core-music` 共享播控器构造函数|769 行共享控制器仍直接接收 `LxScriptProvider`，未接入 PR #72/#74 的 `AudioResolutionPipeline` 与 `CrossPlatformTrackMatcher`|
|E-16|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosStoreAdapters.kt#L46-L97|Base|核查 `IosOfflineDownloadStoreAdapter` 内存快照同步机制|Kotlin 侧维护 `itemsFlow = MutableStateFlow(loadSnapshot())`，仅在调用自身 `upsert`/`deleteById` 时 `refreshLocked()`，Swift 绕过直写 SQLite 会导致状态流脱节|
|E-17|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosStoreAdapters.kt#L395-L426|Base|核查 `IosDomainStoragePortAdapter` 缓存清理返回类型|L411-L415 恒返 `ClearCacheResult.Cleared`，尚未支持 `PartialFailure`（清理活跃流缓存时跳过被 Pin 文件）|
|E-18|源码|apps/ios/Sources/Bridge/AVMusicPlayerBackend.swift#L448-L485|Base|核查全局 `MPRemoteCommandCenter` 注册守卫|真实缺陷：`nextTrackCommand`/`previousTrackCommand`/`changePlaybackPositionCommand` 均缺失 `isExclusiveForegroundActive()` 守卫，`pauseCommand` 亦无条件暂停音乐|
|E-19|源码|apps/ios/Sources/Bridge/KiraIOSContainer.swift#L250-L283|Base|核查 `KiraRoute` 路由枚举|现有路由涵盖音乐播控与番剧详情，尚无 `.animePlayer(...)` 独立路由|
|E-20|源码|apps/ios/Sources/App/LibraryAndProfileViews.swift#L14-L185|Base|核查「收藏」Tab 番剧库页面布局|`animeLibraryContent` 仅展示追番与观看历史，尚无番剧离线任务管理区|
|E-21|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/VerificationDialog.kt#L1-L146|Base|核查 Android 人机验证弹窗完整流程|含可见 WebView 加载、15s 超时、同查询页 `sameQueryPage` + 1200ms DOM 收割 `tryParseHarvestedSearch` 与手动「我已完成，重新检索」兜底|
|E-22|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L240-L335|Base|核查 Android 番剧详情多规则并发预检与验证 UA 双写|进入详情静默并发预检多规则，验证通过后对 `verificationUrl` 与 `rule.baseURL` 双写 `recordVerifiedUserAgent`，并调用 `fetchChapterRoads` 展示选路选集|
|E-23|源码|apps/ios/Packages/KiraIOSCore/Sources/KiraIOSCore/ThreadSafeCookieJar.swift#L120-L185|Base|核查 iOS Cookie 内存镜像模型与解析|现仅解析 `name`/`value`/`domain`/`hostOnly`/`path`/`expiresAt`，缺 `secure`/`httpOnly` 及不破坏 `hostOnly` 的结构化 `HTTPCookie` 双向同步接口|
|E-24|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1-L100|Base|核查 Android `:app` 演进后音乐播控器体量与依赖|总计 1734 行（较 `:core-music` 769 行多约 965 行），包含 `AudioResolutionPipeline`、`CrossPlatformTrackMatcher`、`MusicSourceSession`、`MusicQueueStore` 与替播状态|
|E-25|源码|apps/ios/Sources/App/MusicViews.swift#L35-L55|Base|核查 iOS 音乐首页音源门禁|L43 硬编码 `container.lxScripts.contains(where: { $0.isActive })` 提示未启用洛雪音源|
|E-26|源码|apps/ios/Sources/App/AnimeViews.swift#L680-L710|Base|核查 iOS 番剧关联原声试听门禁|L689 硬编码 `hasActiveMusicSource = container.lxScripts.contains { $0.isActive }`，会误拦 0-脚本 B 站音乐源|
|E-27|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 无 Xcode（CLT + Swift 6.3.3）|运行 `KiraIOSCore` `swift build`/`swift test`（含 CLT rpath）与 4 模块 `compileKotlinIosSimulatorArm64`|`swift build` 0.23s、`swift test` 7/7 在 0.257s 全绿、4 模块 KMP iOS klib 编译 37s 全绿|
|E-28|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 替代环境（Network + Security）|Probe A：用 `NWConnection` 直连 `127.0.0.1` 设 `SNI=pinned.kirastream.local` 并分别按匹配/不匹配主机名做 `SecPolicyCreateSSL` 校验|匹配主机名返回 `OK:SNI=pinned.kirastream.local`；不匹配主机名 `evil.example.com` 被拒（`-9808`）；服务端捕获准确 SNI|
|E-29|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 替代环境（AVPlayer）|Probe B：真实 `AVPlayer` + `AVPlayerItem` 经 `127.0.0.1` 加载多级 AES-128 HLS 及纯 MPEG-TS（`.ts`/`.mp4`/`.jpg`）|全部 4 组均达 `READY status=1 loadedSec=1.858 errEvents=0`，日志证实实际拉取并解密了 `/hls/master.m3u8` -> `sub/media.m3u8` -> `key.bin` + `seg0_enc.ts`|
|E-30|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 替代环境（AVFoundation）|Probe C：查询 `AVURLAsset.audiovisualTypes()`/`audiovisualMIMETypes()` 并加载合成 `test.flv`/`test.mkv`/`test.webm`|UTI 与 MIME 列表均无 FLV/Matroska/WebM；三者均报 `AVFoundationErrorDomain -11828 (-12847) Cannot Open`|
|E-31|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 替代环境（AVFoundation）|Probe D：分别用裸 `.m4s`、回环 `.m4a` (`audio/mp4`)、`AVAssetResourceLoaderDelegate`（`public.mpeg-4-audio` vs `public.mp3`）加载 `sample_bili_fmp4.m4s`|裸 `.m4s` 报 `-11828`；回环 `.m4a` 与 Delegate `public.mpeg-4-audio` 均得准确时长 `8.079s`；Delegate `public.mp3`（现 `ProgressiveAudioPolicy` 缺陷）错算为 `4.342s`|
|E-32|实验|evidence/ios-stage2-audit.txt|macOS 26.6.2 替代环境（URLSession）|Probe E：复现 `PlatformHttp.ios.kt` `httpShouldSetCookies=false` 配置，第 1 次显式带 `Cookie` 请求、服务端返 `Set-Cookie`，第 2 次不带头|服务端依次收到 `['buvid3=test123; SESSDATA=abc', None]`，显式 `Cookie` 完整透传且服务端 `Set-Cookie` 零泄漏|
|E-33|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L130-L155|Base|核查 Android 番剧播放页五档倍速与 5 种重试模式|确立 `[0.75x, 1.0x, 1.25x, 1.5x, 2.0x]` 倍速与 `PlaybackRetryMode`（默认/带播放页 Referer/无 Referer/强制 HLS/直连无缓存）|
|E-34|源码|apps/ios/Packages/KiraIOSCore/Sources/KiraIOSCore/ProgressiveAudioPolicy.swift#L35-L55|Base|核查音乐渐进式音频容器分类逻辑|仅识别 `flac`/`m4a`/`mp4`/`aac`/`wav`/`aiff`，将未知 `.m4s` 错误回退为 `public.mp3`|
|E-35|源码|apps/android/core-common/src/iosMain/kotlin/io/github/red060324/kirastream/core/PlatformHttp.ios.kt#L1-L40|Base|核查 Ktor Darwin `HttpClient` Cookie 与缓存会话配置|已强制 `setHTTPShouldSetCookies(false)`、`NSHTTPCookieAcceptPolicyNever`、`setURLCache(null)`|
|E-36|源码|apps/ios/Packages/KiraIOSCore/Sources/KiraIOSCore/DomainStorageLayout.swift#L230-L275|Base|核查分域离线与流缓存路径策略|`offlineDir(domainId:)` 自动设置 `NSURLIsExcludedFromBackupKey`，`streamCacheDir(domainId:)` 按域物理隔离|
|E-37|源码|apps/ios/Sources/Bridge/KmpPortAdapters.swift#L45-L75|Base|核查 iOS 侧 `PlatformCookieStore` 适配器|`ThreadSafeCookieStoreBridge` 读写线程安全内存镜像 `ThreadSafeCookieJar`，避免后台协程阻塞主线程|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|高可信推断|iOS 番剧在线/离线 HLS+MP4 播放采用 `KiraIOSCore` 内的受控 `127.0.0.1` 回环代理（POSIX 监听设 `SO_NOSIGPIPE` + 退后台重建探测 + `Network.framework` 固定 IP TLS SNI 零 TOCTOU 防 DNS 重绑定 + 新增文件句柄流式 `StreamingStreamCache` 含活跃 Pin），在 macOS 替代环境已验证核心机制，iOS 17+ 模拟器与真机挂起恢复待后续验证|E-4 E-6 E-12 E-13 E-17 E-27 E-28 E-29|已在 macOS 26.6.2 实测 `NWConnection` 固定 IP TLS SNI 与真实 `AVPlayer` 多级 AES-128 HLS；须在实现期经 `macos-15` CI 模拟器 XCTest 验证并如实标注真机退后台挂起边界|是|
|R-2|已验证|番剧播控须采用自定义 `AVPlayerLayer` + `AVPictureInPictureController`（强持有跨页 PiP 生命周期、PiP 期间保持 `MediaFocusCoordinator` 独占焦点、`restoreUserInterface` 恢复至 `.animePlayer`），并必须先修补 `AVMusicPlayerBackend` 现有远程播控焦点拦截漏洞与 `MPNowPlayingInfoCenter` 所有权切换|E-1 E-4 E-18 E-19 E-33|源码已直接证实 `AVMusicPlayerBackend` 远程切歌/拖动进度缺失独占焦点守卫；真实 PiP 切桌面悬浮需标注真机未测边界|是|
|R-3|已验证|番剧对称离线（MP4 断点续传 + 自研 HLS Master/`#EXT-X-MAP`/`AES-128`/`#EXT-X-BYTERANGE`/分片断点/冷启 `anime` 专属收敛与孤儿清理）可零迁移复用 `offline_downloads` 表与免 iCloud 备份目录，但必须经 `AnimeOfflineStorePort` 单一事实源写入 `IosOfflineDownloadStoreAdapter` 防止 Kotlin `itemsFlow` 脱节|E-3 E-5 E-8 E-11 E-16 E-20 E-36|源码已证实 `offline_downloads` 建表通用性与 `IosOfflineDownloadStoreAdapter` 内存快照缓存行为；实现期须覆盖 `SAMPLE-AES` 拒绝、403/410 重嗅探与取消删除屏障单测|是|
|R-4|高可信推断|`WKWebView` 隐藏嗅探与可见人机验证页须覆盖弱代理消息桥、`forMainFrameOnly: false`、`1x1` 窗口挂载防节流、`mediaTypesRequiringUserActionForPlayback = .all`、保持 `hostOnly` 的结构化 `HTTPCookie` 双向同步、`sameQueryPage` DOM 收割、严格系统 TLS 校验及 `SniffPriorityCoordinator` 前台抢占|E-2 E-7 E-9 E-10 E-21 E-22 E-23 E-37|上述机制已对照 Android 实现与 iOS WebKit 契约核实；实际 `WKWebView` 注入/Cookie 同步/释放无泄漏须经 `macos-15` CI 模拟器 XCTest 验证，真实 Turnstile 站点通过率属真机未知项|是|
|R-5|高可信推断|原生 `AVPlayer` 不支持 `.flv`/`.mkv`/`.webm` 容器（且 HEVC HLS 要求 `hvc1` 标签），在 macOS 26.6.2 AVFoundation 已实测证实，iOS 17+ 目标环境同属苹果 CoreMedia 栈；是否维持零第三方解码器并对不支持容器提示换源，属产品取舍须交用户 `PROPOSAL` 拍板|E-30 E-33|已在 macOS 实测 `AVURLAsset.audiovisualTypes()` 与 `.flv`/`.mkv`/`.webm` 均报 `-11828`；实现期须在 `macos-15` CI 补充容器判别单测|是|
|R-6|高可信推断|B 站 DASH fMP4（`.m4s`）在 macOS 26.6.2 AVFoundation 经回环 `.m4a` 或 `AVAssetResourceLoaderDelegate` `public.mpeg-4-audio` 均可准确播放（`8.079s`），且 Darwin `URLSession` 在 `httpShouldSetCookies=false` 下可透传显式 `Cookie` 头；但 `:core-music` 与 Android `:app` 音乐播控器已分叉约 965 行且存在 UI 门禁硬编码，是否将音乐 M3/分页/跨源同步纳入本次 Stage 2 还是拆独立小单，属产品取舍须交用户 `PROPOSAL` 拍板|E-14 E-15 E-24 E-25 E-26 E-31 E-32 E-34 E-35|已证伪“必须引入 FFmpeg 才能播 B 站音频”假设并定位 `ProgressiveAudioPolicy` `.m4s -> public.mp3` 错算时长缺陷；无论音乐同步是否纳入本次，建议独立评估该真实缺陷修复边界并由用户拍板取舍 1|是|

## 选择与限制

1. **媒体传输层方案对比（纯 Swift 回环代理 + `Network.framework` vs `AVAssetResourceLoaderDelegate`）**：
   - 采用 `KiraIOSCore` 内的受控 `127.0.0.1` 回环 HTTP 206 + HLS `.m3u8` 代理 + `Network.framework` 固定 IP TLS SNI 上游 + 文件句柄流式 `StreamingStreamCache`（支持活跃文件 Pin -> `ClearCacheResult.PartialFailure`）+ `SO_NOSIGPIPE` 与回前台 Socket 存活探针重建。
   - 拒绝用 `AVAssetResourceLoaderDelegate` 承接多级自定义头 HLS 与本地离线 HLS 目录回放（Apple 官方不保证子清单重定向/本地目录稳定性且无法脱离 `AVFoundation` 独立单测）。
2. **番剧离线存储方案对比（自研纯 Swift MP4+HLS 引擎 vs `AVAssetDownloadURLSession`）**：
   - 拒绝 `AVAssetDownloadURLSession`（`.movpkg` 专有格式无法自由注入单集 `Referer`/`Cookie`、无法与 MP4 统一断点与字节进度对齐）。
   - 采用 `KiraIOSCore` 内的对称 `AnimeOfflineManager` + `AnimeOfflineStorePort` 单一事实源桥接，完整定义 HLS 支持矩阵（Master / `#EXT-X-MAP` / `AES-128` / `#EXT-X-BYTERANGE` / 分片断点 / `SAMPLE-AES` 显式报错）。
3. **番剧视频播控架构对比（`AVPlayerLayer + AVPictureInPictureController` vs `AVPlayerViewController`）**：
   - 选用自定义 `AVPlayerLayer` + `AVPictureInPictureController`，避免 `AVPlayerViewController` 强抢 `MPNowPlayingInfoCenter` 并完整支持五档倍速、选集/换源/5 种 `PlaybackRetryMode`、PiP 跨页强持有与后续弹幕叠加扩展。
4. **待用户于 Spec 草稿阶段拍板的产品取舍（均作为中性 `PROPOSAL`，绝不偷渡为已授权 `USER`）**：
   - **取舍 1（音乐主干同步，含约 965 行播控器分叉与 UI 门禁改造成本）**：在 Stage 2 专注交付 4 项番剧核心闭环（将 PR #72/#74 音乐 M3 B 站源/分页/跨源同步拆为独立 Stage 2.5 小单），还是将音乐主干同步一并纳入 Stage 2；
   - **取舍 2（视频解码器边界）**：维持纯原生 `AVPlayer`（支持 HLS/MP4/HEVC `hvc1`，对 `.flv`/`.mkv`/`.webm` 与 `SAMPLE-AES` 给出明确换源提示，零第三方二进制体积与许可风险），还是引入第三方解码库；
   - **取舍 3（番剧弹幕）**：延续 Stage 1 约定本次先不含弹幕画布/一起看（专注播控/画中画/离线/嗅探闭环），还是同步纳入只读弹幕。
5. **已知限制与未覆盖边界**：
   - iOS 无 Android 前台 `dataSync` 无限后台下载权限：无音频退后台时系统会挂起网络任务，需优雅落盘 `PAUSED` 保留 MP4 字节/HLS 分片断点，回前台一键续传；
   - 物理真机画中画切桌面、退后台挂起后 POSIX 监听套接字失效重建、真实 Cloudflare Turnstile 站点桌面 UA 通过率、伪装 PNG 头部强混淆分片与后台 Jetsam 内存回收均不在 Simulator CI 覆盖范围内，须在交付报告如实披露；
   - 本次不修改 Go 后端 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types`、Android Room `schemas/2.json`、Android `:app` 业务代码与既有 Android 发版流程。
