# M4.1 独立复核记录

Review: INDEPENDENT
独立基线: m41boundary 在不读 specs/changes/ 下盲审 U-1 至 U-5 原话与四项现象：最小结果限于 Android 搜番仅最后有效提交可写入且切模式复位加载、云端 409 纯客户端解析自愈且不盲目覆盖更远远端进度、重启后音乐含 QUEUED 冷读收敛与番剧空地址不再卡死阻塞详情重加且消除死按钮、一起看播放意图下缓冲不误发 pause 且主动操控与参考态一致。必须保留双域隔离、已有离线文件与手动暂停、懒加载、M4.0 口径、Go 服务端零改动及他端兼容。不得扩至后端部署、协议扩展、搜歌/他端重构、冲突弹窗或强跳、重启自动开下或发版。
Digest: c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb
Approval-Digest: c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb

|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|调研|调研|m41research2|fd506564ab02030a9f7b0f4b8a283551ed52b66de54d8fa9e31789793b456f77|R01–R11，复核 E-1 至 E-59 源码与 Go CAS 用例，核实首轮 3 项 Major 与 2 项 Minor 全部结清；反例涵盖加载中切模式、ON_PAUSE 计时中断、次轮定时覆写、零值 409、播放页冷读、番剧死重试与退页暂停|未独立重跑 Robolectric 与 API 35 探针；会话原话属仓外上下文；未对真实 PG 与多端 WS 房间实测；已交接 Media3 行线上漂移频率属 R-7 未知项|通过|
|范围|范围|m41boundary|4a2ded4ad1859545dd7a5a86906b25e36065ce17b5217fd7a3ab181057881bf9|S01–S12 与压力测试，对照原盲审基线复核 I-1 至 I-10 及修订后的 I-9（严格非空字段校验与串行权威 409/200 采纳较小正版本），确认无越界与规则冲突|本地隔离测试不等价于真实低内存杀进程与真实 PG 并发；已交接 Media3 行维持 R-7 非目标边界|通过|
|方案|产品|m41boundary|c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb|P01–P10、S11，核对 M4.1 止步边界、追平写成功后清零基准恢复单端回拉、OfflineDownloadRow 紧凑控件与混合有效行保护、全可空 DTO、暂停房切流与本地 STATE_ENDED 远端 seek 反例|本地验证环境边界已在 test-plan.md 透明披露；已交接 Media3 行维持 R-7 显式边界|通过|
|方案|技术|m41tech|c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb|T01–T12，核验 Media3 1.5.1 ListenerSet.flushEvents 字节码与四模块源码，确认首轮 5 项 Major 与 5 项 Minor 全部结清；追查冷开深链首播、Dispatchers.IO 兼容与微内核边界|已交接 Media3 行冷启滞后属非目标边界；WatchPartyClient 断网期尽力投递依赖 20s 校准兜底|通过|
|方案|测试|m41test|c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb|Q01–Q10，确认首轮 5 项 Major 与 1 项 Minor（真实屏幕与生产桥接接线、在途抢返与 AI 替身、混合离线 UI、批处理饿死与非空库三入口懒加载、Go 全零 409 负对照与环境边界）全部结清|单机模拟器和 MockEngine 不等价于公网多端 WS、真实 PG 并发、OS SIGKILL 与实体机 Release 实测|通过|

|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|调研|Minor|旧 research.md R-3|原 R-3 易被误解为服务端会阻止位置回退，实际服务端仅校验版本号|明确区分服务端版本一致可覆写风险与尚无现场证据的主动回看意图，补录 sync_store.go 证据|采纳|m41research 对首版 f1662cb2 的发现，已补 E-46 并重写 R-3，经 m41research2 复核通过|
|REV-2|调研|Minor|旧 research.md E-39 E-40|详情页点击限制在 DetailEpisodesTab.kt:382-388，搜索加载优先级在 SearchScreen.kt:249-263，原行号偏窄|分别扩至 359-389 与 249-317|采纳|m41research 对首版 f1662cb2 的发现，已扩展行范围并经 research-check 与 m41research2 复核|
|REV-3|调研|Major|旧 research.md E-23 至 E-29 R-6|遗漏 handleExitBack 无抑制暂停、loadStreamWithMode/loadPureOffline 程序化起播、STATE_ENDED 重播 playWhenReady 原为真，及 seek/建房读 exoPlayer.isPlaying 污染 refIsPlaying|补录 PlayerScreen.kt 与 PlayerControls.kt 证据并修订 R-6 与选择限制|已复核|m41research2 首轮对 764be67d 的发现；已补 E-50 至 E-52 并更新 R-6，第 2 轮复审 fd506564 确认结清|
|REV-4|调研|Major|旧 research.md E-15 至 E-22 R-4 R-5 R-7|遗漏 Desktop 共享调用方、MusicPlayerScreen 冷读、KiraStreamApp.onCreate 懒加载边界、番剧同进程嗅探失败/限时暂停丢 pendingRequests 与 FAILED 死重试按钮、Media3 懒加载对账边界|补齐跨端与播放页冷读证据、扩展 E-20/E-22 并在 R-4/R-5/R-7 公开边界|已复核|m41research2 首轮对 764be67d 的发现；已扩展 E-20/E-22 并补 E-55 至 E-59，第 2 轮复审 fd506564 确认结清|
|REV-5|调研|Major|旧 research.md E-1 E-2 R-1|遗漏加载中 setMode()/空提交未复位 isLoading 导致锁死加载圈，及 InterruptOnExit 在 ON_PAUSE/ON_STOP 触发 leaveSearch()|补录 PageTimings.kt 证据，明确 isLoading 复位与计时中断/请求取消解耦|已复核|m41research2 首轮对 764be67d 的发现；已补 E-47 并更新 R-1，第 2 轮复审 fd506564 确认结清|
|REV-6|调研|Minor|旧 research.md R-2 R-3|低估次轮 10s 定时上报覆写远端风险，缺少并发 syncVersion 单调性、无行零值 409 与 iOS SyncRepositoryImpl 兼容说明|补录 E-53/E-54 并细化 R-2/R-3|采纳|m41research2 首轮对 764be67d 的发现；已补 E-53/E-54 并更新 R-2/R-3，第 2 轮复审确认结清|
|REV-7|调研|Minor|旧 research.md E-36 与正文|E-36 行号截断至 61 行、「错误列表」易歧义、缺少生产仓库重抛 CancellationException 证据|扩展 E-36 至 117 行、改为「错位列表」并补 E-48/E-49|采纳|m41research2 首轮对 764be67d 的发现；已修订并经第 2 轮复审确认结清|
|REV-8|调研|Minor|research.md E-59 与正文第 3 条|将 onCreate 未触发离线整理直接归因于保护 jsSandboxPort 懒加载超出 #L499-L517 字面事实，实际懒加载护栏在 KiraStreamApp.kt#L273-L308 与 MusicSourceConfigScreenTest.kt#L80-L96|在方案与计划中直接引用真实懒加载护栏与测试|采纳|m41research2 第 2 轮非阻塞意见；已在 plan.md 明确引用 #L273-L308 与既有单测并经方案评审核验|
|REV-9|范围|Major|旧 spec.md I-2 I-9|I-9 无条件要求版本号单调更新，与 I-2 经读取核实无行零值 409 后归零复位冲突，且未区分明确 404 与网络/5xx 失败|在 I-2/I-9 明确仅当零值 409 经读取明确核实服务端返回 404 无行时允许归零复位，网络或非 404 错误严禁回退或归零|已复核|m41boundary 对 8976820a 的发现；已修订 I-2/I-9，经复审 81ea511a 与 4a2ded4a 确认结清|
|REV-10|范围|Major|旧 spec.md I-1|「仅允许最后一次有效提交写入」在加载中提交空串/tag: 或切模式未发新有效提交时，允许先前在途有效请求覆写校验提示或新模式页面|修订 I-1 明确切模式或提交无效输入均立即失效旧请求并复位加载态|已复核|m41boundary 对 8976820a 的发现；已修订 I-1，经复审确认结清|
|REV-11|范围|Major|旧 spec.md I-3 I-10|I-3 将番剧同进程失败/暂停混入丢请求路径与 I-10 冲突，且遗漏重启后直接进入番剧详情选集页的冷读入口|在 I-3/I-10 明确区分同进程保留请求与重启无地址无请求解阻，覆盖收藏离线页与详情选集页两处冷读且不唤醒 Media3|已复核|m41boundary 对 8976820a 的发现；已修订 I-3/I-10，经复审确认结清|
|REV-12|范围|Minor|旧 spec.md I-2 I-6 I-9|冲突恢复的远端进度基准若未按档案与剧集重置，切集后会误压制新集上报；另需在正文与计划落实止步边界与 REV-8 护栏|在 I-2/I-9 补写远端基准隔离重置，并在正式正文与 plan.md 落位两项跟踪项|采纳|m41boundary 对 8976820a 的发现；已修订并经范围与产品复审确认结清|
|REV-13|方案|Minor|旧 plan.md §2 Saved 分支|冲突追平写成功后继续保留并抬高 conflictRemoteFloorMs，会导致后续单设备合法回拉被误屏蔽|Saved 成功后清零 conflictRemoteFloorMs = 0L 并补 V-5.a 回拉回归|采纳|m41boundary 与 m41tech 对 b65226be 的共同发现；已改 spec.md/plan.md/test-plan.md 并经复审 c3dc321f 通过|
|REV-14|方案|Suggestion|旧 plan.md §3 OfflineDownloadRow|320dp 窄屏与大字号下替换按钮可能挤压剧集标题与错误原因|使用紧凑控件承载「去详情重选」|采纳|m41boundary 对 b65226be 的建议；已写入 plan.md §3 与 tasks.md T-3|
|REV-15|方案|Major|旧 plan.md §2 409 DTO|复用带非空默认值的 WatchProgressDto + coerceInputValues=true 会将缺字段或 null 的畸形 409 静默填值绕过校验，且响应空 profileId 不可归一化为 default|新增全可空 WatchProgressSnapshotDto/ProgressConflictResponseDto，仅归一化请求侧 profileId，严格匹配 Go 全零 6 字段，并补 V-6.a 与 dexdump|已复核|m41tech 对 b65226be 的发现；已修订 plan.md/spec.md/test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-16|方案|Major|旧 spec.md I-9 与 plan.md §2|串行同步内对权威 409 或核验 GET 200 强用 max(version, remote.version)，在服务端删行重建为较小正版本（5 -> 1）时永久死锁 409|区分慢 loadInitial 防回退/防倒灌与串行 syncProgress 采纳服务端当前正版本，更新 I-9/AC-2/S-6/plan.md/V-6.a|已复核|m41tech 对 b65226be 的发现；经 m41boundary（范围+产品）、m41tech 与 m41test 复审 c3dc321f 确认结清|
|REV-17|方案|Major|旧 plan.md §3 AnimeOfflineManager|pause/onForegroundDataSyncTimeout 与 workerJob 竞态误删 pendingRequests 或抢跑 Ep2，ensureWorkerRunning 存在失唤醒，写回缺暂停屏障，enqueue(item) 漏整理|增加 pausedIds 屏障、pause cancelAndJoin、超时先停 workerJob 与 resolveJobs 后 single-shot 落盘、退出前 queueMutex 二次确认清 workerJob 及全入口对齐|已复核|m41tech 对 b65226be 的发现；已修订 plan.md §3/tasks.md/V-10.a，第 2 轮复审 c3dc321f 确认结清|
|REV-18|方案|Major|旧 plan.md §4 runProgrammatic|Media3 1.5.1 ListenerSet.flushEvents 重入延迟导致 onPlayerError 同步调 loadStreamWithMode 时 runProgrammatic 提前退栈，向暂停房间误发 play|onPlayerError 三处自动回退改为 scope.launch 回调外派发，applyProgrammaticMediaLoad 保持暂停房间意愿并经 V-14.a 真 ExoPlayer 回归|已复核|m41tech 基于 Media3 1.5.1 字节码对 b65226be 的发现；已修订 plan.md §4/V-14.a，第 2 轮复审 c3dc321f 确认结清|
|REV-19|方案|Major|旧 plan.md §4 PlayerWindow PiP|DisposableEffect(activity, player) 注册 BroadcastReceiver 未用 rememberUpdatedState，入房后 PiP 播完重播捕获陈旧闭包漏发 play|用 rememberUpdatedState 包装 onPip/onReplayFromEnded 且回调直读 watchPartyClient.connectedRoomCode.value|已复核|m41tech 对 b65226be 的发现；已修订 plan.md §4/V-13.a，第 2 轮复审 c3dc321f 确认结清|
|REV-20|方案|Minor|旧 plan.md §1–§4 多处细节|loadInitial 持锁与跨 404 倒灌、SyncApi/SyncRepository 默认方法与协调器落位 :core-anime、LaunchedEffect 主线程扫盘与 reconciled 缺 @Volatile、远端 STATE_ENDED seek 取值、tag: 与 isLoading 同步前置|全部采纳：锁外读+syncEpoch、默认方法与 commonMain 落位、Dispatchers.IO+@Volatile、needSeek 取 playWhenReady、同步前置校验|采纳|m41tech 对 b65226be 的 Minor-6~10；已全量修订并经第 2 轮复审确认结清|
|REV-21|方案|Major|旧 test-plan.md V-4.a–V-7.a|同步测试未覆盖 PlayerScreen 真实 Compose 接线（切集/换档重置、纯离线与 positionForSave 门禁）|抽取生产 PlayerCloudSyncEffect 并在 V-5.a/V-7.a 补真实 Robolectric Compose 接线测试|已复核|m41test 对 b65226be 的发现；已修订 plan.md/test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-22|方案|Major|旧 test-plan.md V-12.a–V-15.a|一起看内联回调未抽生产桥接导致测试漂移，且 V-12.a 缺缓冲见证与假 play 检查、V-13.a 漏 playWhenReady==false 重播、V-15.a 漏 onLocalExit->reset 与异常恢复|抽取 6 处生产桥接供真 ExoPlayer 与 JVM 直接调用，补齐 4 项反例断言|已复核|m41test 对 b65226be 的发现；已修订 plan.md/test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-23|方案|Major|旧 test-plan.md V-1.a|仅测 B 先于 A 与旧关键词，可被只查 !isLoading 或漏护 AiRepository 分支穿过|V-1.a 要求双非协作 suspendCoroutine 替身，补齐在途抢返与 AI 转关键词/AI 逆序|已复核|m41test 对 b65226be 的发现；已修订 test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-24|方案|Major|旧 test-plan.md V-8.a–V-11.a|漏正向保护已交接 Media3/同进程失败行按钮、2 集批处理饿死、MusicPlayerScreen/DetailScreen 真实冷读与非空库三入口懒加载|补齐混合 4 类行 UI 正反断言、2 集批处理、真实 DetailScreen/MusicPlayerScreen 挂载与非空库三入口懒加载|已复核|m41test 对 b65226be 的发现；已修订 test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-25|方案|Major|旧 test-plan.md V-4.a/V-6.a/V-7.a|零值 409 夹具未精确对齐 Go 全零载荷，漏测非 VERSION_CONFLICT、positionMs==remotePos 相等边界与新方法 CancellationException 重抛|对齐 Go 全零 JSON 并补齐全部负对照、相等边界与取消重抛断言|已复核|m41test 对 b65226be 的发现；已修订 test-plan.md，第 2 轮复审 c3dc321f 确认结清|
|REV-26|方案|Minor|旧 test-plan.md 导语与 V-3.a/V-11.a/V-15.a|缺各环境边界说明、具体 CI 命令与 ViewModelStore.clear() 非协作对照|新增环境边界章节、落地具体 Gradle 命令并明确 ViewModelStore.clear() 验证|采纳|m41test 对 b65226be 的 Minor-1；已修订并经第 2 轮复审确认结清|
|REV-27|方案|Suggestion|plan.md §2–§4 与 V-14.a 实施细节|syncEpoch 加 @Volatile 或锁内读、pause cancelAndJoin 后复查 store 兜底交接竞态；applyProgrammaticMediaLoad 默认 targetPlayWhenReady=true 并在 V-14.a 加测 false->true 跃迁拦截|在实施阶段直接采纳落入代码与 V-14.a 用例|采纳|m41tech 与 m41test 第 2 轮非阻塞实施建议，不改变需求范围与契约|

首轮完整方案摘要 `b65226bef9f05215273b785314ecc72060885ef8245d0355fe62c0bb55c73569`：m41boundary 产品首轮通过（1 Minor 1 Suggestion），m41tech（5 Major 5 Minor）与 m41test（5 Major 1 Minor）首轮退回。修订后提交第 2 轮统一版 `c3dc321fe69d6400edef208f840a81d3656bc595c7b04e269e4c455cdd4bf2eb`（同步更新 `I-9` 范围摘要 `4a2ded4ad1859545dd7a5a86906b25e36065ce17b5217fd7a3ab181057881bf9`），m41boundary（范围与产品）、m41tech（技术）与 m41test（测试）三角色均已通过且无残余 Blocker/Major。

授权核对见 `research.md` U-3、U-4 与 U-5：用户在原分期流程中明确临时默认批准经完整独立复核的 Spec、测试全绿后合入且不发版不部署，并于暂停后在 2026-12-27 22:42 回复「继续吧」恢复推进 M4.1；本轮止步于 M4.1 合入（不自动顺延 M4.2+、不发版、不部署、不修改交付控制面）。
