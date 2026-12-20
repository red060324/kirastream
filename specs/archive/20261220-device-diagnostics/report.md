# 实施验收记录

Digest: aa5d3441462787ad10b373dd4a5a142ae3b74b5919c2e55d7213e45b24ad33d9

验证代码 `bff833e`。62 项 JVM 通过。模拟器采用隔离包名和本机 HTTP 服务。设备截图、录屏及原始测试请求仅存本机，未访问用户媒体、上传原始日志或部署生产。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|JVM 与 API 36 模拟器|选择成功，等待 15113 毫秒到期|选集成功与 15113 ms 到期分别显示，后者无 408。模拟器另以 450 ms 定时器复现客户端等待超时。|DiagnosticTimelineTest.separateRetriesAndNeverCorrelateSearchByTime、bd-timeout.txt|PASS|
|V-2|JVM 与 API 36 模拟器|仅 D 及 B 与 D 同时存在两版，连续两次同源选集，后一次媒体返回 403，前次回调迟到|单独 D 的操作 2 和 3、组合版 6 和 7 均各有一个候选，首次延迟，后次两轮媒体读取各返回 403。旧响应迟到未记到新操作，候选无 HTTP。|PlaybackDiagnosticsTest、d-copy.txt、bd-copy.txt|PASS|
|V-3|JVM 与 API 36 模拟器|A 超时、B 成功、无关联选集和单独零结果|两次操作的候选、超时和拒绝互不覆盖。独立零结果仍在搜索阶段，缺少关联的记录不按时间推断。|DiagnosticTimelineTest、ready-search.txt、bd-missing.txt|PASS|
|V-4|API 36 模拟器|只输入候选及单独计时样本|候选后延迟响应只显示等待媒体及尚未确认播放，独立计时仍在原有性能记录区域。|bd-direct-wait.txt、bd-settings.xml|PASS|
|V-5|JVM 与 API 36 模拟器|地址路径、查询、头、规则名、异常和正文各放不同标记|分别将哨兵放在来源名、地址、路径、查询、请求头、错误及正文。两版设置界面和实点复制后的内容均无哨兵，能看到匿名源、阶段、耗时与真实 403。|DiagnosticTimelineTest.noPrivateStringsInMemoryOrExport、d-copy.txt、bd-copy.txt|PASS|
|V-6|API 36 模拟器|规则记录与独立性能计时并存|两版点击清空，规则记录均为 0，独立性能入口仍在。临时测试剪贴板已清空。|d-cleared.xml、bd-cleared.xml|PASS|
|V-7|API 36 模拟器|仅执行媒体读取并打开诊断|本机媒体按原 URL 请求，访问设置页没有产生诊断上传。另以独立端口复核直连，自有服务只有显式健康检查一条记录。|d-server.log、bd-server.log、服务端回环对照|PASS|
|V-8|API 36 模拟器|READY 后阻塞首帧，放行后再打开，最后重启进程|测试夹具延后连接播放画面。已 READY 时只有读取，5.5 秒后挂接画面，收到首帧回调后设置页可见已出帧。保留记录直接重启进程，记录为空。|ready-run.log、ready-hold.txt、ready-pass.txt、ready-settings.xml、ready-reboot.txt|PASS|
|V-9|Android JVM|连续 41 条规则事件，清空时旧请求未结束|第 41 条加入后保留 40 条。清空后旧操作返回仍为空，新操作记录正常。|DiagnosticTimelineTest.clearDropsLateResultsAndNewRunsStartEmpty|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|按当前提交核对批准摘要、基线差异和独立复核|PASS|
|合入任务|全部合入前任务已逐项核对|PASS|
|需求追踪|按原始输入与范围表复查每个场景和对应结果，未扩大范围|PASS|
|合规与资源|合规扫描及生命周期检查，未新增公开契约|PASS|
|验证执行|make test-quick 和 make pre-merge 通过，Android JVM、Debug 与 Release 构建通过|PASS|

单独 D 与本地四分支组合版分别走完选集、候选、媒体拒绝、复制与清空。组合版还验证首帧时序。独立版设备回放后补齐切集瞬间过期检查，定向复核及构建通过。合入时需与解析分支保留同一候选入口，和续播分支同时保留媒体标签与诊断编号。回退仅撤销客户端记录和展示，不新增服务端依赖。
