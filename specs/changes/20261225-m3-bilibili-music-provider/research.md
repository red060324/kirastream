# M3 纯 KMP 原生 Bilibili 音频源接入与多 Provider 路由架构升级

Kind: architecture
Risk: high
Branch: feat/m3-pipepipe-music-provider
Base: 7f39e466d10186858ecce716305960109ba410e4

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「2、先接入」（承接上文 M3 扩展音频源议题）|用户对话 2026-12-25|
|U-2|目标|「我们先分模块是对的吧？？bilibili」「后买呢想介入其他的也不会污染我们的架构？」「开始」（确认按迭代先接 Bilibili、代码作为 `:core-music` 内部独立 Provider 不另建 Gradle 模块，并同步升级多 `SourceProviderId` 通用路由以确保后续接入 YouTube/Navidrome 等零污染）|用户对话 2026-12-25|
|U-3|限制|「下次不用真机测就用模拟测就行了，通过就可以」|用户对话 2026-12-25|
|U-4|限制|保持仓库 MIT 协议与 JDK 17 / Gradle 8.10.2 工具链兼容，不引入 GPL-3.0 的 `PipePipeExtractor` 重型依赖；YouTube 留待后续独立里程碑评估 PO Token/登录方案|用户确认方向 2026-12-25 & 仓库 `LICENSE`|
|F-1|现状|`:core-common` 保持业务无关微内核，`:core-music` 仅单向依赖 `:core-common` 且与 `:core-anime` 零依赖，`commonMain` 严禁平台 import，遵循 T04 克制原则不因单音源新建 Gradle 模块|`ARCHITECTURE.md` & `kirastream-kmp-architecture`|
|F-2|现状|Room `kira_local.db` 保持 `v2` 零 schema 迁移；既有能力规范涉及 `resolution.android-parity-and-data`（9 键偏好将平滑演进为 10 键开放禁用集）、`resolution.music-resolution-pipeline` 与 `resolution.music-source-defaults`（0 LX 脚本音乐页空态及进页对仓库零自动联网保留），其余假 200 非音频拦截、离线优先、缓存隔离、300ms 加载防抖与统一队列语义不得退化|`specs/capabilities/resolution/spec.md` & `playback/spec.md`|

## 用户现场与影响

在主干 `7f39e466d10186858ecce716305960109ba410e4`（`v1.8.1`，含 PR #68 iOS CoreCrypto 壳与 PR #72 音乐分页搜索 + 华语五平台跨平台自动换源）上，KiraStream 已完成 M2 + M2.5 + `v1.8.1` 华语五平台（网易/QQ/酷我/酷狗/咪咕）洛雪脚本音源、多源自动顺延、跨五平台透明回退、假 200 拦截与队列交互优化。但当前新装或无外部洛雪脚本时，用户无法开箱播放任何内置音乐源；同时此前预留的 Phase 2（`PipePipeExtractor`：YouTube / Bilibili）尚未接入，且 `:core-music` 与 `:app` 多处源码仍硬编码假设所有曲目均来自 `SourceProviderId.LX_SCRIPT` 与 5 平台枚举 `MusicPlatform`。

本次目标受影响对象为 Android 消费端（以及未来复用的 KMP Desktop / iOS 端）：在不污染微内核与既有洛雪架构的前提下，以纯 KMP `commonMain` 净室原创方式接入 **Bilibili 内置音频源（零脚本开箱可用）**，并将音乐解析管线、搜索目录、播放控制器、流重定向、队列快照与离线下载升级为真正开放的 **多 `SourceProviderId` 插件架构**，使未来接入 YouTube、Navidrome、WebDAV 或本地音频时零侵入、零数据库迁移。

已知信息边界：本机网络对 YouTube 匿名 InnerTube 接口全部触发 `LOGIN_REQUIRED` / `403`（受 BotGuard 风控影响，未测干净海外住宅 IP）；Bilibili 实测采用公开匿名 `buvid3/buvid4` + WBI 签名，未依赖用户登录态（故不涵盖大会员专属无损/Hi-Res 或需登录音频流）；Media3 `ProgressiveMediaSource` 对 B 站 fMP4（`audio/mp4`, `mp4a.40.2`）的实际起播与 Seek 表现尚未在 ExoPlayer 中运行，须在实现阶段于本地 Android 模拟器实测验证。

## 当前实现和替代解释

从入口追踪现有 `:core-music` 与 `:app` 全部播放、搜索、离线、快照与 UI 路径，结合上游 `PipePipeExtractor` 仓库核查与实时公开接口单变量对照实验，验证以下可推翻假设与现场事实：
- **可推翻假设 1（直接引入 `PipePipeExtractor`）**：若其支持 JDK 17、协议兼容 MIT 且 JitPack 稳定则可直接接入。实测直接推翻（`E-1`、`E-2`）：`PipePipeExtractor v5.7.1` 锁定 `JavaLanguageVersion.of(25)`、采用 GPL-3.0、引入 `okhttp:5.4.0` 与重型加密/Protobuf 依赖且 JitPack 15s 超时。
- **可推翻假设 2（Bilibili CDN 直连无需改流请求与离线下载）**：原以为 B 站音频 URL 无跨主机跳转且可直接走现有 `MusicStreamRequest` 与 `MusicOfflineManager`。非重定向对照实验直接推翻该假设（`E-5`、`E-13`）：B 站 `baseUrl`（`upos-sz-mirrorhw.bilivideo.com`）返回 **`HTTP 302` 跨主机跳转**至边缘节点（`zz12.yirujs.com`），且边缘节点在**缺少 `Referer` 时直接返 `HTTP 403`**（命中 `MusicStreamRequest.kt#L53` 跨源剥离所有请求头），而离线下载 `MusicOfflineManager.kt#L574` 使用 `followRedirects = false` 对 302 直接报 `FatalFailed`！带上 `Referer + User-Agent` 访问边缘节点则连续两段 Range 均返回 **`HTTP 206`、`video/mp4`、强 `ETag` 与精确 `Content-Range`**。
- **可推翻假设 3（只需新增一个 `AudioSourceProvider` 实现即可工作）**：全链路源码核查推翻该假设（`E-7`–`E-15`）：`AudioResolutionPipeline` 接口与默认实现、`MusicPlaybackController`（切音质/恢复/错误分支/单曲绑定）、`MusicSourceSession`（`verifyScriptUnchanged` 与 `stream.quality != quality` 强断言）、`MusicQueueSnapshot`、`MusicOfflineManager`、`MusicCatalogService`、`KiraStreamApp`/`KiraNavGraph` 及 UI 均存在对 `LX_SCRIPT` 或 `MusicPlatform` 五平台枚举的强耦合，必须系统性抽象为开放 SPI。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|外部|https://github.com/InfinityLoop1308/PipePipeExtractor/blob/main/build.gradle|v5.7.1 (`2026-12-24`)|通过 GitHub API 读取 `build.gradle`、`jitpack.yml`、`extractor/build.gradle` 与 `LICENSE`（详见 `evidence/m3-source-probe.txt`）|许可证为 `GPL-3.0`（本仓 `LICENSE` 为 `MIT`）；`java.toolchain.languageVersion = JavaLanguageVersion.of(25)` 与 `jitpack.yml` `openjdk25`；拉入 `okhttp:5.4.0`、`bcprov-jdk18on:1.85`、`protobuf-java:4.35.1`|
|E-2|实验|evidence/m3-source-probe.txt|macOS 开发机 `curl` 15s 超时|探测 `jitpack.io/.../PipePipeExtractor-3f0e7424.pom`|`curl (28) Operation timed out after 15004 ms`，无字节返回|
|E-3|外部|https://github.com/MetrolistGroup/Metrolist/blob/main/shared/src/commonMain/kotlin/com/metrolist/shared/youtube/playback/DefaultStreamResolver.kt|`2026-12-25` / `2026-03-19`|通过 GitHub API 读取 Metrolist (`MetrolistPoTokenService.kt`) 与 `maotoumao/MusicFreePlugins` (`plugins/bilibili/index.ts`)|Metrolist 已放弃 NewPipeExtractor，改用自研 KMP `innertubex` + Android 独立 `:potoken` WebView 进程 + SABR 流；MusicFreePlugins 的 Bilibili 插件公开协议参考证实仅需 4 个公开 HTTP 接口（`finger/spi`、`search`、`view`、`playurl`）|
|E-4|实验|evidence/m3-source-probe.txt|macOS 开发机匿名 HTTP（零登录）|单变量对照：均带匿名 `buvid3+buvid4` 调用 WBI `search/type?search_type=video&page=1&page_size=10` 与 `search/all/v2`（关键词 `YOASOBI`），并无 `Referer` 拉取 `https://i1.hdslb.com/...` 封面|`wbi/search/type` 返回 `code=0, count=10`（支持分页与 `page_size`），`wbi/search/all/v2` 返回 `code=0, count=20`；封面 `pic` 为 `//i1.hdslb.com/bfs/archive/...`，规范化 `https://` 后无 `Referer` 返回 `HTTP 200 image/jpeg`（412098 B，兼容 Coil `MusicCoverImage`）|
|E-5|实验|evidence/m3-source-probe.txt|macOS 开发机匿名 HTTP（禁自动重定向）|对 `BV19Dq6BcEwW` 调 `/x/web-interface/view` 与 `/x/player/wbi/playurl?fnval=16`，并记录完整 `codecs`/`deadline`/`backupHosts` 与非重定向首跳|`view` 返回 `pages=56, P1 cid=34869019050`；`playurl` 返回 3 路 `audio/mp4` AAC-LC（`codecs=mp4a.40.2`：`30216` 66k、`30232` 111k、`30280` 217k），均含 `deadline` 与 `backupHosts`；请求 `30280 baseUrl` 首跳返回 **`HTTP 302` 跨主机跳转**至 `zz12.yirujs.com`|
|E-6|实验|evidence/m3-source-probe.txt|macOS 开发机匿名 HTTP|调用 YouTube InnerTube `/youtubei/v1/search` 与 `/youtubei/v1/player`（`ANDROID_VR`、`IOS`、`TVHTML5_SIMPLY_EMBEDDED_PLAYER`、`WEB_EMBEDDED_PLAYER`）|搜索返回 `videoId=ZRtdQ81jPUQ`，但 4 类匿名客户端拉流分别返回 `LOGIN_REQUIRED`（`Sign in to confirm you're not a bot`）、`HTTP 403` 与 `ERROR`，无可用直链|
|E-7|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/AudioResolutionPipeline.kt#L29-L479|Base|追踪 `AudioResolutionPipeline` 接口与 `DefaultAudioResolutionPipeline` 实现|接口以 `scriptId`/`scriptVersion`/`verifyScriptUnchanged`/`activePrimaryScriptRef` 建模；默认实现构造器仅接 `LxScriptStore`/`LxScriptProvider`/`MusicPreferences`，无法按 `track.key.providerId` 路由非 `LX_SCRIPT` Provider|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicQueueSnapshot.kt#L33-L76|Base|追踪快照校验、反序列化与字段脱敏|L35 写死 `it.platform == null` 与 `it.key.providerId != SourceProviderId.LX_SCRIPT` 会丢弃非 LX 快照；L53 `ids` 白名单不含 `bvid`/`cid`；快照持久化 `scriptId`/`scriptVersion` 供重启 `retryCurrentTrack` 复用|
|E-9|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/domain/MusicModels.kt#L8-L39|Base|追踪 `SourceProviderId`、`MusicPlatform`、`ResolvedAudioStream`（`#L127-L132`）、`MusicSearchResult`（`#L240-L244`）与 `MusicCatalogPlatform.kt#L95-L204`|`SourceProviderId` 为开放值类；`MusicPlatform` 五平台枚举被 `QuickJsSandboxAdapter`、`MusicHubScreen` 与 `MusicSourceConfigScreen`（LX 五平台测活）强依赖；`MusicSearchResult` 强类型绑定 `MusicPlatform`；`fetchPlatformLyrics` 按 `MusicPlatform.fromCode` 路由（非五平台返回 `null` 后自动回退 `LrclibClient`）|
|E-10|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineManager.kt#L241-L270|Base|追踪离线入队构造与下载执行（`#L545-L595`）及 `KiraStreamApp.kt#L314-L316`|`buildDownloadItem` 在入队阶段（解析前）固定写 `.mp3`/`.flac` 与 `audio/mpeg`/`audio/flac` 且仅查 `MusicPlatform.fromCode` 解析 `groupTitle`；`executeStreamingDownload` 使用 `followRedirects = false` 的 `httpClient`，遇 302 直接判 `FatalFailed("下载失败 (HTTP 302)")`|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSearchScreen.kt#L101-L325|Base|追踪搜索、`MusicPlayerSheets.kt#L73,L245-L345`、`MusicSourceConfigScreen.kt#L310-L560`、`MusicHubScreen.kt#L183-L198` 与 `KiraNavGraph.kt#L410-L555`|搜索页芯片仅遍历 `MusicPlatform.entries`，且 `#L296-L300` 先查 `installedScripts.isEmpty()` 再查 `resolutionPipeline`，会误拦 0 LX 脚本播 B 站；`QualityPickerSheet` 固定列 4 档音质；`MusicHubScreen` 在 0 LX 脚本需保留空态条（既有测试断言 `music_hub_empty_source_bar`）；音源配置页尚无内置 Provider 启停开关|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L696-L756|Base|追踪 `retryCurrentTrack`、`switchQuality`、`playAtIndex`（`#L1107-L1195`）与 `MusicSourceSession.kt#L45-L160`|切音质（`#L743`）、快照恢复（`#L710`）、过期刷新（`#L979`）与 `verifyScriptUnchanged`（`MusicSourceSession.kt#L149`）依赖稳定非空 `activeScriptId`/`scriptVersion`；`MusicSourceSession.kt#L153` 强断言 `stream.quality == candidate.quality`；`#L1142-L1149` 错误分支会将 LX 主脚本 ID 写入错误状态，需按 `providerId` 隔离且禁止给非 LX 曲目写单曲绑定|
|E-13|实验|evidence/m3-source-probe.txt|macOS 开发机非重定向对照|对 B 站 302 边缘节点 `zz12.yirujs.com` 对照：1) 无 `Referer`（模拟 `MusicStreamRequest.kt#L53` 跨主机剥头）；2) 带 `Referer + UA` 连续发 `0-1023` 与 `1024-2047` 两段 Range|无 `Referer` 直接返回 **`HTTP 403`**；带 `Referer + UA` 两段均返回 **`HTTP 206`、`Content-Type: video/mp4`、精确 `Content-Range` 与一致强 `ETag`（`"e56fe5b451103d68feb1dfd472b977af"`）**；证实在跨主机 HTTPS 重定向时必须保留非凭据播放头（`Referer`/`User-Agent`）同时继续剥离 `Authorization`/`Cookie` 等敏感头|
|E-14|源码|specs/capabilities/resolution/spec.md#L76-L142|Base|核对 `resolution.android-parity-and-data`、`resolution.music-source-defaults` 与单测 `MusicCorePoliciesAndCatalogTest.kt#L365-L376`、`M25MusicUiAndDebounceTest.kt#L350-L375`|既有规范与单测精确断言 `MusicPreferences.ALL_KEYS` 为 9 键，以及 0 LX 脚本进入 `MusicHubScreen` 展示 `music_hub_empty_source_bar`；M3 新增第 10 键 `music_disabled_providers_json` 须显式演进能力规范与对应单测，并保持 `MusicHubScreen` 0 LX 空态零退化|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|直接引入 `PipePipeExtractor` 存在 Java 25 字节码不兼容 JDK 17、GPL-3.0 协议冲突、`okhttp 5.4.0`/重型依赖膨胀及 JitPack 超时四重阻塞，应拒绝直接引入|E-1 E-2|若未来上游发布 JDK 17 + Apache/MIT 版本再另评估；当前放弃直接引入|是|
|R-2|已验证|纯 KMP `commonMain` 净室实现 Bilibili 音频源（`buvid3+buvid4` + WBI 签名 + `wbi/search/type?search_type=video` + `view` P1 `cid` + `wbi/playurl?fnval=16` 筛选 `audio/mp4` `mp4a.*` AAC-LC 音轨）零登录、国内直连返回 `HTTP 206` 真音频字节且封面无 `Referer` 返回 `200`，四端复用、0 新依赖、100% MIT；Media3 `ProgressiveMediaSource` 对 B 站 fMP4 的起播与拖动 Seek 为待实现后于 Android 模拟器实测验证项|E-3 E-4 E-5 E-13|实现阶段须在本地 Android 模拟器实测验证 fMP4 起播/Seek，并单测覆盖 WBI 盐缓存失效重试、`-352/-412/-403` 风控归一化、HTML 实体清理与 `//` 封面规范化|是|
|R-3|已验证|YouTube 匿名解析已受 BotGuard / PO Token 强风控拦截，开源标杆 Metrolist 需独立 `:potoken` WebView 进程与 SABR 协议，本期不与 Bilibili 捆绑，留待后续独立里程碑|E-3 E-6|待未来需要 YouTube 时复用 M3 建立的多 `SourceProviderId` 架构单独提案|是|
|R-4|已验证|必须保持 `MusicPlatform` 枚举专用于华语 5 平台（保护 `QuickJsSandboxAdapter`、`MusicHubScreen` 与 LX 五平台测活），以开放式 `MusicSearchSource` / `sourceCode: String` SPI 承载 Bilibili 及未来任意内置/扩展源；搜索页解除 0 LX 脚本对非 LX 曲目的前置硬拦截，同时严格保持 `MusicHubScreen` 0 LX 脚本空态条与五平台点播提示零退化|E-9 E-11 E-14|若把 `BILI` 塞入 `MusicPlatform` 会破坏 LX 测活与 `MusicDiscoverRefreshTest`；若改动 `MusicHubScreen` 空态条会破坏 `M25MusicUiAndDebounceTest`|是|
|R-5|已验证|`AudioResolutionPipeline` 升级为按 `track.key.providerId` 路由的开放多 Provider 管线（内置 Provider 采用稳定虚拟候选 ID `provider:<id>` 与版本号 `builtin:v1`，启用态经开放单键 `music_disabled_providers_json` 控制，第 9 键平滑演进为 10 键；非 LX 曲目不写入 LX 单曲绑定也不在失败时沾染 LX 主脚本 ID）；同时确定 B 站码率档位到 `AudioQuality` 的一致映射（`>=160k` -> `Q320K`，`<160k` -> `Q128K`，30251 Hi-Res 若存在 -> `FLAC`）以严格满足 `stream.quality == candidate.quality` 与精确切音质语义|E-7 E-12 E-14|需单测验证启用/禁用 B 站时 `verifyScriptUnchanged`、切音质（切不支持的 `FLAC` 保持原音质不降级）、过期刷新与非 LX 曲目零绑定污染|是|
|R-6|已验证|`MusicStreamRequest` 与 `MusicOfflineManager` 必须安全支持跨主机 HTTPS 302 重定向（保留非凭据播放头 `Referer`/`User-Agent`，同时继续严厉剥离 `Authorization`/`Cookie` 与其他头，并保持 `https -> http` 禁降级）；`MusicQueueSnapshot` 放开至合法开放 `providerId`/`sourceCode` 并增 `bvid`/`cid` 白名单；`AudioSourceProvider` 增加入队前容器/MIME 与源显示名契约，使离线下载落盘 `.m4a`/`audio/mp4` 与 `"Bilibili"` 分组名|E-8 E-10 E-12 E-13|需单测验证跨主机 302 保留 `Referer` 同时剥离 `Authorization`/`Cookie`、`https -> http` 仍拒绝、离线 302 跟随与断点续传、以及含 B 站曲目的混合队列快照冷启恢复|是|

## 选择与限制

- **方案对比**：
  - **拒绝方案 1（直接引入 `PipePipeExtractor`）**：存在 JDK 25 硬阻塞、GPL-3.0 协议冲突、`okhttp 5.4.0`/BouncyCastle 依赖膨胀、JitPack 不可靠及 JVM 限定问题。
  - **拒绝方案 2（本期同时做匿名 YouTube）**：实测 4 类匿名客户端均触发 BotGuard 风控/403；若强行引入独立 `:potoken` WebView 进程 + SABR，会大幅放大 M3 复杂度与风险。
  - **采用方案（纯 KMP `commonMain` 净室原创 Bilibili Provider + 开放式多 `SourceProviderId` 路由）**：严格依据公开 HTTP API 协议与实测抓包在 `:core-music` 内部独立包净室原创实现（不复制任何 GPL-3.0 仓库代码，遵循 T04 不新建 Gradle 模块），零新三方依赖、100% MIT、四端 KMP 复用、Room 维持 `v2` 零迁移、`MusicPreferences` 仅新增 1 个开放禁用集键 `music_disabled_providers_json`（9 键 -> 10 键，杜绝按源堆布尔键）。
- **关键工程边界与保护**：
  1. **多 P 与键粒度**：`AudioTrackKey(SourceProviderId.BILIBILI, "bili", bvid)`，默认播放/下载 P1 并在解析 `view` 后把 `bvid`/`cid` 存入 `extra`（`MusicQueueSnapshot` 白名单放行 `bvid`/`cid`，但剥离所有 `?@#` 与非 HTTPS 封面）。
  2. **音质映射与强等契约**：`BilibiliAudioProvider` 声明 `supportedQualities("bili") = listOf(AudioQuality.Q128K, AudioQuality.Q320K)`（过滤 `audio/mp4` 且 `codecs` 为 `mp4a.*`）；`Q320K` 优先匹配 `id == 30280` 或最高带宽流，`Q128K` 优先匹配 `id == 30232` 或次低/64k 流；若某视频仅有单一档位，在非 `exactQuality` 模式下回退至该唯一可用流并令 `ResolvedAudioStream.quality == candidate.quality` 满足 `MusicSourceSession` 强等校验，而在 `switchQuality(..., exactQuality = true)` 切到 `FLAC`/`FLAC_24BIT` 时显式抛 `UnsupportedQuality` 保持原音质不降级。
  3. **WBI 签名与 Cookie 安全隔离**：复用 `:core-music` 已有的 `MusicCryptoPort.md5Hex` 在 `commonMain` 计算 WBI `w_rid`；`buvid3/buvid4` 与 WBI mixin key 仅在首次用户主动搜索/播放/下载时按需懒加载缓存于内存（加 `Mutex` 防并发雪崩，TTL 30 分钟；遇到 WBI 失效 `-403`/`-352` 仅刷新重试 1 次，风控 `-352`/`-412` 归一化为清晰脱敏 `NetworkFailure`）；`buvid` Cookie 严格仅用于 B 站 API 请求，**绝不写入** `ResolvedAudioStream.headers`。
  4. **302 重定向与流缓存安全**：`MusicStreamRequest` 与 `MusicOfflineManager` 在 `https -> https` 跨主机重定向时仅透传安全非凭据播放头（`Referer`、`User-Agent`），继续强制剥离 `Authorization`、`Cookie` 与其他自定义头，并严格维持 `https -> http` 禁降级；B 站直链 `deadline` 解析为保守 `expiresAtEpochMs = min(deadlineMs - 5min, now + 30min)`（并支持同音质 `backupUrl` 兜底），自然接入既有 `StreamLinks` 复用与 `401/403/410` 过期刷新。
  5. **歌词与 UI 边界**：B 站曲目无平台原生 LRC 接口，`MusicLyricsRepository` 自然回退 `LrclibClient`；不改动 `RelatedOstPreviewSheet` 默认空源行为也不改 `MusicHubScreen` 五平台发现/榜单页与 0 LX 空态条（保持严格最小范围）；`MusicSourceConfigScreen` 仅增加简洁的「内置音源」启停区（按已注册内置 Provider 列表动态渲染，非硬编码单一开关），关闭 B 站即时经 `observeSourceChanges()` 通知路由失效。
- **剩余未知**：
  - Bilibili 未来若调整 WBI 签名表或收紧匿名风控（`-352`/`-412`），`BilibiliAudioProvider` 提供清晰脱敏报错且绝不影响既有五平台 LX 源；
  - Media3 `ProgressiveMediaSource` 播放/Seek B 站 fMP4（`.m4s` / `audio/mp4`）的实际表现待实现阶段在本地 Android 模拟器实测验证；
  - 验收按用户明确指示采用**本地 Android 模拟器 + 全量 KMP/Android/Compose UI 自动化测试**，不依赖物理真机。
