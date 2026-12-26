# 音乐发现页与搜索分页、搜索状态保活及播放失败全量与跨平台自动换源调研

Kind: feature
Risk: high
Branch: feat/music-catalog-and-fallback
Base: 806d3d9dd43fe00ca8c6653b7213c3660b0d4d14

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|1、为什么发现页的歌单还都是固定的？|当前会话第 19 轮用户原话|
|U-2|目标|2、搜歌的返回条目也是固定的|当前会话第 19 轮用户原话|
|U-3|目标|3、我搜歌之后，为啥点击下买的呢播放页拉起，然后再拉回，搜的歌都没了；（指点击底部迷你播放条拉起全屏播放页后再返回搜索页）|当前会话第 19 轮用户原话|
|U-4|目标|4、播放失败自动换源还是没解决|当前会话第 19 轮用户原话|
|U-5|确认|其他项我没啥问题，就是关于第四项，B吧，就是我们现在同平台一个脚本全挂之后我觉得也应该可以直接切别的平台来|当前会话第 20 轮用户确认|
|U-6|限制|不得触碰或打扰同仓 `m2-core-music` 工作树（正在独立开发 B 站音源）|当前会话第 18 轮用户约束|
|U-7|限制|以本地 JVM / Robolectric / Compose UI 测试与 Debug/Release 构建验证为主，不强依赖物理真机|既定会话验证约束|
|F-1|现状|发现页须保留手动刷新、空态/失败重试与防旧平台迟到串台，成功空列表清旧卡|`specs/capabilities/playback/spec.md#L112-L115`|
|F-2|现状|离线下载严格不跨源替换、完整离线直读绕过在线解析与流缓存，在播换源不篡改用户歌单与全局默认主源，后台预解析保持只读不级联顺延|`specs/capabilities/playback/spec.md#L48-L62`、`specs/capabilities/resolution/spec.md#L127-L132`|
|F-3|现状|关闭自动顺延或手动锁定脚本时不自动顺延；既有 `MusicStreamCache`、`MusicStreamGuard`、单曲插播队列语义、`MusicPreferences` 键隔离与 KMP 边界保持不变|`specs/capabilities/playback/spec.md#L117-L133`、`specs/capabilities/resolution/spec.md#L69-L71`|

## 用户现场与影响

用户在基于 `v1.8.0`（当前主干已合入 PR #70 至 `806d3d9d`）的 Android 客户端使用音乐功能时遇到四类直接痛点：

1. **发现页歌单固定（U-1）**：切换或刷新各平台发现页时，展示的歌单始终是同一批固定内容，既不能翻出下一批，也无法下滑加载更多。
2. **搜歌条目固定（U-2）**：任意关键词搜索后每个平台始终只固定返回单页 20 条结果，滑到底部无法继续加载更多曲目。
3. **搜索页往返播放页结果丢失（U-3）**：在搜索页搜歌并点播后，点击底部迷你播放条拉起全屏播放页，再返回搜索页时，搜索框虽保留了关键词，但搜索结果列表全部消失退回初始提示文案。
4. **播放失败自动换源未彻底生效且缺跨平台兜底（U-4、U-5）**：虽然 M2.5 已合入 `AudioResolutionPipeline`，但实测播放失败仍经常停在报错页无法自动换源；并且当同一平台的已装脚本全部挂掉或无脚本支持该平台时，用户明确希望自动按歌名与歌手切换至其他可用平台继续播放（方案 B）。

无法取得的信息与已知边界：
- 未获取用户手机端某次具体失败曲目的原始抓包日志，因此第 4 项根因通过完整追踪 `KiraMusicService` → `MusicStreamRequest`/`MusicStreamCache` → `MusicPlaybackController` → `AudioResolutionPipeline` → `MusicSearchScreen` 的全异常出口与已合入测试集进行穷举核验。
- 若上游返回 HTTP 200 且媒体容器合法、可正常解码的“静音或 30 秒 VIP 试听片段”，播放器不会抛出音频流或解码错误，不在本轮自动换源可自动判定的范围内（仍可通过右上「更多 → 手动换源」处理）。

## 当前实现和替代解释

### 推翻前提与排查思路

1. **发现页固定（U-1）**：最初可能猜测是 `MusicHubScreen` 客户端缓存阻止刷新；源码核验确认点击刷新确实重新发起请求，但 `MusicCatalogPlatform.fetchDiscoverPlaylists(limit)` 缺少翻页能力，五个平台全部写死第 1 页热门列表（`offset=0` / `sin=0` / `pn=1` / 无 `page` / `pageNo=1`），故每次刷新拿回的都是同一页热门歌单。实网探针同时证伪了“直接透传 `pageNo=2` 给咪咕即可翻页”的假设：咪咕 `pageNo=2` 返回 125 条中有 121 条与 `pageNo=1` 重叠，真正有效的方式是对 `pageNo=1` 单次返回的 124 条去重全集先校验非空再按 `(page-1)*limit` 切片。此外 `KgCatalogPlatform` 每页返回 30 条，在 `limit=18` 下截断后 12 条。
2. **搜歌条目固定（U-2）**：实网探针对五平台公开接口对比 `page=1` 与 `page=2` 均返回 20 条且重叠为 0，证伪了“上游只给 20 条”的猜测；根因是 `MusicCatalogPlatform.searchTracks` 缺翻页接口、五适配器写死第 1 页且 `MusicSearchScreen` 固定请求单页 `limitPerPlatform = 20` 且无触底加载更多。需注意：在 Kotlin 中直接修改 `interface` 现有抽象方法的参数列表（哪怕带默认值）会破坏二进制兼容并导致 5 个测试文件中 10 处测试桩编译失败，且可能与并行开发中的 `m2-core-music` 产生接口签名冲突；因此必须**保留原抽象签名不变，新增带默认委托体的分页重载方法**。
3. **搜索结果丢失（U-3）**：`KiraNavGraph.kt` 跳转 `music_player` 并未弹出 `music_search`，真正原因是 `music_search` 路由未像番剧 `search/{mode}` 一样绑定 `NavBackStackEntry` 作用域的 `ViewModel`，而是把 `resultsByPlatform` 存在 Composable 局部 `remember` 中，离开组合树即释放。
4. **播放失败自动换源未生效（U-4、U-5）**：源码核验默认自动顺延开关为 `true`，但实测仍常停在报错页，穷举全部异常与门禁出口发现 7 处断裂点：
   - **断点 A（播放期非 `nonAudio` 错误全部绕过换源）**：`MusicPlaybackController.onBackendError` 仅在 `nonAudio == true` 时上报 `reportStreamFailure` 并顺延下一脚本；HTTP `401/403/404/410/429/5xx`（常见社区脚本返回纯 URL 字符串无 `expiresAtEpochMs`，故 `expired` 恒为 `false` 直接跳过刷新；即使带过期时间，单次刷新再次失败后也不换源）、网络 IO/超时、媒体容器解析/解码错（如坏源返回 `Content-Type: audio/mpeg` 伪装错误页绕过 `AudioResponseGuard` 后在 ExoPlayer 报解析错）、以及 0 字节/错位 Range 触发 `MusicStreamVersionException` 单次刷新失败后，均直接 `fail(...)` 终止且未清理 `MusicStreamCache`。
   - **断点 B（本地服务/输出错误与上游源错误未区分）**：`ServiceBackedMusicPlayerBackend` 服务绑定失败（`KiraMusicService.kt#L411`）也调用无参 `onBackendError()`，且 `onPlayerError` 未区分本地音频输出错误（`ERROR_CODE_AUDIO_TRACK_*` / `ERROR_CODE_DRM_*`）与上游网络/解析/解码错误；若盲目对所有 `onBackendError` 顺延并上报失败，会因本机服务受限毒化全部健康脚本并反复发跨平台搜索。
   - **断点 C（`recovery = true` 同源刷新解析期失败 & 快照恢复 `pinnedScriptId` 失败直接终止）**：`playAtIndex` 在 `pinnedScriptId != null` 分支（包括 `onBackendError` 发起的 1 次刷新与冷启快照恢复）一旦解析期抛错，不会退回自动顺延循环。
   - **断点 D（`loadErrorHandlingPolicy` 对 `5xx`/IO 慢重试）**：`KiraMusicService.kt#L341-L357` 仅对 `4xx`/`NonAudio`/`Version`/`Hole` 返回 `C.TIME_UNSET`，对 `5xx` 和 IO 走 Media3 默认 3 次退避重试（数秒阻塞）才进入控制器。
   - **断点 E（搜索页 `canPlayTrack` 前置拦截阻断无同平台脚本时的跨平台换源）**：`MusicSearchScreen.kt#L298-L330` 在点播前先调用 `resolutionPipeline.canPlayTrack(track)`；当用户仅装有支持 `wy` 的脚本且开启自动顺延时，点播 `tx` 曲目会直接被 `canPlayTrack` 拦截提示不支持，根本进不了控制器触发跨平台换源。
   - **断点 F（同平台全挂无跨平台兜底 & 多平台脚本扁平排斥）**：`DefaultAudioResolutionPipeline` 严格局限于同平台；且真实社区脚本通常单脚本同时支持五平台，控制器当前用扁平 `attemptedScriptIds: Set<String>` 记录已试脚本，若直接沿用到跨平台换源会错误排除仍可解析目标平台的多平台脚本。
   - **断点 G（跨平台命中后的全链路身份耦合）**：若采用“保留 `queue[currentIndex]` 原曲 + 维护 `playbackTrack`”方案，必须同步适配 `resolveMissingBytes()`、`switchQuality()`、`MusicQueueSnapshot`、`recordTrackBinding`、`lyricsJob` 竞态、`KiraMusicService` `mediaId`/`customCacheKey` 与全屏 `⬇` 下载按钮边界，否则会触发缓存洞断言崩溃、错配切音质、快照写错配或歌词覆盖。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/MusicCatalogPlatform.kt#L42-L52|Base|检查 `MusicCatalogPlatform` 接口签名与测试实现|`searchTracks(query, limit)` 与 `fetchDiscoverPlaylists(limit)` 均无 `page` 参数；该接口已被 5 个测试文件中 10 处桩直接实现|
|E-2|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/WyCatalogPlatform.kt#L35-L67|Base|检查网易云搜索与发现实现|搜索写死 `offset=0`，发现写死 `cat=全部&order=hot&offset=0`|
|E-3|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/TxCatalogPlatform.kt#L37-L101|Base|检查 QQ 音乐搜索与发现实现|搜索写死 `page_num=1`，发现写死 `sin=0&id=10000000&order=5`|
|E-4|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/KwCatalogPlatform.kt#L32-L56|Base|检查酷我搜索与发现实现|搜索写死 `pn=0`，发现写死 `pn=1&order=hot`|
|E-5|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/KgCatalogPlatform.kt#L38-L66|Base|检查酷狗搜索与发现实现|搜索写死 `page=1`，发现请求 `/plist/index?json=true` 无 `page` 参数且对 30 条结果按 `take(limit)` 截断|
|E-6|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/MgCatalogPlatform.kt#L33-L56|Base|检查咪咕搜索与发现实现|搜索写死 `pageNo=1`，发现写死 `pageNo=1` 在 `maxItems=limit`（18）截断，且第 52 行对空结果抛 `invalidDiscover()`|
|E-7|实验|evidence/live-pagination-probe.txt|2026-12-25 公开接口实网只读探针|五平台分别对比 `page=1` 与 `page=2` 发现歌单及“周杰伦”搜歌|搜歌五平台 `page=1/2` 均返回 20 条且重叠为 0；发现页 WY/TX/KW/KG 翻页重叠为 0，**MG 的 `pageNo=2` 有 121/125 条与 `pageNo=1` 重叠**，而 `pageNo=1` 单次即含 124 条去重歌单，按切片翻页可产出 6+ 页不重复歌单|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicHubScreen.kt#L88-L128|Base|检查发现页刷新逻辑与既有测试 `MusicDiscoverRefreshTest.kt#L35-L106`|刷新仅递增 `reloadNonce` 重拉第 1 页；`LazyVerticalGrid` 无触底加载更多；`MusicDiscoverRefreshTest` 用单卡桩测试“刷新替批、返回空列表必须清旧卡显暂无推荐歌单”|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSearchScreen.kt#L104-L132|Base|检查搜索页状态持有与点播门禁（`#L298-L330`）|`resultsByPlatform` 存在局部 `remember` 中，写死 `limitPerPlatform=20` 无分页；点播前经 `resolutionPipeline.canPlayTrack(track)` 拦截不支持当前平台的曲目|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L431-L450|Base|核对 `music_search` 与 `search/{mode}` 路由|`music_search` 未绑定 `ViewModel`，切 `music_player` 离开组合树即丢弃 `remember` 结果，仅 `rememberSaveable` 的 `query`/`selectedPlatform` 存活|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L928-L1001|Base|追踪 `onBackendError` 与 `MusicStreamCache.kt#L55-L66`|仅 `nonAudio == true` 触发顺延并报失败缓存；HTTP 4xx/5xx、IO、解析解码错、`versionChanged` 刷新失败直接终止，且未调用 `MusicStreamCache.invalidate(identity)`|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L701-L768|Base|追踪 `retryCurrentTrack`、`switchQuality`、`resolveMissingBytes`（`#L841-L851`）与 `playAtIndex`（`#L1108-L1161`）|`pinnedScriptId != null`（含 `recovery=true` 与快照恢复）失败不顺延；`resolveMissingBytes` 与 `switchQuality` 直接依赖 `currentTrack`；候选耗尽硬编码非音频错误文案|
|E-13|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L177-L190|Base|追踪 `onPlayerError`、`loadErrorHandlingPolicy`（`#L341-L357`）与绑定失败（`#L406-L413`）|`onPlayerError` 未区分本地音频输出错与上游源错；服务绑定失败也调用无参 `onBackendError()`；`5xx`/IO 默认退避重试 3 次|
|E-14|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/AudioResolutionPipeline.kt#L240-L398|Base|追踪 `planCandidates`、`canPlayTrack` 与 `MusicQueueSnapshot.kt#L20-L78`、`KiraStreamApp.kt#L334-L345`|`planCandidates` 严格同平台；`canPlayTrack` 在开顺延时仅校验原平台是否有脚本；`MusicQueueSnapshot` 仅持久化 `currentTrack`+`activeScriptId`；控制器当前未注入 `MusicCatalogService`|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|发现页歌单固定源于五平台无翻页参数且全部写死第 1 页；WY/TX/KW/KG 真实分页重叠为 0，MG 必须先校验单次 124 条全集非空再按 `(page-1)*limit` 切片以避免 121/125 重叠及尾页误抛异常；接口须保留旧 2 参抽象方法并新增默认委托分页重载以保持既有 10 处测试桩与并行分支 `m2-core-music` 兼容|E-1 E-2 E-3 E-4 E-5 E-6 E-7 E-8|在 `MusicHubScreen` 以 `hasMore = pageItems.size >= pageSize` 守卫触底加载（不误触发 1 项测试桩），刷新在已知 `hasMore == false` 时先回卷第 1 页再请求、而真实请求返回空列表严格按 F-1 清旧卡|是|
|R-2|已验证|搜歌条目固定源于五平台写死第 1 页且 `MusicSearchScreen` 固定单页 20 条无加载更多；五平台均实测支持 `page=1/2` 且重叠为 0，通过 `MusicCatalogPlatform` 默认委托重载与 `MusicCatalogService.searchPlatformPage` 实现按平台独立翻页，以返回空或去重后新增为 0 终止 `hasMore` 防止尾页死循环|E-1 E-2 E-3 E-4 E-5 E-6 E-7 E-9|单元测试覆盖五平台 `page=1/2` 请求编码、重复条目去重与空/全重复尾页自动收口 `hasMore = false`|是|
|R-3|已验证|搜索页拉起全屏播放页返回丢结果是因为 `music_search` 未绑定 `NavBackStackEntry` 级 `ViewModel`，`resultsByPlatform` 存放在局部 `remember` 中离开组合即释放|E-9 E-10|新增 `MusicSearchViewModel` 绑定 `music_search` 路由，持有关键词、所选平台、五平台结果与分页状态；往返 `music_player` 完整保留，退出搜索页出栈自动销毁|是|
|R-4|已验证|播放失败未自动换源源于 4 类断点：`onBackendError` 仅对 `nonAudio` 顺延（忽略 4xx/5xx/IO/解析解码错/二次 `versionChanged` 且未清 `MusicStreamCache`）、`recovery=true` 与快照恢复走 `pinnedScriptId` 失败直接终止、`onPlayerError`/服务绑定未区分本地输出故障与上游源故障、`loadErrorHandlingPolicy` 对 `5xx`/IO 慢重试|E-11 E-12 E-13|扩展 `onBackendError(..., sourceError: Boolean)` 严格隔离服务绑定失败与本地音频输出错误（`AUDIO_TRACK_*`/`DRM_*` 不报失败不换源）；保留过期/变版 1 次同源刷新契约，刷新解析失败或播放期任意上游/解码错在开顺延且非手动锁源时清缓存、报失败短缓存并顺延；收紧 `5xx` 零退避与 IO 最多 1 次重试|是|
|R-5|已验证|跨平台自动换源（方案 B）需同步解决前置门禁、多平台脚本自排斥与全链路身份耦合：开自动顺延且存在任一可用脚本时 `canPlayTrack` 放行入播（关顺延保持原契约）；按 `(trackKey, scriptId)` 维度记录已试集合避免排斥多平台聚合脚本；跨平台匹配逻辑下沉至 `:core-music` `commonMain` 的纯函数 `CrossPlatformTrackMatcher`（差分过滤伴奏/翻唱/DJ/Remix/Live 与 `>15s` 时长偏差）；保持 `queue[currentIndex]` 为原曲目并维护 `playbackTrack`，同步适配缓存键、`resolveMissingBytes`、`switchQuality`、快照落盘（跨平台不写错配脚本引用）、单曲绑定（仅写同平台）、歌词无竞态回落与 `⬇` 保持原曲离线红线|E-9 E-11 E-12 E-14|在 `specs/changes/` 中以 `MODIFIED` 同步更新 `resolution.music-resolution-pipeline` 与 `resolution.music-source-defaults`，并针对 7 处耦合点逐一建立自动化回归测试|是|

## 选择与限制

1. **接口向后兼容与多端共享边界（回应 M-3 / U-6 / `AGENTS.md` §3）**：
   - `MusicCatalogPlatform` **不改动**既有抽象方法 `searchTracks(query: String, limit: Int = 25)` 与 `fetchDiscoverPlaylists(limit: Int = 18)` 签名，而是新增默认委托重载：
     - `suspend fun searchTracks(query: String, limit: Int = 25, page: Int): List<AudioTrack> = if (page <= 1) searchTracks(query, limit) else emptyList()`
     - `suspend fun fetchDiscoverPlaylists(limit: Int = 18, page: Int): List<MusicDiscoverPlaylist> = fetchDiscoverPlaylists(limit)`
   - 五个真实平台适配器均覆写分页重载；10 处既有测试桩与同仓并行分支 `m2-core-music` 的新平台实现均零破坏编译兼容。
   - 跨平台候选打分与过滤逻辑 `CrossPlatformTrackMatcher` 及受控规划策略置于 `:core-music` `commonMain`（纯函数内核，五端复用），`MusicPlaybackController` 新增可选参数 `catalogService: MusicCatalogService? = null`（`KiraStreamApp` 注入真实实例，既有控制器单测零破坏）。

2. **发现页动态化（U-1，兼顾 F-1 与 `MusicDiscoverRefreshTest`）**：
   - 五平台分页：WY `offset=(page-1)*limit`、TX `sin=(page-1)*limit`、KW `pn=page`、KG `page=$page`（接受服务端 30 条/页按 `take(limit)` 展示，不引入额外有状态缓冲）、MG 先对单次响应去重全集校验非空再按 `(page-1)*limit` 切片（越界返回 `emptyList()` 不误抛 `invalidDiscover()`）。
   - UI 交互：`MusicHubScreen` 维护每平台 `discoverPage` 与 `hasMore`（仅当上次返回条数 `>= PAGE_SIZE` 即 18 条且有新增时为 `true`，确保 1 卡测试桩绝不误触发底部分页）。
     - 点顶部刷新（`music_discover_refresh`）：若上次已知 `hasMore == true` 且 `page < 10`，则翻到 `page + 1` 拉取并替换列表；若上次已知 `hasMore == false` 或已达第 10 页，则在发起请求前先归 1 再拉取第 1 页；无论哪一页，若本次真实请求返回 `emptyList()`，严格遵守 F-1 清空旧卡显示「暂无推荐歌单」（绝不静默重试）。
     - 网格滑到底部且 `hasMore == true`：触发加载下一页并按 ID 去重追加（新增为 0 时置 `hasMore = false`），底部显示加载中/加载失败点击重试/已全部加载。
   - 舍弃：分类筛选栏、推荐理由、轮播 Banner 等非原话功能。

3. **搜歌分页与状态保活（U-2、U-3）**：
   - 新增 `NavBackStackEntry` 级 `MusicSearchViewModel`（参照 `SearchViewModel`），持有 `query`、`selectedPlatform`、五平台 `PlatformSearchPageState(tracks, page, hasMore, isLoadingInitial, isLoadingMore, error, loadMoreError)` 及进行中请求防串台代次。
   - 首次搜索仍并发查五平台第 1 页（每平台 20 条）；切平台浏览或滚到底部且 `hasMore == true` 时仅对当前平台发 `searchPlatformPage(platform, query, nextPage, 20)`，按 `track.key.serialized` 去重追加，返回空或新增为 0 时置 `hasMore = false`。
   - 往返 `music_player` 时 `music_search` 的 BackStackEntry 存活，列表与分页进度原样保留；返回上一级出栈自动销毁。

4. **播放失败全量自动换源与跨平台换源方案 B（U-4、U-5，兼顾 F-2、F-3）**：
   - **开关与零偏好膨胀**：统一受既有「自动顺延」开关控制（默认开，保持 `MusicPreferences` 9 键零变更；关闭自动顺延、手动锁定脚本 `manualOverrideScriptId != null`、离线播放及后台 `preResolveForNext` 均严格禁用同平台与跨平台顺延）。
   - **错误分类与快速恢复**：
     - `KiraMusicService.onPlayerError` 按异常原因与 `PlaybackException.errorCode` 判定 `sourceError`：本地音频输出/DRM 错（`ERROR_CODE_AUDIO_TRACK_*`、`ERROR_CODE_DRM_*`）与 `ServiceBackedMusicPlayerBackend` 服务绑定失败（`KiraMusicService.kt#L411`）均传 `sourceError = false`，直接报错、**绝不**写失败短缓存、**绝不**换源；上游 HTTP `4xx/5xx`、`NonAudio`、`Version`、`Hole`、`ERROR_CODE_IO_*`、`ERROR_CODE_PARSING_*`、`ERROR_CODE_DECODING_*` 传 `sourceError = true`。
     - `loadErrorHandlingPolicy` 对 `HTTP 4xx/5xx`、`NonAudio`、`Version`、`Hole` 立即返回 `C.TIME_UNSET` 零退避交控制器处理，一般 IO 限制最多重试 1 次（兼顾弱网抖动与换源响应速度）。
     - 保留过期（`401/403/410` 且 `expires <= now`）与 `versionChanged` 先执行 1 次同源刷新契约；若非过期、或该次刷新在解析期/播放期再次失败，则清理 `StreamLinks` 与 `MusicStreamCache.invalidate(identity)`，上报 `reportStreamFailure(effectiveTrack.key, scriptId, scriptVersion)`，将 `(effectiveTrack.key.serialized, scriptId)` 记入本轮已试集合后继续顺延。
     - 快照恢复（`!prepared && error == null && manualOverrideScriptId == null`）仅在关闭自动顺延时严格锁定原脚本；开启自动顺延时允许首源失败后继续顺延。
   - **跨平台兜底（方案 B）与 7 处身份耦合收口**：
     - 当同平台所有候选耗尽（或当前无脚本支持原平台）且允许自动换源时，取 `targetPlatforms = effectiveSupportedPlatforms() - originPlatform`，若非空则发起限时 5 秒跨平台检索（`query = "$title $artist".trim()`，每平台上限 5 条），经 `CrossPlatformTrackMatcher` 差分过滤（仅在原曲标题不含 `伴奏`/`纯音乐`/`instrumental`/`karaoke`/`DJ`/`Remix`/`翻唱`/`cover`/`铃声`/`Live` 时拒收带该修饰词的候选；拒绝双端有效时长偏差 `> 15_000 ms` 的候选；要求归一化标题匹配且在原曲有歌手时至少命中 1 位歌手词元），按匹配分排序最多尝试前 3 个跨平台候选曲目（每个候选只试其平台下未试过的健康脚本，以 `attemptedPairs: Set<Pair<String, String>>` 与 `attemptedCrossTrackKeys: Set<String>` 双重防循环且不误排斥多平台聚合脚本）。
     - **7 处耦合全链路明确语义**：
       1. `queue[currentIndex]` 保持原曲目 `originTrack`（不改写用户歌单、不破坏同上下文行定位、红心 `♥` 与加入歌单 `＋` 归属原曲）；`MusicPlaybackUiState` 持有可选 `fallbackPlaybackTrack: AudioTrack?`（以及便捷属性 `effectivePlaybackTrack = fallbackPlaybackTrack ?: currentTrack`），切歌或手动换源时自动清空。
       2. `MusicStreamCache` 与 `StreamLinks` 的 `identity`/`customCacheKey` 严格基于 `effectivePlaybackTrack` 生成，杜绝异平台字节污染原曲缓存。
       3. `resolveMissingBytes()` 与 `switchQuality()` 均以 `effectivePlaybackTrack` 构造 `selectPinned`/`resolve`，确保缓存洞校验 `fresh.identity == source.identity` 与切音质命中当前在播平台。
       4. `MusicQueueSnapshot` 在跨平台播放态落盘时不写入异平台 `activeScriptId`/`scriptVersion`（写 `null`），避免冷启恢复拿跨平台脚本去解原平台曲目。
       5. `recordTrackBinding` 仅在同平台顺延或同平台手动切脚本时写入，跨平台播放绝不污染 `originTrack.key` 的单曲绑定。
       6. 歌词加载：`lyricsJob` 优先加载 `originTrack` 歌词，仅当其明确返回 `null` 且当前仍在同 `generation` 跨平台播放时才回落加载 `fallbackPlaybackTrack` 歌词，杜绝并行返回 `null` 覆盖已载歌词；`KiraMusicService` `mediaId` 维持原曲+`instance` 以保持系统会话元数据稳定。
       7. 全屏 `⬇` 下载按钮保持绑定 `currentTrack`（严格遵守 F-2“离线下载不跨源替换”）；全局轻提示明确告知用户“原平台暂不可用，已切换至「目标平台 · 音源名」播放”；所有同平台与跨平台候选均失败后按真实失败原因给出精准错误文案与「重试 / 手动换源」。
   - **前置门禁更新**：`AudioResolutionPipeline.canPlayTrack(track)` 在开启自动顺延且存在至少一个支持任一平台的已装脚本时返回 `true`（允许搜索页/OST 进入播放并在控制器走同平台→跨平台自动换源）；关闭自动顺延时严格保持原契约（仅放行主源支持平台及单曲有效绑定曲目）。
   - **需同步修订的现有能力条款**：`specs/capabilities/resolution/spec.md` 中的 `resolution.music-resolution-pipeline`（将“绝不执行暗箱跨平台替换”演进为“同平台优先，全失败后透明受控跨平台自动换源”）与 `resolution.music-source-defaults`（开顺延时的 `canPlayTrack` 放行规则），以及 `specs/capabilities/playback/spec.md` 中的 `playback.music-discover`（补充翻页与触底加载）。
