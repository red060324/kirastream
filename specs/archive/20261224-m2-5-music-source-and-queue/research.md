# M2.5 音乐解析管线架构收口、音源默认与透明顺延、加载防抖及播放队列交互调研

Kind: architecture
Risk: high
Branch: feat/m2-5-music-source-and-queue
Base: 74b10c53030ce8bfbee878c49fc12e0a923517e4

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「失败你换音源试一下呀？或者你不走我们app的途径直接接口测测？看看是什么问题？还有我们之前说的一个音源查不到的无缝用其他的，或者你要不看下别的开源/大厂实践怎么做的？」|当前会话 2026-12-24 用户原话|
|U-2|目标|「我提一句我们的架构有裂化吗？我看4. Spotube有单独设计，这里我们要参考吗？还是什么？我感觉音源应该加个默认，用户可以自定义设置的」|当前会话 2026-12-24 用户原话|
|U-3|目标|「为什么你切歌的时候我看会顿一下」「就是新加载一首歌的时候会转绘圈」|当前会话 2026-12-24 用户原话|
|U-4|目标|「还有个小问题是，我们现在手动点击歌单里的歌是什么情况？按理说这里应该如果不是同一个歌单的话替换播放列表；是同一个歌单的话直接切到点的歌播放，应该加一个把歌曲添加到播放列表的小功能吧；就是添加到现在播放的下一首？就是这里的逻辑对其一下开源/大厂实践看看？」|当前会话 2026-12-24 用户原话|
|U-5|目标|「合入后直接按 make task-start 启动 M2.5」（承接前轮已列出的 M2.5 路线 A 清单：AudioResolutionPipeline 架构收口 + 假 200 拦截 + 推荐源一键默认 + 多源优先级顺延 + 单曲源持久化 + 播放按钮 300ms 延迟显圈 + 歌单上下文切歌/搜索单曲插播/下一首播放）|当前会话 2026-12-24 用户原话|
|U-6|限制|保持 `:core-common` 业务无关微内核、`:core-music` 仅单向依赖 `:core-common` 且与 `:core-anime` 零依赖、主仓零内嵌第三方 `.js` 版权脚本、严禁暗箱跨平台串歌替换、Phase 2 `PipePipeExtractor` 留待 M3、Room `v2` 无损兼容、既有「进入仓库页面默认不自动联网」契约|AGENTS.md、specs/capabilities/resolution/spec.md|
|F-1|现状|既有离线优先（完整离线直读绕过在线解析与缓存）、流缓存版本与脚本隔离、快照脱敏（不持久化 URL/凭据）与 Room `v2` / `MusicPreferences` 零交集键均已在主干验收|specs/capabilities/playback/spec.md（`playback.music-start`/`music-cache`/`music-restore`）、specs/capabilities/resolution/spec.md（`resolution.android-parity-and-data`）|
|F-2|现状|既有微内核边界（`:core-common` 零业务污染、`:core-music` 与 `:core-anime` 零依赖）、主仓零内嵌第三方 `.js`、零暗箱跨平台替换、Phase 2 `PipePipeExtractor` 留待 M3 与「进入音源仓库页默认不自动联网」均为主干现行约束|AGENTS.md、specs/capabilities/resolution/spec.md（`resolution.core-common-microkernel`/`core-music-kernel`/`music-source-repository`）|

## 用户现场与影响

在 2026-12-24 基于主干（`74b10c5`，含 PR #64）的模拟器真实歌曲实测与全链路源码体检中，发现 4 类影响日常听歌与多端架构演进的问题：
1. **假 200 非音频（JSON/HTML）穿透播放与离线下载，且单脚本卡死**：`jiexiang`/`kh` 音源遇到网易云 VIP 曲目时退回 `https://music.163.com/song/media/outer/url?id=...`。在 Android OkHttp UA 下该地址无重定向直接返回 `HTTP/2 200 application/json`（83 B），在浏览器 UA / `http://` 下 `302 -> /404` 返回 `HTTP 200 text/html`（107 KB）。`MusicStreamRequest` 与 `MusicOfflineManager` 均只校验 `200/206` 未拒收非音频 `Content-Type`，导致播放时喂给 ExoPlayer 报解封装失败、离线下载更可能把错误页写成 `.mp3` 标 `COMPLETED`；同时单激活脚本模型无法透明顺延到用户已安装的下一个同平台可用脚本。
2. **架构强耦合与首次无源断层**：`MusicPlaybackController` 与 `MusicSourceSession` 绕过 `AudioSourceProvider` SPI 直接依赖具体类 `LxScriptProvider`，且 `RelatedOstPreviewSheet`、`MusicSearchScreen` 均仅盯单 `activeScript`；首次 0 脚本时虽有默认仓库 URL 但缺少零自动联网前提下的一键启用入口。
3. **热切新歌必闪转圈**：`MusicPlayerScreen` 与 `MiniPlayerBar` 在 `isResolving` 或 `isBuffering` 为真第 0 ms 立即展示 `CircularProgressIndicator`，哪怕命中缓存/预加载/离线只需 200–300 ms 也会闪一下圈。
4. **多入口点歌队列语义不统一且缺「下一首播放」**：歌单详情、发现/榜单预览、搜索结果、番剧 OST 与离线音乐列表共 5 处入口全部直调 `playTrack` 替换整个队列，导致同歌单覆盖、点当前曲归零、搜索/OST 冲毁原歌单队列，且缺少「下一首播放」插队能力。

## 当前实现和替代解释

1. **反证与根因核实**：原怀疑 3 首 VIP 曲失败源于预取切歌；经独立 Node 宿主 + `curl` UA 对照（`okhttp/4.12.0` 直返 `HTTP 200 application/json` 83 B、浏览器 UA 跳转 `HTTP 200 text/html` 107 KB）并在 AVD 切换 `星海音乐源` 对照（0.89–1.21 s 正常起播）后，证伪预取故障假设，同时解明了 `MusicStreamRequest` 虽有 `https -> http` 降级拦截却仍进入 ExoPlayer 的机制。
2. **源码全入口追踪**：
   - 解析与下载：`MusicStreamRequest.kt#L38-L50` 与 `MusicOfflineManager.kt#L394-L455` 均未检查响应 `Content-Type`；若改为在真实首包音频响应处原地拒收 `text/*`、`application/json`、`application/xml` 等非音频类型并抛出类型化 `MusicStreamNonAudioException`（而非每次健康播歌前都额外发一次 `Range` 探测请求），可实现**健康直链 0 ms 额外延迟、零一次性签名 URL 二次请求风险、且保持 `https -> http` 禁降级重定向单一策略**。
   - 沙盒槽位：`QuickJsSandboxAdapter.kt#L430-L465` 现维持单 `activeSlot`（32 MB 内存上限）与后台预取不级联顺延；经复核本次无需提前把活动槽扩为多槽增加常驻内存，保持单活动槽位与既有内存上限不变，后台 `preResolveMusicUrl` 仅试首选/单曲绑定脚本、绝不级联多源顺延以防后台雪崩。
   - 多入口盘点：`MusicPlaylistScreens.kt#L450-L460`（本地歌单）、`#L645-L660`（在线预览）、`MusicSearchScreen.kt#L240-L256`（搜索）、`RelatedOstPreviewSheet.kt#L65-L95` + `KiraNavGraph.kt#L740-L756`（番剧 OST）、`LibraryHubScreen.kt#L350-L370`（离线列表）共 5 处入口需统一梳理队列上下文语义与多源平台可见性。
   - 存储兼容：`MusicRoomEntities.kt#L47-L56` 的 `(playlistId, trackKey)` 复合主键保证本地 Room 歌单本身无重复曲目（重复仅见于在线列表脏数据或快照恢复队列）；`MusicPreferences` 现有 6 个 `music_*` 键（`ALL_KEYS`）可扩展至 9 键（新增多源排序、自动顺延开关、单曲源绑定，仍全部 `music_*` 前缀、零交集且保持 Room `v2` 零 schema 迁移）；`MusicQueueSnapshot` 保持 `version == 1`，以带默认值的可选字段向后兼容旧快照。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/port/MusicPorts.kt#L25-L38|Base|阅读 `AudioSourceProvider` SPI 定义|定义了平台无关的 `resolveStream`/`supportedPlatforms` 接口，但未承载解析链与多源排序契约|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L68-L82|Base|检查 `MusicPlaybackController` 构造函数与字段|直接注入具体类 `LxScriptProvider` 并在 `:app` 内部构造 `MusicSourceSession`|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicSourceSession.kt#L58-L120|Base|检查选源、缓存键与直链缓存实现|位于 Android `:app` 壳内，强调用 `LxScriptProvider` 专属方法且仅支持单脚本|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicStreamRequest.kt#L38-L50|Base|检查音频请求响应放行与重定向逻辑|已有 `https -> http` 禁降级重定向，但对直返 `HTTP 200 application/json` 或同协议 `HTTP 200 text/html` 无 `Content-Type` 拦截|
|E-5|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/MusicSourceCatalog.kt#L20-L30|Base|检查默认推荐仓库定义|已有 `DEFAULT_REPO_URL`，需在严格保留「进入页面不自动联网」前提下补齐显式一键启用入口|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerScreen.kt#L540-L558|Base|检查全屏播放页主按钮渲染逻辑|`state.isResolving` 或 `state.isBuffering` 为真立即显示 `CircularProgressIndicator`，无延迟防抖|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MiniPlayerBar.kt#L127-L132|Base|检查迷你播放器忙态传递|`isBusy` 由 `isResolving` 与 `isBuffering` 无防抖直接传给卡片转圈|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L203-L215|Base|检查 `playTrack`/`playQueue` 队列替换逻辑|每次调用直接替换整个队列，`playTrack` 按 `indexOfFirst` 定位且不识别同歌单或当前正在播曲目，无 `playNext` 接口|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlaylistScreens.kt#L450-L460|Base|检查本地歌单曲目行回调|点击调 `controller.playTrack(track, pl.tracks)`，无「下一首播放」入口；在线预览 `#L645-L660` 行为相同|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSearchScreen.kt#L240-L256|Base|检查搜索结果曲目点击回调|仅按单活跃脚本拦截平台支持，点击后调 `playTrack(track, currentResult.tracks)` 覆盖原歌单队列|
|E-11|实验|evidence/lx-vip-probe.txt|AVD+Node+curl 2026-12-24|直测 4 款脚本、curl UA 对照及 AVD 切换星海源|证实 `okhttp/4.12.0` 下 `163 outer/url` 无重定向直返 `HTTP 200 application/json`（83B）、浏览器 UA 跳 `HTTP 200 text/html`（107KB）；`xinghai` 0.89–1.21 s 正常起播|
|E-12|外部|https://github.com/algerkong/AlgerMusicPlayer/blob/main/src/renderer/services/musicSource/resolver.ts|2026-12-24 核查|核查统一解析链、非音频拒绝与失败缓存|按用户排序逐源尝试、拒绝非音频响应并记录 `attempts` 归因与失败短缓存|
|E-13|外部|https://github.com/KRTirtho/spotube/blob/main/composeApp/src/commonMain/kotlin/org/spotube/spotube/core/server/MatchTracksRepository.kt|2026-12-24 核查|核查 KMP 下 `PluginTaggedAudioSource` 单曲绑定|单曲选定源绑定携带 `pluginId` 标签持久化，插件卸载或变更后自动失效|
|E-14|外部|https://github.com/lyswhut/lx-music-mobile/blob/master/src/core/player/player.ts|2026-12-24 核查|核查播放列表与 `tempPlayList`（稍后播放）机制|插队播放与原歌单上下文解耦，切歌单/点单曲与插队互不误毁|
|E-15|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineManager.kt#L394-L455|Base|检查离线流下载 HTTP 状态与内容校验|仅检查 `status == 200/206` 未校验 `Content-Type`，非音频错误页会被写入 `.part` 并标 `COMPLETED`|
|E-16|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L430-L465|Base|检查 `acquireActiveSlot` 槽位生命周期|仅维护单 `activeSlot`，切脚本必先销毁并重启 QuickJS VM|
|E-17|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/RelatedOstPreviewSheet.kt#L65-L95|Base|检查番剧关联 OST 试听平台过滤|仅观察单 `activeScript` 过滤平台，未感知多源顺延下其余已安装脚本的平台覆盖|
|E-18|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/library/LibraryHubScreen.kt#L350-L370|Base|检查「收藏 → 离线下载」音乐起播入口|离线音乐播放同样调用 `playTrack`，需与歌单/搜索/OST（`KiraNavGraph.kt#L740-L756`）统一队列上下文规则|
|E-19|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicRoomEntities.kt#L47-L56|Base|检查 `music_playlist_tracks` 主键与快照结构|本地 Room 歌单以 `(playlistId, trackKey)` 为复合主键防重复；`MusicPreferences` 现为 6 键，`MusicQueueSnapshot` 校验 `version == 1`|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|社区 LX 源遇 VIP 曲可能返回 `HTTP 200 application/json`（OkHttp UA）或 `HTTP 200 text/html`（浏览器 UA），必须同时在播放（`MusicStreamRequest`）与离线下载（`MusicOfflineManager`）的**真实首包响应处原地校验 `Content-Type`** 拒绝非音频正文，避免额外探针往返与一次性直链失效，同时保持禁降级重定向|E-4 E-11 E-12 E-15|合法 `audio/*`、`application/octet-stream`、`video/*` 或空 `Content-Type` 仍放行；仅明确拒绝 `text/*`、`application/json`、`application/xml`、`application/xhtml+xml`|是|
|R-2|已验证|需在 `:core-music` `commonMain` 收口 `AudioResolutionPipeline`（统一承接多源排序、失败短缓存、透明同平台顺延与命中提示、单曲标签绑定及播放后非音频失败回退触发），同时保持 `QuickJsSandboxAdapter` 单活动槽位与 32 MB 内存上限不变，且后台预取不级联顺延|E-1 E-2 E-3 E-12 E-13 E-16|保持 `:core-common` 零业务污染与 Room `v2` 零 schema 迁移，通过 `MusicPreferences`（`6 -> 9` 键）持久化配置与单曲源标签|是|
|R-3|已验证|仅同平台同 `AudioTrackKey` 下按用户自定义优先级顺延已安装的下一个 LX 脚本（可开关，默认开启且轻提示命中源名），零跨平台串歌；在严格遵守「进入页面不自动联网」前提下，于 0 音源空态与音源配置页提供显式点击的「一键启用推荐音源」，并同步扩展搜索与 OST 试听的可用平台并集|E-5 E-10 E-11 E-17|不自动联网拉取仓库，不内嵌任何 `.js`，显式跨平台自动换源留待 M3|是|
|R-4|已验证|热切/缓存/离线播放时按钮闪圈由 `isResolving` 或 `isBuffering` 零延迟渲染 `CircularProgressIndicator` 引起，在全屏页与迷你播放器对转圈施加 300 ms 延迟防抖可消除短加载闪圈，且超 300 ms 正常显圈、任何时刻可点暂停取消|E-6 E-7|快速连切、暂停或出错立即重置计时器，不残留转圈|是|
|R-5|已验证|统一歌单详情、在线预览、离线列表、搜索与番剧 OST 共 5 处点歌语义：歌单/离线按 `queueContextId` 与显式索引切歌（同上下文不覆写队列、点当前曲不归零），搜索/OST 单曲插播不冲毁原歌单，新增单队列去重「下一首播放」并联动重置预加载与向后兼容的 `version == 1` 队列快照|E-8 E-9 E-10 E-14 E-18 E-19|单曲插播与连续多次「下一首播放」均保持确定顺序，旧版无上下文快照无损恢复|是|

## 选择与限制

1. **为什么在首包响应原地校验而非独立前置 `StreamUrlProber`**：
   - 独立前置 `Range: bytes=0-8191` 探针会给每首健康歌曲增加一次完整 HTTP RTT（加重切歌等待），且可能消耗一次性签名直链或触发并发限流，并与 `MusicStreamRequest` 产生双套重定向/头清理逻辑。
   - 在 `MusicStreamRequest`（播放首包）与 `MusicOfflineManager`（下载首包）**原地校验 `Content-Type`** 并在命中非音频（`text/*`/`application/json`/`application/xml`）时立刻关闭连接抛出 `MusicStreamNonAudioException`：健康直链 **0 额外 RTT、0 二次请求**，而遇到假 200 非音频时由控制器/下载引擎立刻通知 `AudioResolutionPipeline` 记入失败短缓存并顺延下一脚本，兼顾速度、一次性 URL 兼容与离线安全。
2. **为什么保持 `QuickJsSandboxAdapter` 单活动槽位不变**：
   - 保持既有单 `activeSlot` 与 32 MB 内存上限，既可完整支撑多源优先级顺延与单曲源持久化，又避免在缺少单槽冷启量化证据前把原生 QuickJS 常驻内存上限翻倍至 64 MB；同时限定后台 `preResolveMusicUrl` 仅尝试单曲绑定源或主源、不级联顺延，防止后台切槽抖动。
3. **默认推荐源与「不自动联网」契约的平衡**：
   - 严格保留 `resolution.music-source-repository` 的「进入页面默认不自动联网」与 `MusicHubScreen` 有源时零横幅约定；仅在本地已装脚本数为 0 时展示轻量操作入口（点击后才拉取 `DEFAULT_REPO_URL` 并按既定 SHA-256 校验一键安装默认推荐源），且提供明确取消/不再提示选项。
4. **存储与快照兼容**：
   - Room `kira_local.db` 保持 `v2` 零 schema 变更；`MusicPreferences` 新增 3 个 `music_*` 键（`music_script_order_json`、`music_auto_fallback_enabled`、`music_track_source_overrides_json`，单曲覆盖设上限 200 条 LRU 裁剪），同步保护新 `@Serializable` 模型于 `consumer-rules.pro`；`MusicQueueSnapshot` 保持 `version == 1` 并用带默认值可选字段存储 `queueContextId`（不存任何 URL/凭据）。
5. **剩余未知**：
   - 个别冷门社区源可能用不规范 `Content-Type`（如空串）返回音频，因此校验采用黑名单明确拒收非音频文本/文档类（`text/*`、`application/json`、`application/xml`、`application/xhtml+xml`），对 `audio/*`、`application/octet-stream`、`video/*` 与空类型放行；若遇到极少数声明 `application/octet-stream` 却塞 HTML 正文的端点，可在首包前 32 字节检出 `<!DOCTYPE` / `<html` / `{"code":` 时一并拒收。
