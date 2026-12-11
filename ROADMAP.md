# KiraStream 产品与多端演进路线图 (ROADMAP)

本路线图采用 **“先核心闭环（Now），后横向多端拓展（Later）”** 策略：先将共享云端后端、主力原生安卓客户端与运营治理后台打磨成熟，再无缝扩展至其他终端，避免多线并行导致烂尾。

---

## 第一梯队：当前主攻（Now — 核心成熟闭环）

### 1. Go 云端共享后端 (`services/api`)
- [x] **Phase 1**：Bangumi 每日新番放送表、详情分集、搜索、Singleflight 防击穿缓存与优雅降级
- [ ] **Phase 2**：PostgreSQL/Redis 持久化接入 + 自研高并发弹幕引擎（时间分桶、WebSocket 剧集房间广播、AC 自动机敏感词过滤、高能波浪曲线、压测 Seeder）
- [ ] **Phase 3**：多端观看进度接力同步（乐观锁 + WebSocket Handoff）与 16MB 文件指纹自动识番
- [ ] **Phase 4**：`pgvector` AI 自然语言语义找番（RAG）与弹幕防剧透打标

### 2. 原生 Android 客户端 (`apps/android` — Kotlin + Jetpack Compose + Media3)
- [ ] **Phase 1 (当前进行中)**：Jetpack Compose 暗色流媒体 UI（每日放送时间表、搜索、番剧详情）+ Media3 (ExoPlayer) 基础硬解播放闭环
- [ ] **Phase 2**：WebDAV / 本地存储自定义 Media3 `DataSource` + 120Hz 高刷自研弹幕画布与高能波浪条 + 画中画（PiP）
- [ ] **Phase 3**：OpenGL ES / Vulkan 实时 `Anime4K` 超分着色器 + ASS 特效字幕 + 纯净客户端规则扩展协议
- [ ] **Phase 4**：多端进度接力续播 + AI 语义找番助手

### 3. Web 后台管理系统 (`apps/admin` — React 19 + TypeScript)
> 在 Go 后端与原生 Android 核心能力成熟后启动。
- [ ] Bangumi 数据同步监控与手动触发面板
- [ ] 自研弹幕 AC 自动机敏感词库热更新与剧透审核管理
- [ ] WebSocket 实时在线弹幕房间监控与 QPS/缓存命中率看板
- [ ] AI `pgvector` 向量索引状态查看与重建触发

---

## 第二梯队：预留拓展（Later — 核心成熟后按需推进）

以下目录均已在 Monorepo 中预留，未来直接复用同一套 `services/api` 与 `docs/api/openapi.yaml`：

- **`apps/desktop`**（Electron + React 19 桌面端）：已具备 Phase 1 基础种子，待后端与安卓成熟后补齐 `HTTP 206 Range` 代理、WebGL2 `Anime4K` 分屏超分与 `OffscreenCanvas` 弹幕。
- **`apps/web`**（面向用户的纯 Web 网页版）：零安装浏览器访问的新番发现与轻播放器站点。
- **`apps/ios`**（原生 iOS — Swift + SwiftUI + AVFoundation + Metal）：对标 Android 版的苹果生态原生体验。
