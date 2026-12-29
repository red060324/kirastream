# 无关合入与发布等待分离的现状与约束

Kind: architecture
Risk: high
Branch: chore/delivery-queue-isolation
Base: c7248c97960059c37fc4ece93d4c650faf5310e7

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|处理已识别的交付耦合问题，本项限于分离合入与各平台发布的等待|2026-12-28 维护者确认的工作清单，按本项范围转述|
|U-2|目标|核查各端开发、部署流程的独立性和相互影响|2026-12-28 维护者提出的跨端流程核查要求，转述|
|F-1|现状|同仓签署、分支保护、主干复查、版本预览和任务停止与替代均有效，授权绑定原始基线和内容|E-1 E-2 E-3 E-6 E-8|
|F-2|现状|当前 Android 预检和 ECS 校验依赖主干，混合变更须先验证 ECS，再发布并核实 OTA|E-4 E-5 E-7 E-9 E-10|

## 现场与可推翻的解释

当前一单 Android 已经通过合入检查，发布还在继续，下一单文档或独立端也会等待。dcfb6f2 已把异步 iOS 告警从主等待中分离。仍需区分自动交付的 Android 与 ECS，和各平台单独手工触发的打包任务，后者未列入 settled。

若瓶颈仅是并发组，settled 应能在 push 整体未完成时读取已完成的预检。检查 status 的提前返回，再运行七个控制器反例。另固定 ref 与 checkout，用替身把远端 main 从 a 改为 b。旧 guard 随即拒绝，直接移除等待会令旧任务在后续检查处失败。见[对照与线上保护清单](evidence/baseline.txt)。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|.agents/scripts/delivery.py#L78-L106|Base|追踪 intent|签署身份、分支、基线、控制和版本约束绑定在签署记录中|
|E-2|源码|.agents/scripts/delivery_controller.py#L200-L244|Base|从 status 到 settled|运行整体成功后才检查命名作业，上一单还需部署或版本附件验证|
|E-3|源码|.agents/scripts/delivery_controller.py#L308-L342|Base|合入前的复核|前单未结且无指定替代时停止，随后再核对预览、PR、主干与策略|
|E-4|源码|.agents/scripts/delivery_guard.py#L8-L31|Base|生产预检|要求当前主干、停止与替代检查、合入意图与 PR 相符，手工 ECS 另有精确许可|
|E-5|源码|.agents/scripts/release.py#L167-L172|Base|核对版本发布保护|本地和远端必须是同一个当前主干 SHA|
|E-6|源码|.agents/scripts/test_delivery.py#L381-L423|Base|核对原回归约束|前单等待、过期、改正文和替代均有反例|
|E-7|源码|.github/workflows/release-android.yml#L98-L117|Base|核混合任务|变更后端时等待同一提交的 ECS 部署完成|
|E-8|实验|evidence/baseline.txt|macOS / Base|模拟主干推进及七个协调回归|主干改一个值旧任务即被拒，四个保护检查仍在|
|E-9|源码|.github/workflows/ci.yml#L129-L145|Base|核对 publish 依赖|Android 可复用工作流为主 CI 后续作业|
|E-10|源码|.github/workflows/deploy-backend.yml#L4-L48|Base|校对部署路径和环境|API、ECS Compose 和部署流程触发，主干预检后访问受保护环境|
|E-11|源码|.github/workflows/delivery.yml#L1-L55|Base|核对交付事件和并发组|控制器按事件对账并串行协调|
|E-12|外部|https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency|2026-12-28|核实默认 pending 行为|同并发组的默认等待任务可能被更新任务替换|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|当前控制器将最新主干整条 CI 运行及相关部署纳入后单等待|E-2 E-3 E-6 E-8 E-9 E-10|分离 push 预检成功且发布仍在执行的样本|是|
|R-2|已验证|直接允许下一单推进会破坏原任务的精确主干校验，且新主干可能遮住前一笔未尽义务|E-1 E-2 E-4 E-5 E-7 E-8|模拟连续两次无关提交再重跑较早发布|是|
|R-3|已验证|事件串行仅覆盖协调执行，不能充当可恢复的生产结果记录|E-2 E-11 E-12|注入重复、遗失与乱序事件，要求能从可信历史恢复|是|
|R-4|未知|真实交付中的净等待占比、可安全并行的历史比例|E-8|先用隔离仓对照，未获许可不在真实仓试写|否|

## 可选方向与剩余边界

维持全等开销确定但阻塞面大。只改并发组无法处理身份漂移和漏事件，[GitHub 并发说明](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)也提示默认等待项会被替换。可限定在已证实无写入、互不影响的后继，给旧生产任务保留可核对的原始提交链。不能证明兼容时继续串行。

本次只记录问题和证据。生产环境、凭据、分支保护与实际发版均保持原状。
