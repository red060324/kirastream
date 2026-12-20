# E · 自有服务如何区分无流量和缺少记录

Kind: architecture
Risk: high
Branch: fix/api-observability
Base: f9058969263e9a85cb1bbae2f01337fc578a8114

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你直接查服务器日志什么的不行吗？？|续播问题追问|
|U-2|目标|服务端居然看不到具体日志就很离谱|解析反馈中的服务端问题|
|U-3|限制|不要服务器图片缓存，坚决不做|此前明确要求|
|F-1|现状|自有服务仅处理自身请求，不能代取媒体，已有两个 WebSocket 升级入口|AGENTS.md 第 1 节及 E-5、E-6|

## 用户现场与调查范围

用户此前要求直接查服务器。复查既有排查窗口与请求入口，不重启、不修改生产环境。手机到第三方的请求不经自有服务器。

对照基线 af3e4d6 与 v1.5.11，Android 生产源码和 services/api 无差异。时间沿用最初排查记录。此次复查源码、Git 历史及已有证据，不重放真实用户视频请求。下文没有修复后测试数据。

## 核查依据

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|附件|evidence/incident.txt|历史 ECS 排查|对照 03:30–03:34 容器记录|API 没有对应输出，不能据此判断请求是否成功|
|E-2|源码|services/api/cmd/server/main.go#L259-L277|Base|检查 HTTP 入口|CORS 包裹限流与路由|
|E-3|源码|services/api/internal/transport/catalog_handler.go#L198-L209|Base|检查预检|OPTIONS 在外层返回|
|E-4|源码|services/api/internal/transport/ratelimit.go#L84-L100|Base|查看 429|限流可在 mux 前返回|
|E-5|源码|services/api/internal/transport/danmaku_hub.go#L211-L221|Base|检查弹幕握手|升级时无附加响应头|
|E-6|源码|services/api/internal/transport/watch_party_hub.go#L526-L535|Base|检查房间握手|升级时无附加响应头|
|E-7|源码|services/api/internal/repository/redis_cache.go#L27-L39|Base|检查目录 Redis|异常和未命中均可转向本地|

## 结论与反证

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|仅包 mux 会漏预检和限流|E-2 E-3 E-4|在最外层注入预检和 429 逐一查记录|是|
|R-2|已验证|两个升级入口绕开普通响应写入，缓存回退意味着成功状态不能证明依赖健康|E-5 E-6 E-7|真实环回握手核对升级能力，不从请求状态推断缓存状态|是|
|R-3|未知|窗口内是否收到客户端对应的自有请求|E-1|历史无法补录，后续用受控请求交叉核对|否|

## 选择和退出路径

仅扩大容器日志容量不能生成请求语义。先覆盖自有 HTTP 入口，输出有上下文的完成或失败事件到已有日志出口。保持现有错误、刷新和升级语义，按已知错误类别定位。不能从一次成功响应倒推每个依赖都健康。无需建立客户端上报或独立日志平台。
