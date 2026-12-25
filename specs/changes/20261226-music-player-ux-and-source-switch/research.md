# 音乐全屏播放页体验优化、1 分钟试听截断防护与多平台手动换源重构调研

Kind: feature
Risk: high
Branch: feat/music-player-ux-and-source-switch
Base: fb218774afaba437f2c78ad606a3c671c25891e5

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「1、有bug啊，为啥有的歌还能查到只有一分钟的？？原曲是四五分钟」|用户本会话消息（排查 1 分钟截断音频问题）|
|U-2|目标|「2、我手动在网易云平台给王力宏的落叶归根换源，还是会解析失败，这里是什么原因？」；随后纠正优化方向：「2、手动换源我感觉你的优化思路有点问题，能不能调研一下别的代码里怎么做的」|用户本会话消息（手动换源体验与开源对标要求）|
|U-3|目标|「2、我们的播放页感觉可以优化一下；你看一下网易云的播放页，他们的封面可以设置全屏；点击歌词页的旁边，就是不直接点歌词也能在跳转至封面页，而且他们的过渡动画很丝滑，然后歌词到了下一句的时候丝滑过渡过去，对应的那一句歌词也会有放大的效果」|用户本会话消息（全屏封面、侧边空白回封面、丝滑过渡与歌词放大）|
|U-4|目标|「3、然后你看一下效果：[图1 停驻预选][图2 滑动中] 这里在滑动的时候是没有那个阴影区的，好像只有淡淡的线；只有预选到某一行的时候才会有显示，而且不深，也没有我们这么宽」|用户本会话消息及两张网易云音乐歌词滚动对比截图|
|U-5|确认|封面模式明确选择方案 A：「1、A」（支持在经典卡片封面与全屏封面之间切换并记忆偏好）；确认立项实施：「ok，确定要做」|用户本会话确认回复|
|U-6|限制|不得干扰其他活跃工作树（如 `m2-core-music`）；严格遵守全局 KMP 微内核边界（`:core-common` 零业务污染、`:core-music` 与 `:core-anime` 零依赖、`commonMain` 零平台 import）、主仓零内嵌第三方 `.js`、离线下载不跨源红线与双域封面缓存隔离（严禁裸 `AsyncImage`）|用户本会话约束及仓库 `AGENTS.md` / `specs/capabilities/` 基线|
|F-1|现状|当前主干 `7f39e466`（tag `v1.8.1`）已具备 `playback.music-player`、`playback.music-lyrics-interaction`、`resolution.music-resolution-pipeline` 与 `resolution.android-parity-and-data`（`MusicPreferences` 9 键、Room `v2`）|仓库 `specs/capabilities/` 与主干源码|

## 用户现场与影响

1. **受影响版本与基线**：当前主干 `origin/main` 为 `7f39e466d10186858ecce716305960109ba410e4`（tag `v1.8.1`），对应已归档能力基线 `playback.music-player`、`playback.music-lyrics-interaction`、`resolution.music-resolution-pipeline` 与 `resolution.android-parity-and-data`。
2. **用户真实观察到的五类痛点**：
   - **1 分钟试听版被当作完整歌曲播放**：原曲时长 4–5 分钟的歌曲，实际播放时进度条变成约 60 秒（或 30 秒）即结束，且不会自动切换到其他可用完整音源，下次重播仍可能命中同一试听缓存。
   - **网易云《落叶归根》（王力宏）手动换源依旧失败**：在全屏页打开「手动换源」后，底部混合列表把网易云无版权/付费失败条目排在最前面，且不展示专辑与时长，用户点选后再次解析失败；且无脚本状态反馈与「恢复自动换源」入口。用户明确否定了“仅仅在平铺列表里简单剔除原平台”的粗糙思路，要求对标成熟开源音乐客户端方案。
   - **播放页封面样式单一**：当前仅支持居中 82% 宽正方形卡片封面，不支持类似网易云的全屏沉浸封面模式（用户已确认方案 A：经典封面 / 全屏封面可切换并记忆）。
   - **歌词页过渡生硬、活跃行无放大、侧边空白点击无法回封面**：封面↔歌词为硬切 `if/else`；活跃歌词推进仅硬切字体与透明度，无丝滑缩放与渐变过渡；点击歌词左右两侧留白或行间空隙时无法返回封面页。
   - **歌词滑动定位框过宽过深且滑动过程中常驻阴影块**：当前一触发拖动即全程固定显示高 `76dp`、宽屏厚重阴影边框块，而用户提供的网易云实拍图显示：滑动过程中仅展示中心淡淡细线 + 左时间 + 右播放按钮（无阴影区），仅在滑动停驻预选到某一句时才淡入更窄、更浅、无重边框的轻量高亮底条。
3. **无法直接取得的信息（现场限制）**：
   - 无法直接读取用户手机当前安装的第三方社区洛雪 `.js` 脚本源码与运行时返回的具体试听 CDN URL（受本地隐私与主仓零内嵌第三方脚本边界限制）。通过五平台公开目录只读探测、主干播控/缓存/匹配器全路径源码审查及开源一手源码核对完成交叉验证。

## 当前实现和替代解释

### 问题一：为什么会出现“原曲 4–5 分钟却只播 1 分钟”的音频？

- **候选解释 A（主因 — 上游返回 HTTP 200 合法试听音频且端侧无真实时长守卫）**：
  - 社区洛雪脚本在遇到 VIP 曲目时，部分上游接口返回合法的 `HTTP 200 audio/mpeg`（或 `audio/mp4`）30s–60s 试听片段。
  - 端侧 `MusicStreamRequest.kt#L42-L45`（`Content-Type` 拒收）与 `MusicStreamCache.kt#L218-L239`（前 64B 魔数嗅探，规则本体 `AudioResponseGuard.kt#L16-L88`）仅拦截非音频文本/HTML/JSON，对合法音频二进制流直接放行。
  - 追踪全路径出口发现 **4 处关键缺陷与竞态点**：
    1. `KiraMusicService.kt#L161-L173`：`playResolvedSource` 预设 `player.playWhenReady = true`（`#L195`），且在 `STATE_READY` 回调时**先无条件调用 `cache?.confirmAudio(customCacheKey)`**，随后才通知 `controller.onBackendPlaybackStateChanged(...)`。此外 `MusicStreamCache.kt#L247-L249` 在 `STATE_READY` 前已写入未确认分片；若 `STATE_READY` 命中试听却未先跳过 `confirmAudio`、立即 `stopMedia()` + `cache?.invalidate(...)` 并阻断 `onIsPlayingChanged(true)` 抢跑，将产生首帧漏音、状态闪跳或脏缓存确认。
    2. `MusicPlaybackController.kt#L947-L961`（`onBackendPlaybackStateChanged`）与 `#L1643-L1655`（每 200ms 轮询的 `samplePosition()`）：两者在 `durationMs > 0L` 时均无条件覆写可变 `state.durationMs`。因此 `TrialClipPolicy` 的**预期时长绝不可取自可变 `state.durationMs`**，必须取自不可变曲目元数据。
    3. 跨平台替播期预期时长优先级（`MusicPlaybackController.kt#L1614`、`#L1626`）：`backend.playMedia` 传入 `originTrack`（保通知元数据）但实际在播为 `effectivePlaybackTrack`。当跨平台命中咪咕（`durationMs == 0L`）时，预期时长必须采用 `effectivePlaybackTrack.durationMs.takeIf { it > 0L } ?: originTrack.durationMs`，否则咪咕试听会因 `0L` 绕过守卫。
    4. 在播切换音质（`MusicPlaybackController.kt#L800-L836`，`switchQuality()`）与离线下载（`MusicOfflineManager.kt#L550-L680`）：
       - `switchQuality()` 通过 `start(...)` 切新音质后进入同一 `STATE_READY` 路径。若用户从正常 128k 切至 VIP FLAC 却命中 60s 试听，按既有 `playback.music-transition` 契约“换质解析失败保留原流”，不应静默跨平台换歌，而应在 `switchQuality` 链路中识别试听并提示/回落（或停止并给出试听提示且不破坏原音质偏好）。
       - `MusicOfflineManager.kt#L550-L680` 为 `:core-music` 纯 HTTP 字节写入器，无容器解码器，无法在下载流中探测真实音频时长；若上游对离线下载返回 60s 试听音频，会落盘 `COMPLETED` 并因 `!isOfflinePlayback` 豁免而保留。此项属本轮明确披露的已知限制（离线下载严禁跨源且不引入端侧解码器）。
- **候选解释 B（叠加放大因素 — 咪咕旧接口无时长字段与跨平台排序平局逻辑）**：
  - `MgCatalogPlatform.kt#L38` 使用 `search_all.do`，实网探测证实其响应无 `duration` 字段，`MgCatalogPlatform.kt#L213` 解析恒为 `0L`。
  - `CrossPlatformTrackMatcher.kt#L77-L85` 与 `#L112-L125` 对单边 `0L` 跳过 15s 护栏且将 `durationGap` 置为 `0L`（有有效时长候选最高获得 `durationBonus = 15`）；但当歌手/标题得分差或平局出现时，`durationGap = 0L` 会在 `.thenBy { it.durationGap }` 中反而优于误差 1–2s 的已验证完整时长候选。
  - **为何不迁移咪咕搜索至 `jadeite.migu.cn`（方案对比）**：直读 `lyswhut/lx-music-mobile/src/utils/musicSdk/mg/musicSearch.js` 显示其已将 `search_all.do`（`#L18-L110` 注释段）迁移至 `jadeite.migu.cn/music_search/v3/search/searchAll`（`#L112-L195`，解析 `data.duration`），但该新版接口依赖定制签名头/设备标识（`sign`/`timestamp`/`aversionid`/`uid`），引入目录协议签名迁移会显著扩大变更面与上游风控风险；相比之下，保留 `MgCatalogPlatform` 现状、在 `CrossPlatformTrackMatcher` 中将 `durationMs == 0L` 明确排在已验证时长候选之后（并设 `durationGap = Long.MAX_VALUE`）叠加播放就绪期 `TrialClipPolicy` 守卫，风险更低且覆盖所有平台试听流。
- **可证伪对照实验与 `TrialClipPolicy` 反例边界矩阵**：
  - 推翻条件：在现有代码上构造 `origin.durationMs = 240_000L`、后端 `STATE_READY` 回调 `player.duration = 60_000L`，若未执行 `confirmAudio` 且触发换源，则推翻候选解释 A。源码核实直接证实当前必然写入缓存且不换源。
  - 边界对照矩阵（确保不误杀合法短曲）：
    - 原曲 `45s` 合法短曲，实测 `45s` → 放行（`expectedDurationMs < 90_000L` 豁免）。
    - 目录未知时长 `0L`，实测 `60s` → 放行（无预期基线不猜错）。
    - 播放器尚未产出有效时长 `actualDurationMs <= 0L` 或离线本地文件 `isOfflinePlayback == true` → 放行。
    - 原曲 `300s`，实测 `30s` / `60s` → 判定试听截断（`expected >= 90s` 且 `actual <= 65s`）。
    - 原曲 `120s`，实测 `60s` → 判定试听截断（`expected >= 90s`、`actual <= 65s` 且缺失 `60s`）。
    - 原曲 `300s`，实测 `120s`（不足 45% 且缺失 ≥ 60s）→ 判定严重截断。
    - 原曲 `240s`，实测 `200s`（正常版本差异，比例 83%）→ 放行，不误杀。

### 问题二：为什么网易云《落叶归根》手动换源仍失败？开源客户端如何设计？

- **实网探测验证**：见 `evidence/five-platform-probe-20261226.md`。网易云原版 `25642946` `st = -200`（无版权下架），搜索首位 `25642234`（Live 版）`fee = 1` 匿名返回 `code=-110, url=NONE`；而 `tx`/`kw`/`kg`/`mg` 均有录音室原版。
- **当前实现缺陷与隐藏耦合路径**：
  1. `MusicPlayerSheets.kt#L241-L370`：`ManualSourceSwitchSheet` 将五平台结果（`wy` 排首位）混成单一平铺列表，缺专辑与时长、无平台 Tab、无搜索词编辑、无脚本生效/失败状态展示、无「恢复自动换源」入口。
  2. **「恢复自动换源」必须同步清除持久化单曲绑定**：追踪 `switchCurrentTrackScript` → `playAtIndex`（`MusicPlaybackController.kt#L1420-L1426`）可见，手动选脚本成功后会调用 `resolutionPipeline.recordTrackBinding(...)` 写入 `MusicPreferences`（`KEY_TRACK_SOURCE_OVERRIDES_JSON`）；而 `DefaultAudioResolutionPipeline.buildOrderedPlatformScripts`（`AudioResolutionPipeline.kt#L450-L455`）始终优先尝试 `validBound` 再尝试 `primary`。因此仅清内存 `manualOverrideScriptId` 会立即重新命中旧绑定，必须同时经 `AudioResolutionPipeline` 新增清除接口移除该曲 `TrackSourceBinding`（及必要时清理该曲失败短缓存）。
  3. **近期失败脚本态的数据通道**：`DefaultAudioResolutionPipeline.failureExpirations`（`AudioResolutionPipeline.kt#L127`）为私有状态；需在 `AudioResolutionPipeline` 提供只读查询方法 `recentFailedScriptIds(trackKey: AudioTrackKey): Set<String>`（或同步映射至 `MusicPlaybackUiState`），以便换源面板展示同平台脚本的当前生效 / 手动锁定 / 近期失败状态。
  4. **禁用当前同曲口径与离线引导兼容**：`MusicPlayerScreen.kt#L499` 在跨平台替播态引导用户通过「更多 → 换源」将队列槽显式切换到跨平台候选以便下载。因此换源列表**仅禁用 `track.key == currentTrack.key`**（队列原曲本身），**绝不禁用 `effectivePlaybackTrack.key`**（正在替播的跨平台候选），用户仍可点选该跨平台候选将其切换为当前队列曲目。
- **开源一手源码对照与适用差异**：
  - `lyswhut/lx-music-mobile` (`MusicToggleModal.tsx`)：采用多平台 Tab（保留原平台 Tab 供挑选同平台其他版本，禁用与当前曲相同 ID 的条目），候选行展示歌名 · 歌手 · 专辑 · 时长。
  - `algerkong/AlgerMusicPlayer` (`ReparsePopover.vue`、`resolver.ts`、`mediaProbe.ts`)：`ReparsePopover.vue` 展示各源可用性/当前源/解析中状态与一键清除自定义源恢复自动解析（注：其 UI 本身不带“失败历史徽标”，KiraStream 结合自有 `failureExpirations` 补充近期失败态）；其 `resolver.ts` + `mediaProbe.ts` 采用播前 `<audio preload="metadata">` 探针及对称 `±3s` 容差，与 KiraStream 适用差异在于：移动端播前额外探测会增加冷播延迟并触发签名防盗链，故 KiraStream 改为零额外请求的 ExoPlayer `STATE_READY` 实测时长守卫 + 宽松防误杀阈值。
  - `maotoumao/MusicFree` (`sourceResolver.ts`)：对降级/替代流隔离标记，不污染原曲精确缓存桶。

### 问题三、四、五：全屏封面、丝滑过渡与歌词放大、侧边点击失效、两阶段定位条

1. **全屏封面与偏好注入边界（`MusicPlayerScreen.kt#L95-L355`、`MusicPorts.kt#L441-L452`、`MusicCoverImage.kt#L45-L84`）**：
   - `MusicPreferences.ALL_KEYS` 当前为 9 键，新增第 10 键 `KEY_FULL_SCREEN_COVER_ENABLED = "music_full_screen_cover_enabled"`（默认 `false` 保持经典卡片封面，零 Room 迁移、与 25 旧键零交集）。
   - `MusicPlayerScreen.kt#L95-L103` 当前未将 `MusicPreferences` 作为参数传入（调用点：`KiraNavGraph.kt#L532`、`MusicPlayerLyricsUxTest.kt#L358`、`MusicCatalogAndFallbackUiTest.kt#L564`）。新增带默认值的可选参数 `preferences: MusicPreferences? = null`（内部回退 `app?.musicPreferences`），既保持既有调用点源码兼容，又支持单测确定性注入。
   - 全屏封面态复用 `MusicCoverImage`（走 `app.musicImageLoader`、零裸 `AsyncImage`、双域盘缓存隔离），叠加底部暗色渐变遮罩保障文字与按钮对比度；当 `track?.coverUrl` 为空时直接平滑回落至既有动态深色渐变背景（避免全屏大块灰色占位底板）；切至歌词态时在 API 31+ 使用 `Modifier.blur` 叠加暗色遮罩，API <31 使用平滑加深暗色遮罩降级。
2. **封面↔歌词过渡与活跃歌词放大（`MusicPlayerScreen.kt#L328-L355`、`MusicLyricsView.kt#L276-L300`）**：
   - 将 `MusicPlayerScreen.kt#L328` 的硬切 `if (showLyrics)` 升级为 `AnimatedContent`（平滑淡入淡出 + 轻微缩放），同时确保首帧定位契约（`MusicPlayerLyricsUxTest.kt#L118-L127` 切歌词后 `+32ms` 直接呈现当前第 18 行且不现第 0 行）不因过渡动画被破坏。
   - 活跃歌词放大采用 `animateFloatAsState` 驱动 `graphicsLayer { scaleX; scaleY; transformOrigin = TransformOrigin.Center }` + `animateColorAsState` 颜色过渡，保证 60fps 丝滑且不引发行高跳变与文本重排；左右留白适配放大后边界避免文字裁切。
3. **侧边留白与行间空隙点击回封面失效（`MusicLyricsView.kt#L212-L256`）**：
   - 前景 `LazyColumn(fillMaxSize)` 拦截了左右 `56dp` 留白与 `18dp` 行隙的触控事件，导致底层 `lyrics_blank_tap_area` 收不到点击（既有 `MusicPlayerLyricsUxTest.kt#L171-L176` 直接点底层节点才未暴露）。
   - 在 `LazyColumn` 上附加 `pointerInput(Unit) { detectTapGestures { ... } }` 并**通过 `rememberUpdatedState` 读取 `isScrubbing` 与 `onToggleBackToCover`**（防止 `pointerInput(Unit)` 闭包捕获陈旧状态），确保真实点击侧边留白/行隙在静置态回封面、定位态收起定位条，且不干扰纵向拖动与子项点击语义。
4. **网易云两阶段定位条与测试标识兼容（`MusicLyricsView.kt#L228-L360`、`MusicPlayerLyricsUxTest.kt#L209-L216`）**：
   - 当前定位条全程显示 `height(76.dp)`、`horizontal = 8.dp`、带描边厚阴影框；按用户截图拆为两阶段：
     - 阶段 1（`isScrubbing && (isDragging || listState.isScrollInProgress)`，滑动/惯性中）：**无阴影底框**，中心仅展示极细极淡水平参考线（`lyrics_scrub_hairline`）+ 左 `mm:ss`（`lyrics_scrub_time_btn`）+ 右 `▶`（`lyrics_scrub_play_btn`）。
     - 阶段 2（`isScrubbing && !isDragging && !listState.isScrollInProgress`，停驻预选）：平滑淡入更浅、更窄、无硬描边的紧凑高亮底条（`lyrics_scrub_settled_pill`，单行紧凑高度 / 双语自适应），水平细线淡出，左右按钮保持可点。
   - 整体定位覆盖层保留语义标识（`lyrics_scrub_bar` 挂于定位覆盖层容器以兼容既有 `swipeUp + 200ms` 存在性契约，另以 `lyrics_scrub_hairline` 与 `lyrics_scrub_settled_pill` 精确区分两阶段视觉并由新单测分别断言）。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L157-L195|7f39e466|审阅 `playResolvedSource` 与 `STATE_READY` 回调链|预设 `playWhenReady=true` 且在 `STATE_READY` 零时长校验即先 `cache?.confirmAudio(customCacheKey)`，再调 `onBackendPlaybackStateChanged`|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L947-L961|7f39e466|审阅 `onBackendPlaybackStateChanged` 实现|当 `durationMs > 0L` 时无条件覆盖 `cur.durationMs`，无试听截断判定与自动换源|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1614-L1655|7f39e466|审阅 `start()` 与 200ms 轮询 `samplePosition()`|`samplePosition()` 同样用 `backend.currentDurationMs()` 覆盖 `state.durationMs`；`backend.playMedia` 传 `originTrack` 而非 `playbackTrack`|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicStreamRequest.kt#L42-L45|7f39e466|审阅播放响应 `Content-Type` 守卫|仅按 `AudioResponseGuard.isRejectedContentType` 拒收非音频 MIME，合法音频直放行|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicStreamCache.kt#L218-L249|7f39e466|审阅前 64B 魔数嗅探与分片写入|仅拦截文本签名，并在 `STATE_READY` 前向未确认条目写入流分片|
|E-6|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/MgCatalogPlatform.kt#L35-L42|7f39e466|审阅咪咕搜索接口与 `parseSong` 时长解析|调用 `search_all.do`，`#L213` 在无 `duration` 字段时解析恒为 `0L`|
|E-7|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/CrossPlatformTrackMatcher.kt#L77-L125|7f39e466|审阅跨平台匹配时长护栏与排序|单边 `0L` 跳过 15s 护栏且设 `durationGap = 0L`，虽少 `durationBonus`（0..15），在平局或分差小场景可凭 `durationGap = 0L` 优先|
|E-8|实验|evidence/five-platform-probe-20261226.md|2026-12-26 macOS 实网对照与截图记录|以「王力宏 落叶归根」探测 5 平台目录并核对用户两张网易云歌词截图|WY 原版 `st=-200`、Live 受限，TX/KW/KG/MG 均有原版且 MG 无时长字段；截图显示滑动仅细线、停驻现轻量窄底条|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerSheets.kt#L241-L370|7f39e466|审阅 `ManualSourceSwitchSheet` 实现|平铺混合 5 平台（WY 排最前）、缺专辑与时长、无平台 Tab、无搜索词编辑、无脚本状态与一键恢复自动换源|
|E-10|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/AudioResolutionPipeline.kt#L125-L165|7f39e466|审阅失败缓存与脚本排序（配合 `#L425-L465`）|`failureExpirations` 私有未暴露给 UI；`buildOrderedPlatformScripts` 优先使用持久化的 `TrackSourceBinding`|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L800-L875|7f39e466|审阅 `switchQuality`、`switchCurrentTrackScript` 与 `switchCurrentTrackCandidate`|`switchCurrentTrackScript` 成功后持久化单曲绑定；`switchQuality` 经 `start()` 切质|
|E-12|外部|https://github.com/lyswhut/lx-music-mobile/blob/master/src/screens/Home/Views/Mylist/MusicList/MusicToggleModal.tsx|2026-12-26|读取 LX Music 手动换源弹窗源码|采用多平台 Tab（保留原平台并禁用同 ID），展示歌名/歌手/专辑/时长|
|E-13|外部|https://github.com/lyswhut/lx-music-mobile/blob/master/src/utils/musicSdk/mg/musicSearch.js|2026-12-26|读取 LX Music 咪咕搜索源码|旧版 `search_all.do`（`interval: null`）已注释，现行改用带签名的 `jadeite.migu.cn/music_search/v3/search/searchAll` 解析 `data.duration`|
|E-14|外部|https://github.com/algerkong/AlgerMusicPlayer/blob/main/src/renderer/components/player/ReparsePopover.vue|2026-12-26|读取 AlgerMusicPlayer 单曲换源浮层源码|展示单曲各源可用性/当前源/解析中状态及一键清除自定义源恢复自动解析（不含失败历史徽标）|
|E-15|外部|https://github.com/algerkong/AlgerMusicPlayer/blob/main/src/renderer/services/musicSource/mediaProbe.ts|2026-12-26|读取 AlgerMusicPlayer 媒体时长探针与 `resolver.ts` 源码|使用播前 `<audio preload="metadata">` 探针与对称 `±3s` 容差拒收试听流并顺延下一源|
|E-16|外部|https://github.com/maotoumao/MusicFree/blob/master/src/core/player/sourceResolver.ts|2026-12-26|读取 MusicFree 音源解析器源码|对降级/替代流隔离标记，防止非精确流污染精确缓存|
|E-17|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerScreen.kt#L95-L355|7f39e466|审阅 `MusicPlayerScreen` 签名、封面舞台与 `#L495-L505` 离线引导|未直接传 `MusicPreferences`；仅居中卡片封面且 `if (showLyrics)` 硬切；跨平台替播态引导用户通过「更多 → 换源」手切以离线下载|
|E-18|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/port/MusicPorts.kt#L441-L452|7f39e466|审阅 `MusicPreferences.ALL_KEYS` 定义|当前为 9 个 `music_*` 键，尚无全屏封面偏好键|
|E-19|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicLyricsView.kt#L212-L360|7f39e466|审阅歌词列表层级点击、活跃行样式、定位条与 `MusicPlayerLyricsUxTest.kt#L171-L216`|前景 `LazyColumn` 挡住 `lyrics_blank_tap_area`；活跃行无缩放动画；定位框全程常驻 `76dp` 重边框底块|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|主干 `KiraMusicService` 在 `STATE_READY` 零时长校验先 `confirmAudio` 写缓存，`MusicPlaybackController` 的 `onBackendPlaybackStateChanged` 与 `samplePosition()` 均无试听截断守卫且覆写 `state.durationMs`；跨平台命中咪咕 `0L` 还需回退 `originTrack.durationMs`，且 `CrossPlatformTrackMatcher` 对 `0L` 未降权|E-1 E-2 E-3 E-4 E-5 E-6 E-7 E-13 E-15 E-16|引入纯函数 `TrialClipPolicy`（基于不可变元数据时长、排除 `< 90s` 短曲/未知时长/离线本地文件），在 `confirmAudio` 前拦截并立即停播清缓存，并在 `CrossPlatformTrackMatcher` 对 `0L` 候选降权；单测覆盖边界矩阵与 `switchQuality` 试听出口|是|
|R-2|高可信推断|用户现场遇到的“4–5 分钟曲目只播 1 分钟”由第三方社区脚本对 VIP 曲目返回合法 HTTP 200 试听流叠加主干无时长守卫共同引发|E-1 E-2 E-4 E-5 E-15|无法直接查看用户私有脚本；端侧零额外请求的时长守卫可通用拦截并顺延，若全源皆为试听则有界报错|是|
|R-3|已验证|网易云《落叶归根》原版下架且 Live 受限，`ManualSourceSwitchSheet` 平铺混合缺分组/专辑/时长/搜索编辑/状态反馈与「恢复自动换源」；且「恢复自动换源」须同步清除持久化 `TrackSourceBinding`，列表仅可禁用 `currentTrack.key` 不可禁用 `effectivePlaybackTrack.key`|E-8 E-9 E-10 E-11 E-12 E-14 E-17|在 `AudioResolutionPipeline` 补齐单曲绑定清除与近期失败脚本只读查询；重构换源面板为顶部同平台脚本状态+一键恢复自动换源，下方 5 平台 Tab + 可编辑搜索词 + 含专辑/时长的候选列表|是|
|R-4|已验证|全屏封面双模式（默认经典、可切全屏并记忆）需在 `MusicPreferences` 扩展第 10 键（`music_full_screen_cover_enabled`，零 Room 迁移），`MusicPlayerScreen` 通过可选 `preferences` 参数兼容注入，全屏封面复用 `MusicCoverImage`（空封面回落动态渐变），切歌词在 API 31+ 模糊、API <31 深暗遮罩降级|E-17 E-18|同步更新 `MusicCorePoliciesAndCatalogTest` 键集断言与 `resolution.android-parity-and-data` 能力文档，验证零裸 `AsyncImage`|是|
|R-5|已验证|歌词侧边/行隙点击回封面失效由前景 `LazyColumn` 拦截点击导致；活跃行缺平滑缩放动画；定位条需拆分为“滑动中细线态”与“停驻预选轻量窄条态”两阶段过渡并兼顾既有测试与 `rememberUpdatedState` 闭包正确性|E-8 E-19|在 `LazyColumn` 附加使用 `rememberUpdatedState` 的空白点击手势，用 `graphicsLayer` 动画实现活跃行平滑放大，按 `isDragging \|\| isScrollInProgress` 分层渲染两阶段定位条并在单测实测真触控点击左右留白与两阶段切换|是|

## 选择与限制

1. **试听截断校验放在何处（方案对比）**：
   - *替代方案 A（对标 `AlgerMusicPlayer` 播前额外发探针请求解析元数据）*：拒绝。移动端额外请求拉高冷播延迟并易触发防盗链/一次性签名 URL 失效。
   - *采用方案 B（ExoPlayer `STATE_READY` 产出真实 `player.duration` 时、调用 `confirmAudio` 之前经纯函数 `TrialClipPolicy` 校验）*：零额外网络请求、不延迟正常起播。预期时长取不可变 `effectivePlaybackTrack.durationMs.takeIf { it > 0L } ?: originTrack.durationMs`（绝不读可变 `state.durationMs`）。命中截断时跳过 `confirmAudio`、立即停播并驱逐 `MusicStreamCache` 与 `StreamLinks`、上报失败短缓存；若为普通在线起播且 `autoFallbackEnabled && manualOverrideScriptId == null` 则自动顺延下一脚本/跨平台候选；若为在播 `switchQuality` 触发试听则按“换质失败”提示并保持/回落不跨平台换歌；若处于手动锁源或关闭自动顺延则不静默换源，明确报错「疑似仅返回试听片段（xx秒），请手动换源」；全部候选耗尽按既有上限有界终止，绝不死循环。
2. **手动换源重构方案对比**：
   - *替代方案 A（保留平铺列表仅过滤原平台）*：已被用户明确否决。
   - *采用方案 B（LX Music 5 平台 Tab + Alger 清除自定义源 + KiraStream 失败态只读查询）*：顶部展示当前平台已装脚本（当前生效 / 手动锁定 / 近期失败）与条件显示的「恢复自动换源」（清 `manualOverrideScriptId` + 移除该曲持久化 `TrackSourceBinding` + 清该曲失败缓存后重新走自动解析）；下方为可编辑搜索词框 + 5 平台 Tab（保留原平台 Tab，原平台失败或无支持脚本时默认预选首个可用他平台 Tab，并标明各平台脚本支持状态），候选行展示封面、歌名、歌手、专辑、时长（`mm:ss`，未知显示 `--:--`），仅禁用 `track.key == currentTrack.key` 以保留跨平台替播态手切离线下载通路。
3. **咪咕 `0L` 时长与协议稳定性取舍**：
   - 保留 `MgCatalogPlatform` 现有 `search_all.do`（不引入带签名的 `jadeite.migu.cn` 协议风险），在 `CrossPlatformTrackMatcher` 中对 `origin.durationMs > 0L && cand.durationMs == 0L` 的候选明确降权（排在已验证时长候选之后并置 `durationGap = Long.MAX_VALUE`），配合 `TrialClipPolicy` 兜底。
4. **已知限制与剩余未知**：
   - **离线下载流试听截断（未纳入本轮）**：`MusicOfflineManager` 为纯 HTTP 字节落盘器，无容器时长解码能力且严禁跨源替换。若上游在离线下载时返回合法 60s 试听音频，本轮无法在下载期自动拦截（播放期 `!isOfflinePlayback` 亦不对已落盘离线文件自动在线换源），记录为显式残余风险。
   - **双 `MusicPlaybackController` 架构边界**：仓库同时存在 Android `:app` 控制器与供 iOS 使用的 `:core-music` 共享 `MusicPlaybackController`。本轮将纯函数 `TrialClipPolicy`、`CrossPlatformTrackMatcher` 改进、`AudioResolutionPipeline` 查询/解绑方法与 `MusicPreferences` 第 10 键落入 `:core-music` `commonMain`（保持四端编译与 KMP 边界全绿），播控接入与全屏 UI 优化聚焦 Android `:app`，`:core-music` 共享控制器与 `apps/ios` SwiftUI 视图留待后续 iOS 同步迭代（非目标）。
   - **Android 12 以下（API < 31）模糊限制**：`Modifier.blur()` 仅 API 31+ 生效，API 26–30 全屏封面切歌词态使用加深暗色遮罩降级保障可读性。
   - **实网验证边界**：五平台探测来自开发机实网；用户手机私有第三方脚本可用性不可控，端侧以确定性单测与 Robolectric UI 测试覆盖全部分支。
