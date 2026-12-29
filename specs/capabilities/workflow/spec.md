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
移除已废弃的 `apps/desktop` Electron 雏形目录并同步精简根 `package.json` / `package-lock.json` 工作区依赖；将 `packages/brand/sync_brand_icons.py` 桌面图标同步目标迁至 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 避免回写复活 `apps/desktop/`；同步更新 `README.md` 与 `ARCHITECTURE.md` 消除旧 Electron 桌面端描述；同时完整保留 `packages/shared-types`、`apps/admin`、Android 自动发版与 OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）、R8 混淆规则与 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 全绿零退化，并将 `ci.yml` `android-gate` 演进为保留精确必需检查名与全量 Android/KMP/R8 校验深度的 fail-closed 步骤级按需门禁（常驻执行 `check_kmp_boundaries.sh`，非 Android 改动数秒返回 `success`）
- 正常 | 已删除 `apps/desktop/` 并更新 `package.json`、`package-lock.json`、`README.md` 与 `ARCHITECTURE.md` | 在仓库根目录运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 并检查目录与 workspace 列表 | `apps/desktop` 不存在；`packages/shared-types` 与 `apps/admin` 正常完成 `tsc --noEmit` 与 `vitest run`；`compliance_scan.sh`、Go `vet`/`test -race` 与全部交付脚本单测全绿
- 边界 | 已将 `packages/brand/sync_brand_icons.py` 桌面图标输出迁移至 `packages/brand/exports/desktop/` | 执行 `python3 packages/brand/sync_brand_icons.py`（或 `make sync-brand-icons`）并检查工作区目录 | `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 均生成且非空；`apps/desktop/` 不会被重新创建
- 保留 | 仓库同时存在 `apps/admin/Dockerfile`、`apps/android` KMP 工程与演进后的 `.github/workflows/ci.yml` `android-gate` | 核查 `@kirastream/admin` 构建、`apps/android` JVM 单测与 `assembleDebug`/`assembleRelease` 及 `ci.yml` `android-gate` 步骤级按需配置 | `@kirastream/admin` 构建成功且正常引用 `@kirastream/shared-types`；Android 命中时 R8 Release APK 路径与全量构建单测零退化；非 Android 改动时 `android-gate` 常驻执行 `check_kmp_boundaries.sh` 并按 fail-closed 条件跳过 Gradle 保持 `conclusion: success`

### workflow.android-notes
Android 用户更新说明只含客户端影响的中文内容，签署、预览与发布结果一致，新发布缺合格说明或核验失败即阻断且不回填提交标题、不改已发布元数据；同步修复 `android_notes.py` 路径分类器，将 `apps/android/` 下的非 Android APK 子模块（`shared-ios/`、`desktop-macos/`、`desktop-windows/`、`desktop-shared/`）以及非 Android 源集（`macosMain`/`appleMain`/`wasmJsMain`/`nativeMain`）准确归类为 `other`，同时严格保留 `apps/android/settings.gradle.kts`、`build.gradle.kts`、`gradle/libs.versions.toml` 等影响 Android APK 构建的根配置仍归类为 `client`
- 正常 | 提交变更仅包含 `apps/android/shared-ios/build.gradle.kts`、`apps/android/desktop-macos/native/macos/KiraNowPlayingBridge.swift`、`apps/android/desktop-macos/licenses/LGPL-2.1.txt`、`apps/android/desktop-shared/src/main/Main.kt`、`apps/android/desktop-windows/build.gradle.kts` 或 `apps/android/core-common/src/{macosMain,appleMain,wasmJsMain,nativeMain}/Platform.kt`；以及对照混合变更与未知路径 | 运行 `android_notes.impact(paths)` | 全部非 Android APK 子模块与非 Android 源集准确返回 `"other"` 且零异常；与 `:app` 组合时返回 `"mixed"`；未知子模块或未知源集仍 fail-closed 抛 `ValueError`
- 保留 | 在隔离仓库中存在纯后端、纯 Android 客户端（含 `apps/android/settings.gradle.kts`、`build.gradle.kts`、`gradle/libs.versions.toml`、`:app`/`commonMain`）、混合、非 Android 子模块及重复历史条目，以及英文标题、缺说明、篡改聚合结果、不可读差异与旧版续发样本 | 执行自动与手工发布预览、模拟签署、篡改聚合、模拟发布及恢复已发布版本 | APK 根配置与客户端源集严格判为 `"client"`；排除纯服务、工程项与非 Android 子模块，混合仅留客户端，按先后去重且签名摘要与展示一致；英文标题、缺合格说明、篡改聚合结果、不可读差异或未补录历史均阻断，不回填提交标题，旧版续发不改已发布元数据

### workflow.multi-platform-release-pipelines
新增并保持 4 条彼此物理拆分解耦、互不阻塞的独立客户端发布工作流：`.github/workflows/release-ios.yml`（`macos-15`、`ios-v*`、`ios-production`）、`.github/workflows/release-macos.yml`（`macos-15`、`macos-v*`、`macos-production`，对接 Compose Desktop `:desktop-macos:packageDmg`）、`.github/workflows/release-windows.yml`（`windows-latest`、`windows-v*`、`windows-production`，与 `release-macos.yml` 完全物理分离，对接 Compose Desktop `:desktop-windows:packageMsi`）与 `.github/workflows/release-web.yml`（`ubuntu-latest`、`web-v*`、`web-production`）；四条工作流统一采用 `workflow_dispatch` 按需手动触发、独立 `concurrency` 组与合理 `timeout-minutes`、强制 `--latest=false` 不抢占仓库 `Latest` 徽章，绝不挂入 `ci.yml` `publish.needs` 或耦合 `delivery_controller.py`；受保护模式（`testflight`/`notarized-dmg`/`signed`/`deploy`）作为 fail-closed 环境与凭据预检门禁占位，在未完成专项实测接入前即使环境与凭据齐备亦非零退出明确提示（绝不假绿灯、绝不执行未验证上传或部署）；保持 `apps/ios/project.yml#L31-L32` 版本参数化（默认值 `"1.7.0"`/`"1"` 确保独立 `.github/workflows/ci-ios.yml` `ios-gate` 零回归），使 `release-ios.yml` 零凭据模式可动态注入版本号并产出带 SHA-256 的未签名 `.ipa`；对主干尚未就绪的目标端执行显式 fail-fast 就绪检查，绝不静默产出空包或脏 Release
- 正常 | 在 `main` 核查 `release-ios/macos/windows/web.yml` 四条独立工作流定义、`apps/ios/project.yml` 参数化（保留 `"1.7.0"`/`"1"` 默认值）及独立 `.github/workflows/ci-ios.yml`（含合入 `main` 后按需执行 `release-ios.yml` `mode=unsigned-ipa, version=0.1.0, build_number=10, publish_release=false` 契约） | 执行 `test_platform_release.py` YAML 契约静态校验、iOS 封包/版本号辅助单测与独立 `ci-ios.yml` `ios-gate` 校验 | 4 条工作流物理独立（macOS 与 Windows 分离）、仅 `workflow_dispatch` 触发、独立 `concurrency`、强制 `--latest=false` 且不挂入 `ci.yml` `publish.needs`；`apps/ios/project.yml` 参数化且 `ci-ios.yml` `ios-gate` 默认 `"1.7.0"`/`"1"` 零回归；`release-ios.yml` 契约与 `Info.plist` `CFBundleShortVersionString == "0.1.0"`/`CFBundleVersion == "10"` 及 `.sha256` 校验全绿
- 边界 | 主干已包含 `apps/ios`、`shared-ios`、`desktop-macos` 和 `desktop-windows`，Web 仍缺少构建入口 | 对照主干与合成目录，运行各端的源码就绪预检 | 主干 iOS、macOS 和 Windows 通过源码就绪检查。分别移除共享桥接或桌面构建文件时，对应端立即失败。Web 缺少 `package.json` 或 `scripts.build` 时失败，补齐后通过。预检不创建发布包。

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

### workflow.ci-platform-split
将 `iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)`（`macos-15`）从 `.github/workflows/ci.yml` 物理拆出至独立工作流 `.github/workflows/ci-ios.yml`（`name: KiraStream iOS CI`），仅监听 `pull_request` 代码类事件（`opened`/`synchronize`/`reopened`/`ready_for_review`，零 `edited`/`labeled`/`unlabeled` 重复运行）、`push: main` 与 `workflow_dispatch`，PR 级并发组按 `ci-ios-pr-<number>` 启用 `cancel-in-progress: true`、非 PR 事件（`push: main` 与 `workflow_dispatch`）按独立 `run_id` 隔离并发组且 `cancel-in-progress: false`（绝不互相取消），`run-name` 区分 `PR <num> <head> <base>` / `Main <sha>` / `Manual <ref_name> <sha>`，配置展开无花括号的 `on.pull_request.paths` 与 `on.push.paths`；新增离线可单测的统一路径分类器 `.agents/scripts/ci_changes.py`（纯标准库实现不跨 `/` 匹配 `*`、支持 `**/` 匹配零或多层的 GitHub Actions 兼容 glob 引擎，显式分离 `android`/`ios_pr`/`ios_push` 与 `unknown_paths`，纳入 `apps/android/*/build.gradle.kts` 防跨模块 Gradle 配置毒化，支持全仓子目录 `**/*.md`/`**/*.rst` 并收窄 `apps/android/core-*/schemas/**/*.json`，预登记 `apps/android/desktop-windows/**` 与 `.github/workflows/ci-windows.yml` 且零文件冲突，严格满足凡 `android_notes.impact == "client"` 路径必令 `android == True` 且 `unknown_paths == []`）；`.github/workflows/ci.yml` 保持 3 项既有必需检查精确作业名、无顶层 `concurrency:`、保留全部 7 类 PR 事件（含 `unlabeled` 删标恢复）、`pre-merge-gate` 全量执行 `make pre-merge` 与末尾 `publish` 作业（`needs: [release-plan, pre-merge-gate, android-gate]` 与 6 项具名密钥），新增 `fetch-depth: 0` 的 `changes` 作业（PR 用 `merge-base..head`、`push: main` 仅接受非零合法祖先 `before..sha` 否则以退出码 `0` fail-closed 输出 `android=true`）驱动 `android-gate` 步骤级按需执行（常驻无条件执行 `check_kmp_boundaries.sh`，重步骤采用 fail-closed 条件 `!= 'false'` 执行 JDK/Gradle/APK，仅 `== 'false'` 时数秒跳过并返回 `conclusion: success`，绝不使用作业级 `if:` 变为 `skipped`）；同步在仓库引导文档建立全仓多端 CI 拆分矩阵与路径边界规范
- 正常 | 准备 Android 应用源码、共享源集、后端、文档、桌面端、iOS 源码和构建文件的独立差异，覆盖 PR 的 21 条和主干的 24 条 iOS 路径规则 | 运行 `ci_changes.classify()`、`ci_changes.py ci`、工作流结构和变异测试 | 仅应用源码跑 Android。核心模块的 `commonMain` 或 `commonTest` 另在主干异步跑 iOS。后端、`docs/`、桌面壳源码和 `ci-windows.yml` 均不触发移动端重型构建。iOS 源码和 `apps/ios/README.md` 只命中 iOS。共享桥接构建文件及根 Gradle 配置命中两端，桌面模块构建文件命中 Android 和主干 iOS。iOS 工作流仅对代码类 PR 事件按 PR 号取消旧运行，其他事件按运行 ID 隔离。三类运行标题与路径清单均通过精确校验。
- 边界 | 在临时 Git 仓库与路径样本上构造 6 类边界输入：1) PR 合并前 `main` 前进新增 Android 文件而分支仅改文档；2) `git mv apps/android/app/src/main/A.kt docs/A.md` 重命名与含空格/中文路径；3) `push: main` 合法祖先纯文档（`android=false`）与全零/非祖先/畸形 SHA 或空 diff（fail-closed）；4) 未登记路径 `unknown_dir/foo.txt`、`apps/android/schemas/1.json`、`apps/android/unknown-mod/Foo.kt` 与 `classify([])`；5) `glob_match` 跨 `/` 负向样本及 `**/*.md` 零/多层样本；6) 全部 `android_notes.impact == "client"` 代表路径（含 `core-common/schemas/foo.gradle.kts`）及全仓 `git ls-files` | 执行 `ci_changes.py ci`、`ci_changes.glob_match()` 与 `android_notes` 交叉性质测试 | 1) PR 三点差异不被前进的 `main` 污染；2) `--no-renames` + `-z` 捕获原路径判 `android=true` 且中文/空格不误报；3) `push` 合法祖先文档返回退出码 `0` 与 `android=false`，异常/空 diff 均返回退出码 `0` 与 `android=true`；4) 未登记路径入 `unknown_paths` 且 `ci` 模式输出 `android=true`；5) `*` 严禁跨 `/`、`**/*.md` 匹配根与子目录；6) 全部 `android_notes` `"client"` 路径 100% 满足 `android is True` **且 `unknown_paths == []`**，全仓 `git ls-files` 零 `unknown_paths`
- 保留 | 主干要求 3 项 GitHub Actions 检查和独立交付授权，Windows 工作流已由 #76 合入 | 审查 `ci.yml` 与 `ci-windows.yml` 的依赖关系，执行 `make test-agent-check test-lifecycle` 及工作流变异测试 | 主 CI 保留 7 类 PR 事件、原作业名、无顶层并发配置、完整 `make pre-merge` 和末尾的 `publish`。仅 `publish` 接收 6 项具名密钥。Android 作业常驻执行 KMP 边界扫描，只有明确输出 `false` 才跳过 9 项 Gradle 任务。写反条件、跳过边界检查或忽略构建失败时测试报错。Windows CI 保持独立，不加入 `publish.needs`。
- 正常 | 多端发布指南列出 Windows 独立工作流 `ci-windows.yml`、各端源码就绪状态和移动端 CI 路径矩阵 | 运行 `test_platform_release.py` 与 `test_ci_split.py` 的文档回归测试 | 发布指南、本地验证指南、iOS README 和桥接测试注释都指向 `.github/workflows/ci-ios.yml`，引用的工作流与脚本均存在。

### workflow.ci-conditional-delivery-gate
`.github/workflows/delivery.yml` 在 `workflow_run.workflows` 新增 `KiraStream iOS CI`，将 `concurrency: { group: trusted-delivery, cancel-in-progress: false }` 下沉至 `jobs.coordinate.concurrency`（避免跳过的事件抢占并发槽），并在 `coordinate.if` 精细放行 `KiraStream iOS CI` 的 `pull_request` 完成事件与 `push` 非成功完成事件（不拦截 `KiraStream CI` 与 `Deploy Backend to ECS` 的 `push: success`）；`.agents/scripts/delivery_controller.py` 的 `pr_ready()` 复用 `ci_changes.classify(changed)` 在既有 `ci.yml` 校验之后（对 `unknown_paths` 可提前拦截）执行条件门禁：无论 `ios_pr` 真假，命中 `unknown_paths` 立即经路径字符脱敏后返回独立非「等待」错误触发 `stop()`（提示须先单独合入 `--control` 登记 PR）；命中 `ios_pr` 时首先核查 PR 头提交树是否含 `.github/workflows/ci-ios.yml`（单 PR 安全回退支持：仅当头树已删该文件且当次 `ci.yml` `attempts/{run_attempt}/jobs` 自身已通过 `iOS Native Gate` 时放行，否则立即非「等待」`stop()`），若头树含该文件则**不限文件数量始终**查询并强制校验 `ci-ios.yml` 最新 `pull_request` 运行的身份防重放绑定（`head_repository`、`path`、`head_branch`、`pull_requests`、`display_title == f"PR {n} {sha} {base}"`、`created_at` 与 `attempts/{run_attempt}/jobs` 内精确唯一 `iOS Native Gate` `conclusion == "success"`），仅当查无运行且 `len(changed) > 300` 时立即返回独立非「等待」错误触发 `stop()`（提示拆分 `<=300` 文件 PR，不拼接误导性“重跑”后缀），查无运行且 `len(changed) <= 300` 时返回「等待」，未命中 `ios_pr` 时零查询 `ci-ios.yml`；离线纯标准库单测强制锁定 `ci-ios.yml` `on.pull_request.paths` == `ci_changes.IOS_PR_PATHS` 且 `on.push.paths` == `ci_changes.IOS_PUSH_PATHS`；`settled()` 严格仅核验 `ci.yml` 与条件 `deploy-backend.yml`，绝不等待 `ci-ios.yml`；控制器另提供独立于 `settled()` 的 `check_async_ios_main()`，遵守「事件仅作提示」通过单页 `api.request(...per_page=20)` 拉取已完成 `ci-ios.yml` `push: main` 运行，按 `git rev-list --first-parent` 拓扑距 `self.base` 最近的主干提交（同提交取最大 `(id, run_attempt)`）复核 `attempts/{run_attempt}/jobs`，确认失败后反查合并 PR（缺 PR 兜底建去重 Issue）复用 `notify()` 向维护者发站内回归告警，单次瞬时 API/Git 异常仅打 warning 绝不阻塞主干交付或 Android 发版
- 正常 | 模拟受管 PR 分别触及 (a) 纯 Android+`commonMain` 路径（`ios_pr=False`）与 (b) `apps/ios/Sources/App/AnimeViews.swift` 路径（`ios_pr=True`），采用穿透真实 `ci_changes.classify()` 的夹具、实渲染 `ci-ios.yml` `run-name` 模板并严格区分 `attempts/{n}/jobs` 路由，同时校验 `ci-ios.yml` 实际 YAML `paths` 与 `ci_changes` 常量表 | 依次执行 `delivery_controller` 协调（`ci-ios.yml` 缺失/运行中 -> 失败 -> 重试成功）与纯标准库 YAML/Python 路径集合等价及变异测试 | 1) `ios_pr=False` 时零访问 `ci-ios.yml`，`ci.yml` 通过即合入；2) `ios_pr=True` 时缺失/运行中返回「等待」零失败通知，失败立即 `stop()` 带数值 job ID 阻断合并，重试成功后自动合入；3) `ci-ios.yml` 实渲染 `run-name` 精准通过 `pr_ready()`（加 1 个尾随空格被拦）；4) `on.pull_request.paths` == `IOS_PR_PATHS` 且 `on.push.paths` == `IOS_PUSH_PATHS`（注释条目或移错键变异必失败）
- 失败 | 在受管 PR 场景下注入 9 类故障/攻击/回退样本：1) `unknown_paths` 非空（同时覆盖 `ios_pr=False` 与 `ios_pr=True`，含 `@team`/`<tag>` 异常路径字符）；2) 301 文件命中 `ios_pr`（分别测：无 `ci-ios.yml` 运行 -> `stop()`、有失败/伪造 `ci-ios.yml` 运行 -> `stop()`、有合法通过 `ci-ios.yml` 运行 -> 放行；另对照 300 文件无运行 -> 等待、301 文件 `ios_pr=False` -> 放行）；3) 伪造 `head_repository`/`path`/`head_branch`/`pull_requests`（错 PR/错 base/空）/`workflow_dispatch` 或 `push` 诱饵；4) `display_title` 错配或 `created_at < pr.created_at`；5) `ci-ios.yml` 作业缺失/同名重复/错 SHA/`skipped`/`cancelled`/`failure`；6) attempt 1 成功但 attempt 2 失败（验证查 `attempts/2/jobs` 而非裸 `/jobs`）；7) `reconcile()` 首次通过但终检 `L277` 翻红的 TOCTOU；8) 单 PR 安全回退（PR 头树已删 `ci-ios.yml` 且 `ci.yml` 通过 `d.IOS_JOB` -> 放行）；9) 恶意/残缺删除 `ci-ios.yml`（头树已删但 `ci.yml` 未通过 `d.IOS_JOB` -> 非等待 `stop()`） | 运行 `delivery_controller.py` 离线对抗单元测试 | 1)、2 缺运行、9) 均立即返回不含误导「重跑」后缀的独立非「等待」错误，路径经脱敏零 `@`/`<`，触发 `gate(sha, False)` + `notify()`；2 失败/伪造、3)–7) 全部阻断合入（`merged == []`）；8) 合法单 PR `git revert` 成功放行合入
- 边界 | 主干合入 `M1`，`ci.yml` 通过（含 `publish / preflight`），模拟 `ci-ios.yml` `push: main`：`in_progress`、`failure`（含 attempt 1 成功 / attempt 2 失败）、非祖先/跨仓/错路径诱饵、旧提交 `M1(id=200, fail)` 早于后继新提交 `M2(id=199, ok)` 的拓扑乱序、非 iOS 新提交 `M1b` 推进主干但 `M1` 仍为最近失败提交、`merged_pr=None` 兜底建去重 Issue、以及瞬时 API 抛错；另对 `.github/workflows/delivery.yml` 验证 `jobs.coordinate.concurrency` 下沉与 10 组 `coordinate.if` 真值表 | 运行 `Controller.settled()`、`Controller.check_async_ios_main()`、`Controller.run()` 与 `delivery.yml` 真值表契约测试 | `settled()` 在 `ci-ios.yml` `in_progress`/`failure` 下均返回 `True`；`check_async_ios_main()` 走单页 `api.request(...per_page=20)`、`in_progress`/非祖先/跨仓/错路径 0 告警、按 `rev-list --first-parent` 拓扑序使 `M2(ok)` 覆盖旧 `M1(id=200, fail)` 0 告警、attempt 2 失败准确发 1 次去重告警（`M1b` 推进与多次轮询不刷屏）、`merged_pr=None` 建去重 Issue、瞬时 API 异常仅打 warning 且 `Controller.run()` 仍正常合入就绪 PR；`delivery.yml` 并发组位于作业级且 10 组事件真值表全部准确

### workflow.project-status
按需展示本仓登记工作区、端或任务、取样时段、基线、独有与本地改动。逐项保留研究、活动、归档及报告证据，主干基线的活动任务即使没有分支增量也按项目去重可见。区分确认阻塞、待核实和已知进展。标出下一核实方与动作、证据定位和未覆盖项，未知不猜测。
- 正常 | 同仓有未推草稿、仅调研和多项归档并存的活动任务 | 查总览 | 按树对账，分项列阶段、证据和核实方，保留报告阻塞原有时点。无分支差异的主干活动材料也能找到
- 边界 | 旧干净工作区、分离头、锁定项、无可识别任务的本地改动同在 | 查总览 | 每树有去向，无独有改动与无证据分开，未知归属不猜
- 失败 | 局部材料损坏、工作树不可达或找不到基线 | 查总览并在恢复后重试 | 保留可读项和本地改动，指出缺口，重试可恢复，不把覆盖不足当作空项目

### workflow.project-pr-evidence
总览分别列示可对应的同仓 PR、技术检查、交付检查、合入事实和本地差异。按分支、提交、适用基线和运行版本核对。过期、不全、歧义和查询失败明示，不推断签署、许可及可交付性。
- 正常 | 开放 PR 有技术成功和要求处理的交付检查，另一 PR 已合入 | 核对同仓记录 | 状态分列，当前 PR 不可合并的明确证据只阻塞该 PR，已合入项的本地后续改动仍可见，无授权断言
- 边界 | 旧基线绿灯、同名分支、旧尝试成功或一项检查缺失 | 对照当前头和远端主干 | 不沿用过期结论，不串 PR，不把缺项当成功或拒绝
- 失败 | GitHub 不可用、返回空值、分页不足或查询途中版本改变 | 请求检查记录 | 只对受影响的部分标未知及原因，仍有本地结果，重试不拼接旧响应

### workflow.parallel-overlap
按每项自己的起点区分任务与主干、任务与任务。分列路径重叠、规则编号及可复核的单文件文本结果，标出未知和受限的比较。总览的关联能在同一证据版本的详情中定位，重查时可辨别版本变化。
- 正常 | 两任务共同改文件，规则集合不同，另有相同规则的不同改写 | 从摘要查详情 | 同一组版本与位置可追，文本冲突、干净、规则重叠独立显示
- 边界 | 两树起点不同，其中一项随后合入主干 | 按两个时点比较 | 排除纯基线漂移，合入的交集转为主干对照，不双算旧任务，不漏仍在主干的活动记录
- 失败 | 工作副本未提交、改名、删除、非文本、祖先或解析不可靠 | 核对重叠 | 保留可确认路径或意图，未演练与文本冲突、可干净合并分开

### workflow.workspace-dependencies
从有依据的共享模块关系或明确文件引用定位消费任务与提供方。列出方向、需求条件、双方版本、是否包含相关变更及核实方。证据不足时保留疑点，文件或模块关联不能单独判定阻塞或解除。
- 正常 | 消费草稿明确引用另一任务删除的唯一共享文件 | 展开关联 | 定位引用和删除证据、所需条件、消费版本与核实任务，提示核实，无硬顺序
- 边界 | 确认模块关系，提供方先通过检查，随后被消费端纳入或撤销 | 复查双方 | 分别说明提交可达与目标内容是否一致。撤销、局部改写和证据不足均不宣称可用
- 保留 | 重名、含糊描述、仅同路径或已无活动消费任务 | 检查关联 | 不猜目标或先后，未知有解释，既有未解决冲突不会被提示覆盖

### workflow.project-read-boundary
两个入口按次只读取必要证据。隔离不可信输入、不可访问项及采样中变化，保留其他可用结果。保护本地内容，支持取消退出和重新查询，不执行其他工作区代码，不写回、不改变原有检查、分支与交付流程。
- 保留 | 存在未提交材料、现有分支与检查配置 | 运行两个入口 | 无外发本地内容、写回和隐式刷新，既有检查与控制器行为保持
- 失败 | 不可信路径、跨树代码、超限输入、锁定或超时 | 查项目 | 不执行或跟随不可信内容，错误脱敏，可用项继续显示
- 边界 | 取样间发生换头、同路径改写或失去登记 | 再次核对采样身份 | 关联一起失效，指出需重查，不能把两版证据拼成结论
- 失败 | 全仓入口不可读或用户中途取消 | 结束运行 | 明确未完成，非零退出，回收进程，无遗留写入，下一次可重查
