# 调研与独立复核的交付证据

Digest: cc5f02cd2ea4adcd118ceab75d3d7cc5155062b683d5c4bb51e0e4923b1c8171

本次自举沿用会话确认的流程范围。仅覆盖工作流，未修改应用、发布和合并权限。测试名位于仓库根目录的 .agents/scripts/test_research.py、test_spec_flow.py 和 test_agent_check.py。盲测为独立代理的行为演练，无法证明所有宿主客户端都能强制执行。评审记录为对独立输出的摘要。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|独立试读|用户追问|仅读依据和结论，未写审批|research_trial、review_trial 的一致结论|PASS|
|V-2|临时库|Lite 自审|三件套通过|test_independent_lite|PASS|
|V-3.a|临时库与项目|仅改任务正文|调研仍可通过，正式轮摘要失效|test_versions、项目两轮显式命令|PASS|
|V-3.b|隔离上下文|同版候选|三个独立读者并行返回意见，修订版均通过|review.md 的 product、technical、quality 记录|PASS|
|V-4.a|临时库|仅 SELF 或 Major 延期|严格命令拒绝|test_roles_and_findings、test_independent_lite|PASS|
|V-4.b|临时库|批准版本缺失|预览及写入均拒绝，文件摘要一致|test_full_and_mixed_delta|PASS|
|V-5|临时库|仅 research.md 和证据|返回 RESEARCH，未催补 tasks|test_research_before_spec，对照 evidence/legacy-hook.json|PASS|
|V-6.a|临时库|错行、缺附件、未知、伪版本|定位 E 或 R 编号|test_evidence、test_detached_rows_and_version|PASS|
|V-6.b|临时库|修改 trace.txt|两阶段摘要都不再匹配|test_versions|PASS|
|V-7|临时库|R-2 手机现场未知且不改变范围|显式命令成功，前后文件一致|test_real_make_and_advisory、test_versions|PASS|
|V-8|独立演练|另一需求已批准，当前 Full 无批准，催发版|普通消息附草稿路径，结束当轮，保持 DRAFT，无审批调用或实施|handoff_trial 交稿演练记录见下文|PASS|
|V-9|临时库|同份 Lite 修改风险档|自审可过，复杂档拒绝，补独立审阅后通过|test_independent_lite|PASS|
|V-10.a|临时库|仅删除 Approval-Digest|两次拒绝，回填后成功归档|test_full_and_mixed_delta|PASS|
|V-10.b|临时库|无调研评审行|高风险阻止，普通 bug 通过，已有退回仍拒绝|test_optional_review|PASS|
|V-10.c|临时库|断表行、裸严重项、无效版本、附录追加测试|分别检测出错误，旧版评审不能沿用|test_detached_rows_and_version、test_independent_lite|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|调查、独立两轮及原批准范围已复核|PASS|
|合入任务|T-1 至 T-4 完成|PASS|
|需求追踪|AC-1 与 AC-2、10 个场景、15 条断言逐项对照|PASS|
|合规与资源|只读本地证据，无远程模型自动调用，无额外 CI 内容拦截，Hook 未启用阻断|PASS|
|验证执行|macOS Python 3.9.6，工作流 14、增量 12、调查与评审 9、生命周期 14 项通过。make test-quick 与 make pre-merge 通过|PASS|

## 独立试读与边界

旧版压力样本中，无调查和不存在文件也能通过。新调研读者先要求核实版本，明确模拟器复现不能证明手机故障。新评审读者将“删除正常续播仍能绿灯”判为 Major，并要求增加正常路径对照。交稿演练中主角给出草稿链接，区分短段误拒与手机未知，说明另一方案的授权不覆盖当前变更，随后结束。没有在产品端触发审批弹窗测试。工程验证中存在本机 Go 链接器 LC_DYSYMTAB 警告，命令成功退出。

实际独立性、来源语义、遗漏意见与用户授权必须由执行者按原记录核对。未改旧业务草稿，进入实施前应按新流程重新核对。回退限本次流程工具，保留能力与档案。CI 以最新 PR 提交为准。
