# ARCHITECTURE.md — KiraStream 系统架构索引

## 1. 仓库拓扑结构

| 路径 | 所属层级 | 技术栈 | 核心职责 |
| :--- | :--- | :--- | :--- |
| `packages/shared-types` | 跨进程契约层 | TypeScript (Strict) | 统一维护 REST/WS DTO 类型及 Electron `Main <-> Renderer` IPC Channel 强类型协议 |
| `services/api` | 云端大脑层 | Go 1.22+ / PostgreSQL (`pgvector`) / Redis | Bangumi 元数据同步、自研分桶弹幕与 WebSocket 房间广播、多端进度乐观锁同步、AI 语义找番 |
| `apps/desktop/electron` | 客户端原生层 | Electron Main / Preload / Node Stream | 安全窗口管理、本地 `127.0.0.1` `HTTP 206 Range` + CORS 流代理、前 16MB 视频指纹计算、媒体源沙箱 |
| `apps/desktop/src` | 前端图形与交互层 | React 19 / Zustand / WebGL2 / Web Worker | 新番时间表与海报墙、WebGL2 `Anime4K` 实时超分管线、`OffscreenCanvas` 万级弹幕引擎、Wasm ASS 字幕 |
| `specs/` | SDD 事实源 | Markdown | 按 `YYYYMMDD-feature-name` 归档权威需求规范、架构合规计划与验收证据 |

## 2. 跨边界通信协议

1. **Renderer $\leftrightarrow$ Go Cloud Backend**：
   - **REST API**（契约见 `docs/api/openapi.yaml`）：番剧目录、时间分桶历史弹幕拉取、高能波浪曲线、AI 搜番。
   - **WebSocket (`/api/v1/ws`)**：剧集弹幕房间实时收发广播、多设备观看进度毫秒级接力（Handoff）。
2. **Renderer $\leftrightarrow$ Electron Main**：
   - **控制流（IPC）**：仅允许通过 `window.kirastream`（由 `preload.ts` `contextBridge` 注入）调用白名单方法。
   - **媒体数据流（Local Loopback HTTP）**：大体积视频字节流**严禁走 Electron IPC 序列化**，统一挂载至主进程本地回环流服务 `http://127.0.0.1:<ephemeral_port>/stream/:sessionId`，携带 `Access-Control-Allow-Origin` 与 `206 Partial Content` 喂给 `<video crossOrigin="anonymous">` 及 WebGL 纹理管线。
