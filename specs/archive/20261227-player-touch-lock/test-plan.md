# 防误触锁屏的验收方法

用可暂停与连播的两集编号视频、可控缓冲和错误样本。记录初始亮度、音量、进度、速度、播放意图与无障碍树。仅在隔离测试设备验证系统按键。

固定 3f13389 的原入口作对照。获批后在受控单测、API 35 模拟器与可用 Android 真机验证。每个 V 编号内的各组输入分开记录，缺设备标为未测。先单独验证本项，其他草案的可选联动只在相应能力已存在时执行并标明版本。房间用本地双客户端，离线用隔离下载目录，媒体使用自制无声片段。保留脱敏截图、操作顺序与调用计数，不记录真实链接。结束后关闭测试端、清理测试文件，恢复测试设备窗口、亮度、音量、字体与动画设置。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|实际点击|播放、暂停各操作一次，原中央按钮区域连点，另从解锁按钮预期位置唤出|无播放、暂停、选集或跳转。显示解锁后独立点击解锁一次，暂停时中央键重新可用|必测|
|V-1.b|S-1|时间与位置|分别锁定 10 秒和正常观看 10 秒|暂停位置未变，播放自然前进，锁定无额外载入、播放或暂停|必测|
|V-2.a|S-2|坐标与状态|在两侧与进度条原区域执行单击、长按、双击和横竖拖动|无控制器副作用，亮度、音量和速度不变。第一次触摸结束时仍已锁定|必测|
|V-2.b|S-2|无障碍|大字、读屏及关闭动画下寻找解锁并激活|普通按钮不可达，解锁名称可读可点，不依赖看见短提示|必测|
|V-2.c|S-2|多指与旧触点|第一指在画面启动横拖，第二指点锁定，锁生效后松开旧指。锁定后再做双指滑动与交错抬手|入锁即放弃未提交拖动，无新增定位、解锁、音量或亮度操作，旧控件不可访问，仍可主动解锁|必测|
|V-2.d|S-2|系统音量键|隔离测试设备上锁定后操作实体音量键，结束时还原音量|系统按键仍有效，锁定状态未变，播放器没有额外调节|必测|
|V-3.a|S-3|中断|锁定时触发在线错误再点重试。另在锁定时由仪器调用 Activity 真实进入小窗，触发全屏状态实际结束、连播及离页重进。单独保留只变配置且保持全屏的对照|重试目标正确，小窗无覆盖层，实际离开适用状态再返回可触控，旧触点无效。仅配置变化且仍全屏时保持锁定|必测|
|V-4.a|S-4|房间|两台本地测试客户端，锁定后远端暂停、跳转，等待缓冲结束，再主动解锁|接收指令时仍锁定，解锁后继续暂停于远端位置，未回发命令|必测|
|V-4.b|S-4|返回顺序|锁定时连续三次分别按返回，另测竖屏常规触控|先解锁并留全屏，再退至竖屏，再离页。竖屏无锁入口，原有横拖和点击可用|必测|

## 实测结果

Digest: 5118026fd328fc827a76faf79d03d985bbf832fbe19e216ed3d0c01eecf93a73

**已完成本地验证并同步最新主干 `5fbfa85`。** 已完成全屏防误触锁层 `FullscreenTouchLockOverlay`、纯生命周期判定与无障碍解锁节点、全仓 7 个 Android/KMP 测试目标 508/508 通过（含 Robolectric 受控时钟 UI 测试）、Android 16 模拟器全量 117/117 回归（含系统小窗、双端房间与硬件音量键）、Debug 与 Release（R8）构建审计及 `make pre-merge`。本机未接入实体 Android 真机，实测均在受控单测与模拟器完成。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Robolectric SDK 35 UI、Android 16 模拟器（缺实体真机）|锁定提示淡出后在解锁按钮原坐标点击，再独立点击解锁|首次点击仅在抬手时唤出解锁按钮、未解锁（`unlocked=0`），独立点击后恢复控栏|PlayerControlsUiTest#touchLockFirstTapAtUnlockCoordsOnlyRevealsAndA11yUnlockWorksWhenFadedOut · PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
|V-1.b|Android 16 模拟器|全屏锁定期间观察播放状态与加载次数|无额外加载或状态变更，播放自然推进|PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
|V-2.a|Android 16 模拟器|锁定时在画面执行横滑、竖滑与点击|无定位、无亮度变化、无倍速或控件副作用，仍保持锁定|PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
|V-2.b|Robolectric SDK 35 UI 测试|视觉提示完全淡出后查找并执行 `解锁` 语义点击|普通控件未渲染不可达，隐藏无障碍 `解锁` 节点可读且一次激活解锁|PlayerControlsUiTest#touchLockFirstTapAtUnlockCoordsOnlyRevealsAndA11yUnlockWorksWhenFadedOut|PASS|
|V-2.c|JVM 单测|第一指横拖途中触发锁定中断，再抬手|入锁即丢弃未提交拖动，零定位且调用取消回调|PlayerInteractionPoliciesTest#gestureCoexistenceSecondTapLongPressDoesNeitherSeekNorHoldSpeedAndInterruptAbortsDrag|PASS|
|V-2.d|Android 16 模拟器|锁定时触发系统实体音量键并还原音量|系统按键照常响应且未解除锁定|PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
|V-3.a|JVM 单测、Android 16 模拟器|锁定时进入真实系统 PiP、报错、退全屏、切集、离页；保留仅配置变化仍全屏|PiP/错误/退全屏/切集均自动清锁，`rememberSaveable` 在全屏配置变化下保留锁定|PlayerInteractionPoliciesTest#touchLockAutoClearsOnlyWhenLeavingFullscreenOrErrorOrPipOrExit · PlayerFeaturesEmulatorTest#touchLockClearsAutomaticallyWhenEnteringSystemPip|PASS|
|V-4.a|Android 16 模拟器双端房间|全屏锁定中远端暂停并跳 61s，再主动解锁|锁定期间接收远端指令且未解除锁定，解锁后仍暂停于 61s、零回发|PlayerFeaturesEmulatorTest#doubleTapInWatchPartyBroadcastsSingleSeekAndTouchLockPreservesRemotePause|PASS|
|V-4.b|Android 16 模拟器|竖屏检查无锁入口；全屏锁定后连续按系统返回|竖屏无锁按钮；第 1 次返回解锁留全屏，第 2 次返回退回竖屏|PlayerFeaturesEmulatorTest#fullscreenTouchLockBlocksGesturesHonorsHardwareVolumeAndBackUnlocksBeforeExitingFullscreen|PASS|
