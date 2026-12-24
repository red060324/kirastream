# 从点歌到出声，哪些等待和旧进度可以消除

Kind: bug
Risk: high
Branch: docs/m2-playback-reliability
Base: 39a4d8886358c7b1cfcc7e191839d6036ceadad6

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「你的缓存是不是没做歌曲级别的？」「我新切一首歌怎么进度直接继承了上一首歌的」「我是切歌的时候，还有在手机级别的下滑的任务栏级别的控制播放下一首的」|切歌反馈及复现场景补充|
|U-2|目标|「网易云」|进度条样式二选一，细轨、缓冲层和圆点|
|U-3|目标|「现在点击播放歌的时候加载的很慢是为什么？还有解析失败，还有解析超时的问题」|点播追问|
|U-4|目标|「我们现在解析歌曲是等完整拉下来在播放还是怎么弄的？合理的应该怎么做？」|流式播放追问|
|U-5|限制|「这几个问题你应该先调研开源/大厂怎么实现解决的呀？？」「先调研再出方案给我看」|本轮仅提案|
|U-6|限制|「不做暗箱跨源替换」|M2 原始要求|
|U-7|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 1 项，完整缓存免解析与部分缓存按需续读，仅确认纳入|
|U-8|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 2 项，播放直链缓存和过期同源刷新，仅确认纳入|
|U-9|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 3 项，下一首预解析与预加载，仅确认纳入|
|U-10|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 4 项，播放队列和断点持久化，仅确认纳入|
|U-11|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 5 项，五平台音源测活提速，仅确认纳入|
|U-12|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 6 项，网易云歌单完整拉取，仅确认纳入|
|U-13|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 7 项，动态发现歌单，仅确认纳入|
|U-14|确认|「前面提到的这些优化都要做啊，为什么又拆出去？一起纳入 Spec。」|本轮整体指向上轮优化表第 8 项，客户端更新日志治理，仅确认纳入|
|F-1|现状|重试及切脚本有同曲续播路径，完整下载可走本地，在线渐进读取|E-2 E-4 E-14|

## 用户现场与影响

Android 两种入口均有反馈。安装包、设备、脚本版本、网络和出声记录未知。现有能力索引未覆盖音乐，按主干复查。前次 54e7c99 处理 JNI Unit 与 R8，无法据此认定此处超时已修或由其引入。早期对话有省略，本轮明确将前次列出的八项全部纳入，同一草稿分别验收。

## 当前实现和替代解释

若 B 的实际首个位置为零而系统仍显示 A，问题在媒体会话交接。若 B 自身首个位置非零，继续对照传入起点、拖动松手和服务挂起操作。若解析很快且读取首字节慢，解析提速无法解决冷播。用相同文件、网络和脚本对照冷播、热播、离线及解析不可用，分开记录解析返回、首次读取、首帧输出。无设备，未测出声时间。旧桌面测试仅验证沙箱与目录，不覆盖通知栏。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L108-L198|Base|核对 MusicPlaybackController 调用及分支|点歌与下一首传零，检查队列索引|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L501-L678|Base|核对 MusicPlaybackController 调用及分支|先改曲目，离线检查后在线解析，成功才提交媒体，失败无清旧流，轮询忽略零|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L78-L223|Base|核对 KiraMusicService 调用及分支|监听未携带请求身份，通知栏转控制器，媒体设置起点再 prepare|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/KiraMusicService.kt#L279-L407|Base|核对 KiraMusicService 调用及分支|渐进式读取，可用时走缓存，服务待办延后执行，非主线程读数返回零|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/KiraStreamApp.kt#L177-L326|Base|核对 KiraStreamApp 调用及分支|IO 作用域传给控制器|
|E-6|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L336-L404|Base|核对 QuickJsSandboxAdapter 调用及分支|同实例互斥排队和执行各自计时，取消时清请求|
|E-7|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L1772-L1773|Base|核对 QuickJsSandboxAdapter 调用及分支|默认初始化10秒，解析15秒|
|E-8|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/domain/MusicModels.kt#L82-L85|Base|核对 MusicModels 调用及分支|平台歌曲音质键缺脚本版本|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlayerScreen.kt#L506-L535|Base|核对 MusicPlayerScreen 调用及分支|拖动态未绑定播放请求|
|E-10|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/WyCatalogPlatform.kt#L45-L96|Base|核对 WyCatalogPlatform 调用及分支|发现请求热榜列表，详情 n=100 只读 tracks|
|E-11|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/LxScriptProvider.kt#L373-L422|Base|核对 LxScriptProvider 调用及分支|逐平台取样再测活|
|E-12|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L248-L272|Base|核对 QuickJsSandboxAdapter 调用及分支|逐样本解析|
|E-13|源码|.agents/scripts/delivery.py#L110-L166|Base|核对 delivery 调用及分支|合并前序 skip 说明，缺显式说明取提交标题|
|E-14|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L282-L400|Base|核对 MusicPlaybackController 调用及分支|重试、换质和切脚本有保留位置路径|
|E-15|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L431-L515|Base|核对 QuickJsSandboxAdapter 调用及分支|已有实例按脚本及内容复用，初始化单独限时|
|E-16|实验|evidence/baseline.txt|macOS 39a4d88|执行两组旧测试并查 adb|桌面通过，未连接手机|
|E-17|外部|https://github.com/z-huang/InnerTune/blob/bfba5ecb16795cfc93ecce73d94ca583bcec917c/app/src/main/java/com/zionhuang/music/playback/MusicService.kt#L623-L652|bfba5ec|查 ResolvingDataSource|先按偏移查下载和播放缓存，命中返回，未命中才走后续地址路径|
|E-18|外部|https://developer.android.com/media/media3/exoplayer/hello-world#threading|2026-12-24|核对 Google ExoPlayer 线程要求|单一应用线程，按 applicationLooper 访问|
|E-19|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L983-L995|Base|核对 QuickJsSandboxAdapter|回传 URL、请求档位和头|
|E-20|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L1150-L1164|Base|核对 QuickJsSandboxAdapter|对象只抽取 url 和 headers，无法直接信任有效期和音质|
|E-21|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/domain/MusicModels.kt#L102-L132|Base|核对 MusicModels|曲目含 extra，直链有效期可空|
|E-22|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/domain/PlaybackPolicies.kt#L5-L25|Base|核对 PlaybackPolicies|随机每次抽取，单曲手动与自然下一首不同|
|E-23|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/port/MusicPorts.kt#L214-L234|Base|核对 MusicPorts|偏好存档位、模式|
|E-24|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSourceConfigScreen.kt#L508-L531|Base|核对 MusicSourceConfigScreen|整次测活完成才提交结果|
|E-25|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicHubScreen.kt#L69-L97|Base|核对 MusicHubScreen|按页签平台和 nonce 拉取，列表共用，失败直接映射异常|
|E-26|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicPlaylistScreens.kt#L397-L420|Base|核对 MusicPlaylistScreens|刷新详情直接交给存储|
|E-27|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicRoomEntities.kt#L379-L410|Base|核对 MusicRoomEntities|只保护异常空结果，非空按键去重替换|
|E-28|源码|.agents/scripts/delivery.py#L137-L175|Base|核对 delivery|预览重算聚合摘要，签名前可回退到提交标题|
|E-29|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicPlaybackController.kt#L58-L118|Base|核对 MusicPlaybackController|控制器持有内存状态，点播从零开始|
|E-30|实验|evidence/expanded.txt|macOS 39a4d88|跑历史交付测试及隔离聚合反例|49 项通过，纯后端英文说明仍进入结果|
|E-31|外部|https://developer.android.com/media/media3/session/background-playback#resumption|2026-12-24|核对 Google 播放恢复入口|服务恢复需单独适配，冷启动不等于系统主动播放|
|E-32|外部|https://www.rfc-editor.org/rfc/rfc8246.html#section-2|RFC 8246|查 immutable 边界|稳定声明限新鲜期，不能无限期复用|
|E-33|源码|.agents/scripts/release.py#L126-L188|Base|核对手工与自动发布分支|自动调用预览或核验既有摘要，手工另行汇总历史 PR 说明|
|E-34|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/LxScriptProvider.kt#L387-L402|Base|观察超时异常分支|取样自身超时也可能按取消向外抛，导致整批中止|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|两入口传零，但旧媒体在解析窗口未隔离，IO 轮询无法获得真实进度，拖动态可跨曲|E-1 E-2 E-3 E-4 E-5 E-9 E-14 E-18|阻塞 B 并注入 A 迟到事件，分别观察系统和应用|是|
|R-2|已验证|在线渐进播放无整曲等待条件，但即使有缓存也先等脚本，键不足以区别同曲异版|E-2 E-4 E-8 E-17|禁用解析，分别读完整与有洞缓存，核实网络次数和字节归属|是|
|R-3|已验证|初始化、排队、执行存在独立等待，正常复用不必每次初始化。各段上限之和不等于实测等待|E-6 E-7 E-15 E-16|分别阻塞锁和返回回调|是|
|R-4|未知|用户当次是否为上游超时、CDN 慢或 UI 陈旧，未知各自占比|E-16|同机分段计时，不能预承诺秒数|否|
|R-5|已验证|测活两段顺序执行，网易云已有动态请求，详情未补齐缺项，发布说明聚合独立于播放|E-10 E-11 E-12 E-13|需分别复查界面、上游授权返回和发布历史，不能断言固定截十首|否|
|R-6|已验证|当前脚本输出不能证明媒体版本、真实音质或有效窗口，不能按歌曲键无条件复用|E-19 E-20 E-21 E-32|等长异版、短链失效和静默降质作反例|是|
|R-7|已验证|随机重复抽取可不一致，控制器与偏好分开，不能从偏好还原队列|E-22 E-23 E-29 E-31|杀进程、重复曲目与延迟写入|是|
|R-8|已验证|测活整批回显，发现已有动态入口，非空残缺歌单可覆盖旧快照|E-10 E-11 E-12 E-24 E-25 E-26 E-27 E-34|延迟单平台、切平台逆序、详情仅十条的非空样本|是|
|R-9|已验证|聚合接受纯服务说明，过滤若只在发布展示端会造成签名内容不一致|E-13 E-28 E-30 E-33|同输入对照签名前后和篡改样本|是|

## 选择与限制

单改 UI 不能纠正系统会话。强制整首下载会增加冷播等待。比较缓存优先与短链复用时，前者可省完整命中的解析，后者仍依赖链接时效。InnerTune 的分片判断可参考，不能照搬其媒体身份、URL 条件或假定其他商业客户端内部实现。离线与在线保持分离。性能判断限于可消除的调用，暂无真机收益结论。

## 扩展调查结论的边界

39a4d88 包含 d3d93d1 的目录与测活改动。只凭客户端请求参数不能得出网易云上游固定截断或一定提供完整 ID 的结论。对照返回总数、可见 ID、各批详情和写入数，分别测无权限与暂时失败。对动态发现使用同平台两版数据和跨平台迟到对照。测活拆开样本选择、脚本等待与结果发布，串行沙箱和并行取样可以并存。预载若再次随机抽取将浪费流量，恢复若直接保存完整 extra 可能泄漏临时凭据。客户端文案应比较签名前筛选和发布时裁剪，后者破坏签名可审计性。没有真实第三方样本覆盖率或公网速度实测，待测量不影响定义有条件命中与拒绝错误复用两条必测路径。无真实发版操作。
