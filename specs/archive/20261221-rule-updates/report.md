# 阶段验证记录 · 手机规则更新

Digest: b075999af76513978554bb2d81af67d964d6a286ecdeea133292f31afa89086b

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|JVM 与模拟器|见验证方案 V-1|同屏显示升级与补装。复位后分别操作，升级只下载 Rule1，补装只下载 Rule2 和 Rule3。|manager.png、updonly.png、addonly.png、flow-results.log|PASS|
|V-2|JVM 与模拟器|见验证方案 V-2|管理页首次读取超时，重试返回空目录。两种状态文案不同，均保留 Rule1 和手动导入入口。|unavailable2.png、online2.png、flow-results.log|PASS|
|V-3|JVM 与模拟器|见验证方案 V-3|单文件先预览再手动导入。剪贴板同版覆盖取消保留，确认后新数据库读取到编辑内容和手动来源，退出批量更新。|case-clip.log、flow-results.log、importdone.png|PASS|
|V-4|JVM 与模拟器|见验证方案 V-4|两项升级中第二项超时，其余未安装项不动。只重试第二项，重开后两项均为新版且顺序不变。|timeoutupdate.png、flow-results.log|PASS|
|V-5|JVM 与模拟器|见验证方案 V-5|未记录来源、手动、异仓均不进批量，分别取消和确认更高版，重开核实来源。大小写冲突拒绝。|case-confirm.log、case-restored.log|PASS|
|V-6|JVM 与模拟器|见验证方案 V-6|编辑地址再改回及离页，延迟写入均取消。删后重装和清空后注入旧提交均拒绝。|case-stale.log、case-restored.log|PASS|
|V-7|JVM 与模拟器|见验证方案 V-7|用实际 OkHttp 校验层注入 CRLF 变更。两个镜像及直连拒绝，正确字节放行。自定义全缺成功，自有缺值拒绝。开关两态及异常版号等在 JVM 参数测试中核实。|case-hash.log、prod4.log、catalog3.log|PASS|
|V-8|JVM 与模拟器|见验证方案 V-8|模拟器 SQLite 插入时注入 ABORT，内存与新连接保留旧值。成功写入后新进程读新值。损坏旧数据只读，清空不复活。更新期间本地无声视频继续播放，历史名称不变。未变源在途请求各一次。|case-storage.log、case-restored.log、updated-requests.log、replaced.png|PASS|

本地联合验收。Android API 36 模拟器，独立测试包，注入回环响应与本地样片。表中日志位于本次验收包 evidence 目录，未合并或发布。

|门禁|证据|结果|
|---|---|---|
|规格对齐|当前批准摘要核对通过，保留现有协议与范围|PASS|
|合入任务|引导与管理入口、并发替换、存储及播放实测完成|PASS|
|需求追踪|当前 AC 对应场景和各测试行见 spec.md 和 test-plan.md|PASS|
|合规与资源|保留旧键，SQLite 注入写失败后原记录不变，播放继续，重启复读通过|PASS|
|验证执行|95 项 JVM 测试、两种构建、模拟器仪表测试和本地全量门禁通过|PASS|

自有目录完整发布及镜像核实必须先于新版客户端。回退优先关闭更新入口并保留快照读取，禁止旧包覆盖新存储。
