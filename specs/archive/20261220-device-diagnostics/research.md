# D · 如何在设备侧找回一次失败的完整过程

Kind: feature
Risk: high
Branch: fix/device-diagnostics
Base: f9058969263e9a85cb1bbae2f01337fc578a8114

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|客户端本地的「网络与诊断」模块做的很粗糙啊|解析失败与混合日志反馈|
|U-2|限制|这里诊断记录哪里来的？|后续追问，需给出数据来源|
|F-1|现状|可查看、复制及清空进程内记录，媒体直连留在本机|E-1、E-3、E-4 和 diagnostics.local|

## 用户现场与调查范围

用户给出的日志在两轮搜索之间夹着选集和捕获事件。“捕获成功”后为何仍看到失败画面，单看现有列表难以回答。先查事件保存、复制出口和敏感字段。

对照基线 af3e4d6 与 v1.5.11，Android 生产源码和 services/api 无差异。时间沿用最初排查记录。此次复查源码、Git 历史及已有证据，不重放真实用户视频请求。下文没有修复后测试数据。

## 核查依据

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRuleEngine.kt#L39-L75|Base|看汇总及清空|最近 40 条规则记录，含 URL 和截短片段|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlaybackTrace.kt#L5-L40|Base|核对计时|独立的当前状态及最近 20 条字符串|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L790-L809|Base|查看复制|按多条输出地址和结果|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L615-L628|Base|核对详情残留的复制处理|仅在对话框开启时才执行|
|E-5|附件|evidence/incident.txt|用户脱敏记录|查交错事件|单次播放被多轮查询夹住|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L177-L631|Base|查找 showDiagnosticsDialog 的全部赋值|初始 false，仅复位，756accc 已移除三个开启按钮|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L722-L732|Base|核对独立区块|加载计时与跳播轨迹单列|
|E-8|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/settings/SettingsScreen.kt#L284-L286|Base|核对入口及导航|我的进入高级网络与诊断|

## 结论与反证

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|可达的诊断复制在设置，地址可进入剪贴板。详情仅有不可达残留逻辑|E-1 E-3 E-4 E-6 E-8|对照实际可达路径和所有开关赋值，检查显示与剪贴板|是|
|R-2|已验证|规则流与播放轨迹没有共同的单次操作键|E-1 E-2 E-5 E-7|并发操作、切集和旧回调对照|是|
|R-3|未知|旧记录中的某一候选是否对应指定播放|E-5|只有同次操作传递的标识才能关联，旧条目不补造关系|否|

## 选择和退出路径

只改设置页文字仍无法定位媒体读取后的结果，按时间拼接会把并发请求归到一起。建议复用进程内有限列表，保留搜索的独立归属，按实际操作关联选集后的步骤。采集时只投影排查需要的字段，现有设置页面显示、复制复用安全输出，不恢复详情入口。无法关联就明确说明。关闭页面或重启后不承诺找回，维持原有存储边界。
