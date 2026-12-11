# Test Plan: Phase 4 — Hybrid RAG AI 语义找番 + 弹幕防剧透护盾

## 1. Go 单测与性能基准 (`go test -race` & `make bench-go`)

- `internal/pkg/spoiler/detector_test.go`: 验证典型中文剧透词命中与普通吐槽不误伤。
- `internal/service/ai_service_test.go`:
  - 输入“治愈慢热的奇幻精灵公路旅行番”命中《葬送的芙莉莲》并排在 Top-3；
  - 输入“轻音乐女子乐队搞笑日常”命中《孤独摇滚》并排在 Top-3；
  - 验证空输入返回 `domain.ErrInvalidParam`；
  - `BenchmarkHybridSearch` 测量 RRF 混合检索纳秒延迟。
- `internal/transport/ai_handler_test.go`: 验证 `/api/v1/ai/recommend`、`/api/v1/admin/ai/index-status` 与 `/api/v1/admin/ai/reindex` 状态码与 JSON 结构。

## 2. Android JVM 单测 & Web Admin 验证

- `DanmakuTrackSchedulerTest` 新增防剧透过滤断言；
- `make pre-merge` + `npm run build` + GitHub Actions `android-gate` 全绿。
