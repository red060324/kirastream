# M4.0 Android 本机观测验收

Digest: d18ac2574fe9f33a948a1c49a618ccaf7212d58a1eee3c0a99d94d86f97d6383

在 2026-12-27 北京时间的隔离环境完成。五项行为、十四个场景，以下逐条列出必测结果。设备记录和受控时钟分列。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|API 35 本地 Release|新安装从桌面进入引导，完成后强停重开推荐|引导 317 ms，另一次启动只显示首次推荐 467 ms，热返计数仍为 1|下文设备记录 A 与 B|PASS|
|V-1.b|Robolectric 34 原生绘制|延迟首页数据后分别给空列表和错误|加载骨架无样本，另两次分别为空和失败|FeatureTimingDrawingTest.recommendationEmptyIsDifferentFromLoading 和 recommendationErrorStaysFailure|PASS|
|V-2.a|API 35|切换番剧、音乐、收藏、重复收藏、番剧、我的|5 次切页，四种目标的计数为 2、1、1、1。热返不重复首次|设备记录 B、C|PASS|
|V-3.a|API 35 回环|第 3 项延迟 800 ms，返回再入|首次 1567 ms，缓存 257 ms，正文各一次|设备记录 B|PASS|
|V-4.a|API 35 回环|第 2 项返回 500，封面已显示，在原页点击重新加载详情|两次均有重试入口，新记录只有失败 639 ms 一条|设备记录 B、C|PASS|
|V-4.b|JVM|同值不同身份的两次导航，离开后旧绘制到达，另试拒绝导航|分别中断，无成功，未绑定旧入口|FeatureTimingsTest.identityBeatsRouteAndUnmeasuredNavigationNeverClaimsAnOldClick|PASS|
|V-5.a|Robolectric 34 原生绘制|关键词成功、AI 空、选中音源失败，暂缓实际绘制|状态就绪未计，绘制后依次成功 37、空 73、失败 50 ms|FeatureTimingDrawingTest.keywordAndEmptyAiUseTheirOwnVisibleResultsWithoutQueryLeakage 及 M3MusicSearchUiTest.firstVisibleSourceDeterminesOneTimedResultEvenAfterPaging|PASS|
|V-6.a|Robolectric 34|同词快速重提、切换 AI 和离开后完成|各旧凭证一次中断，总数 3，迟到无成功|FeatureTimingDrawingTest.staleSameKeywordCannotSupplyANewerResultsFirstDraw|PASS|
|V-6.b|Robolectric 34|多源等待中改选另一源，加载第 2 页再切回|选中结果 20 条首绘 150 ms，增加至 40 条和切回后仍 1 条记录|M3MusicSearchUiTest.firstVisibleSourceDeterminesOneTimedResultEvenAfterPaging|PASS|
|V-7.a|JVM|开头及断点 60 秒，READY 先或帧先，插入过期媒体帧|四组分别仅一次成功 270 ms。确认前无法保存，之后可保存。普通开场 confirm 返回 false 也能结算|FeatureTimingsTest.videoReadyAndRenderedAreBothRequiredIncludingOrdinaryNonResumeStart 与 PlaybackProgressTest|PASS|
|V-8.a|JVM|自动恢复、终局错误及恢复前改选、结束前无目标帧、同页重试|自动恢复时 200 加 70 ms，三类终局分别为失败、中断、未确认，重试不改旧终态|FeatureTimingsTest.videoEndOrChangedTargetIsFinalEvenIfRetriedAndRendered 及 V-7.a|PASS|
|V-9.a|Media3 1.5.1、Robolectric、AVD|同曲新旧实例，READY、未知时长、空或失配 period、重复回调和迟判短片|归属有效的推进才记，重复无效，迟判不改写已推进，回环和本地均有匹配事件|MusicServiceAndControllerTest.periodAttributionAndServiceTeardownRejectStaleAudioAdvancement 和 audioStartsFollowDispatchThroughRecoveryTrialBackgroundAndAutoNext，设备记录 D|PASS|
|V-10.a|Android JVM|切换自动换源，拒绝 30 秒试听片段、焦点隔离、停止服务|关闭时一次失败，打开后同次换源总计 55 ms，旧回调无效，销毁和停止时监听均为空|MusicServiceAndControllerTest 两项新增及原有 focus 与 lifecycle 用例|PASS|
|V-11.a|KMP|成功 10、20、30、1000 ms，另 1 失败、1 中断、1 未确认|中位 25、P95 1000、分子 4 分母 5，另一分组无耗时分布|OperationWindowTest.membershipAndTailsAreCalculatedOnlyFromSuccessfulObservations|PASS|
|V-11.b|API 35|1.0 和 1.3 倍字体，反复打开、滚动、清空和返回|功能、最近操作及毫秒值可读，末项可达，空态可退出|设备记录 C|PASS|
|V-12.a|JVM、KMP、API 35|24 线程重复结束、130 次写入、清空时仍在途、进程重启|单次竞争仅 1 条，窗口剩 129 至 30，P95 124，旧代无效，重启无前次引导|FeatureTimingsTest.outcomeRacesAndClearDoNotReviveOldSamples 及 OperationWindowTest，设备记录 A、B|PASS|
|V-13.a|JVM、AVD|失效计时器、含敏感字段查询和媒体、清空新统计|原导航仍执行，条目只有功能、结果、时长，查询和媒体标识未出现，原请求仍保留|FeatureTimingsTest.failedClockIsInertEvenWhileNavigatingAndContainsNoFreeText、V-5.a、V-9.a、设备记录 C 及边界核对|PASS|
|V-14.a|API 35|同机同回环预热缓存，交替安装两版，每组五对冷、热启动|每次列出系统耗时和分母，应用首绘及媒体事件另列|下文基线表与设备记录|PASS|
|V-1.c|Robolectric 34、JVM|待推荐数据就绪额外阻挡绘制 37 ms，并检查恢复状态、音乐与入房入口|前 63 ms 未成功，100 ms 首次计入，非普通创建不计且下一次不补记|FeatureTimingDrawingTest.recommendationDoesNotCompleteAtDataArrivalOrOnSkeleton 与 FeatureTimingsTest.launchOnlyOnceEvenWhenRestoredOrStartedByNotificationOrRoom|PASS|
|V-2.b|Robolectric 34|点击后已导航但未绘制，另走无点击的下载跳转|目标绘制后为 37 ms，后者无底部切换计时|FeatureTimingDrawingTest.targetTabMustDrawAndProgrammaticDownloadsNavigationHasNoTicket 及 KiraNavGraph 中设置入口|PASS|
|V-3.b|Robolectric 34|先画过渡卡，正文 800 ms 返回，37 ms 后才绘制，刷新|实际正文前无成功，计 837 ms，刷新无重复|FeatureTimingDrawingTest.detailSeedResponseAndActualContentAreThreeDifferentMoments|PASS|
|V-5.b|Robolectric 34|AI 预填，空白、纯 tag: 和空白搜歌|AI 首次绘制仅计 37 ms，三种无效提交无样本|FeatureTimingDrawingTest.aiPrefillDrawsOnceInvalidSearchesDoNotStart 与 V-6.b|PASS|
|V-6.c|Robolectric 34|B 返回未绘制，旧 A 后到|本阶段仍显示 A。A 已被中断，B 未借用 A，切换模式后 B 中断|FeatureTimingDrawingTest.staleSameKeywordCannotSupplyANewerResultsFirstDraw|PASS|
|V-9.b|Robolectric 34|没有页面时先推进 A，自动 B，再换代恢复|A 120 ms，B 300 加 90 ms 且只记一次，重复推进与普通暂停恢复无新样本|MusicServiceAndControllerTest.audioStartsFollowDispatchThroughRecoveryTrialBackgroundAndAutoNext|PASS|
|V-10.b|Robolectric 34、JVM|服务销毁再建，旧实例和新实例推进，正常结束无推进，断点前报错|旧中断，新推进，无确证结束为未确认，续播错误为失败|MusicServiceAndControllerTest.periodAttributionAndServiceTeardownRejectStaleAudioAdvancement 及 V-8.a、V-9.b|PASS|
|V-11.c|KMP、Robolectric 34|1 到 19 和 1000 ms，另组没有可判定起播|P95 19，零分母提示尚无可判定起播，无虚构百分比及成功分布|OperationWindowTest 及 FeatureTimingDrawingTest.panelWithNoDecidableStartsDoesNotInventAZeroRateOrDuration|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|调研、范围和方案独立复核完成。research-check、spec-diff、spec-check 和 spec-review-check 对应本稿，5 项 ADDED 仅进入 diagnostics|PASS|
|合入任务|T-1 至 T-6 均覆盖。双版本交替、实际首绘、同曲恢复与自动续曲均有实测。已同步至 829a3b3|PASS|
|需求追踪|I-1 至 I-7、AC-1 至 AC-5、S-1 至 S-14 对应上表 26 行，原页重试及设置跳转额外走通|PASS|
|合规与资源|KMP 架构脚本及生产扫描通过，未引入 SDK、跨业务依赖或新权限。晚到回调、监听释放、诊断隔离和 24 次切页实测见下文|PASS|
|验证执行|test-quick、pre-merge、全量 Android 和共享模块 444 项、双构建、Native 目标测试编译、API 35 仪器播放两轮通过|PASS|

## 设备记录与边界

下列字母只是实验编号。使用独立 API 35 Google APIs arm64-v8a AVD，4 核、3072 MiB、SwiftShader、1080×2200、420 dpi，默认动画，关闭快照、摄像头和音频，飞行模式。网络只使用 adb reverse 到本机。设备详情见 [首次取证](evidence/android35.md)。没有个人媒体、账号或服务端样本。界面读数来自 UIAutomator 的应用节点，另检查放大字体的实际画面。未把整份界面树或设备日志放进仓库。

- A，新安装。普通桌面入口打开添加来源引导，先跳过，转到我的、高级网络与诊断。面板 2 项，引导 317 ms、切到我的首绘 172 ms。换进程再打开不保留本次引导。
- B，有缓存。上一组热返结束，打开第三张卡片、返回、再开，再进入第 2 项并在原页重试。第 3 项为 1567、257 ms，第 2 项为 639 ms 失败，另外首次推荐 467 ms、我的 85 ms。仅 5 项，成功详情中位 912 ms，P95 为 1567 ms。单独更换回环端口模拟同一详情 500 再 200，原页重试后能读到正文，仍仅有一条 325 ms 的详情失败。使用音乐通知 action 加恢复标记、入房 VIEW 深链分别强停重启，两次走入诊断时都只有切到我的一项。
- C，隔离和可读性。清空后无功能记录，展开最近请求仍可见两次失败及 258、844、203、75 ms 四条成功。番剧、音乐、收藏、收藏、番剧、我的顺序产生 53、76、37、50、48 ms 五条。1.3 倍字体的额外测试从顶部操作到最近记录末尾均可滚动，重开、清空、返回和恢复 1.0 倍字号均完成。从设置的存储与离线管理进入管理离线后再回我的，面板只有首次推荐 1173 ms、切到我的 108 和 47 ms，无收藏页签操作。清空前后规则诊断入口都在，0 条状态独立。规则记录带内容的原回归与新增记录器的代次隔离分开核验。
- D，调试构建的仪器测试。用 AndroidJUnitRunner 执行 M3BilibiliFmp4PlaybackTest，1 项通过。项目内已有 fMP4 经 302 回环和本地 m4a 分别为 462 ms 和 124 ms，分母各 1。起点为测试播放器安装观察、设置源之前，终点为当前媒体 period 匹配的音频推进。READY、选中音轨、拖动、无播放异常的原断言仍在。最终调试构建复跑用例仍通过，同样两个值分别为 289 和 147 ms。完整调度到回调由控制器受控时钟 120、390、55 ms 验证，视频为 4 种事件顺序各 270 ms。这些人工时间只验证口径。模拟器信号不证明物理发声、屏幕显示时间、线上源速度或完整歌曲可播。

## 启动基线

基准 A 为 3f13389 对应 Android 源码。B 初测后修整房间判断复用、查询解析和异常事件保护，再用最终候选做 A1 → B1 → B2 → A2。主干更新 829a3b3 仅涉及 Windows 打包兼容脚本。两侧均用本机 Gradle 9.9.4、JDK 17 和相同本地签名、收缩配置与 API 地址构建。构建内版本为开发默认值，非正式包。APK 摘要前缀为 A `91313a7aa4df`，B 初测 `f25009669b4b`，B 最终 `91b9ef33262d`。

1. 在 apps/android 执行 `gradle :app:assembleRelease -PKIRASTREAM_API_URL=http://127.0.0.1:18733/ --offline --max-workers=4`，每版留存本机副本。回环推荐接口返回 9 个不同正整数 bgmId，标题为 Lab 加序号，日期 2026-01-01、评分 8，hasMore 为 false。详情第 3 项延迟 800 ms，第 2 项返回 500。模拟器禁用默认网络，使用 `adb reverse tcp:18733 tcp:18733`。两个本地包保留相同缓存，不和首次取证中的正式包混算。
2. 每个交替组重新安装覆盖、先启动一次并确认卡片。按 [系统计时命令](evidence/android35.md) 使用 `am start -W -S` 启动后核对桌面 MAIN 和 LAUNCHER、推荐及六个可见日期，按 Home 后确认离开，再用不含 -S 的命令热返。每组五对，系统 LaunchState 均分别为 COLD 与 HOT，Status 为 ok。每组末尾取一次 `dumpsys meminfo`。下表单位为毫秒及 KiB，冷、热启动耗时是系统读数，均不替代面板记录。

|组|冷 TotalTime|冷中位|热 TotalTime|热中位|总 PSS|Java Heap PSS|
|---|---|---|---|---|---|---|
|A 原测|579, 481, 460, 440, 417|460|144, 118, 324, 82, 66|118|42516|6008|
|B 初测|2240, 1568, 1560, 1021, 673|1560|420, 105, 173, 204, 151|173|44424|6520|
|A1|1171, 1299, 1488, 761, 1391|1299|152, 398, 347, 611, 468|398|41409|3388|
|B1|781, 615, 616, 568, 673|616|112, 167, 205, 129, 149|149|43734|5872|
|B2|491, 1079, 722, 831, 1286|831|137, 222, 651, 207, 267|222|44265|6116|
|A2|596, 476, 1195, 751, 1501|751|165, 295, 397, 347, 283|295|41003|3276|

只看交替组，各版本各 10 对。冷中位 A 1183、B 697.5，热中位 A 347、B 186。原始两组方向相反。主机有并发负载、ART 编译和回收时机未固定，冷启动跨 476–1501 ms，候选热返也有 651 ms 的长尾。不基于这些数据宣称变快或变慢，不将单台模拟器设为发布阈值。

内存另查 Dalvik Heap 的 Heap Alloc。交替顺序为 4026、4002、4090、3930 KiB。候选两组 Java Heap PSS 都偏高，而已分配大小接近。PSS 含已驻留的页，不能把差值直接归于长期保留的统计对象。各组均只有 1 个 Activity、7 个 View。

另做相同顺序的连续切换。分别安装 B 和 A，普通启动后按音乐、收藏、我的、番剧循环 6 轮。每次检查回到同一列表，取相同的 meminfo，均未打开性能面板。

|切换次数|A 总 PSS KiB|B 总 PSS KiB|两版 View 个数|两版 Activity 个数|
|---|---|---|---|---|
|0|53320|53438|7|1|
|8|63848|64754|12|1|
|16|62468|63286|12|1|
|24|63333|63726|12|1|

访问各页后两版都多了相同数量的 View，随后保持稳定。第 24 次的 B 与 A 相差 393 KiB。再手动进入我的查看面板显示 26 项，即首次推荐 1 次，四种切换分别 6、6、6、7 次。这里没有观察到随操作数持续增长的信号，不能据此排除长期泄漏、OEM 差异或真实视频页面的额外开销。

## 可追溯性与回退

- 单测按类名可在 `apps/android/app/src/test`、`apps/android/core-common/src/commonTest` 及 `apps/android/core-anime/src/commonTest` 检索，仪器用例在 `apps/android/app/src/androidTest`。在 Android 工程目录重跑下列目标，JUnit XML 按模块放在 build/test-results，测试重跑会覆盖本地结果。实验时钟和合成媒体均只在测试路径。
- 新增记录从 `FeatureTimings` 到 `OperationWindow` 仅传枚举、单调时钟值和内存凭证。没有引入文件写入、SDK、网络客户端或后台调度。媒体身份只在原播放器监听中本地比对。回环复查只出现已有接口。桌面、服务端协议、iOS 交互与原权限声明均未修改。
- 暂不做长周期采样、告警或上报。本机没有实体 Android 设备和完整 Xcode。Kotlin/Native 在本机只覆盖模拟器目标编译，真实模拟器测试与 Swift 由仓库的必需检查负责。原始搜索乱序在 V-6.c 中可复现，归入后续可靠性阶段。回退时撤回本次 Android 接线、聚合规则与相应能力记录，无数据迁移，已有诊断不依赖新记录。
- 授权为 U-3 的本轮临时批准，交付只可签署合入与 `policy=skip`，不发布、不部署。此处的 PASS 是推送前验收，合并事实另以 GitHub 当前 head 的检查和合并提交为准。

## 复跑入口

仓库根执行 `make test-quick`、`bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`、`make pre-merge` 和 `git diff --check`。生产合规检查零违规，Go vet 和 -race、TypeScript 检查及前端用例通过。macOS 链接器在 Go 竞态库产生 LC_DYSYMTAB 警告，进程返回 0。Gradle 给出旧功能弃用提示。

```sh
cd apps/android
gradle :core-common:desktopTest :core-common:testDebugUnitTest :core-anime:desktopTest :core-anime:testDebugUnitTest :core-music:desktopTest :core-music:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest :core-common:compileTestKotlinIosSimulatorArm64 --no-daemon --offline --max-workers=4
```

5 分 10 秒，317 个任务中 42 个执行，275 个为最新。测试结果按构建 XML 统计，跨目标重复执行分别计数。三共享模块 Desktop 分别 8、78、49 项，Android JVM 分别 8、78、40 项，应用层 45 组共 183 项，合计 444 项，失败、错误、跳过均为 0。原 DiagnosticTimelineTest 的脱敏、复制数据、清空迟到事件及重试隔离通过。
