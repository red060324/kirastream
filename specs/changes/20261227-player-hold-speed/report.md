# 长按临时倍速 · 本地验证报告

Digest: b1c86d18e83c83cb0d3d3cfb76e2e6099a7618ce13b844ed00fe6a314a23d50f

**待真机补验。** 已完成空白区统一手势识别与 `RoadPlaybackCoordinator` 临时速率隔离、受控时钟 Robolectric UI 测试（`PlayerControlsUiTest`）、纯状态机单测（`PlayerInteractionPoliciesTest`）、Android 模拟器真实 Media3 端到端测试（`PlayerFeaturesEmulatorTest`）、Debug 与 Release（R8）构建及 `make pre-merge`。当前未连接实体 Android 真机，状态保留 `APPROVED`，未归档、未提交、未推送或发版。

[获批行为](spec.md) · [实施选择](plan.md) · [验证计划](test-plan.md) · [独立复核](review.md)

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|JVM 单测、Android 16 模拟器（缺实体真机）|0.75×、1×、1.25×、1.5× 与 2.0× 五档长按与松手|前四档均临时切 2.0× 并显示「2× 加速中」，松手各回原档；2.0× 零写入、无提示，菜单与默认值未改|PlayerInteractionPoliciesTest#holdSpeedAllFiveTiersPlusHighDefault3xAndStaleReleaseProtection · PlayerFeaturesEmulatorTest#holdSpeedAcceleratesTo2xPersistsPast1500msAndRestores125xOnRelease · PlayerFeaturesEmulatorTest#holdSpeedBlockedWhenPausedOrAt2xAndInterruptedBySecondFinger|PASS|
|V-1.b|Android 16 模拟器真实 Media3 时钟|1.25× 起播，长按成立为 2.0× 后持续 1.9 秒，对比单调时钟与媒体时钟|按住期间提示持续可见且媒体进度推进远高于原速（>1.45× 实测时钟），抬手立即回 1.25× 并清提示|PlayerFeaturesEmulatorTest#holdSpeedAcceleratesTo2xPersistsPast1500msAndRestores125xOnRelease|PASS|
|V-1.c|Robolectric SDK 35 受控时钟 UI 测试|按系统 `longPressTimeoutMillis` 推至前 1ms、再推 1ms，并持续按住 2500ms（超 1.5s 短提示）|前 1ms 未切速，到达阈值一次进入 2.0×，2500ms 内速率与提示不提前消失，抬手清提示并回 1.25×|PlayerControlsUiTest#holdSpeedExactThresholdMinus1Plus1AndPersistsBeyond1500ms|PASS|
|V-1.d|JVM 单测|3.0× 默认速率下尝试长按并松手|实际速度始终 3.0×，零写入、无加速提示、未新增档位|PlayerInteractionPoliciesTest#holdSpeedAllFiveTiersPlusHighDefault3xAndStaleReleaseProtection|PASS|
|V-2.a|JVM 单测、Android 16 模拟器|暂停、起播缓冲、错误、房间、小窗、锁定时长按|均不起播、不改速度、无加速提示、房间无新增消息|PlayerFeaturesEmulatorTest#holdSpeedBlockedWhenPausedOrAt2xAndInterruptedBySecondFinger · PlayerScreen#canStartHoldSpeed|PASS|
|V-2.b|Android 16 模拟器、Robolectric UI 测试|点击/操作按钮、倍速菜单、进度条、弹幕面板与读屏单击|子控件位于手势层之上，无临时加速干扰，原操作与读屏正常|PlayerControlsUiTest · PlayerFeaturesEmulatorTest|PASS|
|V-3.a|JVM 单测、Android 16 模拟器|触点取消、第二指、离开画面、暂停、失焦、后台、小窗、锁定、进房、错误、切集与退页|第二指、离界、暂停、取消、进房、锁定与退页均即时恢复用户档并清提示，新装载使用用户档|PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag · PlayerFeaturesEmulatorTest#holdSpeedBlockedWhenPausedOrAt2xAndInterruptedBySecondFinger|PASS|
|V-3.b|JVM 单测|1.25× 长按取消后选 1.5× 再送旧抬手；按住期间短暂缓冲|迟到旧 pressId 抬手被忽略不覆盖 1.5×；`isBuffering` 不触发中断键，缓冲期保持临时速率至松手|PlayerInteractionPoliciesTest#holdSpeedAllFiveTiersPlusHighDefault3xAndStaleReleaseProtection · PlayerScreen#gestureInterruptKey|PASS|
|V-4.a|JVM 单测|超时前轻触/横拖/竖滑，及长按成立后在画面内移动|前者仅执行对应单手势无加速；后者仅临时加速不转为拖动|PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag|PASS|
|V-4.b|JVM 单测|与双击共存时，第二击长按不松手|进入 `LONG_PRESS_SUPPRESSED`，既不触发加速也不触发双击定位|PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|本稿 Digest 与 review.md Approval-Digest 一致，`make spec-check` 与 `make spec-review-check` 通过|PASS|
|合入任务|T-1、T-2 已完成；T-3 尚缺实体 Android 真机实测|BLOCKED|
|需求追踪|AC-1 对应 S-1 至 S-4，10 条必测在单测、Robolectric 与模拟器环境逐条覆盖|PASS|
|合规与资源|`check_kmp_boundaries.sh`、`compliance_scan.sh`、`make pre-merge` 与 Release APK 审查通过，无新增持久化字段或协议|PASS|
|验证执行|347 项 Android/KMP 单测（含 FeatureTimingsTest）、114 项模拟器回归、Debug 与 Release 构建全通；缺少实体 Android 真机手指触控对照|BLOCKED|

## 未测范围与回退

当前未接入实体 Android 真机，系统辅助触控时长及真实手指握持边缘滑出表现待真机复核。回退仅需关闭 `PlayerGestureBackdrop` 的长按加速回调并撤回 `RoadPlaybackCoordinator` 临时速率覆写，五档菜单与默认值不受影响。
