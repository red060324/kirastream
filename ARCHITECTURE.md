# ARCHITECTURE.md — KiraStream 系统架构索引

## 1. 仓库拓扑结构（多端演进架构）

| 路径 | 所属层级 | 状态 | 技术栈 | 核心职责 |
| :--- | :--- | :--- | :--- | :--- |
| `services/api` | 云端大脑层（全端共享） | **主力开发中** | Go 1.22+ / PG16 (`pgvector`) / Redis | Bangumi 元数据同步、自研分桶弹幕与 WS 房间广播、多端进度同步、AI 语义找番 |
| `apps/android` | 原生安卓端（主力消费端） | **主力开发中** | Kotlin / Jetpack Compose / Media3 | 每日放送、搜索详情、Media3 硬解与 WebDAV 播放、120Hz 弹幕、PiP、OpenGL 超分 |
| `apps/admin` | Web 后台管理系统 | **第一梯队预留** | React 19 / TypeScript | 同步任务监控、弹幕屏蔽词库热更新、房间状态看板、AI 向量索引管理 |
| `apps/desktop` | PC 桌面端 | **第二梯队拓展** | Electron / React 19 / WebGL2 | Phase 1 种子已就位，后期扩展 `HTTP 206` 本地代理、WebGL 超分与多端接力 |
| `apps/web` | 纯 Web 用户端 | **第二梯队预留** | React 19 / TypeScript | 零安装浏览器版新番发现与演示播放器 |
| `apps/ios` | 原生 iOS 端 | **第二梯队预留** | Swift / SwiftUI / AVFoundation / Metal | 苹果生态原生看番客户端 |
| `packages/shared-types` | TS 跨端契约层 | **已启用** | TypeScript (Strict) | Web / Admin / Desktop 共享的 DTO 与 IPC 协议类型 |
| `docs/api/openapi.yaml` | 全局唯一接口契约 | **已启用** | OpenAPI 3.0 | Go / Kotlin / Swift / TypeScript 跨语言对齐源 |

## 2. 跨边界通信协议

1. **All Clients (`android` / `ios` / `admin` / `desktop` / `web`) $\leftrightarrow$ Go Cloud Backend**：
   - **REST API**（契约见 `docs/api/openapi.yaml`）：番剧目录、时间分桶历史弹幕拉取、高能波浪曲线、AI 搜番与后台治理接口。
   - **WebSocket (`/api/v1/ws`)**：剧集弹幕房间实时收发广播、多设备观看进度毫秒级接力（Handoff）。
2. **媒体数据流零中转原则**：
   - 所有视频流均由客户端在用户本地直连解码（Android 使用 Media3 `DataSource`；Desktop 使用主进程 `127.0.0.1` `HTTP 206 Range` 回环代理），**绝不经过 Go 云端服务器转发**。
