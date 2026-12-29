# 本地复验清单

2026-12-29 在 macOS arm64 使用 Git 2.50.1、Python 3.9.6、Node 26、JDK 17 与 Gradle 8.10.2。代码提交为 `d1825d47892acd8b9c1602e7b5e46ca970c9ca1e`。临时 Git、YAML 变异和 API 替身只验证本地行为。隔离仓运行另见[Actions 记录](actions.md)。本机未执行生产或签署操作。

## 授权与基线

从 `c56ad2f85a1776fe51822da19a3cbc103d069536` 到 `c7248c97960059c37fc4ece93d4c650faf5310e7`，[调研](../research.md)引用的 14 项源码记录对应文件没有差异。原研究附件只记录旧现场。#89 的发布、部署及 OTA 代码按新主干保留。控制器新增条件核验和主干异步补查，沿用现有工作流路径校验，不增加发布队列或生产依赖。

`make agent-check` 显示本任务为 APPROVED。`make research-check`、`make spec-review-check` 的 research、scope 及完整阶段、`make spec-check` 和 `make spec-diff` 均核对过，涉及单项的命令指定 `CHANGE=20261228-platform-ci-impact`。三条行为、十个场景、十九项必测。原批准摘要、等义迁移和独立读者的覆盖范围见[复核记录](../review.md)。

## 代码与流程检查

- `make test-quick`、`make pre-merge` 通过。Go vet 成功，race 覆盖六个有测试的包。cmd/seeder、cmd/server、internal/domain、internal/pkg/singleflight 无测试文件。类型检查覆盖 shared-types 和 admin，Vitest 的两个后台测试通过。macOS 链接器给出 LC_DYSYMTAB 警告，未导致测试失败。
- `make test-agent-check test-lifecycle test-delivery` 中流程检查 84 项通过。生命周期套件首次在 test_v5a_error_injection_from_clean_main 中因临时仓库本地 fetch 超出 0.2 秒失败。将系统 Command Line Tools 的 usr/bin 放在本次命令 PATH 首位，使用同版本 Git 和 Python，原样重跑 `make test-lifecycle test-delivery`，201 项全部通过。其中包括交付 64 项、生命周期 20 项、平台发布 10 项、CI 45 项、OTA 53 项和本地分支回收 9 项。test-delivery 是 test-lifecycle 的前置依赖，只计一次。
- `actionlint` 1.7.7 校验 13 份工作流，未报告错误。`python3 -B .agents/scripts/ci_changes.py binaries`、`bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`、`git diff --check` 通过。
- `python3 -B -m unittest discover -v -s .agents/scripts -p 'test_ci*.py'` 通过 45 项。新增未知目录用例先在旧判定上出现 12 处断言失败。修订后，未登记应用、服务、包及顶层目录的六个样本在 PR 和 push 均保守要求全量并阻断。
- 在本地用两页记录核对 `Api.pages`。jobs、workflow_runs、check_runs 三种集合均能保留筛选参数并读取 101 条记录。空响应、缺少总数、布尔计数、布尔 ID、总数漂移、后页截断、重复 ID 和实际条数超额均被拒绝。

## 历史样本和当前差异

用 `git diff --name-only --no-renames` 重算以下三个提交区间，逐行比对 [路径样本](../../../../.agents/scripts/ci_fixtures/)。第三列是仅按路径调用 `ci_changes.impact` 得到的 PR 计划，第四列是用完整历史调用 `verified_impact` 后的结果。后者还会校验两端的 Gradle 输入，不能把历史分支按今天的登记表直接免检。

|区间|路径数|仅按 PR 路径|完整旧快照|
|---|---|---|---|
|#80 c4098a8..47e37ec|50|iOS|应用构建脚本与现登记版本不同，扩大至全部六项|
|#85 5fbfa85..1217763|87|Go、TS、Android、Windows、macOS|应用与桌面构建输入不同，扩大至六项，缺 iOS PR 触发条件时阻断|
|#86 5fbfa85..f17a9ae|117|Android、Windows、macOS|头部构建输入已匹配，旧基线未匹配，扩大至六项并阻断|

仅按路径计算主干事件时三组均增加或保留完整 Go、TS，#85 和 #86 还命中主干 iOS。代码提交相对 #89 共 26 条变动，PR 与 push 的 `verified_impact` 都要求六项，未知和阻断列表均为空。当前 `ROLLOUT` 为 shadow，`AUDIT_BASE` 留空。

## 本机原生验证

- 在 `apps/ios/Packages/KiraIOSCore` 运行 `swift test`。初次编译未找到 Testing 模块，按[已有命令行工具验证方法](../../../archive/20261226-ios-client-stage2/evidence/ios-stage2-audit.txt)指定 Testing.framework 和运行库路径后，两组 17 项全部通过。未安装完整 Xcode，`xcrun --find simctl` 不可用，未核验 iOS 模拟器或 XCFramework。
- 从代码提交单独导出 `apps/android`。只在临时副本中给 core-music 的 jvmCommonMain 增加调用点，并在 jvmCommonTest 和 commonTest 分别加入 jvmConsumer20261229 与 commonConsumer20261229。在该副本执行下列命令，31 个任务成功。desktopTest 的 XML 中各有一个带 [desktop] 后缀的标记，testDebugUnitTest 中各有一个无后缀的标记，均无失败或跳过。该实验未包含真实 Windows 和 iOS 运行器。

```sh
gradle --offline --max-workers=1 --no-build-cache --no-daemon \
  :core-music:desktopTest --tests 'ci_probe.*' \
  :core-music:testDebugUnitTest --tests 'ci_probe.*'
```

首轮本地联合构建保留全部断言并使用 `--continue` 收集失败。Homebrew JDK 被 Compose 的 checkRuntime 拒绝。desktop-shared 的离线损坏检查在 120 毫秒后预期 music:del1，实际为空。macOS 的离线 WAV 仍为 LOADING，1080p 软件渲染 P95 为 75.084 毫秒，超过 16.6 毫秒阈值。以上现象发生在多任务并行期间，不能仅凭当时的负载确定根因。未修改客户端代码、重试策略或性能阈值。

## 首轮失败与对照

- Android 的首轮应用单测执行 223 项，其中 DomainStorageAndEvictorTest 的 musicStorageM1Interaction_andBlockedClearPartialFailure 在滚动前查找 storage_offline_entry_anime 时找不到节点。Debug 和 Release 两个本地 APK 分别为 28 MiB 和 7.2 MiB，仅用独立调试配置构建。
- macOS 改用工作流指定的 Temurin 17，在单独导出的代码中设置 `-Pkirastream.desktopOnly=true --no-daemon --no-build-cache --max-workers=1`。Gradle 完成 37 个任务，但整体失败。核心测试分别通过 8、90、49 项，桌面共享 13 项通过。macOS 七项中离线 WAV 仍停在 IDLE，P95 为 47.837 毫秒。核心音乐的 QuickJsCompatibilityAndProbeTest 六项在这台机器上通过，不能代替其他运行器的结果。
- 对该失败报告运行 `python3 -B .agents/scripts/ci_results.py macos` 明确拒绝通过。在本地使用 `--continue` 仅为同时诊断打包，工作流遇到失败仍停止。DMG 单独运行 `python3 -B .agents/scripts/ci_macos.py` 通过，已只读挂载、验证 arm64、18 个 libmpv 库、Swift/JNI 桥、许可证并正常卸载。该本地文件的 SHA-256 为 `f2c2643f12736819ad089a624ca842d56cc50b1ae50d07608c593ac7f5f0cf8c`。没有公证、上传或发布。
- 首轮公共门禁通过后，再次运行 `make test-quick` 时，TestImageProxyHandler_TTLExpirationRefreshesEntry 在第 443 行预期 HIT，实得 MISS。用例设置 60 毫秒 TTL，单独连续运行五次时有一次复现。该提交未改 Go 代码和测试，未放宽时限。

## 串行复验

将首轮 XML 移至独立临时目录留存，先用 `ci_results.py android --fresh` 检查无旧报告，再按[本地验证手册](../../../../docs/guidance/local-verification.md)执行 Android 九项 Gradle 任务，附加 `--offline --no-parallel --max-workers=1 --no-build-cache`。本次不同时执行桌面原生任务。286 个任务中 8 个执行、278 个为最新，七组测试全部重新执行，两个 APK 复用本树首轮输出。`python3 -B .agents/scripts/ci_results.py android` 核对 508 项均通过。

|模块|desktopTest|testDebugUnitTest|
|---|---|---|
|core-common|8|8|
|core-anime|90|90|
|core-music|49|40|
|app|不适用|223|

macOS 对照实验使用 Temurin 17 和同一代码快照，移开旧 XML 并检查无残留后，分三个 Gradle 进程依次执行。每组附加 `--offline --no-parallel --max-workers=1 --no-daemon --no-build-cache -Pkirastream.desktopOnly=true`，不修改断言和测试选择。

1. `:core-common:desktopTest :core-anime:desktopTest :desktop-shared:test :desktop-macos:buildMacosSwiftBridge` 通过，三组测试分别为 8、90、13 项。
2. `:core-music:desktopTest` 通过 49 项。
3. `:desktop-macos:test` 首次中断且未生成 XML，原命令单独重新执行通过 7 项。1080p 软件渲染共 110 帧，P50 为 13.657 毫秒，P95 为 14.042 毫秒，最大值 15.717 毫秒。

`python3 -B .agents/scripts/ci_results.py macos` 在五组 XML 核对 167 项及六个标记通过。该对照只说明本机分组运行的结果，隔离仓串行实验仍有失败。候选工作流保持原调度。

最后复跑公共门禁时，沿用生命周期检查的 PATH 导致 Go 链接阶段找不到 resolv。恢复默认 PATH 后，`make test-quick`、`make pre-merge` 均返回 0。`actionlint` 复查通过。
