---
name: kirastream-spec-review
description: Use when reviewing KiraStream research, requirements, plans, scenarios, test coverage or changed evidence before handoff or archival.
---

# 用独立证据挑战结论

先判断用户意图。仅咨询或只读评审时只回复发现与依据。不要修改、请求批准或启动实施。以下编排适用于维护者授权的项目开发任务。没有独立角色时写 SELF 并说明限制，Full 仅供讨论。禁止自审代签、伪造复核或调用外部模型。

## 分派与阶段

|范围|调查后|正式提案|
|---|---|---|
|Fast、普通 Lite|作者检查|Fast 最小验证，普通 Lite 正文自审反例|
|复杂 Lite|按风险补调查|标 Risk: elevated，请一名独立综合评审者|
|普通 Full|作者检查，可选独立复核|一至两名独立读者覆盖产品、技术与测试|
|高风险 Full、性能、架构|先独立 Research Review|按风险分派二至三名独立读者，并行审阅同一版|
|核心播放、数据迁移、发布安全|按 high 处理|优先产品、技术、测试各一名|

同一人可以兼任角色，人数不作为门槛。角色不得由作者冒充。先执行 `make research-check CHANGE=<id>`。需调研复核时请新读者核对 [R 标准](references/research-review.md)，记录调研摘要和结论，用 `make spec-review-check CHANGE=<id> STAGE=research` 检查后再定方案。完整材料先做 spec-check、spec-diff 和作者反例，再并行执行 [P](references/product-review.md)、[T](references/technical-review.md)、[Q](references/test-review.md)。仅审阅任务的子代理不递归派发。

1. 固定同一摘要，启动独立 SubAgent，支持时 `fork_turns="none"`。给脱敏原需求、明确约束、准确仓库路径、证据及版本、审阅职责；不给主代理的预设答案、其他读者的意见或无关聊天。评审期间作者不改候选。输入变化则停止沿用旧意见，重审受影响的轮次。
2. 评审者只读，独立核实源码、历史、样本与引用。必要验证用隔离目录。将可推翻结论的实验、漏过的具体实现、文件位置、影响与建议发回。没有发现也要列检查范围、尝试过的反例和剩余风险。区分作者能查清、用户取舍和实现自由。
3. 作者逐条核查。Blocker 包括错需求、根因不成立、数据损失和违反硬约束。Major 包括重要遗漏、技术漏洞或验收失效。两者必须修订并独立复核，或有独立反证支持驳回。Minor 可修订或说明延期原因，Suggestion 可选择采纳。绝不以平均分冲抵未解问题。
4. 作者整理 [review.md](../../../docs/reference/templates/review.md)，记录每个角色的当前结论、反例与残余风险，以及每条发现的依据和处置。修订材料后请独立读者核对新版本，保留历史意见。运行 `make spec-review-check CHANGE=<id>`。通过只说明记录一致。对照原会话核对授权。首次交稿用普通消息标 DRAFT，附摘要、链接和产品取舍，随后结束当轮，不弹窗、不等待中实现。

## 典型误判

|压力或借口|正确动作|
|---|---|
|已有 INDEPENDENT 和最新摘要|要求独立输出与该版本对应，单改摘要不算复核|
|参考链接存在，肯定经过调查|读具体版本的关键函数。路径真实但无关也应退回|
|测试已经全绿|尝试删去正常自动续播，检查是否仍全绿。只测异常短片不写入会放过这个错误，补正常恢复目标帧后写入的正向用例|
|时间紧，先忽略 Major|列阻塞、最短证伪实验与保护路径，不提前交给用户补查|

正式交稿底线为 Full 和复杂 Lite 至少有一位非作者独立审阅。无人可审时两者均只能以 SELF 讨论。并行人数是推荐配置，资源不足时可由独立读者分角色覆盖，披露角色合并。每份输出至少保留审阅者标识、输入摘要、核对位置及观察、反例、未覆盖范围和结论。作者保留原输出备查，不将敏感原文写入仓库。
