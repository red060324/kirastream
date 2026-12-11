# Spec: Phase 2 — Go 自研高并发弹幕引擎 + Android 120Hz 弹幕画布与 WebDAV 播放

- **Spec ID**: `20261211-phase2-danmaku-and-media`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

打造 KiraStream 最具大厂工程辨识度的核心技术壁垒——**全栈自研高并发弹幕系统**与**原生 Android 进阶播放能力**：

1. **Go 后端完全自研弹幕系统（零外部弹幕 API 依赖）**：
   - **时间分桶弹幕库**：按 `time_bucket = time_ms / 180000`（每 3 分钟一个分桶）分区存储与按需拉取历史弹幕，支撑单集万级弹幕毫秒响应。
   - **AC 自动机违禁词过滤器**：自研线性时间复杂度 $O(n)$ 多模式匹配引擎（附 `go test -bench` 压测基准），实时拦截/脱敏不合规弹幕。
   - **WebSocket 剧集实时弹幕房间（Hub）**：多客户端观看同一 `episodeId` 时加入同一房间，A 发送弹幕后同房间毫秒级广播。
   - **高能波浪曲线（Heatmap）**：按每 5 秒窗口统计弹幕密度并返回归一化曲线数据。
   - **弹幕压测种子工具 (`cmd/seeder`)**：解决冷启动无弹幕问题，一键生成万级仿真高能弹幕用于性能压测与演示。
2. **原生 Android 播放器全面升级 (`apps/android`)**：
   - **120Hz 高刷自研弹幕画布**：实现滚动/顶部/底部三类弹道防碰撞调度算法 + Compose `Canvas` 实时叠加渲染 + 实时发弹幕输入框 + 弹幕开关与透明度调节。
   - **高能进度条波浪图**：在播放器下方直观展示当前剧集高能弹幕密度曲线。
   - **WebDAV / 本地视频直连播放**：支持挂载个人 Alist/NAS WebDAV 视频流（带 Basic Auth 请求头直连 Media3 `HttpDataSource`）及通过系统文件选择器播放手机本地视频。
   - **Android 原生画中画（PiP）**：支持播放时一键切入悬浮小窗继续看番。

## 2. 非目标 (Non-Goals)

- **不做** OpenGL ES / Vulkan `Anime4K` 实时超分着色器与 ASS 特效字幕（归属 Phase 3）。
- **不做** 用户注册登录体系（Phase 2 弹幕以匿名设备/昵称 `senderName` 标识，完整账号体系与多端进度接力归属 Phase 3~4）。
- **不做** Web 后台管理界面（`apps/admin` 将在 Phase 2~3 核心稳定后启动）。

## 3. 澄清记录与假设 (Clarifications & Assumptions)

- **弹幕分桶粒度**：固定 `180_000 ms`（3 分钟/桶），前端按播放进度提前 1 个桶预加载。
- **WebSocket 协议**：后端采用标准 `github.com/gorilla/websocket`（单读 `readPump` + 单写 `writePump` 协程分离防并发写 panic），Android 端直接使用已引入的 OkHttp `WebSocket`，零额外三方依赖。
- **合规纯净性**：WebDAV 仅由用户在手机端输入自有私有地址，Go 云端服务器不存储、不代理任何视频流。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（分桶查询与高能曲线 API）**：`GET /api/v1/danmaku/{episodeId}?bucket={b}` 返回该时间桶内按 `timeMs` 升序排列的弹幕；`GET /api/v1/danmaku/{episodeId}/heatmap` 返回每 5 秒窗口的密度数组与峰值。
- **AC-2（发送弹幕与 AC 自动机过滤）**：`POST /api/v1/danmaku/{episodeId}` 校验内容长度（1~120 字）与模式合法性，经过 AC 自动机替换违禁词后落库并广播给房间内在线 WebSocket 客户端；非法输入返回 `400`。
- **AC-3（Go WebSocket 房间并发安全与基准）**：多客户端并发加入/发送/断开同一 `episodeId` 房间在 `go test -race` 下零竞态、零 Goroutine 泄漏；AC 自动机与分桶查询具备 `go test -bench` 基准测试。
- **AC-4（Android 120Hz 弹幕引擎与实时收发）**：`DanmakuTrackScheduler` 保证同轨不重叠（通过 JVM 单测）；`PlayerScreen` 在 Media3 视频上方流畅渲染弹幕与高能波浪曲线，发送弹幕后本机与同房间客户端实时可见，退出播放页确定性关闭 WebSocket 与释放 `ExoPlayer`。
- **AC-5（Android WebDAV / 本地视频与 PiP）**：支持输入 WebDAV URL（含可选 Basic Auth）或选取本地文件在 Media3 直接硬解播放，且支持进入系统画中画（PiP）模式。
- **AC-6（全仓与 Android CI 门禁）**：本地 `make pre-merge` 与 GitHub Actions `android-gate` 双全绿并生成 `report.md`。
