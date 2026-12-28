# Android 番剧播放 · 同集换线保留位置和暂停状态

Kind: feature
Risk: high
Branch: feat/android-player-interactions
Base: 3f13389fcdee39fa5a38171311af577f0708bac2

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你看一下我们最新的master，关于播放页面的一些功能我感觉可以再完善一下，你调研一下开源/大厂成熟的实践的功能看看怎么优化|本会话首次播放页调研请求|
|U-2|确认|可以，批准换线修复，剩下六项也一起推进一下|紧接上轮七项表格和“确认上表其余六项进入后续提案”。本条仅对应其中“换线保留进度，尽量延续当前观看位置和暂停状态”的提案范围，具体交互与实施待确认|
|F-1|现状|启动待恢复目标、确认后的可保存位置和播放意图相互独立，离线和在线各有装载入口，房间另有主时钟|下方证据表所列 已有目标帧保护和加载、房间、离线路径|

## 哪一步还不方便

同集换线路后，已经确认的进度是否仍能沿用，暂停与缓冲能否区分。若已确认历史能在同一页面再次开流时作为恢复目标，或装载时会恢复用户暂停意图，这两项就无需追加。

本次核对 Android 番剧独播与一起看。主干前进到 829a3b3 时仅 Windows 发布工具变化，播放器与上列基线一致。用户没有提供设备现场。下表将代码行为、公开产品说明与实际播放区分开，只引用可核实的路径。开发分支的换线修复自有范围，新交互要等本提案获批。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L248-L258|Base|查启动条件|初次打开且没有房间码才沿用载荷的历史起点。|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackProgress.kt#L28-L86|Base|沿 open、requestResume、confirm 路径|完成确认后清除原始恢复目标，保存依赖当前媒体标签。|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L410-L451|Base|检查两类装载|在线与离线准备后均设置 playWhenReady 为真。|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L665-L724|Base|检查失败及结束|等待目标画面，未完成恢复在结束时优先报错。|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L578-L659|Base|核实房间输入|收到房间初态、命令和漂移校正均可能定位。|
|E-6|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlaybackProgressTest.kt#L44-L156|Base|检查原有保护|已有手动抢占、防止旧帧污染、重试保留未完成目标和提前结束保护。|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L965-L994|Base|检查后台和退出|退后台暂停，小窗继续，销毁释放。|
|E-8|外部|https://developer.android.com/media/media3/exoplayer/listening-to-player-events|2026-12-27|比较 playWhenReady 与 isPlaying|前者表示播放意图，后者还依赖就绪及播放抑制。|
|E-9|外部|https://developer.android.com/reference/androidx/media3/common/Player|2026-12-27|检查定位能力|空时间线不保证能定位，须核对当前媒体能力。|
|E-10|实验|evidence/resume.txt|macOS arm64 JDK 17 Base|重新执行本分支基线的 Kotlin 隔离对照|目标 420000，未确认重开仍请求 420000，确认后可存 430000，再打开不请求恢复。|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L454-L520|Base|追踪离线查询与嗅探等待|查询开始就使旧媒体失效，完成后仍可能准备播放。|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L717-L724|Base|追踪错误卡前状态|错误处理先使本次媒体失效。|
|E-13|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L870-L875|Base|对照取位条件|解析中、已换选、媒体失效或有错误时取不到可保存位置。|
|E-14|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L795-L813|Base|检查定位时的事件过滤|事件不属于当前媒体时不进入进度处理。|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|已确认位置与待恢复目标分离，重开同集不会自动携带已确认的当前位置。两条装载路径都可能丢失暂停意图。|E-1 E-2 E-3 E-6 E-8 E-10|用暂停与缓冲分别开流，记录新媒体第一次定位、playWhenReady 与真正出画。|是|
|R-2|已验证|现有手动操作和待恢复目标有帧保护。错误发生后不能保证取到可保存的位置。房间与后台是独立输入，先暂停、后完成异步装载时，显式起播可能覆盖暂停，未建立跨等待的优先级。|E-2 E-3 E-4 E-5 E-6 E-7 E-9 E-11 E-12 E-13 E-14|在延迟装载前后分别触发非小窗暂停和远端暂停，比较就绪意图、定位、出画及写入，另查正常与错误入口。|是|
|R-3|未知|不同线路的真实剪辑等价性和用户可接受的偏差|无|以带时间及集号的受控素材做横竖屏和异常中断对照。具体取舍交由草案确认，不承诺真实片源或设备上的效果。|否|

## 哪些做法值得保留

用最近一次周期保存会落后于当前进度，也不能代表暂停意图。只有正常播放且媒体仍可信时，才有机会取得换线当下的时钟。错误卡路径需要独立核实已有的待恢复目标；没有有效位置时不能推测。没有跨版本映射证据，不能假定跳到同一毫秒就一定是相同场景。身份依据依赖已单独批准的换线修复；主干未合入该修复时不能直接上线此项。
