# Test Plan: Phase 2 — Go 自研高并发弹幕引擎 + Android 120Hz 弹幕画布与 WebDAV 播放

## 1. Go 单元测试与并发压测 (`go test -race` & `go test -bench`)

- `internal/pkg/acfilter/ac_test.go`:
  - 覆盖多关键词重叠匹配、Unicode 中文违禁词脱敏、空词典边界；
  - `BenchmarkACFilter` 记录单次匹配纳秒耗时与内存分配（`allocs/op`）。
- `internal/service/danmaku_service_test.go`:
  - 覆盖合法弹幕分桶计算、空/超长内容返回 `ErrInvalidParam`、违禁词自动脱敏、高能波浪曲线聚合准确性；
  - `BenchmarkDanmakuBucketQuery` 验证万级弹幕下分桶检索延迟。
- `internal/transport/danmaku_hub_test.go`:
  - 多协程并发加入房间、广播弹幕、慢客户端剔除与优雅退出（`-race` 零竞态）。

## 2. Android JVM 单元测试 (`gradle :app:testDebugUnitTest`)

- `DanmakuTrackSchedulerTest`:
  - 验证多条同时间滚动弹幕自动分配不同轨道不重叠；
  - 验证顶部/底部弹幕按生命周期占位与回收；
  - 验证轨道满载时的优雅丢弃策略。
- `MediaSourceResolverTest`:
  - 验证 WebDAV Basic Auth Base64 Header 构造正确性；
  - 验证合法 `https://` / `http://` / `content://` 与非法 URI 拦截。

## 3. 全仓门禁与云端 CI

- 本地运行 `make pre-merge` 与 `make bench-go`；
- 本地/云端运行 Android `:app:testDebugUnitTest :app:assembleDebug` 确认双绿。
