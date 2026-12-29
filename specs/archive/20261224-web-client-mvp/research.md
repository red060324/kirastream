# 方向 C：KiraStream 零安装 Web 浏览器用户端（`apps/web`）架构与 MVP 调研

Kind: architecture
Risk: high
Branch: feat/web-client-shell
Base: 0817e0a8d2e1efa735c80197b8b105990bbb52dd

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|负责 KiraStream 方向 C（Web 浏览器用户端 `apps/web`），先核对 `specs/capabilities/README.md`、`apps/web/README.md`、`docs/api/openapi.yaml`、`packages/shared-types`（`@kirastream/shared-types`）与 `services/api` 现有路由和 CORS 配置|当前会话 2026-12-24 用户需求与路径补充|
|U-2|目标|按 Full Spec 流程完成 Web 端深度调研（`research.md` + `evidence`）、独立调研复核，并在复核通过后整理关键决策点与 Full Spec 草稿向用户交稿，重点评估：零安装浏览器端 MVP 范围、技术栈（React 19 + TypeScript + Vite + `@kirastream/shared-types`）、浏览器端跨域/媒体播放能力边界（公开目录/番剧详情/搜索/AI 导视/实时弹幕/一起看/跨端进度同步，以及浏览器 CORS 限制下哪些能力需明确边界或复用后端只读接口）、与并行 Win/Mac/iOS 工作树的定位切分、部署与 E2E 验证方案|当前会话 2026-12-24 用户需求|
|U-3|限制|严格遵守 `AGENTS.md`、`ARCHITECTURE.md`、`kirastream-spec-flow`、`kirastream-contract-bridge` 与 `kirastream-research`；未获用户批准前严禁写生产代码|当前会话 2026-12-24 用户需求及仓库宪法|
|U-4|限制|遵循媒体数据流客户端本地直连原则与外部 API 礼仪（不直连 Bangumi Open API），禁止新增服务端第三方音视频流代理、图片落盘存储或违背 Electron/KMP/Web 分层边界的耦合；不破坏 `services/api`、`apps/admin`、`apps/desktop`、`apps/android` 既有契约与 `make pre-merge` / CI 门禁|仓库宪法 `AGENTS.md`、`ARCHITECTURE.md`、`specs/capabilities/diagnostics/spec.md`|
|U-5|确认|在 Web MVP 引入 `hls.js` 支持浏览器播放允许 CORS 的 HTTPS HLS（`.m3u8`）流（原话：“3、引入吧”）|当前会话 2026-12-25 用户裁定|
|U-6|限制|后续用户裁定与明确拒绝：① Web UI 参考安卓现有实现、简洁朴素（2026-12-25），且先不做音乐、先做番剧（原话：“那就web不做音乐了先，先做番剧”，2026-12-26）；② 跨端同步默认纯本地记录，仅用户显式输入或一键生成独立同步 ID 后启用云同步（2、A，2026-12-25）；③ Go 后端 `/api/v1/watch-party/join` 与既有服务代码保持零改动（4、A，2026-12-25）；④ Vitest 纳入 `make pre-merge` + 显式 `vite build`，Playwright 仅交付文档不入仓不改 CI（6、A，2026-12-25）；⑤ 先交付纯 MVP，暂缓本地追番收藏/主题切换设置/弹幕样式防剧透/运行时 API 覆盖 UI 四项增强（原话：“7、行，先实现mvp再做其他的”，2026-12-25）|当前会话 2026-12-25 至 2026-12-26 用户原话|
|F-1|现状|`apps/web` 当前仅有占位 `README.md`，规划栈为 React 19 + TypeScript + Vite + `@kirastream/shared-types`；根 `package.json` 已声明 `"workspaces": ["packages/*", "apps/*"]` 且存在 `package-lock.json`，CI `pre-merge-gate` 执行 `npm ci` + `make pre-merge`（含 `compliance-scan`、`vet-go`、`test-go`、`typecheck`、`test-ts`，不含 `npm run build`）|`apps/web/README.md#L1-L9`、`package.json#L1-L19`、`Makefile#L36-L40`、`.github/workflows/ci.yml#L33-L65`|
|F-2|现状|Go 云端服务 `services/api`（v1.5.11）已完整上线公开目录（日历/季度、热门、详情、关联、角色、关键词+Tag 检索）、分桶/全集弹幕与 5s 热力图及 WS 弹幕房、一起看房间 HTTP+WS（含 Redis 持久化、5 分钟空房宽限与 `leave` 帧）、无鉴权乐观锁 CAS 跨端进度同步、AI 语义检索（无 Key 时自动降级 `local-hybrid`）与无状态封面透传 `/api/v1/img/{path...}`；`WithCORS` 返回 `Access-Control-Allow-Origin: *` 与 `GET/POST/PUT/DELETE/OPTIONS`，两处 WS `CheckOrigin` 均放行跨域，全局挂有每 IP `IPRateLimiter(15, 30)`|`services/api/cmd/server/main.go#L259-L278`、`services/api/internal/transport/catalog_handler.go#L75-L253`、`services/api/internal/transport/catalog_handler.go#L267-L279`、`services/api/internal/transport/danmaku_handler.go#L44-L52`、`services/api/internal/transport/danmaku_hub.go#L27-L73`、`services/api/internal/transport/sync_handler.go#L41-L106`、`services/api/internal/transport/ai_handler.go#L30-L35`、`services/api/internal/transport/watch_party_hub.go#L351-L374`、`services/api/internal/transport/ratelimit.go#L81-L115`|
|F-3|现状|`docs/api/openapi.yaml` 与 `packages/shared-types/src/index.ts` 落后于 `services/api` 实际路由：Web MVP 所需的 `/api/v1/catalog/popular`、季度 `calendar?year=&season=`、`danmaku?all=1`、`/api/v1/sync/*`、`/api/v1/ai/recommend`、`/api/v1/watch-party/*`（含 WS 入站 `leave`）、`/api/v1/ws/danmaku/{episodeId}` 及 `AnimeDetail.aliases`/`DanmakuItem.source`/`ProgressConflictResponse` 存在文档与类型漂移|`docs/api/openapi.yaml#L1-L586`、`packages/shared-types/src/index.ts#L1-L230`、`services/api/internal/domain/catalog.go#L59-L67`、`services/api/internal/domain/danmaku.go#L33-L45`|
|F-4|现状|Android M1/M2 已确定跨端一致的核心协议与视觉语义：剧集身份编码 `resolveEpisode`（含 64 位 `Long` 哈希回绕隔离键）、`tag:<label>` 检索解析 `AnimeSearchQuery`、封面路径提取 `CoverFallbackInterceptor`（Android 优先 `/api/v1/img/` 失败回退 `proxy.redverse.top`）、无重叠弹幕轨道调度 `DanmakuTrackScheduler`（`activeAt` 为线性 `filter`）、一起看防回声与 20s/>2.5s 漂移校准 `WatchPartySyncController`、7 套配色与深浅主题 `Theme.kt`；同时 `apps/desktop` 仅含 Phase 1 基础壳（`<video crossOrigin="anonymous">`、无弹幕/无 WebGL2 Anime4K），`apps/admin` 仅覆盖后台治理且其 Nginx 镜像未配 SPA `try_files` 回退|`apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/model/ResolvedEpisode.kt#L1-L48`、`apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/policy/AnimeSearchQuery.kt#L1-L41`、`apps/android/app/src/main/java/io/github/red060324/kirastream/data/remote/CoverFallbackInterceptor.kt#L9-L99`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/WatchPartySyncController.kt#L1-L108`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/player/danmaku/DanmakuTrackScheduler.kt#L1-L83`、`apps/desktop/src/components/VideoPlayer.tsx#L1-L55`、`apps/admin/Dockerfile#L1-L16`|
|F-5|现状|部署配置分为两套：`deploy/docker-compose.ecs.yml` 负责杭州 ECS 线上生产后端（受 `.github/workflows/deploy-backend.yml` 管理，内存配额 Postgres 256m / Redis 96m / API 256m），`deploy/docker-compose.prod.yml` + `deploy/Caddyfile` 负责含 `caddy` + `api` + `admin` 的全栈自托管模板；当前仓库并行存在 `client-windows`/`client-macos`/`client-ios`/`client-admin`/`client-web` 五个工作树|`deploy/docker-compose.ecs.yml#L1-L97`、`deploy/docker-compose.prod.yml#L1-L50`、`deploy/Caddyfile#L1-L11`|

## 用户现场与影响

当前 `main`（`0817e0a8`）已具备完整的 Go 云端大脑与 Android M1/M2 全套产品体系，但尚无零安装的浏览器用户端。用户希望在不安装原生 App 的前提下，直接通过桌面或移动浏览器访问 KiraStream 公开番剧目录、Kazumi 风格四 Tab 详情、搜番与 AI 导视、实时弹幕与一起看协作、以及跨端观看进度同步。

受影响对象：
- **新增 Web 应用**：`apps/web`（Workspace 包名 `@kirastream/web`，React 19 + TypeScript + Vite + `@kirastream/shared-types`），通过根 `package.json` 自动纳入 `npm run typecheck`、`npm run test`、`npm run build`、`make pre-merge` 与 CI `pre-merge-gate`；同步更新 `package-lock.json` 保障 CI `npm ci` 通过，并需回归验证 `apps/admin/Dockerfile#L5-L7`（仅 COPY `shared-types`/`admin` 执行 `npm ci --workspace=...`）不受锁文件更新影响。
- **跨端契约同步（仅补齐已上线接口，不改 Go 既有业务语义）**：同步 `docs/api/openapi.yaml` 与 `packages/shared-types/src/index.ts` 中 Web MVP 依赖的既有 Go 接口定义（热门列表、季度日历参数、`danmaku?all=1`/WS 帧/`source` 字段、CAS 进度同步与 409 冲突体、AI 推荐请求、一起看 HTTP/WS 含入站 `"leave"` 帧），确保 `apps/desktop` 与 `apps/admin` 零破坏性变更。
- **部署模板**：新增 `apps/web/Dockerfile` 与 SPA `nginx.conf`（支持深度链接回退 `try_files`），并在自托管模板 `deploy/docker-compose.prod.yml` 与 `deploy/Caddyfile` 中规划可选接入；不触碰杭州 ECS 生产 `deploy/docker-compose.ecs.yml` 与 `deploy-backend.yml`。
- **与既有能力基线的关系**：`specs/capabilities/` 当前仅登记 `workflow`、`playback`（Android 分段续播与离线）、`resolution`（Android KMP 与后端目录）、`navigation`（Android 4-Tab/详情）、`diagnostics`（端云诊断与 API 访问日志）。Web 用户端属于新增纯前端消费端能力，**不修改任何 Android/Go 既有能力行为**，并严格遵守 `diagnostics.api-request` 与端云边界（不经 Go 服务端代理第三方音视频流、不采集敏感原文）。

环境区分与限制：
- **本地替代环境**：macOS ARM64、Go `1.22.12`、Node `v26.0.0`、npm `11.12.1`；本地未安装 `playwright`/`chromium`/`google-chrome`，实测覆盖本地 Go API 内存态全中间件栈（`WithAccessLog -> WithCORS -> IPRateLimiter -> ServeMux`）与现有 TS 单测。
- **CI 与线上环境**：GitHub Actions `ubuntu-latest`（Go `1.22`、Node `22`）执行 `make pre-merge`；线上杭州 ECS 运行带 PostgreSQL + Redis + 阿里云百炼/弹弹play 凭据的 Go API 容器，本轮未直接请求线上生产 ECS、真实第三方视频源 CDN，也未在 Docker `node:22-alpine` 实跑 `apps/admin/Dockerfile` 锁文件回归。

## 当前实现和替代解释

为避免「把原生客户端能力硬塞进浏览器导致 CORS/安全红线崩盘」或「低估 Go 后端现有中间件与契约细节」，我们在真实源码和本地运行态 Go API 上验证了 6 组关键事实：

### 1. 反证先行：浏览器端有哪些看似可行但实际会失败的假设？
在启动设计前，我们先针对六个常见误判做证伪检验：

1. **误判 A：“Go 后端已配 `WithCORS`，Web 可以像 Android 一样默认把封面都走 `/api/v1/img/`，或简单用并发数限流回退”**
   - **实验与源码证伪（`E-2`、`E-11`、`E-12`）**：
     - `main.go#L273-L276` 将 `IPRateLimiter(15, 30)` 置于全部路由（含 `/api/v1/img/{path...}`）之前。本地 35 次连续请求实测第 32 次即触发 HTTP `429 RATE_LIMITED`。
     - 与 Android `CoverFallbackInterceptor.kt#L9-L48`（**优先走 ECS `/api/v1/img/`、失败回退 `proxy.redverse.top`**）不同，浏览器单屏渲染 20–40 张卡片若默认全走 `/api/v1/img/`，极易击穿每 IP 15 req/s 桶并饿死同 IP 的业务 JSON 请求。
     - 反过来，若默认走 `proxy.redverse.top/img/r/400/...`（`<img>` 展示无需 CORS 头且走 Cloudflare 30 天缓存），大陆直连 Cloudflare 不可靠时可能经历 10–30s 超时后集中触发 `onError` 回退至 `/api/v1/img/`——此时**仅限制并发数（如 6）在 30ms RTT 下速率仍达 ~200 req/s**，同样瞬间击穿 `IPRateLimiter`，且原生 `<img onError>` **无法观测 HTTP `429` 状态码与 `Retry-After` 头**。
   - **正确策略**：Web 默认优先加载 `proxy.redverse.top/img/r/400/...`（详情主图 `r/800/`）+ `loading="lazy"`，明确披露与 Android 策略反向的取舍（大陆直连 Cloudflare 异常时存在首图超时切换延迟）；回退到 `${apiBase}/api/v1/img/` 必须经过**前端速率令牌桶（如 ≤ 8 req/s、最大突发 10，而非仅限并发数）+ 有限退避重试**，并在自托管部署指南中建议 Caddy/Nginx 对 `/api/v1/img/` 启用缓存。

2. **误判 B：“复用 Android M1/M2 全套产品设计 = 在浏览器直接跑 Kazumi 规则嗅探 + 洛雪 `.js` 五平台音乐”**
   - **标准与机制证伪（`E-9`、`E-13`、`E-14`）**：
     - 浏览器受同源策略（SOP）/CORS 约束，且 WHATWG Fetch 将 `Referer`、`User-Agent`、`Cookie` 列为 **Forbidden Request Headers**；第三方动漫解析站与五大音乐平台（`wy`/`tx`/`kw`/`kg`/`mg`）均不向任意 Web Origin 放行 CORS 且强依赖防盗链头；
     - Android `KazumiRuleEngine` 依赖 `WebViewStreamSniffer` + `OkHttp` + `Jsoup`，`:core-music` 依赖 `quickjs-kt` 原生 `.so` 与无 CORS 限制客户端；仓库红线严禁让 Go 云端服务中转第三方音视频流（`diagnostics/spec.md#L1-L27`）。
   - **正确边界**：Web 端**不做**服务端流代理、**不做**不可用的浏览器端 Kazumi 规则抓源或洛雪五平台音乐抓取；仅在番剧详情「关联」Tab 展示 OP/ED/OST 元数据并诚实引导前往原生客户端。

3. **误判 C：“一起看房间在 Go 后端已支持 WS 跨域，Web 既可用本地文件建房、也能直接播任意 Android 房间，并在 `beforeunload` 发 `leave` 兜底”**
   - **源码与实验证伪（`E-5`、`E-11`）**：
     - **本地文件不可建房**：`watch_party_hub.go#L381-L390` 强校验 `req.StreamURL` 非空且以 `http://` 或 `https://` 开头，否则返回 `400 INVALID_PARAM`；因此本地 `blob:` 文件**无法**调 `POST /api/v1/watch-party/rooms` 建房，仅可用于「加入已有房间后挂载本地同集视频同步跟播」。
     - **原生房间自定义请求头限制**：`WatchPartyRoomView`（`watch_party_hub.go#L61-L73`）携带 `referer`/`userAgent`，浏览器 `<video>` 无法附带自定义头；`/api/v1/watch-party/join?room=CODE`（`watch_party_hub.go#L473-L520`）当前固定重定向至 `kirastream://watch?room=CODE`。
     - **`beforeunload` 发 `leave` 会破坏 5 分钟宽限**：`POST /api/v1/watch-party/rooms/{code}/leave`（`watch_party_hub.go#L359-L374`）仅在 `len(room.clients) == 0` 时删房；真正的主动退房是 WS 入站帧 `{"type":"leave"}`（`watch_party_hub.go#L748-L755`，结构体注释 `L94-L99` 漏写了 `"leave"`）。若在 `beforeunload` 发 `"leave"`，用户 `F5` 刷新或移动端切后台卸载页面会直接销毁房间，彻底破坏 `watch_party_hub.go#L674-L693` 的 5 分钟空房宽限与 `clientId` 静默接管机制。
   - **正确策略**：Web 建房限定合法 `http(s)://` 演示流/直链；加入含非空 `referer`/`userAgent` 或解码失败的房间时，给出透明边界提示并支持留在房间同步聊天/进度轴或挂载本地视频同步跟播；**仅显式点击「退出房间」按钮**才发送 WS `{"type":"leave"}` + 关连接（离线时回退 `POST /leave`），页面刷新/切后台绝不发 `leave`，保留持久 `clientId` 并在 `visibilitychange`/`online` 时触发重连接管。

4. **误判 D：“在 Web MVP 照搬 `<video crossOrigin=\"anonymous\">` 播放直链，或直接上 WebGL2 Anime4K，并依赖 `demoStreamUrl` 开箱即播”**
   - **源码与标准证伪（`E-8`、`E-13`、`E-14`、`E-15`）**：
     - MVP 采用独立 Canvas 2D 覆盖层绘弹幕（**不读视频像素、不做 WebGL2 `texImage2D`**）。只要 `<video>` **不设置 `crossOrigin` 属性**，大量无 `Access-Control-Allow-Origin` 头但无防盗链的普通 HTTPS MP4/WebM 直链均可原生播放；若照搬 `apps/desktop/src/components/VideoPlayer.tsx#L47` 的 `crossOrigin="anonymous"`，反而会导致所有无 CORS 头的普通直链被浏览器直接拒播！
     - `DefaultDemoStreamURL`（`catalog_service.go#L15-L20`）指向 `https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4`，在中国大陆常规网络下不可达——不能假定国内用户点开演示流必然秒播，必须将**本地视频文件（同源 `blob:` URL，零网络/零 CORS 障碍）**与**自备 HTTPS 直链**作为一等播放入口，同时对演示流超时/加载失败给出明确网络提示。
     - WebGL2 Anime4K 对无 CORS 头的跨域视频会触发 `SecurityError`，且 `apps/desktop` 自身尚处 Phase 3 占位，留待 Web Phase 2。

5. **误判 E：“公网零安装 Web 端可以直接像单机 App 一样默认用 `profileId=\"default\"` 读写 `/api/v1/sync/*`，且无需额外安全护栏”**
   - **源码与实验证伪（`E-2`、`E-11`、`E-16`）**：
     - `sync_handler.go#L41-L106` 与 `sync_store.go#L34-L39` 无任何用户认证；空 `profileId` 统一落入 `"default"`，且 `GET /api/v1/sync/history?profileId=*` 可枚举全库同步记录（`apps/admin/src/api/adminApi.ts#L40` 已在用）。
     - 若公网零安装 Web 默认向 `"default"` 读写，所有匿名访客会互相看到并覆盖彼此的观看进度，且持续互相触发 `409 VERSION_CONFLICT`！
     - 此外，HTTPS 部署的 Web SPA 会受浏览器 **Mixed Content** 拦截（无法播放 `http://` 媒体流、无法连接自定义 `http://`/`ws://` API 且 `ws://` 会直接抛 `SecurityError`）；外部链接 `officialSites[].url`、自定义 `streamUrl`、`apiBaseUrl` 必须校验 `http:`/`https:` 协议白名单防 `javascript:`/`data:` XSS；弹幕与聊天正文严禁 `dangerouslySetInnerHTML`，一律以 React 纯文本或 Canvas `fillText` 渲染；`localStorage` 需 `try/catch` 内存降级兼容 Safari 隐私模式或配额满场景。
   - **正确策略**：Web 默认采用**纯本地进度存储（不写共享 `"default"`）**，仅当用户在设置页显式生成高熵随机同步 ID 或手动输入与 Android/Desktop 一致的 `profileId` 并开启云同步时才调用 `/api/v1/sync/*`，同时明确提示“同步 ID 为无密码共享标识，请勿使用易猜测短词”（此默认隔离策略列为待用户确认决策点）。

6. **误判 F：“JS `number` 只要满足 `Number.isSafeInteger` 就能 1:1 复现 Android `ResolvedEpisode.kt` 的三段主键”**
   - **源码证伪（`E-7`）**：
     - 虽然 `ResolvedEpisode.kt#L24-L35` 输出的最终 `episodeId` 均 `< 9*10^15 < Number.MAX_SAFE_INTEGER`（`9_007_199_254_740_991`），但第三段隔离键计算为：
       `val token = "$subject|$title|$index".fold(17L) { acc, char -> 31 * acc + char.code }`
       `8_000_000_000_000_000L + (token.ushr(1) % 1_000_000_000_000_000L)`
     - Kotlin `Long` 为有符号 64 位整数回绕运算且 `ushr(1)` 为 64 位无符号右移。长度超过 ~10 字符的剧集串在 `fold` 中间步骤即突破 IEEE-754 53 位精度，若用 JS `number` 或 32 位 `Math.imul` 计算，SP/OVA/未匹配剧集的 `episodeId` 将与 Android 完全分叉，导致弹幕与跨端进度静默割裂！
   - **正确策略**：`episodeIdentity.ts` 必须使用 `BigInt` 配合 `BigInt.asIntN(64, 31n * acc + BigInt(charCode))` 与 `(BigInt.asUintN(64, token) >> 1n) % 1_000_000_000_000_000n` 精确复现 64 位 `Long` 溢出与无符号右移，最终再转回安全 `number`（校验 `Number.isSafeInteger`），并用含长中文标题的 Kotlin 黄金对照用例锁死一致性。

### 2. Go 云端服务复用矩阵与契约漂移分析
通过扫描 `services/api/internal/transport/` 与实测运行态（`E-1`–`E-6`、`E-11`），Web 端可 **100% 复用现有 Go API（零新增后端路由、零新增数据库表/Redis Key）**：

| Web MVP 能力域 | 复用的既有 Go 接口 | CORS / WS 实测 | `openapi.yaml` 现状 | `shared-types` 现状 |
|---|---|---|---|---|
| 番剧热门发现 | `GET /api/v1/catalog/popular?sort=&tag=&limit=&offset=` | `ACAO: *` | **缺失** | **缺失** |
| 每日放送 & 季度切换 | `GET /api/v1/catalog/calendar` & `?year=&season=` | `ACAO: *` | 缺 `year`/`season` | 已有 `CalendarResponse` |
| 番剧四 Tab 详情 | `GET /api/v1/catalog/animes/{bgmId}` + `/relations` + `/characters` | `ACAO: *` | 缺 `aliases` | 缺 `aliases` |
| 精确/Tag 搜番 | `GET /api/v1/catalog/search?q=&tag=&limit=` | `ACAO: *` | 已有 | 已有 |
| AI 语义导视 | `POST /api/v1/ai/recommend`（无 Key 降级 `local-hybrid`） | `ACAO: *` (200) | **缺失** | 缺 `AiRecommendRequest` |
| 全集/分桶弹幕 & 热力图 | `GET /api/v1/danmaku/{episodeId}?all=1`（或 `?bucket=N`）+ `POST /danmaku/{episodeId}` + `/heatmap` + `WS /api/v1/ws/danmaku/{episodeId}` | `ACAO: *` / WS `101` | 缺 `all`/`dandanEpisodeId`/`source`/WS | 缺 `source`/WS 帧 |
| 一起看房间协作 | `POST /api/v1/watch-party/rooms` + `GET /rooms/{code}` + `POST /leave` + `GET /join` + `WS /watch-party/ws` | `ACAO: *` / WS `101` | **缺失** | **缺失（含入站 `leave`）** |
| 跨端进度同步 (CAS) | `GET/PUT /api/v1/sync/progress/{episodeId}` + `GET /api/v1/sync/history` | `OPTIONS 204` / `PUT 200/409` | **缺失** | 缺 `ProgressConflictResponse` |
| 封面异常回退 | `GET /api/v1/img/{path...}`（仅在 `proxy.redverse.top` 失败时按速率令牌桶回退） | `ACAO: *` | 已有 | 已有 `CoverPath` |

说明：
- `GET /api/v1/danmaku-sources/search` 与 `GET /api/v1/danmaku-sources/anime/{animeId}` 虽已存在于 `danmaku_handler.go#L45-L46`，但手动切换外部弹弹play 源不属于 Web MVP 必做范围（服务端 `GET /api/v1/danmaku/{episodeId}?all=1` 已内置自动外部弹幕聚合与 AC 屏蔽过滤），故不纳入本期 Web UI（仅在后续按需扩展）。
- 弹幕拉取优先用 `GET /api/v1/danmaku/{episodeId}?all=1`（单请求拉取整集，大幅节省 `IPRateLimiter(15, 30)` 配额，并保留按桶回退支持）；发送弹幕采用 `POST /api/v1/danmaku/{episodeId}` 以获取明确校验错误反馈（因 WS `send_danmaku` 在 `danmaku_handler.go#L213` 会静默丢弃错误），并按 `item.id` 对 WS 回推广播去重。
- 弹幕调度方面，Android `DanmakuTrackScheduler.kt#L60-L69` 的 `activeAt` 为线性 `filter`；面对弹弹play 单集最高 `3000` 条弹幕（`dandanplay_client.go#L25`），Web TS 领域核沿用其无重叠多轨分配算法，并额外以时间排序二分/游标检索优化 60fps 帧绘制性能（明确作为 Web 端性能增强而非“与 Android 相同实现”）。

### 3. 技术栈与多端架构切分评估
- **Web 技术栈（对齐 `apps/web/README.md`、`apps/desktop`、`apps/admin`）**：
  - **核心框架**：React 19 + TypeScript 5.7（Strict）+ Vite 6 + `@kirastream/shared-types`（直接复用 monorepo 已有依赖版本，零工具链分裂）。
  - **数据请求与状态**：`@tanstack/react-query`（服务态缓存、AbortSignal 取消过期请求、分页、重试）+ `zustand`（轻量 UI/播放器瞬态与本地偏好，高频视频时间轴进度走 Ref 不触发整页重绘）+ `lucide-react` 图标库。
  - **路由**：`react-router-dom`（支持可分享/可刷新/可前进后退的真实 URL：`/` 番剧发现、`/calendar` 每日放送、`/search?q=&tag=&tab=ai` 双栏搜索、`/anime/:bgmId` 四 Tab 详情、`/watch/:episodeId` 放映室、`/watch-party/:code` 一起看直达、`/library` 收藏与同步历史、`/settings` 外观/弹幕/API 与同步 Profile 设置）。
  - **样式与视觉**：纯 CSS Custom Properties（语义 Token 复用 Android `Theme.kt` 的 7 套配色 + 浅色/深色/跟随系统三模，零重型 UI 框架膨胀），响应式布局（桌面端左侧导航栏 + 移动端底部导航栏，只放 Web 真实可用入口，不留空壳死按钮）。
- **与并行工作树（Win / Mac / iOS / Admin / Android）的清晰定位切分**：

| 方向 / 路径 | 目标形态 | 核心独占能力（浏览器无法替代） | 共享基线 |
|---|---|---|---|
| **Android (`apps/android`)** | 移动原生主力（KMP + Compose + Media3） | Kazumi 规则 WebView 嗅探、MP4 并发 Range + 离线下载、QuickJS 洛雪音乐 + 后台 `MediaSessionService` | `openapi.yaml` + Go API + KMP 核 |
| **Win / Mac (`apps/desktop`)** | 桌面原生客户端（Electron / 未来 KMP Desktop） | 本地 `127.0.0.1` HTTP 206 代理（注入 `Referer`/`UA`/Cookie 突破 CORS）、本地大文件 16MB MD5、桌面规则引擎/离线缓存、GPU WebGL2 Anime4K | `openapi.yaml` + `shared-types` |
| **iOS (`apps/ios`)** | 苹果原生端（SwiftUI + AVFoundation + KMP `iosArm64`） | `AVAssetResourceLoaderDelegate` 自定义头流代理、Metal 着色器、系统 PiP 与后台音频 | `openapi.yaml` + KMP 核 |
| **Admin (`apps/admin`)** | 运营治理后台（React 19 + Vite） | `X-Admin-Token` 鉴权、AC 词库热更、AI 向量重建、全员同步审计 | `openapi.yaml` + `shared-types` |
| **Web (`apps/web`, 方向 C)** | **零安装浏览器用户端（React 19 + Vite SPA）** | **打开 URL 即用的公开番剧发现/四 Tab 详情/AI 导视、可分享链接、本地文件+无防盗链直链+演示流放映、实时弹幕与一起看协作、可选跨端进度同步** | `openapi.yaml` + `shared-types`（零 KMP/Electron 耦合、零后端流代理） |

### 4. 部署方案与 E2E 验证方案评估
- **部署方案**：
  - **静态产物 + 容器镜像**：`apps/web/Dockerfile`（`node:22-alpine` 构建 `@kirastream/shared-types` + `@kirastream/web` -> `nginx:1.27-alpine` 托管静态文件，内置 `nginx.conf` 配置 `try_files $uri $uri/ /index.html;` 解决 SPA 深度链接 404 问题，静态哈希资源长缓存 `immutable`，`index.html` 设 `no-cache`）。
  - **API 寻址双模式与反代要求**：
    1. 同域反代模式（推荐自托管）：反代须同时转发 `/api/` **与 `/healthz`** 到 `api:8080`（避免健康检查命中 SPA `try_files` 返回 HTML），对 WS 路径开启 `Upgrade`/`Connection` 且设 `proxy_read_timeout >= 75s`（高于 Go `wsPongWait = 60s`），并正确透传客户端真实 IP 至 `X-Forwarded-For`（否则 `ratelimit.go#L101-L115` 会让全站共用反代容器单一 15 req/s 桶）；同时可对 `/api/v1/img/` 加代理缓存缓解 ECS 限流。
    2. 跨域独立托管模式（Cloudflare Pages / Vercel / 独立子域）：配置 `VITE_API_BASE_URL=https://api.example.com`，并允许用户在设置页覆盖自建 HTTPS API 地址（HTTPS 站点下对 `http://` 地址提前拦截提示 Mixed Content）。
  - **自托管编排**：在 `deploy/docker-compose.prod.yml` 与 `deploy/Caddyfile` 可选新增 `web` 服务与 `{$WEB_DOMAIN}`；严禁在本期擅自修改杭州 ECS 线上 `deploy/docker-compose.ecs.yml` 与 `deploy-backend.yml`。
- **分级测试与 E2E 验证方案**：
  - **L1（刚性门禁：`make pre-merge` + 显式构建）**：
    - `make pre-merge` 覆盖 `compliance-scan`（注意 `compliance_scan.sh#L26` 仅排除 `*.test.ts`/`*.spec.ts`，Web 测试文件统一采用 `.test.ts` 命名或同步扩展排除 `.test.tsx`）、`vet-go`、`test-go`、`typecheck`（全 workspace 零错误）、`test-ts`（Vitest 单元 + jsdom DOM 集成测试，覆盖 64 位 `BigInt` 剧集 ID 黄金用例、`tag:`、弹幕调度与去重、一起看防回声/漂移/刷新不发 `leave`、CAS 409、封面速率令牌桶回退、URL 协议防 XSS、`localStorage` 降级与组件卸载清理）；
    - **显式补充验证（现行 `Makefile#L38` `pre-merge` 不含 `build`）**：执行 `npm run build --workspace=@kirastream/web` 验证生产 Vite 打包，以及锁文件兼容回归核验（确保更新 `package-lock.json` 后 `apps/admin/Dockerfile` 的 `npm ci --workspace=...` 仍成功）。
  - **L2（浏览器 E2E 闭环验证）**：
    - 面向本地启动的真实 Go API + Vite Preview 编写 Playwright E2E 剧本（使用本地测试 MP4 fixture 规避大陆 `googleapis.com` 不可达），覆盖「发现/日历 -> 详情四 Tab & 标签跳搜索 -> AI 导视 -> 放映室加载本地流 + 发弹幕收 WS -> 建房/进房一起看 -> 显式开启同步 ID 写入与 409 刷新」。
    - **环境透明标注**：当前本机与现行 `.github/workflows/ci.yml` 未预装 Playwright/Chromium，是否纳入 CI Job 列为待用户确认决策项。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/web/README.md#L1-L9|Base|核对 `apps/web` 当前状态与规划技术栈|当前仅含占位 README，规划栈为 React 19 + TypeScript + Vite + `@kirastream/shared-types`|
|E-2|源码|services/api/cmd/server/main.go#L259-L278|Base|核查 Go API 全部路由注册与中间件包装顺序|`mux` 注册 healthz/version/catalog/danmaku/sync/admin/ai/watch-party/img；L273-L276 包装 `WithAccessLog -> WithCORS -> IPRateLimiter(15, 30) -> ServeMux`|
|E-3|源码|services/api/internal/transport/catalog_handler.go#L75-L279|Base|核对目录全路由与 `WithCORS` 实现|注册 calendar/popular/detail/relations/characters/search/sync；L267-L279 `WithCORS` 返回 `ACAO: *` 及 `GET/POST/PUT/DELETE/OPTIONS`|
|E-4|源码|services/api/internal/transport/danmaku_hub.go#L27-L73|Base|核对弹幕 WS 协议帧与跨域放行；并核对 `danmaku_hub.go#L251-L266` 与 `danmaku_handler.go#L106-L216`|`CheckOrigin` 返回 `true`；支持 `danmaku`/`room_stats`/`sync_state`/`send_danmaku`；`GET ?all=1` 可单次拉全集；WS `send_danmaku` 静默忽略校验错|
|E-5|源码|services/api/internal/transport/watch_party_hub.go#L61-L99|Base|核对一起看 DTO、路由（L351-L390）、落地页（L473-L520）及宽限/退房（L674-L756）|房间含 `streamUrl`/`referer`/`userAgent`；建房要求 `http(s)://`；`/join` 跳 `kirastream://`；显式退房走 WS `"leave"`，非显式断连进 5 分钟宽限|
|E-6|源码|docs/api/openapi.yaml#L1-L586|Base|对比 OpenAPI、shared-types（`packages/shared-types/src/index.ts#L1-L230`）与 Go 源码|缺失 `/catalog/popular`、季度参数、`danmaku?all=1`、`/sync/*`、`/ai/recommend`、`/watch-party/*`、WS 与 `aliases`/`source`/`ProgressConflictResponse`|
|E-7|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/domain/model/ResolvedEpisode.kt#L1-L48|Base|核对跨端剧集 ID 编码与搜索/弹幕/同步算法|`resolveEpisode` 隔离键用 64 位 `Long` 哈希与 `ushr(1)`（JS 需 `BigInt`）；另核对 `AnimeSearchQuery.kt#L1-L41`、`DanmakuTrackScheduler.kt#L1-L83`（线性 `filter`）、`WatchPartySyncController.kt#L1-L108`|
|E-8|源码|apps/desktop/src/components/VideoPlayer.tsx#L1-L55|Base|核查现有 Desktop 播放器实现与资源清理模式|Desktop 使用 `<video crossOrigin="anonymous">` + 卸载 `pause/removeAttribute/load`，WebGL2 Anime4K 仍为 Phase 3 占位|
|E-9|源码|specs/capabilities/diagnostics/spec.md#L1-L27|Base|核对端云边界与隐私/媒体红线|明确禁止 Go 自有服务代理第三方媒体或采集端侧媒体地址与敏感原文|
|E-10|源码|package.json#L1-L19|Base|核对 Workspace、门禁脚本、Docker 与 CI（`Makefile#L36-L40`、`.github/workflows/ci.yml#L33-L65`、`compliance_scan.sh#L26`）|`workspaces` 含 `apps/*`；`pre-merge` 不含 `npm run build`；`compliance_scan.sh` 仅排除 `*.test.ts`/`*.spec.ts`；`apps/admin/Dockerfile#L5-L16` 缺 SPA `try_files` 且执行 `npm ci --workspace=...`|
|E-11|实验|evidence/web-api-cors-and-contract-audit.txt|本地替代环境：macOS ARM64、Go 1.22.12、Node v26.0.0、Base `0817e0a8`|运行 `make test-quick`、`npm run test`、契约漂移脚本，并启动本地 Go API 实测 CORS 预检、AI 降级推荐、Sync CAS 200/409、WatchParty 建房、跨域 WS 101 握手与 35 次突击限流|基线全绿；CORS 204/WS 101/CAS 409/AI `local-hybrid` 全部通过；35 次连续请求第 32 次命中 `429`；共检出 22 条 Go 路由未入 `openapi.yaml`（11 条属 Web MVP + 2 条外部弹幕源可选）|
|E-12|源码|services/api/internal/repository/bangumi_client.go#L842-L869|Base|核查封面 URL 归一化、Android 封面回退链（`CoverFallbackInterceptor.kt#L9-L99`）与限流 IP 提取（`ratelimit.go#L81-L115`）|服务端输出 `proxy.redverse.top/img/...`；Android 优先 `/api/v1/img/` 失败回退 `proxy.redverse.top`；服务端限流按 `X-Forwarded-For` 首 IP 计桶|
|E-13|外部|https://developer.mozilla.org/en-US/docs/Glossary/Forbidden_request_header|MDN Web Docs (WHATWG Fetch)，2026-12-24 核对|核对浏览器端自定义 `Referer`/`User-Agent`/`Cookie` 与 CORS 限制|`Referer`/`User-Agent`/`Cookie` 属浏览器禁止设置的请求头；无有效 CORS 头的跨域 `<video>` 不可被 WebGL2 `texImage2D` 读取（触发 `SecurityError`），但不设 `crossOrigin` 时仍可原生播放普通直链|
|E-14|外部|https://developer.mozilla.org/en-US/docs/Web/HTML/Element/video|MDN Web Docs，2026-12-24 核对|核对主流桌面/移动浏览器原生 `<video>` 容器、HLS 与混合内容边界|MP4(H.264/AAC)/WebM 全浏览器原生支持；HLS(`.m3u8`) 仅 Safari/iOS WebKit 原生支持，Chrome/Firefox/Edge 需 MSE + `hls.js` 且受 CORS 限制；HTTPS 页面会拦截 `http://` 混合内容|
|E-15|源码|services/api/internal/service/catalog_service.go#L15-L20|Base|核查默认演示流地址与弹弹play 弹幕规模（`dandanplay_client.go#L20-L26`）|`DefaultDemoStreamURL` 为 `commondatastorage.googleapis.com/.../BigBuckBunny.mp4`（大陆常规网络不可达）；弹弹play 单集上限 `3000` 条|
|E-16|源码|services/api/internal/transport/sync_handler.go#L41-L106|Base|核查跨端进度同步鉴权与默认 Profile（`sync_store.go#L34-L39`、`apps/admin/src/api/adminApi.ts#L40`）|`/api/v1/sync/*` 零鉴权；空 `profileId` 统一归 `"default"`；`profileId=*` 可枚举全库历史|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|现有 Go 云端服务已具备 Web MVP 全部核心 REST/WS 能力且 CORS/WS 跨域已放行，无需新建 Go 业务接口或新增 DB/Redis 存储，但 `docs/api/openapi.yaml` 与 `packages/shared-types` 存在显著漂移（含 WatchParty 入站 `"leave"` 帧），必须按 `kirastream-contract-bridge` 先补齐契约|E-2 E-3 E-4 E-5 E-6 E-11|实施契约同步后以 `npm run typecheck` 验证 `shared-types`/`admin`/`desktop`/`web` 零回归|是|
|R-2|已验证|Go 后端全局挂有每 IP `IPRateLimiter(15, 30)`，第 32 次突发即返回 `429` 且 `<img onError>` 不可观测状态码；Web 封面需反转 Android 顺序（默认走 `proxy.redverse.top/img/r/400/...` + `loading="lazy"`），回退 `/api/v1/img/` 必须走前端速率令牌桶（如 ≤ 8 req/s）而非仅并发限流，并接受大陆直连 Cloudflare 异常时的首图切换延迟|E-2 E-11 E-12|单测验证首屏 40 卡零 `/api/v1/img/` 请求，以及集中失败时回退速率严格受令牌桶约束|是|
|R-3|已验证|受浏览器 SOP/CORS、Forbidden Headers、HTTPS Mixed Content 及仓库禁止服务端流代理红线约束，Web 不做 Kazumi 抓源与洛雪五平台音乐；`<video>` 在不做 WebGL2 像素读取的 MVP 中应**不设 `crossOrigin`** 以兼容普通无防盗链 HTTPS 直链，同时把本地文件设为与直链并列的一等入口（缓解 `googleapis.com` 演示流在大陆不可达）；一起看仅支持 `http(s)://` 建房（本地文件可加入跟播），且严禁在 `beforeunload` 发 `"leave"` 以保护 5 分钟空房宽限|E-5 E-8 E-9 E-11 E-13 E-14 E-15|若未来需浏览器端以本地文件建房或播任意第三方防盗链流，须单独评估 Go 协议调整或本地伴侣代理（属 Desktop 定位）|是|
|R-4|已验证|Android 核心纯函数协议可在 TypeScript 领域核中精确复现并共享后端弹幕池与观看进度，其中 `resolveEpisode` 隔离键必须使用 `BigInt` 模拟 64 位 `Long` 溢出与无符号右移，弹幕查询在沿用无重叠调度前提下以二分/游标优化应对单集 3000 条弹幕|E-7 E-11 E-15|编写含长中文标题 64 位溢出的 Kotlin-TS 黄金对照测试|否|
|R-5|已验证|`/api/v1/sync/*` 零鉴权且默认落 `"default"`、`profileId=*` 可枚举，公网 Web 绝不能默认读写 `"default"`；须默认纯本地存储，仅在用户显式配置同步 ID（或生成高熵随机 ID）并确认无密码共享提示后启用云同步；同时全站外部 URL 限 `http:`/`https:` 白名单且禁 `dangerouslySetInnerHTML`|E-11 E-16|单测断言首次访问零 `PUT /api/v1/sync/*` 写入、恶意 `javascript:` 链接被拦截、弹幕文本原样转义|是|
|R-6|已验证|`apps/web` 落地后由根 `package.json` 自动纳入 `make pre-merge`（不含 `build`）与 CI `pre-merge-gate`，须同步更新 `package-lock.json` 并回归验证 `apps/admin/Dockerfile`；同域反代需覆 `/api/` + `/healthz` + WS 超时 >= 75s + `X-Forwarded-For`；当前本机与 CI 未预装 Playwright/Chromium|E-1 E-10 E-11 E-12|在部署配置与门禁清单中显式补齐 `vite build`、`.test.ts` 命名/扫描对齐及 Docker 锁文件验证|是|
|R-7|未知|线上杭州 ECS 在大陆多运营商下直连 `proxy.redverse.top` 与 `googleapis.com` 演示流的实时连通率、用户自备直链在多浏览器（Safari vs Chrome）编解码表现、以及 Docker `node:22-alpine` 下 `apps/admin/Dockerfile` 实跑结果无法在当前纯离线调研阶段穷尽|E-11 E-14 E-15|保持封面速率受控回退、本地视频一等入口与清晰媒体错误诊断，并在实施阶段补跑 Docker 构建与实机抽检|否|

## 选择与限制

### 候选方案对照

|维度|方案 A：最小零安装伴侣 + 浏览器放映室 MVP（推荐）|方案 B：直接复刻 Android M1+M2 全量 UI（含音乐 Tab + WebGL2 Anime4K）|方案 C：仅只读目录展示页（无播放器/弹幕/一起看/同步）|
|---|---|---|---|
|覆盖能力|热门/日历/季度、双栏搜索（`tag:` + AI 导视）、Kazumi 四 Tab 详情、HTML5 `<video>`（不设 `crossOrigin`：本地文件 + 无防盗链 HTTPS 直链 + 演示流）+ Canvas 2D 全集/实时弹幕与 5s 热力图、一起看房间（`http(s)` 建房 + 任意房加入/聊天/本地文件跟播 + 刷新保宽限）、可选同步 ID 的 CAS 跨端进度同步、本地收藏与 7 套主题|额外塞入音乐发现/榜单/播歌（浏览器 CORS 必挂或被迫走非法代理）、WebGL2 Anime4K 多 Pass 着色器（跨域视频直接 `SecurityError`）|仅浏览目录与详情，不接弹幕/一起看/进度同步|
|架构与合规风险|**低**：零服务端媒体代理、零伪功能、100% 复用现有 Go API 且补齐无鉴权同步隔离与速率受控封面回退|**极高**：违反浏览器 CORS 与禁止请求头物理限制，或被迫违背无服务端流代理宪法|**低**，但未充分利用 Go 后端已交付的弹幕/WS 一起看/跨端同步能力|
|与 Win/Mac/iOS 切分|边界清晰：Web 承担零安装发现、链接直达、一起看协作与本地/直链放映；复杂规则抓源/HTTP 206 代理/离线/音乐脚本留给原生客户端|与 Desktop/Android 严重重叠且体验劣质|Web 价值过薄，无法承接一起看协作与跨端续播|

### 需在正式提案交稿时向用户确认的关键产品决策（不擅自替用户拍板）
1. **决策点 1（Web 端导航结构与音乐边界）**：推荐 4 个全部真实可用的导航项（桌面侧栏 / 移动底栏）：**「番剧 / 搜索 / 一起看 / 收藏与设置」**（番剧详情「关联」Tab 保留 OP/ED/OST 元数据并引导使用原生端），不设空壳音乐 Tab。备选：保留占位「音乐」Tab 对齐 Android 4-Tab 名称但仅展示原生端引导。
2. **决策点 2（跨端进度同步 `profileId` 默认隔离策略）**：因 Go `/api/v1/sync/*` 零鉴权且空值落入全局 `"default"`，推荐 Web **默认纯本地记录观看进度**，仅在用户显式生成高熵随机同步 ID 或输入跨端同步 ID 并开启云同步后才写入 `/api/v1/sync/*`（附无密码共享提示）。备选：首次访问即自动生成随机 `profileId` 默认开启云同步。
3. **决策点 3（播放器 HLS 与 WebGL2 Anime4K 范围）**：推荐 MVP 优先落地 **HTML5 `<video>`（不设 `crossOrigin`，支持本地文件 + 普通 HTTPS MP4/WebM 直链 + 演示流）+ Canvas 2D 无重叠弹幕 + 5s 热力图**，`hls.js` 与 WebGL2 Anime4K 留待 Phase 2。备选：在 MVP 引入轻量 `hls.js` 扩展 Chrome/Firefox 对 CORS 兼容 `.m3u8` 的支持。
4. **决策点 4（一起看落地页 `/api/v1/watch-party/join` 与 Go 后端零改动边界）**：推荐 MVP 保持 Go 后端零业务改动（Web 通过 `/watch-party/:code` 分享或输入 6 位房间号加入，本地文件仅用于加入跟播不建房）。备选：允许在 Go 后端新增可选环境变量 `KIRASTREAM_WEB_BASE_URL` 使 `/join` 落地页同时提供「在浏览器加入」按钮。
5. **决策点 5（E2E 测试门禁与自托管部署范围）**：推荐将 **Vitest 单元 + jsdom DOM 集成 + `vite build` + `make pre-merge`** 设为刚性必过门禁，提供按需可跑的 Playwright 浏览器 E2E 剧本（使用本地 MP4 fixture）及 `apps/web/Dockerfile` + 可选 `docker-compose.prod.yml`/`Caddyfile` 模板；不碰 ECS 生产 `docker-compose.ecs.yml`。备选：在 `.github/workflows/ci.yml` 新增独立 Playwright Chromium E2E Job。

> **后续会话裁定注记（对应 `U-5`、`U-6`）**：在 2026-12-25 至 2026-12-26 的正式讨论中，用户已明确拍板其中 6 项——引入 `hls.js`（决策点 3 备选 B，见 `U-5`）、Web MVP 先不做音乐与采用安卓简洁朴素风格、默认纯本地进度同步、Go 后端零改动、Playwright 仅交付文档不改 CI 及暂缓 4 项可选增强（见 `U-6`）；仅自托管部署文件范围（默认仅交付独立 `apps/web/Dockerfile` + `nginx.conf`，不动共享 `deploy/`）留待正式草案最终审批一并确认。

### 残余风险与回退边界
- 大陆直连 `proxy.redverse.top` 不可靠时首屏封面会经历浏览器超时后再经前端令牌桶回退 `/api/v1/img/`；自托管用户可通过反代缓存 `/api/v1/img/` 进一步提速。
- 本期不改数据库迁移与 ECS 生产部署文件；整项 Web 变更完全隔离在 `apps/web` + 增量契约文档/类型 + 可选部署模板，随时可单 PR 整体回退且对 Android/Go/Admin/Desktop 零影响。
