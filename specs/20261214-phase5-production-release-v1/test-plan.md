# Test Plan: Phase 5 — v1.0 公开发版生产化

## 1. Go 并发与持久化单测 (`go test -race`)

- `internal/transport/ratelimit_test.go`:
  - 同一 IP 连续突发请求超过桶容量时返回 `429 Too Many Requests` 与 `Retry-After`；
  - 不同 IP 相互独立不误杀；并发请求下 `-race` 零竞态。
- `internal/repository/snapshot_test.go`:
  - 写入弹幕/进度快照到 `t.TempDir()`，新建空 Store 从磁盘重载后数据 100% 一致。

## 2. Android Release R8 与单测验证

- Android JVM 单测覆盖 `ProfileIdGenerator` 格式校验与服务器地址归一化；
- GitHub Actions `android-gate` 运行 `gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`，确保开启 R8 混淆与资源压缩后编译打包零报错。

## 3. 全仓门禁

- `make pre-merge` 与 `npm run build` 退出码 `0`。
