# 按实际依赖运行各端检查的现状与约束

Kind: architecture
Risk: high
Branch: chore/platform-ci-impact
Base: c7248c97960059c37fc4ece93d4c650faf5310e7

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|处理已列出的各端检查问题，包括为 Windows 过滤路径、增加独立 macOS CI、按需执行公共检查，并核对 KMP 与桌面共享层的影响|2026-12-28 用户确认的工作清单，按本项范围摘述|
|U-2|目标|说明各端开发与部署流程如何相互影响，找出耦合点|2026-12-28 用户提出的端间影响问题，按本项范围摘述|
|F-1|现状|主干严格保护保留四个检查，当前主 CI 承担合规、版本预检、Go、TypeScript 和条件 Android 验证，iOS 另有条件门禁|E-1 E-3 E-4 E-9|
|F-2|现状|移动端与两个桌面端共享 Gradle 设置和 KMP，桌面共享层向上提供三个核心模块|E-2 E-5 E-6 E-7 E-8 E-10 E-11 E-12 E-13|

## 现场与可推翻的解释

路径分流已在 dcfb6f2 落地，Windows 流水线另行接入。桌面构建入口可通过 desktopOnly 排除部分模块，但共享根配置仍能改变别的任务。仅把目录名当平台会把 apps/android 下的两个桌面端也算作手机业务，同时漏掉间接影响。

若真实运行都来自受影响平台，iOS 变更不该单凭 PR 事件启动 Windows，桌面构建脚本也应与普通源文件有区别。用固定 base/head 在本地重放，关联 [Actions 作业起止](evidence/baseline.txt)。#80 的 Android 判定为假，Windows 作业仍运行 533 秒。#85 触发 Android 523 秒，#86 的 Windows 运行 560 秒。仅说明这些作业跑过，不能把全部时长算作节省。再用六条合成路径对照共享层、脚本、JVM 与未知源集。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|.github/workflows/ci.yml#L21-L131|Base|逐项看必需作业|pre-merge 无条件运行，Android 边界常驻，重步骤按输出执行|
|E-2|源码|.agents/scripts/ci_changes.py#L13-L105|Base|核对现有分类|区分 Android、iOS PR 与 push，桌面多个目录属于已知其他|
|E-3|源码|.github/workflows/ci-ios.yml#L1-L66|Base|比较事件与路径矩阵|iOS 的主干与 PR 触发集合有差别|
|E-4|源码|.agents/scripts/delivery_controller.py#L98-L155|Base|核对条件校验|按同 PR、头、基线、工作流与本次尝试核验 iOS，超 300 缺运行时拒绝|
|E-5|源码|apps/android/settings.gradle.kts#L23-L31|Base|比较 desktopOnly|app 与 shared-ios 有条件纳入，桌面共享和三个核心仍加入|
|E-6|源码|apps/android/desktop-shared/build.gradle.kts#L11-L18|Base|直接声明|暴露 core-common、core-anime、core-music|
|E-7|源码|apps/android/desktop-windows/build.gradle.kts#L212-L221|Base|Windows 消费者|依赖 desktop-shared|
|E-8|源码|apps/android/desktop-macos/build.gradle.kts#L181-L191|Base|macOS 消费者|同样依赖 desktop-shared|
|E-9|实验|evidence/baseline.txt|macOS / Base|三份真实差异、六条合成路径、九项原测及保护配置|四个必需检查、strict 开启，现有分类无桌面专属输出|
|E-10|源码|apps/android/app/build.gradle.kts#L112-L118|Base|Android 消费者|app 引用 core-anime 与 core-music|
|E-11|源码|apps/android/core-music/build.gradle.kts#L38-L74|Base|检查传递路径和源集|commonMain 依赖 core-common，JVM 共享由 Android 及桌面取用|
|E-12|源码|apps/android/shared-ios/build.gradle.kts#L26-L42|Base|iOS 导出|三个核心均为桥接依赖|
|E-13|源码|apps/android/core-anime/build.gradle.kts#L38-L72|Base|另一领域模块|共同核心与 JVM 层纳入依赖图|
|E-14|源码|.github/workflows/ci-windows.yml#L1-L76|Base|事件、步骤与平台|PR、主干及手工入口无路径筛选，执行原生测试|
|E-15|源码|.agents/scripts/test_ci_split.py#L731-L791|Base|已锁定的检查|路径、YAML、主干和独立 Windows 规则已有变异测试|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|只针对 Android 和 iOS 的分类不能对 Windows 和 macOS 提供逐端影响依据|E-1 E-2 E-3 E-4 E-9 E-14 E-15|对照独立平台运行记录与缺失的 macOS CI 入口|是|
|R-2|已验证|实际消费边由模块、源集、构建配置共同决定，桌面共享变更可影响两桌面|E-2 E-5 E-6 E-7 E-8 E-10 E-11 E-12 E-13|加入反向迁移、删除、间接依赖与新模块|是|
|R-3|已验证|严格分支保护与条件校验并存，作业消失或复用旧运行都会损害证据链|E-1 E-3 E-4 E-9 E-15|保留必需检查并复测大 PR、重跑及基线漂移|是|
|R-4|未知|可节约的净时长及具体 macOS 运行器的可用性|E-9 E-14|同输入隔离对照并记录排队与执行两段|否|

## 可选方向与剩余边界

全跑便于兜底，保留现有等待。单靠工作流入口 paths 有窗口与漏运行风险。可比较共用的轻量判定与多份独立清单，优先使每项结论能回到确切输入，并覆盖无法判断的配置。涉及公共构建脚本时应先证明隔离，再考虑缩减。

本次只记录问题和证据。生产环境、凭据、分支保护与实际发版均保持原状。
