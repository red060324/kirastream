# 验证计划

测试环境：本地 Go 1.22+（`cd services/api && go test -race -count=1 ./...`）与仓库根目录 `make pre-merge`。所有磁盘缓存测试使用 `t.TempDir()` 隔离目录，零外部网络依赖，测试结束自动清理。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|Go 单元测试（`httptest` + `t.TempDir()`）|启用缓存目录，连续两次请求 `/api/v1/img/pic/cover/l/f6/0f/604826_2XWRN.jpg`（上游返回 `200 image/jpeg`、`ETag: "v1"`、固定字节）|两次均返回 `200`、相同 `Content-Type`/`ETag` 与完整字节，且上游 `RoundTrip` 总调用次数严格为 `1`|必测|
|V-1.b|S-1|Go 单元测试（`httptest`）|紧接 `V-1.a` 缓存命中态，携带 `If-None-Match: "v1"` 发第三次请求|返回 `304 Not Modified`、空响应体且上游调用次数仍为 `1`|必测|
|V-2.a|S-2|Go 并发竞态测试（`go test -race`）|10 个并发 goroutine 同时请求同一未缓存合法路径，上游延迟 50ms 返回 `200 image/jpeg`|10 个请求均返回 `200` 且响应体逐字节一致，上游总调用次数严格为 `1`，缓存目录无残留 `.tmp` 临时文件|必测|
|V-2.b|S-2|Go 并发取消测试（`go test -race`）|同 key 并发发起 5 个请求，上游阻塞 60ms 期间主动取消第 1 个请求的 `context`|其余 4 个请求全部返回 `200` 与完整字节，上游总调用次数为 `1`（不因单个客户端断开连坐其他请求）|必测|
|V-3.a|S-3|Go LRU 容量淘汰测试|配置 `maxBytes = 250`，依次写入 A(100B)、B(100B)，再次命中读取 A 刷新访问时间，再写入 C(100B)|写入后磁盘缓存总字节 `<= 250`；再次请求 A 与 C 均命中缓存（不增上游计数），请求 B 触发重新回源（证实冷条目 B 被逐出、热条目 A 保留）|必测|
|V-3.b|S-3|Go TTL 过期测试|配置极短 TTL（如 `60ms`），首次请求落盘后等待 `90ms` 再次请求（上游返回新版字节）|第二次请求重新触发上游拉取（上游计数变为 `2`）并返回新版字节与更新后缓存|必测|
|V-4.a|S-4|Go 异常与内容校验测试|上游依次返回 `404`、`502`、`200 text/html`、超出单图上限（如 `maxEntryBytes + 1`）的流|上游 404/502 返回 `502`；`200 text/html` 与超限流均绝不写入缓存（缓存目录保持 0 条目）|必测|
|V-4.b|S-4|Go 降级与自愈测试|① 将缓存目录设为不可写文件路径或只读权限；② 手动破坏已缓存的元数据 JSON 后再次请求同一封面|两种场景均优雅降级回源上游并返回 `200` 完整封面字节（不 500 报错）；损坏条目在重新回源后自动修复覆盖|必测|
|V-5.a|S-5|Go 既有安全回归测试|启用磁盘缓存下依次请求 `video.mp4`、`pic/..%2F..%2Fetc/passwd`、`r/900/pic/a`|全部返回 `400 INVALID_IMAGE_PATH`，上游调用次数为 `0`，缓存目录无任何文件写入|必测|
|V-5.b|S-5|Go 兼容开关测试 + 仓级门禁|配置空缓存目录或 `maxBytes = 0` 连续两次请求合法封面；在根目录执行 `make pre-merge`|无状态模式下两次均回源（上游计数为 `2`）；`make pre-merge` 全部门禁退出码 `0`|必测|


## 实测结果

Digest: 7bd4abb17c0a295e5dde8b10dc2564c92b35bbde793c7f741ab08e4b359c32ef

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS Go 1.22.12 (`go test -race`)|启用 `t.TempDir()` 缓存连续两次请求 `/api/v1/img/pic/cover/l/f6/0f/604826_2XWRN.jpg` 并重建缓存实例验证重载|首次 `200 MISS` 落盘、二次及重启重载均 `200 HIT` 且字节/Header 完整一致，上游总调用 `1`|`TestImageProxyHandler_DiskCacheHitAndConditional304` PASS (`0.01s`)|PASS|
|V-1.b|macOS Go 1.22.12 (`go test -race`)|命中态携带 `If-None-Match: "v1"` 发第三次请求|返回 `304 Not Modified`、空响应体且上游调用仍为 `1`|`TestImageProxyHandler_DiskCacheHitAndConditional304` PASS (`0.01s`)|PASS|
|V-2.a|macOS Go 1.22.12 (`go test -race`)|10 并发请求同一未缓存路径，上游模拟 50ms 延迟|10 响应均 `200` 且逐字节一致，上游调用严格为 `1`，目录无残留 `.tmp.` 文件|`TestImageProxyHandler_SingleflightConcurrentDedup` PASS (`0.06s`)|PASS|
|V-2.b|macOS Go 1.22.12 (`go test -race`)|5 并发同 key 请求并在上游阻塞期取消第 1 个请求 `context`|其余 4 个并发请求全部 `200` 完整返回，上游总调用 `1`|`TestImageProxyHandler_SingleflightCallerCancelIsolation` PASS (`0.05s`)|PASS|
|V-3.a|macOS Go 1.22.12 (`go test -race`)|`maxBytes=250` 写入 A/B(100B)，命中刷新 A 后写入 C(100B)|缓存总字节 `<= 250`，A 与 C 命中 `HIT`，冷条目 B 被逐出触发 `MISS` 回源|`TestImageProxyHandler_LRUEvictionRespectsHotEntryAndMaxBytes` PASS (`0.02s`)|PASS|
|V-3.b|macOS Go 1.22.12 (`go test -race`)|`ttl=60ms` 首次落盘后等待 `90ms` 再次请求|二次请求回源拿到新版 `v2-image`（上游调用 `2`），三次立即命中刷新缓存|`TestImageProxyHandler_TTLExpirationRefreshesEntry` PASS (`0.11s`)|PASS|
|V-4.a|macOS Go 1.22.12 (`go test -race`)|上游依次返回 `404`、`502`、`200 text/html`、超单图上限 `65B (>64B)`|四类异常均返回 `502` 且缓存目录保持 `0` 文件|`TestImageProxyHandler_RejectsAndNeverCachesErrorsNonImagesOrOversized` PASS (`0.01s`)|PASS|
|V-4.b|macOS Go 1.22.12 (`go test -race`)|① 文件阻塞造成不可写目录；② 手动破坏已缓存 `.meta.json`|不可写目录优雅降级返回 `200`；损坏条目重拉上游返回 `200` 并自动修复后续命中|`TestImageProxyHandler_GracefulDegradationAndCorruptionSelfHeal` PASS (`0.02s`)|PASS|
|V-5.a|macOS Go 1.22.12 (`go test -race`)|缓存启用下请求 `video.mp4`、`pic/..%2F..%2Fetc/passwd`、`r/900/pic/a`|全部返回 `400 INVALID_IMAGE_PATH`，上游调用 `0`，缓存目录 `0` 文件|`TestImageProxyHandler_SecurityAllowlistWithCacheEnabled` PASS (`0.00s`)|PASS|
|V-5.b|macOS Go 1.22.12 + 仓级 `make pre-merge`|空目录/`maxBytes=0` 两次请求；根目录执行 `make pre-merge`|无状态模式两次均 `200 BYPASS`（上游调用 `2`）；`compliance-scan`、`vet-go`、`test-go`、`typecheck`、`test-ts` 全量退出码 `0`|`TestImageProxyHandler_DisabledCachePassesThroughStatelessly` PASS + `make pre-merge` exit 0|PASS|
