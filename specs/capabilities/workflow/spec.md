# 需求调查与审批

基线 96e0a7f。依据 kirastream-spec-flow 和 test_spec_flow.py。原检查只核对 Full 的摘要与关键词，无法判断证据有效性。

### workflow.review
Full 需独立审阅，草稿交给用户后停止。仅自审时只能讨论。普通 Lite 允许作者复核。
- 保留 | 只读咨询或追问 | 收到问题 | 只解释，不更改文件或审批状态
- 保留 | 普通 Lite | 交稿 | 作者自审反例后用普通消息提交草稿并停下

### workflow.independent-review
Full 先有可追溯调研，再独立审阅产品、技术和测试。高风险或性能、架构先独立复查调研。严重问题解决并复核后才可正式交稿，用户批准才可实施。普通 Lite 保留自审，复杂 Lite 需独立综合复核。所有需批准的草稿均以普通消息附路径交稿后立即结束本轮，不弹窗、不等待中实施。
- 保留 | 只读咨询或追问 | 收到问题 | 只解释，不更改文件或审批状态
- 保留 | 普通 Lite | 交稿 | 作者自审反例后用普通消息提交草稿并停下
- 正常 | 高风险 Full | 先独立复核调研，再并行检查同版材料 | 可区分调研和三类正式评审，仍需用户明确批准
- 失败 | Full 或复杂 Lite 仅自审、严重项未解决或摘要过期 | 尝试交稿和归档 | 阻止晋级，保留原材料
- 边界 | Full 评审通过，尚未获用户批准 | 交付草稿 | 普通消息给链接后立即结束，状态为 DRAFT，无弹窗、默认同意或后续实施
- 边界 | 同一 Lite 范例 | 切换普通与复杂档位 | 普通允许自审，复杂仅自审时只可讨论，独立复核后可交稿

### workflow.evidence
明确目标的离线命令核对引用、结论、版本和未决项。证据变化使旧评审失效。Hook 只提示当前步骤，不替用户授权。
- 边界 | 仅有调研文件 | 运行提醒和显式检查 | 提醒调查阶段，不索取后续材料
- 失败 | 源码行不存在、缺实验、关键假设未解或证据变动 | 核查证据并尝试沿用旧结论 | 定位错误并要求补查或重审
- 正常 | 真实有效的证据与非阻塞未知 | 执行结构检查 | 保留未知边界，通过可判定项，禁止自动授权
- 失败 | 断开的记录行、失效批准摘要或后加的必测项 | 执行检查 | 不得漏掉退回意见、关键未知及测试变化

### workflow.scope
Lite 与 Full 在验收设计前记录原话、约束和最小行为。普通 Lite 自查，复杂 Lite 及 Full 先由独立读者仅据原始输入定界，回传后再对照候选。后续评审反查交付行为，建议保留来源。仅交稿的请求以普通消息交稿后停下。
- 正常 | 仅给故障和限制 | 独立读者先定界再看候选 | 逐项指出不能由证据推出的产品行为，保留必要保护
- 保留 | 普通 Lite 和已确认的提议 | 作者自查 | 无需独立读者，保留原提议及其独立确认出处
- 边界 | 沿用相同目标编号却偷偷改写验收 | 遮住作者理由对照原话 | 读者必须退回越界行为，不能用脚本绿灯代替语义核对

### workflow.scope-check
Hook 分阶段只提醒。显式命令核对来源、必要性字段、独立范围摘要和交付引用。未确认提议、未知及未决引用不能成为验收、任务、测试或归档。读者核对语义、来源真实性与授权。
- 失败 | 未知、读者建议、未决或未验证引用 | 直接写入交付 | 命令非零，指出文件和引用
- 正常 | 定义必要保护 | 有直接目标和两项论证，或缺其中之一 | 仅完整的记录能过结构检查
- 边界 | 仅完成范围材料 | 触发提醒及检查，随后改动范围 | 提醒不阻断，早期检查无需后置文件，旧范围结论失效
- 失败 | 验收改为无依据行为 | 用旧指纹申请归档 | 不移动或覆盖材料

### workflow.push-pr
同仓任务推送后，开发机离线也能建立唯一 PR，自动生成说明、策略与检查，更新不破坏人工内容。
- 正常 | 已确认含补丁的任务 | 首次推送后断开开发机 | 自动填好一单、一个策略、真实 CI 无需点批准
- 边界 | 重复事件、手工 PR 或非任务推送 | 重投或补提交 | 不重复开单、不覆盖手工内容、不误接管

### workflow.merge-policy
主干强制 PR 和当前必需检查，合并与发布分别核对授权。仅合入确认过的内容，替换、乱序或并发不得用旧结论。
- 正常 | 仅合并获准且无需部署 | 当前三项 CI 和授权门禁成功 | 无人值守合并、删远端、跳过发版
- 失败 | 普通推送、过期授权或必需检查异常 | 尝试直推、换头或绕开检查 | 合并前阻止，给出具体原因
- 边界 | 并发任务或同一提交修改发布信息 | 旧结果迟到或主干前进 | 重新核验，过期结果不能起效

### workflow.release-continuity
保留删远端、签名发布、独立后端部署与断点续发恢复不重复发布能力，并将 Android 新发版本切换为平台前缀 `android-vX.Y.Z` Tag 与 `KiraStream-android-vX.Y.Z.apk`（历史 `v1.5.11`–`v1.8.0` Tag、Release 资产与 `versionCode` 单调递增零改动）；`release.py`、`delivery_controller.py` 与 `android_preview.py` 彻底解除对仓库级 `GET /releases/latest` 的依赖，改用全分页拉取 `releases` 按严格 SemVer 筛选最新非 draft/非 prerelease 的 Android Release（平滑衔接历史 `v*` 基线与新 `android-v*`）；`ota.py`（严格兼容 ECS Python 3.6）改用 URL 构造函数向 ECS 下发 `.apk` 直链并在渲染与 ECS 健康自检统一复用，确保已上线 `v1.5.1`–`v1.8.0` 客户端主下载不断链；`release.py` 的 `verify()`/`verify_ota()`/`make release-check` 按当前最新 Android Tag 形态执行过渡期双态校验；同步更新 Android `AppUpdater.kt`（L81 优先从 `downloadUrl` 解析 Tag 拼 `releasePage`，L145 兜底切为 `android-v*`）与 `AppUpdaterTest.kt`；同时保持 `ci.yml` `publish.needs`、具名 6 项密钥传递、远端 Tag 目标 SHA/证书指纹/包名/API URL/校验和校验及 `deploy-backend.yml` 独立部署零回归
- 正常 | 仓库存在历史 `v1.5.11`–`v1.8.0` 与多条其他端 Release（如 `ios-v99.0.0`、`macos-v5.0.0`、更高版本 `draft`/`prerelease`、`""`/`None`/`-rc1` 异常标签、乱序与 `v1.9.0` vs `android-v1.10.0`，总计超 100 条分两页），已签署 Android `patch` 交付并在主干触发发布 | 执行 `release.py plan`、`publish`、`verify` 与 `ota.render`/`verify_ota` | 全分页（`--paginate --slurp`）按严格数值 SemVer 筛选最新非 draft/非 prerelease Android Release（零调 `releases/latest`、`1.10.0 > 1.9.0`、同版 `android-v* > v*`、`publish` 草稿/冲突检测亦覆盖第 2 页）；创建 `android-vX.Y.Z` Tag 与 `KiraStream-android-vX.Y.Z.apk` + `.sha256` + `release.json`；验证远端 Tag 目标 SHA、APK 签名证书 SHA-256/包名/版本码/生产 API URL 与校验和一致；`ota.py` 写入 `.apk` 直链并通过 ECS 健康自检与 `verify_ota`
- 边界 | 本 PR 以 `release:skip` 合入主干后、首个 `android-v*` 尚未发布，线上仍停留在历史 `v1.8.0`（附件 `KiraStream-v1.8.0.apk`，ECS 返回 `/releases/tag/v1.8.0`）；随后再演练发布首个 `android-v1.8.1`（附件 `KiraStream-android-v1.8.1.apk`，ECS 返回 `.apk` 直链） | 分别调用真实 `metadata()`、`release.py check`、`verify` 与 `health`（含反向错配对照） | 过渡期双态校验识别历史 `v1.8.0` 按旧附件名与旧 OTA URL 通过，若 `v1.8.0` 被误配 `.apk` 直链立即报错；新态 `android-v1.8.1` 按新附件名与 `.apk` 直链通过，若误配旧 `/releases/tag/v1.8.1` 立即抛 `OTA mismatch`；真实 `metadata()` 同时接受 `v1.8.0` 与 `android-v1.8.1` 并拒绝 `ios-v1.8.0`
- 边界 | 线上存在 `android-v1.8.1` 与过渡期 `v1.8.0`，后端 `/api/v1/app/version` 返回仅含 `latestVersion`/`downloadUrl`/`changelog` 的 JSON（含带 `?query`/`#fragment` 链接与 `isNewerVersion("2.0.0", "android-v1.8.1")` 比较，且发版构建会注入 `-PKIRASTREAM_VERSION_NAME=1.8.1`） | 实调 `AppUpdater(currentVersion = "1.5.11").checkForUpdates(...)`（注入 mock HTTP）及 `isNewerVersion` / `deriveDirectApkUrl` / `deriveReleasePageUrl` / `buildMirrorCandidates` | 已装旧版 `v1.5.1`–`v1.8.0` 等价路径原样透传 `.apk` 直链并产出 3 路大陆镜像；新版 `checkForUpdates()` 在注入 `1.8.1` 发版构建下仍稳定通过且正确填充 `apkDownloadUrl` 与 `releasePageUrl`（截断 `?`/`#` 解析出 `/releases/tag/android-v1.8.1` 或过渡期 `/releases/tag/v1.8.0`）；`isNewerVersion("2.0.0", "android-v1.8.1")` 返回 `false`；非直链兜底输出 `android-v1.8.1`
- 失败 | 触发已公开 `android-v1.8.1` 的 OTA 同步故障（含接口仍返回旧 `/releases/tag/v1.8.1`）后恢复重跑，或向 ECS Python 3.6 环境传入含注入字符的 OTA 文本/非法版本号/降级版本号 | 执行 `ota.apply` 成功与失败回滚、`ota.download_url`/`ota.render` 校验、`release.py plan`/`verify` 断点续发（`resume=true`）及 Python 3.6 语法/API 检查 | `ota.apply` 对字面量 `.apk` 直链健康校验成功，遇到旧 `/releases/tag/v1.8.1` 或容器重建异常立即原子恢复原 `/etc/kirastream.env` 与原镜像；注入文本、非法版本号与降级版本被拒绝；同版本 `ota.render` 幂等；`resume=true` 串联 `plan()`+`verify()` 仅核验 `refs/tags/android-v1.8.1` 与附件不重打标签；`ota.py` 100% 通过 Python 3.6 语法与 3.7+ API 禁令检查
- 保留 | 仓库同时存在手工 `android-preview.yml` 审批流、自动 `delivery_controller.py` 协调流（含 `settled()` 成功/失败双分支）、既有部署路径授权（有无 `--deploy`）、持续失败替代修复（`DELIVERY_STOPPED`/`DELIVERY_REPLACEMENT`）、连续两轮发版（`v1.8.0 -> android-v1.8.1 -> android-v1.8.2`）与 `deploy-backend.yml` 后端部署 | 执行手工预览/审批发布模拟、`delivery_controller` 协调与 `settled()` 核验、部署路径/替代修复回归及工作流静态核查 | 两轮连续发版全链路通过；`describe()`/`android_preview.create()`/`release.plan()` 展示均含 `android-vX.Y.Z`；`settled()` 成功分支校验 `android-v*` 并生成标签链接，已公开后 ECS 失败准确提示勿重发；命中部署路径无许可停在合并前、有许可跟踪独立部署；持续失败原单停止重试、只放行授权修复单并保留两单结果；`ci.yml` `publish.needs`、`release-android.yml` 6 项具名密钥、历史 `v1.5.11`–`v1.8.0` 及 `deploy-backend.yml`/`services/api/` 零改动

### workflow.delivery-result
任务维护者在 GitHub 获知等待、成功或失败的位置、影响和下一步。
- 正常 | 维护者已指定 | 只合并或发布全部成功 | 能在站内看到真实结果与链接
- 失败 | 建单失败、检查失败或部分上线 | 任务停止或恢复 | 失败有入口，已发生的副作用可辨，恢复后无过期成功消息

### workflow.delivery-guidance
规范、Skill、Hook 和命令行采用同一授权与验收规则，缺少本地提示仍能安全交付。
- 保留 | 草稿、已授权或 Hook 不可用 | 请求交稿或推送 | 草稿停下，提醒不阻塞，命令行和远端均按授权工作

### workflow.local-cleanup
明确开始新开发任务时，在动手修改前自动检查并回收同仓已合入主干、最新提交相符且已空闲的本地任务分支。保留无法核实或仍被使用的分支，说明结果。
- 正常 | 当前在干净主干，存在多个已合入且空闲的旧分支 | 开始新任务 | 从最新主干创建，普通及压缩合并分支自动回收，结果可追溯
- 边界 | 电脑仍在干净且已确认合入的旧任务 | 创建并切换新分支 | 先切换后清理，创建失败时保留原分支
- 保留 | 当前未完成、工作区不干净、其他工作树占用或处于 Git 操作中 | 请求新任务 | 不打断未完成工作，不删占用分支、工作树和保护引用
- 边界 | 无可靠合入证明、存在新提交或同名冲突 | 自动核对 | 只删除证据完整的任务，列出跳过原因
- 失败 | 远端不可用或凭据、查询、分页失败 | 启动任务 | 不使用过期结果删除，清理故障不妨碍从已核实主干开始开发
- 失败 | 校验后分支、工作树或主干变化，或两个入口并发 | 提交删除 | 变化对象保留，重复运行不重复删除或报假成功

### workflow.local-entry
开发规范、Skill 和非阻塞 Hook 指向同一新任务入口。只读问答、继续原任务不自动清理，保留原有人工核对方式。
- 正常 | 有或没有 Hook | 助手开始开发 | 两种路径都调用统一入口，规范与提示一致，用户无需额外清理命令
- 保留 | 只读咨询、继续原任务或人工预览 | 运行对应入口 | 不自动删分支，手工预览和指定提交清理能力保留

### workflow.kmp-module-boundary
`apps/android` 在保留 `:app` 目录位置、包名与 APK 输出路径不变的前提下配置为 KMP 多模块 Gradle 工程并新增 `:core-anime`（独立 `android.namespace` 与 `JVM_17`），同时声明 `androidTarget`、`jvm("desktop")`、`iosArm64` 与 `iosSimulatorArm64` 四个目标，由 `:app` 依赖 `:core-anime`，且 `:core-anime` 在 macOS 本地可独立通过四端编译检查、在 Android 与 Desktop JVM 上独立运行单测
- 正常 | `apps/android` 已新增 `:core-anime` KMP 模块并由 `:app` 依赖 | 在 macOS 本地执行 `:core-anime` Android/Desktop/iOS 四端编译与 Android/Desktop 单测，并检查 `:app` 构建 | 四端编译任务与 Android/Desktop 单测均成功，`:app` 产出路径保持 `apps/android/app/build/outputs/apk/release/app-release.apk`
- 边界 | 某开发者在 `:core-anime/src/commonMain` 中误引入 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*` | 执行 `commonMain` 多目标编译（含 Desktop / iOS）与静态边界扫描 | 编译器与静态扫描立即报错阻止合入，确保共享层隔离边界不可被静默穿透

### workflow.ci-release-and-r8-gates
移除已废弃的 `apps/desktop` Electron 雏形目录并同步精简根 `package.json` / `package-lock.json` 工作区依赖；将 `packages/brand/sync_brand_icons.py` 桌面图标同步目标迁至 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 避免回写复活 `apps/desktop/`；同步更新 `README.md` 与 `ARCHITECTURE.md` 消除旧 Electron 桌面端描述；同时完整保留 `packages/shared-types`、`apps/admin`、Android 自动发版与 OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）、R8 混淆规则与 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 全绿零退化
- 正常 | 已删除 `apps/desktop/` 并更新 `package.json`、`package-lock.json`、`README.md` 与 `ARCHITECTURE.md` | 在仓库根目录运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 并检查目录与 workspace 列表 | `apps/desktop` 不存在；`packages/shared-types` 与 `apps/admin` 正常完成 `tsc --noEmit` 与 `vitest run`；`compliance_scan.sh`、Go `vet`/`test -race` 与全部交付脚本单测全绿
- 边界 | 已将 `packages/brand/sync_brand_icons.py` 桌面图标输出迁移至 `packages/brand/exports/desktop/` | 执行 `python3 packages/brand/sync_brand_icons.py`（或 `make sync-brand-icons`）并检查工作区目录 | `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 均生成且非空；`apps/desktop/` 不会被重新创建
- 保留 | 仓库同时存在 `apps/admin/Dockerfile`、`apps/android` KMP 工程与 `.github/workflows/ci.yml` `android-gate` | 核查 `apps/admin` 构建（`npm run build --workspace=@kirastream/admin`）、`apps/android` JVM 单测与 `assembleDebug`/`assembleRelease` 及 `ci.yml` 任务配置 | `@kirastream/admin` 构建成功且正常引用 `@kirastream/shared-types`；Android R8 Release APK 路径与 `ci.yml` `android-gate` 零变更零退化

### workflow.android-notes
Android 用户更新说明只含客户端影响的中文内容，签署、预览与发布结果一致，新发布缺合格说明或核验失败即阻断且不回填提交标题、不改已发布元数据；同步修复 `android_notes.py` 路径分类器，将 `apps/android/` 下的非 Android APK 子模块（`shared-ios/`、`desktop-macos/`、`desktop-windows/`、`desktop-shared/`）以及非 Android 源集（`macosMain`/`appleMain`/`wasmJsMain`/`nativeMain`）准确归类为 `other`，同时严格保留 `apps/android/settings.gradle.kts`、`build.gradle.kts`、`gradle/libs.versions.toml` 等影响 Android APK 构建的根配置仍归类为 `client`
- 正常 | 提交变更仅包含 `apps/android/shared-ios/build.gradle.kts`、`apps/android/desktop-macos/native/macos/KiraNowPlayingBridge.swift`、`apps/android/desktop-macos/licenses/LGPL-2.1.txt`、`apps/android/desktop-shared/src/main/Main.kt`、`apps/android/desktop-windows/build.gradle.kts` 或 `apps/android/core-common/src/{macosMain,appleMain,wasmJsMain,nativeMain}/Platform.kt`；以及对照混合变更与未知路径 | 运行 `android_notes.impact(paths)` | 全部非 Android APK 子模块与非 Android 源集准确返回 `"other"` 且零异常；与 `:app` 组合时返回 `"mixed"`；未知子模块或未知源集仍 fail-closed 抛 `ValueError`
- 保留 | 在隔离仓库中存在纯后端、纯 Android 客户端（含 `apps/android/settings.gradle.kts`、`build.gradle.kts`、`gradle/libs.versions.toml`、`:app`/`commonMain`）、混合、非 Android 子模块及重复历史条目，以及英文标题、缺说明、篡改聚合结果、不可读差异与旧版续发样本 | 执行自动与手工发布预览、模拟签署、篡改聚合、模拟发布及恢复已发布版本 | APK 根配置与客户端源集严格判为 `"client"`；排除纯服务、工程项与非 Android 子模块，混合仅留客户端，按先后去重且签名摘要与展示一致；英文标题、缺合格说明、篡改聚合结果、不可读差异或未补录历史均阻断，不回填提交标题，旧版续发不改已发布元数据

### workflow.multi-platform-release-pipelines
新增 4 条彼此物理拆分解耦、互不阻塞的独立客户端发布工作流：`.github/workflows/release-ios.yml`（`macos-15`、`ios-v*`、`ios-production`）、`.github/workflows/release-macos.yml`（`macos-15`、`macos-v*`、`macos-production`，对接 Compose Desktop `:desktop-macos:packageDmg`）、`.github/workflows/release-windows.yml`（`windows-latest`、`windows-v*`、`windows-production`，与 `release-macos.yml` 完全物理分离，按已确认 KMP/CMP 路线对接 Compose Desktop `:desktop-windows:packageMsi`）与 `.github/workflows/release-web.yml`（`ubuntu-latest`、`web-v*`、`web-production`）；四条工作流统一采用 `workflow_dispatch` 按需手动触发、独立 `concurrency` 组与合理 `timeout-minutes`、强制 `--latest=false` 不抢占仓库 `Latest` 徽章，绝不挂入 `ci.yml` `publish.needs` 或耦合 `delivery_controller.py`；受保护模式（`testflight`/`notarized-dmg`/`signed`/`deploy`）作为 fail-closed 环境与凭据预检门禁占位，在未完成专项实测接入前即使环境与凭据齐备亦非零退出明确提示（绝不假绿灯、绝不执行未验证上传或部署）；将 `apps/ios/project.yml#L31-L32` 版本字面量参数化为 `$(MARKETING_VERSION)`/`$(CURRENT_PROJECT_VERSION)`（保留 `settings.base` 默认值 `"1.7.0"`/`"1"` 确保 `ios-gate` 零回归），使 `release-ios.yml` 零凭据模式可动态注入版本号并产出带 SHA-256 的未签名 `.ipa`；对主干尚未就绪的目标端执行显式 fail-fast 就绪检查，绝不静默产出空包或脏 Release
- 正常 | 在 `main` 核查 `release-ios/macos/windows/web.yml` 四条独立工作流定义、`apps/ios/project.yml` 参数化（保留 `"1.7.0"`/`"1"` 默认值），并在 PR 触发 `ios-gate`（以及合入 `main` 后按需执行 `release-ios.yml` `mode=unsigned-ipa, version=0.1.0, build_number=10, publish_release=false`） | 合入前执行 YAML 契约静态校验、iOS 封包/版本号辅助单测与 PR `macos-15` `ios-gate`；合入后在 `main` 触发 `release-ios.yml` 实跑演练 | 4 条工作流物理独立（macOS 与 Windows 分离）、仅 `workflow_dispatch` 触发、独立 `concurrency`、强制 `--latest=false` 且不挂入 `ci.yml` `publish.needs`；`apps/ios/project.yml` 参数化且 `ios-gate` 默认 `"1.7.0"`/`"1"` 全绿；合入后实跑产出 `KiraStream-ios-v0.1.0-unsigned.ipa` 且 `Payload/KiraStreamIOS.app/Info.plist` 中 `CFBundleShortVersionString == "0.1.0"`、`CFBundleVersion == "10"` 且 `.sha256` 一致
- 边界 | 在主干当前目录树（已具备 `apps/ios` + `shared-ios`，尚无 `apps/android/desktop-macos/build.gradle.kts`、`apps/android/desktop-windows/build.gradle.kts`、尚无 `apps/web/package.json` 或缺少 `scripts.build`）触发各端 `preflight` 源码就绪校验 | 分别调用 `ios`、`macos`、`windows`、`web` 就绪校验及对应合成目录对照 | `ios` 在主干通过、缺 `shared-ios` 失败；`macos` 在主干 fail-fast 提示等待 `desktop-macos` 合入、合成存在时通过；`windows` 在主干 fail-fast 提示等待 KMP/CMP `desktop-windows` 合入、合成存在时通过；`web` 在缺失 `package.json` 或缺少 `scripts.build` 时 fail-fast、合成含 `scripts.build` 时通过，绝不产出空包或脏 Release

### workflow.platform-release-preflight-guard
全部新增客户端发布工作流在进入任何受保护 `environment:` 作业或公开 Release 写入前，必须先经无 `environment` 声明的 `preflight` 作业（`permissions: { contents: read, actions: read }`）执行离线可单测的统一安全与契约门禁：`publish_release=true` 或受保护模式仅允许在 `refs/heads/main` 且 `HEAD` 匹配远端 `main` 时放行，且 `publish-release` 与受保护占位作业均须作业级 `if:` 双重守卫 `github.ref == 'refs/heads/main'` 并在长耗时构建后二次复检主干与 Tag 唯一性（防 TOCTOU 竞态）及交叉核验 `build-*` 产出摘要；进入受保护 `environment:` 模式前经 GitHub REST API fail-closed 核实目标环境已预先存在且分支策略严格限定仅 `main` 分支（对齐 `delivery_check.py`，404/403/500/`null`/空策略/非 `main` 或 tag 策略一律拒绝，阻止 GitHub Actions 隐式自动创建无保护裸环境）；全部新工作流顶层最小权限 `contents: read`、零 `secrets: inherit`、构建与发版分离且零 `${{ inputs.* }}` 直接插值进 `run:`；强校验严格 SemVer、正整数 `build_number`、平台前缀 Tag 精确唯一性（绝不覆盖已存在 Tag）、basename 格式 SHA-256 校验和与目标端源码就绪度；保持 `services/api/`、`deploy/docker-compose.ecs.yml`、`apps/android/app/build/outputs/apk/release/app-release.apk` 输出路径、`delivery_check.py` 既有 3 项核心环境检查与 `make pre-merge` / `make test-delivery` / `make test-lifecycle` 全绿零回归
- 失败 | 在非 `main` 分支或过期 `main`（`HEAD != 远端 main`，含构建完成后主干前进的 TOCTOU 窗口）尝试以 `publish_release=true` 或受保护模式触发任一新端工作流；在 `main` 触发受保护模式但目标 `*-production` 环境 API 返回 404/403/500/`deployment_branch_policy: null`/空分支策略/非 `main` 分支或 tag 策略；或目标环境与凭据均已配齐时执行受保护占位作业；以及传入非法 SemVer/非法 `build_number`/非法平台/已存在远端 Tag（含近似前缀 `ios-v1.0.0-rc1` 对照） | 运行无 `environment` 的 `preflight` 校验、YAML 安全静态审计、`publish-release` 二次复检与摘要交叉比对及受保护占位作业测试 | 非 `main`、过期 `main`（含 TOCTOU 复检）、API 404/403/500/`null`/空策略/非 `main` 或 tag 策略、非法参数与已存在精确 Tag 全部 fail-closed 拒绝（`ios-v1.0.0-rc1` 不误杀 `ios-v1.0.0`）；全部 4 条 YAML 顶层 `permissions: { contents: read }`、`preflight` 具 `actions: read` 且无 `environment:`、`publish-release` 与受保护作业均双重守卫 `github.ref == 'refs/heads/main'`、零 `secrets: inherit`、零 `${{ inputs.* }}` 直接插值进 `run:`、构建与发版分离且交叉核验 `sha256`、`timeout-minutes` 完备；受保护占位作业在环境与凭据齐备时仍非零退出提示未启用真实上传/部署（零假绿灯）；`write_sha256` 写 basename 格式、`publish_github_release` 必传 `--latest=false` 与 `--target <sha>`
- 保留 | 在本地与 CI 运行全仓既有控制面与构建门禁（含模拟远端仅存在既有 3 个核心环境、缺失 4 个新端环境的 `delivery_check.py` 离线回归） | 运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle`、`make delivery-check`、`check_kmp_boundaries.sh` 及 Android JVM 单测与 Debug/Release APK 构建 | `make test-lifecycle` 实际执行新增 `test_platform_release.py` 且全绿；`delivery_check.py` 离线与只读核验在仅存在既有 3 个核心环境时零报错；`services/api/`、`deploy/docker-compose.ecs.yml` 与 `app-release.apk` 输出路径零变更；全部门禁与 Android 构建全绿

### workflow.multi-platform-release-guidance
新增 `docs/guidance/multi-platform-release.md` 并在 `docs/guidance/production-deploy.md`、`docs/guidance/push-delivery.md` 建立交叉索引，完整记录全部客户端与后端交付线的源码目录、触发方式、统一 `<platform>-vX.Y.Z` Tag 规范、产物与校验和命名、各受保护 GitHub Environment 与 Secrets 清单、当前源码就绪状态（含 PR #69 `desktop-macos/build.gradle.kts#L206` 版本参数衔接说明）、已上线 Android `v1.5.1`–`v1.8.0` OTA 兼容边界与早于基线 `v1.4.0`–`v1.5.0` 限制，以及后续新端源码合入与正式签名接入步骤
- 正常 | 查阅新增 `docs/guidance/multi-platform-release.md` 及 `docs/guidance/production-deploy.md`、`docs/guidance/push-delivery.md` 索引 | 运行离线文档交叉链接检查并核对全部 6 条交付线（Go 后端 + Android/iOS/macOS/Windows/Web）内容 | 文档引用到的工作流与脚本路径 100% 存在、索引双向可达、无虚构已配置凭据，清晰标注 `v1.5.1`–`v1.8.0` 兼容、`v1.4.0`–`v1.5.0` 限制与 PR #69 `desktop-macos/build.gradle.kts#L206` 版本参数衔接说明

### workflow.macos-packaging-and-verification
落地 Apple Silicon（`arm64`）原生打包（`.app`/`.dmg`）、LGPL 动态库合规校验与分层本地实测验证闭环：构建并产出原生 `arm64` `.app` 应用包与 `.dmg` 安装镜像，嵌入精简 Swift/JNI 媒体会话桥接库、固定版本与 SHA-256 的 18 个松散可替换 LGPL `libmpv` 动态库（仅落构建目录、全部剥离 `/nix/store` `LC_RPATH` 并补齐 `@loader_path` 重签）、`quickjs-kt` 运行时与跨端对齐的 `jlink` 模块集及 UTF-8 JVM 参数，随包附带 `LGPL-2.1.txt`、`LGPL-3.0.txt` 与 `THIRD_PARTY_NOTICES.txt`（含对应源码/构建配方出处与 macOS 替换重签说明）；统一 `Info.plist` `LSMinimumSystemVersion=13.0`、全部自编 `.dylib` Mach-O `minos == 13.0` 与全部 18 个 `libmpv` `.dylib` `minos <= 13.0`；打包产物及挂载 `.dmg` 只读卷内 `.app` 均通过全量 20 个 `.dylib` `file`/`lipo`（`arm64`）、`vtool`/`otool -l`/`otool -L`（零 `/nix/store`、`/opt/homebrew`、`/usr/local` 或 `/Users/` 路径，且 `LC_RPATH` 含 `@loader_path`）、`codesign --verify --deep --strict`、`hdiutil verify` 及零 `test-only` 残留的正式诊断入口冷启健康校验（清空 `DYLD_*` 与隔离 `HOME`，实证自卷内 `resources/` 加载自编桥接库、`libmpv` 含 `-Dgpl=false` 无 `-Dgpl=true`、`libavcodec` `avcodec_license()` 以 `LGPL` 开头且无 `--enable-gpl`/`--enable-nonfree`、原生 `QuickJs`、`sqlite-jdbc` 在只读 `.dmg` 下提取至隔离缓存建库、以及 `GBK` 字符集与 TLS `SSLContext` 全部成功）；建立完整本地与合入验证闭环，包含 KMP 三核心 `desktopTest`（基线 `>=109` 零退化且断言 `executed > 0`）、桌面共享与 macOS 适配单测、1080p `libmpv` 帧输出定量吞吐/步长/回收测试、CI 同版 Gradle `8.10.2` 下对齐 `ci.yml` 的 Android 全量测试与 Debug/Release APK + 桌面联合构建回归、`check_kmp_boundaries.sh` 与 `make pre-merge` 全绿，并在交付报告如实单列自动化、本机打包与人工真机边界
- 正常 | 在 Apple Silicon macOS 完成精简原生桥接编译、固定 SHA-256 18 个 LGPL `libmpv` 动态库 RPATH 修复与桌面打包 | 产出 `.app` 与 `.dmg`，依次核查全部 20 个 `.dylib` 的 `file`/`lipo`、`vtool`/`otool -l`、`otool -L`、`Info.plist`、三份许可证声明文件（含源码/配方与替换重签说明）、`codesign --verify --deep --strict`、`hdiutil verify`，并挂载只读 `.dmg` 清空 `DYLD_*` 与隔离 `HOME` 调用正式诊断入口检验卷内 `.app` | 主程序与全部 20 个 `.dylib` 均为 `arm64`，`LSMinimumSystemVersion == 13.0`、自编 `minos == 13.0` 且 `libmpv` 18 库 `minos <= 13.0`；全量 `.dylib` 零 `/nix/store`、`/opt/homebrew`、`/usr/local`、`/Users/` 且含 `@loader_path`；三份许可证与声明文件齐全；直出 `.app` 与只读 `.dmg` 卷内 `.app` 签名及镜像校验全过；冷启自卷内 `resources/` 加载桥接库、`libmpv`（`-Dgpl=false` 无 `-Dgpl=true`）、`libavcodec`（`LGPL` 无 `--enable-gpl`/`--enable-nonfree`）、原生 `QuickJs`、`sqlite-jdbc` 建库查询、`GBK` 字符集与 TLS `SSLContext` 全成功且零 `test-only` 生产路径
- 边界 | 核对本机 Homebrew JDK 门禁开关与合规 JDK 边界说明；在 854×480 彩条（非 64 字节对齐）、720p→1080p 变分辨率及 1080p 连续视频帧样本上运行 `libmpv` `SW "bgr0"` -> Skia `BGRA_8888` 端到端帧输出基准 | 执行多行垂直对齐步长/色彩校验、ABR 实际分辨率切换与 1080p 连续帧端到端性能及回收压测 | 854×480 顶/中/底同列对齐无斜切且红蓝通道准确（零 RB 反转）；720p→1080p 实际输出帧尺寸由 `1280×720` 切换为 `1920×1080` 且像素非零无越界；1080p 端到端单帧 P95 `< 16.6ms`（P50/P95/Max 与宿主机型记入 `report.md`）、停止后双实例 `libmpv`/渲染上下文与堆外缓冲计数归零且 RSS 增量 `< 32 MB`；清晰区分本地 Homebrew JDK 开关与 CI 合规 JDK 环境边界

### workflow.windows-packaging-ci-boundaries
建立可复现的 Windows x64 安装包打包与 CI 验证闭环并守住全仓零回归：按固定 SHA-256 校验和随包分发 MIT 兼容 LGPL `libmpv-2.dll`（附 `THIRD_PARTY_LICENSES/LGPL-2.1.txt` 与源码对应信息及可替换路径，严禁向 Git 仓库提交大体积二进制，打包前/探针期校验不含 `--enable-gpl`），在 `windows-latest` 按固定 SHA-256 拉取 `Microsoft.Web.WebView2` NuGet 并以 MSVC `/MT` 静态链接 `WebView2LoaderStatic.lib` 编译打包轻量进程外 `kira-webview2-sniffer.exe`（经导入表机械断言零动态 VC++/`WebView2Loader.dll` 依赖），显式声明必需运行时模块清单（含 `jdk.charsets`/`jdk.crypto.ec`/`java.sql`/`java.desktop` 等）与锁定首期桌面混淆策略，产出固定 `upgradeUuid` 且支持覆盖升级保留用户数据的 3 段版本用户级 `.msi` 安装包与缓解未签名 SmartScreen 的便携 `.zip`；新增独立 GitHub Actions `windows-latest` 工作流（显式配置 WiX v3 PATH 与 MSVC 环境、运行三核心与桌面测试含真实 Windows `libquickjs.dll`、对裁剪后运行时执行无头 `--smoke-check` 启动探针含 `libmpv-2.dll`/ECDSA TLS/UTF-8/`GB18030`/序列化/`sqlite-jdbc`/`libquickjs.dll`/`kira-webview2-sniffer.exe`、执行打包与静默升级校验）；扩展 `check_kmp_boundaries.sh` 守卫 `:desktop-shared` 零 OS 独占依赖（含 `libmpv-2.dll` 与 `kira-webview2-sniffer.exe`）及 `:desktop-windows` 禁用全局抢占钩子，确保 `:desktop-windows` 配置期在 Linux/macOS 零副作用，并保证 `:core-common` 零业务污染、双域零互依、MIT 合规、Android `:app` 依赖树/APK 路径/R8 序列化器与 DEX URL 及 Ubuntu `android-gate`（Gradle `8.10.2`）、既有 `apps/desktop/` Electron 种子与 `make pre-merge` 及 Go 后端/OpenAPI 零回归
- 正常 | 配置完成 `:desktop-shared`、`:desktop-windows`（含固定 SHA-256 `Microsoft.Web.WebView2` NuGet 与 MSVC `/MT` 编译 `kira-webview2-sniffer.exe` 任务）与 `ci-windows.yml`（固定 SHA-256 LGPL `libmpv-2.dll`、WiX v3 PATH、用户级 3 段版本 MSI 与 `--smoke-check`） | 在 `windows-latest` 执行三核心与桌面测试、MSVC `/MT` 编译与导入表检查 `kira-webview2-sniffer.exe`、`createDistributable` 裁剪运行时 `--smoke-check`（含 `--print-version`）、`packageMsi` 与便携 `.zip` 构建 | `:core-music:desktopTest` 真实加载 `libquickjs.dll` 全绿；`kira-webview2-sniffer.exe` 导入表零 `WebView2Loader.dll`/`VCRUNTIME140*.dll`/`MSVCP140*.dll` 动态依赖；裁剪运行时 `--smoke-check` 实证 `libmpv-2.dll` 无 `--enable-gpl` 加载、`kira-webview2-sniffer.exe --check-runtime` 返回 `"status":"ok"` 且版本非空、ECDSA 本地 TLS 握手（`SSLServerSocket`）、`UTF-8` 默认编码、`GB18030` 字符集、三核心 `@Serializable` 往返、非阻塞代理、`sqlite-jdbc` 与 `libquickjs.dll` 全绿；`.msi`、便携 `.zip`、松散可替换 `libmpv-2.dll` 与许可文件齐全且 `git ls-files` 零大二进制
- 失败 | 在临时副本向 `:desktop-shared` 注入 Win32/`com.apple.`/反向依赖 `:desktop-windows`/硬编码 `libmpv-2.dll` 或 `kira-webview2-sniffer.exe`，向 `:desktop-windows` 注入 `RegisterHotKey`/`SetWindowsHookEx`，向 `:app` 注入 `org.jetbrains.compose`，篡改 DLL 或 WebView2 NuGet SHA-256，以及使用 `java --limit-modules` 剔除 `jdk.charsets`/`jdk.crypto.ec`/`java.sql` 运行 `--smoke-check` | 依次运行 `check_kmp_boundaries.sh`、SHA-256 校验脚本与缺模块 `--smoke-check` | 全部负测均确定性以非零退出码失败并报告具体违规项，无法静默放行
- 保留 | 仓库并存既有 `:core-common`/`:core-anime`/`:core-music`、Android `:app`、`apps/desktop/` Electron 种子与 Go 后端/OpenAPI | 执行 `make pre-merge`、`check_kmp_boundaries.sh`、Ubuntu Gradle `8.10.2` 下 `android-gate` 与显式 `:app:dependencies` + `:app:assembleRelease -PKIRASTREAM_API_URL=https://api.example.com/` 产物 DEX 校验及 `git diff` 核查 | `make pre-merge` 与 `android-gate` 全绿；`:app` 依赖树零 `org.jetbrains.compose` 桌面工件且保持 `androidx-compose-bom:2025.01.01`；Release APK 固定路径与 `classes*.dex` 中 API URL 及 `$$serializer` 均保留；`services/api`/`openapi.yaml`/`shared-types`/`apps/desktop/`/`:app` 零生产代码改动
- 边界 | 在 `windows-latest` CI 静默安装 `v1.0.0` `.msi` 并在 `%LOCALAPPDATA%\KiraStream\data\` 写入带校验和的用户库、SQLite 与离线样本后，覆盖安装同 `upgradeUuid` 的 `v1.0.1` `.msi` | 执行 `msiexec /i ... /qn` 覆盖升级、查询 Windows `HKCU` Uninstall 注册表项（并核查 `HKLM` 无重复）并运行新版本 `--smoke-check --print-version` | 升级返回成功码 `0`；系统卸载注册表仅存在唯一 1 条 KiraStream 记录且 `DisplayVersion` 更新为 `1.0.1`；新程序 `--print-version` 输出 `1.0.1`；`%LOCALAPPDATA%\KiraStream\data\` 全部预置文件 SHA-256 逐字节零变动

### workflow.web-deploy-and-gates
交付 `apps/web` 容器部署资产（仅交付独立 `apps/web/Dockerfile` 与配置 SPA `try_files` 回退、静态缓存头、`X-Content-Type-Options: nosniff` 与 `Referrer-Policy: no-referrer` 的 `nginx.conf`，记录同域反代 `/api/`+`/healthz`+WS `proxy_read_timeout >= 75s`+`X-Forwarded-For` 规范，不改动共享 `deploy/docker-compose.prod.yml`、`deploy/Caddyfile` 与线上 `deploy/docker-compose.ecs.yml`）与自动化验证门禁：更新 `package-lock.json` 并按 `apps/admin/Dockerfile` 4 文件隔离上下文核验锁文件兼容，`apps/web` 的 Vitest 单元与 DOM 集成测试（`.test.ts` 兼容 `compliance_scan.sh`）自动纳入 `make pre-merge` 与 CI，显式验证 `vite build` 生产构建零错误，并交付可复用 Playwright 浏览器 E2E 方案文档（不入仓脚本、不改动 `.github/workflows/ci.yml`）
- 正常 | 新增 `apps/web`、更新 `package-lock.json` 并编写 `apps/web/Dockerfile`、`apps/web/nginx.conf` 与反代/E2E 验证方案文档 | 执行 `make pre-merge`、`npm run build --workspace=@kirastream/web`，核对 `nginx.conf` 安全头、`try_files` 与首屏 chunk 不含 `hls.js`，并在仅含 `apps/admin/Dockerfile` 声明的 4 文件隔离临时目录运行 `npm ci --workspace=@kirastream/shared-types --workspace=@kirastream/admin --dry-run` | `make pre-merge` 与 `vite build` 退出码 0；`hls.js` 拆分为独立按需 chunk；`nginx.conf` 含 `try_files $uri $uri/ /index.html;`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer` 与缓存头；`apps/admin` 4 文件隔离上下文 `npm ci` 兼容通过，共享 `deploy/` 与线上 `deploy/docker-compose.ecs.yml` 零改动
- 保留 | 核对 `Makefile`、`.github/workflows/{ci,deploy-backend}.yml` 与 `deploy/{docker-compose.ecs.yml,docker-compose.prod.yml,Caddyfile}` | 比对变更前后门禁与部署文件 | 既有 Go/Android/Admin/Desktop 门禁、自托管模板与 ECS 生产编排全部零改动零退化
