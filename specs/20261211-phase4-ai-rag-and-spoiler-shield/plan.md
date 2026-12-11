# Technical Plan: Phase 4 — Hybrid RAG AI 语义找番 + 弹幕防剧透护盾

## 1. 架构与算法设计

### 1.1 Go Hybrid RAG 检索引擎 (`services/api/internal/pkg/rag/` & `service/ai_service.go`)
- **Embedding 接口抽象 (`Embedder`)**：
  - `LocalHashedEmbedder`（默认零依赖）：将中文字符 Bi-gram、英文词元与同义词簇（如 `治愈/温馨/轻松/不刀`、`热血/战斗/经费燃烧`、`悬疑/智斗/烧脑/反转`）映射至固定 256 维 L2 归一化向量，保证余弦相似度在 `[0, 1]` 区间且计算在微秒级。
  - `OpenAICompatibleEmbedder`：通过环境变量 `KIRASTREAM_EMBEDDING_URL` + `KIRASTREAM_EMBEDDING_KEY` + `KIRASTREAM_EMBEDDING_MODEL` 启用，自动调用标准 `/v1/embeddings`。
- **RRF（Reciprocal Rank Fusion）混合排序**：
  - 路 1（语义向量召回）：计算查询向量与库内所有文档向量的余弦相似度并排序得排名 $r_{\text{vec}}$；
  - 路 2（词法与标签召回）：计算标题、标签与简介的关键词命中权重并排序得排名 $r_{\text{lex}}$；
  - 融合得分：$\text{RRF}(d) = \frac{1}{60 + r_{\text{vec}}(d)} + \frac{1}{60 + r_{\text{lex}}(d)} + 0.001 \times \text{rating}(d)$。
- **弹幕剧透分类器 (`internal/pkg/spoiler/detector.go`)**：
  - 高信噪比中英文剧透模式检测，零额外外部依赖、微秒级打标 `isSpoiler = true`。

### 1.2 SQL Migration (`0004_init_ai_embeddings.{up,down}.sql`)
- `CREATE EXTENSION IF NOT EXISTS vector;`
- `anime_embeddings(bgm_id PRIMARY KEY, document_text, embedding vector(1536), model_name, updated_at)` + `USING hnsw (embedding vector_cosine_ops)`。

### 1.3 Native Android (`apps/android`)
- `data/remote/AiApi.kt` & `AiRepositoryImpl.kt`：调用 `POST /api/v1/ai/recommend`。
- `SearchScreen.kt` & `SearchViewModel.kt`：顶部增加「精确搜索 / AI 语义找番」模式切换 Chip，AI 模式下展示匹配度百分比与 `matchedReasons` 标签。
- `PlayerScreen.kt` & `DanmakuOverlay.kt`：新增 `hideSpoilers: Boolean` 状态与 FilterChip 开关，开启时在渲染层跳过 `entry.item.isSpoiler == true`。

### 1.4 Web Admin (`apps/admin`)
- 接入 `GET /api/v1/admin/ai/index-status` 与 `POST /api/v1/admin/ai/reindex`，展示当前 Embedding 引擎模式、已索引条目数与一键重建按钮。

## 2. 需求追溯矩阵

| 验收项 | 涉及模块 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `internal/pkg/rag/*`, `internal/service/ai_service.go`, `internal/transport/ai_handler.go` | `go test -race` + `BenchmarkHybridSearch` |
| `AC-2` | `internal/transport/ai_handler.go`, `migrations/0004_*` | `go test -race` |
| `AC-3` | `internal/pkg/spoiler/detector.go`, `internal/service/danmaku_service.go` | `go test -race` |
| `AC-4` | `apps/android/.../SearchScreen.kt`, `PlayerScreen.kt`, `DanmakuTrackScheduler.kt` | Android JVM 单测 + GitHub Actions `android-gate` |
| `AC-5` | `apps/admin/src/App.tsx`, `adminApi.ts` | `make pre-merge` + `npm run build` |
