# 实施验收记录

Digest: 11ec6953bfbc1433f9e17b59c9ba006c5c9eed41b1988623ad023cff140a5103

验证代码 `162b93f`。复核中修正超限请求连接关闭行为、进度冲突分类及响应写中断。新增回归用例后五轮竞态测试通过，独立复审通过。没有生产部署。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|Go 1.22 及 HTTP 环回|两个并发请求响应先后颠倒|环回慢请求先进入，快请求先返回 200，慢请求返回 202。模板、方法、时间、耗时和不同请求标识均符合预期|TestAccessLogRequests|PASS|
|V-2|Go 1.22 及 HTTP 环回|分别触发真实 400、404、503 和未知错误|400、404、503、500 保持原分类。环回 PUT 进度接口连续传 expectedVersion=0，返回 200、409，冲突正文保留版本 1 和原设备。日志记 VERSION_CONFLICT，无 latest 或用户和设备哨兵|TestAccessLogDomainAndCancellation、TestAccessLogProgressConflict|PASS|
|V-3|Go 1.22 及 HTTP 环回|OPTIONS 及超过既有限额的请求|预检 204、业务 503、限流 429 均记录一次，CORS 和 Retry-After=1 保留|TestAccessLogPrivacyAndShortCircuits|PASS|
|V-4|Go 1.22 及 HTTP 环回|弹幕、一起看各连接并按原协议收发一次|两个弹幕客户端均收到 room_stats，甲发送 seek 42000，乙收到完整 sync_state。一起看收到 room_state 后发送 chat 并收到 demo 的 hello。各连接在首帧时已有唯一 101 upgraded，关闭并等待处理器结束后无补记|TestAccessLogWebSockets 的两项 exchange|PASS|
|V-5|Go 1.22 及 HTTP 环回|两个入口分别拒绝非法握手|两个入口都以缺少升级头的真实 HTTP/1.1 GET 访问，记录开关前后均为 400，响应头和正文相同。每个入口只记一次 400 upgrade_failed|TestAccessLogWebSockets 的两项 invalid|PASS|
|V-6|Go 1.22 及 HTTP 环回|路径变量、查询、头、Cookie、异常、正文及外部传入标识带不同标记|请求参数、头、Cookie、正文、外部标识、错误文本哨兵均未出现。未知路径和两个路径清理重定向逐条精确匹配 unmatched|TestAccessLogPrivacyAndShortCircuits|PASS|
|V-7|Android API 36 模拟器与隔离回环|仅设备访问本地模拟媒体，再发一条自有对照请求|沿用原模拟器验证，本轮仅核对留档。一条媒体请求和一条独立 /healthz 200，自有日志仅后一条|本报告的独立双端对照|PASS|
|V-8|Go 1.22 及 HTTP 环回|取消未写响应的请求、模拟输出返回错误|取消前未写响应不填状态，已发 201 后取消保留状态。日志写失败不影响正常响应。已发 201 后响应 Write 返回原始 0 和 io.ErrClosedPipe，记录 201 aborted，未记录错误文本|TestAccessLogDomainAndCancellation、TestAccessLogWriterContract、TestAccessLogResponseWriteFailure|PASS|
|V-9|Go 1.22 及 HTTP 环回|接管成功后阻断握手写入|两个入口接管连接后注入写失败，每次只记一次 upgrade_failed，状态留空|TestAccessLogWebSockets 的两项 write_failure|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|按当前提交核对批准摘要、基线差异和独立复核|PASS|
|合入任务|全部合入前任务已逐项核对|PASS|
|需求追踪|按原始输入与范围表复查每个场景和对应结果，未扩大范围|PASS|
|合规与资源|合规扫描及生命周期检查，未新增公开契约|PASS|
|验证执行|make test-quick 和 make pre-merge 通过，含 Go 竞态检测和真实回环|PASS|

## 独立双端对照

模拟器通过不同的本机回环端口分别访问测试媒体服务和自有处理链。先取 95,737 字节样片，字节内容一致，API 输出为空。再 GET /healthz，输出单条完成记录，状态 200，耗时 0.198 ms。对照完成后关闭服务并撤销映射。该对照使用初版记录器，后续修正仅涉及错误与中断分支。

## 重查和回退

从 services/api 下运行 `go test -race -count=5 -run TestAccessLog ./internal/transport`。macOS 按仓库 Makefile 加 `-ldflags=-linkmode=external`。本地可执行 `jq -R 'fromjson? | select(.route=="/api/v1/catalog/calendar" and .code=="UPSTREAM_UNAVAILABLE")' api.log`，再按时间和 request_id 对照请求结果。没有输出须检查时区、实例、轮转及路由。日志不能还原上线前缺失的请求。

回退时一并撤销中间件接线与两处握手记录，核对超限请求、正常响应及两种连接行为。未变更数据库、接口、发布设置或诊断上传。
