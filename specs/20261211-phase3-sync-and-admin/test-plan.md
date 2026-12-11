# Test Plan: Phase 3 — 多端进度乐观锁同步 + AC 无锁热更新 + Web 运营后台

## 1. Go 并发与业务逻辑单测 (`go test -race`)

- `internal/transport/sync_admin_test.go`:
  - 乐观锁首次写入 `version=0 -> 1` 成功；携带过期 `expectedVersion=0` 再次写入返回 `409 Conflict` 且携带最新 `version=1`；
  - 16MB MD5 指纹合法写入与非 32 位十六进制 `400` 拦截；
  - 并发协程一边高频发送弹幕、一边调用 Admin 接口动态增删 AC 敏感词，`-race` 零竞态且新词立即生效。

## 2. Android JVM 单元测试

- `MediaFingerprintCalculatorTest`: 验证不足 16MB 文件与超过 16MB 虚拟输入流的截断 MD5 计算结果与标准值完全一致。

## 3. Web Admin (`apps/admin`) 类型、单测与构建

- `npm run typecheck`、`npm run test`（验证敏感词输入校验与时长格式化工具）及 `npm run build` 全绿。
