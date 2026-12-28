# Android 番剧播放中换线路，怎样避免选错集

Kind: feature
Risk: high
Branch: feat/android-player-interactions
Base: 3f13389fcdee39fa5a38171311af577f0708bac2

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你看一下我们最新的master，关于播放页面的一些功能我感觉可以再完善一下，你调研一下开源/大厂成熟的实践的功能看看怎么优化|本轮调研请求|
|U-2|目标|可以，你推进一下|紧接调研答复末段“我最建议先推进**第一期**”。仅作为推进该方向草案的依据，未批准实施、发版或所有子功能|
|F-1|现状|竖屏有选集和线路下拉，全屏有上下集和报错换线，选择状态驱动标题、解析、弹幕与历史|E-1 至 E-5|
|F-2|现状|目录身份、匿名键和来源标题的可靠性不同，历史入口已有歧义保护|E-6 至 E-10|
|F-3|现状|已有续播目标帧确认、离线优先、房间同步和退页清理|E-11 至 E-16，specs/capabilities/playback/spec.md 的 resume-result、anime-offline|

## 用户现场和决策边界

远端 HEAD 是 main，2026-12-27 本地时间核对为 3f13389。用户未报告具体错播或提供设备现场。上轮列出多批建议，其中第一期原文为“全屏选集换线、修复换线集数匹配、长按倍速、双击快进、锁屏、进度条升级”。选集和换线共用当前集状态，可独立于手势和进度条验收、回退。下文调查这条路径，其他交互不作为实现前提。未推断其他端或音乐页有同一问题。

若两个入口每次都唯一对应同一集，或规则返回的每条线路必定同序同长，则不会由列表位置引起错选。先查入口和规则，再比较同序、前插 SP、短列表、缺集、重复编号和异名同集。另对照“启动时待续播”和“当前已正常播放”后重开同集，核实能否依赖既有续播。只复查主干和隔离 JVM 样本，未从 UI 推断视频内容、网络失败率或操作耗时。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L187-L258|Base|追踪线路和下标|先按下标取条目，再取播放键、标题与请求标识，越界时条目为空|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1206-L1267|Base|点击错误卡和全屏控栏|错误卡只递增线路，控栏传上下集，完整选集区受 videoOnly 限制|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1304-L1354|Base|点下拉和集格|按键唯一匹配，否则将旧下标截到新列表末项，点当前集递增重试号|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L454-L541|Base|切换后看路由与异常|先查离线，再解析选中条目，存在迟到结果防护，取不到条目时不能保证走在线规则|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L839-L919|Base|查看跨集副作用|弹幕和云端依赖集键，历史包含线路及集下标，保存受当次进度保护|
|E-6|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/model/ResolvedEpisode.kt#L9-L48|Base|查看编号、特别篇、歧义|未解析到目录条目也能返回数值键，有的键依赖标题和下标，键相同不能单独证明同集|
|E-7|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/KazumiHtmlExtractor.kt#L72-L101|Base|取空标签链接|HTML 对缺名集按位置补名，按 URL 去重，各线路独立|
|E-8|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/ApiRuleConfig.kt#L212-L284|Base|检查结构化及分隔文本|两种 API 规则均可补“第 N 话”，还会丢弃无效链接，原序号可能不等于最终位置|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L406-L441|Base|历史继续看|不能匹配时要求重选，成功才传入目录与进度|
|E-10|源码|apps/android/core-anime/src/commonTest/kotlin/io/github/red060324/kirastream/ResolvedEpisodeTest.kt#L12-L46|Base|核对旧测试|覆盖编号冲突、跨下标识别及历史重选，没有执行播放页两条点击路径|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackProgress.kt#L6-L91|Base|确认前后重开同集|曾确认的启动目标会清空，位置保存需媒体标签和已确认状态|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L413-L451|Base|切换媒体|在线和离线装载均会设置播放意图为播放，不能假设会保留暂停|
|E-13|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L663-L726|Base|首帧、结束、离线错误|按当前媒体确认，未完成的恢复失败先于连播，离线失败单独处理|
|E-14|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L578-L631|Base|房间同步|远端可主动定位或改变播放状态|
|E-15|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L956-L1027|Base|退后台、全屏返回和小窗|后台非小窗暂停，释放播放器与房间，返回先退全屏，画中画也是纯视频模式|
|E-16|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/OfflinePlaybackPolicy.kt#L37-L79|Base|已离线或仅直链|命中完整离线优先只读，无规则可能走直链或不可用|
|E-17|实验|evidence/selection.txt|JDK 17，Kotlin 2.4.21，Base|从第5集切换到六组线路，另模拟确认续播|前插 SP 时错误入口取第4集，下拉取第5集。目标只有三集时分别取空和第3集。确认后重开不再请求旧目标|
|E-18|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1158-L1162|7c48dea|历史下拉换线|该版本已存在唯一键匹配及下标回退|
|E-19|外部|https://github.com/open-ani/animeko/blob/5b92e2197499ae713392ecc46f0951073888d93f/app/shared/src/commonMain/kotlin/ui/subject/episode/video/sidesheet/EpisodeSelectorSideSheet.kt#L134-L172|5b92e21|读取 EpisodeSelectorSheet|打开播放页选集侧栏时滚到当前剧集|
|E-20|外部|https://github.com/open-ani/animeko/blob/5b92e2197499ae713392ecc46f0951073888d93f/app/shared/src/commonMain/kotlin/ui/subject/episode/video/sidesheet/EpisodeVideoMediaSelectorSideSheet.kt#L67-L150|5b92e21|核对 MediaSelectorSheet|在播放器内展示媒体选择并传递显式手选动作|
|E-21|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L151-L206|Base|看菜单和自动隐藏|菜单及拖动期间阻止自动隐藏，顶栏使用安全区|

## 判断与反证

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|两个切线入口对同样本选择不同，且都有取不到原集的输入。仅复制下拉分支仍会在缺集或重复时错选|E-1 E-2 E-3 E-17 E-18|把前插 SP 改回同序后两者都选中第5集，再换成缺第5集但有第6集|是|
|R-2|已验证|规则没有跨线路同序约束，补名与真实编号可同形。历史重选已有先例，无法仅凭位置或相等的键解决歧义|E-6 E-7 E-8 E-9 E-10|同时检查三种补名和真实同形标签，检查多个标签指向同一目录项|是|
|R-3|已验证|选择结果会驱动加载、弹幕和历史。自动保留已播放位置及暂停态需要额外处理，已有恢复只保证未确认目标|E-1 E-4 E-5 E-11 E-12 E-13 E-17|分别在目标帧前和确认后重开，比较 requestResume 和可保存位置|是|
|R-4|已验证|全屏仅可相邻切集，完整列表与主动换线受布局限制。可借鉴播放内选集，不能套用其他产品的媒体身份|E-2 E-3 E-15 E-19 E-20 E-21|用多线路长列表核查全屏和竖屏，同屏对照大字、遮挡和返回|是|
|R-5|已验证|房间有单独的同步输入，离线存在专门路由和错误处理，不能把所有入口视作在线多线路|E-4 E-13 E-14 E-15 E-16|分开验证纯离线、房间和在线独播|是|
|R-6|未知|用户设备是否实际播错、不同线路剪辑是否一致|无|使用同一剧集的可控测试素材验证画面与历史，未取得真实片源不能保证内容相同|否|

## 可行路径与限制

仅增加全屏入口会复制两套有分歧的行为。完全改成每次都手选可避免静默错选，但会丢掉正常同集直达。另一种选择是只在身份可靠时直达，其余留在原集让用户挑选。保留当前播放上下文需额外考虑暂停、房间时钟、离线和剩余时长，不能把“同集”等同于“相同时间线”。参考项目只用于交互比较，不引入代码或依赖。全屏交互、具体匹配条件和可接受的恢复边界应分别核对范围。
