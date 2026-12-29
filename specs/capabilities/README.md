# 先查当前行为，再提变更

此处以 main 已合入内容为准。基线为 5bc5abdf385af101565145e9efca837eb365dbce，Android 生产源码相对已发布 v1.5.11（7c48dea）无差异。文档只覆盖核查过的行为。缺项先查主干、历史决策和测试，区分缺陷与要求，再单独补录。未解决且影响验收的冲突在提案标记 OPEN。每次归档随变更 PR 审核，具体来源可通过 Git 历史和对应档案回查。

|域|当前入口|验证起点|
|---|---|---|
|开发流程|[调查、独立评审和交稿](workflow/spec.md)|[实际归档](../archive/20261219-research-review/spec.md) · test_research.py|
|播放|[分段与跳转](playback/spec.md)|ParallelRangeDataSourceTest|
|解析|[搜索与选集](resolution/spec.md)|DetailScreen、KazumiRuleEngine|
|导航|[封面与设置](navigation/spec.md)|KiraDesignSystem、KiraNavGraph|
|诊断|[端云边界](diagnostics/spec.md)|RuleDiagnosticEntry、Go main|
|目录、弹幕、一起看、发布|尚未迁入|依次参考 [目录](../20261218-catalog-transitions-and-cache/spec.md)、[弹幕](../20261218-episode-identity-danmaku/spec.md)、[一起看](../20261218-watch-party-polish/spec.md)、[发布](../20261218-release-lifecycle/spec.md)，按下一次改动范围补录|

## 按规则定位

在仓库根运行 `make spec-rules DOMAIN=playback` 查看该域的全部现行定义，或用 `make spec-rules RULE=playback.range-read` 查一项。每项列出文件和行号、正文、场景、引用，以及能核实的活动提案和档案。已移除的 ID 仍可单独查历史。旧资料可能没有来源，工具会标注未知。凭据失配时先回查原件和 Git 历史。

每个域以原有 `<域>/spec.md` 为入口。旧段落和锚点保留原位。新增 `playback.example` 时，归档只写 `playback/rules/example.md`，每份独立文件只定义一个同名 ID。以后修改或移除都按原位置处理，无需在本表逐条追加。跨域引用写完整 ID，如 `playback.range-read`，由定义所在的文件持有全文。

每段以 `### 域.行为` 起始，到下一段为止。每个场景用一行 `- 类型 | 前提 | 触发 | 预期`，按顺序从 1 编号。旧域的观察项和历史出处写在首个三级标题之前。检查、预览、合入复核和恢复共用同一套规则。切换工具或回退前阅读[操作指南](../../docs/guidance/spec-driven-development.md#规则查询与工具切换)。
