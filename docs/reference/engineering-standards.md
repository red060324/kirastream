# 跨三端工程标准（Engineering Standards）

## 1. Go 后端分层与编码标准 (`services/api`)

1. **职责边界**：
   - `transport`：仅做 HTTP/WebSocket 参数绑定、状态码映射与鉴权上下文提取，不包含业务分支。
   - `service`：纯领域业务编排，仅依赖消费者定义的窄接口（Repository / External Client Interface），不导入 `database/sql`、`pgx` 或 `redis` 具体驱动包。
   - `repository`：封装 SQL、Redis 序列化与 TTL、Bangumi HTTP 调用，将 `pgx.ErrNoRows` / `redis.Nil` 转换为领域定义的 `domain.ErrNotFound` 等明确错误。
2. **存储与缓存生命周期**：
   - 任何新增表必须明确主键、高频查询复合索引及预估数据规模。
   - 任何新增 Redis Key 必须采用统一命名空间 `kirastream:<domain>:<entity>:<id>`，并在代码中通过具名常量定义明确的 `time.Duration` TTL（严禁裸写 `0`）。
3. **并发安全**：
   - WebSocket 连接必须严格区分单读协程（`readPump`）与单写协程（`writePump`），禁止多协程并发 `WriteMessage`。
   - 批量写库（如弹幕 Write-Behind）必须具备定时 Flush 与优雅停机（Graceful Shutdown）排空机制，防丢数据。

## 2. Electron 主进程与 IPC 标准 (`apps/desktop/electron`)

1. **安全配置**：
   - `BrowserWindow` 必须配置 `contextIsolation: true`、`nodeIntegration: false`。
   - IPC 通道名称统一由 `packages/shared-types` 中的常量枚举维护，并在主进程 `ipcMain.handle` 入口校验入参合法性。
2. **流式代理与背压（Backpressure）**：
   - 本地 `HTTP 206 Range` 代理禁止使用 `fs.readFile` 或一次性将整个视频读入 `Buffer`。
   - 必须使用 `stream.pipeline(sourceStream, res, err => ...)` 自动管理读写速率匹配（Backpressure）并在连接中断时自动关闭底层可读流。

## 3. React 19 与 GPU/Worker 播放器标准 (`apps/desktop/src`)

1. **主线程减负**：
   - 弹幕轨道碰撞计算、时间轴二分查找与画布绘制优先放入 `Web Worker + OffscreenCanvas`，避免播放期间高频触发 React 组件重渲染。
   - 视频高频播放进度（`timeupdate` / `requestVideoFrameCallback`）通过瞬态 Ref 或细粒度 Zustand selector 订阅，禁止挂载在顶层页面 State 引发整页重绘。
2. **WebGL 资源确定性回收**：
   - `Anime4K` 着色器管线必须封装统一的 `dispose()` 方法，在组件卸载及 WebGL Context Lost 时清理所有纹理、帧缓冲与着色器程序。
