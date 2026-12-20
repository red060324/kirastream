# B · 已捕获地址为什么仍显示加载失败

Kind: bug
Risk: high
Branch: fix/resolution
Base: f9058969263e9a85cb1bbae2f01337fc578a8114

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|还有个问题是解析也失败了问题你都看下|含 03:30 至 03:32 日志的反馈|
|U-2|限制|三秒等异常短片如何处理是哪里来的？？|随后针对方案的追问，未授权按时长判错|
|F-1|现状|端侧并发搜源，可手动重搜，选集及线路独立|specs/capabilities/resolution/spec.md 的 search|

## 用户现场与调查范围

用户在播放时遇到等待超时，另一次日志显示成功，屏幕却显示失败。调查搜索、选集、候选、媒体和保存出口，不将四个阶段归结为一个错误。

对照基线 af3e4d6 与 v1.5.11，Android 生产源码和 services/api 无差异。时间沿用最初排查记录。此次复查源码、Git 历史及已有证据，不重放真实用户视频请求。下文没有修复后测试数据。

## 核查依据

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|附件|evidence/incident.txt|v1.5.11 用户记录|按时间对齐阶段|03:31 捕获候选，截图显示 3 秒，两者没有共同请求标识|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L194-L250|Base|检查首次及别名查询|两处异常转空列表，至多取两条别名|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L341-L362|Base|追踪首次完成|已完成时忽略后续候选|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L472-L561|Base|查直链及超时|本地生成 200 和 408|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L580-L643|Base|看自动恢复与下一集|READY 续播，结束可自动下一集，错误已有回退|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L744-L780|Base|核对写历史门槛|保存逻辑读取位置，未验证内容身份|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/WebViewStreamSniffer.kt#L47-L125|Base|核对三个 JS 入口|消息到达时读取共享 activeSession，完成状态不能识别消息原属哪一页|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L399-L424|Base|对照嗅探的空返回|未启用 WebView 且快速路径未命中可立即返回空，界面仍报等待 15 秒|

## 结论与反证

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|异常折空导致连接失败也可能触发换词，候选日志状态非真实媒体码|E-1 E-2 E-4|用真实 408 与本地截止同时对照|是|
|R-2|已验证|首次发现地址不能证明是目标正片或可用媒体|E-3 E-4 E-5|比较无效媒体、可解码失败画面和正常短片，确认哪些状态可可靠区分|是|
|R-3|未知|该次是源站错误片、候选选错还是季集不符|E-1|补选中项临时序号、真实响应、时长及首帧事件|否|
|R-4|已验证|空返回不等同超时，且仅从回调时的活动会话无法证明消息来源|E-4 E-7 E-8|立即空返回对照真实到期，在新会话等待中注入旧回调。这是代码风险，不能据此判定现场发生串集|是|

## 选择和退出路径

追踪历史显示搜索第 207 行来自 f8efa44，合成码来自 2a8c432，均早于 v1.5.11。延长等待不会修复错误候选。先将查找结果、候选、实际媒体读取和首帧分开。超时和无结果对应不同处理。仅在已有可证伪的错误信号下走现有同集恢复路径。即便能解码并出帧，片中写着“加载失败”也可能没有播放器错误。当前证据不足以自动识别画面或绑定到某个源的错误素材，不根据时长改写行为。
