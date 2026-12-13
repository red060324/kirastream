# Spec: Phase 4 — Hybrid RAG AI 语义找番 + 弹幕防剧透护盾 + Admin 向量索引看板

- **Spec ID**: `20261211-phase4-ai-rag-and-spoiler-shield`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

为 KiraStream 注入大厂级 **AI 搜索与内容安全能力**，同时做到 **“无 API Key 零成本开箱即用 + 配 Key 一键切换真大模型向量（OpenAI-Compatible / Ollama `bge-m3`）”**：

1. **Go Hybrid RAG 语义找番引擎 (`services/api`)**：
   - `migrations/0004_init_ai_embeddings.{up,down}.sql`：启用 `pgvector` 扩展并建立 `anime_embeddings` 表与 `HNSW` 余弦相似度索引。
   - **双模式 Embedding 适配层**：
     - 未配外部 Key 时自动启用本地中文 Bigram/词频稠密投影向量 + 标签同义词扩展，零费用开箱即用；
     - 配置 `KIRASTREAM_EMBEDDING_URL` + `KIRASTREAM_EMBEDDING_KEY` 时自动切换至 OpenAI-Compatible `/v1/embeddings`（支持豆包/硅基流动/DeepSeek/本地 Ollama `bge-m3`）。
   - **RRF（Reciprocal Rank Fusion）混合检索排序**：融合向量余弦相似度、标签/标题词法命中与 Bangumi 评分加权，返回 Top-K 番剧、匹配度分数及可读推荐理由（`matchedReasons`）。
   - 内置精选高分经典番剧种子语料，并支持由 Admin 一键将最新同步的 Bangumi 番剧重建进向量索引。
2. **Go 双层漏斗弹幕防剧透打标**：
   - 发弹幕时自动运行 L1 剧透特征检测器（如 `剧透`、`漫画党`、`原著里`、`后面会刀`、`其实死了`、`真凶是` 等），自动标记 `isSpoiler = true`。
3. **原生 Android 端 AI 语义找番 + 防剧透护盾 (`apps/android`)**：
   - 搜索页支持切换 **「精确搜索 / AI 语义找番」**，展示匹配度徽章与 AI 推荐理由标签，一键点击进入番剧详情。
   - `PlayerScreen` 新增 **「防剧透护盾」** 开关，开启后实时隐藏所有 `isSpoiler == true` 的历史与实时弹幕。
4. **Web 运营后台 (`apps/admin`)**：
   - 新增 **AI 向量索引状态卡片**（当前 Embedding 模式、已索引番剧数）与 **「一键重建语义索引」** 按钮。

## 2. 非目标 (Non-Goals)

- **不做** OpenGL ES / Vulkan 实时 `Anime4K` 着色器（独立留作图形专项 PR，避免单 PR 过大）。
- **不做** 强制绑定特定付费大模型厂商。

## 3. 验收标准 (Acceptance Criteria)

- **AC-1（Hybrid RAG 语义搜番 API）**：`POST /api/v1/ai/recommend` 接收自然语言描述（如“慢热治愈的奇幻公路冒险番”），通过 RRF 混合检索返回按综合相关性降序排列的番剧及 `matchedReasons`；空输入返回 `400`。
- **AC-2（双模式 Embedding 与 Admin 重建索引）**：`GET /api/v1/admin/ai/index-status` 返回当前向量模式（`local-hybrid` 或 `openai-compatible`）与文档数；`POST /api/v1/admin/ai/reindex` 幂等重建索引并返回耗时与条目数。
- **AC-3（弹幕防剧透自动打标）**：发送含剧透特征的弹幕时，`DanmakuService.Send` 自动标记 `isSpoiler = true`；普通吐槽保持 `false`。
- **AC-4（Android AI 找番与防剧透开关）**：`SearchScreen` 支持 AI 语义搜番并展示匹配度与理由；`PlayerScreen` 开启“防剧透护盾”后 `DanmakuOverlay` 过滤 `isSpoiler` 弹幕（附 JVM 单测）。
- **AC-5（`apps/admin` 向量看板与双 CI 全绿）**：`apps/admin` 可查看索引状态并触发重建；本地 `make pre-merge`、`npm run build` 与云端 `Android Native Gate` 全部通过。
