# 推送以后，谁接手尚未创建的 PR

Kind: architecture
Risk: high
Branch: chore/push-delivery
Base: f56375bccd10380cb41c6591fe2a1e1f8797d87f

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|「把push之后的流程全部自动化」含自动建 PR、描述、更新说明、发布策略、CI 和成败通知|本轮原话及「按照这个方案」指向的上轮方案|
|U-2|目标|主干保护，已授权合并的任务全绿后自动合并，发版另需授权|上轮方案第 1、3 项及授权段，本轮采纳|
|U-3|目标|「开发规范、skill和hook也同步更新」|本轮原话|
|U-4|限制|「先写好spec给我评审」，不弹窗，草稿后停下|本轮及此前交稿纠正|
|F-1|现状|合入后远端删分支，Android 自动版本、签名、附件核验和 OTA；后端按路径独立部署|证据 E-2 至 E-5|

## 用户现场与影响

v1.5.13 的开发者可以在合并后离线，却仍需在推送后创建 #42、填写说明、贴标签、守候检查并调用合并。目标是把离线时间前移到任务分支推送成功。GitHub 无法从提交内容获知聊天中的许可。研究对象仅是主项目，独立规则仓、番剧匹配和客户端验证功能不在本次授权内。

## 当前实现和替代解释

若只是客户端等得太久，同一开发 SHA 应出现 push 建单记录，或已有自动合并安排。用 #42 的 head 与合并提交做对照，并查全部启用入口。旧版工作流源于 5bc5abd，当前 PR 创建和贴标签会分别触发验证。发布脚本在 main 重新读 PR 标签与正文，标签缺失走 skip，多个策略拒绝。单开 auto-merge 仍缺初次建单、授权来源、标签变化和失败通知。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|.github/workflows/ci.yml#L3-L12|Base|比对新分支、已有 PR 和主干|push 只监听 main，PR 编辑和标签也可重跑|
|E-2|实验|evidence/baseline.md|GitHub 与本机|对照同一任务两个 SHA、设置及测试|开发 head 只有两次 PR 运行，主干 push 发布成功，主干未保护|
|E-3|源码|.agents/scripts/release.py#L101-L153|Base|对照预览和正式规划|正式按合并 PR 重新取策略和说明，汇入上次发布以来的说明，有恢复分支|
|E-4|源码|.github/workflows/release-android.yml#L89-L107|Base|从发布跟到线上|先验公开附件再同步 OTA，支持失败恢复|
|E-5|源码|.github/workflows/deploy-backend.yml#L3-L25|Base|只改 API 再与只改 Android 比较|前者命中独立部署，非 Android 发布的子步骤|
|E-6|外部|https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow|GitHub Docs 本次查阅|核对令牌生成的事件|默认令牌建 PR 可能要求人工批准，普通 push 不递归触发；可用 App 安装令牌|
|E-7|外部|https://docs.github.com/en/rest/pulls/pulls|GitHub REST 本次查阅|核对 merge 的 sha|可限定期望 head，不能据此锁住 base 或可变标签|
|E-8|外部|https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches|GitHub Docs 本次查阅|比较严格和宽松必需检查|严格模式要求分支跟上基线，基线变化需重新验证|
|E-9|源码|.agents/skills/kirastream-spec-flow/scripts/check_spec_reminder.sh#L1-L2|Base|追踪 PreInvocation|只调用 agent_check.py --hook，无法在关机后推进|
|E-10|外部|https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows|GitHub Docs 本次查阅|查 workflow_run 的权限边界|可由主干工作流处理完成事件，特权侧须隔离未受信代码和缓存|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|普通任务首次推送缺建单入口，已有 PR 也没有自动合并安排|E-1 E-2 E-9|用空白任务分支推送后关闭开发机验证|是|
|R-2|已验证|仅靠默认令牌及合并开关无法保证无人值守和主干门禁|E-2 E-6 E-8|在隔离仓观察真实 PR 和 main 两次事件及拒绝直推|是|
|R-3|已验证|旧预览绿灯不能证明发布时读取的内容仍获授权|E-2 E-3 E-7|同 SHA 换标签或改正文后检查有无发布副作用|是|
|R-4|已验证|发布、后端和删远端已有执行路径，需分别观察结果|E-2 E-4 E-5|令 OTA 或部署单独失败，不能报整单成功|是|

## 选择与限制

仅补本地脚本在断线后失效。原生自动合并可以等待检查，但单独使用无法保证变更后的标签与原许可一致。可比较受信主干协调和外置常驻服务，前者复用 Actions，后者增加托管和事件恢复成本。两者都需要显式绑定授权、阻止分支脚本接触写凭据，处理基线竞争。公开文档和历史运行不能证明新增身份已经装好或通知实际收到。须先在隔离仓验证，不把个人令牌、聊天全文和真实签名材料用作测试样本。
