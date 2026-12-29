# 同集换线保留位置和暂停状态 · 本地验证报告

Digest: f898950099a13132b57f97365fcdf6234e06e05bb8e081a0372489c31a125d54

**已完成本地验证并同步最新主干 `5fbfa85`。** 已完成核心实现、受控 JVM 与 Robolectric 单测（全仓 7 个 Android/KMP 测试目标 508/508 通过，含 `RoadResumeTest` / `PlaybackProgressTest` / `PlayerSelectionTest` / `FeatureTimingsTest` / M4.1 回归）、Android 16 模拟器真实 Media3 与双端房间全量回归（117/117 通过，含 M4.1 `M41WatchPartyExoPlayerTest`、`PlayerFeaturesEmulatorTest` 及 101 项换线回归）、Debug 与 Release（R8）构建审计及 `make pre-merge`。本机未接入实体 Android 真机，实测均在受控单测与 Android 16 模拟器完成，详见下方未测范围说明。

[获批行为](spec.md) · [实施选择](plan.md) · [验证计划](test-plan.md) · [独立复核](review.md)

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|JVM 单测、Android 16 模拟器（缺实体真机）|415s 保存、418s 匹配、420s 提交，播放与暂停两轮；模拟器 120s 暂停/播放换线|单测仅取提交态 420s；模拟器暂停换线零次 `playWhenReady=true` 瞬时起播，播放换线延续实时位置并保持播放|RoadResumeTest#v1a_commitTimeSnapshotCarriesLivePositionAndPausedIntentWithZeroTransientPlay · PlayerFeaturesEmulatorTest#roadResumePreservesPausedAndPlayingPositionsWithZeroTransientAutoplay|PASS|
|V-1.b|JVM 单测、Android 16 模拟器|已确认 2s 与 420s 缓冲及 0s 换线|2s 未被 3s 启动阈值丢弃且准确定位；0s 显示起点、零额外定位|RoadResumeTest#v1b_v1d_shortTwoSecondAndZeroSecondTargetsAreValidWithoutRedundantZeroSeek · PlayerFeaturesEmulatorTest#roadResumeShort2sPositionNotDroppedByStartupThresholdAndBackgroundPauseOverridesPlay|PASS|
|V-1.c|Android 16 模拟器离线回归|同集已下载正常文件与损坏文件|正常命中本地缓存且仅保存本地，损坏展示离线错误，目标在线解析/弹幕/云写入为零|PlayerRoadOfflineTest（全套 101 例回归通过）|PASS|
|V-1.d|JVM 单测|0s 目标下分别仅送 READY、旧媒体 0ms 帧、本次 30s 帧，再送本次 0ms 帧|不额外发零秒定位；前三种均未确认或开放写入，仅本次起点帧且就绪后开放保存|RoadResumeTest#v1b_v1d_shortTwoSecondAndZeroSecondTargetsAreValidWithoutRedundantZeroSeek|PASS|
|V-2.a|JVM 单测、Android 16 模拟器|短表、重号手选、换集、当前线路与取消|未决与取消零加载；手选不继承进度；当前线路不触发接续|PlayerSelectionTest · PlayerRoadMatrixTest · PlayerRoadLifecycleTest#explicitDuplicateDoesNotInheritStartupTarget|PASS|
|V-2.b|JVM 单测|未确认手动跳 60s 对比待恢复 420s，及已报错无有效位置|手动 60s 优先于 420s；420s 仅起点帧报错后仍保留；已报错无目标不臆造位置|RoadResumeTest#v2b_v2c_v2d_priorityManualSeekOverPendingResumeAndLostPositionPreservesPauseIntent|PASS|
|V-2.c|JVM 单测、Android 16 模拟器|装载未确认时手动改 60s、等待期间暂停、退后台|新手动定位优先且不抢回；等待期间暂停不被起播覆盖|RoadResumeTest#v2b_v2c_v2d_priorityManualSeekOverPendingResumeAndLostPositionPreservesPauseIntent · PlayerSelectionTest#handSeekingOnNewRoadSupersedesTheUnconfirmedTargetAndOldFrame|PASS|
|V-2.d|JVM 单测|明确暂停后报错无位置再换线、等待期切暂停、已知播放丢失位置|前两轮保持暂停且装载零瞬时起播；第三轮正常起播不伪造续播|RoadResumeTest#v2b_v2c_v2d_priorityManualSeekOverPendingResumeAndLostPositionPreservesPauseIntent|PASS|
|V-3.a|JVM 单测、Android 16 模拟器|新时长 419s、420s、0/TIME_UNSET、不可定位、24s HLS 短片及失败后迟到 READY/帧/ENDED|全部暂停并展示恢复入口，迟到事件被拦截且不连播/不写错进度；重试恢复原目标一次|RoadResumeTest#v3a_unrecoverableDurationsSeekabilityEndAndErrorRejectLateEventsAndAllowRetry · PlayerRoadLifecycleTest#shortHlsEndsBeforeResumeFrameWithoutSavingOrAutoplayEvenWhenStopped|PASS|
|V-3.b|JVM 单测、Android 16 模拟器|A→B→A 乱序延迟旧 B 事件，新 A 先起点帧后目标帧|旧回调无副作用，确认前零写入，目标帧就绪后仅确认一次并正常保存 435s|PlayerSelectionTest#pendingResumeSurvivesFailedSameEpisodeSwitchAndOnlyNewTargetFrameConfirmsRetry · PlayerRoadRaceTest|PASS|
|V-3.c|JVM 单测|零目标与非零目标无额外强停计时，迟到帧到达前不写入|无额外超时截断，未确认前 `positionForSave` 为空，有效帧到达后正常确认|PlaybackProgress#evaluateReadyForResume / confirm（无独立计时器） · RoadResumeTest#v1b_v1d_shortTwoSecondAndZeroSecondTargetsAreValidWithoutRedundantZeroSeek|PASS|
|V-3.d|JVM 单测|第 5 集切至第 6 集确认出画后 420s 暂停，A1→B→A2 滞留同键旧 A1 帧与事件|非启动集作用域独立，旧 A1 无法确认或写入，A2 目标帧就绪后保存 435s|RoadResumeTest#v3d_nonStartupEpisodeSameRoadSameKeyStaleEventsCannotConfirmOrWrite|PASS|
|V-4.a|JVM 单测、Android 16 模拟器|装载阻塞期非小窗 `CREATED` 退后台、恢复前台，及报错页退后台后前台点重试|装载期后台暂停不会被晚到准备或回前台覆盖；报错页前台点重试可恢复原 420s 播放|RoadResumeTest#v4a_v4b_v4c_backgroundPauseAndRoomDeferredCommandsBeyondEightSecondWindow · PlayerFeaturesEmulatorTest#roadResumeShort2sPositionNotDroppedByStartupThresholdAndBackgroundPauseOverridesPlay · PlayerRoadLifecycleTest#failedSameEpisodeThenRetryTargetsOriginalPositionAcrossRealActivityStop|PASS|
|V-4.b|JVM 单测、Android 16 模拟器双端|连接中、已入房、独播接续入房后远端暂停并跳 61s，随后离房|房间优先且无回声，离房后旧独播 420s 目标不复活|RoadResumeTest#v4a_v4b_v4c_backgroundPauseAndRoomDeferredCommandsBeyondEightSecondWindow · PlayerRoadRoomTest|PASS|
|V-4.c|JVM 单测、Android 16 模拟器双端|房间甲远端暂停并跳 61s，阻塞换线解析 9.1s（超 8s 窗口）后放行、换房及后台|留房时在应用刻登记抑制并应用 61s 暂停、零回声，解除抑制后本机手动定位仅发一次；换房/离房丢弃旧指令；后台不擅自起播|RoadResumeTest#v4a_v4b_v4c_backgroundPauseAndRoomDeferredCommandsBeyondEightSecondWindow · PlayerFeaturesEmulatorTest#roadResumeDeferredRoomSyncBeyondEightSecondsAppliesWithoutEchoAndAllowsLaterLocalSeek|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|本稿 Digest 与 review.md Approval-Digest 一致，`make spec-check` 与 `make spec-review-check` 通过|PASS|
|合入任务|T-1、T-2、T-3 全部必做任务已完成并同步最新主干 `5fbfa85` 回归通过|PASS|
|需求追踪|AC-1 对应 S-1 至 S-4，15 条必测在单测与 Android 16 模拟器环境逐条覆盖|PASS|
|合规与资源|`check_kmp_boundaries.sh`、`compliance_scan.sh`、`make pre-merge` 与 Release APK 审查通过，无新增跨端契约、表或 Redis Key|PASS|
|验证执行|基于 `5fbfa85` 合并后 508 项 Android/KMP 单测（含 FeatureTimingsTest 与 M4.1 回归）、117 项 Android 16 模拟器回归、Debug 与 Release 构建全通（未接入实体真机，详见未测范围）|PASS|

## 未测范围与回退

当前仅在 macOS arm64、Robolectric SDK 35 与 Android 16（API 36）arm64 模拟器完成验证，未接入实体 Android 真机，不同片源剪辑差异与真实外网抖动未测。若需回退，停用 `PlayerSelection` 传给 `PlaybackProgress.carryOver` 的独播快照与 `RoadPlaybackCoordinator` 意图继承即可恢复原始装载行为，无数据迁移。
