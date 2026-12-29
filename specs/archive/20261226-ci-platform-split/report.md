# 交付记录

Digest: 184df69a8e1ba4c56143a1bf9239be6a3489e45a57ce7d10d0c120c8504301d3

## 同步主干后的复验范围

原方案和批准摘要以 `a27cdd1` 为基线。#75 与 #76 合入后，交付候选以 `3f13389` 为对照。初次复跑发现 V-3.a 错把“不由本任务创建 Windows 工作流”写成了永久禁止该文件存在的断言。原批准方案保留历史场景，下表列出当前能力与文档的事实校正。没有新增 Windows 功能、发布或分支保护要求。

|场景|原始基线|当前能力应记录的事实|
|---|---|---|
|S-1、S-3、S-15|Windows 工作流尚在独立 PR，iOS 样本数在 S-1 有一处旧笔误|Windows CI 独立运行，不接入主流程发布依赖。此任务对该文件零改动。iOS PR 与主干分别有 21 和 24 条规则。|
|S-13|Windows、Web 均缺少目标源码|Windows 源码随 #76 合入，iOS、macOS、Windows 均通过源码就绪预检。缺少 Windows 模块的合成目录和未初始化的 Web 仍被拦截。|
|S-5|仓库采用 300 个文件作为缺少 iOS 运行的处理分界|仍按已批 300/301 分界处理。只有命中 iOS 且查无运行才适用。按 [GitHub 路径过滤说明](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#git-diff-comparisons)，当前平台比较前 3,000 个文件，超过 1,000 次提交的推送或差异计算超时可能强制执行。仅凭文件数无法断言一次缺跑的原因。|

## 本地验收

环境为 Apple Silicon macOS、Python 3.9.6、Go 1.22.12、JDK 17、Gradle 8.10.2 和 Android SDK 35。流程脚本位于 `.agents/scripts/`。本机工作树使用 Node 26。另在独立主干副本上应用 13 个变更文件，以 Node 22.16.0 执行 npm ci 和完整合入门禁。所有控制器场景都在临时 Git 仓或模拟 API 上执行。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Python 路径矩阵|21 条 iOS PR 规则、24 条主干规则、#75 和 #76 的真实差异|#75 的 28 个文件仅命中 Android 和主干 iOS。#76 的 43 个文件因版本目录及 KMP 守卫命中两端。单独的 Windows 源码没有触发移动端构建。|test_ci_split.py 的 test_v1a 及两次合并提交与第一父提交比较|PASS|
|V-1.b|Python 工作流解析|逐条改变标题、事件、过滤、并发、命令、条件和权限|真实 iOS 文件通过，14 组错误变异被拒绝，包含只保留 Swift 耗时日志及禁用 Xcode 步骤。|test_ci_split.py 的 test_v1b_v4b_v10a|PASS|
|V-2.a|临时 Git 仓与 CLI|主干前进、中文和换行文件名、移出 Android、有效与异常推送|按共同祖先定位 PR 差异。原路径和中文文件正确识别，异常及空差异输出 android=true、退出码 0。摘要只显示未知路径数量。|test_ci_split.py 的 test_v2a，git ls-files -z|PASS|
|V-2.b|Python glob 单测|跨斜杠、前缀、零至多层目录、换行、花括号、schema 路径|星号不跨目录，双星支持零层。未知模块的 Foo.kt、未知源集和未登记 schema 进入 unknown_paths。|test_ci_split.py 的 test_v2b|PASS|
|V-2.c|发布路径交叉核对|24 个客户端样本和仓库内 216 个发布规则识别的客户端文件|全部输出 android=true 且无未登记路径，包含嵌套构建配置及已识别的客户端源集。|test_ci_split.py 的 test_v2c，android_notes.impact 与 ci_changes.classify 逐文件比对|PASS|
|V-3.a|双基线与结构检查|校验 ci.yml、12 组错误变异、既有 Windows 工作流的独立性|a27cdd1 上无该文件且原版 9 项测试通过。3f13389 上原断言失败，修正后两个基线均 9/9 通过。12 组变异均拒绝，Windows 文件相对 3f13389 字节不变。|test_ci_split.py 的 test_v3a_v11a，git diff --exit-code 3f13389 -- .github/workflows/ci-windows.yml|PASS|
|V-4.a|模拟 PR 生命周期|Android 与共享源集、iOS 缺运行、排队、失败和成功重试|Android PR 不查询独立 iOS PR 运行。iOS PR 等待正确运行，失败显示作业 8848，重试成功后通过。带尾空格的标题被拒绝。|test_delivery.py 的 test_v4a|PASS|
|V-4.b|Python 集合断言|解析 iOS 工作流 PR 和推送的 paths 列表|两个列表分别与分类器 21 和 24 条规则精确一致、无重复。注释掉路径或移错层级会失败。|test_ci_split.py 的 test_v1b_v4b_v10a|PASS|
|V-5.a|临时 Git 仓与模拟 API|双态未知路径、300/301 文件、错误运行身份、重跑、终检变化、删除及无法读取工作流|未知路径脱敏并阻断。无运行时 300 等待、301 提示拆分。已有运行必须核验身份、当前尝试及实际作业。只有确认删除且统一工作流恢复并通过 iOS 作业才允许回退。坏树即使存在同名成功作业也阻断。|test_delivery.py 的两项 test_v5a 和 test_ios_workflow_lookup_distinguishes_missing_path_from_bad_tree|PASS|
|V-6.a|模拟主干与工作流表达式|拓扑乱序、重试、重复轮询、非主干、HTTP 中断、无效数据和已删除的评论作者|只核对最近的有效主干运行，连续轮询只通知一次。无 PR 时建 Issue。异常响应只记录警告，已就绪的 Android PR 在当轮合入。14 组事件条件全部符合预期。|test_delivery.py 的三项 test_v6a，test_ci_split.py 的 test_v6a|PASS|
|V-7.a|本机及干净副本|make test-quick、make pre-merge、make test-agent-check test-lifecycle|合规零违规，Go vet 通过、6 个有测试的包通过竞态检测，两个工作区类型检查及管理后台 2 项测试通过。9 组流程测试共 155 项全部通过，含交付测试 62 项。干净副本无 apps/desktop。|Makefile、各套件退出码与测试数|PASS|
|V-8.a|双工作区图标同步|python3 -B packages/brand/sync_brand_icons.py|图标输出大小为 374769、629085、62827 字节。品牌文件无差异，干净副本中同步前后均无 apps/desktop。|packages/brand/exports/desktop 下的 PNG、ICNS、ICO|PASS|
|V-9.a|Gradle 8.10.2、Node 22 与 26|管理后台构建、KMP 边界脚本、7 组 JVM 测试与双 APK|Vite 构建和边界检查通过。读取 7 组 JUnit XML 共 422 项，失败、错误和未执行数均为 0。Debug 29483503 字节，R8 Release 7471727 字节。|apps/android 各模块 build/test-results 和 app/build/outputs/apk|PASS|
|V-10.a|本机 Kotlin/Native 与 Swift|检查独立工作流，四模块分别执行 Arm64 和 SimulatorArm64 编译，运行 Swift Testing|全部 8 项 klib 编译通过，Swift 测试 7/7 通过。缓存、三核心模拟器测试、双架构框架检查与 Xcode 命令均有结构断言。|ci-ios.yml、test_ci_split.py、apps/ios/README.md 的 Command Line Tools 命令|PASS|
|V-11.a|工作流依赖与 Gradle 配置|核对 publish、settled、6 项具名输入，运行 :shared-ios:tasks|发布仅依赖 release-plan、pre-merge-gate、android-gate。settled 不读取 iOS 工作流。具名输入测试与共享桥接配置通过。|test_delivery_inputs.py、test_ci_split.py、shared-ios:tasks|PASS|
|V-12.a|发布回归|运行 test_platform_release.py|9/9 通过。四端独立发布、参数化版本、IPA 元数据、校验和与非 Latest 约束均保留。|test_platform_release.py|PASS|
|V-13.a|双基线与合成源码树|对照 a27cdd1、3f13389 和缺少构建文件的目录|旧树仅 iOS、macOS 就绪。新树 Windows 也已就绪，移除对应文件则失败。Web 未就绪，有构建入口的合成目录通过。|两个基线的 test_target_readiness_on_main_and_synthetic_trees|PASS|
|V-14.a|Swift 与桥接层|核查隔离导入、FlowWatcher 用例、Swift 单测和 shared-ios 模拟器编译|纯 Swift 模块无禁用导入，保留主线程分发与取消断言，7 项 Swift 测试和模拟器 klib 编译通过。|test_ci_split.py 的 test_v14a 及 KiraIOSCore 测试结果|PASS|
|V-15.a|文档与命令检查|检查多端发布指南、本地验证指南、iOS README、桥接测试注释和 Makefile|四处均指向独立 iOS 工作流，路径矩阵区分了应用源码与共享源集。文档引用与流程测试入口通过校验。|test_ci_split.py 的 test_v15a，test_platform_release.py 文档检查|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|原批准摘要 184df69a8e1ba4c56143a1bf9239be6a3489e45a57ce7d10d0c120c8504301d3。仅交付 I-1 至 I-6，沿用方案 A 和机制 P1。|PASS|
|合入任务|tasks.md 中 T-1 至 T-5 已完成。工作流、控制器、测试和指南共 13 个文件，9 个未涉及的工作流均与主干逐字节一致。|PASS|
|需求追踪|5 项 AC、15 个场景、19 项必测均有结果。旧基线与当前 Windows 事实分列。未改动 #75 分支、Windows CI、任何发布工作流或后端部署。|PASS|
|合规与资源|合规和 KMP 检查通过。复核并发取消、异常数据、重试身份、回退时的读树失败及合入前重复校验。未引入持久资源或扩大工作流权限。|PASS|
|验证执行|155 项流程测试、全量门禁、管理后台、JVM 422 项、Swift 7 项、KMP 双架构编译和双 APK 构建通过。可选 V-16.a 使用 actionlint 1.7.7 检查三份变更工作流，退出码 0。|PASS|

## 实测边界与回退

- Gradle 首次离线执行缺少 iOS 依赖，联网补全后 295 个任务均实际执行，耗时 6 分 35 秒。本机只有 Command Line Tools，需按 iOS README 传入 Testing 框架搜索路径。普通 swift test 首次未找到 Testing，按文档执行后 7 项通过。本地没有用 klib 编译替代 Xcode 模拟器结果。
- 流程测试中的签署、合入、通知、发布和 OTA 使用隔离仓或模拟 API。Go 的 seeder、server、domain 和 singleflight 没有测试文件，未计入 6 个有测试的包。当前工作树中已有的忽略目录 apps/desktop/node_modules 保持原样。
- 本报告记录归档前的本地证据。macOS 模拟器与 XCFramework 的完整结果随 PR 查看。首次合入后再对照[原始运行记录](evidence/ci-runs-timing-20261226.md)核验主干耗时、路径过滤、工作流事件调度及通知送达。没有在生产测试发布、部署或告警。
- 仅修改 Android 应用源码时，PR 和主干均无需 iOS。共享 commonMain 和 commonTest 变更在主干异步检查，存在合入后才发现桥接异常的窗口。主 CI 保留元数据事件，Android 作业仍可能重复触发。Windows 工作流独立运行，未新增路径限制。
- 需要回退时，维护者可按交付手册将模式调为 observe，提交一次还原 PR，移除独立 iOS 工作流和分类器，在主 CI 恢复 iOS 作业。仅在该作业通过、授权和其他检查齐备时才能合入。
