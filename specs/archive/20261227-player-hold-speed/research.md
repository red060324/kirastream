# Android 番剧播放 · 长按临时倍速

Kind: feature
Risk: high
Branch: feat/android-player-interactions
Base: 3f13389fcdee39fa5a38171311af577f0708bac2

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你看一下我们最新的master，关于播放页面的一些功能我感觉可以再完善一下，你调研一下开源/大厂成熟的实践的功能看看怎么优化|本会话首次播放页调研请求|
|U-2|确认|可以，批准换线修复，剩下六项也一起推进一下|紧接上轮七项表格和“确认上表其余六项进入后续提案”。本条仅对应其中“长按倍速，长按加速，松手恢复”的提案范围，具体交互与实施待确认|
|F-1|现状|全屏或竖屏点击倍速切换五档，新档同时用于媒体装载，暂停、播放、控栏计时和房间同步另有状态|下方证据表所列 五档菜单与手势、原速和房间时钟|

## 哪一步还不方便

想加快一段对白，目前需要先点开菜单选速，再进菜单恢复。若画面已存在按住加速与松开复位的一对事件，这个推断就不成立。沿手势、中心按钮、速度菜单和重新装载入口逐一检查。

本次核对 Android 番剧独播与一起看。主干前进到 829a3b3 时仅 Windows 发布工具变化，播放器与上列基线一致。用户没有提供设备现场。下表将代码行为、公开产品说明与实际播放区分开，只引用可核实的路径。开发分支的换线修复自有范围，新交互要等本提案获批。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L151-L192|Base|检查全屏背景触点和控栏计时|单击切换控栏。菜单或进度条预览期间暂停控栏自动隐藏。|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerControls.kt#L257-L296|Base|逐项追踪倍速菜单和中央按钮|菜单透传新档位，中央按钮独立播放或暂停。|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1238-L1258|Base|检查实际调速路径|菜单写 playbackSpeed 并立即改引擎速度。|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L1078-L1133|Base|排除已有长按路径|视频上已有横向定位和左右两侧竖滑。|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L411-L451|Base|检查重载|在线和本地装载都从 playbackSpeed 设置速度。|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L578-L659|Base|核对房间事件|按参考位置、播放状态和时间校准，接收播放暂停与跳转。|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L965-L1029|Base|核对中断事件|非小窗后台暂停，退出释放播放器。|
|E-8|源码|apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/SpeedPickerTest.kt#L6-L14|6fe5aa3|检查五档测试|覆盖菜单选档和取消，未验证临时速率。|
|E-9|外部|https://blog.youtube/news-and-events/youtube-new-features-2023/|2026-12-27|查看 Press to 2x|YouTube 在横竖屏提供按住临时加速，抬手退出。|
|E-10|外部|https://developer.android.com/develop/ui/compose/touch-input/pointer-input/understand-gestures|2026-12-27|核对手势分层、命中和消费|Compose 的高层控件有点击语义，自定义输入需处理嵌套手势和事件消费。|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|该版本的手势未提供按住加速。仅通过五档菜单实现会覆盖当前选择并影响重载。|E-1 E-2 E-3 E-4 E-5 E-8|把当前档设为 1.25 倍，检查菜单、按住、松手及随后重试的引擎速率。|是|
|R-2|已验证|画面手势与控件、房间和生命周期有不同事件入口，不能用单个抬手回调代表所有结束路径。|E-1 E-4 E-6 E-7 E-9 E-10|分别在按住中触发拖动、暂停、后台或切集，检查原速和播放意图。|是|
|R-3|未知|用户最偏好的临时倍数及房间内加速需求|无|以带时间及集号的受控素材做横竖屏和异常中断对照。具体取舍交由草案确认，不承诺真实片源或设备上的效果。|否|

## 哪些做法值得保留

保留菜单最省改动，仍需两次选档。临时覆盖引擎速度能保留原五档。沿用菜单写入同一变量会把临时值带到切集。产品参考只说明按住和恢复的可理解性，不能证明本项目也应倍乘当前档或改变房间速率。
