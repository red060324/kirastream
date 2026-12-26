# 实施选择

## 现状和证据

本方案直接基于通过独立调研复核的 [research.md](research.md)（`R-1`–`R-5` 已验证，`R-6` 为待验证假设不纳入本次必交范围；其中针对 `R-3` 原始构想已按范围审阅进一步收敛为保持 `PRE_MERGE Gate` 全量运行 `make pre-merge` 不拆分）与实测证据 [ci-runs-timing-20261226.md](evidence/ci-runs-timing-20261226.md)：

1. **核心瓶颈（`R-1`）**：`.github/workflows/ci.yml#L86-L186` 将 `macos-15` `ios-gate` 耦合在统一 `ci.yml` 中，且监听 7 种 PR 事件无并发取消，造成纯 Android PR #75 等待 **31 分 09 秒**并并发拉起 4 份运行，且 `Main a27cdd14` 0 个 Android/iOS 改动仍耗时 **26 分 33 秒**阻塞 `delivery_controller.py:settled()`（`L136-L179`）。
2. **跨平台编译边界（`R-2`）**：Kotlin `2.1.0` 叠加 `:core-music` `quickjs-kt` CInterop 与 `:core-common`/`:core-music` Apple 系统框架导入（`PlatformPrimitives.ios.kt#L3-L22`、`MusicCryptoPort.ios.kt#L20-L45`），无法在 `ubuntu-latest` 交叉编译 iOS klib，真实 iOS 门禁必须驻留于独立 `macos-15` 工作流。
3. **可复用控制面与不可破坏契约（`R-3`、`R-4`、`R-5`）**：
   - 必须完整保留 `main` 分支保护 3 项 GitHub Actions 检查精确名、`delivery.py:check_jobs()` 严格 `conclusion == "success"`（`test_delivery.py#L451`、`test_delivery_policy.py#L46`）、`ci.yml` 无顶层 `concurrency:` 与全部 7 类 PR 事件（含 `unlabeled` 恢复触发，见 `release.py#L75-L79`、`docs/guidance/production-deploy.md#L33`）、`pre-merge-gate` 完整执行 `make pre-merge`、`ci.yml` 末尾 `publish` 作业及 `needs: [release-plan, pre-merge-gate, android-gate]` 与 6 项具名密钥（`test_delivery_inputs.py#L18,L38`、`test_platform_release.py#L204-L205`）、以及 4 条独立 `release-{ios,macos,windows,web}.yml`；
   - 复用 `delivery_controller.py` 现有 `latest_run()`、`run_state()`、`notify()` 去重标记与 `delivery.py:paths()` 差异计算；
   - 隔离旧行为：将 `ios-gate` 移出 `ci.yml` 至 `.github/workflows/ci-ios.yml`，在途 PR #76 的 Windows CI 工作流仅在分类器中预登记路径、不创建冲突文件（且在 `docs/guidance/multi-platform-release.md` 中使用短名 `ci-windows.yml` 避免触发 `test_platform_release.py#L316-L320` 断链检查）。

## 最小替代与推荐

### 1. 架构与交付顺序（严格单向：`契约/分类器 -> 工作流拆分 -> 控制面门禁 -> 基线与文档`）

1. **新增统一路径分类器 `.agents/scripts/ci_changes.py`（纯 Python 3.9+ 标准库，只读，零外部依赖）**：
   - 实现 GitHub Actions 兼容的精确 glob 匹配 `glob_match(path, pattern)`：
     - `*` 匹配 `[^/]*`（绝不跨斜杠），`?` 匹配 `[^/]`，正确转义 `.` 等正则元字符，严禁 `{a,b}` 花括号语法；
     - 前导 `**/` 匹配零或多层目录（`(?:.+/)?`，故 `**/*.md` 同时匹配根 `README.md` 与 `apps/android/README.md`）；
     - 尾部 `/**` 匹配目录内全部子路径（`/.+`），中间 `/**/` 匹配零或多层子目录（`(?:/|/.+/)`）。
   - 暴露单一权威常量表：
     - `IOS_PR_PATHS`（21 条展开 glob）：`apps/ios/**`、`apps/android/shared-ios/**`、`apps/android/core-*/build.gradle.kts`、`apps/android/core-*/src/{iosMain,iosTest,iosArm64Main,iosArm64Test,iosSimulatorArm64Main,iosSimulatorArm64Test,appleMain,appleTest,nativeMain,nativeTest}/**`（每条独立成行）、`apps/android/settings.gradle.kts`、`apps/android/build.gradle.kts`、`apps/android/gradle.properties`、`apps/android/gradle/**`、`apps/android/buildSrc/**`、`.github/workflows/ci-ios.yml`、`.agents/scripts/ci_changes.py`、`.agents/skills/kirastream-kmp-architecture/**`。
     - `IOS_PUSH_PATHS`（24 条展开 glob）：`IOS_PR_PATHS` + `apps/android/core-*/src/commonMain/**` + `apps/android/core-*/src/commonTest/**` + `apps/android/*/build.gradle.kts`（覆盖跨模块 Gradle 配置期变更在主干 macOS 的回归校验；单测保证去重与顺序规范）。
     - `ANDROID_PATHS`：`apps/android/app/**`、`apps/android/*/build.gradle.kts`（含 `shared-ios`、`core-*`、`desktop-shared`、`desktop-macos`、`desktop-windows`，彻底防卫 `settings.gradle.kts` 默认全模块配置期毒化并守住 `:shared-ios` Ubuntu 配置期零报错）、`apps/android/*/*.gradle`、`apps/android/*/gradle.properties`、`apps/android/core-*/*.pro`、`apps/android/core-*/src/{commonMain,commonTest,androidMain,androidUnitTest,androidTest,jvmCommonMain,jvmCommonTest,desktopMain,desktopTest,main,release,debug,test}/**`（每条独立成行）、`apps/android/core-*/schemas/**/*.gradle.kts`（对齐 `android_notes.py` 后缀规则）、`apps/android/settings.gradle.kts`、`apps/android/build.gradle.kts`、`apps/android/*.gradle`、`apps/android/gradle.properties`、`apps/android/gradle/**`、`apps/android/buildSrc/**`、`.github/workflows/ci.yml`、`.agents/scripts/ci_changes.py`、`.agents/skills/kirastream-kmp-architecture/**`。
     - `KNOWN_OTHER_PATHS`：`services/**`、`deploy/**`、`packages/**`、`docs/**`、`specs/**`、`apps/admin/**`、`apps/web/**`、`apps/desktop/**`、`apps/macos/**`、`apps/windows/**`、`apps/android/desktop-shared/**`、`apps/android/desktop-macos/**`、`apps/android/desktop-windows/**`、`apps/android/core-*/src/{macosMain,macosTest,wasmJsMain,wasmJsTest,jsMain,jsTest}/**`、`apps/android/core-*/schemas/**/*.json`、`.github/**`、`.agents/**`、`**/*.md`、`**/*.rst`、`LICENSE`、`Makefile`、`.gitignore`、`.gitattributes`、`.editorconfig`、`package.json`、`package-lock.json`、`tsconfig.json`、`tsconfig.*.json`。（注：`KNOWN_OTHER_PATHS` 仅用于排除 `unknown_paths`，不影响 `ANDROID_PATHS` / `IOS_PR_PATHS` / `IOS_PUSH_PATHS` 独立求值，因此 `apps/ios/README.md` 仍命中 `ios_pr=True`，`apps/android/desktop-macos/build.gradle.kts` 仍命中 `android=True` 与 `ios_push=True`。）
   - 暴露纯函数 `classify(paths: list[str]) -> dict`：返回 `{"android": bool, "ios_pr": bool, "ios_push": bool, "unknown_paths": list[str]}`。空列表视为 fail-closed（`android=True`）；任意路径未匹配上述 4 组任一模式即收入排序去重的 `unknown_paths` 并置 `android=True`。
   - 暴露 CLI 入口 `python3 -B .agents/scripts/ci_changes.py ci`（供 `ci.yml` `changes` 作业调用，仅从 `os.environ` 读参数防命令注入；**所有 fail-closed 分支固定返回退出码 `0`**，避免 `changes` 作业失败导致 `android-gate` 被连带 `skipped`）：
     - `pull_request`：验证 `PR_BASE_SHA` / `PR_HEAD_SHA` 为 40 位 hex，运行 `git merge-base <base> <head>` + `git diff --no-ext-diff --no-renames --name-only -z <root> <head>`；
     - `push`：验证 `PUSH_BEFORE` / `PUSH_SHA` 为非全零 40 位 hex 且 `git merge-base --is-ancestor <before> <sha>` 返回 `0`，运行 `git diff --no-ext-diff --no-renames --name-only -z <before> <sha>`；
     - 任一前置校验失败、Git 异常、空差异或 `unknown_paths` 非空均以退出码 `0` 向 `GITHUB_OUTPUT` 写入 `android=true`（及 `unknown=true/false`），并向 `GITHUB_STEP_SUMMARY` 打印完整 fail-closed 原因；正常未命中 Android 时以退出码 `0` 写入 `android=false`。

2. **重构 `.github/workflows/ci.yml`（零死锁单 PR 自举）**：
   - 保留 `run-name`、`on.push`、`on.pull_request.types: [opened, synchronize, reopened, ready_for_review, labeled, unlabeled, edited]`、**无顶层 `concurrency:`**（遵守 `L12-L13` 乱序防误取消不变量）、顶层最小权限 `permissions: { contents: read, pull-requests: read }`。
   - 新增 `changes` 作业（`runs-on: ubuntu-latest`、`timeout-minutes: 10`、`actions/checkout@v4` 配 `fetch-depth: 0` 与 `persist-credentials: false`），经 `env:` 传入 `EVENT_NAME`/`PR_BASE_SHA`/`PR_HEAD_SHA`/`PUSH_BEFORE`/`PUSH_SHA` 调用 `python3 -B .agents/scripts/ci_changes.py ci`（步骤 `id: detect`），作业导出 `outputs.android: ${{ steps.detect.outputs.android }}` 与 `outputs.unknown: ${{ steps.detect.outputs.unknown }}`。
   - `release-plan`（`Validate release policy and workflow tools`）：保持原样（`make test-agent-check test-lifecycle` 自动执行新增 `test_ci_split.py`）。
   - `pre-merge-gate`（`PRE_MERGE Gate (Compliance + Go + TypeScript)`）：保持原样全量执行 `make pre-merge`（不依赖 `changes`，不拆分）。
   - `android-gate`（`Android Native Gate (JVM Unit Tests + Debug/Release APK)`）：`needs: [changes]`，**严禁设置作业级 `if:`**，步骤依次为：
     1. `actions/checkout@v4`（`persist-credentials: false`）；
     2. 无 `if:` 常驻执行 `bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`（<1s 纯 Bash，零漏检）；
     3. **fail-closed 重步骤条件** `if: needs.changes.outputs.android != 'false'`：执行 `setup-java@v4` (Temurin 17)、`setup-gradle@v4` (`8.10.2`) 与原完整 9 项 Gradle 任务 `gradle :core-common:desktopTest :core-common:testDebugUnitTest :core-anime:desktopTest :core-anime:testDebugUnitTest :core-music:desktopTest :core-music:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon`（若 `outputs.android` 异常为空串仍自动全量运行，杜绝 fail-open 假绿灯）；
     4. 仅 `if: needs.changes.outputs.android == 'false'`：输出跳过说明并 `exit 0`（作业返回 `conclusion: success`）。
   - **删除原 `ios-gate` 作业**。
   - **`publish` 作业保持在文件最末尾**，原封不动保留 `if:`、`needs: [release-plan, pre-merge-gate, android-gate]`、`uses: ./.github/workflows/release-android.yml` 与 6 项具名密钥。

3. **新建 `.github/workflows/ci-ios.yml`（`name: KiraStream iOS CI`）**：
   - 三态 `run-name`（严格无尾部空格，与 `pr_ready()` 联测）：
     ```yaml
     run-name: >-
       ${{ github.event_name == 'pull_request' &&
           format('PR {0} {1} {2}', github.event.pull_request.number, github.event.pull_request.head.sha, github.event.pull_request.base.sha) ||
           (github.event_name == 'push' && format('Main {0}', github.sha) || format('Manual {0} {1}', github.ref_name, github.sha)) }}
     ```
   - `on`: `pull_request`（`branches: [main]`、`types: [opened, synchronize, reopened, ready_for_review]`、`paths:` = 21 条展开 `IOS_PR_PATHS`）、`push`（`branches: [main]`、`paths:` = 24 条展开 `IOS_PUSH_PATHS`）、`workflow_dispatch:`。
   - `permissions: { contents: read }`。
   - 独立隔离非 PR 并发组（彻底杜绝 `push: main` 与 `workflow_dispatch` 互相取消）：
     ```yaml
     concurrency:
       group: ${{ github.event_name == 'pull_request' && format('ci-ios-pr-{0}', github.event.pull_request.number) || format('ci-ios-{0}-{1}', github.event_name, github.run_id) }}
       cancel-in-progress: ${{ github.event_name == 'pull_request' }}
     ```
   - 作业 `ios-gate`（`name: iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)`、`runs-on: macos-15`、`timeout-minutes: 45`、`persist-credentials: false`）：100% 原样承接原 `ci.yml#L86-L186` 全部步骤（JDK 17、Gradle 8.10.2、Konan/SPM 缓存、`check_kmp_boundaries.sh`、三核心 `iosSimulatorArm64Test` + 双架构 `KiraStreamKit.xcframework` 验证、`KiraIOSCore swift test`、`xcodegen` + iOS 17+ Simulator `xcodebuild test`）。

4. **更新 `.github/workflows/delivery.yml` 与 `.agents/scripts/delivery.py` / `delivery_controller.py`**：
   - `delivery.yml`：
     - `workflow_run.workflows` 增列 `KiraStream iOS CI`；
     - **将 `concurrency: { group: trusted-delivery, cancel-in-progress: false }` 从顶层下沉至 `jobs.coordinate.concurrency`**（被 `coordinate.if` 跳过的运行永不进入并发队列，绝不驱逐待跑协调任务）；
     - `coordinate.if` 严格括号分组：
       `github.repository == 'red060324/kirastream' && github.ref == 'refs/heads/main' && (vars.DELIVERY_MODE == 'observe' || vars.DELIVERY_MODE == 'merge') && (github.event_name != 'workflow_run' || (github.event.workflow_run.head_repository.full_name == github.repository && (github.event.workflow_run.event == 'pull_request' || (github.event.workflow_run.event == 'push' && (github.event.workflow_run.name != 'KiraStream iOS CI' || github.event.workflow_run.conclusion != 'success')))))`。
   - `delivery.py`：新增 `IOS_JOB = "iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)"` 与 `check_named_jobs(jobs, sha, expected_names)`（`check_jobs(jobs, sha)` 直接委托 `check_named_jobs(jobs, sha, JOBS)`）。
   - `delivery_controller.py`：
     - 新增路径展示脱敏函数 `_sanitize_path(p)`：`re.sub(r"[^\w./-]", "?", p)[:80]`（零 `@`、`<`、`>` 或换行注入）。
     - `pr_ready(api, pr, changed)`：
       1. 调用 `info = ci_changes.classify(changed)`（`changed` 为 `None` 或空时 fail-closed 报错）；
       2. **无论 `ios_pr` 真假，优先校验 `info["unknown_paths"]`**：非空即立即返回独立错误（不拼「重跑」后缀）：`"存在未登记路径（须先单独合入 --control PR 登记至主干 ci_changes.py 后再同步本分支）：" + "、".join(_sanitize_path(p) for p in info["unknown_paths"][:5])`；
       3. 完成既有 `ci.yml` 全部校验（保留 `ci_jobs` 供单 PR 回退核验）；
       4. 若 `info["ios_pr"]` 为真：
          - **单 PR 安全回退核查（解开回退死锁）**：运行 `git cat-file -e f"{sha}:.github/workflows/ci-ios.yml"`（检查 PR 头树是否仍含 `ci-ios.yml`）：
            - 若头树已不存在 `ci-ios.yml`：仅当当次 `ci.yml` `attempts/{run_attempt}/jobs`（`ci_jobs`）**本身已通过 `d.check_named_jobs(ci_jobs, sha, (d.IOS_JOB,))`** 时放行；否则立即返回独立错误 `"PR 删除了 .github/workflows/ci-ios.yml 且 ci.yml 未通过 iOS Native Gate，拒绝合入"`；
          - 若头树含 `ci-ios.yml`：**不限变更文件数始终**查询 `ios_run = latest_run(api, "ci-ios.yml", sha, "pull_request")`：
            - 若 `not ios_run`：
              - `len(changed) > 300` -> 立即返回独立错误 `"PR 变更超过 300 文件，GitHub paths 窗口可能未触发 ci-ios.yml，请拆分为不超过 300 文件的 PR 后重新推送（手动 workflow_dispatch 或重跑无法替代受管 PR 门禁）"`；
              - `len(changed) <= 300` -> 返回 `"等待 iOS Native CI 检查"`；
            - 若存在 `ios_run`（含 301+ 文件 PR）：强制校验 `head_branch == pr["head"]["ref"]`、`pull_requests` 含匹配 `number`/`head.sha`/`base.sha`、`display_title == f"PR {pr['number']} {sha} {pr['base']['sha']}"`、`created_at >= pr["created_at"]`；不符返回 `"等待当前 PR 和基线的 iOS 检查"`；
            - `run_state(ios_run) == "等待"` -> 返回 `"等待 iOS Native CI 检查"`；
            - 拉取 `actions/runs/{ios_run['id']}/attempts/{ios_run['run_attempt']}/jobs`，校验 `run_state(ios_run) == "通过"` 且 `d.check_named_jobs(ios_jobs, sha, (d.IOS_JOB,))`；失败返回带数值 `run['id']`/`run_attempt`/`job['id']` 的失败详情。
     - `reconcile()`：两处 `pr_ready` 调用（初检 `L259` 与终检 `L277`）均传入同一已核实 `changed`；对 `unknown_paths` / `>300` / 删除 `ci-ios.yml` 三类独立不可重跑错误直接 `stop(result)`，仅对常规 CI 失败消息拼接 `"，请修复后推送或重跑完整检查"`。
     - `settled()`：**100% 保持原样，绝不触碰 `ci-ios.yml`**。
     - `check_async_ios_main()`（在 `Controller.run()` 中于 `settled()` 之后独立执行，仅捕获 `(RuntimeError, ValueError, subprocess.CalledProcessError, OSError)` 打 `::warning::`，绝不吞 `AssertionError`/`TypeError` 且绝不影响 `done` 或主干合入）：
       1. 调用**单页** `self.api.request("actions/workflows/ci-ios.yml/runs?event=push&branch=main&per_page=20")["workflow_runs"]`（严禁调用 `api.pages()` 避免剥离 `per_page` 与超 1000 条翻页崩盘）；
       2. 过滤 `path == ".github/workflows/ci-ios.yml"`、`head_repository.full_name == self.repo`、`event == "push"`、`status == "completed"`；
       3. 通过 `d.git("rev-list", "--first-parent", "-n", "100", self.base).splitlines()` 构建主干拓扑序 `rank = {sha: i}`（`0` 为 `self.base`，越小越新），仅保留 `head_sha in rank` 的运行；
       4. 对同一 `head_sha` 按 `(r["id"], r.get("run_attempt", 1))` 取最新运行；跨不同主干提交按 **最小 `rank[sha]`（拓扑最新主干提交）** 选出唯一最新运行 `latest`（杜绝旧提交重跑 `id` 更大压制新提交绿灯）；
       5. 拉取 `actions/runs/{latest['id']}/attempts/{latest.get('run_attempt', 1)}/jobs`，若 `latest["conclusion"] == "success"` 且 `d.check_named_jobs(jobs, latest["head_sha"], (d.IOS_JOB,))` -> 无需告警；否则反查 `pr = release.merged_pr(latest["head_sha"])`、`target = pr["number"] if pr else None`，调用 `self.notify(target, latest["head_sha"], f"主干异步 iOS CI 失败（运行 {latest['id']}，第 {latest.get('run_attempt', 1)} 次，结论 {latest['conclusion']}，不阻塞主干交付与 Android 发版）")`（由 `notify()` 既有 HTML marker 去重）。
   - 同步更新 `test_delivery.py`：将 `Coordination.setUp()` 路径夹具 `["client"]` 替换为真实路径 `["apps/android/app/src/main/App.kt"]`（保持穿透真实 `ci_changes.classify()`，不全局 mock），并升级 `Coordination.pages()` 按 `attempts/{n}/jobs` 精确路由以支持跨 attempt 对抗验证。

5. **新增离线测试 `.agents/scripts/test_ci_split.py` 并接入 `Makefile` `test-lifecycle`**：
   - **纯 Python 标准库实现**（零 `PyYAML` 依赖）：内置去引号外 `#` 注释、按缩进构建层级树与支持单/双引号标量的严格 YAML 子集解析器，附解析器自身负向变异单测（注释掉 `paths` 项、移错触发键、含花括号、错误 `cancel-in-progress` 均必报错）。
   - 完整覆盖 `ci_changes.py` glob 边界、4 类路径映射、全仓 `git ls-files` 零 `unknown_paths`、`android_notes` `client -> (android=True, unknown_paths=[])` 交叉性质、隔离仓 `git mv`/中文空格/`push` 正常与异常退出码 `0`、`ci.yml` / `ci-ios.yml` / `delivery.yml`（含 `coordinate.if` 10 组真值表求值与 `run-name` 跨契约联测）、`KiraIOSCore` 零禁用导入与 `KiraStreamIOSBridgeTests` 保留断言、以及引导文档路径/模式校验。

6. **同步引导文档与能力基线**：
   - 更新 `docs/guidance/multi-platform-release.md`（补充全仓多端 CI 拆分矩阵与路径边界，更新 `ios-gate` 指向 `.github/workflows/ci-ios.yml`，更新 `L15` macOS 主干就绪状态与 `S-13` 对齐，提及在途 Windows 工作流仅用短名 `ci-windows.yml` 不带 `.github/workflows/` 前缀以保持 `test_platform_release.py` 全绿）、`docs/guidance/local-verification.md`、`apps/ios/README.md` 与 `apps/ios/Tests/KiraStreamIOSTests/KiraStreamIOSBridgeTests.swift` 注释。
   - 若用户审核草稿时改选备选方案 B 或备选机制 P2，仅需调整 `IOS_PR_PATHS`（并入 `commonMain`）或将 `ci-ios.yml` 切换为 5s `changes` 作业，其余控制面与安全骨架完全复用。

### 2. 最小替代对照

- 仅在 `ci.yml` 给 `ios-gate` 加 `if:`：无法解除 `Main` `settled()` 26 分钟卡死，无法给 `ios-gate` 独立配置 PR `cancel-in-progress: true`，故舍弃。
- 改为方案 B（PR 阶段 `commonMain` 跑 `macos-15`）或机制 P2（`ci-ios.yml` 5s `changes` 作业）：保留为正交产品取舍待用户拍板，不在获批前预设。

## 约束与清理

- **跨端契约与所有权**：不修改 SQL schema、Redis Key、`services/api`、`docs/api/openapi.yaml`、`packages/shared-types` 或 Android Room `schemas`（均不适用，零改动）。
- **权限最小化与安全边界**：
  - `.github/workflows/ci-ios.yml` 顶层 `permissions: { contents: read }`，零 `secrets.`，零 `secrets: inherit`，零 `${{ github.event.* }}` 直接插值进 `run:`，全部 checkout 显式 `persist-credentials: false`；
  - `.github/workflows/ci.yml` `publish` 之前零 `secrets.`，零 `secrets: inherit`，6 项具名密钥仅传递给 `release-android.yml`，全部新作业显式设置 `timeout-minutes:`，`android-gate` 重步骤采用 fail-closed `!= 'false'`；
  - `delivery_controller.py` 始终只执行受信任 `main` 上的 `ci_changes.py`，绝不执行 PR 候选树脚本，对展示出的 `unknown_paths` 严格字符白名单脱敏（零 `@`/`<`/`>` 注入）。
- **并发与取消生命周期**：
  - `ci.yml` 保持无顶层 `concurrency:` 以遵守 `L12-L13` 乱序事件不取消较新策略检查的约束；
  - `ci-ios.yml` PR 使用 `ci-ios-pr-<number>` + `cancel-in-progress: true`，非 PR（`push: main` 与 `workflow_dispatch`）使用 `ci-ios-<event>-<run_id>` + `cancel-in-progress: false`，绝不互相取消；
  - `delivery.yml` 将 `concurrency: { group: trusted-delivery, cancel-in-progress: false }` 置于 `jobs.coordinate.concurrency` 防止跳过事件驱逐有效协调任务。
- **合规与无残留**：严禁任何 `test-only` 逻辑或硬编码 mock 进入 `.github/workflows/` 或 `.agents/scripts/` 生产路径。

## 风险与回退

1. **故障可见性与观测**：
   - `ci.yml` `changes` 作业在 Step Summary 打印判定结果、变更文件数与 fail-closed 原因；
   - `delivery_controller.py` 对 `unknown_paths`、>300 文件缺失 `ci-ios.yml`、删除 `ci-ios.yml` 未跑通、`ci-ios.yml` 失败及主干异步 `ci-ios.yml` 失败均向 `@maintainer` 发脱敏去重站内通知；
   - `check_async_ios_main()` 瞬时 API/Git 异常打 `::warning::` 日志但不阻塞 `settled()`。
2. **保护的数据与状态**：
   - `main` 分支保护 4 项必需检查、`android-v*` 发布标签与历史 `v1.5.11`–`v1.8.0` 资产、ECS 线上 OTA、在途 PR #75 分支与零创建 `.github/workflows/ci-windows.yml` 均绝不受损。
3. **停止、恢复与验证步骤**：
   - 紧急停机：将仓库变量 `DELIVERY_MODE` 临时切回 `observe`；
   - **单 PR 安全回退**：发起常规 `git revert` PR（删除 `.github/workflows/ci-ios.yml` 与 `.agents/scripts/ci_changes.py` 并把 `ios-gate` 恢复回 `ci.yml`），控制器检测到 PR 头树已无 `ci-ios.yml` 且当次 `ci.yml` 自身已跑通 `iOS Native Gate` 后即正常放行合入，无需临时关闭 Branch Protection 或管理员绕过；
   - 合并前通过 `make test-agent-check`、`make test-lifecycle`、`make pre-merge`、`check_kmp_boundaries.sh`、本地无 Xcode iOS KMP 编译 + `KiraIOSCore` `swift test`、Android JVM 单测与 Debug/Release APK 构建全绿验证；合入后按 `test-plan.md` 线上对照项实测 PR 与主干 `settled()` 耗时降幅。
