# Android 番剧播放 · 双击快退与快进

Kind: feature
Risk: high
Branch: feat/android-player-interactions
Base: 3f13389fcdee39fa5a38171311af577f0708bac2

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你看一下我们最新的master，关于播放页面的一些功能我感觉可以再完善一下，你调研一下开源/大厂成熟的实践的功能看看怎么优化|本会话首次播放页调研请求|
|U-2|确认|可以，批准换线修复，剩下六项也一起推进一下|紧接上轮七项表格和“确认上表其余六项进入后续提案”。本条仅对应其中“双击快进、快退，左右区域双击跳转”的提案范围，具体交互与实施待确认|
|F-1|现状|视频层已有单击、水平定位、竖滑亮度与音量，进度条和单独的片头跳过按钮也能定位，手动位置和房间定位共用播放器|下方证据表所列 手动定位、目标帧、控栏和房间同步|

## 哪一步还不方便

回看刚才一句台词时，现有横拖可以定位，距离决定跨度。若单击覆盖层已按位置区分双击，或现有横拖总能固定回退同一段时间，增加快捷手势的理由就需要重新评估。

本次核对 Android 番剧独播与一起看。主干前进到 829a3b3 时仅 Windows 发布工具变化，播放器与上列基线一致。用户没有提供设备现场。下表将代码行为、公开产品说明与实际播放区分开，只引用可核实的路径。开发分支的换线修复自有范围，新交互要等本提案获批。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L176-L212|Base|核对点按区域与控栏|空白层 clickable 只切换显隐，进度条是独立控件。|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1078-L1133|Base|跟随横竖两类拖动|横拖累积像素位移，结束时换算并限制到时长。左右竖滑分别控制亮度和音量。|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1024-L1036|Base|核对已有快捷跳转|片头快捷按钮只向前 85 秒。|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L787-L817|Base|跟随定位到达后的操作|定位的跳变事件关联帧操作、预取和房间通知，该事件本身不能确认画面已经出现。|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackProgress.kt#L35-L86|Base|跟随定位后保存|等待对应媒体和位置证据。手动跳转可替代待续播。|
|E-6|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlaybackProgressTest.kt#L69-L106|Base|查看手动跳转和旧回调样本|测试包含未就绪时的手动定位和旧集迟到。|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L965-L1028|Base|查看画中画及离开|系统状态影响控栏和播放资源。|
|E-8|外部|https://support.google.com/youtube/answer/7509567?co=GENIE.Platform%3DAndroid&hl=en|2026-12-27|查看 Android 的快进和回退|YouTube 将左、右双击对应回退与前进，文档示例为十秒。|
|E-9|外部|https://developer.android.com/reference/androidx/media3/common/Player|2026-12-27|查看 isCurrentMediaItemSeekable|空时间线或当前媒体不可定位时此能力为假。|
|E-10|外部|https://developer.android.com/develop/ui/compose/touch-input/pointer-input/understand-gestures|2026-12-27|核对触点、命中及消费|嵌套手势需要区分控件消费和未消费的画面触点。|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/WatchPartySyncController.kt#L64-L74|Base|核对本地广播抑制|远端定位等待和抑制期内可能没有本地广播。|
|E-12|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L600-L626|Base|核对接收方|收到 seek 时即使位置接近也会定位。|
|E-13|源码|services/api/internal/transport/watch_party_hub.go#L827-L867|Base|核对转发目标|服务端只向发送者之外的同伴发送同步事件。|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|原有单击、横拖与片头按钮都没有左右双击这一入口，横拖量随距离变化。|E-1 E-2 E-3 E-8|两组不同横拖距离与左右双击分别记录 seek 次数和目标，核实设备触点。|是|
|R-2|已验证|播放器定位跳变关联帧操作与房间逻辑。正常发送窗口内再发一条命令，会使同伴收到重复定位。抑制期可以为零次发送，跳变不等于出画。|E-4 E-5 E-6 E-7 E-9 E-10 E-11 E-12 E-13|对比独播与房间，记录引擎调用、收到的远端事件与已写进度。|是|
|R-3|未知|用户偏好的步长、左右可用宽度和设备上单击等待感受|无|以带时间及集号的受控素材做横竖屏和异常中断对照。具体取舍交由草案确认，不承诺真实片源或设备上的效果。|否|

## 哪些做法值得保留

横拖适合自由选点。继续堆放两个常驻按钮会挤压窄屏的倍速与弹幕入口。空白画面快捷操作需以原有单击、无障碍点击和横竖拖动为对照，不能将参考应用的参数直接认作既定要求。
