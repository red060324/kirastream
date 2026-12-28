# M4.1 用户看到的内容、进度和控制是否属于当前操作

Kind: bug
Risk: high
Branch: fix/m41-android-reliability
Base: c4098a8e06d9897785791e4469a5919d17e07991

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「你分析一下现在安卓端的所有功能，有没有什么地方还可以优化的？还有我们客户端是不是应该加个观测？就是经典的打开什么功能耗时多少什么的等等」|本会话 Android 盘点问题。全功能修复未被指定为本阶段结果|
|U-2|限制|「ok，先做 M4.0，深度调研一下，出个 spec 给我看看」|本会话先行阶段，见 specs/archive/20261227-m4-client-observability/spec.md。本期以此为已有行为。|
|U-3|目标|「出了spec之后你直接实现吧？测试没问题的话你就合入但是先不发版，继续做你后面规划好的，还是按照现在的开发流程但是暂时你出来的spec都默认通过，你持续进行后续的流程，直到今天上午8点或者任务完成」|用户明确继续先前分期，其中 M4.1 的原文为「正确性与可靠性专项」「修复搜索乱序、同步冲突、离线恢复、一起看误暂停风险」。批准仅覆盖该阶段必要结果和保护措施。|
|U-4|限制|「测试没问题的话你就合入但是先不发版」「还是按照现在的开发流程但是暂时你出来的spec都默认通过」「直到今天上午8点或者任务完成」|同一条用户补充，北京时间 2026-12-27 08:00 截止。独立复核成稿后依授权实施，验收通过方可合入。禁止发版，未授权部署。|
|U-5|限制|「先暂停吧」「继续吧」|用户于 M4.1 调研首轮复核后暂停，并于北京时间 2026-12-27 22:42 明确回复「继续吧」恢复推进当前 M4.1 流程；沿用独立复核、验收后合入、不发版与不部署限制。|
|F-1|现状|关键词、标签、AI、预填、结果跳转和 M4.0 仅观察本次有效绘制的区分要保留|E-1 至 E-3、E-40，specs/capabilities/diagnostics/spec.md|
|F-2|现状|现有云端乐观锁、按档案与剧集区分的进度、续播确认和纯离线保护继续有效|specs/20261211-phase3-sync-and-admin/spec.md AC-1、specs/capabilities/playback/spec.md、E-8 至 E-13|
|F-3|现状|两域下载独立、已有文件与用户操作受保护，番剧解析后由 Media3 管理|E-15 至 E-22、E-31 至 E-32、E-38 至 E-39|
|F-4|现状|一起看保留主动操控、房间下发、定位防回声、退出重置和偏差校准|specs/20261218-watch-party-polish/spec.md、E-23 至 E-28、E-36|

## 用户现场与复核路径

用户同意依次推进 Android 盘点后的阶段，未报告生产事故。四项来自盘点，当前没有线上日志、用户设备、跨设备丢失率或服务端故障证据。先在固定旧实现上运行[隔离实验](evidence/replay.md)。进程内控制网络返回顺序、Ktor MockEngine、Go handler 测试、Robolectric + Room 和单台 API 35 模拟器分别验证客户端、服务端和媒体边界。只报告给定输入的实际结果。

- **切换搜索**。同词两次的 M4.0 绘制测试已能显示旧行，逆序异词及跨模式各一次也能覆盖。单次请求返回正常。没有复用网络、图片和服务端排序，排除必须依赖缓存串写或输入词相同的解释。换模式后出现错位列表（如 AI 模式下仅写入关键词 `items` 且清空 `aiHits`）时界面可显示空结果，内存里的旧行不一定会在该模式直接画出。此外，`setMode()` 与空串提交在旧请求加载中均未复位 `isLoading = false`，而界面渲染优先显示 `isLoading` 高于 `errorMessage`；`InterruptOnExit` 在 `ON_PAUSE`/`ON_STOP` 也会调用 `leaveSearch()`，因此计时中断不能直接等同于取消在途搜索。
- **进度冲突**。两轮输入 30 秒和 40 秒，期望版本都为 5。模拟冲突中同集同档为 90 秒、版本 6，两次都得空值。处理器另有真实 409 对照。这里证明本地不能按冲突推进版本，不声称服务器已丢数据。旧版初次读取和定时器并发写 `syncVersion`（缺少单调保护），且进入房间时跳过初始读取。若在本地落后于远端时直接刷新 `syncVersion`，即便当次不重送，下一轮 10 秒定时上报仍会以新版本覆盖更远的远端进度；此外服务端无行且 `expectedVersion != 0` 时会返回零值 `Latest`，只看 HTTP 409 不足以相信零值、错误身份或过期快照。
- **离线恢复**。模拟旧记录时音乐三行在列表观察后仍为活动态，现有主动整理只修复解析与下载两行。Android 除双域下载页外，`MusicPlayerScreen` 也直接冷读音乐离线流，Desktop 同样直接构造消费 `:core-music` 的 `MusicOfflineManager`，且 `KiraStreamApp.onCreate()` 为保护 `jsSandboxPort` 懒加载未触发整理。番剧在仅有空地址记录时先暂停再继续仍暂停；即使在同一进程内，嗅探失败/异常（`#L459`、`#L486`）与限时暂停后工作协程（`#L336-L355`、`#L396-L397`）也会移除 `pendingRequests`，令 `FAILED` 的「重试下载」按钮和 `PAUSED` 的继续均成静默空操作。已交接 Media3（`requestUri` 非空）的记录由懒加载 `animeDownloadManager` 管理且无 `onInitialized` 同步，冷启未触发初始化时 Room 状态可能滞后，不能与空地址记录混为一谈。读列表时复用会清理孤立片段的入口也有副作用需核对共享契约。
- **一起看**。两次真实 ExoPlayer 试验均在没有请求暂停的定位缓冲阶段捕获 pause/2/true。加入按钮切换作对照得到 pause/3/false。无远端事件，说明单纯扩大防回声窗口无法区分两者。除 `onIsPlayingChanged` 外，源码中 `handleExitBack` 在 `onDispose` 关闭房间前未抑制即调用 `exoPlayer.pause()`，`loadStreamWithMode`/`loadPureOffline` 程序化调用 `stop()` 与 `playWhenReady = true`，`STATE_ENDED` 下 `togglePlayback` 调 `seekTo(0L); play()` 时 `playWhenReady` 原为 `true`，且本地 seek、远端 seek 与建房均将缓冲期可为假的 `exoPlayer.isPlaying` 写入 `refIsPlaying`/建房初态。探针复用了旧回调函数体和同步控制器，输出止于发送调用，完整房间协议和他端实际感受未知。

## 版本与旧保护

用 `git diff -U0 android-v1.8.3 88036bc -- <对应路径>` 对照正式版 c1e8700 和 M4.0。播放器与搜番加入了计时和绘制归属，保存分支、isPlaying 广播及搜番无提交隔离的风险在此之前已存在。同步仓库、两个下载管理器和服务端对应函数不因 M4.0 变化。用 `git blame -L 起始行,结束行 Base -- 文件` 追溯相应语句，搜索请求与番剧继续分支可追至 d3956fa，音乐整理与双域页可追至 787fb7b，进度版本提交和异常映射可追至 26a0d95、4106172，暂停映射可追至 3fdc42f。这些是相关行的历史锚点，不能据此认定首次出错版本。未找到四项均正常的上一个版本。旧测试能证明局部成功，未覆盖本次交错。

## 证据索引

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/search/SearchViewModel.kt#L43-L127|Base|顺序提交和切模式|仅中断计时。成功、失败都可复制当前状态并写入旧负载，未核对来源|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/search/SearchScreen.kt#L105-L133|Base|离开、预填与切模式|关键词和 AI 各有预填路径，退出交给同一模型|
|E-3|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/diagnostics/FeatureTimingDrawingTest.kt#L234-L256|Base|核对旧测试|同词逆序在真实绘制前保留旧行。断言只保护观测不冒领，仍允许旧内容覆盖|
|E-4|外部|https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/ensure-active.html|2026-12-27|核对取消模型|取消需要协作。非协作返回仍须验证所属操作|
|E-5|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/SyncApi.kt#L77-L86|Base|追踪 PUT 响应|和普通 HTTP 请求共用解码器|
|E-6|源码|apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/KtorApiSupport.kt#L29-L35|Base|检查非成功状态|先抛 RemoteHttpException，409 响应体未传递|
|E-7|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/repository/SyncRepositoryImpl.kt#L25-L48|Base|核对失败映射|取消上抛，其余异常返回空值，冲突与超时不可区分|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L855-L886|Base|切集、进房、离线路径|不在房间时尝试取回版本，纯离线跳过，选集和错误状态保护进度|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L915-L939|Base|定时器|每两次本地周期且有正位置才在线上报，结果为空不会刷新版本|
|E-10|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackProgress.kt#L69-L99|Base|对照恢复判据|媒体和目标确认影响进度可写性，错误或未匹配不能作为新位置|
|E-11|源码|services/api/internal/transport/sync_handler.go#L63-L86|Base|核对真实错误码与载荷|冲突为 HTTP 409、VERSION_CONFLICT、latest，错误请求另行处理|
|E-12|源码|services/api/internal/repository/pg_sync_store.go#L74-L122|Base|对照 PostgreSQL 写入|行存在且版本不匹配返回当前行，不存在且期望非零可能返回零值，成功递增版本|
|E-13|源码|services/api/internal/transport/sync_admin_test.go#L17-L60|Base|重跑原 CAS 用例|首次提交与过期写响应包含不同版本语义，未检查 Android 下一次提交|
|E-14|外部|https://datatracker.ietf.org/doc/html/rfc9110#section-15.5.10|2026-12-27|核对 HTTP 409|请求与当前资源冲突，用户代理可基于返回信息解决冲突，本次写入不成功|
|E-15|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/library/LibraryHubScreen.kt#L197-L253|Base|冷进双域下载页|观察统一下载流，没有触发音乐引擎整理|
|E-16|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineManager.kt#L68-L136|Base|检查首轮整理与入队|只把解析中和下载中恢复为暂停，取片段长度，同时删除未引用的片段，排队不在恢复条件内|
|E-17|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosAppFacade.kt#L313-L327|Base|查共享调用者|iOS 使用原 ensureReconciled，改变默认整理行为会跨端|
|E-18|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/AnimeOfflineManager.kt#L117-L183|Base|检查添加与去重|请求暂存于进程内，Room 初始载荷无地址，既有活动项会挡住再次添加|
|E-19|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/AnimeOfflineManager.kt#L221-L272|Base|检查继续与重试|两条路都需要可用地址或内存请求。缺两者时操作无效|
|E-20|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/AnimeOfflineManager.kt#L336-L494|Base|核对超时、失败与执行权切换|超时暂停后工作协程、嗅探失败与异常均会移除 pendingRequests；成功解析后才写入地址并交 Media3|
|E-21|源码|apps/android/core-common/src/commonMain/kotlin/io/github/red060324/kirastream/core/domain/policy/DownloadStatePolicy.kt#L8-L58|Base|核对合法迁移和去重|排队、解析中和暂停允许迁入失败。失败或暂停可由详情重新添加|
|E-22|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/library/LibraryHubScreen.kt#L496-L638|Base|核对用户可走路径与按钮|已有番剧详情、暂停、继续、重试、删除入口；FAILED 行始终展示重试按钮并调用 offlineManager.retry|
|E-23|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L794-L829|Base|回放缓冲与定位分支|房间中在抑制窗外直接将 isPlaying 映射为播放或暂停。seek 另有同类门控|
|E-24|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L45-L120|Base|核对控制来源|画中画操作调用 togglePlayback，用 wantsPlay 判断图标|
|E-25|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L282-L292|Base|核对页面暂停|播放按钮也调用 togglePlayback|
|E-26|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/WatchPartySyncController.kt#L27-L74|Base|核对已有防回声|有远端等待、就绪稳定期和后台暂停抑制，不区分普通缓冲和本人控制|
|E-27|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L584-L669|Base|入房、远端指令、校准|远端也能调用播放暂停，偏差校准使用播放基准与真实运行状态|
|E-28|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/WatchPartyClient.kt#L344-L355|Base|查发送端|序列化动作和位置后尝试投递，不区分缓冲和用户指令，断开时不保证到达|
|E-29|外部|https://developer.android.com/media/media3/exoplayer/listening-to-player-events|2026-12-27|核对 Media3 的 isPlaying 定义|不在 READY 或受到抑制时也可为假。是否有播放意愿是单独的信号|
|E-30|实验|evidence/replay.md|JDK 17、Robolectric 34、独立 API 35 模拟器、Go 本地 handler|控制返回顺序、两轮冲突、四行旧记录、两组真播放器回调|四条风险均在本地边界重放，保留正常搜索、主动暂停和已有两类整理行为作为对照|
|E-31|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L339-L375|Base|核对生产装配|同一应用懒加载音乐下载和 Room 下载仓库，屏幕重入不等于重启|
|E-32|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/offline/KiraLocalDatabase.kt#L245-L272|Base|核对更新语义|Room 只有全行写入、按 ID 删除等接口，读改写不能天然防止删除后回填|
|E-33|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/repository/SyncRepository.kt#L3-L22|Base|检查兼容面|旧入口返回可空进度，默认 profile 为 default|
|E-34|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/remote/SyncApi.kt#L14-L22|Base|核对 DTO 缺省|身份和位置都有缺省值，缺字段仍可反序列化，不能凭解码成功相信冲突快照|
|E-35|源码|services/api/internal/repository/sync_store.go#L35-L42|Base|检查用户标识归一化|去首尾空白，空值映射到 default|
|E-36|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/WatchPartySyncControllerTest.kt#L12-L117|Base|核对旧防回声与偏差测试|覆盖远端定位、超时、大偏差校准、缓冲/暂停跳过和 reset，未建立普通缓冲到动作发送之间的断言|
|E-37|源码|apps/android/core-anime/src/commonTest/kotlin/io/github/red060324/kirastream/CatalogRepositoryTest.kt#L269-L304|Base|查保存成功对照|验证 Ktor 带用户标识的正常提交，未复放连续的 409|
|E-38|源码|apps/android/core-music/src/commonTest/kotlin/io/github/red060324/kirastream/music/MusicCorePoliciesAndCatalogTest.kt#L430-L457|Base|查音乐旧测试|直接调用整理断言暂停与域隔离，未从 Android 下载页进入|
|E-39|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailEpisodesTab.kt#L359-L389|Base|查已有添加入口与点击限制|按下载状态计算 alreadyTracked 并在点击批量选择时阻止重复勾选同集|
|E-40|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/search/SearchScreen.kt#L249-L317|Base|核对展示优先级|加载、错误、不同模式的结果及无结果存在单独状态优先级|
|E-41|源码|services/api/internal/domain/sync.go#L11-L19|Base|核对服务端 WatchProgress|档案、剧集、位置、总长、版本有固定字段名，冲突中的身份和位置不必猜测|
|E-42|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineManager.kt#L243-L268|Base|核对音乐路径归属|本地载荷含歌曲键、质量与 tracks 下的散列文件名，不能按显示标题找文件|
|E-43|源码|apps/android/core-music/src/jvmCommonMain/kotlin/io/github/red060324/kirastream/music/offline/MusicOfflineFilePort.jvm.kt#L9-L36|Base|核对文件探测|既有实现拒绝路径分隔符和目录逃逸，片段不存在返回零，探测本身不写文件|
|E-44|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L371-L424|Base|查下载接线与生命周期|应用级 Room 适配器交给番剧和音乐引擎，番剧另有 Media3 索引与回调|
|E-45|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/model/AnimeOfflinePayload.kt#L11-L24|Base|核对旧行字段|只有规则名、地址等元数据，不能仅靠规则名等同于一份存活的解析请求|
|E-46|源码|services/api/internal/repository/sync_store.go#L60-L92|Base|对照内存仓库 CAS 写入|仅校验版本相等即覆写 positionMs 并递增版本，不阻止较小位置覆盖较大位置|
|E-47|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/diagnostics/PageTimings.kt#L38-L49|Base|核对离开监听触点|InterruptOnExit 在 ON_PAUSE、ON_STOP 与 onDispose 均调用 leave，不限于页面出栈|
|E-48|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/repository/CatalogRepositoryImpl.kt#L236-L240|Base|核对关键词生产取消语义|runNormalized 显式重抛 CancellationException，支持协作取消|
|E-49|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/repository/AiRepositoryImpl.kt#L33-L37|Base|核对 AI 生产取消语义|recommend 显式重抛 CancellationException，支持协作取消|
|E-50|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L424-L462|Base|查程序化起播出口|loadStreamWithMode 与 loadPureOffline 均调用 exoPlayer.stop() 及 exoPlayer.playWhenReady = true|
|E-51|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L980-L1030|Base|对照后台与返回退页暂停|ON_PAUSE/ON_STOP 先调 onLocalPauseForBackground 再 pause；handleExitBack 在 onDispose 关闭房间前直接 pause 且无抑制|
|E-52|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1405-L1425|Base|查建房初态信号|createRoom 使用 exoPlayer.isPlaying 而非播放意愿，缓冲期建房会误报暂停|
|E-53|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L260-L270|Base|查版本号持有与并发写入|syncVersion 为页面可变状态，同时由初始 getProgress 与 10 秒定时 saveProgress 两个协程写入，无单调保护|
|E-54|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosAppFacade.kt#L133-L135|Base|查跨端同步调用方|iOS IosNetworkContainer 同样构造持有 SyncRepositoryImpl，需保持 SyncRepository 接口兼容|
|E-55|源码|apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/container/DesktopAppContainer.kt#L197-L204|Base|查桌面端音乐离线调用方|DesktopAppContainer 直接构造 MusicOfflineManager，修改默认整理语义将影响桌面与 iOS|
|E-56|源码|apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/ui/OfflineAndSettingsTabs.kt#L55-L58|Base|查桌面端离线冷读|Desktop 离线页同样直接观察 offlineDownloadStore.observeAll(MusicDomainId)|
|E-57|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerScreen.kt#L121-L126|Base|查 Android 音乐播放页冷读|MusicPlayerScreen 直接观察 offlineDownloadStore.observeAll(MusicDomainId)，不经收藏页也会冷读|
|E-58|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerScreen.kt#L606-L622|Base|查播放页下载按钮态|对 QUEUED/RESOLVING/DOWNLOADING 均渲染转圈，冷启未整理时会在全屏页死转圈|
|E-59|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L499-L517|Base|查应用冷启入口边界|onCreate 仅初始化基础存储与图缓存预热，未触发离线整理以守住 jsSandboxPort 与 animeDownloadManager 懒加载|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|搜番成功、失败写入不校验所属提交，切换模式或同词重提可令旧请求改变当前内容，仅中断计时不能保护内容；同时加载中切模式或空串/`tag:` 提交未复位 `isLoading`，且 `InterruptOnExit` 在 `ON_PAUSE`/`ON_STOP` 触发 `leaveSearch()`，计时中断与请求取消必须解耦|E-1 E-2 E-3 E-4 E-30 E-40 E-47 E-48 E-49|同词、跨模式加载中切回、加载中空串/`tag:` 提交、先失败后成功、旧非协作请求迟到与后台切回|是|
|R-2|已验证|Android 现有 409 处理丢掉快照，保持旧版本。服务端能返回同集更新行，但在记录缺失且 `expectedVersion != 0` 时返回零值 `Latest`，不能将每个 409 当作有效新版本；同时 `syncVersion` 受并发 `getProgress` 与定时写影响且 iOS 共用 `SyncRepositoryImpl`|E-5 E-6 E-7 E-9 E-11 E-12 E-13 E-14 E-30 E-33 E-34 E-35 E-37 E-41 E-53 E-54|核对 200、缺字段、另一档案、服务端无行零值 409、慢 getProgress 竞态、连续冲突和真实异常|是|
|R-3|已验证|云端冲突和本地进度可写是两个条件。服务端版本一致时允许较小位置覆盖较大位置，因此在本地落后于远端时若盲目刷新 `syncVersion`，即便当次不重送，下一轮 10 秒定时上报仍会覆盖更远的远端进度；同时冲突响应不能作为本地实际播放定位证据（用户主动回看意图尚无现场证据，见 R-7）|E-8 E-9 E-10 E-11 E-12 E-30 E-46|对比当次与次轮定时上报、本地自然推进超远端、切集、纯离线、进房跳过初始读取与尚未到目标帧|是|
|R-4|已验证|Android 在下载页与音乐播放页冷读均不会触发整理，`KiraStreamApp.onCreate` 亦未触发整理；排队遗留即使调用现有 `ensureReconciled()` 也会漏掉；公共整理入口含孤儿 `.part` 删除且由 iOS 与 Desktop 共同消费，改动须兼顾多端契约与 `jsSandboxPort` 懒加载|E-15 E-16 E-17 E-30 E-31 E-38 E-42 E-43 E-44 E-55 E-56 E-57 E-58 E-59|只读下载页与音乐播放页、重复进入、并发活动任务、孤儿与有效 `.part` 片段、懒加载断言和他域对照|是|
|R-5|已验证|番剧无 `requestUri` 且 `pendingRequests` 缺失的记录既可来自进程重启，也可来自同进程嗅探失败/异常或限时暂停；此类记录既阻塞详情重加，在 `FAILED`/`PAUSED` 态下点击列表重试/继续也为静默空操作。已交接 Media3（`requestUri` 非空）的记录由懒加载 `animeDownloadManager` 管理且无 `onInitialized` 对账，不可与空地址记录等同处理|E-18 E-19 E-20 E-21 E-22 E-30 E-32 E-39 E-44 E-45 E-59|分别复放跨重启空地址、同进程嗅探失败/暂停、详情重加、列表操作按钮、删除交错与 Media3 懒加载隔离|是|
|R-6|已验证|在默认允许广播时，定位缓冲会与主动暂停进入相同的 `onIsPlayingChanged` 分支；此外 `handleExitBack` 在关房前无抑制调用 `pause()`、`loadStreamWithMode`/`loadPureOffline` 程序化改 `playWhenReady`、`STATE_ENDED` 重播时 `playWhenReady` 本就为真，且本地/远端 seek 与建房以 `exoPlayer.isPlaying` 写入状态会在缓冲期污染 `refIsPlaying`|E-23 E-24 E-25 E-26 E-27 E-28 E-29 E-30 E-36 E-50 E-51 E-52|对照明确操控、普通/跳转缓冲、`STATE_ENDED` 重播、切流起播、退页返回、后台暂停、远端下发与 20 秒偏差校准|是|
|R-7|未知|真实生产发生率、另一设备最终接收情况、全量旧文件损坏类型、用户主动回看意图，以及已交接 Media3 的番剧行在进程重启后未唤醒懒加载 `animeDownloadManager` 期间的真实线上漂移频率均无现场证据|E-12 E-28 E-30 E-44 E-59|不推定特定用户偏好，不宣称全量修复或成功送达；方案明确已交接 Media3 行与空地址行的处理边界|否|

## 选择与限制

先复核最小本地修正。取消旧搜索请求能节约工作量，但不能单独证明不回写，且须在切模式/无效提交时同步复位加载态并与 `ON_PAUSE` 计时中断解耦。409 后仅刷新版本即放行次轮定时上报仍可能冲掉另一端的新进度，需结合远端基准、单调版本号与无行零值核验。离线恢复须避免破坏已完成内容、合法 `.part`、用户暂停、iOS/Desktop 共享契约以及 `jsSandboxPort`/`animeDownloadManager` 懒加载，并消除空地址番剧行的死操作按钮。一起看单靠改 `onPlayWhenReadyChanged` 或拉长抑制窗无法排除退页暂停、程序化起播、`STATE_ENDED` 重播和 seek 污染 `refIsPlaying`，需围绕明确播放意愿、退出/程序化状态门控与一致的参考态信号收口。这里没有扩大到搜歌体验、云端存储策略、下载架构更换、多人协议扩展和其他平台产品变更的依据。
