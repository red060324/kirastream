# Tasks: Phase 4 — Hybrid RAG AI 语义找番 + 弹幕防剧透护盾

## 1. 契约与 pgvector 迁移

- [x] `[PRE_MERGE]` **T1.1**: 新增 `services/api/migrations/0004_init_ai_embeddings.{up,down}.sql`（`pgvector` + `HNSW` 索引）
- [x] `[PRE_MERGE]` **T1.2**: 更新 `packages/shared-types/src/index.ts`（AI 推荐请求/响应与向量索引状态 DTO）

## 2. Go Hybrid RAG 与防剧透打标

- [x] `[PRE_MERGE]` **T2.1**: 实现 `internal/pkg/spoiler/detector.go`（L1 剧透检测器）并集成至 `DanmakuService.Send` 与单测
- [x] `[PRE_MERGE]` **T2.2**: 实现 `internal/pkg/rag/embedder.go`（`LocalHashedEmbedder` + `OpenAICompatibleEmbedder`）与 `hybrid_index.go`（RRF 混合检索引擎 + 经典番剧种子语料）
- [x] `[PRE_MERGE]` **T2.3**: 实现 `internal/service/ai_service.go`、`internal/transport/ai_handler.go`，接入 `cmd/server/main.go` 并编写 `-race` 单测与 `BenchmarkHybridSearch`

## 3. Android AI 找番与防剧透护盾

- [x] `[PRE_MERGE]` **T3.1**: 实现 `AiApi.kt`、`AiRepositoryImpl.kt` 并在 `SearchScreen` / `SearchViewModel` 增加「AI 语义找番」模式与推荐理由展示
- [x] `[PRE_MERGE]` **T3.2**: 在 `PlayerScreen` / `DanmakuOverlay` 增加「防剧透护盾」开关及 `DanmakuTrackScheduler` 过滤逻辑单测

## 4. Web Admin 向量索引看板与全量门禁

- [x] `[PRE_MERGE]` **T4.1**: 在 `apps/admin` 增加 AI 向量索引模式/条目数监控与一键重建索引按钮
- [x] `[PRE_MERGE]` **T4.2**: 跑通 `make pre-merge`、`make bench-go`、`npm run build`，产出 `report.md` 并发起 PR #5 验证双 CI 全绿
