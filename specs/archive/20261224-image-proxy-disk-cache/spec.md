# 为自有 API 封面代理 `/api/v1/img/` 增加受控本地磁盘缓存

Format: 2
Spec ID: 20261224-image-proxy-disk-cache
Tier: Lite
Status: IMPLEMENTED
Branch: feat/image-proxy-disk-cache
Base: 3b84c95dc49532ceec76176c8074d85791287e5c

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|用户确认采用方案 A（在 `kirastream-api` 为 `/api/v1/img/` 增加受控本地磁盘缓存，不走香港 FC 计流量费）并明确指令：“你来做kira的”|当前会话 2026-12-24 13:11|
|F-1|现状|`services/api` 仅处理公开元数据与公开 Bangumi 封面，严禁代理任何第三方视频流；后端保持清晰分层与资源边界，不引入未决 TTL 的 Redis Key|AGENTS.md 第 1、3 节|
|F-2|现状|`ImageProxyHandler` 目前为纯无状态透传，杭州 ECS 经 Cloudflare 拉单张封面实测耗时约 2.46s；ECS 已挂载持久化卷 `kirastream_api_data:/data`（`KIRASTREAM_DATA_DIR=/data`）且剩余磁盘 > 28GB|`services/api/internal/transport/image_proxy_handler.go`、`deploy/docker-compose.ecs.yml`|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|为 `services/api` 的 `GET /api/v1/img/{path...}` 增加基于 `KIRASTREAM_DATA_DIR/img-cache` 的本地磁盘缓存（默认上限 `500MB`、30 天 TTL，可通过环境变量覆盖），仅缓存 `HTTP 200` 且 `Content-Type` 为 `image/*` 且 `<= 10MB` 的合法封面，采用临时文件原子写并通过 `singleflight` 合并并发回源|U-1|每次拉封面仍需跨国回源 Cloudflare（约 2.4s），无法实现杭州 ECS 本地 30~50ms 命中与并发防击穿|无更小替代；纯内存缓存会挤压 256MB 容器内存上限且重启即失效|无|
|I-2|REQUIRED|缓存容量与过期受控管理：命中时刷新访问时间戳（mtime）并支持 `If-None-Match` 返回 `304 Not Modified`；写入超限时自动按最久未访问（LRU）淘汰旧条目直至总字节数不超上限；命中过期条目自动重新回源刷新；缓存目录未配置或不可写时优雅降级为无状态透传不阻塞出图|I-1 I-3|无容量上限与 LRU 回收会长期写满 ECS 40GB 磁盘；目录异常若直接报错会导致全站封面挂掉|仅靠 TTL 不限总量仍可能被突发扫描写满磁盘|无|
|I-3|EXISTING|保持既有 `/api/v1/img/{path...}` 路由、安全路径白名单（仅允许 `pic/` 及 `r/400/`、`r/800/` 前缀，拒绝 `..`/非封面路径并返回 `400 INVALID_IMAGE_PATH`）、`10MB` 单图保护、不缓存 4xx/5xx 错误响应，以及 Android/Desktop 客户端与 OpenAPI 契约零变更|F-1 F-2|破坏白名单或缓存错误响应会引发 SSRF/目录穿越或全站长期裂图|无更小替代，安全与既有行为为底线|无|

## 现场与判断

当前 `services/api/internal/transport/image_proxy_handler.go` 对 `GET /api/v1/img/{path...}` 采用无状态透传：每次请求均从杭州 ECS 回源 `https://proxy.redverse.top/img/<path>`。2026-12-24 实测杭州 ECS 经 `https://kira.redverse.top/api/v1/img/pic/cover/l/13/c5/400602_ZI8Y9.jpg` 拉单张封面耗时 `2.46s`。与此同时，ECS 容器已挂载持久化数据卷 `kirastream_api_data:/data`（环境变量 `KIRASTREAM_DATA_DIR=/data`），且 ECS 磁盘可用空间 > 21 GB、容器内存上限 256 MiB（当前实占 13.9 MiB）。

**确认事实**：
1. 封面路径已经通过 `isAllowedBangumiCoverPath` 严格收敛到公开 Bangumi 封面；
2. 仓库已有泛型 `internal/pkg/singleflight.Group[T]` 可直接复用防止并发穿透；
3. `kirastream-api` 的 `/data` 卷已持久化，无需改动 `deploy/docker-compose.ecs.yml` 即可落盘缓存。

**风险与边界**：
- 本地磁盘缓存必须使用原子写（写临时文件后 `os.Rename`），防止并发请求读到半截损坏图片；
- `singleflight` 合并回源时不得绑定单个客户端随时取消的 `r.Context()`，应使用受控独立超时（如 15s）确保同一 key 的其他等待方不被单个断连拖垮；
- 若上游返回非 `image/*`（如代理错误 HTML 页）或超 `10MB` 截断体，必须拒绝写入缓存。

## 产品结果

- **用户感知**：Android / Desktop 客户端无需任何升级或改动，首次有人访问过的 Bangumi 番剧封面会被杭州 ECS 本地持久化缓存，后续任意设备/重装/清端侧缓存再次加载同一封面直接由杭州 ECS SSD 毫秒级返回，不再反复等待跨国回源。
- **失败恢复**：当磁盘不可写、缓存文件损坏或未配置 `KIRASTREAM_DATA_DIR` 时，自动降级为原无状态透传逻辑，绝不阻断封面加载；当上游报错（404/502/超时）时返回 502 且绝不把错误落盘污染缓存。
- **保留行为**：`/api/v1/img/{path...}` 路由、请求头与响应头（`Content-Type`、`ETag`、`Cache-Control`）、非法路径 `400 INVALID_IMAGE_PATH` 校验与 `10MB` 上限均与改前完全一致。

## 改动边界与选择

- **目标**：在 `services/api` 为 `ImageProxyHandler` 增加受控磁盘缓存（默认 `KIRASTREAM_DATA_DIR/img-cache`、上限 `500MB`、30 天 TTL，可经 `KIRASTREAM_IMAGE_CACHE_MAX_BYTES`、`KIRASTREAM_IMAGE_CACHE_TTL` 配置）+ `singleflight` 并发回源合并 + LRU 容量淘汰 + `If-None-Match` 304 支持。
- **非目标**：不改动 Android/Desktop 客户端、不新增或修改 Redis Key、不改动 `deploy/docker-compose.ecs.yml` / `Caddyfile`、不把图片上游切到香港 FC、不改动小蓝盒仓库。
- **方案取舍**：
  - 放弃在 Caddy 网关加缓存插件（需自编译非标镜像且挤压 64MB 网关内存）；
  - 放弃把图片切香港 FC（无 ECS 缓存时多人使用会产生按 GB 计费的公网流量费）；
  - 采用 Go 后端本地磁盘缓存，零额外组件、0 流量费、硬上限可控且可随时通过将 `KIRASTREAM_IMAGE_CACHE_MAX_BYTES=0` 或回滚单一提交秒级关闭回退。
- **资源与并发说明**：不引入常驻后台 Goroutine（LRU 裁剪在写入路径受互斥锁同步完成，单次仅扫描小目录元数据，进程退出零泄漏）。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|diagnostics.image-proxy-cache|自有 API 的 `GET /api/v1/img/{path...}` 在配置有效数据目录时启用受控本地磁盘缓存（默认 `500MB` 上限、30 天 TTL，支持环境变量覆盖与 `0` 关闭），通过 `singleflight` 合并同一封面的并发回源，仅以原子写缓存 `HTTP 200` 且 `Content-Type` 为 `image/*` 且体积 `<= 10MB` 的公开封面，命中时刷新 LRU 访问时间并支持 `If-None-Match` 返回 `304`，写入超限时自动淘汰最久未访问条目确保磁盘占用不超上限，过期后重新回源刷新；目录未配置、不可写或文件损坏时优雅降级为原无状态透传，且严格保留既有路径白名单（非法路径 `400`）与不缓存上游错误响应的安全边界|I-1 I-2 I-3|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|已配置有效缓存目录与上限，上游对合法封面返回 `200 image/jpeg` 与 `ETag`|连续两次请求同一合法封面路径，随后携带相同 `If-None-Match` 发第三次请求|首次回源落盘返回 `200` 与完整字节，二次直接命中本地缓存返回相同字节/`Content-Type`/`ETag` 且上游总请求数为 `1`，三次返回 `304 Not Modified` 且仍不回源|
|S-2|AC-1|边界|缓存为空，上游模拟 50ms 延迟返回 `200 image/jpeg`|10 个并发客户端同时请求同一封面路径（其中 1 个中途取消请求）|通过 `singleflight` 仅触发 `1` 次上游请求，其余未取消客户端均收到完整 `200` 封面字节且磁盘文件原子写入无损坏|
|S-3|AC-1|边界|配置较小容量上限（如 `maxBytes = 250`）或较短 TTL（如 `100ms`）|依次请求 3 张各 100 字节的封面并再次访问第 1 张后再写第 3 张；另等待条目超过 TTL 后再次请求|超限时淘汰最久未访问条目（第 2 张被逐出、刚访问过的第 1 张与新写入的第 3 张保留），总缓存字节严格 `<= maxBytes`；TTL 过期后重新回源并刷新缓存|
|S-4|AC-1|失败|上游分别返回 `404`、`502`、`200 text/html`、超过 `10MB`（或测试上限）的响应体；另构造只读/不可写缓存目录或损坏的本地缓存元数据文件|依次发起合法封面请求|上游错误、非 `image/*` 与超限响应均绝不写入缓存；只读目录与损坏缓存条目均不报错阻断，优雅降级为透传上游返回 `200`|
|S-5|AC-1|保留|已启用磁盘缓存或 `KIRASTREAM_DATA_DIR` 为空|请求非法路径（`video.mp4`、`pic/../etc/passwd`、`r/900/pic/a`）；在空目录模式下连续请求合法封面两次|非法路径全部返回 `400 INVALID_IMAGE_PATH` 且不访问上游、不写磁盘；空目录模式下保持原有无状态透传（两次均回源上游）|

## 自审反例

1. **反例 A（只靠 `io.Write` 直接覆盖目标文件而不用原子 `Rename`）**：普通串行命中测试可通过，但并发读会在写入中途读到截断字节；`V-2.a` 在 `-race` 下 10 并发请求并逐字节校验响应体与缓存文件完整性，同时测试无残留 `.tmp` 文件。
2. **反例 B（`singleflight` 复用首请求的 `r.Context()`）**：正常并发全通过，但一旦第一个发起方中途断开，其余 9 个等待方全跟着失败 502；`V-2.b` 专门在并发组中取消第一个请求，断言其余请求依然成功拿到 `200` 与完整字节且上游仅调用 1 次。
3. **反例 C（只校验 HTTP 200 不校验 `Content-Type: image/*` 或不限单图最大字节）**：如果上游代理返回 200 HTML 拦截页或超限流，会被缓存 30 天导致长期裂图；`V-4.a` 专门注入 `200 text/html` 与超上限响应体，断言磁盘缓存条目数为 0。
4. **反例 D（LRU 只按创建时间不刷新命中时间，或删除逻辑漏算元数据字节/不回落上限）**：先写入 A、B，命中一次 A 再写入 C，错误实现会误删热图 A；`V-3.a` 专门验证热图 A 保留、冷图 B 被逐出且总字节数 `<= maxBytes`。
