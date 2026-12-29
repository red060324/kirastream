# 交付队列验收记录

Digest: 595185fdb9c4efd0e05a1b7ad2b8d28e6ddee24338958008d11fa45dea202f7f

2026-12-29 在 `chore/delivery-queue-isolation` 复验。必测 18 项，14 项通过，4 项仍缺完整隔离证据。保持 APPROVED，未启用提前合入。现有系统无正式起点时继续严格串行。已有起点时停止放行仍须排空原任务。

## 版本与边界

- 基线为 #89 合入后的 `c7248c979`。沿用[原批准与独立评审](review.md)，[基线样本](evidence/baseline.txt)来自 `c56ad2f85`，只用于历史对照。本轮未读取线上策略或使用实际签署凭据。
- 依赖 `d1825d478` 的受影响端判定、原生检查与作业契约。队列实现 `f86744926`，同提交不同运行与尝试的补强 `31671bcfe`。最终整合 CI 后须再核对必需作业名及判定接口。
- 保留 #89 同次部署、受限入口、原镜像与健康证明、公开附件检查、OTA 在途代与确认。主机和注册表响应为本地替身。临时仓、测试签署、受控时钟和本地回执未改变生产对象。所有隔离演练要求见[验收步骤](checks/isolation.md)。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|临时 Git 与 Actions 替身|A 等待，B 文档，C 独立端与新归档|B、C 分别签署最新基线。模拟合入后 A 仍在。缺真实合入、取消与环境记录|[签署链](../../../.agents/scripts/test_delivery_queue.py) real_signed_abc_and_replay|BLOCKED|
|V-1.b|工作流变异|只读预检重新占用生产锁或环境|结构检查拒绝。缺实际重叠区间、反例调度和写入上限记录|[工作流](../../../.agents/scripts/test_delivery_material.py) real_workflows_and_mutations|BLOCKED|
|V-2.a|控制器与 Git|仓库、头、基线、文本、策略、签署、检查或尝试变化|拒绝过期授权。最新合法样本只合入一次，超时回查原结果|[控制器](../../../.agents/scripts/test_delivery.py) Coordination|PASS|
|V-3.a|路径与运行矩阵|Swift、归档、共享文件、部署、旧路径、未知路径和空差异|独立且证据齐全才先行。缺核心作业、错身份、重写归档均等待|[路径](../../../.agents/scripts/test_delivery_queue.py) paths_and_declared_impact、changed_job_identity|PASS|
|V-4.a|签署及观察模式|未签名、主干变化、历史已结、前次发布未完成|未签署不合入，观察不写入，已结链仍核授权，说明不跨未完成发布|[原链](../../../.agents/scripts/test_delivery.py)、[说明](../../../.agents/scripts/test_delivery_android.py)|PASS|
|V-5.a|私有 Actions 同运行重跑与模拟目标|A 部署延迟、B 成功、A 旧尝试、健康缺失、公开后中断|四种反例零消费。运行 52473516105 三次尝试新增回执 10、4、0。仍缺实际跨工作流关联和非替身外部目标证明|[部署身份](../../../.agents/scripts/test_delivery_permit.py) mixed_depends、[恢复](../../../.agents/scripts/test_ota_recovery.py)、[演练](checks/isolation.md)|BLOCKED|
|V-5.b|签署链与本地回执|A 已公开但 OTA 超时，后续两条 skip|回验原附件与摘要，只续 OTA。未重发，后继说明独立计算|[发布](../../../.agents/scripts/test_ota_release.py) after_publication_timeout、[说明](../../../.agents/scripts/test_delivery_android.py)|PASS|
|V-5.c|仅部署重建|A 为部署且 skip，B 独立，C 也需部署|B 可先行，C 等待。A 仍缺其原 ECS 证明，未生成 Android 写任务，B 不抵扣 A|[队列](../../../.agents/scripts/test_delivery_queue.py) ecs_only_manual、[回读](../../../.agents/scripts/test_ota_recovery.py)|PASS|
|V-6.a|分阶段许可|10 个操作逐项撤权，准备后再作 13 组变异|错误动作零消费，合法操作各一次。变更后只读查状态，拒绝重放|[许可](../../../.agents/scripts/test_delivery_permit.py) all_real_stages、recheck_observes|PASS|
|V-6.b|替代与重建|A 停止，两个后继，指定修复 D|只接受绑定最新主干且中间链完整的指定替代，旧授权和证据缺口不得解除停止|[替代](../../../.agents/scripts/test_delivery_queue.py) stop_replacement、intermediate_gap|PASS|
|V-6.c|时钟与接口替身|令牌不可读、审批后变化、过期、等待、跨尝试|离线拒绝不明时序和无权操作。缺真实安装权限、等待与撤权时序|[授权](../../../.agents/scripts/test_delivery_permit.py) reject_wait、[权限](../../../.agents/scripts/test_delivery_material.py) read_only_app_broker|BLOCKED|
|V-7.a|自动与手工入口|跨模式凭据、合法当前主干预览、在途手工写入|拒绝借用或抢占，保留合法手工预检|[双向测试](../../../.agents/scripts/test_delivery_permit.py) unsigned_manual、[并发扫描](../../../.agents/scripts/test_delivery_queue.py) manual_start|PASS|
|V-7.b|手工反查|调度前或写入前出现未结自动任务，签署的 skip|两处都阻断抢占。结清后仍核当前主干许可，签过的头不得伪装成手工预览|[反查](../../../.agents/scripts/test_delivery_permit.py) reverse_dispatch、manual_preview_refuses|PASS|
|V-8.a|删除分支与重复事件|漏事件、重启、乱序通知|重建 A、B、C 的原任务与尝试。重复通知去重，真实动作变化可区分|[重建](../../../.agents/scripts/test_delivery_queue.py) real_signed_abc、real_notification_dedup|PASS|
|V-8.b|第一父链断档|未受管提交、不可读起点、后继成功|早期缺口仍可见，不将读取失败报为零笔未结，不进入新生产动作|[完整性](../../../.agents/scripts/test_delivery_queue.py) non_merge_gap、unreadable_chain|PASS|
|V-8.c|历史回执|A、D 各自成功后移除 A 证明|正常更新保留 A 记录。D 的成功不填补 A 的缺口，A 不能再发|[历史](../../../.agents/scripts/test_delivery_queue.py) history_keeps、ecs_only_manual|PASS|
|V-9.a|故障与分页|半页、重复、最新尝试失败、OTA 未确认、镜像缺证|不授予新许可，保留原提交，恢复后仅补未完步骤|[分页](../../../.agents/scripts/test_delivery_material.py)、[镜像](../../../.agents/scripts/test_ota_registry.py)、[续发](../../../.agents/scripts/test_ota_release.py)|PASS|
|V-10.a|独立旧解释器与临时 Git|A 在途，B 已合并，删除任务分支，四种回退|旧版只见 B 成功。保留起点时四种设置均阻止 C，补全 A 才排空。退回旧版仍须等待 C|[双版本命令及结果](checks/two-versions.md)|PASS|

## V-5.a 隔离恢复实测

私有验收仓 `red060324/kirastream-delivery-check` 的 `mixed`（运行 `52471826278`）与 `mixed2`（运行 `52472120030`）均在完整重跑后失去上次尝试的 artifact。第二次尝试用 `actions/download-artifact@v4` 读取到 0 件，无法继续。此结论限于这两次演练。

`kscheck-291527/mixed3` 的提交 `b1375fc0f208c6dec00e2306abdf38f5ed46bf90` 使用候选 `31671bcfefc7e865b2d3d9ca3e53c03938589b2e`。运行 `52473516105` 以运行号和尝试号分别缓存模拟回执，缺失即停。每次重跑前另行下载当次 artifact。首轮按计划在模拟公开后退出 23，第二轮仅补 OTA 四步，第三轮只读核对。复核三份回执的来源、次序与摘要，增量依次为 10、4、0，后两次链尾相同。详见[回执核验记录](checks/isolation.md)。

真实 push 与重跑覆盖候选的许可、来源、尝试及一次性消费核验。作业内的 ECS 与 CI 运行号、时钟、审批、接口、部署和发布均为替身。未验证生产工作流之间的实际关联、安装令牌权限或真实 ECS 与 OTA 写入。保留 V-5.a 缺口，V-1.a、V-1.b、V-6.c 另行取证。

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|对应批准的 I-1 至 I-4，未增加自动追平、代签或任意历史版本重发。未对等待降幅作承诺|PASS|
|合入任务|[任务清单](tasks.md)中 T-1、T-3 完成。T-2、T-4 尚缺完整隔离证据|BLOCKED|
|需求追踪|AC-1 对应 V-1 至 V-4，AC-2 对应 V-2、V-4 至 V-7，AC-3 对应 V-1、V-3、V-6、V-8 至 V-10|PASS|
|合规与资源|临时 Git 对象只读，不检出后继。控制端令牌受限并可撤销，过期与重放均被拒绝。合规扫描通过|PASS|
|验证执行|本地检查见下表。V-1.a、V-1.b、V-5.a、V-6.c 保留缺口|BLOCKED|

## 复核与接手

|macOS 本地命令|观察结果|
|---|---|
|`GOFLAGS=-p=1 make test-quick`、`GOMAXPROCS=2 GOFLAGS=-p=1 make pre-merge`|均通过。Go 6 个包有测试、4 个包无测试，前端 2 项通过。复跑期间图片缓存的 60 毫秒 TTL 用例曾在刷新后得到 MISS。限制并发后整轮通过，未更改该用例或缓存逻辑|
|`make test-agent-check test-lifecycle test-delivery`|通用检查 84 项通过。生命周期共 266 项通过，含交付 128、分支生命周期 20、平台发布 10、CI 45、OTA 54、分支清理 9。首次分支清理测试的临时仓 fetch 超过 0.2 秒。将系统 Command Line Tools 的 bin 置于本进程 PATH 前端，单项及整组 `make test-lifecycle test-delivery` 复跑通过，未调整断言或超时|
|`make agent-check`、`make research-check`、`make spec-check`、`make spec-review-check`、`make spec-diff`|本任务 CHANGE 检查通过。全仓 spec-check 及 research、scope、spec 各阶段复核均通过，摘要与[复核记录](review.md)一致|
|[离线命令](checks/isolation.md)、`actionlint`|专项 94 项通过，与上行存在重叠。actionlint 1.7.7 通过|
|[双版本演练](checks/two-versions.md)|四种保留起点的回退设置均阻止遗漏 A|

先核对 [CI 分阶段策略](../../../docs/guidance/ci-impact.md)和[队列启用与排空](../../../docs/guidance/queue-isolation.md)。工作流变动包含 `.github/workflows/deploy-backend.yml`，按现有路径规则需要控制与部署许可。即使 Android 选择 skip 也必须单独获准部署。当前只可作为未签署 PR 交接。缺任一必测时保留严格流程，不归档，禁止将本报告当作签署、部署或启用依据。
