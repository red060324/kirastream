# 实施选择

## 现状和证据
- 关联已通过独立复核的调研结论：`R-1`（Go API 路由齐全且 CORS/WS 已放行，仅 `openapi.yaml`/`shared-types` 漂移）、`R-2`（每 IP `IPRateLimiter(15, 30)` 覆盖 `/api/v1/img/`，需反向封面回退 + 严格滑动窗口限流）、`R-3`（浏览器 SOP/CORS/Forbidden Headers/Mixed Content/HLS 在 Chrome/Edge/Firefox 需 `hls.js` + MSE 且受 CORS 约束/WS 仅暴露 `1006` 不可观测 HTTP `404`/`Autoplay Policy`/`googleapis.com` 大陆不可达/一起看 `http(s)` 建房与 5 分钟宽限约束）、`R-4`（64 位 `BigInt` + UTF-16 + Unicode 剧集身份对齐与 3000 条弹幕二分/游标优化）、`R-5`（无鉴权 `/api/v1/sync/*` 默认纯本地且禁读写 `""`/`"default"`/`"*"` 并对齐 Android 正则 + URL 白名单 + 禁 `dangerouslySetInnerHTML` + 受限存储降级）、`R-6`（Monorepo workspace、Node 22 / npm 10 锁文件与 `apps/admin/Dockerfile` 4 文件隔离上下文回归、`Makefile` 不含 `build`、同域反代三要素与 Playwright/jsdom 环境边界）。
- 可复用资产：Go `services/api` 全部既有 11 条核心接口与中间件链（零后端业务修改）、根 `package.json` workspace（React 19 / TS 5.7 / Vite 6 / Vitest 3 / `@tanstack/react-query` / `zustand` / `lucide-react`）、Android `ResolvedEpisode.kt` / `AnimeSearchQuery.kt` / `DanmakuTrackScheduler.kt` / `WatchPartySyncController.kt` / `DeviceSettingsStore.kt`（`SettingsValidator`）与 `Theme.kt`（`SKY` 晴空蓝浅/深配色 Token）/`KiraDesignSystem.kt` 单表面排版语言。
- 应隔离/不复用的旧行为：`apps/desktop/src/components/VideoPlayer.tsx#L47` 的 `<video crossOrigin="anonymous">`（MVP 不做 WebGL2 像素读取，设此属性会拒播普通无 CORS 直链）、`apps/desktop/src/styles/app.css` 的重深紫渐变风、`apps/admin/Dockerfile` 无 SPA `try_files` 的默认 Nginx 配置、`apps/android` 的 ECS 优先封面顺序（Web 端为防打爆 15 req/s 桶改为 `proxy.redverse.top` 优先 + 严格滑动窗口限流回退 `/api/v1/img/`）。

## 最小替代与推荐
严格遵循 **`Contract -> Core Domain -> Adapter -> UI Wiring -> Deploy/Gates`** 分层顺序落地（未获用户最终批准前不写生产代码）：

1. **阶段 1：跨端契约对齐（`Contract`，零 Go 业务改动）**
   - 依 `kirastream-contract-bridge` 增量补齐 `docs/api/openapi.yaml` 与 `packages/shared-types/src/index.ts`：
     - `PopularResponse`（`GET /api/v1/catalog/popular`）、`GET /api/v1/catalog/calendar` `year`/`season`（`1..4`）参数、`AnimeDetailResponse.aliases?: string[]`；
     - `DanmakuItem.source?: string`、`GET /api/v1/danmaku/{episodeId}` `all`/`dandanEpisodeId` 参数（`?all=1` 返回 `bucket: -1`；兼容负数外部 `id` 与 >32 位安全整数雪花 `id`）、嵌套结构 `DanmakuWsInboundFrame`（`{ type: 'send_danmaku' | 'sync_state'; payload?: SendDanmakuRequest; sync?: SyncControlPayload }`）与 `DanmakuWsOutboundFrame`；
     - `AiRecommendRequest` 与 `POST /api/v1/ai/recommend`；
     - `GET/PUT /api/v1/sync/progress/{episodeId}`、`ProgressConflictResponse`（409 含 `latest`）、`GET /api/v1/sync/history`；
     - `WatchPartyChatMessage`、`WatchPartyRoomView`、`CreateWatchPartyRequest`、`CreateWatchPartyResponse`、`LeaveWatchPartyResponse`（`{ roomCode: string; destroyed: boolean }`）、扁平结构 `WatchPartyInboundFrame`（`{ type: 'chat' | 'sync' | 'leave'; content?: string; action?: 'play' | 'pause' | 'seek'; positionMs?: number }`）、`WatchPartyOutboundFrame`（`"room_state" | "chat" | "sync" | "presence"`）及 WS 查询参数 `room`/`user`/`clientId` 说明。
   - 配套新增契约三方一致性单测：解析 `docs/api/openapi.yaml` 核验 11 条 Web MVP 路由与核心 schema 存在，并比对 `packages/shared-types/src/index.ts` 与 Go `services/api/internal/{transport,domain}/*.go` JSON tag 字段一致。
2. **阶段 2：`apps/web` 骨架与纯函数 TS 领域核（`Core Domain`，零 DOM/I/O）**
   - 创建 `apps/web/{package.json,tsconfig.json,vite.config.ts,index.html}`（端口 `5175` 避开 Desktop `5173` 与 Admin `5174`，依赖对齐根 workspace，新增 `react-router-dom`、`hls.js`（已核实最新稳定版 `1.7.5`，以动态 `import('hls.js')` 按需拆包，零首屏体积成本）与测试依赖 `jsdom` / `@testing-library/react`；更新根 `package-lock.json`）。
   - 纯函数模块（全在 Vitest 毫秒级测透，单文件控制在 ~100–300 行）：
     - `src/domain/episodeIdentity.ts`：
       - `resolveEpisode`：按 `ResolvedEpisode.kt` 精确实现三段编码——Unicode 标题归一化使用 `/[\p{L}\p{N}]/u`、隔离键按 UTF-16 `for (let i = 0; i < s.length; i++) s.charCodeAt(i)` 结合 `BigInt.asIntN(64, 31n * acc + BigInt(code))` 与 `(BigInt.asUintN(64, token) >> 1n) % 1_000_000_000_000_000n` 精确复现 64 位有符号回绕与无符号右移 `ushr(1)`，最终转安全 `number` 并断言 `Number.isSafeInteger`；
       - `decodeEpisodeContext(episodeId)`：对第 1 段（`subject * 100 + ep`）与第 2 段（`10^15 + subject * 10^8 + bgmEpId`）反解 `bgmId`（及常规集号/bgmEpId），对第 3 段（`>= 8*10^15`）显式返回不可逆隔离标识供历史页诚实展示；
     - `src/domain/searchQuery.ts`：精确复现 `AnimeSearchQuery.kt`（支持 `tag:`/`tag：` 与大小写）；
     - `src/domain/coverUrl.ts`：严格白名单提取（`^(r/(400|800)/)?pic/([a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+$`，拒 `..` 及非 Bangumi 域名直接降级占位图）、`r/400`（卡片）/`r/800`（详情）拼装、单图有限状态机（`primary -> queued_fallback -> fallback -> placeholder`，至多回退 1 次防死循环），以及支持 `AbortSignal`/`cancel()` 卸载即出队的**严格滑动窗口限流调度器（任意 1000ms 窗口发放 `<= 8` 次）**；
     - `src/domain/danmakuScheduler.ts`：沿用无重叠滚动/顶/底轨道算法，按 `timeMs` 排序配二分/游标检索优化单集 3000 条弹幕帧查询，支持**向后 `seek` 重置游标**、实时 WS 弹幕有序插入及按 `item.id`（兼容负数与 >32 位安全整数，严禁位运算）双向去重；
     - `src/domain/watchPartySync.ts`：复现 `WatchPartySyncController.kt`（远程 `seek` 等待 `canplay` + `8000ms` 兜底防回声，20s 周期检测 `> 2500ms` 漂移自动对齐，含 `Autoplay Policy` `NotAllowedError` 抑制本地误暂停广播辅助状态）；
     - `src/domain/progressSync.ts`：默认纯本地记录观看进度；同步 ID 校验对齐 Android `^[a-zA-Z0-9_-]{3,64}$` 并硬拒 `""`、`"default"`（忽略大小写）与 `"*"` 通配符，内置 `crypto.getRandomValues` 生成 `ks_` + **16–24 位 hex**（64–96 bit 高熵，完全兼容 Android 正则）；CAS 乐观锁状态机（`GET 404 -> version = 0`、每 `(profileId, episodeId)` 单飞串行写队列、有界 `409` 重试上限 2 次并兼容 `latest.version === 0`、切集/切 ID 时丢弃过时在途响应）；
     - `src/domain/urlSafety.ts`：严格校验 `http:`/`https:` 协议白名单（拒绝 `javascript:`/`data:`/`file:` 等所有非白名单协议），HTTPS 页面下拦截 `http://`/`ws://` 混合内容，提供 `isHlsUrl(url)`（`try/catch` 包裹 `new URL(url)`，仅当 `pathname.toLowerCase().endsWith('.m3u8')` 返回 `true`，忽略 query/hash 且拒绝 `blob:` 或 query 伪装）与播放引擎决策纯函数 `selectPlaybackEngine(url, { hlsJsSupported, nativeHlsSupported })`（优先级：**非 HLS -> `'native'`；HLS 且 `nativeHlsSupported` -> `'native'`[Safari/iOS 17.1+ WebKit 即使同时支持 MSE/ManagedMediaSource 也优先原生 HLS，零 `import('hls.js')` 开销且兼容无 CORS `.m3u8`]；否则若 `hlsJsSupported` -> `'hls.js'`[Chrome/Edge/Firefox]；否则 `'unsupported'`**），按 `MediaError` 码 `2(NETWORK)`/`3(DECODE)`/`4(SRC_NOT_SUPPORTED)` 与 `hls.js` 致命错误类型归一化可读分类提示；
     - `src/domain/safeStorage.ts`：同时封装 `localStorage` 与 `sessionStorage`，在 `SecurityError`/`QuotaExceededError` 下透明降级为进程内 `Map`。
3. **阶段 3：网络、HLS 播放与 WS 适配层（`Adapter`）**
   - `src/api/webClient.ts`：统一 REST 客户端（支持同域反代相对路径与 `VITE_API_BASE_URL` 双模式，全部请求绑定 `AbortSignal`，对 Go `nil` 切片响应做空数组防御归一化 `items ?? []` 等，对 `429` 读取 `Retry-After` 归一化错误，严禁在控制台日志或页面 URL 中输出 `profileId`）；
   - `src/media/hlsController.ts`：薄封装 `hls.js` 按需动态加载（文件顶层仅允许 `import type` 引用类型，**严禁**任何对 `'hls.js'` 的顶层静态值导入，统一通过 `const { default: Hls } = await import('hls.js')` 获取构造器与 `Hls.Events`/`Hls.ErrorTypes`，确保零首屏体积与零 `<link rel="modulepreload">` 预拉）与确定性生命周期：
     - 每次挂载携带单调 `generation` / `cancelled` 守卫：若动态导入 resolve 前源已切换或组件已卸载，直接跳过且绝不创建/挂载旧实例；动态 `import('hls.js')` reject 时捕获异常并输出可读模块加载失败/切源提示，绝不产生未捕获 Promise 拒绝；
     - 配置 `{ enableWorker: true, lowLatencyMode: false, maxBufferLength: 30 }`，保持默认匿名无凭据请求（不开启 `withCredentials: true`，不设置任何浏览器禁止请求头），确保面对 `Access-Control-Allow-Origin: *` 公开 CDN 不被 CORS 凭据规则拒收；
     - 监听 `Hls.Events.ERROR`：先检查 `if (destroyed) return;` 与 `if (!data.fatal) return;`（所有非致命瞬态事件如 `bufferStalledError`/`fragLoadError` 仅忽略，绝不误杀播放）；针对 `data.fatal === true`：`MEDIA_ERROR` 至多执行 **1 次** `recoverMediaError()`，二次致命立即 `teardown()` 并报解码错误；`NETWORK_ERROR`（含无 CORS/403/404/超时）与**其余全部致命错误**（`MUX_ERROR`/`KEY_SYSTEM_ERROR`/`OTHER_ERROR`/`default`）均立即 `teardown()` 并抛出可读分类错误（绝不无限重试或静默卡死）；
     - 暴露幂等 `teardown()`：置位 `destroyed = true`、调用 `hls.off(...)` 屏蔽迟到回调，并按序执行 `hls.stopLoad(); hls.detachMedia(); hls.destroy();`（确定性终止内部 transmuxer Worker 并释放 MSE `SourceBuffer`）；
   - `src/api/danmakuSocket.ts` 与 `src/api/watchPartySocket.ts`：
     - 自动推导 `ws://`/`wss://`；
     - 一起看 `clientId` 存于 `sessionStorage`（单标签跨 `F5` 刷新与移动端切后台持久，同浏览器多标签天然隔离防互踢）；
     - WS 非显式关闭（浏览器标准 `CloseEvent code=1006`）触发重连前，**必先发起一次 `GET /api/v1/watch-party/rooms/{code}` 探测**：HTTP `404` 立即终止重连并标记房间已过期，HTTP `200` 再建立新 WS，网络/`5xx`/`429` 走有上限指数退避；
     - `visibilitychange` 仅在 `document.visibilityState === 'visible'` 且连接非 `OPEN` 时触发重连；`online` 恢复时同样探测重连；
     - 显式 `leaveRoom()`：WS 处于 `OPEN` 时先发 `{"type":"leave"}` 并等待服务端关闭（辅以 `300ms` 超时强制 `ws.close()` 防止竞态丢帧）；WS 非 `OPEN` 时回退调用 `POST /api/v1/watch-party/rooms/{code}/leave` 并停止重连；页面 `beforeunload`/`pagehide`/路由卸载绝不发 `"leave"` 或 `POST /leave`，仅关闭本地句柄与清理重连定时器。
4. **阶段 4：简洁朴素响应式 UI 装配（`UI Wiring`，实现自由区）**
   - **视觉语言（对齐用户“参考安卓、简洁朴素”诉求）**：直接采用 Android `Theme.kt` 的 `SKY` 晴空蓝语义 Token（浅色底 `#F7F9FC`、纸白表 `#FFFFFF`、主字 `#181C22`、次字 `#4B5565`、主色 `#1A65D6`、1px 细分隔线 `#D4DCE8`；通过 `@media (prefers-color-scheme: dark)` 自动切换柔和深色 `#0E121A` / `#151B26` / `#E8EDF5` / `#8AB8FF` / `#263042`，不设多余主题开关页），遵循 `KiraDesignSystem.kt` 单表面留白与字号层级原则，杜绝重渐变、炫光阴影与多余装饰卡片。
   - **路由与 4 入口导航壳**：`react-router-dom` 覆盖 `/`（番剧热门）与 `/calendar`（每日放送，归属「番剧」顶栏二级切换）、`/search`（精确/`tag:` 与 AI 导视）、`/anime/:bgmId`（Kazumi 轻盈风格四区番剧详情）、`/watch/:episodeId`（放映室，可选 query `?bgmId=<id>&resumeMs=<ms>`）、`/watch-party` 与 `/watch-party/:code`（一起看）、`/sync`（跨端同步历史与同步 ID 管理）、通配 `*`（友好 404 页）。桌面端精简左侧栏 / 移动端精简底栏均仅呈现 **「番剧 / 搜索 / 一起看 / 同步历史」** 4 个真实可用入口，无音乐 Tab。
   - 详情页组织概览、选集、关联、角色四区，所有官方外链强制 `target="_blank" rel="noopener noreferrer"`，角色区首次切入才启用 `useQuery(enabled)` 并经 `AbortSignal` 自动取消切番过期请求；
   - 放映室采用 `<video playsInline controls>`（MVP 显式不设 `crossOrigin`；普通 MP4/WebM/本地文件/Safari 原生 HLS 直挂 `src`，仅不支持原生 HLS 且支持 MSE 的 Chrome/Edge/Firefox `.m3u8` 经 `hlsController` 按需挂载）+ 独立 Canvas 2D 覆盖层（仅 `fillText` 绘制纯文本、监听 `ResizeObserver` 按 `devicePixelRatio` 重绘并在卸载 `disconnect()`、视频暂停/弹幕关闭/`document.hidden` 时停帧节省 CPU）+ 5s 热力图条；所有初始 `?resumeMs` 续看定位与一起看初次进房位置对齐统一在 `<video>` `loadedmetadata`/`canplay` 事件就绪后执行（切源重置已应用标志），确保 MP4、本地文件、原生 HLS 与异步 `hls.js` 行为一致且无缝衔接防回声；后端演示流通过明确按钮按需加载（不默认阻塞首屏）；高频视频时间轴保存在 `useRef` 中，严禁塞入顶层 React State；
   - 一起看页前端基于 `window.location.origin` 拼接 `/watch-party/${roomCode}` 作为 Web 分享链接；受限原生房未挂载本地视频时禁用空 `<video>` 触发同步，中途挂载本地视频 `canplay` 后在 `onRemoteSyncApplied` 防回声保护下静默对齐房间实时位置；远程 `play` 遇 `Autoplay Policy` `NotAllowedError` 时抑制本地 `pause` 广播并展示「点击恢复播放」提示。
5. **阶段 5：独立容器部署与验证门禁（`Deploy/Gates`）**
   - 仅交付独立 `apps/web/Dockerfile`（`node:22-alpine` 构建 -> `nginx:1.27-alpine` 静态托管）、`apps/web/nginx.conf`（`try_files $uri $uri/ /index.html;`、`/assets/` `immutable` 缓存、`index.html` `no-cache`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`）与 `apps/web/README.md` 更新（含同域反代 `/api/` + `/healthz` + WS `proxy_read_timeout >= 75s` + 覆写可信 `X-Forwarded-For` 部署说明，以及可复用 Playwright 浏览器 E2E 方案文档）；**零改动** `deploy/docker-compose.prod.yml`、`deploy/Caddyfile`、`deploy/docker-compose.ecs.yml` 与 `.github/workflows/ci.yml`；
   - DOM 集成测试在 `.test.ts` 中采用 `React.createElement`（不写 JSX），零改动兼容 `tsc --noEmit` 与 `.agents/skills/kirastream-test-guard/scripts/compliance_scan.sh#L26`；
   - 锁文件回归核验：除根 `make pre-merge` 与 `npm run build --workspace=@kirastream/web`（核验 `hls.js` 独立拆包 chunk）外，在临时隔离目录仅复制 `apps/admin/Dockerfile` 声明的 4 个文件执行 `npm ci --workspace=@kirastream/shared-types --workspace=@kirastream/admin --dry-run`，并在交付报告中标注本机 Node 26 与 CI/Docker Node 22 的验证边界。

## 约束与清理
- **SQL / Redis TTL / Go 后端**：本期零数据库迁移、零新增表、零新增 Redis Key、零 Go 代码改动；严格零服务端媒体流代理。
- **HTTP / WS / 类型所有权**：`docs/api/openapi.yaml` 为云端唯一契约真源，`packages/shared-types/src/index.ts` 为 TS 唯一 DTO 真源，`apps/web` 禁止重复声明云端 DTO；不触碰 Electron IPC 通道（不适用）。
- **取消、过期回调与资源释放**：
  - React Query / `fetch` 全部透传 `AbortSignal`，切换 `bgmId`/`episodeId` 或卸载时自动取消在途请求；封面组件卸载或 `src` 变更立即调用滑动窗口调度器 `cancel()` 出队；
  - 放映室切换媒体源（如 HLS -> MP4 / 文件 A -> 文件 B）、切集或卸载的 `useEffect` cleanup 必须按序执行：先置取消标记并调用 `hlsController.teardown()`（`stopLoad`/`detachMedia`/`destroy`，确保终止 `hls.js` 内部 Worker 与 MSE 缓冲），再执行 `video.pause(); video.removeAttribute('src'); video.load();`、`URL.revokeObjectURL(activeBlobUrl)`、`cancelAnimationFrame(rafId)`、`resizeObserver.disconnect()`、`danmakuSocket.close()`、`clearInterval/clearTimeout`；
  - 一起看组件切源、退出或卸载必须同样调用 `hlsController.teardown()`、`URL.revokeObjectURL(activeBlobUrl)`、`<video>` 句柄清空并关闭本地 WS 与清理重连定时器；普通卸载/刷新绝不发 `"leave"` 或 `POST /leave`，仅显式点击「退出房间」才执行 `"leave"` 协议；
  - 跨端进度同步在暂停/切集/离页触发落盘，并按 `(profileId, episodeId)` 单飞串行队列与归属校验丢弃过期响应；
  - WebGL2 Anime4K：MVP 不引入 WebGL2 渲染管线，不适用 GPU 纹理销毁。
- **错误归一化与安全合规**：
  - 网络错误、HTTP `400`/`404`/`409`/`429`/`503`、`MediaError` 与 `hls.js` 致命错误在 `src/api/`、`src/media/` 与 `src/domain/urlSafety.ts` 归一化为可读分类提示；
  - 全站外部链接、媒体 URL、API 地址走 `http:`/`https:` 协议白名单，外链强制 `rel="noopener noreferrer"`；弹幕与聊天正文/昵称严禁 `dangerouslySetInnerHTML`；`profileId` 严禁进 URL 或日志；零 `@ts-ignore`/`@ts-nocheck`/`test-only` 残留。

## 风险与回退
- **故障可见性与发现**：
  - 封面回退限流与二次失败降级：浏览器 Network 与占位图立即可见，滑动窗口限流确保不饿死同 IP 业务 JSON 请求；
  - `hls.js` 泄漏/竞态、跨端 `episodeId` 负哈希漂移、WS `1006` 死循环、通配符 `*` 枚举或 `apps/admin/Dockerfile` 锁文件破裂：均由 L1 必测单测、契约自检与隔离 `npm ci` 在合入前拦截；
  - 真实浏览器视口布局溢出、真实 MSE/HLS 容器编解码、大陆网络直连 `proxy.redverse.top`/`googleapis.com` 与 Node 22 Docker 镜像构建属于 L1 未覆盖现场风险，在交付报告中诚实标注。
- **停止、回退与数据零损失**：
  - 全量改动隔离于 `apps/web`、`docs/api/openapi.yaml`（纯增量）、`packages/shared-types/src/index.ts`（纯增量向后兼容）及 `package-lock.json`；
  - 出现异常时可单 PR 整体回退，零数据库迁移回滚成本，对 Android、Desktop、Admin、iOS 及线上杭州 ECS 生产后端与用户存量数据零损失。
