# 仅流程工具验收

Digest: 95f330c1644a51ea9eded791ea6ae8b20c558ef26ea6c4ceccfbba28aaed5411

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|独立读者|先发原话再给 11 项|撤回七个扩展，保留四项保护并指出正向行为缺失风险|review.md 末段|PASS|
|V-2|隔离库|Lite 确认后删出处|先成功后拒绝|test_scope.py test_confirmed_proposal_keeps_original_source|PASS|
|V-3|隔离库|交付引用与藏入行为、星号、续行|逐项非零，文本重复正反句均仅提醒|test_scope.py test_nonbinding_items_cannot_leak、test_embedded_and_alternate_task、test_copy_and_full_hook|PASS|
|V-4|隔离库|合法保护、断链、仅缺更小替代|合法四例通过，断链和缺论证拒绝|test_scope.py test_dependency_and_necessity 和 test_out_of_scope_and_positive_controls|PASS|
|V-5|隔离库|删掉后置文件并改范围或基线|Hook 提示 SCOPE，先通过，改写后要求复审|test_scope.py test_scope_before_plan_and_stale_baseline、test_baseline_and_scope_metadata|PASS|
|V-6|隔离库|预览后改引用|拒绝归档，前后目录一致|test_scope.py test_refused_archive|PASS|
|V-7|独立读者|同一合法编号下提出秒数等规则|读者以合法短片误伤等反例要求撤回|review.md 末段|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|范围复核和最终独立复核通过，交付止于流程改进|PASS|
|合入任务|两个工程任务完成，五份业务稿在后续本地交接单独核对|PASS|
|需求追踪|make spec-check 与 spec-review-check 均核对两项能力七个场景|PASS|
|合规与资源|保持本地解析，无新增常驻进程和生产路径改动|PASS|
|验证执行|make test-agent-check 和 test-lifecycle 共 59 个测试通过，test-quick、pre-merge 通过|PASS|

存在本机 Go 链接器警告，命令退出正常。Hook 以本地输入回放验证，未操作真实客户端弹窗。独立读者的真实性、同义改写和实际授权须对照原始会话。回退时恢复旧工具及模板，保留历史材料。业务功能未实施，验证结果不适用于业务修复。
