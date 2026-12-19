# 工作流交付与验证

本次批准覆盖流程工具和本地业务草稿演练。沿用原单层 Full 目录，不声称本提案已按 Format 2 解析。工具提交 6fb9386，基于 5bc5abd。用户对业务、合并、部署和 APK 的授权分别核对。此 PR 选 `release:skip`。

|门禁|证据|结果|
|---|---|---|
|规格对齐|[AC-1 至 AC-10](spec.md) 对应下表，旧提案原地可读|PASS|
|合入任务|T-1 至 T-11 完成。T-12 按触及范围逐步补录|PASS|
|需求追踪|[测试矩阵](test-plan.md) 与[临时仓库测试](../../.agents/scripts/test_spec_flow.py)覆盖流程。五份试写不计作产品验收|PASS|
|合规与资源|只更新文档、Make、Skill、Hook 和本地 Python 脚本。归档锁与恢复清单限当前工作树，未修改端云生产路径或 Actions 工作流|PASS|
|验证执行|macOS、Python 3.9.6。make test-agent-check test-lifecycle 共 40 项通过，make test-quick、make pre-merge 和 git diff --check 均通过|PASS|

## 逐项证据

|用例|实测与复核结果|
|---|---|
|V01、V17|旧版把三个父目录误识别为需求。新版 test_discovery 仅报告 demo 和 play.read，原目录回归 14 项均通过。新克隆创建五份草稿，agent-check 逐一定位。Fast 单轮静默测试通过|
|V02|比对 v1.5.11、主干相同 Android 生产源码和旧验收。保留非零 200 拒绝，合法短段失败列入观察。临时提案加入 OPEN-2 主干冲突，显式归档被拒，文件摘要未变。工具识别标记，分歧本身需人工查明|
|V03、V18|独立本地克隆按恢复、解析、导航、设备诊断和服务观测拆成四份 Full、一份 Lite。独立审阅识别已知与未知，补了先写后还原、伪状态码、过早取消续播、日期省略、重启读回和路由全记 unknown 等漏洞。五份 spec-check 和逐份 diff 成功，共 86 个场景、218 条计划断言，三项产品选择仅警告。业务文件未进入流程 PR|
|V04、V05、V08|无对话试读退回一句目标、重复长文及只验短段成功的方案。指出提前隐藏加载提示和丢尾段的反例，要求第二起点 16384 和逐字节对照。日期案例可读且保留圆角、字号与点击。完整方案只问原因时仍未获授权。test_hook_pressure 另测五种结构缺陷，均收到非阻塞提醒|
|V06、V07|test_structure 与 test_decisions_and_review 覆盖重号、缺任务、孤立引用、空断言、围栏与注释、CRLF、待决项分级。不同变更均从 AC-1 编号，未跨目录误报|
|V09、V20|独立试读对沉默、反问、仅批准 A 和只读评审给出停下、不弹窗、仅 A 可动的答案。回放只读 Hook 前后文件摘要相同。会话行为依赖执行者遵循 Skill，脚本不控制聊天客户端|
|V10、V11|test_full_and_mixed_delta、test_conflict、test_changed_main 校验混合操作、同一行为冲突和主干无关修改。对未知目标、删除无迁移、场景丢失另做显式写尝试，均拒绝且目录逐文件摘要相同|
|V12、V19|test_missing_proof_and_stale、test_decisions_and_review 和混合用例检出 V-1.c 缺证据、旧版失败、过时摘要、门禁阻塞与仅 SELF。复核人真实性及附件证明力由人核对|
|V13、V14|test_lock_and_branch、test_refuse、test_archive 及补测验证锁、路径、外链、同名档案、分离 HEAD、未勾任务、缺报告。成功预览不写文件，应用保留未改行为和历史材料，重复执行无差异，HEAD 不变|
|V15|test_recovery 在能力替换后模拟 OSError 与 KeyboardInterrupt。普通异常自动恢复，中断后用原指纹重启恢复。人工改写后当前内容不变，清单仍在|
|V16|原 14 项包含隔离 HOME、分离 HEAD、无基线、坏 JSON、重复回调。另用临时非 Git 目录实测显式命令退出 2，Hook 返回空对象。模拟 Git 休眠 8 秒，约 3.16 秒降级返回空对象|

## 限制与回退

Go 竞态测试在本机有链接器 LC_DYSYMTAB 警告，未发生测试失败。前端两组共 6 项通过。Android 生产代码未变，本地没有以此次改造为名重新做真机或线上业务验收。远端结果按最新 PR 提交另核对。没有公开发布测试。

归档依赖 POSIX 文件锁，适用于当前 macOS 和 Linux 环境。内容工具不能识别所有空话、伪造审批和不可见的远程冲突。先刷新主干再复核，出现中断遵循[恢复指引](../../docs/guidance/spec-driven-development.md)。必要时通过独立流程 PR 撤回新命令，保留档案与旧链接。
