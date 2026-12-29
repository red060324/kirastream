# 双击快退与快进 · 本地验证报告

Digest: d4e8da73cda1417fdb258b7b9503f15671148166188edb2097393658d1c70e1a

**已完成本地验证并同步最新主干 `5fbfa85`。** 已完成统一指针状态机 `PlayerGestureStateMachine` 与 `PlayerGestureBackdrop`、JVM 策略单测（`PlayerInteractionPoliciesTest`）、Robolectric 键盘与无障碍 UI 测试（`PlayerControlsUiTest`）、全仓 7 个 Android/KMP 测试目标 508/508 通过、Android 16 模拟器全量 117/117 回归（含 `PlayerFeaturesEmulatorTest` 与 M4.1 回归）、Debug 与 Release（R8）构建审计及 `make pre-merge`。本机未接入实体 Android 真机，详见下方未测范围说明。

[获批行为](spec.md) · [实施选择](plan.md) · [验证计划](test-plan.md) · [独立复核](review.md)

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Android 16 模拟器、JVM 单测（缺实体真机）|暂停于 120s 时分别在右侧与左侧 1/3 双击|分别一次定位至 130s 与 120s，保持暂停不起播，控栏未闪动，目标提示与落点一致|PlayerFeaturesEmulatorTest#doubleTapLeftAndRightSeeks10sPreservesPausedIntentAndIgnores0sLeft|PASS|
|V-1.b|JVM 单测|成对双击、紧随单独第三击、超时两击|成对各一次定位；第三击不累计且等待超时后按一次单击处理；超时两击不构成定位|PlayerInteractionPoliciesTest#doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation|PASS|
|V-2.a|JVM 单测、Android 16 模拟器|120s 视频 4s 向左、116s 向右、0s 向左|分别落至 0s（`◀ 00:00`）、120s（`02:00 ▶`）；0s 向左零定位、零提示|PlayerInteractionPoliciesTest#doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation · PlayerFeaturesEmulatorTest#doubleTapLeftAndRightSeeks10sPreservesPausedIntentAndIgnores0sLeft|PASS|
|V-2.b|JVM 单测、Android 16 模拟器|未知时长（0）、不可定位、错误、小窗、锁定、面板与控件区域|返回 null / 不触发定位与提示，原控件按原职责工作|PlayerInteractionPoliciesTest#doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation · PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
|V-2.c|JVM 单测、Android 16 模拟器|右双击夹紧到片尾，结合既有 `STATE_ENDED` 与 `autoPlayNext` 开关|不抢先切集，仅通过原 Media3 `STATE_ENDED` 决定连播；关闭连播停在当前行|PlayerRoadInteractionTest#disabledAutoplayStopsOnTheSelectedRow · PlayerRoadInteractionTest#controlsAndAutomaticNextUseTheNewRoadAndStopAtItsEnd|PASS|
|V-3.a|JVM 单测|两击之间请求代次变更、中断或第二指接入后投递旧超时|待判首击清空，旧超时对新旧媒体均无定位或控栏切换|PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag|PASS|
|V-3.b|JVM 单测|420s 恢复未确认时手动定位至新目标并投递旧帧与新目标帧|手动定位抢占旧 420s 目标，旧帧不开放写入，新目标帧就绪后正常保存|PlayerSelectionTest#handSeekingOnNewRoadSupersedesTheUnconfirmedTargetAndOldFrame · RoadResumeTest#v2b_v2c_v2d_priorityManualSeekOverPendingResumeAndLostPositionPreservesPauseIntent|PASS|
|V-4.a|JVM 单测、Android 16 模拟器|侧区单击、中央即时单击、跨区、拖动让出、第二击长按、滑块与跳过片头|侧区到期显隐一次，中央即时响应，拖动让出且第二击长按既不定位也不加速，滑块与片头按钮正常|PlayerInteractionPoliciesTest#doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation · PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag|PASS|
|V-4.b|Android 16 模拟器双端房间|房间已连接且解除抑制后执行右侧双击|本机定位一次，服务端仅收到一次 `seek` 广播，零额外 `play`/`pause` 同步且无回声|PlayerFeaturesEmulatorTest#doubleTapInWatchPartyBroadcastsSingleSeekAndTouchLockPreservesRemotePause|PASS|
|V-4.c|JVM 单测、Robolectric UI 测试|同侧阈内/超距（200px>100px）、精确 1/3 边界、跨区、键盘 Enter 与读屏语义单击|阈内一次定位无控栏闪烁；超距与边界零定位且各独立显隐；键盘与读屏各显隐一次|PlayerInteractionPoliciesTest#doubleTapZonesBoundariesSlopCrossZoneAndThirdTapIsolation · PlayerControlsUiTest#doubleTapKeyboardAndAccessibilityToggleControlsOnceEach|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|本稿 Digest 与 review.md Approval-Digest 一致，`make spec-check` 与 `make spec-review-check` 通过|PASS|
|合入任务|T-1、T-2、T-3 全部必做任务已完成并同步最新主干 `5fbfa85` 回归通过|PASS|
|需求追踪|AC-1 对应 S-1 至 S-4，10 条必测在单测、Robolectric 与 Android 16 模拟器环境逐条覆盖|PASS|
|合规与资源|`check_kmp_boundaries.sh`、`compliance_scan.sh`、`make pre-merge` 与 Release APK 审查通过，无新增 WS 协议或存储字段|PASS|
|验证执行|基于 `5fbfa85` 合并后 508 项 Android/KMP 单测（含 FeatureTimingsTest 与 M4.1 回归）、117 项 Android 16 模拟器回归、Debug 与 Release 构建全通（未接入实体真机，详见未测范围）|PASS|

## 未测范围与回退

当前未接入实体 Android 真机，真机双击等待体感与真实网络房间抖动待补测。回退只需将 `PlayerGestureBackdrop` 的 `canDoubleTapSeek` 置否并移除目标提示层即可恢复原有空白区单击，横拖、滑块和跳过片头保持可用。
