# 实施验收记录

Digest: dd8b726574f7911d544d80b1da389d876b7d49e414dbb2e096267b58f59d5338

验证代码 `8206814`。70 项 JVM 通过。模拟器采用隔离包名和本机 HTTP 服务。设备截图、录屏及原始测试请求仅存本机，未访问用户媒体、上传原始日志或部署生产。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|Android JVM|分批写入 200|模拟 200 暂停后半，先收到 8192 字节，最终完整 95737 字节，只请求一次|ShortRangeTest.streamsFirstBatchBeforeSecondArrivesAndFollowsActualEnds|PASS|
|V-2|Android JVM|非零起点返回整文件|非零 200 和 416 拒绝，后续误回 200 时两响应都关闭，无从头补偿|ParallelRangeDataSourceTest.rejectsWrongOffsetAndIgnoredRange、ShortRangeTest.rejectsAndClosesFaultyContinuationOrPrefetch|PASS|
|V-3|Android JVM|两次跳转逆序返回|阻塞旧前台读与预取，重开后仅交付新位置字节，释放旧响应，迟到读失败|ShortRangeTest.lateForegroundReadCannotCompleteAfterReopen、ParallelRangeDataSourceTest.repeatedSeeksCancelStalePrefetch|PASS|
|V-4|JVM 与 API 36 模拟器|小段响应与完整响应同一文件，阻塞首个 206 的后半段|模拟 206 先到 8192 字节后暂停，返回首批后再放行。0、16384、32768、49152、65536、81920 共六段，95737 字节逐一匹配。播放器用同一上限连续取得样片并出帧。|ShortRangeTest.streamsFirstBatchBeforeSecondArrivesAndFollowsActualEnds、A-media.log|PASS|
|V-5|Android JVM|起点 70001，长度 9000，块 4096，分段上限 1500|70001 起读 9000 字节，4096 块，1500 每段。7 次请求均在所需块内，结果等于 70001 至 79000|ShortRangeTest.prefetchFillsShortPartsWithinEachBoundedChunk|PASS|
|V-6|Android JVM|错起点、越界、总长变化、同总长强 ETag 冲突、声明 16384 实到 8192、无进展、416|前台与预取共 22 组注入。错起点、越界、总长变化、强 ETag 冲突、16384 实到 8192、空区间、零字节无进展、长度冲突、未知长度超发、416、200 均失败并验证关闭与已交付前缀，不拼接缺口|ShortRangeTest.rejectsAndClosesFaultyContinuationOrPrefetch|PASS|
|V-7|JVM 与 API 36 模拟器|正 bgmId，在 READY 前及起点帧后分别等待超过 10 秒，切后台并退出|模拟未就绪、只有起点帧，两者 15 秒及退出均无可写位置。模拟器阻塞 12 秒切后台、换到时长 300 秒的文件后结束，历史仍为第 1 集 420000 ms，没有同步和连播。|PlaybackProgressTest.noWritesBeforeReadyOrAfterOnlyTheOpeningFrame、A-stalled.json、A-failed.json、A-ended.xml|PASS|
|V-8|JVM 与 API 36 模拟器|延迟目标帧，确认后继续到 435 秒|状态测试只在定位及目标首帧就绪后确认一次。模拟器重试后出现绿色目标画面及 07:01，后台保存到 435985 ms，回环同步收到 427979 ms。正常打开对照保存 433289 ms。|PlaybackProgressTest.waitsForThisSeekAndFrameThenResumesNormalProgress、A-retry.png、A-final-media.log|PASS|
|V-9|Android JVM|同集手动改位及切集各测一次，让旧定位完成晚于新操作|就绪前及已定位后手动改到 80 秒或切集，迟到回调不能解锁新位置。切集未解析成功也撤销旧目标|PlaybackProgressTest.manualSeekSupersedesPendingResumeEvenBeforeReady、newEpisodeRejectsOldCallbacksAndStopsResuming、changingEpisodeWhileResolvingAlsoDiscardsOldTarget|PASS|
|V-10|JVM 与 API 36 模拟器|初次读取收到错误区间|组合版首读回传偏移加一，提示当前线路视频读取失败。恢复正常响应后点重试，操作 5 出帧。|PlaybackProgressTest.openingAndIndexFailuresDoNotImplyManualSeek 和 PlayerScreen.onPlayerError、bd-offset.xml、bd-offset2.txt|PASS|
|V-11|API 36 模拟器|固定元数据、可用图和自有视频，再独立让每层失败|回环目录 503 时列表显示重新加载，恢复后能见卡片。空图和无效资源均保留正常详情入口。独立破坏媒体区间后只在播放时报错。组合版正常对照从日期点击进入，选择本机规则后播放自有样片。|C-edge.log、C-edge-home.png、bd-offset.xml、journey.log、journey-player.png|PASS|
|V-12|JVM 与 API 36 模拟器|两条路径分别复测，旧画面迟到，新尝试先出起点画面再到目标|模拟显式失败后重开和直接重新打开。两者均拒绝旧帧及重试的起点帧，保留 420 秒请求，新尝试确认后可保存 435 秒。实际重试与内部回退均经 loadStreamWithMode。实测短文件失败后原地重试保留原目标，第 1 集恢复。|PlaybackProgressTest.reopeningAfterFailureOrInternalFallbackKeepsUnconfirmedTarget、A-retry.json|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|按当前提交核对批准摘要、基线差异和独立复核|PASS|
|合入任务|全部合入前任务已逐项核对|PASS|
|需求追踪|按原始输入与范围表复查每个场景和对应结果，未扩大范围|PASS|
|合规与资源|合规扫描及生命周期检查，未新增公开契约|PASS|
|验证执行|make test-quick 和 make pre-merge 通过，Android JVM、Debug 与 Release 构建通过|PASS|

## 复测与边界

固定 95737 字节，令服务每次最多返回 16384 字节并检查 Content-Range。基线在打开阶段重复首段，修订后逐段接续。另以 550 秒样片在 420 秒处改变颜色，对照错误短文件、延迟响应和正常响应。写入目标为隔离的本地库和同步替身。仅起点已出帧的长时间等待和迟到回调使用可控时钟复核。

这些样本可以解释部分打不开或续播报错。现场缺少同次列表响应、封面加载及媒体区间记录，无法确认原设备所有新番不显示的原因。本次没有变更目录、封面缓存、站点或转码策略。回退时分别核对读流和进度，保留拒绝错误区间与过期写入的验证。
