# Spec: Phase 1 — 新番放送中心与客户端基础播放闭环

- **Spec ID**: `20261210-phase1-catalog-and-shell`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

打通 **Go 后端 $\leftrightarrow$ Electron 主进程/Preload $\leftrightarrow$ React 19 桌面端** 全链路垂直闭环，交付一个打开即可使用的现代化新番发现与基础播放客户端：

1. **Go 后端新番目录服务**：对接 Bangumi Open API (`api.bgm.tv/v0` & `/calendar`)，支持按星期展示当季新番放送表、查看番剧详情与分集列表、搜索番剧；结合 PostgreSQL 持久化与 Redis 热点缓存。
2. **优雅降级能力**：当本地未启动 Docker（无 PG/Redis）或断网时，Go 服务支持清晰可控的**内存缓存 / 降级运行模式**，确保开发者与评审者一键启动即可体验完整交互，不因环境缺失直接崩溃。
3. **Electron + React 19 现代化桌面壳**：建立符合安全基线（`contextIsolation: true`、`nodeIntegration: false`）的桌面端应用，呈现高颜值流媒体风格的新番时间表、海报墙、番剧详情页与内置开源 CC 高清演示流播放器。

## 2. 非目标 (Non-Goals)

- **不做** Electron 本地 `HTTP 206 Range` 流代理与 WebDAV 网盘挂载（归属 Phase 2）。
- **不做** 自研弹幕系统、WebSocket 实时房间与 `OffscreenCanvas` 渲染（归属 Phase 2）。
- **不做** WebGL2 `Anime4K` 实时超分与 ASS 特效字幕（归属 Phase 3）。
- **不做** 用户登录鉴权、多端进度同步与 AI 向量检索（归属 Phase 4）。

## 3. 澄清记录与假设 (Clarifications & Assumptions)

- **Bangumi UA 合规**：所有发往 `api.bgm.tv` 的请求统一携带 `User-Agent: red060324/kirastream/0.1.0 (https://github.com/red060324/kirastream)`。
- **开箱即用演示播放源**：内置公共无版权开源动画测试流（如 Blender Open Movie MP4/HLS 官方直链）作为默认“立即体验播放”演示源，同时支持正版平台外链跳转按钮。
- **前端构建工具链**：`apps/desktop` 使用 `Vite + React 19 + TypeScript (strict) + Tailwind CSS + Zustand + TanStack Query + Electron`。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（放送表 API 与缓存）**：调用 `GET /api/v1/catalog/calendar` 返回按周一至周日分组的当季新番列表，响应包含 `bgmId`、`title`、`titleCn`、`coverUrl`、`rating`、`airWeekday`；二次请求命中 Redis/内存缓存且延迟 `< 20ms`。
- **AC-2（番剧详情与分集）**：调用 `GET /api/v1/catalog/animes/:bgmId` 返回番剧简介、评分、标签及分集列表；当 `bgmId` 不存在时，底层错误在 Repository 层归一化，API 返回规范 `404` JSON。
- **AC-3（关键词搜番）**：调用 `GET /api/v1/catalog/search?q=<keyword>` 返回匹配番剧列表，空关键词返回 `400 Bad Request`。
- **AC-4（Electron 安全桌面壳与播放闭环）**：启动桌面端后，展示“每日放送”时间表与海报卡片；点击任意番剧进入详情页，点击剧集或“开源高清演示源”可在内置播放器流畅播放、暂停与拖拽进度，且渲染进程无法直接访问 `window.require` / `ipcRenderer`。
- **AC-5（工程门禁）**：所有 `[PRE_MERGE]` 任务完成，执行 `make pre-merge` 全绿通过并生成 `report.md`。
