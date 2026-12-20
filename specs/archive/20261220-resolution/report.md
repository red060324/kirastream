# 实施验收记录

Digest: 1348f1b66dcd16fe8ed86ff433dd76d37d34b3bd9f76088f6d89ff968ce9d6ad

验证代码 `738b4ea`。62 项 JVM 通过。模拟器采用隔离包名和本机 HTTP 服务。设备截图、录屏及原始测试请求仅存本机，未访问用户媒体、上传原始日志或部署生产。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|API 36 模拟器|一条超时，两条成功|三个并发请求中一个超时，另两个各命中 1 条且均能选到第 1 集。详情页另用一个真实 408 对照，另外两源可选并播出画面。|ready-run.log、journey-sources.png、journey-player.png|PASS|
|V-2|JVM 与 API 36 模拟器|第一轮迟到结果晚于第二轮命中|第二轮结果为 current，第一轮延迟返回值为 null，取消向上传递。|ResolutionTest.noStaleSearchOrSwallowedCancellation、ready-run.log|PASS|
|V-3|Android JVM|失败、命中|失败后按原顺序请求次词，保留首败与命中。首词命中时停止后续尝试。|ResolutionTest.preservesIndividualFailuresWithoutDroppingAliasHits|PASS|
|V-4|Android JVM|空空、失败空、空失败、全失败|两次均空才得到纯空，三种含失败的序列均保留失败。无效 JSON 和无效 XPath 与合法空数组区分。保留原改词重搜入口。|ResolutionTest、RuleFailureTest、DetailScreen.searchSingleRule|PASS|
|V-5|JVM 与 API 36 模拟器|立即空返回、本地超时、真实 HTTP 408 分别注入|本地立即无候选、空页等待到期各自显示未取得地址和等待超时。真实 408 来自规则请求。|b-missing.txt、b-timeout.txt、RuleFailureTest、journey.log|PASS|
|V-6|API 36 模拟器|直连、参数解出和页面捕获各阻塞媒体再放行|三条路径分别取得直接、参数和页面候选。延迟期间均为本地候选，媒体放行后才记录出帧。设置页与复制共用结果，组合版实点复制验证。|b-direct-wait.txt、b-query-wait.txt、b-page-wait.txt、bd-copy.txt|PASS|
|V-7|API 36 模拟器|403、无法解析的容器、成功回退、失败耗尽|403 经同集回退后可出帧。无效容器触发原 HLS 回退，耗尽后可见重试按钮。原集与线路不变。|b-retry.txt、b-corrupt.txt、b-corrupt.png|PASS|
|V-8|API 36 模拟器|两段均为三秒且能出帧|绿色图形和带 ERROR 字样的紫色样片都显示 00:03，并正常出帧和结束，仍在第 1 集。|b-aqua.png、b-lime.png、b-run.log|PASS|
|V-9|Android JVM|取消旧操作并挂接新操作，分别在新操作等待中及正常完成后向三个桥入口注入旧回调|旧页面取消后，在新页面等待和已完成时分别触发三个桥入口。新结果始终来自当前页面。最终再核对集数、线路及重试序号。|ResolutionTest.callbacksCannotMoveFromOldPageToNewSelection、PlayerScreen.stillSelected|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|按当前提交核对批准摘要、基线差异和独立复核|PASS|
|合入任务|全部合入前任务已逐项核对|PASS|
|需求追踪|按原始输入与范围表复查每个场景和对应结果，未扩大范围|PASS|
|合规与资源|合规扫描及生命周期检查，未新增公开契约|PASS|
|验证执行|make test-quick 和 make pre-merge 通过，Android JVM、Debug 与 Release 构建通过|PASS|

测试页、自有静音媒体和模拟上游均在本机。独立版设备回放后补齐与组合版一致的选集校验，定向复审及全部构建通过。原始现场只证明获取到候选，无法还原三秒画面的来源。未增加时长规则或自动换源。与客户端诊断分支合并时仅保留一个带操作标识的记录入口，避免重复。
