# 交付记录

Digest: f50ef79d5520b7389bb9bbca543d49158e889ec7eabf64cf5cf0b1f25fed43b8

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS ARM64 / Node v22.24.0 & v26.0.0 / Go 1.22.12|解析 `docs/api/openapi.yaml` 校验 11 条 Web MVP 路由与 19 个核心 schema、比对 `@kirastream/shared-types` 与 Go `services/api/internal/{transport,domain}/*.go` JSON tag，执行全仓 `npm run typecheck` 与 `make test-go`（`-race`）|20 条路径与 36 个 schema 校验通过、19 组结构体及 `LeaveWatchPartyResponse` 字段三方零漂移；当前主干全部 3 个活跃 TS workspace（`@kirastream/shared-types` / `@kirastream/admin` / `@kirastream/web`，原 `apps/desktop` 已于主干移除）零报错；Go 6 个测试包 `-race` 全部通过|`apps/web/src/contracts.test.ts` + `make pre-merge` 实跑输出|PASS|
|V-2.a|Vitest 3.2.7 (jsdom 26.1.0)|构造 `PopularResponse.items: null`、含/不含 `aliases`、负数 `id: -123456` / 雪花 `id: 1840000000000000` / `bucket: -1` / `source`、`409 ProgressConflictResponse`、`LeaveWatchPartyResponse` 与两套 WS 帧（WatchParty 扁平含 `"leave"` vs Danmaku 嵌套）|全部载荷无损解析，`null` 切片稳定归一化为 `[]`，负数与 >32 位安全整数 `id` 原样保留，零 `any`/`@ts-ignore`|`apps/web/src/contracts.test.ts` + `apps/web/src/api/adapters.test.ts`|PASS|
|V-3.a|macOS ARM64 / Vitest 3.2.7 / Bash|执行 `npm run test --workspace=@kirastream/admin`、`npm run test --workspace=@kirastream/web` 与 `make compliance-scan`（注：主干合并前已移除原 Electron `@kirastream/desktop`）|`@kirastream/admin` 2/2 通过、`@kirastream/web` 5 文件 33/33 通过，`compliance_scan.sh` 零违规|`make pre-merge` 实跑输出|PASS|
|V-4.a|Vitest 3.2.7 + React Testing Library (jsdom)|Mock 多页热门（40 卡第一页 + 第二页 `hasMore: false`）与季度日历，遍历翻页、`/calendar` 深度链接与 `season=2` 切换|全部请求指向 Go API（零 `api.bgm.tv`）；40 卡封面均为 `proxy.redverse.top/img/r/400/` + `loading="lazy"` 且零 `/api/v1/img/`；翻页至 `hasMore: false` 隐藏加载更多；季度传 `season=2`|`apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-5.a|Vitest 3.2.7 虚拟时钟 (jsdom)|28 张合法封面 + 1 张非 Bangumi 域名 + 1 张含 `..` 路径触发集中 `onError`（含二次失败与排队中卸载组件），并模拟目录 `503` 重试|任意 1000ms 滑动窗口内 `/api/v1/img/` 许可严格 `<= 8`；二次失败即切占位图；非白名单/`..`（含 `%2e%2e`）零代理请求；卸载后排队数归 0 推进 5s 零幽灵请求；`503` 重试恢复|`apps/web/src/domain/domain.test.ts` + `apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-6.a|Vitest 3.2.7 + MemoryRouter (jsdom)|遍历渲染 4 入口导航壳与未知路径 `/unknown-route`|侧栏/底栏均为「番剧 / 搜索 / 一起看 / 同步历史」4 真实入口、零音乐 Tab 与零 `/api/v1/admin` 入口；`/unknown-route` 渲染 404 页与 `/` 首页链接|`apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-7.a|Vitest 3.2.7 + RTL (jsdom)|访问 `/anime/400602`，检查外链属性、依次操作概览/选集/关联/角色四区|合法官方外链带 `rel="noopener noreferrer"`；角色 Tab 首次点击请求 1 次二次切回命中缓存；关联 OP/ED/OST 展示原生端提示且 DOM 零 `<audio>`/`<video>`；点第 1 话跳转 `/watch/40060201?bgmId=400602`|`apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-8.a|Vitest 3.2.7 + RTL (jsdom)|注入 `javascript:`/`data:`/`file:` 外链；`bgmId=100` 角色未返回时切 `bgmId=200`；搜索提交空白、`tag：科幻 青春` 与自然语言 AI 导视|三类恶意外链均被拦截不渲染 `<a>`；`100` 请求 `AbortSignal.aborted === true` 且晚返回不污染 `200`；空白搜索 0 请求；`tag：` 准确拆出 `tag=科幻&q=青春`；AI 导视返回 `local-hybrid` 结果并直达详情|`apps/web/src/domain/domain.test.ts` + `apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-9.a|Vitest 3.2.7 + RTL (jsdom)|访问 `/anime/abc`、Mock 主详情 `404` 及 `/relations` 首次 `503` 二次成功|非法 `bgmId` 与主详情 `404` 呈现可读错误页与返回首页入口；`/relations` `503` 局部报错不白屏且点击重试恢复|`apps/web/src/pages/catalog-detail-search.test.ts`|PASS|
|V-10.a|Vitest 3.2.7|执行 Kotlin `ResolvedEpisode.kt` 黄金向量（常规集、`bgmEpId` 段、负 64 位哈希 `"400602\|SP10 葬送的芙莉莲特别篇\|9"`、代理对/Unicode 中文、`sortNumber != epNumber`、重复 `epNumber`、`12.5`、第 `100` 集）与三段反解|全部输出与 Kotlin 真值逐位一致（负哈希精确命中 `8096313307505121` 而非错误 `7724276452729313`），均满足 `Number.isSafeInteger`，第 1/2 段反解 `bgmId` 准确、第 3 段标为 `isolated`|`apps/web/src/domain/domain.test.ts`|PASS|
|V-10.b|Vitest 3.2.7 + RTL (jsdom)|校验 `isHlsUrl` 三边界、Safari 双真 `{ nativeHlsSupported: true, hlsJsSupported: true }` 与 MSE 分支、`<video>` 属性、`?all=1`、正反两种发送/WS 去重竞态、`room_stats(42)`、3000 条向后 seek `1200s -> 10s` 与 200 次批处理访问计数、点击热力图与开关弹幕|`isHlsUrl` 三边界全对；Safari 双真走 `'native'` 且零 `import('hls.js')`；`<video>` 无 `crossOrigin`；正反竞态去重总数均仅增 1；在线人数更新为 `42`；3000 条 200 次批处理与线性基准 100% 一致且平均访问 `< 80`；热力图点击精准跳转|`apps/web/src/domain/domain.test.ts` + `apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-11.a|Vitest 3.2.7 + RTL (jsdom)|验证 HTTPS 下 `http://` 混合内容与 `javascript:` 拦截、三类 `MediaError(2/3/4)`、`hls.js` 非致命 `fatal: false`、致命 `NETWORK_ERROR`/二次 `MEDIA_ERROR`/`OTHER_ERROR` 与 `import('hls.js')` reject、本地刷新失效提示与 `<img onerror>` 弹幕 XSS|混合内容与非法协议提前拦截；三类 `MediaError` 分类提示准确；`fatal: false` 零销毁零恢复；致命 `NETWORK_ERROR`/`OTHER_ERROR` 立即销毁，致命 `MEDIA_ERROR` 仅恢复 1 次后销毁；`import` reject 无未捕获异常；刷新保留 `00:45` 提示；DOM 零注入 `<img>`|`apps/web/src/domain/domain.test.ts` + `apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-11.b|Vitest 3.2.7 + RTL (jsdom)|测试挂起 `import('hls.js')` 未 resolve 时切 MP4、稳定 HLS 切本地文件 A 再切文件 B、随后卸载放映室并监视 7 类资源句柄与旧 WS 残余帧|挂起导入切源零旧实例挂载；HLS 切离调用 `stopLoad/detachMedia/destroy`；文件 A->B 立即 `revokeObjectURL(urlA)`；卸载释放 `urlB`、关闭 WS、断开 `ResizeObserver`、清空 `<video src>`，旧 WS 残余帧被丢弃|`apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-12.a|Vitest 3.2.7 + RTL (jsdom)|Mock `?all=1` 与 `/heatmap` 返回 `503`、`POST /danmaku` 返回 `400`、弹幕 WS 关闭、浏览器无原生 HLS 且 `Hls.isSupported() === false`|弹幕/热力图 `503` 与 WS 断连不阻断视频且呈现重试按钮；`400` 展示服务端校验原因；无 HLS 能力返回 `unsupported` 分类提示|`apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-13.a|Vitest 3.2.7 虚拟时钟 + RTL (jsdom)|HLS/MP4 一起看房间验证房主建房后播放器加载、Web 分享链接、聊天与发送者 XSS、远程 `seek` 在暂停态与播放态保持状态、`canplay` 前后与 `8001ms` 兜底防回声、20s 漂移阈值（2s vs 4s）及 `NotAllowedError` 拒播保护|房主与访客共用播放挂载路径；分享链接带 `/watch-party/:code`；聊天与发送者纯文本渲染零 `<img>`；远程 `seek` 尊重暂停/播放态；缓冲中出站 `sync` 为 0，`canplay` + 450ms 后正常发 1 帧，`8001ms` 自愈；`<=2500ms` 不跳、`>2500ms` 校准；`NotAllowedError` 抑制出站 `pause` 并展示「点击恢复播放」按钮|`apps/web/src/domain/domain.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-14.a|Vitest 3.2.7 + RTL (jsdom)|分别进入携带 `referer`/`userAgent` 的原生房与无 CORS `.m3u8` 失败房，验证空 `<video>` 事件、本地文件挂载跟播与本地模式禁建房|两类受限房分别按根因提示“无法附带原生请求头”与“源站未放行浏览器 CORS”；空视频触发 0 帧同步；无 CORS `.m3u8` 失败调用 `hls.destroy()`；挂载本地文件 `canplay` 静默对齐 60s 零回声；本地模式放映室建房按钮禁用|`apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-14.b|Vitest 3.2.7 虚拟时钟 + RTL (jsdom)|验证双标签独立 `sessionStorage` `clientId`、路由卸载推进 30s、WS `OPEN` 与断连态显式退出房间、以及退房后立即切至 `/search` 在卸载前/后两类时序下的回调清理|双标签 `clientId` 隔离不互踢；卸载/刷新零 `"leave"` 且零 `POST /leave`，推进 30s 无新 WS 且已销毁 `hls.js`；WS `OPEN` 显式退房发 1 条 `{"type":"leave"}` 并等待服务端关闭（300ms 超时兜底）；离线态显式退房调 `POST /rooms/{code}/leave`；退房同时跳转其他路由时取消残留回调与定时器，不误回退 `/watch-party`|`apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-15.a|Vitest 3.2.7 虚拟时钟 + RTL (jsdom)|Mock 进房 `404`；对已连接房间派发标准 `CloseEvent(code=1006)` + `GET /rooms/EXPIRE -> 404`，推进假时钟 `60s`|进房 `404` 提示房间不存在；WS `1006` 触发 HTTP 探测收到 `404` 后立即标记 `expired` 停重连，推进 `60s` 零新增 WS/HTTP 请求|`apps/web/src/api/adapters.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-16.a|Vitest 3.2.7 + RTL (jsdom)|匿名播放与访问 `/sync`；一键生成 `ks_` ID 并验证绑定/解绑；Mock `GET 404`、并发 3 次写 + `409`（`latest.version=3`/`0`/持续冲突上限）与切集延迟响应|匿名播放与 `/sync` 展示本地历史且零 `/api/v1/sync/*` 请求；生成 ID 匹配 `^ks_[0-9a-f]{16,24}$` 且解绑不丢本地历史；第 1 段带详情链接、第 3 段诚实展示 `#8096313307505121`；单飞队列合并写入与 `409` 有界收敛，切集丢弃旧响应|`apps/web/src/domain/domain.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-17.a|Vitest 3.2.7 + RTL (jsdom)|模拟 `localStorage`/`sessionStorage` 抛 `SecurityError`/`QuotaExceededError`；提交 8 类非法/通配同步 ID 并检查 URL 与日志|双存储自动降级内存运行零崩溃；`""`/`"default"`/`"DEFAULT"`/`"*"`/`"ab"`/`"bad id!"` 等全部前端拦截且零 `/api/v1/sync/*` 请求；URL 与控制台日志零 `profileId` 泄漏|`apps/web/src/domain/domain.test.ts` + `apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-18.a|Vitest 3.2.7 文件树与依赖审计|遍历扫描 `apps/web/package.json` 与 `apps/web/src/` 全量生产源文件|零音乐 Tab/洛雪脚本/QuickJS、零 Electron/Desktop/Admin/Kazumi/Bangumi 直连/代理、`dangerouslySetInnerHTML` 与 `crossOrigin=` 引用|`apps/web/src/pages/player-party-sync.test.ts`|PASS|
|V-19.a|macOS ARM64 / Node v22.24.0 (npm 10.9.9) & Node v26.0.0|执行 `make pre-merge`、`npm --workspace=@kirastream/web run build`、产物与 `nginx.conf` 校验，以及分别按 `apps/admin/Dockerfile` 与 `apps/web/Dockerfile` 声明的 4 文件隔离上下文在 Node 22 中执行真实 `npm ci` + `build` 与逐字节产物比对|`make pre-merge` 与 `vite build` 退出码 `0`；产出独立 `hls-Bwc3XV2e.js` 与 `index-3SezirE4.js`，`dist/index.html` 与入口 JS 零 `modulepreload`/顶层静态导入，源码零非 `import type` 的 `hls.js` 静态导入；`nginx.conf` 含 `try_files`、安全头且 404 缺失资源不附带 `immutable` 缓存头；Admin 与 Web 隔离 `npm ci` + `build` 全过，隔离与工作区 Web 产物逐字节一致|`apps/web/Dockerfile`、`apps/web/nginx.conf`、`apps/web/README.md` 与 Node 22 实跑输出|PASS|
|V-20.a|Git 工作树状态与全量门禁核对|核对 `Makefile`、`.github/workflows/{ci,deploy-backend}.yml`、`deploy/{docker-compose.ecs.yml,docker-compose.prod.yml,Caddyfile}`、`services/api`、`apps/{android,admin,ios}` 改动状态，并核验 `.agents/scripts/test_platform_release.py` Web 就绪断言与流程回归|`Makefile`、`.github/workflows/*`、`deploy/*`、`services/api`、`apps/{android,admin,ios}` 改动数全部为 `0`；`.agents/scripts/test_platform_release.py` 适配已落地的 `apps/web/package.json` 并通过临时目录保留缺失清单与空白 `scripts.build` 拦截覆盖；`make pre-merge`、`make test-agent-check`、`make test-lifecycle` 与 `actionlint` 全部通过|`git diff --stat origin/main..HEAD` + 全量门禁输出|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|`make spec-check CHANGE=20261224-web-client-mvp` 与 `make spec-review-check CHANGE=20261224-web-client-mvp` 通过，五方独立审阅摘要与 `Approval-Digest: f50ef79d...` 完全一致，实现与 `AC-1`–`AC-7` 逐项吻合；7 条新增规则按新版分文件工具归档至 `specs/capabilities/{navigation,playback,resolution,workflow}/rules/*.md`，保留主干全部 4 份旧入口原文零改动|PASS|
|合入任务|`specs/changes/20261224-web-client-mvp/tasks.md` 全部 6 项 `[PRE_MERGE]` 任务（`T-1`–`T-6`）已逐项完成并勾选|PASS|
|需求追踪|20 个场景（`S-1`–`S-20`）与 23 条必测（`V-1.a`–`V-20.a`）全部具备可复跑自动化测试实测 `PASS` 证据，且主流程补充实机 Chrome/WebKit + Nginx 同域反代闭环复测，零未授权功能引入（音乐域与 4 项暂缓增强零回流）|PASS|
|合规与资源|`make compliance-scan` 零违规；严格零服务端媒体代理与零直连 Bangumi Open API；`hls.js` 仅 `import type` + 动态按需加载与 `stopLoad/detachMedia/destroy` 确定性清理、`ObjectURL`/`WS`/`ResizeObserver`/`rAF`/`AbortSignal` 与退房切页回调/定时器全生命周期释放验证通过|PASS|
|验证执行|`make test-quick`、`make pre-merge`（Go 6 包 `-race` + 3 个活跃 TS workspace `tsc --noEmit` + Admin 2 / Web 33 项 Vitest 全绿）、`vite build` 拆包校验、Node `v22.24.0` 隔离 4 文件 `npm ci` + `build`（Admin & Web）、`make test-agent-check`、`make test-lifecycle`、`actionlint` 及可信对象树 `spec_flow.py verify` 全量通过|PASS|

## L2 真实浏览器与反代实测记录及未覆盖边界

1. **已完成的可复现 L2 本地实测（全链路仅使用本地内存态 Go API、本地模拟目录上游、本地合成无声 MP4/HLS 与本地编译 Nginx `1.27.5`，零生产凭据与零外网依赖）**：
   - **同域反代与静态头验证**：加载 `apps/web/nginx.conf` 与 `apps/web/README.md` 反代片段，验证 `/healthz` 透传 Go API、深度链接 `/watch-party/ABC123` 返回 `index.html`（`Cache-Control: no-cache`）、已存在 `/assets/index-*.js` 返回 `200` + `immutable`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`，缺失 `/assets/missing.js` 返回 `404` 且不带 `immutable` 缓存头。
   - **Chrome `159.0.8154.113` 与 WebKit `27.2` 双引擎端到端复测（390x844 移动 + 1440x900 桌面视口，全程 `scrollWidth <= innerWidth` 且 `pageerror = 0`）**：
     - 43 卡热门目录分页、`/calendar` 深度链接刷新、`/anime/400602` 详情与懒加载角色 Tab（校验后端发往上游的合规 `User-Agent`）；
     - 放映室 MP4 与 HLS 播放（原生 HLS 零 `hls-*.js` 请求；模拟无原生 HLS 时按需加载 `hls.js` 经 MSE 解出视频帧）、实时弹幕 WS 握手与发送去重、288 个热力图按钮滚动与点击精准跳至 10 秒；
     - 双会话一起看协作（创建房间、加入、互发聊天、刷新保房与重连、暂停态 8 秒跳转、播放态 16 秒跳转不误暂停、暂停同步，以及点击「退出房间」后立即点击「搜索」仅发 1 条 WS `"leave"` 且保留 `/search` 不被旧回调拉回大厅）；
     - 跨端同步闭环（默认匿名零 `/api/v1/sync/*` 请求、生成 `ks_` 高熵 ID 开启云同步、播放 8 秒写入本地 Go 服务、第二会话输入 ID 刷新拉取历史并续播且浏览器 URL 零 `profileId` 泄漏、解绑保留本地记录且刷新后零新增同步请求）。
2. **未覆盖的环境边界（如实披露）**：
   - 本机未运行 Docker 守护进程，未直接执行 `docker build`，已通过 Node `v22.24.0` 隔离 4 文件 `npm ci` + `vite build`（Web 与 Admin，且 Web 产物与工作区构建逐字节一致）叠加 Nginx `1.27.5` 配置语法与运行实测覆盖核心链路；
   - 中国大陆多运营商网络下直连 `proxy.redverse.top` 与 `googleapis.com` 演示流的线上连通率未在生产网络抽测。

## 按规则独立文件归档与可复现交接

1. **规则分文件归档结果**：
   - 基线已同步至最新 `origin/main`（`c7248c97960059c37fc4ece93d4c650faf5310e7`），保留主干 `specs/capabilities/{navigation,playback,resolution,workflow}/spec.md` 原文逐字节不变；
   - 7 条新增 Web 能力规则通过新版归档工具写入独立文件：`specs/capabilities/navigation/rules/web-catalog-shell.md`、`specs/capabilities/playback/rules/{web-player-and-danmaku,web-watch-party,web-progress-sync}.md`、`specs/capabilities/resolution/rules/{web-cloud-contracts,web-detail-and-search}.md`、`specs/capabilities/workflow/rules/web-deploy-and-gates.md`（合计保留主干 120 条规则 / 393 个场景，叠加 Web 7 条规则 / 20 个场景，共 127 条规则 / 413 个场景，无丢失、无重复、无悬空引用）。
2. **标准复现命令（仓库根目录执行）**：
   ```bash
   make test-quick
   make pre-merge
   npm --workspace=@kirastream/web run build
   make spec-check
   make spec-rules
   SPEC_BASE="$(git rev-parse origin/main)" SPEC_HEAD="$(git rev-parse HEAD)" python3 -B .agents/scripts/spec_flow.py verify
   make test-agent-check
   make test-lifecycle
   actionlint -no-color
   ```
   真实浏览器 L2 复跑步骤见 `apps/web/README.md` 第 4 节。
3. **残余风险与后续交付接手说明**：
   - 极少数无 `.m3u8` 扩展名的无后缀 HLS 地址无法仅凭 `URL.pathname` 识别；第 3 段单向哈希 `episodeId`（`>= 8*10^15`）在无本地元信息时诚实展示 `#episodeId`/设备/时间；同域反代部署时须按 `apps/web/README.md` 配置转发 `/api/` + `/healthz`、WS `proxy_read_timeout >= 75s` 与覆写可信 `X-Forwarded-For`。
   - 接手 PR #78 合入前须同时核对**合并授权**与**控制文件变更授权**（因分支适配了 `.agents/scripts/test_platform_release.py` 的 Web 就绪用例）；本分支零改动 `services/api/`、`deploy/`、`.github/workflows/`、`apps/android/`、`apps/admin/`、`apps/ios/`，不涉及后端 ECS 部署或 Android 发版授权。
   - 全部业务变更隔离在 `apps/web/`、`docs/api/openapi.yaml`（纯增量）、`packages/shared-types/src/index.ts`（纯增量向后兼容）、`package-lock.json`、`.agents/scripts/test_platform_release.py` 与 Spec 归档/规则文件，可单 PR 零数据损失回退。
