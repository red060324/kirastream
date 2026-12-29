# 隔离 Docker Compose 与真实浏览器演练证据（Admin 单服务恢复）

- 执行日期：2026-12-28
- 演练环境：macOS arm64 + 一次性隔离 Colima Docker VM（`colima-kirastream-drill`，Docker 29.5.2 / Compose 5.7.0，演练后已销毁）+ 本地临时镜像仓库 `localhost:5000` + Google Chrome Headless（独立临时用户目录，通过 CDP `Fetch.enable` 实施网络层白名单拦截）
- 真实不可变镜像（`linux/arm64`，均由原基线 c56ad2f85 的真实 Vite 构建产物封装入 `nginx:1.27-alpine` 并推送至本地隔离仓）：
  - `admin_v1`: `localhost:5000/kirastream-admin@sha256:9b1cfce892b7835e4ffba53ffae4a882793fe476d28cea237cf446b08d0de968`（`VITE_API_BASE_URL=http://127.0.0.1:18080`）
  - `admin_v2`: `localhost:5000/kirastream-admin@sha256:e918824cf6ed0217f4c2fc3e8e9b6824e9de13059ee03ebe98e88671e04d8ae6`（`VITE_API_BASE_URL=http://127.0.0.1:18080`）
  - `admin_bad`: `localhost:5000/kirastream-admin@sha256:14dc292d8a983263a98cfe6022197d492c690618094cf6724205dae600c6b3fb`（故意固化错误端点 `VITE_API_BASE_URL=http://127.0.0.1:19999`）
- 真实依赖容器：`caddy:2-alpine` 反向代理（`:18082 -> admin:80`，`:18080 -> api:8080`）、真实 `kirastream-api`（含启用令牌与无令牌两组实例），基础 Compose 文件仿照 `deploy/docker-compose.prod.yml` 为 `admin` 保留 `build:` 定义。

## 逐项实测结果

|测试 ID|实测动作|关键观察与数值|结果|
|---|---|---|---|
|V-10.b|真实 Headless Chrome 加载 `admin_bad` 并通过 CDP 捕获实际出站请求，同时传入 `restricted_probe_ok=True`|Chrome 真实捕获发往 `127.0.0.1:19999` 的请求，`audit_admin_bundle_api_target` 判定失败且 `restricted_probe_masked_prevented=True`；合法 `admin_v2` 指向 `http://127.0.0.1:18080/api/v1/admin/overview`|PASS|
|V-10.c|对含 `build:` 定义的基准 Compose 执行错项目负例与真实 `admin_recovery.py docker-apply --execute`|错项目拒绝且容器未动；合法切换仅更换 `admin`（`8c737a7c9ea2` -> `999855dd53d6`，镜像 ID `sha256:e918824cf6ed...`），零构建，`caddy` 与 `api` 容器 ID 及原持久 Compose 字节完全不变|PASS|
|V-10.d|对源站 `127.0.0.1:18083` 与外部 Caddy 反代 `127.0.0.1:18082` 运行 `probe_static_assets`，并叠加本地故障注入单测|源站与 Caddy 反代均匹配 `admin_v2` 可信清单 3/3 关键资源；Chrome 实测 `#root` 正常渲染（382 字符）；本地故障注入已覆盖旧缓存/缺 JS/错 CSS/200 HTML 兜底|PASS|
|V-10.e|对启用令牌的真实 Go API 执行 `probe_admin_overview`|无令牌与错令牌均为 `401 UNAUTHORIZED`，受限端带有效 `X-Admin-Token` 返回 `200` 且匹配 `serverVersion=1.5.11` 与 6 项基线计数；浏览器未注入令牌，脱敏报告不含密值|PASS|
|V-10.f|对无令牌真实 Go API 容器（`:18085`）执行 `probe_admin_overview`，并结合本地独立登录层对照单测|无令牌真实容器返回 `200` 且报告 `readable_without_login`（未虚构登录），独立登录层对照核验未授权拒绝对照与合法会话，写请求为 0|PASS|
|V-10.g|执行真实 `admin_recovery.py docker-rollback --execute`（`admin_v2` -> `admin_v1`）并重跑 `probe_static_assets`|仅 `admin` 复原为 `admin_v1`（镜像 `sha256:9b1cfce892b7...`），`caddy` 与 `api` 未变更，`admin_v1` 资源清单复验通过|PASS|
|V-10.h|在令牌保护模式下对照 Chrome 浏览器态与受限端读结果，结合退化单测|按原策略明确区分 `browser_readable=False` 与 `restricted_client_readable=True`，未伪报登录；报告中不含演练令牌|PASS|
|V-10.j|真实 Headless Chrome 开启 CDP `Fetch.enable` 白名单访问 `http://127.0.0.1:18082`，比对真实 Go API 容器访问日志|允许 7 次静态资源/概览/预检请求，在网络层拦截 6 次 `App.tsx` 自动发起的额外接口请求；真实 Go API 日志确认收到 `/api/v1/sync/history`、`/api/v1/admin/blocklist`、`/api/v1/admin/ai/index-status` 与任何写方法请求均为 **0**|PASS|

## 清理确认

演练结束后已终止 Chrome 进程、删除独立临时配置目录，并完成临时 Compose 项目、卷、一次性 VM 和演练目录清理，`limactl list` 确认无残留虚拟机。

## 同次验收的 16 项原始结果摘要

原基线 `c56ad2f85`，原批准摘要 `1cd9852b4079cfb4f61579cac8e323bc8c2d3d5cbc8bb458b328f3e78de031e5`。保留 2026-12-28 的隔离实测与离线对照。旧记录 V-10.j 写作 blocklist，当前实测按源码的 `/api/v1/admin/filter/words` 核对。原版未跑 actionlint。新基线复验见[交付报告](../report.md)。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS arm64 本地工作树（`chore/admin-service-recovery`）|检查 `.github/workflows/*.yml`、`deploy/docker-compose.{ecs,prod}.yml`、`platform_release.check_target_readiness("web")` 与 `npm --workspace=@kirastream/admin run build`|全部工作流未接入 `admin_recovery.py` 或新环境，Web 占位检查仍按预期报错，Admin 构建产物正常生成|`test_v1a_entry_regression_and_workflow_isolation`、`make test-lifecycle`、`make pre-merge`|PASS|
|V-2.a|macOS arm64 本地工作树|真实 `deploy/docker-compose.ecs.yml`、真实 `deploy/docker-compose.prod.yml`（无运行容器）、缺历史配置/清单/镜像、live-probe 生成清单及 Web 站点伪装|`ecs_compose_missing_admin_service`、`build_only_template_without_running_instance`、`missing_historical_config`、`untrusted_static_manifest_source`、`missing_prepulled_image`、`web_site_cannot_substitute_admin` 均拒绝且零动作|`test_v2a_missing_target_ecs_build_only_and_web_masquerade`|PASS|
|V-3.a|macOS arm64 本地工作树|逐项篡改主机、Docker 上下文、Compose 项目、同名不同容器 ID、镜像平台、尝试号、配置指纹、预拉后容器替换、浮动标签与本地重构建镜像|互斥内核查逐项抛出对应身份错误，零切换且未回退到可变标签|`test_v3a_item_by_item_mismatches_and_post_prepull_swap`|PASS|
|V-4.a|macOS arm64 本地工作树|API/ECS/OTA/队列许可替代、同名异主仓库、撤权/过期、锁被占与绕过写者、冲突 OTA 任务在途、覆盖文件改动 Caddy 代理或保留 build|全部在差分或权限边界拒绝，零切换且未改写代理路由或借用他端凭据|`test_v4a_authorization_scope_repo_spoof_lock_and_proxy_diff`|PASS|
|V-10.a|macOS arm64 本地工作树|API 缺 `fingerprintCount`、布尔伪装整数、鉴权策略不符、切换前 API 实例变更、请求逆向修改 API|不兼容停止，API 变更返回 `needs_recheck=True`，逆向修改 API 抛出 `api_mutation_forbidden`，零回退/零改写|`test_v10a_api_dependency_mutations_and_no_backward_mutation`|PASS|
|V-10.b|隔离 Docker + 真实 Headless Chrome CDP + 真实 Vite 构建|固化错误端点 `127.0.0.1:19999` 的 `admin_bad` 容器 + `restricted_probe_ok=True`；合法 `admin_v2` 指向 `127.0.0.1:18080` + 离线 CORS 预检失败样本|Chrome 真实捕获发往错误端点的请求，`audit_admin_bundle_api_target` 拒绝且 `restricted_probe_masked_prevented=True`；合法包通过|上表、`test_v10b_real_admin_build_bundle_api_target_and_browser_metadata`|PASS|
|V-10.c|隔离 Colima Docker Compose（含 `build:` 定义 + Caddy + API + 双版不可变 Admin 镜像）|错项目负例 + 真实 `admin_recovery.py docker-apply --execute`（`admin_v1` -> `admin_v2`）|错项目拒绝且零切换；合法切换仅更换 `admin`（`8c737a7c9ea2` -> `999855dd53d6`，镜像 `sha256:e918824cf6ed...`），零构建，`caddy` 与 `api` 容器及原持久 Compose 字节零变更|上表、`test_v10c_compose_override_real_docker_config_diff_and_controlled_switch`|PASS|
|V-10.d|隔离 Colima Caddy 反代（`:18082`）+ 源站（`:18083`）+ Chrome 渲染 + 双回环故障注入|实测 `probe_static_assets` 对照 `admin_v2` 清单 + Chrome DOM 渲染 + 离线注入旧缓存/缺 JS/错 CSS/200 HTML 兜底|源站与 Caddy 反代 3/3 资产解码摘要一致，Chrome 实测 `#root` 正常渲染（382 字符）；4 类故障均被精准识别|上表、`test_v10d_real_localhost_static_assets_stale_missing_bad_css_and_200_html_fallback`|PASS|
|V-10.e|隔离 Colima 真实 Go API（启用令牌）+ 真实 Headless Chrome|无令牌、错令牌与受限端有效 `X-Admin-Token` 探测 `GET /api/v1/admin/overview`|前两项 `401 UNAUTHORIZED`，第三项 `200` 匹配 `serverVersion=1.5.11` 与 6 项基线计数；浏览器无令牌，脱敏报告无密值|上表、`test_v10e_and_v10h_real_localhost_token_mode_and_browser_degradation`|PASS|
|V-10.f|隔离 Colima 无令牌真实 Go API 容器（`:18085`）+ 本地登录层对照服务|无令牌真实 Go API 只读探测 + 独立登录层未授权 401 与合法会话 200 对照|无令牌容器返回 `200` 且报告 `readable_without_login`（未虚构登录）；登录层对照核验拒绝与会话；写请求为 0|上表、`test_v10f_real_localhost_tokenless_and_login_layer_modes`|PASS|
|V-10.g|隔离 Colima Docker Compose 真实复原 + 离线不安全分支矩阵|安全分支执行 `admin_recovery.py docker-rollback --execute`（`admin_v2` -> `admin_v1`）；离线覆盖接管/不兼容/重复复原|仅 `admin` 复原为 `admin_v1`（`sha256:9b1cfce892b7...`），`caddy` 与 `api` 未动，`admin_v1` 清单复验通过；其余分支冻结|上表、`test_v10g_conditional_single_service_rollback_matrix`|PASS|
|V-10.h|隔离 Colima 真实令牌保护 Go API + Headless Chrome + 离线退化对照|原仅受限可读真实实例 + 离线原浏览器可读退化样本|明确分列 `browser_readable=False` 与 `restricted_client_readable=True`，不误报登录；退化样本判失败且零令牌泄漏|上表、`test_v10e_and_v10h_real_localhost_token_mode_and_browser_degradation`|PASS|
|V-10.i|双本地回环真实 TCP/HTTP 服务（入口返回 302/307，第二主机监听并计数）|首跳与带授权令牌跳分别返回 302 与 307 指向第二主机|全部 4 组测试首跳即阻断（`redirect_blocked=True`），第二主机总请求数为 0、带令牌请求数为 0，报告无令牌/正文/用户数据|`test_v10i_real_localhost_302_and_307_redirect_zero_spy_hits`|PASS|
|V-10.j|隔离 Colima 真实 Go API + 真实 Headless Chrome（CDP `Fetch.enable` 白名单）|先非执行探测静态资源，再以 CDP 网络层白名单加载自动轮询的真实 `App.tsx` 页面并核对 Go API 日志|允许 7 次静态/概览/预检请求，网络层拦截 6 次额外接口请求；真实 Go API 日志确认历史/词表/索引及写请求均为 **0**，脱敏报告无令牌或用户数据|上表、`test_v10j_browser_network_allowlist_and_zero_secret_redaction`|PASS|
|V-11.a|macOS arm64 本地隔离工作树 + 隔离容器演练|失联不可达、已切换丢回执、重复/错目标通知与后继镜像先完成|失联冻结、已切换仅核实不重放、重复/错目标忽略、后继已就位则中止不覆盖|`test_v11a_disconnect_lost_receipt_duplicates_and_successor_protection`、上表|PASS|
|V-11.b|macOS arm64 本地隔离工作树 + 隔离 VM/Chrome 进程清理|撤回许可与在途请求、异主解锁防护、临时覆盖/凭据/锁/Chrome 临时目录与一次性 VM 回收|撤权仅阻断 Admin 新动作、原操作可追查且不波及他端；全部临时资源与一次性 VM 已销毁，无敏感日志|`test_v11b_revocation_cancellation_and_full_resource_cleanup`、上表|PASS|
