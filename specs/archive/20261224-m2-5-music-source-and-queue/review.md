# 独立复核记录

Review: INDEPENDENT
独立基线: 最小结果：1)默认推荐音源一键启用与自定义默认/排序/启停；2)假200非音频拦截与同平台优先级自动顺延透明提示；3)单曲音源持久化；4)播放按钮300ms延迟显圈防抖；5)歌单上下文切歌（异单替换/同单切索引）；6)搜索与OST单曲插播不冲毁队列；7)下一首播放；8):core-music收口AudioResolutionPipeline。保留：微内核隔离、零内嵌第三方.js、零暗箱跨平台替换、PipePipeExtractor留待M3、Room v2无损/离线优先/缓存隔离/快照脱敏。排除：M3能力、跨平台自动替换、内嵌脚本、Gapless/Crossfade/双播放器重构、队列拖拽/加队尾/批量加队、整套Spotube重写、破Room v2、桌面/后端无关改动。
Digest: 916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910
Approval-Digest: 916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910

|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|调研|调研|m25-research|a1e05450f6bcdff37bb2f7305efc2d45b85fa522de532b0831c8ade5f2c0164f|撤回未授权2槽LRU并保留单槽与32MB上限后全文自洽，F-1/F-2能力出处真实可查；原地非音频拦截、5入口、不自动联网与存储兼容均已闭环。|单活动槽在连续顺延切脚本时的VM冷启延迟缺量化基线，非音频免退避重试需在plan落实。|通过|
|范围|范围|m25-scope|6424f6e01369c942308cab332690d2d9f1bc2227be1036787e75038d4d241f51|I-1至I-8完整覆盖盲审基线且无越界：2槽LRU已撤回，顺延透明提示与F-1/F-2出处补齐，I-2/I-5拆为REQUIRED，独立基线忠实。|连续「下一首播放」顺序、搜索重曲插播及空态不再提示边界，需在后续AC与方案中明确。|通过|
|方案|产品|m25-prod|916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910|6项前轮问题已全部闭环：加载期迷你条保播放态并300ms防抖、全局提示覆盖列表页、播放全部/重复曲目/随机插队及0源恢复均自洽，无新增阻断。|国内直连默认仓库无镜像易超时；LIFO、默认开顺延与会话隐藏3项待决交互待用户审批确认。|通过|
|方案|技术|m25-tech|916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910|原2阻塞4高危2次要问题均已在方案、验收与测试计划闭环修正，零偏移嗅探、管线解耦、随机态插队、加载期迷你条与快照兼容均与源码对齐，无剩余阻塞。|冷门源非常规响应头漏放/误杀，单槽首次顺延有切槽延迟，回退旧基线会降级清空含新字段队列快照。|通过|
|方案|测试|m25-qa|916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910|原6项问题已闭环：改用现有替身并补偏移0魔数与离线顺延、SHUFFLE插队实播、经真实路由策略的防抖及失败缓存/LRU/9键/dexdump断言。|本地AVD受控冒烟无法穷举所有社区源防盗链与弱网抖动，仍需关注单槽QuickJS切源冷启耗时。|通过|

|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|调研|Major|research.md#E-4/E-15|未解释 `MusicStreamRequest` 禁降级仍进 ExoPlayer 的原因，且遗漏 `MusicOfflineManager` 假 200 写盘|补 OkHttp UA curl 证据与 `E-15` 离线首包拦截|已复核|m25-research 第二轮与第三轮复核闭环|
|REV-2|调研|Major|research.md#R-1/R-2|独立前置 `StreamUrlProber` 增加健康曲 RTT 与一次性直链二次请求风险|改播放/下载真实首包原地校验，零额外 RTT|已复核|m25-research 第二轮与第三轮复核闭环|
|REV-3|调研|Major|research.md#E-17/E-18|遗漏 `RelatedOstPreviewSheet`、`LibraryHubScreen` 入口与「进入页面不自动联网」契约冲突|补 `E-17`/`E-18` 全 5 入口与显式点击一键启用|已复核|m25-research 第二轮与第三轮复核闭环|
|REV-4|调研|Minor|research.md#E-19|本地 Room 歌单复合主键防重复与 `MusicPreferences`/`MusicQueueSnapshot` 兼容未显式核实|补 `E-19`、9 键零交集与 `version == 1` 向后兼容|已复核|m25-research 第二轮与第三轮复核闭环|
|REV-5|范围|Blocker|spec.md#I-2|将未授权的 QuickJS 2 槽 LRU 伪装为 `USER` 且缺乏单槽冷启实测证据|撤回 2 槽 LRU，保持单活动槽与 32 MB 上限不变|已复核|m25-scope 第三轮复核确认已从 spec.md 与 research.md 完整撤回|
|REV-6|范围|Major|spec.md#I-2/I-3|范围表漏写「多源顺延命中备源时的透明提示（告知命中源名）」|于 `I-3` 显式补回命中备源透明提示行为|已复核|m25-scope 第三轮复核确认 `I-3` 已补齐|
|REV-7|范围|Minor|spec.md#I-6|部分既有能力缺 `F-*` 现状出处，且未显式列出 Phase 2 `PipePipeExtractor` 留待 M3|于 `research.md` 补 `F-1`/`F-2` 并于 `I-8` 显式关联|已复核|m25-scope 第三轮复核确认 `F-1`/`F-2` 与 `I-8` 闭环|
|REV-8|范围|Minor|spec.md#I-1/I-3/I-5|防回归支撑项（离线拦截、搜索/OST 多源放行）与内部工程细节混入 `USER` 行|拆分 `I-2`/`I-5` 为 `REQUIRED`，内部细节下沉 `plan.md`|已复核|m25-scope 第三轮复核确认拆分与下沉到位|
|REV-9|方案|Blocker|spec.md#AC-4/plan.md/test-plan.md#V-10.a|加载期 `isPlaying == false` 导致 `MiniPlayerVisibilityPolicy` 误落暂停+X 或隐藏且全屏 0–299 ms 显播放三角|将 `isResolving` 与 `isBuffering` 纳入播放意图并加专属转圈 `testTag`，经真实路由策略与虚拟时钟验证|已复核|m25-prod/m25-tech/m25-qa 第二轮均确认闭环|
|REV-10|方案|Blocker|plan.md#最小替代与推荐(1)(2)|`activeOverrideScriptId` 语义混用与 `playAtIndex` 复位阻断假 200 自动顺延或引发循环|分离 `manualOverrideScriptId` 与 `activeScriptId`，透传 `attemptedScriptIds` 支撑 A→B→C 与 `retryCurrentTrack`|已复核|m25-tech 第二轮确认闭环|
|REV-11|方案|Blocker|plan.md#最小替代与推荐(1)/test-plan.md#V-1.a/V-2.a|文本魔数未限偏移 0、离线 `200` 先 `truncatePart` 及跨源顺延复用 `.part` 会损坏文件，且仓库未引入 `MockWebServer`|严格限偏移 0 预读与 `PushbackInputStream`、离线先嗅探再截断且跨源清 `.part` 重下，改用 OkHttp `Interceptor` 与 Ktor `MockEngine`|已复核|m25-tech 与 m25-qa 第二轮确认闭环|
|REV-12|方案|Blocker|spec.md#AC-5/plan.md/test-plan.md#V-12.a|`PlayMode.SHUFFLE` 下「下一首播放」被随机覆盖，且漏测前置去重与 5 处 UI 接线|引入 `pendingPlayNextCount` 保障 `SHUFFLE` 优先预加载并实播，补前置去重与 5 入口接线断言|已复核|m25-tech 与 m25-qa 第二轮确认闭环|
|REV-13|方案|Major|spec.md#AC-2/AC-5/plan.md|`statusNotice` 仅在全屏页消费，列表页触发顺延与连续「下一首播放」无反馈或漏触发|升级为递增序号 `NoticeEvent(id, message)` 并上提至 `KiraNavGraph` 全局宿主（全屏互斥接管）|已复核|m25-prod 第二轮确认闭环|
|REV-14|方案|Major|spec.md#AC-5/plan.md/test-plan.md#V-13.a|遗漏「播放全部」与待播队列弹窗，在线重复曲目 `LazyColumn` key 崩溃且 `playFromContext` 仅按 key 误判当前曲|纳入 `playAllFromContext`/`playQueueIndex`，在线列表改 `itemsIndexed` key 并按 `(track.key, occurrenceOrdinal)` 定位|已复核|m25-prod 与 m25-tech 第二轮确认闭环|
|REV-15|方案|Major|spec.md#AC-3/plan.md/test-plan.md#V-7.a/V-8.a/V-9.a|0 源一键启用缺防连点/失败恢复与 OST 自动刷新，关顺延时 OST 无 `AudioTrackKey` 语义冲突且漏测搜索/OST 零自动联网|补防连点与「重试/前往音源配置」、OST 兜底与自动刷新、拆清关顺延 OST/搜索边界并按独立仓库 `MockEngine` 测 4 页零请求|已复核|m25-prod 与 m25-qa 第二轮确认闭环|
|REV-16|方案|Major|plan.md#最小替代与推荐(2)|`AudioResolutionPipeline` 未衔接 `MusicSourceSession` 缓存绕过/直链复用/`exactQuality`/`onHole`，`ScriptRef` 哈希口径不一致|统一 `Base64(SHA-256)` 与旧快照对齐，管线暴露窄接口由 `MusicSourceSession` 保留全部既有语义|已复核|m25-tech 第二轮确认闭环|
|REV-17|方案|Major|plan.md#最小替代与推荐(2)/test-plan.md#V-5.a/V-6.a/V-14.a|失败短缓存缺 `PlatformLock` 与 `scriptVersion` 维度，未隔离只读预取与协程取消，漏测 201 条 LRU 与 9 键并发/坏 JSON|加 `PlatformLock` 与三元组键、隔离 `preResolveForNext` 与取消重抛，补 TTL/保底、9 键并发、LRU 与坏 JSON 断言|已复核|m25-tech 与 m25-qa 第二轮确认闭环|
|REV-18|方案|Minor|spec.md#AC-5/plan.md|窄屏自建歌单 4 按钮拥挤易误删，OST 弹窗点「下一首播放」是否关闭未明|窄屏编辑态歌单收进轻量「更多（⋮）」，明确 OST 弹窗点「下一首」保持打开|已复核|m25-prod 第二轮确认闭环|
|REV-19|方案|Minor|spec.md#AC-2/plan.md|手动「更多 → 换源」成功是否覆盖既有单曲绑定未明|明确手动同平台换源失败不顺延、成功后同步更新 `TrackSourceBinding` 且不改全局主源|已复核|m25-prod 第二轮确认闭环|
|REV-20|方案|Minor|plan.md#约束与清理/test-plan.md#V-13.a/V-14.a|`MusicQueueStore` 缺 `ignoreUnknownKeys`、字段名不统一、回退说明失实、`getRetryDelayMsFor` 浅判异常、缺 `dexdump` 完整清单|统一 `queueContextId`、`Json { ignoreUnknownKeys = true }`、双向清洗与旧 `v1` 原始 JSON 测试、`cause` 链遍历与 `dexdump` 清单|已复核|m25-tech 与 m25-qa 第二轮确认闭环|
|REV-21|方案|Minor|plan.md#最小替代与推荐(3)/#约束与清理|`deleteScript` 删主源晋升策略与 `MusicPreferences` 新增结构化键 `metaLock` 边界需落细|补明 `deleteScript` 清理与按 `order` 晋升主源及统一 `metaLock` 保护，仅 `TrackSourceBinding` 标 `@Serializable`|已复核|m25-tech 第二轮确认闭环|
|REV-22|方案|Suggestion|test-plan.md#V-12.a|`SHUFFLE` 下连续 `playNext(X)`、`playNext(Y)` 后调用 `removeFromQueue(Y)` 需校验 `pendingPlayNextCount` 校准|在 `T-6` 实施时顺带补齐 `SHUFFLE` 移除插队项后的窄单测|采纳|不阻塞草案，实施 `T-6` 同步落地|
|REV-23|方案|Suggestion|plan.md#最小替代与推荐(1)|弱网/分块响应下离线 `readAvailable` 单次可能仅读 1–3 字节导致魔数拆包漏检|在 `T-2` 实施时循环累积首包缓冲至 `>= 64` 字节或 EOF 再做 `isTextPayloadSignature` 并补分块用例|采纳|不阻塞草案，实施 `T-2` 同步落地|
