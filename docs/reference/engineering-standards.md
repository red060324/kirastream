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

## 4. 全平台 KMP 核心、领域建模与 AI-Friendly 架构标准 (`apps/android` 及未来五端)

面向 **Android / iOS / macOS / Windows / Web** 五端演进，所有客户端核心模块与平台壳层遵守以下标准（完整多平台切分指南、踩坑库与当前域蓝图见 `.agents/skills/kirastream-kmp-architecture/SKILL.md`）：

1. **业务无关微内核 + 平等垂直业务插件（Microkernel + Vertical Slices）**：
   - **双契约锚点**：全 5 端共享云端契约（`docs/api/openapi.yaml` ↔ `packages/shared-types` ↔ `services/api` ↔ KMP DTO）；原生四端（Android / iOS / macOS / Windows）共享 KMP 核心，且领域模型不强绑本地文件系统以保留未来 Web `wasmJs` 演化空间。
   - **微内核 `:core-common` 零业务耦合**：严禁包含单业务域概念、封闭业务枚举（如写死 `{ANIME, MUSIC}`）或平台功能布尔清单。仅提供基础设施原语（HTTP/KV/Cookie/时钟/锁/URL/`KtorApiSupport`）与开放扩展契约：`DomainId(val value: String)`、`StorageTier`、`StorageDomainRegistration`、`OfflineDownloadItem/Store`、`MediaFocusCoordinator`、`AppPreferences`。
   - **垂直域零互依 + 开放源 SPI**：每个业务域（`:core-anime`、`:core-music` 及未来任意 `:core-<domain>`）只单向依赖 `:core-common`，兄弟域彼此零依赖；外部内容源统一通过开放 `SourceProvider` SPI 注册，跨域联动（如点击关联 OST 试听、独占前景播放暂停后台音频）仅由平台壳或微内核 `MediaFocusCoordinator` 编排。
2. **三层多平台复用 + 能力即注册（Capability by Presence）**：
   - 优先使用 **窄 `interface` Port + 显式构造注入**（85% 场景）：有能力就注入 Adapter/Provider 列表，不支持的平台（如 Web 无本地离线或嗅探）传 `null` 或空列表，禁止维护集中式平台布尔开关。
   - 同技术族共享库（如 Android + Desktop 共用 `OkHttp`/`Jsoup`/`PipePipe`）放 `jvmCommonMain`（未来 Apple 族放 `appleMain`）；`expect/actual` 仅限极底层无状态 OS 原语（全仓严控数量）。
   - `commonMain` 严禁引入 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*`。
3. **Functional Core / Imperative Shell + 三层模型隔离（ACL）**：
   - 每个业务域内部分清**纯函数内核**（不可变领域模型 + 零 I/O 纯状态机/策略，在 `commonTest` 秒级测透）与**薄命令式外壳**（数据适配与无状态 UI）。
   - 严格区分 **Wire DTO**（`*Dto`）、**Storage Entity**（Room `@Entity` / 磁盘 `Cached*`）与 **Domain Model**（不可变 `val`，不暴露 `okio.Path`、Room 注解或框架类型）；所有跨端实体使用**业务自然键或稳定 UUID**（如 `bgmId`、`AudioTrackKey(providerId, sourceCode, trackId)`、`OfflineItemId`、`playlistId`）与 `updatedAtEpochMs`，严禁以本地自增 ID 作为对外主键。
   - 显式构造注入优先于隐式 DI/反射；遵循 `T04` 避免 1 行空壳 `UseCase`；新文件与重构屏幕按 `State/ViewModel + Policy + 无状态组件 + Screen 容器` 控制在 ~200–450 行内，避免上千行上帝文件。
4. **平台资源生命周期、R8 守卫与机械自检**：
   - 每个含 `@Serializable` 的 KMP 模块必须自带 `consumer-rules.pro` 保护其包下 `$$serializer`、`Companion` 与枚举；
   - Android 端媒体与存储组件须遵守单锁/内存守卫：全进程共享单一 `StandaloneDatabaseProvider`、在线与离线 `SimpleCache` 物理分目录、双域 Coil `ImageLoader` 共享单一 `MemoryCache`、`targetSdk=35` 前台下载服务合规声明 `dataSync`；
   - 修改 KMP 模块或边界后运行 `.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh` 做机械自检。
