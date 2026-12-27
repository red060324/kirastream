# 实施选择

## 现状和证据

本方案严格承接已通过独立复核的 [research.md](research.md)（`R-1`..`R-6`，`Research-Digest: 060646bd37b023be3934653805f6cb7bb3ef1018311f21cfcbc6cf5a494aeaab`）与已通过独立盲审及对照复核的范围表（`Scope-Digest: 2e542a3a6cb3e0bdb62f18841dfce6bd9675e24d673476e74c4eb70f5c8a0bf3`；注：`research.md` 早先提及的 `#EXT-X-BYTERANGE` 已在范围复核 `REV-13` 收窄为明确可读报错拒接）：

- **可直接复用（零迁移/零破坏）**：
  - `SQLiteLocalStore.swift#L278-L302` 的 `offline_downloads` 建表定义已通用支持 `domainId = "anime"`，**零 SQLite 表结构迁移**（`R-3`）；
  - `DomainStorageLayout.swift#L230-L275` 已提供 `offlineDir(domainId: "anime")`（自动设 `NSURLIsExcludedFromBackupKey`）与 `streamCacheDir(domainId: "anime")`；
  - `:core-anime` `commonMain` 已具备 `KazumiRuleEngine`（含 `VerificationRequired`、`fetchChapterRoads`、`tryParseHarvestedSearch`、`PlatformCookieStore`）、`M3u8LocalRewriter`、`SniffedMediaStream`、`CandidateResult`、`AnimeOfflinePayload` 与 `LocalLibraryStore.recordWatchProgress`（注意：`LocalLibraryStore.kt#L90-L127` 按 `bgmId` 仅保留单条最新 `LocalWatchRecord`，续播恢复须校验 `record.episodeIndex == targetEpisodeIndex`）；
  - `:core-common` 与 `:core-music` 已具备 `MediaFocusCoordinator`、`OfflineDownloadStore`、`OfflineDownloadItem`、`DownloadStatePolicy`、`DomainStoragePort`（`ClearCacheResult.PartialFailure(freedBytes, remainingBytes, reason)`）与 `MiniPlayerVisibilityPolicy`（`isForceHiddenRoute` 识别 `"player/"` 前缀）。
- **必须修补或替换的既有冲突**：
  1. `AVMusicPlayerBackend.swift#L93-L99,L121-L227,L291,L448-L525`（`R-2`）：不仅 `MPRemoteCommandCenter` 的 `nextTrack`/`previousTrack`/`changePlaybackPosition`/`pause` 缺少独占焦点守卫，且 `artworkTask` 异步完成、`setPlayWhenReady(false)`、`updateNowPlayingPlaybackRate`/`Elapsed` 及中断回调均未守卫 `!isExclusiveForegroundActive()`，会导致异步覆写番剧锁屏信息；此外 `MPRemoteCommandCenter.shared()` 为进程全局单例且现有代码从未 `removeTarget`，双端直接挂 target 会产生冲突与测试泄漏。
  2. `DomainStorageLayout.swift#L70-L135,L298-L370` 与 `IosStoreAdapters.kt#L394-L426`（`R-1`）：现有 `LruDiskCache` 整文件读内存且无活跃 Pin；且 `DomainStorageLayout` 的配额与清理直连内部 `LruDiskCache` 映射，若不统一分派会绕过 `StreamingStreamCache` 的 Pin 误删在播文件；`IosDomainStoragePortAdapter.clearTemporaryCache` 恒返 `Cleared`，须升级透传完整 `PartialFailure(freedBytes, remainingBytes, reason)`。
  3. `IosStoreAdapters.kt#L46-L97`（`R-3`）：`IosOfflineDownloadStoreAdapter` 在 Kotlin 内存维护 `itemsFlow` 且无 `loadAll`；其 `suspend` 方法未标 `@Throws` 在 Swift 调用一旦抛异常会 `SIGABRT`。须新增同步 `PlatformLock` 保护的纯 `String` JSON 单一事实源方法（冷启按域隔离收敛参考 `MusicOfflineManager.kt#L73-L102` 先例）。
  4. `Resolution.kt#L8` vs `AnimeViews.swift#L667`、`KiraIOSContainer.swift#L111`、`ThreadSafeCookieJar.swift#L120-L185`（`R-4`）：Stage 1 按字符串匹配 `"人机验证"` 永远无法命中 `VerificationRequired("需要网站验证")`；`cookieStore` 在容器构造后未作为共享属性持有；`ThreadSafeCookieJar` 丢失无值标志 `Secure`/`HttpOnly` 且 `loadCookieHeader` 未校验 `https://` 边界；Android `WebViewStreamSniffer.kt#L376-L382` 的无条件 `handler.proceed()` 在 iOS 严禁照搬。
  5. `KiraRootTabView.swift#L8-L66`、`LibraryAndProfileViews.swift#L100-L127,L357,L379-L454`、`apps/ios/project.yml#L1-L81`：4 个 Tab 持有独立无绑定 `NavigationStack`，`currentRoute` 仅被动跟踪；`animeLibraryContent` 空追番时整页返空态会遮挡离线番剧（观看历史位于 `ProfileView#L357`）；`StorageSettingsView` 缺少双域统一「管理离线」跳转；`project.yml` 尚未链接 `AVKit`/`WebKit`/`Network`/`Security`。
- **隔离的旧行为**：Stage 1 音乐播控、三类歌单、洛雪脚本/推荐仓库/测活、音乐离线、番剧浏览与关联 OP/ED/OST 试听均保持原路径零破坏；未获批准的 `I-8`（主干 PR #72/#74 音乐同步）与 `I-9`（第三方解码器）保持隔离不实施。

## 最小替代与推荐

按 `Contract -> Core Engine/Domain -> Adapter -> UI Wiring` 严格分层落地（遵循 `kirastream-kmp-architecture` 与 T04 克制，不新建 Gradle 模块、不引入第三方 Swift 包）：

1. **`:shared-ios` 最小薄桥接契约补齐（对应 `AC-4`/`AC-6`，保持 Ubuntu 配置期零报错）**：
   - **`IosOfflineDownloadStoreAdapter` 同步纯 String JSON 接口**：新增受 `PlatformLock` 保护的 `loadItemsJson(domainId: String?): String`、`findItemJsonById(id: String): String?`、`upsertItemJson(itemJson: String)`（校验/解码 -> 调 `delegate.upsertItemJson` -> `refreshLocked()`）与 `deleteByIdSync(id: String)`（调 `delegate.deleteById` -> `refreshLocked()`），彻底规避 Kotlin无 `@Throws` `suspend` 互操作 `SIGABRT` 与 `DomainId` 装箱问题，并经 `IosAppFacade` 暴露 `watchAnimeOfflineDownloads`、`loadOfflineItemsJson`/`findOfflineItemJson`/`upsertOfflineItemJson`/`deleteOfflineItemSync` 及按 `ruleName` 查找规则辅助方法。
   - **`IosDomainStorageDelegate` 完整 `PartialFailure` 透传**：新增 `clearTemporaryCacheResultJson(domainId: String, tierName: String): String`（JSON 含 `status`, `freedBytes`, `remainingBytes`, `reason`），由 `IosDomainStoragePortAdapter.clearTemporaryCache` 准确映射为 `ClearCacheResult.Cleared(freedBytes)` 或 `ClearCacheResult.PartialFailure(freedBytes, remainingBytes, reason)`（与 `:core-common` `DomainStoragePort.kt#L10-L14` 字段 1:1 对齐）。
   - **类型化验证与规则辅助**：在 `IosAppFacade` 暴露 `searchRuleCandidatesResult(rule, keyword)`（类型化区分命中 / `VerificationRequired` / 普通错误，彻底修复 Stage 1 字符串漏匹配缺陷）、`buildVerificationTargetUrl(rule, keyword)`、`canAutoHarvestVerification(rule)`、`isSameQueryPage(expected, actual)`、`tryParseHarvestedSearch(rule, html)`、`resolveUserAgentFor(rule, url)`、`recordVerifiedUserAgent(url, userAgent)`。

2. **受控 `127.0.0.1` 本地回环流媒体代理与 `StreamingStreamCache`（`KiraIOSCore`，零 UIKit/AVKit/WebKit/SwiftUI 依赖，对应 `AC-2`）**：
   - **监听、背压与断连模型（`LocalMediaProxyServer.swift`）**：
     - 仅绑定 `127.0.0.1:0`（POSIX BSD Socket），对监听及所有已接受客户端套接字设置 `SO_NOSIGPIPE = 1`；
     - 启动生成 256-bit `SecRandomCopyBytes` `sessionToken`（URL 格式 `/stream/<token>/<mediaId>.<ext>`），路径使用恒定时间字节比较校验，失败返 `403`；
     - 有界 `4096`（构造可配便于单测）LRU `targetRegistry`（支持 `RemoteTarget` 与 `LocalFileTarget(allowRemoteChildUris: Bool)`）；本地文件经 `realpath` 严格校验落在 `allowedLocalRoots`（含 `offline/anime/` 与临时 POST/Blob 嗅探清单目录）；纯离线文件强制 `allowRemoteChildUris = false` 物理杜绝回退联网；
     - **拉取式背压与兼容 HTTP/1.1 半关闭的 500ms 断连取消**：每连接采用拉取式 `32 KB` 分块转发（完整写出当前块到客户端套接字后才向 `NWConnection` 发起下一次 `receive`，暂停播放绝不无限囤积内存）；并发使用非阻塞 `poll`/`DispatchSource` 监控客户端套接字异常（区分 `POLLERR`/`RST`/`EPIPE` 异常断连与合法 HTTP/1.1 半关闭 `shutdown(SHUT_WR)` 的 `recv() == 0`——半关闭继续完整传输，真正异常断连在 `<= 500ms` 内调用 `nwConnection.cancel()` 并递减 `activeUpstreamCount` 至 `0`）；
     - **回前台真实回环探活与动态端口重建**：`ensureAliveOrRebind() -> RebindResult` 通过真实非阻塞 `connect(127.0.0.1:<port>)` 检测监听套接字是否存活；若已被系统挂起回收，安全关闭旧监听 FD 与旧 accept 循环、原子重绑新 `127.0.0.1:0` 端口并完整保留 `sessionToken` 与 `targetRegistry`；`UpstreamAddressValidator.proxyPortProvider` 与 `rewriteM3u8Playlist` 均动态读取最新 `port`（绝不将 `.m3u8` 缓存进 `StreamingStreamCache`），并回调活跃视频控制器以 `(mediaId, ext)` 重建新端口 URL 续播。
   - **零 TOCTOU 防 DNS 重绑定 HTTP/1.1 上游客户端（`PinnedIpHttpClient.swift` + `UpstreamAddressValidator.swift`，对应 `R-1` 与 `REV-11`）**：
     - 先经 `getaddrinfo` 解析目标主机并校验返回的**全部** IP 地址（拦截 `0/8`、`10/8`、`127/8`、`100.64/10`、`169.254/16`、`172.16/12`、`192.168/16`、多播/保留段、IPv6 loopback/ULA/link-local/v4-mapped、运营商 NAT64 `64:ff9b::/96` 内嵌 IPv4 与代理自身端口；单测可注入测试校验器访问本地 mock，生产路径零绕过）；
     - 经 `Network.framework` `NWConnection` 直连校验通过的**字面 IP**，HTTPS 设 `sec_protocol_options_set_tls_server_name(originalHost)`、ALPN `sec_protocol_options_add_tls_application_protocol(opts, "http/1.1")` 及 `sec_protocol_options_set_verify_block`（生产强制使用**系统默认信任锚** + `SecPolicyCreateSSL(true, originalHost)`，仅单测可注入测试锚）；
     - 手写 HTTP/1.1 协议严格守卫：`Host` 头填 `originalHost`（非默认端口含 `:port`）、拒绝路径/头 `\r`/`\n` 防 CRLF 注入、强制 `Accept-Encoding: identity`、跳过 `1xx` 响应、拒收冲突 `Content-Length`、完整解码带 extension/trailer 与截断 EOF 检测的 `Transfer-Encoding: chunked`；手动跟跳最多 5 跳 `301/302/303/307/308`（每跳重跑地址校验；发生跨源 `scheme/host/port` 含同主机跨端口或 `https -> http` 时永久置位粘性 `crossOrigin`，按大小写不敏感彻底剥离 `Cookie` 与 `Authorization`）。
   - **递归 `.m3u8` 重写与 Range 保真**：
     - 清单响应严格 `<= 2 MB`（超限返 `502`）；递归重写所有媒体分片行及 `#EXT-X-KEY`、`#EXT-X-MAP`、`#EXT-X-MEDIA` 等标签中的 `URI="..."`（支持相对路径 `../`、根相对 `/` 与协议相对 `//`）；跨源子 URI 剥离敏头；媒体清单不含 `#EXT-X-MAP` 且分片扩展名未知/伪装（如 `.jpg`/`.png`/无后缀）规范为 `.ts`（`video/mp2t`），含 `#EXT-X-MAP` 的 `.m4s` 分片保留 `.m4s`；
     - 忠实透传 `HEAD`、`200 OK`、`206 Partial Content`、`416 Range Not Satisfiable`，绝不伪造 `206`，且绝不将 `Range: bytes=0-1` 探测响应写入全量缓存。
   - **文件句柄流式 `StreamingStreamCache.swift` 与 `DomainStorageLayout` 统一分派**：
     - 落盘于 `DomainStorageLayout.streamCacheDir(domainId: "anime")`；读路径采用锁外 `FileHandle`/`pread` 分块（单块 `<= 64 KB`），写路径同样经 `FileHandle` 流式写入 `.tmp` 完成后原子重命名（错误/断连即删 `.tmp`，绝不在内存攒齐 `64 MB` `Data`）；单文件缓存上限 `64 MB`（超限大 MP4 走直通防 OOM）；
     - 维护活跃文件引用计数 Pin 表；在 `DomainStorageLayout` 统一按 `domainId` 分派流缓存引擎（`"anime"` -> `StreamingStreamCache`，`"music"` -> 既有 `LruDiskCache`），使 `updateStreamQuotaBytes`、LRU 驱逐与清理均成对跳过被 Pin 的 `.bin` + `.meta`；保留 Stage 1 `clearTemporaryCache(...) throws -> Int64` 签名兼容并新增 `clearTemporaryCacheDetailed(...) throws -> ClearCacheOutcome(freedBytes, remainingBytes, skippedCount, reason)` 供 `IosDomainStorageDelegate` 序列化。

3. **番剧对称离线下载引擎与纯离线优先播放（`KiraIOSCore` + `KiraIOSBridge`，对应 `AC-4`）**：
   - **`AnimeOfflineStorePort` 单一事实源**：在 `KiraIOSCore` 定义同步窄协议 `AnimeOfflineStorePort`（`loadAll(domainId:)`, `findById(_:)`, `upsert(_:)`, `deleteById(_:)`），生产期由 `KiraIOSBridge.AnimeOfflineStoreBridge` 转发至 `IosAppFacade` 新增同步 JSON 方法（写入自动刷新 `IosOfflineDownloadStoreAdapter.itemsFlow`），本机 `KiraIOSCoreTests` 直连 `SQLiteLocalStore`；字节进度持久化按 `>= 350ms` 节流（对齐 `MusicOfflineManager.kt#L55`），状态跃迁立即落盘。
   - **防重入串行 `SniffPriorityCoordinator.swift`**：在 `KiraIOSCore` 以显式 FIFO `CheckedContinuation` 互斥队列 + 可取消的后台 `Task` 句柄封装（规避 Swift `actor` `await` 重入竞态），保证前台播放嗅探立即取消后台离线嗅探并将受让项让回 `QUEUED`，前台释放后再唤醒后台队列。
   - **对称 `AnimeOfflineManager.swift`**：
     - 全部写操作（`enqueue`/`pause`/`resume`/`retry`/`remove`）先经一次性串行 `ensureReconciled()` 栅栏（仅将 `domainId == "anime"` 的僵尸 `RESOLVING`/`DOWNLOADING` 收敛为 `PAUSED` 并清理无对应记录的番剧孤儿目录，绝不碰 `music` 行或文件）；
     - 相对路径存储契约：`AnimeOfflinePayload.manifestPath`（覆盖 HLS `index.m3u8` 与 MP4 `media.mp4`）严格保存相对于 `DomainStorageLayout.offlineDir(domainId: "anime")` 的**纯相对路径**，运行时动态拼接并校验沙盒边界，彻底免疫 iOS App 升级容器 `<UUID>` 漂移；
     - 全部离线 HTTP 请求统一复用 `PinnedIpHttpClient`（反 SSRF + 粘性跨源剥敏头）；单集与批量入队幂等去重、单集失败不阻断同批他集、取消删除屏障（`cancelledIds` + 等待活动任务退出）杜绝僵尸回写；
     - **MP4 通路**：`.part` 断点续传，严格校验 `206 Content-Range` 起点/总长（错位拒收）、`200 OK` 截断 `.part` 从 0 重写、提前 EOF 拒落 `COMPLETED`，校验字节完整后原子重命名为 `media.mp4`；
     - **主流 HLS 通路**：同时支持远程 URL 与 POST/Blob 嗅探落盘的本地 `file:///` `.m3u8` 输入；遇 Master Playlist 选最高 `BANDWIDTH` 合法变体；解析媒体清单时明确拒接 `METHOD=SAMPLE-AES`/FairPlay DRM、分离音轨 `#EXT-X-MEDIA:TYPE=AUDIO,...,URI="..."` 及 `#EXT-X-BYTERANGE`（落盘 `FAILED` 并给可读原因）；下载 `#EXT-X-MAP`、`METHOD=AES-128` 密钥（写为相对 `key_<n>.bin`）与逐个分片（`seg_<06d>.ts/.m4s` 经 `.part` 原子落盘实现分片级断点续传），最终原子写出相对路径 `index.m3u8`（**原样保留 `#EXT-X-MEDIA-SEQUENCE`、`#EXT-X-VERSION`、`#EXT-X-DISCONTINUITY` 与 `IV=`**，零 `http(s)://`）；
     - **有界过期重嗅探与断网损坏校验**：冷启重启后对 `requestUri` 为空项或续传遇 `403`/`410` 时按 `payload.ruleName` 反查规则重嗅探 `episodePageUrl`，单次尝试严格有界 `maxReSniffCount = 1` 防止 403 死循环（规则已删或二次 403 明确落盘 `FAILED`）；离线起播前校验主文件及 `index.m3u8` 引用的全部相对密钥/初始化分片/媒体分片均存在且非空，缺失或损坏直接弹出离线专属恢复提示（提供重新下载、删除该离线记录、关闭），零嗅探、零在线回退。

4. **`WKWebView` 隐藏嗅探与可见人工站点验证（`KiraIOSBridge` + `KiraIOSCore`，对应 `AC-3`）**：
   - **`ThreadSafeCookieJar.swift` 结构化升级**：在 `KiraIOSContainer` 显式持有单一 `public let cookieJar: ThreadSafeCookieJar` 共享注入 `ThreadSafeCookieStoreBridge`、`WebKitCookieMirror` 与 `WKWebViewStreamSniffer`；`StoredCookie` 增 `secure`/`httpOnly`，`parseSetCookie` 正确解析无值 `Secure`/`HttpOnly` 标志，`loadCookieHeader` 强验 `cookie.secure => scheme == "https"`；
   - **`WebKitCookieMirror.swift`（`@MainActor`）**：向 `WKWebsiteDataStore.default().httpCookieStore` 写入前，将每条 `StoredCookie` 序列化为标准 RFC 6265 `Set-Cookie`（`hostOnly == true` 省略 `Domain=`、`hostOnly == false` 带 `Domain=`、按需附 `; Secure` / `; HttpOnly`）并交由 `HTTPCookie.cookies(withResponseHeaderFields:for:)` 生成原生 `HTTPCookie` 逐条 `await setCookie` 后再 `load()`；读回时 `await getAllCookies()` 提取 `isHTTPOnly`/`isSecure`/`domain` 是否带前导点精准写回 `ThreadSafeCookieJar`，后台 Ktor 协程只读内存镜像零死锁；
   - **`WKWebViewStreamSniffer.swift`**：复用 `KiraIOSCore` 纯 Swift `VideoSourceUrlDecoder`（`decodeVideoSource` + 广告过滤）；每会话独立 `sessionNonce` + 弱代理 `WeakScriptMessageHandler` + 锁保护的“最多 resume 一次” continuation 封装（防 `SWIFT TASK CONTINUATION MISUSE`）；`WKUserScript(..., atDocumentStart, forMainFrameOnly: false)` 注入主文档与 `<iframe>`；挂载于活跃 `UIWindow` 内 `1x1`（`alpha = 0.01`, `isUserInteractionEnabled = false`），设 `mediaTypesRequiringUserActionForPlayback = .all` 与 `allowsInlineMediaPlayback = false`；超时（15s）、命中、切集或取消即刻 `stopLoading()`、`removeScriptMessageHandler`、清空 delegate、移出父视图并置空；严格遵循系统 TLS 校验（绝不 `.useCredential` 绕过）；
   - **`SiteVerificationSheet.swift`**：展示可见 `WKWebView`（**零 `WKUserScript`、零嗅探消息桥**，严禁自动绕过验证码），加载前同步 Cookie 并注入 `resolveUserAgentFor(rule, targetUrl)`；15s 加载超时可重试；GET 且 `isSameQueryPage` 时 1200ms 轮询轻量读 HTML（`<= 512 KB`）交 `tryParseHarvestedSearch` 解析（挑战/空白/异词页不误触，首次命中置 `hasCommitted = true` 仅应用一次）；POST/API 或未自动命中提供「我已完成，重新检索」；无论自动还是手动提交，均遵循严格异步屏障——先 `await cookieMirror.syncFromWebKit()` + 双写 `recordVerifiedUserAgent(verificationUrl)` 与 `recordVerifiedUserAgent(rule.baseURL)`，校验 `sessionGeneration` 未变后再回调；取消、手势下滑关闭（`onDisappear`）、超时或切番均立即递增代数并彻底销毁 `WKWebView`。

5. **番剧原生视频播控、画中画、根级托管与音乐锁屏互斥修补（`KiraIOSBridge` + `KiraStreamIOS`，对应 `AC-1`/`AC-5`/`AC-6`）**：
   - **单一进程级 `MediaRemoteCommandRouter` + `AVMusicPlayerBackend` 全路径守卫（`AC-5`）**：
     - `MediaRemoteCommandRouter` 统一向 `MPRemoteCommandCenter.shared()` 注册全部 6 类命令并保存 target token（`deinit`/`teardown` 显式 `removeTarget` 防测试残留泄漏），按 `isExclusiveForegroundActive()` 分发至当前活跃拥有者（番剧或音乐）；
     - `AVMusicPlayerBackend` 的**全部** `MPNowPlayingInfoCenter` 写路径（`updateNowPlayingMetadata`、异步 `artworkTask` 回调、`setPlayWhenReady(false)`、`updateNowPlayingPlaybackRate`/`Elapsed`、中断与拔耳机回调、非独占外 `stopAndClear`）统一加 `guard !isExclusiveForegroundActive() else { return }` 守卫。
   - **根级全屏呈现 + `AnimePlayerController`（`AC-1`）**：
     - `KiraRoute.animePlayer(AnimePlaybackLaunchPayload).policyRouteKey` 严格定为 `"player/\(payload.bgmId)"`，零改动复用 `MiniPlayerVisibilityPolicy.isForceHiddenRoute`；
     - `KiraRootTabView` 根层级以单一互斥全屏呈现枚举（`enum PresentedFullScreenMedia { case music; case anime(AnimePlaybackLaunchPayload) }`）承载 `.fullScreenCover`，避免双 `.fullScreenCover` 冲突，使详情选集、收藏离线及任意 Tab 下 PiP `restoreUserInterfaceForPictureInPictureStopWithCompletionHandler` 均可确定性恢复并回调 `completionHandler(true)`；
     - `AnimePlayerController` 拥有并强持有单一 `AVPlayer` + 单一 `AVPlayerLayer` + `AVPictureInPictureController`，SwiftUI `UIViewRepresentable` 仅挂/卸图层不销毁；倍速调节统一写 `player.defaultRate = selectedRate`（仅在播放中同步设 `player.rate = selectedRate`，暂停态切倍速绝不自动续播）；切番复用唯一控制器并刷新会话 `ownerId`/代数防止旧会话释放误释新会话焦点；续播恢复前强制校验 `record.episodeIndex == targetEpisodeIndex`，待恢复 `seek` `finished == true` 且代数未变后才解除写回锁（定时 10s 及暂停/切集/退出写回 `LocalLibraryStore.recordWatchProgress`）；PiP 期间切音乐 Tab 点歌给出轻量 toast 提示「画中画播放中，请先关闭画中画」而不改动 `MusicPlaybackController` 拒播契约；
     - `AnimePlaybackPolicy.swift`（`KiraIOSCore`）：集中实现五档倍速、`.flv`/`.mkv`/`.webm` 扩展名与无后缀不支持 MIME 及 `-11828` 换源分类、以及续播就绪写回判定纯函数。
   - **选集、收藏与存储管理接线（`AC-6`）**：
     - `AnimeViews` 选集页移除全部 Stage 1 占位 Alert：支持无规则引导、多规则搜索/候选切换、`fetchChapterRoads` 线路加载与重试、类型化 `VerificationRequired` 拉起 `SiteVerificationSheet`、单集「播放」与单集/批量「下载」；**无论是否断网或有无规则，均将 `container.animeOfflineDownloads` 中该 `bgmId` 已完成项按 `episodeId`/`episodeIndex` 合并展示，保障断网纯离线直播入口可达**；
     - `LibraryHubView.animeLibraryContent` 升级为「追番收藏」+「离线番剧」双 Section 列表（空追番不遮挡离线番剧）；`KiraIOSContainer.openOfflineDownloads(domain:)` 统一服务「存储管理」番剧与音乐双域「管理离线」跳转而不破坏上下文记忆；`StorageSettingsView` 番剧卡接入真实离线/流缓存体积、`StreamCacheQuotaPresets`（`128 MB–1 GB`，默认 `256 MB`）、流式清缓存（含 `PartialFailure` 清晰提示）与定向跳转；
     - `apps/ios/project.yml` 显式链接 `AVKit.framework`、`WebKit.framework`、`Network.framework`、`Security.framework`。

## 约束与清理

- **跨端契约与零变更红线**：不修改 `services/api`、`docs/api/openapi.yaml`、`packages/shared-types`、Android Room `schemas/2.json`、Android `:app` 与 Desktop 业务代码；SQLite `offline_downloads` 零表结构迁移；Redis / Go WS / Electron IPC 均不适用（本次纯客户端 iOS 路径）。
- **模块与边界纪律**：`:core-common` 全源集零业务域污染；`:core-anime` 与 `:core-music` 零互依；`:shared-ios` 仅新增同步 JSON 离线桥、类型化验证辅助与 `PartialFailure` 透传，不含领域逻辑复制、在 Ubuntu 非 macOS Gradle 配置期零报错；`KiraIOSCore` 扩展边界扫描禁止 `import UIKit`、`import KiraStreamKit`、`AVAudioSession`、`import AVKit`、`import WebKit`、`import SwiftUI`、`WKWebView`、`AVPictureInPictureController`；`check_kmp_boundaries.sh` 与各 `@Serializable` 模块 `consumer-rules.pro` 保持全绿。
- **资源生命周期与防泄漏清单**：
  - 本地回环代理：每连接拉取式 32 KB 背压、兼容 HTTP/1.1 半关闭、异常断连 500ms 内取消 `NWConnection` 并归零 `activeUpstreamCount`、全套接字 `SO_NOSIGPIPE`、关闭代理与重绑均安全关闭旧 FD 与 accept 循环；
  - `StreamingStreamCache`：读分块 `<= 64 KB`、写流式 `.tmp`、单文件上限 `64 MB`、`defer` 关闭 FD、活跃 Pin 在播放器切集/错误/销毁时必释放；
  - `WKWebView`（隐藏嗅探 & 可见验证页）：弱代理消息处理器、锁保护一次 resume continuation、显式 `removeScriptMessageHandler` + `stopLoading()` + 移出视图、严格系统 TLS 校验、可见验证页零注入脚本与下滑关闭等同取消；
  - `AVPlayer` / `AVPlayerLayer` / `AVPictureInPictureController` / `MediaRemoteCommandRouter`：释放时间观察器与 KVO、`deinit` 显式 `removeTarget`、PiP 活跃期间保对象与独占焦点、真正退出清 `currentItem`、清番剧锁屏信息并释放独占焦点；
  - 离线下载引擎：`ensureReconciled()` 一次性冷启栅栏、`cancelledIds` 取消删除屏障、双域冷启双向隔离、相对 `manifestPath` 与 `NSURLIsExcludedFromBackupKey`。

## 风险与回退

- **主要风险与观测**：
  1. **真机与 Simulator 覆盖差异**：`macos-15` `ios-gate` 可实测链接、`AVPlayer` 播控与 PiP 代理状态机、`WKWebView` 注入/Cookie 往返与 XCTest，但物理真机 PiP 切回桌面悬浮、App 退后台挂起回收 POSIX 监听套接字、真实 Cloudflare Turnstile 桌面 UA 通过率、伪造 PNG 头强混淆 TS 分片、物理机 HEVC 硬解功耗与后台 Jetsam 内存回收属真机未测边界，须在 `report.md` 诚实披露并保留脱敏诊断日志可观测性；
  2. **跨语言离线状态同步与异步锁屏竞态**：以同步纯 String JSON 单一事实源桥接 + `MediaRemoteCommandRouter` + 全路径 `!isExclusiveForegroundActive()` 守卫从机制上杜绝 `SIGABRT`、状态脱节与锁屏覆写，并由 Simulator XCTest 实测锁死；
  3. **既有音乐与导航能力回归风险**：不依赖空头“复用旧套件”声明，在 `KiraIOSCoreTests`、`:core-music:iosSimulatorArm64Test` 与 `KiraStreamIOSTests` 补全全部缺失的真实断言。
- **回退方案与零数据损失保障**：
  - 本次全部变更位于独立分支 `feat/ios-client-stage2`，零 SQLite schema 变更、零端云契约变更、零 Android/Desktop 改动；发现阻断问题可直接整分支回滚至 `main` `a27cdd141e7dedab740d2ecb7d7e5d5db604d93a`；
  - 绝不可损失的数据：用户追番与观看历史（`kirastream_library_v1.json`）、已安装番剧规则（`kazumi_rules_v1.json`）、音乐红心/三类歌单/洛雪脚本与离线音频（`kira_local.db` 与 `offline/music/`）、番剧已完成离线目录（`offline/anime/`）；任何流缓存清理与冷启收敛均硬拒绝触碰上述受保护数据。
