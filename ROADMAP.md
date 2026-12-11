# KiraStream 产品与多端演进路线图 (ROADMAP)

本路线图采用 **“先核心闭环（Now），后横向多端拓展（Later）”** 策略：先将共享云端后端、主力原生安卓客户端与运营治理后台打磨成熟，再无缝扩展至其他终端，避免多线并行导致烂尾。

---

## 第一梯队：当前主攻（Now — 核心成熟闭环）

### 1. Go 云端共享后端 (`services/api`)
- [x] **Phase 1**：Bangumi 每日新番放送表、详情分集、搜索、Singleflight 防击穿缓存与优雅降级
- [x] **Phase 2**：自研高并发弹幕引擎（3 分钟分桶、WebSocket 剧集房间广播、AC 自动机敏感词过滤、高能波浪曲线、压测 Seeder）
- [x] **Phase 3**：多端观看进度乐观锁接力同步、16MB 文件指纹映射、AC 词库 `atomic.Pointer` 无锁热更新与运营统计接口
- [x] **Phase 4**：Hybrid RAG 语义找番（双模式 `LocalHashedEmbedder` + OpenAI-Compatible/Ollama `bge-m3` + `pgvector` HNSW 迁移 + RRF 融合排序）与弹幕防剧透自动打标

### 2. 原生 Android 客户端 (`apps/android` — Kotlin + Jetpack Compose + Media3)
- [x] **Phase 1**：Jetpack Compose 暗色流媒体 UI（每日放送时间表、搜索、番剧详情）+ Media3 (ExoPlayer) 基础硬解播放闭环
- [x] **Phase 2**：WebDAV / 本地 SAF 直连播放 + 120Hz 防碰撞自研弹幕画布与高能波浪条 + 原生画中画（PiP）
- [x] **Phase 3**：云端进度自动续播 + 10 秒乐观锁上报 + 恒定内存 16MB MD5 指纹计算器
- [x] **Phase 4**：AI 语义找番模式（展示匹配度与推荐理由）+ 播放器「防剧透护盾」一键过滤
- [ ] **Phase 5 (图形进阶)**：OpenGL ES / Vulkan 实时 `Anime4K` 超分着色器

### 3. Web 后台管理系统 (`apps/admin` — React 19 + TypeScript)
- [x] **Phase 3**：实时大盘监控（活跃房间/WS连接/弹幕数）、一键触发 Bangumi 同步、AC 敏感词无锁热更新管理面板、多端同步流水表
- [x] **Phase 4**：AI 语义向量索引状态监控（模式/模型/条目数）与一键重建触发

---

## 第二梯队：预留拓展（Later — 核心成熟后按需推进）

以下目录均已在 Monorepo 中预留，未来直接复用同一套 `services/api` 与 `docs/api/openapi.yaml`：

- **`apps/desktop`**（Electron + React 19 桌面端）：已具备 Phase 1 基础种子，待后端与安卓成熟后补齐 `HTTP 206 Range` 代理、WebGL2 `Anime4K` 分屏超分与 `OffscreenCanvas` 弹幕。
- **`apps/web`**（面向用户的纯 Web 网页版）：零安装浏览器访问的新番发现与轻播放器站点。
- **`apps/ios`**（原生 iOS — Swift + SwiftUI + AVFoundation + Metal）：对标 Android 版的苹果生态原生体验。
