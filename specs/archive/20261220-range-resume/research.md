# A · 续播失败为何也会出现在首播

Kind: bug
Risk: high
Branch: fix/range-resume
Base: f9058969263e9a85cb1bbae2f01337fc578a8114

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|如图一，这是点击继续播放的结果；现在看新番也显示不出来；你看看日志|首张续播截图与反馈第 1 项|
|F-1|现状|零起点可单流，非零跳转不从头下载，旧请求可取消|specs/capabilities/playback/spec.md 的 range-read|

## 用户现场与调查范围

手机点击继续播放出现跳转错误，用户还报告新番不显示，具体失败阶段未明。先区分用户续播指令与播放器自己读取索引。原始截图未暴露响应范围。“看新番也显示不出来”尚不能确认停在哪一屏。PopularViewModel.kt 第 156–208 行先读预览，再取列表，Poster.kt 单独显示图片。列表空、只有图空、已进入播放器是三条路径。首个对照先核对列表条目、封面状态和播放器是否创建。只有最后一种且媒体走分段读取时，以下结论才适用。

对照基线 af3e4d6 与 v1.5.11，Android 生产源码和 services/api 无差异。时间沿用最初排查记录。此次复查源码、Git 历史及已有证据，不重放真实用户视频请求。下文没有修复后测试数据。

## 核查依据

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/ParallelRangeDataSource.kt#L82-L109|Base|核对结束位置与预取|末端必须等于请求上限和总长末端中较小者，预取按完整块 readFully|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/ParallelRangeDataSource.kt#L112-L121|9d3fe44|比对 v1.5.10|当时已按块读取，首段整体取出，未做同样末端相等判断|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/ParallelRangeDataSource.kt#L162-L193|Base|检查首块游标与读取边界|逻辑块索引按固定大小计算|
|E-4|实验|evidence/range.txt|旧版独立模拟器与本机服务|95737 字节样本，响应最多 16384 字节，从头打开|六次请求都从 0 开始|
|E-5|附件|evidence/incident.txt|旧实验复核|比对模拟器和当前读取器源码并核对服务夹具|读取器文件散列相同，服务按上限发送区间|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L580-L650|Base|检查 READY、错误处理和换线|发出 seek 即提示成功，部分 Range 错误共用跳转文案|
|E-7|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/PlayerScreen.kt#L744-L780|Base|检查保存|定时落盘与同步缺少目标画面确认条件|
|E-8|外部|https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.7|RFC 9110 第 15.3.7 节|核对 206 应答|服务可返回所请求数据的子集，需读取实际声明范围|

## 结论与反证

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|当前实现拒绝完整 0–16383 响应，要求到 95736|E-1 E-4 E-5 E-8|对照完整短段和声明 16384 实到 8192 两个样本|是|
|R-2|已验证|仅放宽校验不足以补齐预取和首读|E-1 E-3|非零有限长度跨块逐字节核对，首段需立即交付|是|
|R-3|已验证|现有跳转提示不能说明用户主动拖动或已抵达目标|E-6 E-7|起点首帧后延迟目标帧，核查定时和后台出口|是|
|R-4|未知|手机当次是否同一响应或其他分支|无|取同次真实状态、起止和动作，HLS 及其他错误独立排查|否|

## 选择和退出路径

v1.5.11 的 7c48dea 改了末端校验。并行读取在 v1.5.10 就存在，不能声称旧版一定能处理短段。回退到全量顺序读取会损失远距离跳转。优先保留逻辑块和取消，按实际范围逐段补读。对真实截断关闭并报错。不能由旧样本推断手机七分钟跳播时下载了所有中间数据。
