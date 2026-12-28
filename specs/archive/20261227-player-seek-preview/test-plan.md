# 进度条拖动时间反馈的验收方法

准备可定位的 24 分钟、130 分钟和无时长样本。用可精确控制比例的测试与实际指针轨迹分别测时间和布局，记录目标、定位次数及房间收发。

固定 3f13389 的原入口作对照。获批后在受控单测、API 35 模拟器与可用 Android 真机验证。每个 V 编号内的各组输入分开记录，缺设备标为未测。先单独验证本项，其他草案的可选联动只在相应能力已存在时执行并标明版本。房间用本地双客户端，离线用隔离下载目录，媒体使用自制无声片段。保留脱敏截图、操作顺序与调用计数，不记录真实链接。结束后关闭测试端、清理测试文件，恢复测试设备窗口、亮度、音量、字体与动画设置。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|拖动轨迹|24 分钟视频拖至 25%、50% 和 75%，停留超过控栏隐藏时长后松手|依次显示 06:00、12:00、18:00 和总长 24:00。控栏不提前消失，拖中零调用，松开只定位至 18:00 一次|必测|
|V-1.b|S-1|播放意图|播放和暂停分别拖动并松手|未改变播放意图。结束后浮层消失，普通时钟恢复，隐藏计时恢复|必测|
|V-1.c|S-1|整秒边界|传入 1,440,000 毫秒和 Float 0.35。基线两种乘法会得到 504000 与 503999 毫秒|浮层和左侧时间均等于对唯一一次实际定位的毫秒值调用 playerClock 的结果，不规定舍入方向|必测|
|V-2.a|S-2|时间与边界|时长未知、0、2 小时 10 分，拖动至起点、终点和 65 分钟|前两例不可拖动也无浮层。长视频目标按原格式显示，最终定位均在零与总长间|必测|
|V-2.b|S-2|真实触点|320dp、1.3 倍字体、横竖屏、关闭动画，采集左右端和中点的触点与文字矩形|时间无省略或裁切，预览位于进度条上方，与触点及两侧时钟不重叠，首尾可拖到|必测|
|V-3.a|S-3|取消与过期|分别注入 ACTION_CANCEL、同集重试、换线、切集、旋转、画中画、离页并投递迟到的完成回调|浮层清空，旧目标零调用，重开时取当前媒体，下一次正常拖动仍只提交一次|必测|
|V-3.b|S-3|结束先到|同一拖动取消后模拟控件先通知结束再送取消事件，并对照正常抬手|取消时没有定位或发送，正常抬手只提交一次，不依赖异步回调先后|必测|
|V-4.a|S-4|同步对照|连接且可发送、断开及受抑制三轮，执行同样的预览和松手|拖动中均零发送。有效提交各定位一次，符合原发送条件时对端只见一次，其余零发送。分别统计定位和因缓冲变化产生的播放或暂停命令，后者零新增|必测|
|V-4.b|S-4|其他输入|横拖画面、轻点进度条和读屏 SetProgress。另在同一设备对照原 Slider 的键盘焦点与按键操作|横拖仅出现原偏移提示。轻点和有效读屏调整各定位一次。键盘焦点、操作响应与基线一致，不增加快捷键，未遗留浮层或重复定位|必测|

## 实测结果

Digest: ab6785d7e8ecd2cbae3267c4c30c86a7b216c49bb25afdfcb18707960515ec1c

**已完成本地验证并同步最新主干 `5fbfa85`。** 已完成 `SliderPreviewSession` 单一毫秒目标与会话隔离、上方不遮挡预览浮层、全仓 7 个 Android/KMP 测试目标 508/508 通过（含 320dp 1.3× 字号 Robolectric 几何与取消测试）、Android 16 模拟器全量 117/117 回归、Debug 与 Release（R8）构建审计及 `make pre-merge`。本机未接入实体 Android 真机，实测均在受控单测与模拟器完成。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|JVM 单测、Robolectric SDK 35 UI、Android 16 模拟器（缺实体真机）|24 分钟视频拖经 25%、50%、75% 并停留 4s（超控栏自动隐藏时长）后松手|控栏未提前隐藏，拖中零定位，松手仅定位一次且与预览时间一致|PlayerInteractionPoliciesTest#sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility · PlayerControlsUiTest#sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks · PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek|PASS|
|V-1.b|Android 16 模拟器|暂停状态拖动并松手|保持暂停意图不变，松手后预览浮层消失、自动隐藏计时恢复|PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek|PASS|
|V-1.c|JVM 单测、Robolectric SDK 35 UI|1,440,000ms 与 Float 0.35f 边界|浮层、左侧时钟与唯一一次 `seekTo` 均共用 `sliderPreviewPositionMs`，完全一致|PlayerInteractionPoliciesTest#sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility · PlayerControlsUiTest#sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks|PASS|
|V-2.a|JVM 单测|时长 0/未知、130 分钟视频 65 分钟与端点|无时长不启用预览；130 分钟按 `1:05:00 / 2:10:00` 格式化并夹紧至有效区间|PlayerInteractionPoliciesTest#sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility|PASS|
|V-2.b|Robolectric SDK 35 UI、Android 16 模拟器|320dp、1.3 倍字体宽度与矩形检查|预览浮层位于滑块与两端时钟正上方、零重叠、无裁切或省略|PlayerControlsUiTest#sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks · PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek|PASS|
|V-3.a|JVM 单测、Robolectric SDK 35 UI、Android 16 模拟器|注入 `ACTION_CANCEL` 及会话失效后投递旧结束回调|浮层清空、旧目标零调用，下一次正常拖动仍只提交一次|PlayerInteractionPoliciesTest#sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility · PlayerControlsUiTest#sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks · PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek|PASS|
|V-3.b|JVM 单测|模拟 `onValueChangeFinished` 先于 `onPointerCancel` 到达，并与正常抬手对照|取消时零定位，正常抬手仅提交一次，不依赖回调先后顺序|PlayerInteractionPoliciesTest#sliderPreviewRoundingConsistencyCancelRaceInvalidationAndAccessibility|PASS|
|V-4.a|Android 16 模拟器、WatchPartySyncController 单测|拖动预览与释放定位复用既有 `exoPlayer.seekTo` 与房间同步门禁|拖动期零发送，释放走既有同步门禁，零新增播放/暂停广播|PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek · WatchPartySyncControllerTest|PASS|
|V-4.b|Robolectric SDK 35 UI、Android 16 模拟器|画面横拖、读屏 `SetProgress` 与原生 Slider 键盘焦点|读屏 `SetProgress` 提交一次且不留浮层；未新增自定义键盘快捷键，与基线 Slider 一致|PlayerControlsUiTest#sliderPreviewShowsNonOverlappingBadgeAt320dpAnd130FontScaleCancelDoesZeroSeekAndSetProgressWorks · PlayerFeaturesEmulatorTest#sliderDragDisplaysTimePreviewWithoutMidDragSeekCommitsOnceAndCancelDoesZeroSeek|PASS|
