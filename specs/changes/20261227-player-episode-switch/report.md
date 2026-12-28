# Android 番剧换线修复 · 本地验证

Digest: bbe2451640dcae5e1542e15f3f78205ccca4693c01402de69d443c1f67102fb6

**待真机补验。** 测试计划共 38 个子项，已在所列环境核对 37 项，V-1.b 需要支持画中画的实体 Android 设备。本次仅连接了 API 35 模拟器。状态保留 APPROVED，未归档，未合入、部署或发布。

[新旧截图与测试入口](checks/README.md) · [脱敏执行记录](checks/runs.txt) · [获批行为](spec.md) · [验证计划](test-plan.md) · [审阅与批准](review.md)

## 关键结果

- 原来的 A 第 5 集在新线路第 6 项。旧错误按钮按下标加载 EP4。修复后两个竖屏入口和全屏错误卡都定位到 EP5。目标只有三集或有多个同集候选时，先展示目标列表并保留原片，等用户选定。取消不会重载。
- 共享层核对作品、目录、正片或特别篇及两侧的唯一候选，不把合成标题、包含多个集号的标题或匿名键当作同集证明。选定行后由一个新请求接管加载，下载查询未决时不会发起该集在线请求。命中后遇到无效记录、空播放地址或损坏文件会显示离线错误，重试仍先查本地。旧帧、旧错误、旧点击与迟到结果不能提交新选择。
- 本次只保留已经存在且尚未确认的启动续播。已经播放到某一时刻再换线，仍可能从头播放或由暂停转为播放。[保留当前位置和暂停](../20261227-player-road-resume/spec.md)与其他五项是独立草案。

## 二次复核

- 产品复核发现，带两个明确集号的标题可能沿用首个集号。新增两侧候选检查后，`EP5 / EP6.mp4`、`第5集 / SP1` 等需手选，`EP5 - 4K` 及独立的特别篇别名仍可正常识别。复核覆盖列举写法，实际片源命名可能有其他形式。
- 技术复核复现，已完成下载记录无法解码或地址为空时，主干仍可能走在线解析。已在本地路由拦截，验证重试和正常未下载时的在线正例。
- 测试复核后补齐三入口混合重号、持锁取消、同集失败重试、小窗返回旧点击、双播放页分别暂停及跳转、弹幕目标连接与横竖屏操作。另实测 Activity 停止和恢复，结果列在 V-8。

## 环境与边界

跨目标累计 473 次应用及共享层 JVM 测试执行通过。模拟器完整运行两轮，每轮 101 例均通过。带截图的一轮在最后两例发生 ADB 断连，从设备端取得最终结果。关闭截图后重跑全套也通过。另外复跑 320dp 大字号 4 例、断网 5 例和默认系统动画 5 例，这些子集不重复计数。Debug、Release、两种 iOS 目标的共享模块编译、仓库合入检查与 156 项流程测试均通过。

原问题在 3f13389 上用独立构建和原选择语句复现。实现已对齐 c4098a8，保留 07bff50 的起播统计。测试运行于 macOS arm64、本地 Android API 35 arm64 模拟器、真实 Media3 引擎和回环测试服务器。下载查询、弹幕和同步服务可由测试夹具控制，真实历史写入用隔离文件，已下载记录由夹具提供，未破坏或改写真实下载数据库。房间在同一模拟器使用两个播放页、两个客户端和两个播放器。迟到的媒体事件使用带原时间线的测试注入。没有访问真实用户片源、生产房间或线上历史。

表内 A、B 表示线路，0/4 表示零基线路下标 0、行下标 4。每项的简称对应[测试入口索引](checks/README.md#复查入口)。PASS 只代表写明的验证环境，所有实体机表现仍待实际复测。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|共享单测、模拟器三入口|B 插 SP、同序、同序异名|从 A 下标 4 只解析到 B 的 5、4、4。三种入口各自的 3 组断言均成立|Matrix · uniqueReordered / sameOrder / sameOrderWithDifferentName|PASS|
|V-1.b|API 35 模拟器，缺实体机|要求两竖屏入口和一横屏入口在真机对照|模拟器三路均为 EP5，两个竖屏保持竖屏，横屏仍全屏，无列表。当前未接入支持画中画的实体 Android 设备|[下拉](checks/dropdown-EP5.png) · [竖屏错误](checks/portrait_error-EP5.png) · [横屏错误](checks/fullscreen_error-EP5.png)|BLOCKED|
|V-1.c|共享单测、模拟器三入口|A 当前 SP1，目录 91，类型 1，B 前插 SP1|三入口命中 B 下标 0，标题 SP1，使用独立 sp1.mp4。未走正片第一集|Matrix · specialStaysSpecial|PASS|
|V-2.a|模拟器三入口|B 为前三集或第 5 项为 EP6|打开 B 列表，标明原线路与第5集。查询与解析仍各一次且属于 A，取消未提交|Matrix · shortRoadWaits / missingWithOccupiedOldIndexWaits · [画面](checks/missing.png)|PASS|
|V-2.b|模拟器 320dp、字号 1.3、动画关|120 项缺集候选，横竖屏滚动并实点|横、竖屏分别滚动并点首、末项，解析 B 下标 0 和 119。固定取消按钮始终可见，方向未变|Interaction · longPortraitFirst / longPortraitLast / longLandscapeFirst / longLandscapeLast · [竖首](checks/long-portrait.png) · [竖末](checks/long-end.png) · [横首](checks/long-landscape.png) · [横末](checks/long-landscape-end.png)|PASS|
|V-3.a|模拟器三入口|EP5、第5集、EP6。原待恢复 420 秒|显示重号列表，点第二行只解析 B 下标1。实测从头播放，未提示原续播成功|Matrix · secondDuplicateHasNoInheritedSeek · [重号](checks/duplicate.png)|PASS|
|V-3.b|JVM 两目标、模拟器三入口|HTML、两类 API 缺名和失效链接，正常 EP5 对照|三种解析器的补名均需手选。以明确 EP5 替换末项作直达对照。三入口单独传入补名，确认来源和目标都不自动提交|RoadLabelParserTest · missingTitlesStayUntrustedAfterFilteringBadLinks · Matrix · generatedTitle / generatedSource|PASS|
|V-3.c|共享单测两目标、模拟器三入口|缺目录、匿名同名、重复、只含 SP5、同形补名、复合集号或特别篇、目录冲突|三入口均保留 A。含两个明确集号的标题不再自动直达。单测覆盖带扩展名的多集、单独特别篇和 4K 画质后缀|RoadSelectionTest · compositeLabelsCannotIdentifyOneEpisodeOnEitherRoad / numberedSpecialWithAPrefixIsOnlyOneMarker · Matrix · noCatalog / anonymousTitles / duplicateSource / specialIsNotRegular / twoExplicitNumbers / secondMentionOfTarget|PASS|
|V-3.d|共享单测两目标、模拟器三入口|A 或 B 并存 EP5 与同集补名|两侧均计入潜在同集行，混入补名仍需手选|RoadSelectionTest · duplicateEntriesIncludingSyntheticTitlesCountOnBothRoads · Matrix · generatedAndTrustedTarget / generatedAndTrustedSource|PASS|
|V-3.e|共享单测两目标、模拟器三入口|第6集排序为 5，两边写 EP5 Story 5|名称仍无法消除编号冲突，选择结果为手选|RoadSelectionTest · catalogConflictsAreNotResolvedByASingleTitleOrLegacyKey · Matrix · catalogSortConflictEvenWithMatchingNames|PASS|
|V-4.a|模拟器，Media3 时钟和 Compose 时钟|播放和暂停分别点取消、外部或返回|六轮媒体对象、线路及意图保持。播放自然推进，暂停位置不变，零跳转、零目标解析。打开和取消均未提前写入，列表打开跨周期后仍保存原线路|Interaction · dismissalDoesNotSeekPausePlayOrRequestTheTarget / choosingAndDismissingDoesNotCommitProgressEarly|PASS|
|V-4.b|模拟器横屏|错误卡打开列表后按返回再重试|先关列表，保留全屏和原错误，重试只加载原 A 第5集|Interaction · errorBackClosesJustThePickerThenAllowsFullscreenRetry|PASS|
|V-4.c|模拟器竖屏、单测|点当前线路，再点当前集|当前线路未新增解析，当前集只重试一次。重试标识已更换|Interaction · portraitErrorAndExplicitTargetsHandleEmptyAndMissingRoads · PlayerSelectionTest|PASS|
|V-5.a|模拟器、共享单测|仅 A 与 A 加空表|单线无换线入口，空项不可提交，错误卡无无效下一线路，原集仍能重试|Interaction · singleRoadHasNoAlternative / noPlayableAlternativeStillAllowsRetry|PASS|
|V-5.b|模拟器、共享单测|顺序 B、A、空。当前 A，有启动直链|跳过末尾空表回绕，解析 1/4 → 0/5，未访问错误启动地址|Interaction · errorCardWrapsPastLastEmptyRoadAndIgnoresLaunchStream|PASS|
|V-5.c|模拟器、应用单测|A、空、B、C，分别下拉选 C 和点错误卡|下拉只加载 C。真实 HTTP 403 内部回退结束后错误卡转 B，只新增一次选集，未访问空表|Race · realForbiddenStreamExhaustsFallbackThenSwitchesToCorrectRoad · Interaction · explicitChoiceSkipsAnEarlierRoadWithTheSameEpisode|PASS|
|V-6.a|模拟器三入口|B 重排 EP5 与手选 EP6|请求分别为 1/5 和 1/2，视频与弹幕键为 EP5 / 4205、EP6 / 4206，后一项不带入旧弹幕|Matrix · uniqueReordered / explicitOtherEpisodeUsesItsOwnData · [第5集](checks/dropdown-EP5.png) · [第6集](checks/dropdown-EP6.png)|PASS|
|V-6.b|模拟器三入口|目标出画后跨 5 秒本地与 10 秒同步周期|本地记录分别为 B 的 EP5 下标5、EP6 下标2。同步只有正确集键的正值记录，未选时无候选写入|Matrix · assertTarget / assertWaiting · Entry · dropdownMovesToActualEpisodeNotOldRow|PASS|
|V-7.a|受控调度、模拟器|滞留旧 A 查询、已释放锁的 B 嗅探，A2 就绪再放成功或异常|两轮均只有 1/5 → 0/4 解析。放行后没有停播、替换、错误卡或旧写入，A2 周期记录正常|Race · staleLookupAndSniffSuccess / staleLookupAndSniffExceptions · PlayerSourceTest|PASS|
|V-7.b|模拟器，旧时间线注入及 HTTP 403|A→B→A 后送旧帧、错误、定位、结束。另让新 A 失败|旧时间线不能跳转、连播、报错或影响房间。真实新 A 错误可见，用户重试只新增 0/4|Room · afterRoundTrip / deliverOldEvents · Race · onlyTheLatestMediaCanShowAnErrorAndRetry|PASS|
|V-7.c|模拟器|提交 B 后目标提取失败再重试|B 的同一行重新解析，未回 A 或选相邻集|Interaction · targetFailureRetriesThatRowAndNotItsNeighbour|PASS|
|V-7.d|应用单测、模拟器实际协调器|B 占用前台解析锁等待取消，从下拉切回 A|页面切换取消 B，A 自动取得同一把锁并出画。前台计数归零，不需要测试解除阻塞|Race · switchingAwayCancelsAnInFlightForegroundSniffAndReleasesTheSharedLock · PlayerSourceTest|PASS|
|V-7.e|应用与共享单测|千行列表和受控调度，改选、取消、离页后才运行旧计算|仅改选 C 生效。取消与离页均不提交，反序查找得到下标 2，检查点可中断|PlayerSelectionTest 与 RoadSelectionTest 的千行断言|PASS|
|V-8.a|应用单测、模拟器真实 Activity 停止与恢复|原进度 420 秒，B 只有 24 秒或解析失败。两轮均跨过保存周期并退后台。单测另投递旧帧或起点帧|短 HLS 确实结束并提示续播失败，没有连播。两轮均保留 A 的 420 秒，无成功提示或云写入|Lifecycle · shortHlsEndsBeforeResumeFrameWithoutSavingOrAutoplayEvenWhenStopped / leaveAndCheckNoWrites · PlayerSelectionTest · pendingResumeSurvivesFailedSameEpisodeSwitchAndOnlyNewTargetFrameConfirmsRetry|PASS|
|V-8.b|应用单测、模拟器 Media3|A 失败换 B，B 失败后退后台再回前台重试同一行，确认目标画面|实际解析顺序 0/4 → 1/5 → 1/5，恢复 420 秒后本地和同步写入新线路同集进度。单测严格确认一次并允许保存 435 秒|Lifecycle · failedSameEpisodeThenRetryTargetsOriginalPositionAcrossRealActivityStop / missingInitialSourceThenSameEpisodeRestoresVerifiedTarget · PlayerSelectionTest · [恢复画面](checks/resume.png)|PASS|
|V-8.c|应用单测|换线待恢复 420 秒改为手动 60 秒，再投递两轮旧帧|不再请求旧目标，60 秒帧确认前拒绝保存，之后保存 60000 毫秒|PlayerSelectionTest · handSeekingOnNewRoadSupersedesTheUnconfirmedTargetAndOldFrame|PASS|
|V-9.a|模拟器横竖屏|B 的 EP5、首末、菜单及返回|横、竖屏均从 EP5 分别到 EP4 和 EP7，再回 EP5。首末禁用越界。五档可见，1.5× 生效，可切弹幕，先退全屏再退页|Interaction · controlsAndAutomaticNextUseTheNewRoadAndStopAtItsEnd|PASS|
|V-9.b|模拟器，真实结束事件|打开或关闭连播，B 的 EP5 及末尾 EP6|开启进入 EP7。关闭停在 EP5，末尾停在 EP6|Interaction · controlsAndAutomaticNextUseTheNewRoadAndStopAtItsEnd / disabledAutoplayStopsOnTheSelectedRow|PASS|
|V-10.a|模拟器断开外网，保留本机回环|选择已下载 EP5，正常和损坏缓存，附测元数据无法解码与空播放地址|正常从独立缓存出画。文件或记录损坏均显示离线错误，重试仍查本地，目标在线请求为零|Offline · blockedLookupThenHit / damagedDownloadCannotFallback / unreadableMetadataCannotFallback / blankRequestUriCannotFallback · [错误](checks/offline-error.png)|PASS|
|V-10.b|模拟器|无规则直链和离线库各播放及重试|两路没有虚构线路，不调用规则解析，均可再次播放|Offline · noRoadsInDirectAndLibraryPlayback|PASS|
|V-10.c|模拟器，真实独立缓存|同键下载来自 B 第一行、第二行或无来源，手选第二行|三轮均有离线优先说明，加载下载文件。当前项为第二行，点下一集到 EP6，下标2|Offline · verifyDuplicate · [画面](checks/offline-0.png)|PASS|
|V-10.d|模拟器，隔离历史库|上项三次播放到本地保存周期|线路均为 B，下载集名及下标分别为 EP5 / 0、第5集 / 1、第5集本地版 / 4|Offline · duplicateFromFirstRow / duplicateFromSecondRow / duplicateWithoutSource|PASS|
|V-10.e|模拟器，延迟下载查询|不同集键，查询跨 10.1 秒，正常与损坏文件各一轮|未决期及命中后的目标解析、视频与预取请求、弹幕连接、全量、分桶、热图及云进度读写均为零。文件损坏、记录无法解析和空地址重试都不联网|Offline · delayed / assertNoTarget|PASS|
|V-10.f|模拟器，延迟旧分桶|A 在线后完成同键下载，换 B 时挂起查询|旧连接关闭，放行旧分桶后画面没有 STALE。原在线调用清单不变，无新连接、嗅探或 B 在线媒体请求|Offline · switchingOnlineToOfflineWithSameKeyClosesLiveConnection · [画面](checks/offline-same.png)|PASS|
|V-10.g|模拟器，受控 HLS|延迟查询未命中后在线播放|未决期目标请求为零。放行后读取播放清单与分片并出画。4204 弹幕连接关闭，唯一活跃连接是 4205，全量、分桶、热图和云进度读写恢复|Offline · blockedLookupThenOnlineHls|PASS|
|V-11.a|模拟器，同机双播放页|列表未决时由正在播放的同伴先暂停、再定位 61 秒，主端取消列表|主端仍暂停在 61000 毫秒，服务端只见远端的 pause 和 seek，未给同伴回发|Room · peerCanPauseAndSeekWhileHostIsChoosing|PASS|
|V-11.b|API 35 模拟器，系统画中画|未决时连播、Activity 进入画中画、退页。三种情形事后都投递旧点击。另测普通小窗按钮|仅原线路连播一次。两种小窗都只显示 EP5，返回不复活。小窗返回、连播或退页后旧点击无新增请求。退页后播放器空闲、连接关闭。监听和预取释放另由销毁路径复核|Lifecycle · realPipDismissesPickerAndNormalButtonStillWorks / autoplayDismissesPickerAndExitClosesStream · [系统](checks/pip-picker.png) · [按钮](checks/pip-button.png)|PASS|
|V-11.c|同机两个实际播放页，独立客户端和播放器|两端先播放。两轮 A→B→A 后投递旧播放、暂停及定位，分别从最新媒体暂停或跳转。另测同伴已暂停|旧事件零发送且同伴正常走时。暂停及 63 秒跳转各自只发一次，两端状态一致。另一轮切线时同伴保持暂停，定位 52 秒只发一次|Room · afterRoundTrip / preparingAnotherRoadMustNotBroadcastAPlayCommandToAPausedPeer · [两个页面](checks/room-pause.png)|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|本稿 Digest 与用户批准记录一致，spec-check、spec-diff、spec-review-check 逐项核对 AC-1 和 AC-2。六份提案保持 DRAFT|PASS|
|合入任务|T-1 至 T-4 完成。T-5 的真机对照尚缺。T-6 的本地构建和验证已完成|BLOCKED|
|需求追踪|AC-1 对应 S-1 至 S-5，AC-2 对应 S-6 至 S-11。逐项列出 38 条结果，未扩展至所列六项功能|PASS|
|合规与资源|KMP 边界和合规检查、退出关闭连接、监听及预取释放路径、离线命中无在线请求、正式包不含测试媒体或夹具。未修改跨端协议和存储结构|PASS|
|验证执行|共享及应用单测、Debug 与 Release、设备回归和本地门禁见执行记录。缺少 V-1.b 的实体机结果|BLOCKED|

## 剩余验证与回退

用具备画中画能力的 Android 真机复查同一批样本，重点记录三个入口的第 5 集画面、方向、弹幕和小窗返回。保留设备版本和复测截图后再判断是否归档。模拟器不能代表厂商对窗口、解码和系统返回的处理。不同剪辑和真实外部服务未验证。

若发现误选、历史被覆盖、下载绕回在线或旧操作打断新媒体，停止交付。一起撤回本次同集策略和 Android 页面接入，保留主干起播统计。撤回无需迁移数据，原始按下标换线的风险将恢复。
