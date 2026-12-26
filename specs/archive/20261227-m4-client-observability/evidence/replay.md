# 可复查的事件与边界实验

2026-12-27，macOS arm64，JDK 17.0.21.1，Groovy 4.0.33 仅作进程内调用器。使用工作区现成的 app 与三个 core 的 Debug JVM class 文件，所测源文件相对旧工作树 6af603b 到 Base 无差异。不是为手机计时的发布构建。Kotlin stdlib 2.1.10、kotlinx-serialization JVM 1.8.0、coroutines 1.10.1、Ktor MockEngine 3.1.0。均无外部媒体、登录、真实搜索或网络请求。

## A. 控制相同输入的目录端点

给 CatalogApi.create 注入 HttpClient(MockEngine)。串行执行 getPopular(recent, 空标签, 20, 0)、getCalendar(null,null)、searchAnimes(合成词,20,空标签)，依次用 200 + 空 JSON 对象响应，随后两次搜索用 500 和抛 CancellationException。每次 runBlocking 后取 LoadTimings.lines.value.first()。检验口径是标题和结果归类，毫秒值仅为本轮记录。

|返回类型|最新记录|
|---|---|
|PopularResponseDto|目录 请求完成 86ms|
|CalendarResponseDto|目录 请求完成 5ms|
|SearchResponseDto|目录 请求完成 5ms|
|RemoteHttpException|目录 请求失败|
|CancellationException|目录 已取消|

接着调用 40 次 LoadTimings.add，内容为合成的图片编号。观察长度 40，目录行 0。反证条件是出现可关联到不同页面的操作 ID、结果绘制时间或保留独立的操作汇总，本轮都没有。机器首次执行类加载等开销不可用作网络性能判断。

## B. 现有播放进度判定

对 app 的 PlaybackProgress 使用合成毫秒和两个不同的对象 tag。可在同包测试按下列顺序复查，调用 onRenderedFrame 前先向当前 Operation 发送 onFrameMetadata，表内特别标明的缺失或旧对象除外。

|步骤|输入|实际|
|---|---|---|
|续播开场|构造 (1,60000)，open(1, tag)，metadata(0,100)，frame(tag,110,0)，confirm(0,true)|false，positionForSave 为 null，requestResume 返回 60000|
|仍缺目标元数据|onSeek(0,60000)，frame(tag,120,60000)，confirm(60000,true)|false|
|旧实例|目标 metadata(60000,200)，frame(另一对象,203,60000)，确认|false|
|正确目标|frame(tag,205,60000)，确认，再确认|true，positionForSave 返回 60000，重复确认 false|
|无断点开场|独立 (2,0)，open(2,tag)，metadata(0,300)，frame(tag,310,0)，confirm(0,true)|false，但 positionForSave 为 0|

因此只看首帧会提前结束续播，只看 confirm 的 true 会遗漏普通首开。观测不能消费、触发或放宽进度保存判定。

## C. 搜歌与搜番乱序

用 CoroutineScope(Dispatchers.Unconfined) 和 MusicCatalogService 的五个 MusicCatalogPlatform 实例及一个额外 MusicSearchSource，前五个立即各返回一个不同的合成条目，第六个暂存 continuation。MusicSearchStateHolder.submitSearch 后观察，五个返回时 isInitialSearching=true、sources 为空，恢复第六个时 false、六个来源各一条。采集应能区分数据就绪和实际展示；该实验不授权更改搜索行为。

给 SearchViewModel 注入可手动恢复的 CatalogRepository 和 AiRepository，并将测试 Main 设为 Unconfined。依次 runKeywordQuery(A)、runKeywordQuery(B)，按 B、A 返回成功。观察 (query=B,items=B) 再变 (query=B,items=A)。另一次先关键词再 AI，AI 返回后再结束旧关键词，mode 仍为 AI，items 来自旧关键词。按当前界面文本关联旧结果会污染观测。

## D. 依赖能力

从本机 Gradle 缓存中的 androidx.media3:media3-exoplayer:1.5.1 AAR 解出 classes.jar，使用 javap 检查 AnalyticsListener 和 AnalyticsListener$EventTime，确认 onAudioPositionAdvancing(EventTime,long)、onRenderedFirstFrame(EventTime,Object,long)、onPlaybackStateChanged(EventTime,int)、realtimeMs、windowIndex、mediaPeriodId、eventPlaybackPositionMs 存在。javap -p -c 检查 DefaultAnalyticsCollector，前两者均调用 generateReadingMediaPeriodEventTime。读取期可能与当前 UI 的条目不同，缺少证据时只能记未确认。未在实体设备或外放设备验证实际发声。
