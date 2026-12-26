# 全端独立发布与部署流水线及统一平台前缀 Tag 架构调研

Kind: architecture
Risk: high
Branch: chore/multi-platform-release-pipelines
Base: 92dd4ff66f2e45687d8985b970b23590cd76ea50

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|按需一个端挂一个独立的 release-<platform>.yml、彼此解耦是最稳的（就像这次 PR #68 故意把 ios-gate 和 publish 解耦，避免苹果环境慢或波动拖垮安卓发版）：就按照这种，你看一下怎么搞？先梳理一下所有端的这个流程需要|2026-12-25 用户对话|
|U-2|目标|客户端mac合win是不是也该分开|2026-12-25 用户对话|
|U-3|目标|安卓tag也因该有前缀吧，不要独享|2026-12-25 用户对话|
|U-4|目标|额你待会直接把所有的端的流程也都做了，不只是ios，省得再用其他的开了|2026-12-25 用户对话|
|U-5|目标|行，按照你说的来 / 我同意你来做（确认先合入 PR #68，再单开独立分支按 Spec 推进全端独立发布流水线）|2026-12-25 用户对话|
|U-6|限制|修改交付控制面（`.github/`、`.agents/`、`deploy/`、`Makefile`）需独立 Spec、完整回归及 `--control` 签署；生产凭据仅存受保护 GitHub Environment，严禁向未获准环境写入生产秘密、隐式创建无保护环境或破坏已上线 Android OTA 与 ECS 后端部署|AGENTS.md §2/§4 与 docs/guidance/push-delivery.md|
|U-7|确认|1-B（Android 保留首页展示性 Latest，脚本不再查 releases/latest）、2-先不弄（暂不纳入 Admin）、3-走 KMP/CMP（选项 A，release-windows.yml 对接 apps/android/desktop-windows，删除旧 apps/desktop 另开独立清理小单）并明确回复「批准」|2026-12-26 用户对话确认|
|F-1|现状|主干 `92dd4ff` 已具备 `deploy-backend.yml`、`release-android.yml`、`android-preview.yml`、`delivery.yml`、`ci.yml`（含 `android-gate` 与 `ios-gate`），以及 `workflow.release-continuity`、`workflow.android-notes`、`workflow.ci-release-and-r8-gates` 能力基线|specs/capabilities/workflow/spec.md 与 ARCHITECTURE.md|

## 用户现场与影响

- **现状痛点**：当前仓库（基线 `92dd4ff66f2e45687d8985b970b23590cd76ea50`，已合入 PR #68 iOS Stage 1 与 PR #71 品牌图标同步）仅 Android 与 Go 后端打通了正式发布/部署链路；且 Android 发布脚本独占裸 `vX.Y.Z` Tag 与 GitHub `releases/latest`，导致任何新客户端发布 GitHub Release 时都会与 Android 基线校验冲突。同时，随着 `apps/android/shared-ios` 已合入主干、PR #69（`feat/macos-client-shell`）引入 `apps/android/desktop-macos` 与 `desktop-shared`，现有 `android_notes.py` 的路径分类器已经出现对 iOS/macOS 模块的误判与抛错风险。
- **用户期望**：
  1. 打破 Android 对裸 `v*` 和 `releases/latest` 的独占，全端统一使用平台前缀 Tag（`android-v*`、`ios-v*`、`macos-v*`、`windows-v*`、`admin-v*`、`web-v*`），且不破坏已上线 Android 客户端的 OTA 主下载升级链路；
  2. macOS 与 Windows 各自独立流水线，彼此解耦，不互相拖垮；
  3. 一次性把所有端（Android、iOS、macOS、Windows、Admin、Web；Go 后端保持现有独立部署）的独立发布/部署流水线框架、公共校验脚本与文档按同一解耦范式落齐，避免后续逐端零散补建。
- **排除与限制**：
  - 当前机器无本地 Xcode，iOS/macOS 打包实测仅可在 GitHub Actions `macos-15` 完成；
  - 仓库当前仅配置了 `android-production`、`delivery-control`、`ecs-production` 三个受保护 GitHub Environment，尚未购置 Apple Developer 正式签名证书、Windows 代码签名证书，杭州 ECS 也尚未配置 `admin`/`web` 域名与前端容器；
  - 严禁重写或删改历史上已公开发布的 `v1.5.11`–`v1.8.0` Tag 与 GitHub Release。

## 当前实现和替代解释

从现有工作流、交付脚本、Android 客户端更新器（含历史版本 `v1.4.0`–`v1.8.0`）、Go 后端、ECS 编排与各端源码逐层追踪，并对关键耦合点执行了可证伪实验（推翻条件：若某路径不抛错、若历史 DTO 含 `downloadUrl`、或某端已在主干具备现成打包与动态版本注入配置，则缩小对应结论）：

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|.github/workflows/ci.yml#L180-L202|Base|核查主干 CI `publish` 作业依赖与现有工作流清单|`publish` 仅依赖 `[release-plan, pre-merge-gate, android-gate]` 与 `ios-gate` 解耦；仓库尚无 `release-ios.yml`、`release-macos.yml`、`release-windows.yml`、`deploy-web.yml`、`deploy-admin.yml`；`.github/workflows/deploy-backend.yml#L77` 仅保留 `refs/tags/v*` 死分支（由 `push main` 触发）|
|E-2|源码|.agents/scripts/release.py#L28-L96|Base|核查 Android 基线查询、API 分页、Tag 拼装与校验逻辑|`api()` 无分页，`latest()` 硬编码 `api("releases/latest")["tag_name"]`，`metadata()`（L78-L96）、`plan()`（L190）、`publish()`（L223/L236 `per_page=100` 无分页/L246）、`verify()`（L261）、`verify_ota()`（L289 `ota.URL + version`）与 `check`（L300-L303）均强绑定 `v` 前缀及单一 `releases/latest`；同仓 `.agents/scripts/delivery_controller.py#L41,L167,L170,L174` 与 `.agents/scripts/android_preview.py#L65` 亦硬编码 `v` 前缀|
|E-3|源码|.agents/scripts/ota.py#L1-L95|Base|核查 ECS Python 3.6 OTA 脚本渲染、健康自检与 URL 拼接假设|`ota.py` 声明运行于 ECS Python 3.6（L1），硬编码 `URL = "https://github.com/red060324/kirastream/releases/tag/v"`（L13），并在 `render()`（L29）与 ECS 端健康自检（L88）均以 `URL + new` 拼接；改发 `.apk` 直链时版本号出现两次，必须改为构造函数且保持 Python 3.6 兼容|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/update/AppUpdater.kt#L19-L24|Base|核查 `AppVersionResponseDto` 字段演进与 `AppUpdater.kt#L76-L88` 页面链接|`AppUpdater.kt#L19-L24` 含 `downloadUrl`（自 `v1.5.1` 引入，覆盖全部 `BASELINE=1.5.11` 之后正式版；`v1.4.0`–`v1.5.0` 无 `downloadUrl` 字段，见 E-10）；`L81` 次按钮 `releasePage` 硬编码 `/releases/tag/v$latest`|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/update/AppUpdater.kt#L140-L146|Base|核查 `deriveDirectApkUrl` 兼容分支与兜底拼接|`L141-L142` 对 `.apk` 结尾的 `downloadUrl` 直接原样返回走镜像下载（保障已安装 `v1.5.1`–`v1.8.0` 旧版客户端主下载不断链）；`L145` 兜底分支硬编码 `/releases/download/v$cleanVer/KiraStream-v$cleanVer.apk`|
|E-6|源码|.agents/scripts/android_notes.py#L7-L33|Base|核查 `android_notes.impact` 路径分类逻辑与 `mixed` 触发规则|`apps/android/` 下未将 `shared-ios/`、`desktop-macos/`、`desktop-windows/`、`desktop-shared/` 排除出 Android APK 范围，`native/` 与 `licenses/` 落入 `L31` 异常分支，且未来 `core-*` 若新增 `macosMain`/`appleMain`/`wasmJsMain` 同样落入 `L31`；若本次 `release:skip` PR 同时修改 `AppUpdater.kt` 与控制面脚本，会被归类为 `mixed`，下次正式发 Android 版需补录 `[Android <合并SHA>]`|
|E-7|源码|services/api/internal/transport/health.go#L25-L45|Base|核查后端 `/api/v1/app/version` 兜底、`deploy/docker-compose.ecs.yml#L1-L97` 与 `deploy/.env.example#L16-L17` / `deploy/docker-compose.prod.yml#L30-L31`|`health.go#L31`、`deploy/.env.example#L17` 与 `deploy/docker-compose.prod.yml#L31` 仅作缺省兜底（生产 ECS 读取 `/etc/kirastream.env`）；`docker-compose.ecs.yml` 仅有 `postgres`/`redis`/`api`，无 `admin`/`web` 容器与域名反代|
|E-8|源码|apps/ios/project.yml#L1-L79|Base|核查主干 iOS 工程真机打包与版本注入条件|`project.yml#L16` 写死 `CODE_SIGNING_ALLOWED: "NO"`，`#L29-L30` 将 `CFBundleShortVersionString: "1.7.0"` 与 `CFBundleVersion: "1"` 字面量硬编码（`Info.plist` 由 `xcodegen generate` 动态生成）；`ci.yml#L166-L177` 仅测过 Simulator，尚未在 `macos-15` 验证 `generic/platform=iOS` 真机归档与 `Payload/` 封包|
|E-9|源码|apps/desktop/package.json#L1-L33|Base|核查桌面端、Admin 与 Web 现有构建配置|`apps/desktop` 仅有 Vite + esbuild（无 `electron-builder`）；`apps/admin/Dockerfile#L1-L16` 采用构建期 `ARG VITE_API_BASE_URL=""` 且未附带自定义 SPA `nginx.conf`；`apps/web/README.md#L1-L9` 仍为占位目录（无 `package.json`）|
|E-10|实验|evidence/platform-pipeline-audit.txt|本地 macOS + GitHub CLI 2026-12-25|运行 `android_notes.impact` 探针、`git show v1.4.0` vs `v1.5.1` 历史 DTO 核对、远端 Release/Environment 实查、PR #69 `desktop-macos/build.gradle.kts` 核实、`admin`/`desktop` 构建与 `test_delivery`/`test_lifecycle` 回归|证实 `v1.4.0`–`v1.5.0` 无 `downloadUrl`、`v1.5.1`–`v1.8.0` 支持 `.apk` 直链；`shared-ios/build.gradle.kts` 误判为 `client`、`desktop-macos/native/...` 抛异常；远端仅 3 个环境与 10 个 `v*` Release；PR #69 `desktop-macos/build.gradle.kts#L206` 硬编码 `packageVersion = "1.8.0"` 且 `#L17/L143/L155` 硬编码 `arm64-apple-macosx13.0`；`admin` 构建 771ms；`test_delivery` 53/53 与 `test_lifecycle` 16/16 全过|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|Android 迁移至 `android-vX.Y.Z` 并解除 `releases/latest` 独占是安全可行的：`ota.py` 改用 Python 3.6 兼容构造函数下发 `.apk` 直链可让已上线 `v1.5.1`–`v1.8.0`（覆盖全部 `BASELINE=1.5.11`+ 正式版；早于基线的 `v1.4.0`–`v1.5.0` 不支持 `downloadUrl` 字段）在主下载路径 100% 无缝升级；`release.py` 必须全分页拉取 `releases` 按 SemVer 筛选最新 Android Release（兼容历史 `v*` 基线），且 `verify()`/`verify_ota()`/`check` 必须按实际 Tag 形态支持过渡期双态校验（防止本 PR `release:skip` 合入后、首个 `android-v*` 发布前 `make release-check` 失败）|E-2 E-3 E-4 E-5 E-10|同步改造 `release.py`、`delivery_controller.py`、`android_preview.py`、`ota.py` 及全部交付回归测试；同步更新新版 `AppUpdater.kt`（L81 优先从 `downloadUrl` 解析 Tag 拼 `releasePage`、L145 兜底切 `android-v*`），并知悉本次含 `AppUpdater.kt` 改动将被 `android_notes` 记为 `mixed`（下次正式发 Android 版需补录 `[Android <合并SHA>]` 中文说明）|是|
|R-2|已验证|`android_notes.py` 存在已在主干生效的阻塞级路径误判缺陷：`apps/android/shared-ios/` 被判为 `client`，未来合入的 `apps/android/desktop-macos/`、`desktop-windows/`、`desktop-shared/` 及 `core-*` 新增 `macosMain`/`appleMain`/`wasmJsMain` 会误判或抛 `ValueError` 阻断 Android 发布|E-6 E-10|在本次变更中将非 Android APK 子模块与非 Android/JVM-shared 源集明确归类为 `other` 并补齐单测|是|
|R-3|已验证|所有新端（iOS / macOS / Windows / Admin / Web）的独立发布工作流采用 `workflow_dispatch` 手动触发 + `--latest=false` + 各自独立 `concurrency` 组，**不耦合** `delivery_controller.py` 自动发版状态机，也不阻塞 `ci.yml` 的 `publish`；且任何 `publish_release=true` 或签名/部署模式必须先经**无 `environment` 的 `preflight` 作业**强校验 `github.ref == 'refs/heads/main'` 及受保护环境已预先存在（防止 GitHub Actions 在首次调度时自动创建无保护裸环境）|E-1 E-10|若跳过无 `environment` 的前置检查直接调度带 `environment:` 的作业，GitHub 会在 step 1 前隐式创建裸环境，破坏最小权限边界|是|
|R-4|高可信推断|iOS 端在 `main`（`92dd4ff`）已具备 `KiraStreamKit.xcframework` 真机切片与 `apps/ios/project.yml`，但需先解除 `project.yml#L29-L30` 的字面量版本硬编码（改为 `$(MARKETING_VERSION)` / `$(CURRENT_PROJECT_VERSION)`），并在 `release-ios.yml` 档 A（`unsigned-ipa`）中直接通过 `xcodebuild archive -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO` 将 `.xcarchive/Products/Applications/KiraStreamIOS.app` 打包为 `Payload/KiraStreamIOS.app` ZIP 生成未签名 `.ipa`（不能用 `-exportArchive`）；档 B（`testflight`）需在命令行覆盖 `CODE_SIGNING_ALLOWED=YES` 并经 `preflight` 校验 `ios-production` 环境已受保护存在|E-8 E-10|缺失环节：`generic/platform=iOS` 真机归档尚未在 `macos-15` CI 实跑（`ci.yml` 仅测过 Simulator）；必须在实施阶段通过 `macos-15` CI 实际验证未签名 `.ipa` 产出|是|
|R-5|已验证|不改动 `services/api/` 与 `deploy/docker-compose.ecs.yml` 可避免本次纯交付改造触发生产 ECS 后端重启与额外 `--deploy` 风险；`health.go#L31`、`deploy/.env.example#L17`、`deploy/docker-compose.prod.yml#L31` 仅在无环境变量时兜底，生产 ECS 始终读取 `/etc/kirastream.env`|E-7|本次不改 `services/api/` 与 `deploy/docker-compose.ecs.yml`，保持零生产后端副作用|是|
|R-6|已验证|macOS 与 Windows 端在主干处于过渡期：PR #69 已确立 macOS 走 Compose Desktop（`apps/android/desktop-macos` `:desktop-macos:packageDmg`，要求 Apple Silicon `macos-15` Runner，且其 `build.gradle.kts#L206` 当前硬编码 `packageVersion = "1.8.0"` 需在 PR #69 合入后补参数注入）；主干 `92dd4ff` 尚无 `desktop-macos` 与 `desktop-windows`，仅有早期 Electron 种子 `apps/desktop`（无 `electron-builder`）|E-9 E-10|`release-macos.yml` 固定在 `macos-15` 对接 `:desktop-macos:packageDmg`（模块未合入主干前 fail-fast 明确提示，并传递 `-PKIRASTREAM_VERSION_NAME` 供模块合入后读取）；`release-windows.yml` 默认目标（Compose Desktop `:desktop-windows` vs Electron `apps/desktop`）在 Spec 中明确并让用户确认|是|
|R-7|已验证|Web 用户端（`apps/web`）当前无 `package.json`；Admin（`apps/admin`）已有 Vite 构建与 Nginx `Dockerfile`（构建期注入 `ARG VITE_API_BASE_URL`，缺自定义 SPA `nginx.conf`）；且杭州 ECS（`docker-compose.ecs.yml`）尚未配置 `admin`/`web` 容器、域名反代与 `web-production` 环境|E-7 E-9 E-10|`deploy-admin.yml` 与 `deploy-web.yml` 采用两段式交付：默认 `package` 模式零凭据构建静态归档 tar.gz + SHA-256（Admin 同步校验 `Dockerfile` 构建与 `VITE_API_BASE_URL` 传参）并可选发 `admin-v*`/`web-v*` 非 latest Release；`ecs-deploy` 模式经无 `environment` 的 `preflight` 校验受保护环境存在后才调度部署，且明确文档化后续 ECS 上线需补齐 SPA `nginx.conf` 与域名反代|是|
|R-8|已验证|新增的 4 个可选平台受保护环境（`ios-production`、`macos-production`、`windows-production`、`web-production`）尚未在远端创建，不可在 `delivery_check.py` 中将其列为阻断既有 Android/ECS 检查的硬错误；同时连 Android 也改传 `--latest=false` 后，GitHub 仓库首页 `Latest` 徽章将停留在历史 `v1.8.0`（不再由脚本依赖或自动更新）|E-2 E-10|保持 `delivery_check.py` 对既有 3 项核心环境的严格校验不变，新端环境仅作可选就绪度提示；在 Spec 中向用户明确确认 GitHub `Latest` 徽章策略|否|

## 选择与限制

### 1. Android Tag 迁移方案对比
- **方案 A（推荐）**：
  - `release.py` 改用全分页 API 拉取 `releases`，按严格 SemVer 筛选最新非 draft、非 prerelease 的 Android Release（同时识别新 `android-vX.Y.Z` 与历史过渡基线 `vX.Y.Z`），彻底不再依赖 `releases/latest`；
  - 新版本统一打 `android-vX.Y.Z` Tag、传 `KiraStream-android-vX.Y.Z.apk`、传 `--latest=false`（不抢占 `Latest`）；
  - `ota.py`（严格保持 Python 3.6 兼容）改用构造函数输出 `.apk` 直链 `.../releases/download/android-vX.Y.Z/KiraStream-android-vX.Y.Z.apk`，并在 `render()` 与 ECS 健康自检（L88）统一复用；
  - `release.py` 的 `verify()`、`verify_ota()` 与 `check` 按当前最新 Android Tag 的实际形态做**过渡期双态校验**（历史 `v*` 校验旧附件与旧 OTA URL，新 `android-v*` 校验新附件与 `.apk` 直链），确保过渡期 `make release-check` 100% 绿灯；
  - `delivery_controller.py`、`android_preview.py`、`android_notes.py` 同步适配 `android-v*` 与非 Android 子模块排除；
  - 新版 `AppUpdater.kt`（L81/L145）同步适配 `android-v*`（并优先从 `downloadUrl` 解析 Tag）。
  - **优点**：历史 `v1.5.11`–`v1.8.0` Tag 零篡改；已上线 `v1.5.1`–`v1.8.0` 手机主下载路径 100% 无缝升级；过渡期 `make release-check` 与后续 `android-v*` 发布全链路无断点。
  - **残余限制**：① 早于基线 `1.5.11` 的极旧 `v1.4.0`–`v1.5.0` 客户端因 DTO 无 `downloadUrl` 字段无法走直链；② `v1.5.1`–`v1.8.0` 旧客户端点击次级按钮「查看发布页」仍跳 `/releases/tag/vX.Y.Z`（主下载按钮完全正常，升至新版后恢复）；③ 修改 `AppUpdater.kt` 会使本次 PR 被 `android_notes` 记为 `mixed`，下次正式发 Android 版需按规范补录一条 `[Android <合并SHA>]` 中文说明。
- **方案 B（拒绝）**：继续让 Android 独占 `vX.Y.Z` 与 `releases/latest`（违背 `U-3`）。
- **方案 C（拒绝）**：批量删除/重打历史 `v1.5.11`–`v1.8.0` Tag（违反禁止覆盖已发版本铁律）。

### 2. 全端独立工作流落地形态与防裸环境安全机制
- **方案 A（推荐）**：一次性落齐 5 条新独立解耦工作流 + 升级 `release-android.yml` + 公共离线可单测工具 `.agents/scripts/platform_release.py` + 统一规范文档 `docs/guidance/multi-platform-release.md`：
  1. **统一前置安全门禁（`preflight` 无 `environment` 作业）**：所有新端工作流在进入任何受保护 `environment:` 作业前，必须先由无 `environment` 的 `preflight` 作业核验：`publish_release=true` 或签名/部署模式仅允许 `refs/heads/main`；进入签名/部署模式前必须经 GitHub API 确认目标受保护环境已预先创建且配置了 `main` 分支策略（防止 GitHub Actions 隐式创建裸环境）；检查目标端源码/构建文件是否就绪，缺失则明确 fail-fast 报错。
  2. **`release-ios.yml`**（`macos-15`）：`unsigned-ipa` 模式零凭据编译 `KiraStreamKit.xcframework` + `xcodebuild archive -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO`（注入 `MARKETING_VERSION`/`CURRENT_PROJECT_VERSION`）+ 直接封包 `Payload/KiraStreamIOS.app` 生成 `.ipa` + SHA-256 + 可选 `ios-vX.Y.Z` 非 latest Release；`testflight` 模式覆盖 `CODE_SIGNING_ALLOWED=YES` 并强校验 `ios-production` 受保护环境与凭据。
  3. **`release-macos.yml`**（`macos-15` Apple Silicon）：`unsigned-dmg` 模式对接 `:desktop-macos:packageDmg` + SHA-256 + 可选 `macos-vX.Y.Z` 非 latest Release；`notarized-dmg` 模式预留 `macos-production` 签名公证门禁；在 PR #69 未合入主干前 fail-fast 指引前置模块。
  4. **`release-windows.yml`**（`windows-latest`）：独立 Windows 打包 + SHA-256 + 可选 `windows-vX.Y.Z` 非 latest Release；预留 `signed` 模式 `windows-production` 凭据门禁；目标构建栈（Compose Desktop `:desktop-windows` vs Electron `apps/desktop`）在 Spec 中由用户确认。
  5. **`deploy-admin.yml` 与 `deploy-web.yml`**（`ubuntu-latest`）：默认 `package` 模式零凭据构建静态产物 tar.gz + SHA-256（Admin 同步校验 `Dockerfile` 构建与 `VITE_API_BASE_URL` 注入）并可选发 `admin-v*`/`web-v*` 非 latest Release；`ecs-deploy` 模式经 `preflight` 校验 `web-production` 受保护环境后才调度部署；`apps/web/package.json` 尚未初始化前 fail-fast 明确提示。
- **方案 B（拒绝）**：合并 macOS/Windows 为单一 matrix workflow（违背 `U-2`），或在本次顺带修改 `services/api` / `docker-compose.ecs.yml` / 初始化 `apps/web` 业务代码（越界且引入生产后端部署风险）。

### 3. 待在 Spec 交稿时向用户确认的 3 个产品取舍
1. **Windows 端构建目标（关联 R-6）**：`release-windows.yml` 默认以 **Compose Multiplatform Desktop（`apps/android/desktop-windows`，与 PR #69 macOS 保持统一技术栈，模块合入即用）** 为主，还是采用现有 **Electron `apps/desktop`**？
2. **GitHub 仓库首页 `Latest` 徽章策略（关联 R-8）**：全端统一 `--latest=false`（彻底无人独占 `Latest`，仓库首页 `Latest` 徽章留在历史 `v1.8.0` 或由维护者按需手工切换），还是仍让 Android 在发新 `android-v*` 时作为展示性 `Latest`（但脚本侧绝不再查 `releases/latest`）？
3. **Web / Admin 静态发版形态（关联 R-7）**：确认本次不改 `services/api` 与 `deploy/docker-compose.ecs.yml`（零生产后端部署），先落齐 `package` 静态归档与 Docker 校验 + 预留 `ecs-deploy` 受保护门禁。
