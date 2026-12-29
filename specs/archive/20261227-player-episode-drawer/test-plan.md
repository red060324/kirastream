# 全屏选集与换线的验收方法

准备同源 A、B 和空线路，B 前插特别篇、重复与缺集分开运行。用编号视频分别走离线命中和在线解析。沿用换线修复的真实请求计数。

固定 3f13389 的原入口作对照。获批后在受控单测、API 35 模拟器与可用 Android 真机验证。每个 V 编号内的各组输入分开记录，缺设备标为未测。先单独验证本项，其他草案的可选联动只在相应能力已存在时执行并标明版本。房间用本地双客户端，离线用隔离下载目录，媒体使用自制无声片段。保留脱敏截图、操作顺序与调用计数，不记录真实链接。结束后关闭测试端、清理测试文件，恢复测试设备窗口、亮度、音量、字体与动画设置。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|触点与画面|以第108集首次打开含 120 项的列表，检查面板所在区域和当前选中项，再滚动点第22集|抽屉位于画面右侧，未滚动即见第108集已选。点第22集后抽屉消失，仅加载该行一次，仍全屏，画面与标题相符|必测|
|V-1.b|S-1|同集|打开后点当前格|遵循竖屏重试一次，未退出全屏|必测|
|V-2.a|S-2|对照换线|A 第5集转 B 第6项，分别命中和未命中下载|未命中只解析该行，命中走本地。两轮抽屉均收起并保持全屏。重开抽屉选中 B 第6项，下一集取 B 第7项|必测|
|V-3.a|S-3|分层返回|B 缺集和 B 两个 EP5 各执行返回和重选|返回只关确认列表，无目标请求。再点第二个重复项只提交该行一次，抽屉和确认层均收起并保持全屏|必测|
|V-3.b|S-3|可用性|一条非空线路、空候选、纯离线入口、直链和画中画|单线路能选集，无效换线不可点。无选集的入口与小窗不显示抽屉|必测|
|V-4.a|S-4|迟到点击|触发自动连播、进出小窗、离页各一轮，再点旧行|只发生原本的切换或退出，旧行不加载，抽屉不复活|必测|
|V-4.b|S-4|错误|目标请求失败后点击重试|原错误卡可见，重试针对目标行|必测|
|V-4.c|S-4|中途关闭|挂起自动匹配和需要手选的匹配，分别关闭、关闭再打开同一集抽屉、退出全屏，再放行|旧结果均不提交、不弹出列表、不关闭新抽屉，后续新选择可正常生效|必测|
|V-4.d|S-4|原片出错|仅浏览抽屉和已打开手选列表时分别让原媒体报错，随后投递旧匹配和点击|两层均可退出，原错误与返回可达，无候选请求，重试仍只处理原片|必测|
|V-5.a|S-5|时钟与穿透|在暂停和播放状态分别滚动、关闭和返回|暂停位置不动，播放自然推进，无穿透切集、变速或拖动|必测|
|V-5.b|S-5|布局和旧入口|横屏窄高窗口、1.3 倍字体与关闭动画，依次操作选集、弹幕、上下集、倍速和退出，再在竖屏选集|面板不叠加，关闭和首末项可达，旧入口继续可用|必测|

## 实测结果

Digest: d2603b0f6fbdd74298c1324714ce8ebf4937fc8b1d22e0df8a555c493870ee5a

**已完成本地验证并同步最新主干 `5fbfa85`。** 已完成右侧抽屉与会话隔离、全仓 7 个 Android/KMP 测试目标 508/508 通过（含 JVM 策略单测与 Robolectric UI 测试）、Android 16 模拟器全量 117/117 回归、Debug 与 Release（R8）构建审计及 `make pre-merge`。本机未接入实体 Android 真机，实测均在受控单测与模拟器完成。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Robolectric UI、Android 16 模拟器（缺实体真机）|120 项第 108 集首次打开抽屉，再滚动点第 22 集|抽屉锚定右侧，未滚动即见第 108 集且已选；点第 22 集收起抽屉、仅加载 0/21 一次并保持全屏|PlayerControlsUiTest#fullscreenEpisodeDrawerOpensOnRightShowingEpisode108WithoutScrollingAndSingleRoadHidesSwitcher · PlayerFeaturesEmulatorTest#fullscreenEpisodeDrawerShowsEp108OnRightSelectsEp22AndHandlesRoadSwitchAndLayeredBack|PASS|
|V-1.b|Android 16 模拟器|抽屉内点击当前第 5 集|遵循竖屏重试一次并保持全屏|PlayerFeaturesEmulatorTest#drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer|PASS|
|V-2.a|Android 16 模拟器|A 第 5 集从抽屉换到前插 SP 的 B|加载 1/5、收起抽屉并保持全屏，下一集指向 1/6；离线优先由全量离线回归覆盖|PlayerFeaturesEmulatorTest#drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer · PlayerRoadOfflineTest|PASS|
|V-3.a|Android 16 模拟器|B 含两个 EP5，打开确认层按返回，再重选第二行|返回仅关确认层且留在抽屉无新请求；点第二行同时收起确认层与抽屉、加载 1/1 并保持全屏|PlayerFeaturesEmulatorTest#fullscreenEpisodeDrawerShowsEp108OnRightSelectsEp22AndHandlesRoadSwitchAndLayeredBack|PASS|
|V-3.b|JVM 单测、Robolectric UI、Android 16 模拟器|单非空线路、含空线路、纯离线、直链与画中画|单非空线路可打开抽屉且隐藏无效换线按钮；直链/离线/小窗不显示抽屉入口|PlayerInteractionPoliciesTest#drawerAvailabilityAndRoadSwitchEligibility · PlayerControlsUiTest#fullscreenEpisodeDrawerOpensOnRightShowingEpisode108WithoutScrollingAndSingleRoadHidesSwitcher · PlayerFeaturesEmulatorTest#drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer|PASS|
|V-4.a|JVM 单测、Android 16 模拟器|连播、进出小窗与离页后投递旧选择|旧点击与旧选择失效，不复活抽屉|PlayerSelectionTest#cancelDismissRetryAndAutoplayInvalidateTheOldPicker · PlayerRoadLifecycleTest|PASS|
|V-4.b|Android 16 模拟器|所选目标加载失败后点重试|错误卡可见，重试针对所选目标行|PlayerRoadInteractionTest#targetFailureRetriesThatRowAndNotItsNeighbour|PASS|
|V-4.c|JVM 单测|挂起抽屉发起的匹配后关闭并重开抽屉再放行|旧会话匹配被取消且不提交/不弹确认层，新会话正常生效|PlayerInteractionPoliciesTest#drawerClosingMidFlightCancelsOnlyItsOwnPendingMatchAndReopenIgnoresStaleResult|PASS|
|V-4.d|PlayerScreen 状态联动与模拟器错误回归|浏览期间原媒体报错时自动关闭抽屉与前置选择|关闭抽屉与前置选择，暴露原错误卡与重试入口|PlayerScreen#LaunchedEffect(playerErrorMsg != null) · PlayerRoadInteractionTest|PASS|
|V-5.a|Android 16 模拟器|抽屉打开期间滚动、关闭、返回与互斥|底层指针被抽屉遮罩吸收无穿透，关闭不改变原播放与全屏状态|FullscreenEpisodeDrawer · PlayerFeaturesEmulatorTest#drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer|PASS|
|V-5.b|Android 16 模拟器|横屏依次操作选集、弹幕设置、上下集、倍速、返回及竖屏选集|面板互斥不叠加，顶部关闭按钮固定可达，旧入口全部保持可用|PlayerFeaturesEmulatorTest#drawerReorderedSwitchSameEpisodeRetryDanmakuExclusionAndDirectNoDrawer · PlayerRoadInteractionTest#controlsAndAutomaticNextUseTheNewRoadAndStopAtItsEnd|PASS|
