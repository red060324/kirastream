# 独立复核记录

Review: INDEPENDENT
独立基线: isolation_scope 仅据原话与上文清单先回传。独立平台只承担相关重验证，macOS 要有可识别结果，KMP 与桌面共享纳入直接和间接消费方，覆盖删改迁移和不明构建输入。逐项授权不从总目标推定，凭据处置另列风险。
Digest: 45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5
Approval-Digest: 45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5

2026-12-28 原方案在 chore/platform-delivery-isolation 获准实施，基线为 c56ad2f85a1776fe51822da19a3cbc103d069536，批准摘要为 f53bfca37269bc69c07f8647cb92e3f614c61b991915c9f370b4399f3f6e216e。

2026-12-29 依照同一批准范围，从合入 #89 的 c7248c97960059c37fc4ece93d4c650faf5310e7 单独交接至 chore/platform-ci-impact。核对原批准记录后，仅更新 spec.md 和 research.md 的分支与基线，将 U-1、U-2 改为等义公开摘述。范围、场景、计划、任务和验收标准均未变化。上方批准摘要对应这次获准迁移的同一内容，未增加交付权限。原始采样与运行时长仍来自 [c56ad2f 的记录](evidence/baseline.txt)。

## 当前版本的独立复核

|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|调研|调研|wave_research|9d04a98fb67beec50e7b5ad9166de51c7b90f500d377a5c4f5e0f70c0a0f3b3d|核实来源等义、三个历史差异和六组路径。从原基线到 #89，CI、控制器和 Gradle 消费边未变。#80 未命中 Android 仍有 533 秒 Windows 作业。desktop-shared 引入三核，core-music 的 JVM 层同时影响手机和桌面|未实测节省时长和当前保护状态|通过|
|范围|范围|wave_scope|5d037171e2eaf252245df31993e40e778b1eb0fc779bf1642d928ff0e3634560|再次独立划界后核对 spec.md 第 12–35、39–64 行及 plan.md 第 9–46 行，I-1 至 I-4 保留，I-5、I-6 不纳入交付。共享层移入 Windows 仍需查 macOS|未核验实际运行器和主干保护|通过|
|方案|产品|wave_scope|45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5|V-6.a、V-7.a 检查迁移和全仓扫描，V-2.c、V-9、V-10.b 排除契约被当作文档、同名跳步与手动替代自动运行|无真实分配与保护证据|通过|
|方案|技术|wave_research|45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5|按 AC-1 至 AC-3 检查受信基线与分阶段启用。复算历史矩阵、OpenAPI 六端、未知模块阻断，核对 #89 发布依赖与六项输入。V-9 与 V-10.b 防旧尝试和主干漏跑|shadow 尚无审计起点，外部路径窗口和净节省未实测|通过|
|方案|测试|wave_quality|45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5|逐项对照 19 条验收。重放 #80、#85、#86 的 50、87、117 条差异，契约移出仍覆盖六端，JVM 测试不触发 iOS，公共测试主干触发 iOS，第 301 项仍可命中 macOS|未实核平台 3000 文件窗口、运行器分配或性能|通过|

## 原批准版复核记录

|原阶段|角色|审阅者|原摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|原调研|调研|delivery_research|050ca4f26d42a728199890c0c4e75fba45fab415d8b225966d04c8d3969ef811|核对七个消费模块和 CI，三份历史差异 50、87、117 条。#85 两个桌面脚本触发 Android，#86 有共享源码，不能将 560 秒全记为节省|未验证新矩阵、macOS 资源和净耗时|通过|
|原范围|范围|isolation_scope|79359117bca428f589fd656def6af60b149887add317984dd1c21e856eeff7a5|影响说明和执行共用依赖依据。迁移只查新路径会漏桌面另一端，手工绿灯不能替代同事件结果|保留二进制防线及已有未知路径拦截，运行时长未证|通过|
|原方案|产品|platform_product|f53bfca37269bc69c07f8647cb92e3f614c61b991915c9f370b4399f3f6e216e|AC-1、V-1.c 区分 Windows PR 按需和 main 全量。V-2.c 先识别 OpenAPI 再处理文档，须追踪契约移出路径|真实原生运行器、漏跑及告警待实测|通过|
|原方案|技术|platform_technical|f53bfca37269bc69c07f8647cb92e3f614c61b991915c9f370b4399f3f6e216e|plan.md 第 21、32、38–40 行。PR 300 与平台过滤 3000 两组边界分别测，当前主干漏跑不得拿旧成功或人工补验冒充|多提交边界与历史留存情况待实测|通过|
|原方案|测试|platform_tests|f53bfca37269bc69c07f8647cb92e3f614c61b991915c9f370b4399f3f6e216e|V-5.b 从 core-music 构建声明反查公共、JVM 主源与测试源的消费者，漏端、无理由、删除测试或 NO-SOURCE 都不能通过|实际执行清单、跨平台测试报告待实测|通过|

|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|范围|Minor|research.md U-1|合并引用两条助手建议会模糊原始措辞|逐项保留原始标题和用户原话|已复核|从 8b5308067730 调研和 d869f88cc45e 范围修订，delivery_research 和 isolation_scope 均通过当前版本|
|REV-2|方案|Major|spec.md AC-1 与 plan.md 路径|Windows PR 与主干结果混淆，文档规则吞掉接口契约|V-1.c 分事件核对，V-2.c 对移入普通文档的原契约也核实影响|已复核|原稿 3761bd24d7fe，platform_product 对 f53bfca37269 复核通过|
|REV-3|方案|Major|plan.md 主干补查|混同 300 与 3000 文件边界，最近 iOS 成功可掩盖主干缺跑|V-10.b 对主干每次真实差异和精确提交报缺，人工补验不能给 PR 授权|已复核|原稿 3761bd24d7fe，platform_technical 对 f53bfca37269 复核通过|
|REV-4|方案|Major|test-plan.md 共享源|漏跑 JVM 或公共测试也可能达成原断言|V-5.b 校验消费者、命中理由和有实际结果的核心测试|已复核|原稿 3761bd24d7fe，platform_tests 对 f53bfca37269 复核通过|
