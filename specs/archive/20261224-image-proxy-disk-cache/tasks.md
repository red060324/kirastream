# 范围与交付物

- [x] [PRE_MERGE] T-1 AC-1 在 `services/api/internal/transport/` 新增受控封面磁盘缓存组件（原子写、元数据结构、TTL 校验、LRU 容量淘汰、单图上限与 `image/*` 校验、损坏条目自愈），并在 `ImageProxyHandler` 接入 `singleflight` 并发回源合并与 `If-None-Match` 304 支持（含未配置/不可写目录优雅降级）
- [x] [PRE_MERGE] T-2 AC-1 在 `services/api/cmd/server/main.go` 将 `KIRASTREAM_DATA_DIR/img-cache` 及可选环境变量 `KIRASTREAM_IMAGE_CACHE_MAX_BYTES`（默认 `500MB`、`0` 关闭）、`KIRASTREAM_IMAGE_CACHE_TTL`（默认 30 天）注入 `ImageProxyHandler`，保持既有无参数调用兼容
- [x] [PRE_MERGE] T-3 AC-1 补齐 `services/api/internal/transport/image_proxy_handler_test.go` 全部单元与并发竞态测试（覆盖 `V-1.a`~`V-5.b`），并运行 `go test -race ./...` 与 `make pre-merge` 验证通过
