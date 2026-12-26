# Android 35 旧版实测，2026-12-27 北京时间

## 环境和材料

- 临时独立 AVD，未使用个人数据。Mac arm64，macOS 26.6.2，Android Emulator 37.3.10，API 35 Google APIs arm64-v8a，4 核、3072 MiB、SwiftShader、1080×2200、420 dpi，关闭快照、音频和相机，保持默认动画。无已连接实体设备。
- [正式 APK](https://github.com/red060324/kirastream/releases/tag/android-v1.8.3) 来自 c1e870009d0e6b37c08c3aa0e261e1662ed6f804。shasum 核对发布校验文件及资产摘要一致（4be87d8c34cdac7faeaba20c0308f398b9aa4ef07d6ab63e38700d44f5eef115），apksigner verify 通过，v2。包管理器显示 1.8.3、173、minSdk 26、targetSdk 35。与 Base 对比 app、core-common、core-anime、core-music 路径无差异。没有假设其他构建字节一致。
- 唯一应用为新装的正式包，没有安装规则或脚本。系统镜像自带应用仍在。仅记录结构、计数和时长，不保存界面原始 XML、内容标识、媒体地址或设备日志。

## 用户路径与反例

1. 首次启动系统报告 COLD、TotalTime 2683 ms，首个可操作页是「添加播放来源」，有「先跳过」。本次初始化与后面的首页样本分列。起初尝试关闭 Wi-Fi 和移动网络，检查发现 MOBILE 仍连接，故这一轮按联网处理。
2. 点「先跳过」，推荐出现卡片。进入「我的」，向上滑至「高级网络与诊断」，点「查看最近请求」。UIAutomator 读到一个含 26 行的文本节点。末两行由新到旧为「目录 请求完成 1035ms」「目录 请求完成 304ms」。其他可见例子有「图片 NETWORK · 解码 142ms · 就绪 448ms」。未显示哪条是推荐、哪条是每日放送，也没有卡片首次绘制时刻。不能按时长倒推归属。
3. 在本次 AVD 执行 `adb shell cmd connectivity airplane-mode enable`，用 `dumpsys connectivity` 验证 Active default network: none。保留应用数据，结束应用进程再打开仍有推荐卡片。说明页面可用并不要求本轮返回 HTTP 成功。未单凭界面推断缓存层次。
4. 完成下方五对测试后仍断网，点击尚未打开过的推荐卡片。详情页出现封面、标题、评分和「重新加载详情」。只看到标题或导航目的地就停止计时会把失败报为成功。场景可通过全新实例先联网填充推荐、关闭网络并点击未打开的卡片复测。实际断网重试后续由测试设计覆盖。

## 同一缓存和网络条件下的启动参照

跳过首次配置后，复用已填充数据、飞行模式，开始和结束均验证无默认网络。先单独探路一次（1063 ms），一次采集脚本在第一个冷样本后因检查桌面方式中止（687 ms），二者均未计入下表。正式采集五对，顺序固定，全部 Status ok，全部保留。每次用 UIAutomator 等待界面稳定后核对「推荐」和三条完整日期可见，避免把其他目标页混入。热启动先按 HOME，核对应用的可见节点消失，再发同一启动意图。

```sh
# 只在指定的测试 AVD 执行，以下两次启动算一对
activity=io.github.red060324.kirastream/.MainActivity
adb shell am start -W -S -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$activity"
adb exec-out uiautomator dump /dev/tty
adb shell input keyevent KEYCODE_HOME
adb exec-out uiautomator dump /dev/tty
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$activity"
adb exec-out uiautomator dump /dev/tty
```

|组|COLD TotalTime ms|WaitTime ms|HOT TotalTime ms|WaitTime ms|
|---|---:|---:|---:|---:|
|1|316|317|131|135|
|2|714|715|255|262|
|3|1051|1063|75|78|
|4|451|453|87|89|
|5|593|597|88|108|

五次 TotalTime 中位数为冷 593 ms、热 88 ms。原始范围分别为 316–1051 和 75–255 ms。系统状态来自 LaunchState，未把 UIAutomator 等待加入系统计时。该读数不代表内容可用、音频输出或全体用户的分位数。模拟器负载、ART 编译状态、运行顺序与冷缓存未分离，不给性能优劣结论。新实现需单列本地指标与相同条件的系统对照，不能用新页面时长减旧 TotalTime。
