# ARCHITECTURE.md — KiraStream 系统架构索引

KiraStream 采用 **「双契约锚点 + 业务无关微内核 + 平等垂直业务插件 + 平台薄壳」** 的五端演进架构（Android / iOS / macOS / Windows / Web），核心架构规则与对象设计细则见 [engineering-standards.md](docs/reference/engineering-standards.md) 与 [kirastream-kmp-architecture](.agents/skills/kirastream-kmp-architecture/SKILL.md)。

## 1. 仓库拓扑结构（五端演进）

| 路径 | 所属层级 | 状态 | 技术栈 | 核心职责 |
| :--- | :--- | :--- | :--- | :--- |
| `services/api` | 云端大脑层（全 5 端共享） | **主力开发中** | Go 1.22+ / PG16 (`pgvector`) / Redis | 公开元数据同步与缓存、自研分桶弹幕与 WS 房间广播、多端进度同步、AI 语义检索 |
| `apps/android` | KMP 共享核心 + Android 壳 | **主力开发中** | KMP (4 Targets) / Kotlin / Compose / Media3 / Room | KMP 多模块核心（`:core-common` 微内核、`:core-anime` / `:core-music` 垂直业务插件）与 Android 消费端薄壳 |
| `apps/admin` | Web 后台管理系统 | **第一梯队预留** | React 19 / TypeScript | 同步任务监控、弹幕屏蔽词库热更新、房间状态看板、AI 向量索引管理 |
| `apps/android/desktop-{macos,windows}` | PC 桌面端（macOS / Windows） | **演进中** | Kotlin / Compose Multiplatform Desktop + KMP Core | 统一复用 KMP 微内核与垂直业务插件，产出 `.dmg` / `.msi` 独立桌面壳 |
| `apps/web` | 纯 Web 用户端 | **第二梯队预留** | React 19 / TypeScript | 零安装浏览器端，通过 OpenAPI/WS 复用云端能力与浏览器兼容播放 |
| `apps/ios` | 原生 iOS 端 | **已就位** | Swift / SwiftUI / AVFoundation + KMP Core | 链接 KMP `iosArm64/Simulator` 核心，提供苹果生态原生壳 |
| `packages/shared-types` | TS 跨端契约层 | **已启用** | TypeScript (Strict) | Web / Admin 共享的 OpenAPI DTO 与协议类型 |
| `docs/api/openapi.yaml` | 全局唯一云端接口契约 | **已启用** | OpenAPI 3.0 | Go / Kotlin (KMP) / Swift / TypeScript 五端对齐源 |

## 2. 核心架构总览（三层结构）

```text
  [ 云端公开契约 ]   docs/api/openapi.yaml <-> packages/shared-types <-> services/api (Go)
                                                    |
  [ 业务无关微内核 ] KMP :core-common (HTTP/Storage/Time/URL 原语 + DomainId + StorageTier
                                      + OfflineDownload 契约 + MediaFocusCoordinator + AppPreferences)
                                     /                 \
  [ 垂直业务插件 ]           :core-anime           :core-music          :core-<future>
                           (DomainId("anime"))   (DomainId("music"))   (彼此零依赖，SPI 扩展)
                                     \                 /
  [ 平台薄壳 ]       Android (:app) | iOS | macOS/Windows | Web (仅装配所拥有的 Adapter/Provider + 响应式 UI)
```

## 3. 多平台代码复用与切分口诀

任何业务场景按 **三层复用带** 落位（详见 [multi-platform-architecture.md](.agents/skills/kirastream-kmp-architecture/references/multi-platform-architecture.md)）：
1. **纯数据、业务规则、状态机、流程编排** → 放 `commonMain`（Functional Core，全端一份、零 I/O）。
2. **多平台都有、但实现不同或部分端不支持** → 在 `commonMain` 定义**窄 `interface` Port**，由平台壳通过构造注入（缺该能力的端传 `null` 或空列表，**能力即注册**，不维护平台布尔清单）。
3. **同技术族共享（如 Android + Desktop 共用 JVM 库 `OkHttp`/`Jsoup`/`PipePipe`）** → 放 **`jvmCommonMain`**（或未来 Apple 族放 `appleMain`）。
4. **极底层无状态 OS 原语（时间 / 锁 / UUID / HTTP 引擎）** → 放 `:core-common` 的 **`expect/actual`**（严控数量）。

## 4. 跨边界通信协议

1. **All Clients (`android` / `ios` / `admin` / `desktop` / `web`) $\leftrightarrow$ Go Cloud Backend**：
   - **REST API**（契约见 `docs/api/openapi.yaml`）：公开目录、关联与角色元数据、时间分桶历史弹幕、高能波浪曲线、AI 检索与后台治理接口。
   - **WebSocket (`/api/v1/ws`)**：剧集弹幕房间实时收发广播、一起看与多设备进度毫秒级接力。
2. **媒体数据流本地直连原则**：
   - 视频/音频流由客户端在本地直连解码（Android 使用 Media3 `DataSource`，iOS 使用 `AVPlayer`，Desktop 使用本地原生/JVM 播放器内核），不经过 Go 云端服务器中转以节省服务端带宽。
