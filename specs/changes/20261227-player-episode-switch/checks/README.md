# 换线前后对照

Android API 35 模拟器实拍。作品、剧集编号、弹幕及地址均来自隔离夹具。左右是同类输入下的旧版与修复版。图片可点开看原始分辨率。

## 第 5 集报错，下一条线路多了一集特别篇

原线路的第 5 项是第 5 集。下一条线路的第 1 项为 SP1，第 5 项是 EP4，第 6 项才是 EP5。[查看原始错误卡](old-error.png)。右图使用同样的目标顺序，共两条非空线路。

|旧版选到了 EP4|修复后播放 EP5|
|---|---|
|[![旧版第4集](old-wrong.png)](old-wrong.png)|[![新线路第5集](portrait_error-EP5.png)](portrait_error-EP5.png)|

另有一轮使用真实 HTTP 403，并在线路 A 与 B 中间加空表，验证[原错误](new-error.png)与[跳过空表后的第 5 集](new-error-matched.png)。

## 下拉切到只有三集的线路

[原先播放的是第 5 集](old-before.png)。旧版将下标截到第 3 集。修复后保留原视频，展示目标线路、原集数和可选行，取消后继续原播放。

|旧版直接改播第 3 集|修复后等用户明确选择|
|---|---|
|[![自动截到第3集](old-short.png)](old-short.png)|[![缺集确认列表](missing.png)](missing.png)|

## 还有哪些情况

- [重号列表](duplicate.png)保留两条同集候选。另一轮从带重号的列表手动选 [EP6](dropdown-EP6.png) 后，媒体和弹幕均属于第 6 集。对照 [EP5](dropdown-EP5.png)。
- [横屏下的 EP5](fullscreen_error-EP5.png) 和 [EP6](fullscreen_error-EP6.png) 仍处于全屏。另有[竖屏错误后手选 EP6](portrait_error-EP6.png)。
- 320dp、1.3 倍字号下，检查[首屏](long-portrait.png)、[第 120 项](long-end.png)及横屏的[首项](long-landscape.png)和[末项](long-landscape-end.png)。四轮分别点选对应集数，检查滚动和取消。
- [同键下载](offline-0.png)、[损坏文件](offline-error.png)、[旧弹幕迟到](offline-same.png)、[原有 420 秒待续播](resume.png)分别测试。
- [房间两端同步暂停](room-pause.png)的上半部分是建房端，下半部分是同伴。两个页面同时在播，主端换线返回后暂停，同伴也暂停。另起一轮验证跳转。
- [选择中由系统进入小窗](pip-picker.png)与[正常按钮进入小窗](pip-button.png)都只显示视频。这里是模拟器真实系统窗口，尚缺实体机对照。

## 复查入口

旧版使用 3f13389 的 Android 源码独立构建，生产代码未变，只在 androidTest 加入本地 MockWebServer、编号视频和测试夹具。旧版两项测试分别等待原错误卡与手动下拉。旧版断言刻意记录错误行为。原始选择语句和进度对象另按[基线附件](../evidence/selection.txt)独立复算。修复版以 c4098a8 为工作分支基线，保留主干新增的起播测量。

|报告简称|源码与检查点|
|---|---|
|Entry|[PlayerRoadEntryTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadEntryTest.kt) · 播放、取消、横屏与历史|
|Interaction|[PlayerRoadInteractionTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadInteractionTest.kt) · 窄屏、误触、错误恢复、边界和控栏|
|Matrix|[PlayerRoadMatrixTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadMatrixTest.kt) · 同一批数据跑三种入口|
|Race|[PlayerRoadRaceTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadRaceTest.kt) · 乱序、真实错误与起播测量|
|Offline|[PlayerRoadOfflineTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadOfflineTest.kt) · 离线缓存、查询未决及弹幕连接|
|Room|[PlayerRoadRoomTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadRoomTest.kt) · 房间消息与旧媒体事件|
|Lifecycle|[PlayerRoadLifecycleTest.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadLifecycleTest.kt) · 真实画中画、连播、续播和离开|
|测试夹具|[RoadFixture.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/RoadFixture.kt) · [PlayerRoadHarness.kt](../../../../apps/android/app/src/androidTest/java/io/github/red060324/kirastream/ui/player/PlayerRoadHarness.kt) · [无声编号视频](../../../../apps/android/app/src/androidTest/assets/roads/)|
|共享匹配|[RoadSelectionTest.kt](../../../../apps/android/core-anime/src/commonTest/kotlin/io/github/red060324/kirastream/RoadSelectionTest.kt) · [RoadLabelParserTest.kt](../../../../apps/android/core-anime/src/jvmCommonTest/kotlin/io/github/red060324/kirastream/RoadLabelParserTest.kt)|
|应用单测|[PlayerSelectionTest.kt](../../../../apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlayerSelectionTest.kt) · [PlayerSourceTest.kt](../../../../apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlayerSourceTest.kt) · [PlaybackProgressTest.kt](../../../../apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/PlaybackProgressTest.kt) · [WatchPartySyncControllerTest.kt](../../../../apps/android/app/src/test/java/io/github/red060324/kirastream/ui/player/WatchPartySyncControllerTest.kt)|

测试片为本地生成的无声 H.264 色板和集号，320 × 180，6 帧/秒。EP5 足够长以验证 420 秒恢复。SP1 为独立素材。长列表复用编号片，按行区分测试地址及断言。HLS 使用独立分片。没有从外网下载影视或音乐。

设备测试仅在隔离测试设备运行。由测试夹具提供目录、下载查询、弹幕和进度服务。实际调用播放页、选集、默认在线解析适配器、播放器、离线缓存、WebSocket、历史存储与系统窗口。房间使用同一设备上的两个播放页、独立客户端和播放器及回环服务器，拦截外部分享。每次测试结束卸载页面、关闭服务器与连接，删除本次缓存和历史。截图保存由测试参数 roadCapture 单独开启。需要重跑时先指定已授权的隔离设备，参见[执行记录](runs.txt)。

[返回逐项报告](../report.md)
