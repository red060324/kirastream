# Technical Plan: Phase 1 — 新番放送中心与客户端基础播放闭环

## 1. 跨三端分层职责与契约边界

### 1.1 Shared Contract (`docs/api/openapi.yaml` & `packages/shared-types`)
- **REST Endpoints**:
  - `GET /api/v1/catalog/calendar` -> `CalendarResponse { days: CalendarDay[] }`
  - `GET /api/v1/catalog/animes/{bgmId}` -> `AnimeDetailResponse { anime: AnimeSummary, summary: string, tags: string[], episodes: EpisodeItem[], demoStreamUrl: string }`
  - `GET /api/v1/catalog/search?q={query}&limit={n}` -> `SearchResponse { items: AnimeSummary[], total: number }`
  - `POST /api/v1/catalog/sync` -> 手动触发一次 Bangumi 放送表同步（幂等防并发）
- **Electron IPC (`packages/shared-types/src/index.ts`)**:
  - `kirastream:app:get-info` -> `{ version: string, platform: string, apiBaseUrl: string }`
  - `kirastream:shell:open-external` -> 仅校验 `https://` 白名单协议后调用 `shell.openExternal`（防 `file://` 或恶意协议注入）

### 1.2 Go Backend (`services/api`)
- **目录分层（严格单向依赖 `transport -> service -> repository`）**：
  - `internal/domain/`：纯领域实体（`Anime`, `Episode`, `CalendarDay`）与领域哨兵错误（`ErrNotFound`, `ErrInvalidParam`, `ErrUpstreamUnavailable`）。
  - `internal/repository/`：
    - `bangumi_client.go`：封装 `api.bgm.tv` HTTP 调用（自定义合规 `User-Agent`、超时控制、状态码归一化）。
    - `catalog_store.go`：支持 PostgreSQL (`pgxpool`) 持久化与 Redis (`go-redis`) 缓存；并提供 `MemoryCatalogStore` 作为无 Docker 时的平滑降级适配器。
  - `internal/service/catalog_service.go`：实现缓存优先读取（Cache-Aside）、Singleflight 防缓存击穿（避免并发同时打爆 Bangumi API）、以及定时后台同步（绑定 `context.Context` 优雅退出）。
  - `internal/transport/`：路由分发、统一 JSON 错误包装、CORS（允许本地 Vite/Electron 渲染源访问）与优雅停机。

### 1.3 Electron Main & Preload (`apps/desktop/electron`)
- `main.ts`：创建无边框感/沉浸式暗色主题 `BrowserWindow`，严格强制 `contextIsolation: true`、`nodeIntegration: false`、`sandbox: true`。
- `preload.ts`：通过 `contextBridge.exposeInMainWorld('kirastream', api)` 仅暴露 `getAppInfo()` 与 `openExternal(url)` 两个强类型方法。

### 1.4 React 19 UI (`apps/desktop/src`)
- 采用深空暗色流媒体美学（Dark Glassmorphism）：左侧极简导航栏（每日放送 / 搜索发现 / 演示放映室），主内容区为星期切换 Tab + 高清海报卡片网格，点击进入详情抽屉/视图与内嵌 HTML5 播放器（为 Phase 2 弹幕层与 Phase 3 WebGL Canvas 预留插槽容器）。

## 2. 存储、缓存与端侧资源生命周期

| 资源类型 | 标识 / 表名 / Key 模板 | 基数与大小预估 | TTL / 释放时机与防泄漏策略 |
| :--- | :--- | :--- | :--- |
| PostgreSQL | `animes` (`bgm_id` 唯一索引, `air_weekday` 索引) | 当季 ~60 条，全量 < 50k 条 | 持久化主表，Upsert 幂等更新 |
| PostgreSQL | `episodes` (`(anime_id, ep_number)` 唯一索引) | 单番 12~24 集 | 外键 `ON DELETE CASCADE` |
| Redis | `kirastream:catalog:calendar` | 单 Key，约 30~80 KB JSON | **显式 TTL = `30 * time.Minute`** |
| Redis | `kirastream:catalog:anime:<bgmId>` | 每热门番 1 Key，约 5~15 KB | **显式 TTL = `1 * time.Hour`** |
| Redis | `kirastream:catalog:search:<sha256(q)>` | 热点搜索词，每 Key < 20 KB | **显式 TTL = `10 * time.Minute`** |
| Go Goroutine | 后台定时同步与 HTTP Server | 2 个常驻协程 | 监听 `SIGINT/SIGTERM` 触发 `ctx.Cancel()` + `srv.Shutdown(5s)` |
| React Player | `<video>` 媒体元素 | 单实例 | 组件卸载时 `video.pause(); video.removeAttribute('src'); video.load()` 释放解码器 |

## 3. 并发、降级与错误归一化设计

- **防缓存击穿**：使用 `singleflight.Group` 合并同一时刻对 `calendar` 或同一 `bgmId` 的并发回源请求。
- **错误归一化**：Bangumi 返回 `404` -> `domain.ErrNotFound`（HTTP 404）；网络超时/5xx -> 优先降级返回陈旧缓存，无缓存时映射为 `domain.ErrUpstreamUnavailable`（HTTP 503）。
- **外部协议安全**：`openExternal` 在 Electron 主进程严格正则校验仅允许 `^https://`，拒绝其他所有 Scheme。

## 4. 需求追溯矩阵 (Requirement Traceability)

| 验收项 | 涉及模块与文件计划 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `migrations/0001_init_catalog.sql`, `internal/repository/bangumi_client.go`, `internal/service/catalog_service.go`, `internal/transport/catalog_handler.go` | `go test -race` (httptest mock Bangumi + singleflight + cache TTL test) |
| `AC-2` | `internal/service/catalog_service.go`, `internal/transport/catalog_handler.go` | `go test -race` (404 sentinel normalization test) |
| `AC-3` | `internal/transport/catalog_handler.go` | `go test -race` (empty query 400 + valid query 200) |
| `AC-4` | `apps/desktop/electron/{main,preload}.ts`, `apps/desktop/src/features/{calendar,detail,player}/` | `npm run typecheck` + `vitest` (URL validator & store tests) + `npm run build` |
| `AC-5` | `Makefile`, `specs/20261210-phase1-catalog-and-shell/report.md` | `make pre-merge` 全绿输出 |
