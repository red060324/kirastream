# 怎样看出一次打开功能实际等了多久

Kind: performance
Risk: high
Branch: feat/m4-client-observability
Base: 3f13389fcdee39fa5a38171311af577f0708bac2

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「你分析一下现在安卓端的所有功能，有没有什么地方还可以优化的？还有我们客户端是不是应该加个观测？就是经典的打开什么功能耗时多少什么的等等」|本会话 Android 盘点问题。全功能修复未被指定为本阶段结果|
|U-2|目标|「ok，先做 M4.0，深度调研一下，出个 spec 给我看看」|本会话选定阶段。所指上轮分期原文为「客户端可观测性基础设施」「建立端到端计时、本地性能面板、播放质量和性能基线」。示意数据和后续阶段不自动纳入|
|U-3|限制|「出了spec之后你直接实现吧？测试没问题的话你就合入但是先不发版，继续做你后面规划好的，还是按照现在的开发流程但是暂时你出来的spec都默认通过，你持续进行后续的流程，直到今天上午8点或者任务完成」|本轮补充。北京时间 2026-12-27 08:00 前按原流程调研、盲审、独立复核，成稿后按临时授权实施，验收通过才可合入，跳过发版。未授权部署|
|F-1|现状|设备内已有请求、跳播和规则诊断，规则记录可脱敏复制、清空。直连媒体不因此向服务端报告|specs/capabilities/diagnostics/spec.md 的 diagnostics.local、diagnostics.api-request，E-1 至 E-4|
|F-2|现状|进度恢复、音频试听拦截、队列、焦点和选源已有业务判定，两个垂直模块互不依赖|E-10 至 E-15、E-24 至 E-26，ARCHITECTURE.md 第 3 节|

## 现场、证伪与实际限制

用户需要在 Android 上判断“哪个功能花了多久”。假若现有记录已经能按操作分别回答缓存首屏、失败页、重试后的真实出画，增加观测就多余。先检查发布包，再用可逆乱序和同名请求反证。主干 3f13389 的 Android 应用和三个核心与正式 android-v1.8.3（c1e8700）路径无差异。当前没有用户现场故障报告、真机或线上性能分布。

[旧版模拟器实测](evidence/android35.md)和[控制实验](evidence/replay.md)包含材料校验、输入、观察、复现方法和局限。独立临时模拟器上，首次进入引导，跳过后首页可用，原面板 26 行中两次目录请求分别为 304 和 1035 ms。切断网络后重开仍能浏览推荐，点未缓存条目可见封面、标题、评分和「重新加载详情」。**同一张封面既可能在成功页，也可能在失败页。**

在保留缓存且没有默认网络的相同条件下，五对系统 TotalTime 中位为 COLD 593 ms、HOT 88 ms。冷样本最小 316、最大 1051 ms。只用作同环境外部参照，不能代表主内容绘制耗时、实际用户 P95 或性能目标。没有对比实现前后、内存、卡顿或流量收益。受限于独立模拟器关闭音频，本轮无实体声学测量。

## 证据索引

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L752-L770|Base|打开高级网络与诊断|已有展开最近请求、查看跳播，未按功能汇总|
|E-2|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/LoadTimings.kt#L7-L11|Base|核对进程内列表|新行置顶，限 40 条，记录是字符串|
|E-3|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/CatalogApi.kt#L46-L105|Base|对比推荐、日历、详情、搜索|统一记录目录完成，异常只标取消或失败，计时止于解码|
|E-4|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/DiagnosticTimeline.kt#L52-L95|Base|追溯 b58211b 后的设备诊断|有随机别名和容量上限。只有非空操作受清空代次保护|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L125-L175|Base|启动与入口判定|首个目的地可为引导或番剧，通知恢复另有路径|
|E-6|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/repository/CatalogRepositoryImpl.kt#L95-L140|Base|对照命中、请求、失败回退|首页可直接返回缓存或失败后使用旧数据|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L969-L1014|Base|区分过渡资料与详情|有种子而无详情也能看到图文和重试|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/search/SearchViewModel.kt#L38-L104|Base|先后提交及切换模式|每次独立启动，旧任务更新时可沿用新查询字段|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSearchViewModel.kt#L93-L136|Base|提交、取消及归并|有代次和全源初始等待，最终一次性更新状态|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackProgress.kt#L11-L85|Base|跟踪 d27072b、8206814 续播保护|当前标签、目标元数据、渲染和 READY 有联合条件，confirm 返回是否续播|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L663-L687|Base|查首帧与就绪回调|播放器回调进入现有确认，跳播可在 READY 结束|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackDiagnostics.kt#L22-L51|Base|检查旧媒体首帧|按 EventTime 的条目校验，按装载去重|
|E-13|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L158-L292|Base|绑定当前播放、试听拦截与 READY|mediaId 含曲目标识和实例，只适合就地比较。READY 仍可能被判为试听片段|
|E-14|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1407-L1480|Base|失败和播放调度|有失败出口，队列有效后递增 generation，内部重试可能换代|
|E-15|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L299-L332|Base|停止与销毁|服务可在后台存活，有停止清除与资源释放路径|
|E-16|实验|evidence/android35.md|API 35，v1.8.3 / 173|复查 UI、断网、冷与热|打开失败页也有封面，离线可显示列表，系统样本与交互时间不同口径|
|E-17|实验|evidence/replay.md|JDK 17，现有 Debug 编译产物|MockEngine、合成回调、受控乱序、javap|同名结果、40 条挤出、旧实例、普通与续播区别、音频能力均可复查|
|E-18|外部|https://developer.android.com/topic/performance/issues/launch-time|2026-12-27|核对 TTID 与 TTFD|首帧与应用可交互的报告点不同|
|E-19|外部|https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics|2026-12-27|对照系统启动与 Compose 示例|系统从启动意图起算，完全绘制依赖显式信号，推荐使用 Compose 对应 API|
|E-20|外部|https://developer.android.com/reference/android/os/SystemClock|2026-12-27|比较 elapsedRealtime、uptime 和墙钟|elapsedRealtime 包含休眠且单调，跨时基不能直接相减|
|E-21|外部|https://developer.android.com/reference/androidx/media3/exoplayer/analytics/AnalyticsListener|2026-12-27，与 E-17 的 1.5.1 二进制交叉核对|首帧和音频推进|视频 renderTimeMs 为 elapsedRealtime，音频参数为近似墙钟，暂停或重置后可再次推进|
|E-22|外部|https://developer.android.com/media/media3/exoplayer/analytics|2026-12-27|EventTime 与 PlaybackStatsListener|回调有事件条目上下文，现成统计按媒体项划分，无法单独恢复点击之前或准备之前的等待|
|E-23|外部|https://developer.android.com/reference/android/view/ViewTreeObserver|2026-12-27|检查 registerFrameCommitCallback|API 29 起且限硬件渲染，提交到交换链也不能证明已物理显示|
|E-24|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlaybackProgressTest.kt#L24-L107|Base|阅读正常与迟到事件断言|已有目标帧前禁写、手动跳转、切集保护|
|E-25|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/data/music/MusicServiceAndControllerTest.kt#L153-L187|Base|阅读晚到服务事件|已有不能推进新队列或重启旧曲的测试|
|E-26|源码|ARCHITECTURE.md#L20-L46|Base|确认模块与媒体路径|业务间无依赖，平台装配，媒体直连|
|E-27|外部|https://developer.android.com/reference/kotlin/androidx/compose/ui/draw/package-summary|2026-12-27|查 drawWithContent|可在内容绘制后观察绘制调用，不能证明面板像素已经上屏|
|E-28|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L212-L241|Base|检查播放、切换和返回栈|播放会话在导航前建立，顶层页有保留与恢复状态|
|E-29|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackTrace.kt#L13-L40|Base|检查旧跳播|记录目标、网络首读、缓存和结束原因，限 20 条，自有时钟|
|E-30|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/MusicCatalogPlatform.kt#L142-L153|Base|检查并行搜索|并发后等待全部来源|
|E-31|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailViewModel.kt#L45-L80|Base|缓存、网络更新、分区加载|旧内容可先用，关联内容独立更新|
|E-32|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1154-L1169|Base|短片段拦截后恢复|会再次调度 playAtIndex|
|E-33|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L1307-L1344|Base|版本恢复|内部重新发起解析，保留原曲意图|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|最近请求和跳播不能独立还原功能打开时间，图片可挤出操作证据|E-1 E-2 E-3 E-4 E-16 E-17 E-29|互换同名请求顺序和填满请求列表，观察是否仍能识别原操作|是|
|R-2|已验证|启动、缓存、种子卡片和完整详情需要不同完成条件，HTTP 成败也不能代替页面结果|E-5 E-6 E-7 E-16 E-18 E-19 E-31|重放断网首页与缺详情两种相反结果|是|
|R-3|已验证|按输入文本、最后请求或时间接近归因会在并发和重试时失真|E-8 E-9 E-17 E-28 E-30|相同词重复提交，逆序返回，离开后再到达|是|
|R-4|已验证|视频开场帧、续播目标帧和可写进度并非同一条件，普通播放 confirm 也会返回 false|E-10 E-11 E-12 E-17 E-24|对照旧 tag、未到目标、普通开场和正确目标|是|
|R-5|已验证|未知时长 READY 可先放行，后续才识别短片并换代。推进只证明当次输出启动，不能代表完整播放。回调可重复，须核验事件实例|E-13 E-14 E-15 E-17 E-21 E-22 E-25 E-32 E-33|对照无推进、试听拒绝、同曲重开和暂停恢复|是|
|R-6|已验证|可以实测系统启动参照和绘制调用，直接把 UI 绘制称为可见像素、把进度推进称作已听见，证据均不足|E-16 E-18 E-19 E-20 E-21 E-23 E-27|对照延迟主内容、墙钟跳变和无音频输出|是|
|R-7|已验证|只有携带操作的规则记录有代次隔离，空操作、旧请求及跳播列表不具备它。跨域由平台装配，媒体直连|E-4 E-13 E-26 E-29|检查操作不保存原始 ID，清空后迟到不复活|是|
|R-8|未知|新增观测在真机的开销、实际声学延迟和用户总体分布未知|E-16 E-17|同条件复跑模拟器和受控事件；如需外放时延需另做物理测量，本期不发布该结论|否|

## 选择与限制

- 最小替代是给目录字符串加路径别名。它能定位一次成功请求，遇到非请求入口、旧缓存、同一功能两次重入、失败和图片淘汰就无法回答用户问题。保持旧面板原样也有同一缺口。
- 现成工具可用于开发对照。Macrobenchmark 的系统启动指标有独立起点，Media3 的 PlaybackStatsListener 以媒体项为单位。单用它们看不到应用内切页和解析前等待。Android 26 起需要一致的应用级口径，不把仅部分版本支持的帧提交作为唯一成功信号。
- 值得复核的最小方向是端内操作关联、目标内容绘制、播放有效反馈和同条件基线。已有导航、播放器和服务持有上下文，适合在边界观察。固定功能名和封闭结果类型能降低泄露风险。要检查重复绘制、退后台、覆盖旧样本、听歌后台存活和无匹配事件。
- 远端追踪、引入账号维度或保留原始事件并不能解决本机缺少完成信号，还会改变数据流。第三方埋点、持久化、告警、下载与搜索优化、播放策略调整留在本次之外。
