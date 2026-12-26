# 多端 CI 任务拆分解耦与路径按需触发架构调研

Kind: architecture
Risk: high
Branch: chore/ci-platform-split
Base: a27cdd141e7dedab740d2ecb7d7e5d5db604d93a

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|舍情况为啥还有ios，我们做的不是安卓的吗|2026-12-26 会话用户原话（针对 PR #75 等待 iOS Native Gate）|
|U-2|目标|我感觉各个端的ci任务啥的这里应该分析一下怎么拆|2026-12-26 会话用户原话|
|U-3|确认|可以，就按照你这个来|2026-12-26 会话用户确认先同步推送 PR #75 并启动多端 CI 拆分分析与 Full Spec 调研设计（仅交草稿审核）|
|U-4|限制|不得破坏主干保护 4 项必需检查（3 项 GitHub Actions + `KiraStream delivery authorization`）或引发本 PR 自身无法自动合入的死锁|仓库宪法 AGENTS.md §2/§4 及 `specs/capabilities/workflow/spec.md` `workflow.merge-policy`|
|U-5|限制|保持 `ci.yml` `publish.needs`、6 项 Android/ECS 具名密钥传递、`release-android.yml`、`deploy-backend.yml` 及 4 条独立 `release-{ios,macos,windows,web}.yml` 零回归|仓库宪法 AGENTS.md §4 及 `specs/capabilities/workflow/spec.md` `workflow.release-continuity`、`workflow.multi-platform-release-pipelines`|
|U-6|限制|不修改在途 PR #75 分支，不与在途 PR #76（`feat/windows-client-shell`）新增的 `.github/workflows/ci-windows.yml` 产生文件冲突|2026-12-26 仓库在途 PR 核查（`evidence/ci-runs-timing-20261226.md` §4）|
|F-1|现状|`.github/workflows/ci.yml` 将控制面校验、`PRE_MERGE`（Go+TS）、`Android Native Gate`、`iOS Native Gate`（`macos-15`）与 `publish` 全部耦合在单一工作流内，对所有 PR（7 种事件类型，无并发取消）和所有 `push: main` 无条件全量执行|`.github/workflows/ci.yml#L1-L202`|
|F-2|现状|主干已具备 `apps/android/desktop-shared` 与 `apps/android/desktop-macos`（KMP/CMP 桌面端），当前尚无对应桌面端 CI 工作流；`apps/web` 当前仅有占位 `README.md`|`apps/android/settings.gradle.kts#L24-L31`、`apps/android/desktop-macos/build.gradle.kts#L200-L245`、`apps/web/README.md`|
|F-3|现状|在途 PR #76（`feat/windows-client-shell`）已新增独立 `.github/workflows/ci-windows.yml`（`windows-latest`），尚未合入主干|`evidence/ci-runs-timing-20261226.md` §4|

## 用户现场与影响

2026-12-26 在推进纯 Android + `:core-music` 变更的 PR #75（`feat/music-player-ux-and-source-switch`，28 个变更文件，0 个 `apps/ios/` 文件）时，用户在 PR 检查页看到耗时极长的 `iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)` 正在运行并提出质疑（`U-1`、`U-2`）。实测采样显示：

1. **跨端无关阻塞与资源浪费**：PR #75 单次提交 `2c6c741a` 的 `ci.yml` 墙钟耗时 **1869s（31 分 09 秒）**，其中 `Android Native Gate` 仅 506s（8m26s），但无条件伴随运行的 `macos-15` `iOS Native Gate` 排队 752s + 执行 1115s = **1867s（31m07s）**。同样，纯删除旧 `apps/desktop` 的 `Main a27cdd14`（0 个 Android/iOS 文件）也被 `Android Native Gate`（431s）和 `iOS Native Gate`（590s 排队 + 1002s 执行 = 1592s）拖至 **26 分 33 秒**。
2. **主干 `settled()` 全局串行卡死**：`delivery_controller.py:settled()` 仅检查整单 `ci.yml` 的 `run["status"] == "completed"`，导致 `publish / preflight` 在 7 分半完成后仍须苦等 `ios-gate` 结束（额外阻塞约 19 分钟），期间所有其他已就绪 PR 均被「前一单未完成」拦在门外。
3. **重复触发风暴打满 `macos-15` 并发池**：`ci.yml` 监听 `opened, synchronize, reopened, ready_for_review, labeled, unlabeled, edited` 且无并发取消。当 `delivery_controller.py` 新建 PR（`opened` + `POST` 标签）或新提交更新 PR 正文与标签（`synchronize` + `PATCH` body + `DELETE` 旧标 + `POST` 新标）时，同一次提交会并行拉起 **2 至 4 份完整 `ci.yml`**（PR #75 `2c6c741a` 触发 4 份 >70 分钟 macOS 时长；PR #76 连续 5 次推送在 45 分钟内拉起 10 份完整 `ci.yml`），耗尽公共仓 `macos-15` runner 配额造成全仓 10–13 分钟排队。
4. **多端 CI 扩展缺乏统一边界与桌面端实跑未知性**：主干已有 `:desktop-shared` 与 `:desktop-macos`、在途 PR #76 正在引入 `:desktop-windows` 与 `ci-windows.yml`、`apps/web` 尚为占位目录；但全仓尚未建立统一的多端 CI 职责边界、路径分类器与跨端演进规范。

**受影响对象**：所有端开发者（Android / iOS / macOS / Windows / Go 后端 / Admin & Web 前端 / Docs）与自动交付控制面（`delivery.yml`、`delivery_controller.py`、`release-android.yml`）。  
**无法在本地取得的信息**：无 GitHub Actions 真机环境在不推送分支/不合入主干前直接实测 `ubuntu-latest` 下 `xvfb-run` + Skiko 软件渲染运行 `:desktop-shared:test` 的表现，也未在虚拟化 3 核 GitHub `macos-15` VM 上实测过 `:desktop-macos:test`（含 `AVAssetWriter` H.264 合成、外网下载 `libmpv` 及 `p95Ms < 16.6` / `rssDeltaMb < 32.0` 硬断言）；`main` 分支 `push` 触发的 `settled()` 端到端时延需结合离线控制器单测验证。

## 当前实现和替代解释

### 入口到出口与关键契约核查（含证伪与反例）

1. **主干保护、`delivery.py:check_jobs()` 与 `ci.yml` 静态契约（推翻点 #1）**：
   - 实时 `main` Branch Protection（`strict: true`、`enforce_admins: true`）锁定 4 项必需检查：`Validate release policy and workflow tools`、`PRE_MERGE Gate (Compliance + Go + TypeScript)`、`Android Native Gate (JVM Unit Tests + Debug/Release APK)`（均锁定 GitHub Actions `app_id=15368`）及 `KiraStream delivery authorization`（`app_id=6320623`）。
   - GitHub Branch Protection 虽将作业级 `if: false`（`conclusion: skipped`）视作通过，但本仓 `delivery.py#L35-L39` 与 `test_delivery_policy.py#L46`、`test_delivery.py#L469` **明确拒绝 `conclusion == "skipped"`**，且 `android_preview.py#L104-L107` 对 `ci.yml` `push` 运行同样调用 `d.check_jobs()`。因此 `ci.yml` 内的 `pre-merge-gate` 与 `android-gate` **严禁**使用工作流级 `paths:` 或作业级 `if:` 跳过，只能采用**作业常驻运行 + 作业内步骤级 `if:` 跳过重任务**（空跑约 3–5 秒返回 `conclusion: success`）。
   - 必须守住两处隐式代码契约：`test_delivery_inputs.py#L18` 通过 `ci.split("\n  publish:\n")` 与 `publish.split("\n    secrets:\n")` 校验 6 项具名密钥，要求 `publish:` 维持为 `ci.yml` **最后一个 job** 且 `publish` 之前零 `secrets.`；`test_platform_release.py#L204-L205` 与 `test_delivery_inputs.py#L36` 同时断言 `ci.yml` 包含 `needs: [release-plan, pre-merge-gate, android-gate]`。
   - **合规与架构边界不得因跳过而漏扫**：`compliance_scan.sh#L35-L40` 扫描 `services packages apps` 全路径（含 `apps/android` 与 `apps/ios` 中的 `DO_NOT_SUBMIT`/`TEMP_TEST_FIXTURE`）；`check_kmp_boundaries.sh#L72-L90` 守护 `:core-*` 与 `:desktop-shared`。两者均为纯 Bash 扫描（耗时 <1 秒、零 Go/Node/JDK 依赖），因此在 `pre-merge-gate` 中 **`make compliance-scan` 与 `check_kmp_boundaries.sh` 必须常驻必跑**，仅按需跳过 Go（`setup-go` + `vet-go`/`test-go`）与 Node/TS（`setup-node` + `npm ci` + `typecheck`/`test-ts`）重步骤。
   - **Git diff 计算必须全量检出与三点隔离**：`ci.yml#L44,L73` 当前 `actions/checkout@v4` 为默认浅克隆（`fetch-depth: 1`），无法直接 `git diff`。新增 `changes` 作业须使用 `fetch-depth: 0` + `persist-credentials: false`：
     - `pull_request` 事件使用 `git merge-base <base_sha> <head_sha>` 到 `<head_sha>` 的差异（对齐 `delivery_controller.py#L198`），避免 GitHub 合成合并提交混入无关主干改动；
     - `push` 到 `main` 事件仅在 `github.event.before` 为合法非零 40 位 hex 且是 `GITHUB_SHA` 祖先时执行 `git diff <before> <sha>`，遇到全零 SHA、强推、浅克隆或空差异一律 **fail-closed 全部置 `true`**。
2. **Linux 交叉编译 iOS klib 假说证伪（推翻点 #2）**：
   - 初始直觉曾考虑在 `ubuntu-latest` 对 `commonMain` 改动跑 `:core-*:compileKotlinIos*`。
   - 核实推翻：仓库采用 Kotlin `2.1.0`（`libs.versions.toml#L3`），`gradle.properties` 未开启实验性 `kotlin.native.enableKlibsCrossCompilation`；Kotlin `2.1.0` 官方文档明确规定含 `cinterop` 依赖、Apple 平台 SDK 或最终产物的 Apple 目标即使启用交叉编译仍**强制要求 macOS 宿主机**。本仓 `:core-music` 依赖含 iOS 静态 CInterop 的 `quickjs-kt`（`core-music/build.gradle.kts#L41`），`:core-common`/`core-music` 的 `iosMain` 导入 `kotlinx.cinterop.*`、`platform.Foundation.*`、`platform.posix.*`、`platform.CoreCrypto.*`、`platform.CoreFoundation.*`、`platform.Security.*`，且 Linux Konan 分发包不含 Apple 平台库也无法装配 `XCFramework` 或跑 Simulator 测试。故真实 iOS 编译/测试只能运行在独立 `ci-ios.yml`（`macos-15`）。
3. **标签替换 `PUT /issues/{n}/labels` 与移除 `ci.yml` `unlabeled` 假说双双证伪（推翻点 #3）**：
   - 核实 `PUT /issues/{n}/labels`：GitHub REST API 文档确认该接口全量替换 PR 全部标签（会抹除人工标签），且同样派发 `unlabeled`/`labeled` 事件，故不可采用。
   - 核实移除 `ci.yml` `unlabeled` 触发器：复核 `delivery_controller.py#L69-L73, L208, L248-L250`、`release.py#L75-L79, L221-L234` 与 `docs/guidance/production-deploy.md#L33` 发现，`ci.yml` 监听 `edited`/`labeled`/`unlabeled` 不仅服务于签名 PR 的 `notes`/`policy` 核验，也服务于 `pr_ready` 的 `display_title` 标签快照校验与手工 PR「删去 `release:patch` 回落 `skip`」及「误贴双标签后删标恢复」。若移除 `unlabeled`：
     - 反例 A（受管 PR）：误贴第二枚 `release:*` 标签使 `release-plan` 失败成为 `latest_run` 后，维护者删掉多余标签仅触发 `unlabeled`，PR 将永久卡死。
     - 反例 B（手工 PR）：删去 `release:patch` 意图回落 `skip` 仅触发 `unlabeled`，必需检查不会重跑。
   - 且实测 `E-19` §3.2 表明常规重复触发主因是 `synchronize` + `edited`（12/12 次）而非 `unlabeled`。因此在 Phase 1 **保留 `ci.yml` 的 `unlabeled` 触发器**（`ios-gate` 拆出后不再消耗任何 macOS 资源，无相关改动时轻跑仅 ~35–40s），彻底消除恢复死锁风险；而拆出的 `ci-ios.yml` 仅监听 `[opened, synchronize, reopened, ready_for_review]` 并开启 PR 级 `cancel-in-progress: true`，实现 **0 次 macOS 重复运行**。
4. **自举合入死锁边界与 `ci-ios.yml` 路径过滤/fail-closed 矛盾消解（推翻点 #4）**：
   - **自举边界**：现行 `main` 的 `delivery_controller.py#L65-L95` 硬编码要求 `latest_run(api, "ci.yml", sha, "pull_request")` 的单个运行同时包含全部 3 项 `d.JOBS` 与 `display_title` 标签快照。Phase 1 必须在 `ci.yml` 保留全部 3 项 `d.JOBS` 与 `publish`，保证本 PR 在旧版主干控制器下零改动 Branch Protection 即可平滑自举合入。
   - **正向 `paths:` 与 fail-closed 未知路径的矛盾与闭环**：
     - 关键矛盾：若 `ci-ios.yml` 使用正向 `on.pull_request.paths:`（机制 P-1），而 `ci_changes.py` 对未知路径或 >300 文件 PR 返回 `ios_pr=True`，则 GitHub 不会触发 `ci-ios.yml`，若 `delivery_controller.py` 返回 `"等待..."`（`delivery_controller.py#L261` 对 `"等待"` 前缀静默 `return` 不发通知），PR 会**静默永久挂起**！
     - **闭环解法**：`ci_changes.py` 将结果显式拆分为精确路由布尔值与 `unknown_paths` 列表：
       - 在 `ci.yml` 中，遇到 `unknown_paths` 非空或 diff 异常时一律 fail-closed（`go=true, ts=true, android=true`）；
       - 在 `ci-ios.yml` 中，将所有需触发的控制面路径（`.github/workflows/ci-ios.yml`、`.agents/scripts/ci_changes.py`、`.agents/skills/kirastream-kmp-architecture/**`、`apps/android/{settings.gradle.kts,build.gradle.kts,gradle.properties}`、`apps/android/gradle/**`、`apps/android/core-*/build.gradle.kts`、`apps/android/core-*/src/{ios*,apple*,native*}/**`、`apps/android/shared-ios/**`、`apps/ios/**`）全部显式列入正向 `on.pull_request.paths:`，并由离线单测强制断言 YAML `paths` 与 `ci_changes.IOS_PR_PATHS` **100% 集合等价**；同时在 `ci_changes.py` 预登记 `apps/android/desktop-windows/**` 与 `.github/workflows/ci-windows.yml`（仿 `android_notes.py#L19`）防止 PR #76 误报未知路径；
       - 在 `delivery_controller.py:pr_ready()` 中，遇到 `unknown_paths` 非空时**绝不返回 `"等待..."`**，而是直接返回非等待失败原因触发 `stop()` 明确通知维护者登记路径；遇到 `ios_pr=True` 且 `len(changed) > 300` 且 `ci.yml` 已通过但查无 `ci-ios.yml` 运行时，同样直接返回非等待失败原因触发 `stop()` 提示超过 GitHub `paths` 300 文件上限需拆分 PR（彻底杜绝静默永久挂起）。
     - **`ci-ios.yml` 在 `pr_ready()` 中的完整防重放身份绑定**：校验 `head_repository.full_name == api.repo`、`path == ".github/workflows/ci-ios.yml"`、`head_branch == pr["head"]["ref"]`、`pull_requests` 含匹配 `number`/`head.sha`/`base.sha`、`display_title == f"PR {pr['number']} {sha} {pr['base']['sha']}"`、`created_at >= pr["created_at"]`，以及 `attempts/{run_attempt}/jobs` 中 `"iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)"` 精确唯一且 `head_sha == sha`、`status == "completed"`、`conclusion == "success"`。
     - **手工 PR 诚实边界**：`delivery_controller.py#L196` 明确跳过非机器人手工 PR（`user.login != self.bot`），且 `iOS Native Gate` 原本也未列入 GitHub Branch Protection，故拆出后手工 PR 仅通过 Checks 展示 `ci-ios.yml` 结果、不由控制器阻断（与拆出前 Branch Protection 边界一致）。
5. **共享 `commonMain` 对 iOS 与桌面的真实耦合面及桌面实跑未知项**：
   - `IosAppFacade.kt#L508-L529` 对 `:core-music` `MiniPlayerVisibilityState`/`MiniPlayerControlsMode` 做穷举 `when`，且 `:core-*` 含跨平台 `expect`/`actual` 与公开构造器；若 PR 阶段 `commonMain` 改动不跑 `ci-ios.yml`，合入 `main` 后存在 iOS 编译断裂窗口——因此 `push: main` 异步 `ci-ios.yml` **必须**配备失败告警机制（例如 `delivery.yml` 仅对 `ci-ios.yml` 的 `pull_request` 完成事件执行常规协调，对 `push: main` 仅在 `conclusion != 'success'` 时发脱敏回归告警且**绝不阻塞 `settled()`**），确保主干异步断裂永不静默。
   - `desktop-shared/build.gradle.kts#L13-L15` 直接 `api(project(":core-*"))`，且 `desktop-macos/src/main` 与 `src/test` 为纯 JVM/JNA，在 Linux 可编译检验 API 兼容（`:desktop-macos:compileTestKotlin` 覆盖面大于仅 `compileKotlin`）；但 `:desktop-shared:test` 使用 `createComposeRule()` 尚未在 `desktop-shared/build.gradle.kts` 向 forked JUnit worker 透传 `skiko.renderApi=SOFTWARE`，且 `:desktop-macos:test` 含 `AVAssetWriter` H.264 合成、外网未缓存下载 `libmpv` 及 `p95Ms < 16.6`（`L711`）/`rssDeltaMb < 32.0`（`L725`）硬性能断言，从未在虚拟化 3 核 GitHub `macos-15` VM 实测。因此**不应在未实测验证前将新增 `ci-macos.yml` 设为合入阻塞门禁**，而应将其列为独立 `PROPOSAL`（用户如需纳入，须先解耦基准阈值并经实跑验证）。
6. **受影响既有能力规范与文档全量盘点（R03）**：
   - `specs/capabilities/resolution/spec.md#L145-L152`（`resolution.ios-kmp-xcframework`、`resolution.ios-native-primitives` 引用 `ios-gate` 位于 `ci.yml`）；
   - `specs/capabilities/workflow/spec.md#L86-L100`（`workflow.ci-release-and-r8-gates` 写明 `ci.yml` `android-gate` 零变更、`workflow.multi-platform-release-pipelines` 引用 `ios-gate`）；
   - `docs/guidance/multi-platform-release.md#L21`、`docs/guidance/local-verification.md#L37-L44`、`apps/ios/README.md#L19-L43`、`apps/ios/Tests/KiraStreamIOSTests/KiraStreamIOSBridgeTests.swift#L10`（均引用 `ios-gate` 或 `ci.yml`）。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|.github/workflows/ci.yml#L1-L202|Base|阅读 `ci.yml` 触发条件、4 项检查作业、浅克隆检出与 `publish` 依赖|监听 7 种 PR 事件且无 `concurrency`；`pre-merge-gate` 与 `android-gate` 默认浅克隆（`L44,L73`）且与 `macos-15` `ios-gate` 一并无条件运行；`publish` 位于文件末尾，`needs: [release-plan, pre-merge-gate, android-gate]` 并传递 6 个具名密钥|
|E-2|源码|.agents/scripts/delivery.py#L15-L39|Base|阅读 `JOBS` 常量与 `check_jobs(jobs, sha)`|严格要求 3 项 `JOBS` 名称精确存在且 `conclusion == "success"`，显式拒绝 `"skipped"`/`"cancelled"`/`"failure"`|
|E-3|源码|.agents/scripts/delivery_controller.py#L48-L97|Base|阅读 `latest_run`、`run_state` 与 `pr_ready(api, pr)`|PR 合入前强制校验 `ci.yml` 最新 `pull_request` 运行包含全部 3 项 `d.JOBS` 且 `display_title` 匹配当前 `release:*` 标签（含 `release:skip`）|
|E-4|源码|.agents/scripts/delivery_controller.py#L136-L179|Base|阅读 `status()` 与 `settled()`|`settled()` 对 `ci.yml` `push` 运行先调用 `run_state(run)` 判 `run["status"] == "completed"`，同一工作流内的 `ios-gate` 未完成即阻塞整条主干交付状态|
|E-5|源码|.agents/scripts/delivery_controller.py#L195-L265|Base|阅读 `reconcile()` 手工 PR 过滤、新建/更新 PR 写入及 `pr_ready` `"等待"` 处理|`L196` 跳过非机器人手工 PR；新建 PR 触发 `opened`+`labeled`（`L208,L248-L250`）；新提交依次 `PATCH` body、`DELETE` 旧标、`POST` 新标（`L235-L246`）；`L260-L263` 对 `"等待"` 前缀静默 `return` 不发通知|
|E-6|源码|.agents/scripts/android_preview.py#L94-L108|Base|阅读手工预览发版 `preflight()`|强校验 `ci.yml` `push` 运行 `conclusion == "success"` 且通过 `d.check_jobs()`|
|E-7|源码|.agents/scripts/release.py#L75-L79|Base|阅读 `policy(labels)` 标签唯一性与空标签回落规则|单 `release:*` 合法、多标签报错、空标签回落 `"skip"`（配合 `release.py#L221-L234` 核验签名/手工 PR 的 `policy` 与 `notes`）|
|E-8|源码|.agents/scripts/test_delivery_inputs.py#L14-L45|Base|阅读 `check_contract` 与 `test_only_main_passes_named_inputs_after_checks`|断言 `ci.yml` `publish` 前无 `secrets.`、无 `secrets: inherit`、`publish:` 为文件末尾段（`split("\n  publish:\n")`）、6 项具名密钥与 `needs: [release-plan, pre-merge-gate, android-gate]`|
|E-9|源码|.agents/scripts/test_delivery_policy.py#L4-L66|Base|阅读 `test_check_jobs`|离线单元测试锁定 `conclusion == "skipped"` 必须返回 `False`|
|E-10|源码|.agents/scripts/android_notes.py#L7-L36|Base|阅读现有路径分类器 `impact(paths)`|已区分 `apps/android/{shared-ios,desktop-macos,desktop-windows,desktop-shared}/` 与非 Android 源集（`ios*`/`desktop*`/`macos*`/`apple*`/`wasmJs*`/`native*`），未知路径 fail-closed 抛 `ValueError`|
|E-11|源码|apps/android/gradle/libs.versions.toml#L1-L29|Base|阅读版本目录|Kotlin 固定为 `2.1.0`，`quickjs-kt` 为 `1.0.0-alpha13`，Compose Multiplatform 为 `1.7.3`|
|E-12|源码|apps/android/core-music/build.gradle.kts#L34-L45|Base|阅读 `:core-music` KMP 目标与公共依赖|声明 `iosArm64()`/`iosSimulatorArm64()` 且 `commonMain` 依赖 `libs.quickjs.kt`（含 iOS 静态 CInterop）|
|E-13|源码|apps/android/core-common/src/iosMain/kotlin/io/github/red060324/kirastream/core/PlatformPrimitives.ios.kt#L3-L22|Base|阅读 `:core-common` `iosMain` 导入|直接依赖 `kotlinx.cinterop.*`、`platform.Foundation.*` 与 `platform.posix.*` Apple 原生头文件绑定|
|E-14|源码|apps/android/core-music/src/iosMain/kotlin/io/github/red060324/kirastream/music/port/MusicCryptoPort.ios.kt#L20-L45|Base|阅读 `:core-music` `iosMain` 导入|直接依赖 `platform.CoreCrypto.*`、`platform.CoreFoundation.*`、`platform.Security.*` Apple 系统框架绑定|
|E-15|源码|apps/android/gradle.properties#L1-L4|Base|阅读 Gradle 根属性|未启用 `kotlin.native.enableKlibsCrossCompilation`，且任何根属性变更均影响全 KMP 构建|
|E-16|源码|apps/android/settings.gradle.kts#L24-L31|Base|阅读 Gradle 模块注册逻辑|支持 `-Pkirastream.desktopOnly=true` 跳过 `:app` 与 `:shared-ios`，包含 `:core-*`、`:desktop-shared`、`:desktop-macos` 及条件挂载 `:desktop-windows`|
|E-17|源码|apps/android/desktop-shared/build.gradle.kts#L12-L38|Base|阅读 `:desktop-shared` 依赖与测试配置|直接 `api(project(":core-*"))`，测试使用 `compose.desktop.uiTestJUnit4` 且未向 forked JUnit worker 配置 `skiko.renderApi=SOFTWARE`|
|E-18|源码|apps/android/desktop-macos/build.gradle.kts#L224-L245|Base|阅读 `prepareMacosNativeResources` 挂载条件|仅当 `os.name` 包含 `mac` 且未设 `kirastream.skipNativePrep` 时挂载原生资源构建；非 macOS 宿主零原生工具链探测|
|E-19|源码|apps/android/desktop-macos/src/test/kotlin/io/github/red060324/kirastream/desktop/macos/MacOsNativeAndPlaybackTest.kt#L698-L726|Base|阅读桌面 macOS 播放基准与资源断言|包含硬性能断言 `p95Ms < 16.6`（`L711`）与 `rssDeltaMb < 32.0`（`L725`），依赖 `AVAssetWriter` Swift 合成及外网下载 `libmpv`|
|E-20|源码|apps/android/shared-ios/src/iosMain/kotlin/io/github/red060324/kirastream/ios/IosAppFacade.kt#L508-L529|Base|阅读 iOS 门面对 `commonMain` 枚举/密封类调用|对 `MiniPlayerVisibilityState` 与 `MiniPlayerControlsMode` 做穷举 `when`，`commonMain` 签名或子类型变化会直接触发 iOS 编译失败|
|E-21|源码|.agents/skills/kirastream-test-guard/scripts/compliance_scan.sh#L35-L40|Base|阅读全仓合规扫描路径|`DO_NOT_SUBMIT` 与 `TEMP_TEST_FIXTURE` 扫描 `services packages apps` 全路径（涵盖 `apps/android` 与 `apps/ios`）|
|E-22|源码|.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L72-L90|Base|阅读 KMP 架构边界脚本|同时守护 `:core-*` 与 `desktop-shared/src/main`、`desktop-shared/build.gradle.kts`，纯 Bash 零工具链依赖|
|E-23|源码|.agents/scripts/test_platform_release.py#L203-L216|Base|阅读多端发布契约静态测试|断言 `ci.yml` 包含 `needs: [release-plan, pre-merge-gate, android-gate]` 与 6 项 Android/ECS 密钥|
|E-24|源码|.github/workflows/delivery.yml#L1-L21|Base|阅读协调器触发工作流与事件过滤|`workflow_run.workflows` 仅含 `[Delivery signal, KiraStream CI, Deploy Backend to ECS]`，放行 `push` 与 `pull_request` 两类完成事件|
|E-25|源码|specs/capabilities/resolution/spec.md#L145-L152|Base|核对既有能力基线对 `ios-gate` 的描述|`resolution.ios-kmp-xcframework` 与 `resolution.ios-native-primitives` 将 `ios-gate` 绑定在 `.github/workflows/ci.yml` 描述中|
|E-26|源码|specs/capabilities/workflow/spec.md#L86-L100|Base|核对既有工作流能力基线|`workflow.ci-release-and-r8-gates` 声明 `ci.yml` `android-gate` 零变更；`workflow.multi-platform-release-pipelines` 引用 `ios-gate`|
|E-27|源码|docs/guidance/production-deploy.md#L30-L36|Base|核对人工标签回落约定|明确声明「缺标签跳过，多个标签或未知策略报错」|
|E-28|源码|docs/guidance/multi-platform-release.md#L20-L24|Base|核对多端发布文档对 `ci.yml` 的描述|明确描述 `publish.needs` 不挂入 `ios-gate`；另 `apps/ios/README.md#L19-L43` 与 `KiraStreamIOSBridgeTests.swift#L10` 均引用 `ios-gate`|
|E-29|附件|evidence/ci-runs-timing-20261226.md|GitHub Actions 实测（2026-12-26）|通过只读 `gh api` 采集 PR #75、PR #76、`Main a27cdd14` 耗时、排队、重复运行与 `main` 分支保护配置|PR #75 墙钟 1869s（`iOS Native Gate` 752s 排队 + 1115s 执行）并触发 4 份并行运行；`Main a27cdd14` 0 个 Android/iOS 改动耗时 1593s；PR #76 5 次推送产生 10 份运行且已自带 `.github/workflows/ci-windows.yml`|
|E-30|外部|https://kotlinlang.org/docs/whatsnew21.html|Kotlin 2.1.0 官方文档（2026-12-26 核实）|核实 `kotlin.native.enableKlibsCrossCompilation` 交叉编译限制|Kotlin 2.1.0 明确限定含 `cinterop` 依赖、CocoaPods 或最终产物的 Apple 目标即使启用交叉编译仍必须使用 macOS 宿主机|
|E-31|外部|https://docs.github.com/en/pull-requests/collaborating-with-pull-requests/collaborating-on-repositories-with-code-quality-features/troubleshooting-required-status-checks|GitHub Docs（2026-12-26 核实）|核实 Required Status Checks 与路径过滤冲突行为|工作流级 `on.pull_request.paths` 跳过会导致必需检查永久停留在 `Pending` 阻塞合并；必需检查所在工作流必须始终触发|
|E-32|外部|https://docs.github.com/en/actions/writing-workflows/choosing-when-your-workflow-runs/events-that-trigger-workflows|GitHub Docs（2026-12-26 核实）|核实 `paths` 过滤的文件数量评估上限|GitHub `paths` 触发器对超大 diff 存在文件窗口上限（历史 300 文件），超出窗口且路径未落入前序文件时可能静默不触发|
|E-33|外部|https://docs.github.com/en/rest/issues/labels|GitHub REST API Docs（2026-12-26 核实）|核实 `PUT /issues/{n}/labels` 语义|该接口会替换全部标签（破坏人工标签），且同样派发 `unlabeled`/`labeled` 事件|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|PR #75 等待 ~31 分钟与 `Main a27cdd14` 等待 ~26.5 分钟的直接根因是 `ios-gate`（`macos-15`）耦合在 `ci.yml` 中无条件运行，且 `ci.yml` 监听 7 种 PR 事件无并发取消导致 2–4 倍重复运行打满 `macos-15` 并发池|E-1 E-4 E-5 E-29|拆出 `ci-ios.yml` 且仅监听代码事件并开启 PR 级并发取消后，非 iOS PR 的 `macos-15` 消耗与主干 `settled()` 的 iOS 阻塞将直接清零|是|
|R-2|已验证|Linux（`ubuntu-latest`）无法交叉编译本仓 iOS klib 或替代 macOS 装配 `XCFramework`/跑 Simulator 测试|E-11 E-12 E-13 E-14 E-15 E-30|本仓 `:core-music` 含 `quickjs-kt` CInterop、`:core-*` `iosMain` 直接绑定 Apple 系统框架且 Linux Konan 缺失 Apple 平台库，真实 iOS 门禁必须独立驻留于 `macos-15` 的 `ci-ios.yml`|是|
|R-3|已验证|为保证零死锁自举合入、零改动 Branch Protection 与合规/边界扫描零漏网：`ci.yml` 必须保留原有 3 项 `d.JOBS` 名称与末尾 `publish` 契约，以 `fetch-depth: 0` 的 `changes` 作业驱动步骤级跳过（常驻运行 `compliance-scan` 与 `check_kmp_boundaries.sh`，仅按需跳过 Go/Node/Gradle 重步骤），且在 Phase 1 保留 `unlabeled` 触发器避免删标恢复死锁|E-1 E-2 E-3 E-6 E-7 E-8 E-9 E-21 E-22 E-23 E-27 E-31|离线单测校验 `d.check_jobs`、6 项具名密钥、`publish` 位置、步骤级跳过与 `unlabeled` 保留；如需进一步消除 Android PR 上 `synchronize`+`edited` 的双份 Ubuntu 运行，列为可选 Phase 2 提议|是|
|R-4|已验证|将 `ios-gate` 拆为独立 `.github/workflows/ci-ios.yml`（仅监听 `[opened, synchronize, reopened, ready_for_review]` + `push: main` + `workflow_dispatch`，PR 级 `cancel-in-progress: true`），并与 `ci_changes.py` 正向路径表保持离线集合等价单测；同时在 `delivery_controller.py` 中对未登记 `unknown_paths` 与 >300 文件缺失 `ci-ios.yml` 运行立即走非等待 `stop()` 报错，彻底消除正向 `paths:` 与 fail-closed 之间的静默死锁矛盾，且预登记 `desktop-windows/` 避免与在途 PR #76 冲突|E-1 E-3 E-5 E-10 E-24 E-29 E-32|需在 `delivery_controller.py` 单测完整覆盖 iOS 路径命中等待/失败阻断/通过放行/防重放绑定、未知路径与 >300 文件非等待报错，以及 `settled()` 不被 `ci-ios.yml` 阻塞|是|
|R-5|已验证|不能用 `PUT /issues/{n}/labels` 替代标签更新；`commonMain` 变更可击穿 `IosAppFacade.kt` 等 iOS 桥接层，若采用 PR 跳过 + 主干异步 `ci-ios.yml` 策略，必须同步解决异步主干失败告警（利用 `delivery.yml` 仅在 `ci-ios.yml` `push: main` 失败时发回归告警而不阻塞 `settled()`）；此外能力规范 `resolution.ios-kmp-xcframework`、`workflow.ci-release-and-r8-gates` 及引导文档须同步更新|E-4 E-20 E-24 E-25 E-26 E-28 E-33|Spec 阶段将 `commonMain` 触发策略（选项 I-A vs I-B）与 `paths:` 机制（机制 P-1 vs P-2）透明提交用户确认，并按 `MODIFIED` 同步能力基线|是|
|R-6|待验证假设|在 `ubuntu-latest` 透传 `skiko.renderApi=SOFTWARE` 跑 `:desktop-shared:test` + `:desktop-macos:compileTestKotlin`，以及在虚拟化 3 核 `macos-15` VM 跑含 `p95Ms < 16.6`/`rssDeltaMb < 32.0` 硬断言与未缓存 `libmpv` 下载的 `:desktop-macos:test`，其稳定性与耗时均尚未在 GitHub Actions 实证|E-16 E-17 E-18 E-19|正因存在实跑未知性且用户原话未要求当前即新增桌面端阻塞 CI，本方案将新增 `ci-macos.yml` 严格限定为后续 `PROPOSAL`（非本次必交范围），故不阻塞本次架构决策；若后续立项，需先做实跑验证并解耦基准阈值|否|

## 选择与限制

### 方案对比

|维度|最小局部修补（仅在 `ci.yml` 内给 `ios-gate` 加 `if:`）— 舍弃|推荐最小闭环方案（单 PR 物理拆出 `ci-ios.yml` + `ci.yml` 路径步骤跳过 + `ci_changes.py` + 条件门禁与主干异步告警 + 多端 CI 规范文档）|扩展方案（含可选 `PROPOSAL`：新增 `ci-macos.yml` 与/或 Phase 2 拆分 `ci-policy.yml`）|
|---|---|---|---|
|纯 Android / Go / Docs PR 耗时|仍会因 `edited`/`labeled` 触发 2–4 份运行；一旦命中 iOS 仍阻塞 `settled()`|纯后端/Docs/iOS-only PR 在 `ci.yml` ~40s；纯 Android PR ~7–8m（0 macOS 等待，PR Checks 不出现 iOS 噪音）；iOS PR 独享 `ci-ios.yml` 且支持新提交自动取消旧 run|若再叠加 Phase 2 `ci-policy.yml`，连 Android PR 上 `synchronize`+`edited` 的双份并行 Ubuntu `android-gate` 也降至 1 份；若再验证接入 `ci-macos.yml`，补齐桌面端 CI|
|主干 `settled()` 阻塞|主干跑 `ios-gate` 时仍卡 26 分钟|**彻底解除**：`ci-ios.yml` 物理独立，`settled()` 仅等 `ci.yml`（非 Android ~1m，Android ~7–8m）+ `deploy-backend.yml`；`ci-ios.yml` `push: main` 失败发独立回归通知不卡主干交付|同推荐方案|
|自举合入与回归风险|低，但无法解决主干阻塞与重复运行|低（单 PR 零人工改 Branch Protection；保留 `unlabeled` 防删标死锁；保留 `compliance-scan` + `check_kmp_boundaries.sh` 常驻；离线单测锁定 YAML/Python 路径集合一致及 `unknown_paths`/>300 文件非等待报错）|Phase 2 需按 2 PR 顺序合入；`ci-macos.yml` 需先解决虚拟化 VM 基准断言与 Skiko 透传实测|
|与在途 PR #76（`ci-windows.yml`）兼容|无规范对齐|**零冲突且对称**：预登记 `apps/android/desktop-windows/**` 与 `.github/workflows/ci-windows.yml`，PR #76 合入后可按同一模式接入|同推荐方案|

### 需在 Spec 阶段透明提交用户拍板的产品与范围取舍

1. **取舍 1 — `apps/android/core-*/src/commonMain/**` 变更时 `ci-ios.yml` 触发策略**：
   - **选项 I-A（推荐）**：PR 阶段仅当命中 iOS 专属或共享构建契约路径（`apps/ios/**`、`apps/android/shared-ios/**`、`core-*/src/{ios*,apple*,native*}/**`、`core-*/build.gradle.kts`、`apps/android/gradle/**`、`apps/android/{settings.gradle.kts,build.gradle.kts,gradle.properties}`、`.agents/skills/kirastream-kmp-architecture/**`、`.agents/scripts/ci_changes.py`、`.github/workflows/ci-ios.yml`）时才运行并门禁 `ci-ios.yml`；仅改 `core-*/src/commonMain/**` + `:app/**`（如 PR #75）的 PR 走 Linux `android-gate`（0 macOS 等待），**合入 `main` 后由 `ci-ios.yml` `push: main` 异步执行全量 iOS 回归并在失败时自动发维护者回归通知**（绝不阻塞 `settled()` 与 Android 发版），且支持 `workflow_dispatch` 按需手跑。**诚实代价**：若 `commonMain` 改了公开构造器/`expect`/穷举 `when`（如 `IosAppFacade.kt#L508-L529`），`main` 在修补前会出现短暂的 iOS 不可构建窗口（由异步主干告警及时暴露）。
   - **选项 I-B（更严、更高延迟）**：PR 触及 `core-*/src/commonMain/**` 时也在 `macos-15` 跑 iOS KMP 编译/单测子集——可杜绝主干短暂 iOS 红灯，但每次 Android 核心音乐/番剧 PR（如 PR #75）仍需占用 `macos-15` 排队并增加约 12–20 分钟等待。
2. **取舍 2 — `ci-ios.yml` 触发方式（机制 P-1 vs 机制 P-2）**：
   - **机制 P-1（推荐）**：`ci-ios.yml` 使用工作流级 `on.pull_request.paths` + `on.push.paths` + 离线单测强制校验与 `ci_changes.py` 100% 集合等价，同时在 `delivery_controller.py` 对 `unknown_paths` 及 >300 文件缺运行场景直接 `stop()` 报错（零静默挂起）。收益：Android/Go/Docs PR 上完全不出现 `KiraStream iOS CI` 条目。
   - **机制 P-2（备选）**：不使用工作流级 `paths:`，所有 PR 均在 `ci-ios.yml` 启动 5s `ubuntu-latest` `changes` 作业再条件跳过 `macos-15`。单点真相且免疫 300 文件上限，但每个 Android PR 的 Checks 列表都会展示一条已跳过的 `KiraStream iOS CI`。
3. **可选扩展 `PROPOSAL`（默认不纳入本次必交范围，除非用户逐项批准）**：
   - **PROPOSAL-1**：新增 `.github/workflows/ci-macos.yml`（先解决 `skiko.renderApi=SOFTWARE` 透传与 `:desktop-macos:test` 基准阈值拆分，并在 GitHub `ubuntu-latest`/`macos-15` 实跑验证后再接入）。
   - **PROPOSAL-2**：二阶段拆分 `ci-policy.yml`（PR 1 使控制器兼容双来源 -> PR 2 将 `release-plan` PR 校验迁出 `ci.yml`，彻底消除 Android PR 上 `synchronize`+`edited` 的双份并行 Ubuntu `android-gate` 运行并开启 `ci.yml` PR 级并发取消）。

### 回归风险与剩余未知

- **回归风险**：
  1. `ci_changes.py` 路径规则遗漏导致受影响端被跳过 -> 通过白名单已知路径 + `unknown_paths` 触发 `ci.yml` fail-closed 全跑及 `delivery_controller.py` 非等待 `stop()` 报错 + 全矩阵离线单元测试防卫。
  2. `ci-ios.yml` YAML `paths:` 与 `ci_changes.py` 漂移 -> 通过离线 YAML 解析集合等价单测防卫。
  3. 破坏 `release-android.yml` 6 项具名密钥、`publish` 位置、`android_preview.py` 或 `test_platform_release.py` -> 保持 `ci.yml` 3 项 `d.JOBS` 名称、末尾 `publish` 块与 6 项具名密钥不变，全量跑通 `make test-agent-check test-lifecycle`。
- **剩余未知（不阻塞本次决策）**：
  1. `PROPOSAL-1` 涉及的 `ubuntu-latest` Xvfb/Skiko 与虚拟化 `macos-15` `:desktop-macos:test` 实际稳定性与耗时（列为 `R-6`，不纳入本次必交门禁）。
  2. 在途 PR #76（`feat/windows-client-shell`）合入后 `ci-windows.yml` 的路径过滤与 `cancel-in-progress` 对齐工作（本变更预登记路径不改其文件，留待 PR #76 合入后跟进）。
