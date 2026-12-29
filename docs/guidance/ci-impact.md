# 各端 CI 影响与验证

**先看运行摘要里的阶段。** 这版代码默认 `shadow`。下表说明判定器认为哪些重检查是必需的。观测阶段还会执行完整 Go、TypeScript 和两个桌面作业，目的是核对漏判与实际测试结果。启用 `filter` 后才按表省略无关步骤。主干和本地始终执行完整 `make pre-merge`。

| 单独变更的输入 | PR 必跑重检查 | 主干增加的检查或限制 |
|---|---|---|
| 普通文档、Spec 记录 | 无 | Go、TS |
| `services/api/**` | Go vet 和 race | TS |
| `packages/shared-types/**`、`apps/admin/**`、根 npm 清单或锁文件、TS 配置 | TS 工作区类型和测试 | Go。`apps/web` 尚无独立工作区套件，Web 实现变化会报缺并停止 |
| `docs/api/openapi.yaml`、共享品牌生成输入 | Go、TS、Android、iOS、Windows、macOS | 同一组。契约删除、移出也按旧路径判定 |
| Android 应用源或核心 `androidMain` | Android | Go、TS |
| iOS 应用、`shared-ios`、核心 iOS / Apple / Native 源集 | iOS | Go、TS |
| `desktop-windows` 或 `desktop-macos` 普通源、资源和原生桥 | 仅对应桌面 | Go、TS |
| `desktop-shared` 普通源、测试 | Windows、macOS | Go、TS |
| 核心 `commonMain` 或 `commonTest` | Android、Windows、macOS | 另有 iOS 模拟器测试及 Go、TS |
| 核心 `jvmCommonMain`、`jvmCommonTest` | Android、Windows、macOS | Go、TS，不单独触发 iOS |
| 核心 `desktopMain`、`desktopTest` | Windows、macOS，保留原 Android 检查 | Go、TS |
| Gradle 根设置、插件、版本目录、共享脚本 | 所有原生端 | Go、TS |
| 桌面或应用模块 `build.gradle.kts` | Android 和两桌面 | 另有 iOS、Go、TS。配置漂移还需下述独立复核 |
| 核心或桥接 `build.gradle.kts` | 所有原生端 | Go、TS |
| `release-android.yml` | Go、TS、Android | 不授予 Android 实际发布权限 |
| `release-ios.yml`、`release-windows.yml`、`release-macos.yml` | Go、TS 及对应原生端 | 验证本端工作流，不触发签署、公开或部署 |
| `.agents/scripts/platform_release.py` | Go、TS、iOS、Windows、macOS | 四端入口继续由各自渠道控制 |
| 未知路径、未登记构建输入、缺历史、空差异 | 运行全量或明确停止 | 主干补查保留未核实的缺口 |

多个输入取并集。新应用、服务、包或未登记的顶层目录即使只提交 README，也不能凭扩展名免检。路径优先于扩展名，`apps/ios/README.md` 仍跑 iOS，`apps/android/app/README.md` 仍跑 Android。Android 更新说明判定为客户端的路径一律覆盖。PR 的三个必需作业仍对 `opened`、`synchronize`、`reopened`、`ready_for_review`、`labeled`、`unlabeled`、`edited` 运行，独立交付授权仍由主干控制器发出。合规、版本、工具回归、KMP 边界与全仓原生二进制扫描常驻。`.dll`、`.exe`、`.msi`、`.lib` 在任意跟踪目录都禁止，忽略大小写。

## 如何复查原因

用完整 Git 历史，从可信主干运行[判定器](../../.agents/scripts/ci_changes.py)。将 `base`、`head` 赋为待查的两个完整提交 SHA。

```bash
EVENT_NAME=pull_request PR_BASE_SHA="$base" PR_HEAD_SHA="$head" python3 -B .agents/scripts/ci_changes.py ci
EVENT_NAME=push PUSH_BEFORE="$base" PUSH_SHA="$head" python3 -B .agents/scripts/ci_changes.py ci
```

PR 从唯一共同祖先到分支头比较。主干核对 `before` 的祖先身份，再按第一父链合并同次推送中间提交的影响。两种比较都保留删除和新增的路径，禁用改名折叠，按 NUL 分隔。摘要只列受信目标、路径类别、提交、版本、阶段及消费关系。比如 `core-music/src/jvmCommonTest` 在 Android 对应 `core-music -> app`，在 Windows 对应 `core-music -> desktop-shared -> desktop-windows`，macOS 同理。

[依赖表](../../.agents/scripts/ci_graph.py)同时锁定完整构建声明的 Git 对象。变更模块、`settings`、源集绑定、生成输入或任务配置时，先用 `git hash-object apps/android/<文件>` 核对改动，复查实际 Gradle 声明、`desktopOnly` 配置以及受影响消费者。用独立 `--control` PR 更新依赖表、声明指纹、双份 iOS 路径和测试。工作流和判定脚本不能与业务代码一起自行登记免检。未核实的新边、动态脚本、缺失模块或未知源集会扩大检查。无法触发所需 iOS 时直接停止。不要仅更新对象编号来消除失败。

主干推送与手工补验的路径接受精确工作流名，或同名路径带 `@main`、`@refs/heads/main`、`@本次完整提交`。PR 仍要求精确无后缀路径。先查最新运行与最新尝试，再核验路径、仓库、事件、作业和步骤。新记录异常不能退回旧绿灯。涉及交付、预览、归档或判定工具的控制变更与业务代码分开核验，尤其是主干开始按 `verify` 或 `filter` 处理后。

## 在原生机器复验

使用 JDK 17、Gradle 8.10.2。先按[本地验证手册](local-verification.md)执行常规门禁和涉及的 Android 任务。工作流在构建前核对结果目录没有遗留报告，构建后要求各个 Gradle 任务中有唯一实际执行的标记用例。`NO-SOURCE`、仅跳过或缺报告均不能作为测试通过。

- [Windows 工作流](../../.github/workflows/ci-windows.yml)在 Windows x64 上执行三个 core、桌面共享和 Windows 单测，构建 WebView2 助手，检查静态链接、真实页面和进程树清理，验证 ZIP、MSI、冒烟、同用户升级与数据保留。MSI 演练使用空白的临时运行器，避免影响已有安装。
- [macOS 工作流](../../.github/workflows/ci-macos.yml)使用 [macOS arm64 运行器](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)。在仓库根目录执行以下命令，只读挂载检查唯一非空 DMG 内的 arm64 启动器、两份桥接库、18 个 libmpv 库和许可文件。结束后卸载。没有正式签名、公证或上传步骤。
- [iOS 工作流](../../.github/workflows/ci-ios.yml)执行三个核心模块的 `iosSimulatorArm64Test`、XCFramework 双切片、SwiftPM 和 Xcode 模拟器测试。专用模拟器用后删除。手工重放时可在仓库根目录执行 `python3 -B .agents/scripts/ci_results.py ios` 核对核心报告。

```bash
cd apps/android
gradle -Pkirastream.desktopOnly=true \
  :core-common:desktopTest :core-anime:desktopTest :core-music:desktopTest \
  :desktop-shared:test :desktop-macos:buildMacosSwiftBridge :desktop-macos:test \
  :desktop-macos:packageDmg --no-daemon --no-build-cache
cd ../..
python3 -B .agents/scripts/ci_results.py macos
python3 -B .agents/scripts/ci_macos.py
```

## 受管 PR 和主干补验

受管 PR 的差异和候选归档由可信主干代码读取 Git 对象。`verify` 和 `filter` 阶段，控制器核对同仓、事件、工作流路径、PR、分支、基线、提交、标题和时间，取[最新尝试的作业及步骤](https://docs.github.com/en/rest/actions/workflow-jobs#list-jobs-for-a-workflow-run-attempt)。要求对应运行器、唯一成功作业及必要步骤。仅删去独立 iOS 工作流时可用当次主 CI 中完整通过的内联 iOS 作业。旧尝试、手工重放和同名跳过均无效。缺少运行的受管 PR 超过 300 个文件时需拆分。较小 PR 等待自动调度。已有结果始终核验。这个处置门槛与 GitHub [路径过滤前 3,000 个文件的限制](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#git-diff-comparisons)分开计算。

主干按 `ci.yml` 检测作业的 `Record push before..sha` 确认真实推送边界。受信 App 使用独立 `neutral` 检查 `KiraStream native audit (advisory)` 在各提交记录应跑端、原缺口、首次时间与最近已连续核实的提交。该记录不授予交付许可。无法确定边界、历史或分页不完整时，查看控制器的 `native audit limited` 警告并保留原缺口。首次缺失至少经过一个 30 分钟对账周期后再次核对，仍缺运行才按提交和平台通知。失败、恢复与补验各自去重，优先在合并 PR 提示，无关联 PR 时使用已有 Issue 渠道。Android 发布和 ECS 部署不依赖这个结果。

确认为主干漏跑时，维护者可在对应独立工作流选择 `main`，把缺失运行的完整 SHA 填入 `repair_sha`。只允许该主干第一父链上的原始提交。补验记录绑定原缺口、提交、复核人和成功运行，保留原缺跑记录。留空仅复现所选版本。任何手工运行都不能替代自动 PR 检查。

## 切换与回退

1. **观测**。先以独立控制变更登记新工作流、受信读取器及判定逻辑。旧主干首次缺少读取器时明确提示尚未切换。获准的隔离仓需实跑成功、失败、跳过、取消、重试及清理，记录各端作业分配、排队和执行时间。未取得这些结果时保留 `shadow`。
2. **核验证据**。隔离结果齐备后，再独立审阅主干设定的 `ROLLOUT = "verify"` 和 `AUDIT_BASE`。后者是开始核对前最后一个已核准、位于主干第一父链的完整 SHA。公共与桌面仍运行全量。核对受信控制器能识别缺失、取消、旧头、删除工作流、伪造免跑以及跨端移动。
3. **允许免跑**。取得受信核验记录后，单独切换 `ROLLOUT = "filter"`。保护规则与发布许可保持原状。若主干先合入其他交付变更，须重新复核实际差异后再签署。
4. **回退**。发现误判先从 `filter` 回到 `verify` 恢复全量，再回到 `shadow` 恢复原门禁。最后才能撤下桌面调度，并确保 Windows 原生二进制全仓检查始终有一处常驻执行。保留各提交的核对记录。
