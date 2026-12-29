# 独立审阅记录

Review: INDEPENDENT
独立基线: units_scope 在子稿编写前根据原话和已批准的上级约束独立回信。仅允许针对单一 API 服务的兼容恢复，锁内比较部署目标与原配置，拒绝回退其他端或数据。
Digest: 61e9ae07b8513fdab7bb8992db66cee81890b46adceb0b29c6bec585cc61df84
Approval-Digest: 61e9ae07b8513fdab7bb8992db66cee81890b46adceb0b29c6bec585cc61df84

原批准版为 chore/api-service-recovery（c56ad2f85），摘要 c634472a5a0035ac1e6bad009d33ebff02307e5710f4452311d592a8c4dba0f9。2026-12-29 核对续做授权，覆盖换树、更新基线、来源脱敏及 #89 事实核对。范围、AC、场景、计划、任务与测试设计不变。保留原盲审和原始结论，本次按同一实施授权复核新版本。无生产恢复授权。

|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|调研|调研|wave_research|6e3465e818bb8cdb7afbaa1be730f11eb7dd9fa2762968a0e092ab652fb6ea04|对照旧部署 97–145、ota.py 77–117 与 ota_host.py 294–408，共享锁内复查 previous，现行 service/ota.go 131–145 可以先读到 pending。F-1 为历史事实|未核实生产和隔离镜像|通过|
|范围|范围|wave_scope|d68b68144ac6ad986ac1be7b83601f3e52158a6ab07bb29b9f1a6b2fa86bc81d|独立盲审后对照 research 10–19、25–43 和 spec 12–17，保留 I-1 至 I-4，排除 I-5、I-6。缺共享锁或持久配置会被其他写者或重建覆盖|未核生产、镜像或真机|通过|
|方案|产品|wave_scope|61e9ae07b8513fdab7bb8992db66cee81890b46adceb0b29c6bec585cc61df84|spec 21–38、plan 7–10、14–30，V-10.e/f/i–m 对照重建回退、假健康和弹幕丢失|旧端与外置 OTA 需实测|通过|
|方案|技术|wave_research|61e9ae07b8513fdab7bb8992db66cee81890b46adceb0b29c6bec585cc61df84|plan 共享入口、ota_host 202–234、338–408、ota_deploy 71–132，V-4.a、V-10.b 排除旧快照不符、在途更新和跨配置差异，PG 降级仍可健康|现行安装入口不能保证禁止拉取，未核运行态|通过|
|方案|测试|wave_quality|61e9ae07b8513fdab7bb8992db66cee81890b46adceb0b29c6bec585cc61df84|spec 29–38、plan 7–30、test-plan 7–27，19 项包含旧指针、宽限不足、后继改写和未落盘的失败样本|实施须另查写入口缺锁、排空与锁前判定漏洞|通过|

|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|范围|Major|spec.md I-2 至 I-4|通用恢复未保护外部更新，可能覆盖另一部署|须独立许可，核目标身份、配置和客户端，只在安全时恢复|已复核|units_scope 复核 ea5c86827a2f 至 f28e02e4829e，边界符合上级授权|
|REV-2|方案|Major|plan.md 排空与切换|已接收未入库的弹幕无法由健康或进度探测发现|V-10.i 至 k 增加在途归档、切换、复原和降级落盘对照|已复核|units_tests 复核 b757affa7ed9 至 5b612a05a5ae，V-10.i 至 k 核持久字段、唯一内容标记和实际 PG 行。切换与复原前后同标记恰好一行，核两类快照及写入次数|
|REV-3|方案|Major|plan.md 第 16 行|接收 ID 与 PG 自增主键分开生成，且归档报错不能假设自动重试|以唯一标记和持久字段确认唯一 PG 行，正例单独在超时前解除阻断|已复核|units_tests 复核 41c92bfab761 至 5b612a05a5ae，V-10.i 至 k 核持久字段、唯一内容标记和实际 PG 行。切换与复原前后同标记恰好一行，核两类快照及写入次数|
|REV-4|方案|Major|test-plan.md V-10.j|清空批次后不能用已失败样本复现可自动恢复的写入|将已超时和暂时挂起分成两个样本，核实无补写|已复核|units_research 复核 41c92bfab761 至 5b612a05a5ae，plan.md 第 16 行对照批写 SQL 与超时处理，分开接收 ID、PG 主键、失败例和限时解除阻塞的正例|
|REV-5|方案|Major|plan.md 恢复原入站状态|切换后仍永久阻挡入站写入，所有只读探测却可通过|V-10.l 复核原态、授权、版本 8 的写后回读及禁止擅自解冻|已复核|channel_product 独立重验 2e82fc6736ae 到 c634472a5a00，V-10.l 用隔离进度从版本 7 写后回读 8。V-10.m 以最后成员断线时快照失败和过期对照有效期内重连|
|REV-6|方案|Major|test-plan.md V-10.m|冻结快照保存失败，房间在原进程正常而重建后丢失|覆盖旧连接排空、快照失败与宽限期内重连|已复核|channel_technical 独立重验 2e82fc6736ae 到 c634472a5a00，第 17 至 24 行核实接收 ID 与 PG 主键、WebSocket 排空及房间的实际冻结快照。仅日历缓存命中或内存房间正常不足以切换|
|REV-7|方案|Minor|plan.md 排空记录|混淆进程内生成的接收编号与持久 ID|明确 nextSnowflakeID 在进程内运行，PG 独立生成主键|已复核|channel_technical 独立重验 2e82fc6736ae 到 c634472a5a00，第 17 至 24 行核实接收 ID 与 PG 主键、WebSocket 排空及房间的实际冻结快照。仅日历缓存命中或内存房间正常不足以切换|
|REV-8|方案|Minor|plan 开首|重跑并先同步 Compose 描述旧基线，不能代替 #89 入口核对|手册说明新入口次序与限制|采纳|部署手册单服务恢复章节区分两代写者|
|REV-9|方案|Major|V-10.b 实现复核，api_recovery.py 的兼容审计与锁内读取|仅比代号和版本可接受畸形身份，指针一致也可能缺代文件|复用 #89 身份规则，绑定许可、审计、状态及指针，校验主本或恢复副本原文及发行字段|已复核|wave_quality_reviewer 二轮确认，test_external_audit、test_live_state 与六组本地文件复验|
|REV-10|方案|Major|V-10.k 实现复核，降级快照审计|伪造豁免或缺少摘要会掩盖落盘|仅接受明确无写入且完整的前后摘要或经核实的全程缺席|已复核|wave_quality_reviewer 二轮确认，test_fallback_snapshots 对两条文件路径分别变异证据|
|REV-11|方案|Major|V-10.m 实现复核，放映室排空|预算互抵、空位置、非法或陈旧时间会误判可重连|逐项限制正整数预算，按 UTC 观测和原始五分钟期限核对暂停位置与 TTL|已复核|wave_quality_reviewer 二轮确认，test_room_budgets、test_room_grace 和写前类型替换对照|
|REV-12|方案|Major|V-10.m 切换与复原两阶段|旧时间成对重放，或未记时间的材料在写前耗尽预算|锁内固定首次读时，持久化前和重启前按当前 UTC 重算 TTL 及原期限|已复核|wave_quality_reviewer 二轮确认，test_drain_age 与 CLI 模拟跨越时间窗口|
|REV-13|方案|Major|V-10.g 复原授权与次数|布尔值可与 0 或 1 比较相等，复原材料被改后仍可能放行|规范字节逐次比对，要求次数为整数零、许可及接管字段为布尔值|已复核|wave_quality_reviewer 二轮确认，test_v10g 与 CLI 两阶段分别改写授权|
|REV-14|方案|Minor|V-4.a、V-10.j 与 V-10.k 证据类型|计数和弹幕字段类型混淆，存在与缺席可同时成立|逐字段验证类型，拒绝互斥声明|已复核|wave_quality_reviewer 二轮确认，test_non_integer_counts、test_fallback_snapshots 及 PG 行回读|

## 实现复核

wave_quality_reviewer 独立只读检查恢复工具与测试两个脚本。以下 SHA-256 对应相对初版 3460708 的两份脚本差异。两轮均为离线测试与模拟 CLI 反例，不代替容器、数据库或客户端演练。

- 第一轮 FAIL，`aae7b79049eff12e10e1f0a0a141331b8b4c07aa182e448368ef79b2aecce970`。23 项测试通过，另执行 164 组反例。70 组 OTA 反例未见绕过，降级快照核心检查通过。仍发现 REV-12 至 REV-14 所列的两项严重问题与两项类型问题。
- 第二轮 PASS，`baeb689a73ea3750c292d8aeecbd76a6cddcfa8bd16f44b0992204c4d920c728`。25 项测试通过，172 组独立反例全部符合预期。时钟与排空预算 18 组，回退状态和次数 12 组，计数与弹幕类型 53 组，快照缺席冲突 16 组，#89 OTA 回归 71 组，live 模式切换及复原 2 组。无遗留 Blocker、Major 或 Minor。

控制端要求 Python 3.9+。容器内读回依赖宿主只读挂载和 verify 阶段 Go 的 readProtectedOTA 复验，不能直接核实宿主文件属主和 O_NOFOLLOW。外部代码向 verify_pre_switch_drain 显式注入无时区的 now，可能触发 TypeError，CLI 使用带时区的 UTC 时间。_same_danmaku_fields 比对两侧类型和取值，并严格要求 is_spoiler 为布尔值，其他字段在两侧同时误用相同类型时仍需独立核对数据结构。

## 原批准版复核存档

> |阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
> |---|---|---|---|---|---|---|
> |调研|调研|units_research|54a3e25d0f01cbc337d8cf86e0ed144ec2499adcbece1cdd639aba68e979b8d8|对照 Compose 同步、拉取、持久配置和重建顺序，指出不同写者的锁并不重合。重放隔离样本与十项原测|尚未在真实渠道或恢复目标取证|通过|
> |范围|范围|units_scope|f28e02e4829ec69a3a8a78b2e5cb187b4106a0e06edc522dca67e1ccb3f4a98a|须独立许可，核目标身份、配置和客户端，只在安全时恢复，禁止把上级范围当作上线授权|特定历史镜像、原配置、兼容性和受控恢复主机仍需专项核对|通过|
> |方案|产品|channel_product|c634472a5a0035ac1e6bad009d33ebff02307e5710f4452311d592a8c4dba0f9|切换和安全复原均核准原入站状态，防止 GET 全绿而进度写入永久关闭。外部接管时不得自行开放|不得人为续期只约束恢复操作。正常用户重连仍按既有逻辑恢复 12 小时活跃期。受信入口和隔离条件待实测|通过|
> |方案|技术|channel_technical|c634472a5a0035ac1e6bad009d33ebff02307e5710f4452311d592a8c4dba0f9|第 17 至 24 行核实接收 ID 与 PG 主键、WebSocket 排空及房间的实际冻结快照。仅日历缓存命中或内存房间正常不足以切换|不得人为续期只约束恢复操作。正常用户重连仍按既有逻辑恢复 12 小时活跃期。受信入口和隔离条件待实测|通过|
> |方案|测试|channel_product|c634472a5a0035ac1e6bad009d33ebff02307e5710f4452311d592a8c4dba0f9|V-10.l 用隔离进度从版本 7 写后回读 8。V-10.m 以最后成员断线时快照失败和过期对照有效期内重连|不得人为续期只约束恢复操作。正常用户重连仍按既有逻辑恢复 12 小时活跃期。受信入口和隔离条件待实测|通过|
