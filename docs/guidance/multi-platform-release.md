# KiraStream 全端独立发布与部署规范

本文档定义 KiraStream 全仓库 **6 条独立解耦交付线（1 云端后端 + 5 客户端端）** 的统一发布规范、平台前缀 Tag 约定、受保护 GitHub Environment 边界、历史 Android OTA 兼容范围与接入步骤。

> 既有交付签署与主干保护细则见 [推送交付手册](push-delivery.md)；Go 后端部署与 Android 正式签名发布运维见 [公网部署与发版指南](production-deploy.md)。

---

## 一、全端交付线总览

| 交付线 | 源码目录 | 工作流文件 | 触发方式 | Tag 前缀 / 部署目标 | 受保护 Environment | 当前就绪状态 |
|---|---|---|---|---|---|---|
| **Go 云端后端** | `services/api` | `.github/workflows/deploy-backend.yml` | `push main`（路径过滤）或授权 `workflow_dispatch` | 阿里云 ACR 镜像 → 杭州 ECS（按 `main` SHA，不占客户端 Tag） | `ecs-production` | **已上线** |
| **Android** | `apps/android` (`:app` + `:core-*`) | `.github/workflows/release-android.yml` + `.github/workflows/android-preview.yml` | 签署 `push main` 自动发布或冻结预览手工发布 | `android-vX.Y.Z`（`KiraStream-android-vX.Y.Z.apk`）+ ECS OTA | `android-production` | **已上线**（历史 `v1.5.11`–`v1.8.0` 保留不改） |
| **iOS** | `apps/ios` + `apps/android/shared-ios` | `.github/workflows/release-ios.yml` | 按需 `workflow_dispatch` | `ios-vX.Y.Z`（`--latest=false`，`KiraStream-ios-vX.Y.Z-unsigned.ipa`） | `ios-production`（档 B 预留） | **档 A 零凭据可打包**；档 B（TestFlight）待配置环境与专项接入 |
| **macOS** | `apps/android/desktop-macos`（KMP/CMP） | `.github/workflows/release-macos.yml` | 按需 `workflow_dispatch` | `macos-vX.Y.Z`（`--latest=false`，`KiraStream-macos-vX.Y.Z-arm64.dmg`） | `macos-production`（公证预留） | 待 PR #69 合入主干（合入前 `preflight` 自动 fail-fast） |
| **Windows** | `apps/android/desktop-windows`（KMP/CMP） | `.github/workflows/release-windows.yml` | 按需 `workflow_dispatch` | `windows-vX.Y.Z`（`--latest=false`，`KiraStream-windows-vX.Y.Z-x64.msi`） | `windows-production`（签名预留） | 待 KMP/CMP Windows 模块合入主干（合入前 `preflight` 自动 fail-fast） |
| **Web 用户端** | `apps/web` | `.github/workflows/release-web.yml` | 按需 `workflow_dispatch` | `web-vX.Y.Z`（`--latest=false`，`KiraStream-web-vX.Y.Z.tar.gz`） | `web-production`（部署预留） | 当前为占位 `README.md`（初始化含 `scripts.build` 的 `package.json` 前自动 fail-fast） |

### 解耦铁律
1. **CI 门禁互不拖拽**：`.github/workflows/ci.yml` 中 `publish.needs` 严格维持 `[release-plan, pre-merge-gate, android-gate]`，绝不挂入 `ios-gate` 或其他端门禁；单端 Runner 波动、签名超时或源码未就绪绝不阻断其余端与 Go 后端部署。
2. **独立版本与独立队列**：各端各自维护独立 SemVer 版本号与独立 `concurrency` 队列，互不强制同步跳号。
3. **不耦合自动交付状态机**：iOS / macOS / Windows / Web 均采用按需 `workflow_dispatch` 手动触发，不侵入 `.agents/scripts/delivery_controller.py` 自动发版状态机。

---

## 二、统一平台前缀 Tag 与 `Latest` 策略

1. **Tag 命名**：全端统一使用 `<platform>-vX.Y.Z`（严格三位语义化版本，不含预发布后缀）：
   - `android-vX.Y.Z`、`ios-vX.Y.Z`、`macos-vX.Y.Z`、`windows-vX.Y.Z`、`web-vX.Y.Z`。
2. **解除脚本对 `releases/latest` 的依赖**：
   - `.agents/scripts/release.py`、`.agents/scripts/delivery_controller.py` 与 `.agents/scripts/android_preview.py` 已彻底移除对仓库级 `GET /releases/latest` 的调用，改为全分页拉取 `releases`（`gh api --paginate --slurp`）按严格数值 SemVer 筛选最新非 draft/非 prerelease 的 Android Release（平滑识别历史 `v1.5.11`–`v1.8.0` 与新 `android-v*`）。
   - 历史已公开发布的 `v1.5.11`–`v1.8.0` Tag 与资产**永久保留零改动**。
3. **仓库首页 `Latest` 展示约定**：
   - Android 新发 `android-v*` 保持作为仓库首页展示性 `Latest`（方便访客直接获取主力安装包），但任何脚本都不再依赖 `releases/latest`；
   - iOS / macOS / Windows / Web 全部通过 `.agents/scripts/platform_release.py` 强制传 `--latest=false`，永不抢占首页 `Latest` 徽章。

---

## 三、Android 旧版 OTA 兼容边界与过渡期说明

1. **平滑升级原理**：
   - `.agents/scripts/ota.py`（严格兼容 ECS Python 3.6）改由 `download_url(ver)` 直接向 `/etc/kirastream.env` 写入 `.apk` 直链：
     `https://github.com/red060324/kirastream/releases/download/android-vX.Y.Z/KiraStream-android-vX.Y.Z.apk`。
   - 经源码核实，线上已安装的 **`v1.5.1`–`v1.8.0`**（涵盖 `BASELINE=1.5.11` 之后全部正式版）在 `AppUpdater.deriveDirectApkUrl` 中对 `.apk` 结尾的 `downloadUrl` 直接原样透传走大陆镜像下载，因此主下载升级路径 **100% 不断链**。
2. **已知边界（诚实披露）**：
   - 早于基线 `1.5.11` 的极旧版本 **`v1.4.0`–`v1.5.0`** 因 `AppVersionResponseDto` 尚无 `downloadUrl` 字段，无法接收 `.apk` 直链；
   - `v1.5.1`–`v1.8.0` 旧版客户端内的次级按钮「查看发布页」仍指向 `/releases/tag/vX.Y.Z`（主按钮「下载更新」100% 正常），升级至包含新版 `AppUpdater.kt` 的版本后次级按钮即恢复指向 `android-vX.Y.Z`。
3. **过渡期双态校验**：
   - 在首个 `android-v*` 正式发版前，线上仍停留在历史 `v1.8.0`；`.agents/scripts/release.py` 的 `verify()`、`verify_ota()` 与 `make release-check` 会根据当前最新 Android Tag 的实际形态自动切换校验历史 `v*` 或新 `android-v*`，过渡期检查全程绿灯。

---

## 四、受保护 GitHub Environment、防裸环境门禁与凭据清单

### 1. 防隐式创建裸环境安全机制
所有新增工作流均采用三段作业分离（由 `.agents/scripts/platform_release.py` 统一校验）：
1. **`preflight`（无 `environment:`，`permissions: { contents: read, actions: read }`）**：在调度任何带 `environment:` 的作业或公开 Release 写入前，核验严格 SemVer、目标源码就绪度、`refs/heads/main` 且匹配远端 `main`、Tag 精确唯一性；进入受保护模式前经 GitHub API 严格确认目标 Environment 已预先存在且分支保护策略等于 `[("main", "branch")]`（对齐 `.agents/scripts/delivery_check.py`），**彻底杜绝 GitHub Actions 在首次调度时自动创建无保护裸环境**。
2. **`build-*`（无 `environment:`，继承 `contents: read`）**：执行构建并产出带纯 basename `.sha256` 的 Artifact，导出 `artifact_name` 与 `sha256`。
3. **`publish-release`（`permissions: { contents: write }`，作业级双重守卫 `refs/heads/main`）**：跨构建窗口后二次复检 `main` HEAD 与 Tag 唯一性（防 TOCTOU 竞态），交叉核验 `.sha256` 文件与 `build-*` job output 摘要，仅在校验全通过后以 `--latest=false` 发布。

> **受保护模式占位契约**：`testflight` / `notarized-dmg` / `signed` / `deploy` 当前均为 **fail-closed 预检占位**。即使后续维护者按表配齐受保护 Environment 与 Secrets，在专项后续 Spec 完成真实签名上传/公证/ECS 前端部署实测接入前，受保护作业仍以非零退出码明确阻断，**绝不返回假绿灯**。

### 2. 各端 Environment 与 Secrets 规划

| Environment | 归属工作流 | 状态 | 必需分支策略 | 所需 Secrets |
|---|---|---|---|---|
| `delivery-control` | `delivery.yml` | 已启用 | 仅 `main` 分支 | `DELIVERY_APP_KEY` |
| `ecs-production` | `deploy-backend.yml` | 已启用 | 仅 `main` 分支 | `ACR_USERNAME`, `ACR_PASSWORD`, `ECS_HOST`, `ECS_SSH_KEY` |
| `android-production` | `release-android.yml` | 已启用 | 仅 `main` 分支 | `ANDROID_KEYSTORE_BASE64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `ECS_HOST`, `ECS_SSH_KEY` |
| `ios-production` | `release-ios.yml` (`testflight`) | 按需创建 | 仅 `main` 分支 | `IOS_CERT_P12_BASE64`, `IOS_CERT_PASSWORD`, `IOS_PROVISIONING_PROFILE_BASE64`, `APP_STORE_CONNECT_API_KEY_BASE64` |
| `macos-production` | `release-macos.yml` (`notarized-dmg`) | 按需创建 | 仅 `main` 分支 | `MACOS_DEV_ID_P12_BASE64`, `MACOS_DEV_ID_PASSWORD`, `MACOS_NOTARY_APPLE_ID`, `MACOS_NOTARY_TEAM_ID`, `MACOS_NOTARY_PASSWORD` |
| `windows-production` | `release-windows.yml` (`signed`) | 按需创建 | 仅 `main` 分支 | `WINDOWS_SIGN_CERT_BASE64`, `WINDOWS_SIGN_CERT_PASSWORD` |
| `web-production` | `release-web.yml` (`deploy`) | 按需创建 | 仅 `main` 分支 | `ECS_HOST`, `ECS_SSH_KEY` |

> `.agents/scripts/delivery_check.py` 保持对既有 3 个核心受保护环境的严格检查，不会因尚未创建后 4 个可选平台环境而误报失败。

---

## 五、各端后续接入注意事项

1. **iOS（立即可用档 A 未签名 `.ipa`）**：
   - 在 GitHub Actions 手动运行 `Release iOS IPA`（`mode=unsigned-ipa`, `version=0.1.0`, `build_number=1`, `publish_release=false`）即可下载未签名 `.ipa` + `.sha256` 侧载实测（`apps/ios/project.yml#L31-L32` 已参数化 `MARKETING_VERSION`/`CURRENT_PROJECT_VERSION`；两处 Swift 运行时字符串 `SharedMemoryImageCache.swift#L93` 与 `KiraIOSContainer.swift#L129` 暂保持 `"1.7.0"`，留待后续 iOS 业务迭代改为读取 `Bundle.main`）。
2. **macOS（KMP/CMP `:desktop-macos`）**：
   - 待 PR #69（`apps/android/desktop-macos`）合入 `main` 后（已支持在 `apps/android/desktop-macos/build.gradle.kts#L206` 读取 `-PKIRASTREAM_VERSION_NAME`），`Release macOS DMG` 通过 `-Pkirastream.desktopOnly=true` 跳过 `:app` 校验并产出带动态版本号的 arm64 `.dmg`（注意 Compose Desktop / `jpackage` 要求 `MAJOR >= 1`，已在 `preflight` 拦截 `0.x.y`）。
3. **Windows（KMP/CMP `:desktop-windows`）**：
   - 待 `apps/android/desktop-windows/build.gradle.kts` 合入 `main` 且支持 `-PKIRASTREAM_VERSION_NAME`（`Release Windows MSI` 同样传入 `-Pkirastream.desktopOnly=true` 跳过 `:app` 校验；`jpackage` / Windows MSI 规范要求 `1 <= MAJOR <= 255`，已在 `preflight` 拦截 `0.x.y`，依托 JDK 17 `jpackage` + `windows-latest` WiX）后，即可直接运行 `Release Windows MSI` 产出 x64 `.msi`。
4. **Web（`apps/web`）**：
   - 初始化 `apps/web/package.json`（含 `scripts.build` 且输出至 `apps/web/dist`）合入 `main` 后，即可运行 `Release Web Static Package` 产出静态压缩包 `.tar.gz` + `.sha256`。
