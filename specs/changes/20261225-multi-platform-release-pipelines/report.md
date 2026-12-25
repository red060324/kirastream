# 交付记录

Digest: 0b7117cf25a34f001d7ddf95f4e372ee013b64f27f52d9231821fb7c91b5870d

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS Python 3.9 离线隔离临时仓|mock 双页 105 条 `--paginate --slurp` 嵌套 JSON（含多端/草稿/预发布/乱序/`v1.9.0` vs `android-v1.10.0`）及第 2 页 draft 续传与冲突用例|命令必含 `--paginate --slurp` 且零调 `releases/latest`；过渡态选 `v1.8.0`、新态按数值序选 `android-v1.10.0`、同版 `android-v* > v*`；`publish()`/`verify()`/`ota.render`/`verify_ota` 全部通过|`.agents/scripts/test_lifecycle.py`、`.agents/scripts/test_delivery_android.py`（`make test-lifecycle` 92/92 OK）|PASS|
|V-2.a|macOS Python 3.9 离线隔离临时仓|实调真实 `release.metadata()`（`v1.5.11`/`v1.8.0`/`android-v1.8.1`/`ios-v1.8.0`/篡改 `"tag"`）、空候选 `latest()` 及过渡态 `v1.8.0` 与新态 `android-v1.8.1` 下 `check`/`verify`/`health` 正反向用例|`metadata()` 补回 `v1.5.11` `"tag"` 并拒绝 `ios-v1.8.0` 与篡改 `"tag"`；空候选抛 `ValueError("no Android release found")`；双态正常路径退出 0，双向错配均抛 `OTA mismatch`|`.agents/scripts/test_lifecycle.py`（`make test-lifecycle` 19/19 OK）|PASS|
|V-3.a|macOS JDK 17 + Android SDK + Gradle|mock `OkHttpClient` 实调 `AppUpdater(currentVersion="1.5.11").checkForUpdates`（含 `?`/`#` 链接、过渡期 `v1.8.0`、`isNewerVersion("2.0.0", "android-v1.8.1")`），并注入 `-PKIRASTREAM_VERSION_NAME=1.8.1 -PKIRASTREAM_VERSION_CODE=165 --rerun-tasks`|`apkDownloadUrl` 透传 `.apk` 直链并产出 3 路镜像；`releasePageUrl` 准确截断 `?`/`#` 解析 Tag；`isNewerVersion` 返 `false`；普通与注入 `1.8.1` 构建下 `:app:testDebugUnitTest` 均 100% 通过|`apps/android/app/src/test/java/io/github/red060324/kirastream/data/update/AppUpdaterTest.kt`（Gradle `BUILD SUCCESSFUL`）|PASS|
|V-4.a|macOS Python 3.9 离线隔离临时仓|对 `ota.py` 执行 `ast.parse(..., feature_version=(3, 6))` + 3.7+ API 扫描；实跑 `ota.apply()` 成功/旧 URL 回滚/容器异常回滚、非法版本/降级拒绝、同版幂等与 `resume=true` `plan()`+`verify()`|Python 3.6 语法与禁令零违规；`ota.apply()` 字面量 `.apk` 直链成功、异常原子回滚 `.env` 与镜像；非法与降级抛 `ValueError`；`resume=true` 校验 `refs/tags/android-v*` 且不重复打标|`.agents/scripts/test_lifecycle.py`、`.agents/scripts/test_delivery_recovery.py`（`make test-lifecycle` OK）|PASS|
|V-5.a|macOS Python 3.9 离线隔离临时仓|`delivery_controller.describe()`、`settled()` 成功/已公开后 ECS 失败双分支、`android_preview.create()`、`v1.8.0 -> android-v1.8.1 -> android-v1.8.2` 两轮连续发版、`--deploy` 与 `DELIVERY_STOPPED`/`DELIVERY_REPLACEMENT`|全部摘要含 `android-vX.Y.Z`；`settled()` 双分支与两轮连续发版全绿；替代修复保留两单结果；`git diff` 确认 `ci.yml`/`release-android.yml`/`deploy-backend.yml`/`services/api/`/`deploy/docker-compose.ecs.yml` 零改动|`.agents/scripts/test_delivery*.py`（`make test-delivery` 55/55 OK）与 `git diff --name-only origin/main`|PASS|
|V-6.a|macOS Python 3.9 离线单测|向 `android_notes.impact` 传入 `shared-ios`/`desktop-macos`/`desktop-windows`/`desktop-shared`、`macosMain`/`appleMain`/`wasmJsMain`/`nativeMain`、混合 `:app` 与未知子模块/源集|全部非 Android 子模块与非 Android 源集返回 `"other"` 零异常；与 `:app` 组合返回 `"mixed"`；未知子模块与未知源集仍 fail-closed 抛 `ValueError`|`.agents/scripts/test_delivery_android.py`（`make test-delivery` OK）|PASS|
|V-7.a|macOS Python 3.9 离线隔离临时仓|覆盖 `apps/android/{settings.gradle.kts,build.gradle.kts,gradle/libs.versions.toml}`、`:app`/`commonMain`、纯服务、非 Android 子模块、混合去重、英文标题、缺说明、篡改聚合、不可读差异与旧版续发|APK 根配置与客户端源集严格判 `"client"`；排除纯服务与非 Android 子模块；去重与签名摘要一致；异常输入全部阻断且不回填提交标题；旧版续发不改已发布元数据|`.agents/scripts/test_delivery_android.py`（`make test-delivery` OK）|PASS|
|V-8.a|macOS Python 3.9 + Ruby YAML（云端 `macos-15` 待推送 PR）|4 条新工作流 YAML 契约/工具链/超时/`windows-latest` bash+python 校验、`apps/ios/project.yml#L31-L32` 参数化校验、`verify_ipa_plist` 二进制 `FMT_BINARY` + XML Plist 校验；另须 PR 云端 `macos-15` 实跑 `ios-gate`|本地全部 YAML/契约/`project.yml`/`verify_ipa_plist` 校验已通过（`test_platform_release.py` 9/9 OK，Ruby YAML 解析 5/5 OK）；PR 云端 `macos-15` `ios-gate` 尚未推送执行|`.agents/scripts/test_platform_release.py`（本地通过）；云端 `ios-gate` 待推送 PR 补录 Run URL|BLOCKED|
|V-9.a|macOS Python 3.9 离线单测|在主干真实目录树与合成临时目录对照调用 `platform_release.check_target_readiness` 覆盖 `ios`/`macos`/`windows`/`web`|`ios` 主干通过、缺 `shared-ios` 失败；`macos`/`windows` 主干 fail-fast 指引等待 KMP/CMP 模块合入、合成存在时通过；`web` 缺 `package.json` 或缺 `scripts.build` 均 fail-fast、齐备时通过|`.agents/scripts/test_platform_release.py`（`make test-lifecycle` OK）|PASS|
|V-10.a|macOS Python 3.9 离线单测|解析 4 条新 YAML 权限/无 `environment` `preflight`/双重 `refs/heads/main` 守卫/防注入/TOCTOU/摘要交叉核验；测试非 `main`/过期 `main`/API 404/403/500/`null`/空策略/非 `main` 或 tag 策略/受保护非零占位/Tag 精确匹配/basename `.sha256`/`--latest=false`|全部 YAML 安全断言零违规；所有异常分支与受保护占位均 fail-closed 非零退出；仅 `[("main", "branch")]` 放行；`ios-v1.0.0-rc1` 不误杀 `ios-v1.0.0`；`write_sha256` 仅写 basename；`publish_github_release` 参数 100% 匹配|`.agents/scripts/test_platform_release.py`（`make test-lifecycle` OK）|PASS|
|V-11.a|macOS 全仓本地构建与门禁|运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle`、`make delivery-check`（含离线模拟仅 3 核心环境）、`check_kmp_boundaries.sh`、Android KMP/JVM 单测及 Debug/Release APK 构建|`make pre-merge` 全绿（Compliance 0 违规、Go `vet`/`test -race`、TS `typecheck`/`vitest`）、`test-agent-check` 47/47、`test-lifecycle` 92/92、`delivery-check` 退出 0、KMP 边界通过、`:app:assembleDebug`（29M）与 `:app:assembleRelease`（7.1M，`app-release.apk` 路径不变）均成功|本次本地终端实测输出（`make pre-merge`、`make test-lifecycle`、`make delivery-check`、Gradle `BUILD SUCCESSFUL`）|PASS|
|V-12.a|macOS Python 3.9 自动化文档校验|解析 `docs/guidance/multi-platform-release.md` 引用路径并校验 `docs/guidance/production-deploy.md`、`docs/guidance/push-delivery.md` 交叉索引及旧版兼容/PR #69 说明|所有引用的 `.github/workflows/*.yml` 与 `.agents/scripts/*.py` 文件真实存在，双向交叉索引有效，完整覆盖 6 条交付线、旧版 `v1.5.1`–`v1.8.0`/`v1.4.0`–`v1.5.0` 边界与 PR #69 版本参数说明|`.agents/scripts/test_platform_release.py`（`test_docs_cross_links_and_references` OK）|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|`make spec-check` 与 `make spec-review-check` 核对 `Digest: 0b7117cf25a34f001d7ddf95f4e372ee013b64f27f52d9231821fb7c91b5870d`、`Approval-Digest` 与 5 位独立审阅全通过|PASS|
|合入任务|`tasks.md` 中 `T-1`–`T-6` 已勾完；`T-7` 待推送无签名 PR 完成云端 `macos-15` `ios-gate` 后勾选；`T-8` 为合入后 `[FOLLOW_UP]`|BLOCKED|
|需求追踪|`AC-1`–`AC-5`、`S-1`–`S-12`、12 项必测与范围 `I-1`–`I-10` + 已确认 `I-13` 全链路一致，未授权扩展（`I-11` 选 A / `I-12` / 删除 `apps/desktop`）均未纳入|PASS|
|合规与资源|`compliance_scan.sh` 0 违规、`check_kmp_boundaries.sh` 通过、`services/api/`/`deploy/docker-compose.ecs.yml`/`deploy-backend.yml`/`ci.yml` 零改动；4 条新工作流最小权限、独立 `concurrency`、合理 `timeout-minutes` 且 fail-closed 防裸环境|PASS|
|验证执行|11/12 必测本地全绿，仅 `V-8.a` 的 PR 云端 `macos-15` `ios-gate` 待按用户要求推送后实跑补录|BLOCKED|

## 未测内容、残余风险、回退与后续

- **合入前待补（阻塞 `Status: IMPLEMENTED`）**：
  1. `V-8.a` 云端部分：按用户要求执行无签名推送后，在 GitHub PR 上运行 `ci.yml`（含 `macos-15` `ios-gate`、`release-plan`、`pre-merge-gate`、`android-gate`）并回填 Run URL，随后方可勾选 `T-7`、更新 `spec.md` 为 `Status: IMPLEMENTED` 并预览归档。
  2. 本机未安装 `actionlint` CLI（已通过 Ruby `YAML.load_file` 与 `test_platform_release.py` 完整契约断言校验全部 4 条新增工作流），推送 PR 后由 GitHub Actions 解析引擎二次核验。
- **合入后首跑核验（`[FOLLOW_UP] T-8` / `V-8.b` 可选）**：
  - GitHub Actions 要求新增的 `workflow_dispatch` 工作流须合入 `main` 后方可触发；本 PR 合入 `main` 后于 Actions 手动运行 `release-ios.yml`（`mode=unsigned-ipa`, `version=0.1.0`, `build_number=10`, `publish_release=false`），下载产物核验 `Payload/KiraStreamIOS.app/Info.plist` 版本号与 `.sha256` 一致。
- **已知边界与残余风险**：
  1. 本 PR 含 `AppUpdater.kt` 与控制面脚本，按 `android_notes.py` 规则归类为 `mixed`，下次正式发布 Android 版本时需按规范补录一条 `[Android <合并SHA>] <中文说明>`。
  2. 极旧 `v1.4.0`–`v1.5.0`（早于基线 `v1.5.11`）DTO 无 `downloadUrl` 字段；已上线 `v1.5.1`–`v1.8.0` 手机主下载无缝升级至 `android-v*`，仅旧版次级按钮「查看发布页」在升至新版前仍指向旧 `/releases/tag/v*`。
  3. 远端 4 个受保护环境（`ios-production`/`macos-production`/`windows-production`/`web-production`）与对应签名/公证/部署凭据尚未配置，本次受保护模式交付为 fail-closed 非零预检占位；PR #69 合入后须在 `apps/android/desktop-macos/build.gradle.kts#L206` 接入 `-PKIRASTREAM_VERSION_NAME`。
- **回退方案**：本 PR 零改动历史 `v1.5.11`–`v1.8.0` Tag、零改动 `services/api/` 与 `deploy-backend.yml`、零改动 `ci.yml` 必需检查；若发现异常直接 `git revert` 单次合并提交即可 100% 无副作用回退至 `92dd4ff`。
- **独立后续单**：已与用户确认将移除旧 Electron 雏形 `apps/desktop`（保留 `apps/admin` 依赖的 `packages/shared-types`）另开独立清理 PR，不混入本单。
