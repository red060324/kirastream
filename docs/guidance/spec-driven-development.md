# 如何写一份可验收的变更

遵循[推送交付手册](push-delivery.md)。Spec 批准仅准入开发，交付许可单独绑定最终提交。草稿普通消息交稿后暂停。Hook 非阻塞，缺失时 make agent-check 核对，禁止自动签署。

入口为[流程 Skill](../../.agents/skills/kirastream-spec-flow/SKILL.md)。只需 Git、Make 和 Python 3.9+，归档锁使用 POSIX flock。Windows 请用 WSL。仓库根目录先跑 `make agent-check`。它检查当前分支相对主干和工作树的变动，含只改任务的目录。首轮 PreInvocation 复用轻量检查，非阻塞，5 秒预算。无 Hook、无 Git、分离 HEAD 或超时，人工核对分支、主干、文档和用户授权。只读咨询直接回答。显式跳过仅适用本项。

## 从问题到草稿

1. 阅读[能力索引](../../specs/capabilities/README.md)、当前测试、受影响代码、历史决策。列出用户看见的现象、已知原因、假设、反证实验和证据边界。没有基线须先补录核实范围并提交，不能把已知缺陷写成应有行为。明确开始新任务时运行 `make task-start BRANCH=<任务分支>`，自动刷新 `origin/main`、回收已合入且空闲的本地任务分支并创建新分支；只读问答与继续原任务不触发自动清理，未完成或被占用的分支保持原状。
2. 无行为变化的样式、文案可 Fast，记录最小验证。局部行为 Lite 写 spec、tasks、test-plan，涉及多个局部交互或复杂状态时在头部标 `Risk: elevated` 并附 review。核心播放、持久数据、跨端契约与流程写入 Full 先做调查，再写提案。另有 research、plan、review 和交付时的 report。按可独立回退范围拆分。参考[模板](../reference/templates/)和[带断言的 Lite 案例](../../specs/20261219-spec-quality/lite-example.md)。
3. 在 `specs/changes/YYYYMMDD-短名/` 写增量，短名用英文小写、数字、连字符。头部在前 20 行，Base 为完整提交。表头按模板原文，首尾保留竖线，单元格内竖线写 `\|`。示例放代码围栏，注释放 HTML 注释。检查忽略示例和注释。每个变更的编号独立，任务按模板用空格隔开多个 AC。场景类型为正常、边界、失败、保留。测试级别为必测或可选。多断言拆子编号。
4. ADDED 仅针对新 ID。MODIFIED 写完整新行为。REMOVED 写明迁移或替代。重命名配对新增和移除，双向写明旧新 ID。旧场景原样保留，替代或退役则在正文单独写一行 `处置 playback.range-read#1 S-3 覆盖同一降级路径` 或 `处置 playback.range-read#1 退役 旧入口已下线`。编号按旧行为内的顺序。先看 diff，逐项确认处置是否合理。并行草稿触及同一行为时先合并需求或明确撤销一方。工具只能看见本地材料。
5. `make spec-check` 检查本分支所有候选，`make spec-check CHANGE=<id>` 定向检查。`make spec-diff CHANGE=<id>` 对比 Base、工作树和本地 origin/main，缺远端引用时回退 main。两者离线只读。旧单层目录只核对头部和附件。多个候选不默认选最新。Python 入口 `python3 -B .agents/scripts/spec_flow.py check` 读取同名环境变量，成功、内容问题、输入或环境错误依次退出 0、1、2。Make 将配方失败统一报告为 2。
6. 结构通过后执行 Skill 反例复核。Full 先填 SELF，独立审阅修订后的材料，将最新 Digest 和审阅结论写进 review.md。摘要覆盖 spec、plan、tasks 与测试设计，忽略状态、任务勾选和 Lite 实测附录。真实产品待决用 OPEN-编号，只在草稿允许，解决后改写为决策。用户能决定的才交给用户。普通消息附证据、取舍与路径并停下，无弹窗。咨询不改状态。明确批准后仅对应范围改 APPROVED。若改变范围，回到 DRAFT 重审。

## 调查与独立复核

完整示例见本次[调查记录](../../specs/archive/20261219-research-review/research.md)、[两轮审阅与修订](../../specs/archive/20261219-research-review/review.md)和[验证记录](../../specs/archive/20261219-research-review/report.md)。示例为已有会话授权的流程升级。新草稿不得提前写批准摘要。

[调查方法](../../.agents/skills/kirastream-research/SKILL.md) · [评审分工和标准](../../.agents/skills/kirastream-spec-review/SKILL.md) · [调研模板](../reference/templates/research.md) · [复核模板](../reference/templates/review.md)

|时点|输入与检查|失败时|
|---|---|---|
|Full 正式提案之前|先只建 research.md 和必要的 evidence，执行 `make research-check CHANGE=<id>`|核对基线、证据位置与结论。关键假设未解则先补查|
|高风险、性能或架构调查后|独立调研评审，将 Research-Digest 写到 review.md 的调研行，执行 `make spec-review-check CHANGE=<id> STAGE=research`|只有作者自审或存在未结严重项时不定方案|
|Full 或复杂 Lite 完整材料齐备|同版产品、技术、测试复核，补最新角色行，执行 `make spec-review-check CHANGE=<id>`|正式交稿前必须补齐。spec-check 对 DRAFT 的审阅提醒不能替代严格检查|
|用户明确批准对应范围|头部记 `Approval-Digest: <实际批准版摘要>`，按范围修改 Status。重新检查，再实施|追问、沉默、其他任务授权均不算批准。实质改动返回草稿并重审|

### 定界后再写验收

[两轮输入与反例](../../.agents/skills/kirastream-spec-review/references/scope-review.md)。Full 在 research.md、Lite 在 spec.md 用来源表。U 编号记录用户目标、限制或对单项提议的确认，F 编号记录有出处的现状。不要把摘要写成引语。spec.md 的范围行用 I 编号，依据用空格分隔。用户确认列默认填“无”。

|类型|依据与准入|
|---|---|
|USER|只连目标 U，每个用户目标都应有落点|
|EXISTING|只连现状 F，核对所保留的行为|
|REQUIRED|直接连 USER 或 EXISTING 的 I，可补 Full 已验证的 R。写明删除导致的具体失败及更小替代|
|PROPOSAL|记录提议者。只有另列对应确认 U 且有原话出处才可纳入，每项单独确认，保留原分类|
|UNKNOWN|未证实，不直接交付。核实后按真实来源重审|

先写头部和两张表，执行 `make spec-review-check CHANGE=<id> STAGE=scope`。普通 Lite 自查，复杂 Lite 和 Full 在 review.md 前 20 行写 `独立基线: …` 和范围行，采用命令输出的 Scope-Digest 再复跑。该摘要涵盖来源、范围、独立基线文本（适用时）、关键元数据和 Full 调研版本。仅设计变动不影响范围摘要。首轮早于 AC，不要求方案文件。每个交付 I 都要出现在 AC 最后一列，多个以空格分隔。任务沿 AC、测试沿场景回溯，不在后续任务或可选测试另立范围。未决事项仅在讨论区保留，禁止进入交付表。旧 Format 2 在途 AC 需补末列和来源，已归档材料不改。

检查只核对结构、显式引用和版本。引文是否忠实、独立判断是否先回传、措辞是否偷换、必要性是否成立都需人工核对。原始材料缺失时只说明已知事实。不要请用户逐项否决并未提出的选项。

### 调研记录

research.md 前 20 行声明 Kind（bug、feature、performance、ui、architecture）、Risk（normal、high）、Branch 与完整 Base。高风险按实际影响分类，核心播放、迁移和发布安全属于 high。交叉问题选择主要类型并补充相关分析方法。调查在正式方案前独立存在，Hook 此时只提示 RESEARCH。Hook 不读取大附件或检查 Git 对象，不负责判定同意。缺少客户端 Hook 时按表手动执行。命令只读，必须明确指定 CHANGE。

- 证据编号 E-1 起。源码位置按仓库根写 `.agents/scripts/spec_format.py#L97-L108`，版本写 Base 或在其历史中的 7 至 40 位 Git 提交号，核对该提交的文件及行范围。实验与附件使用变更内的 `evidence/脱敏记录.txt`，填环境、输入和实际观察，不提交原始隐私数据。外部资料用具体 HTTPS 页面和版本或观察日期，脚本不联网，不验证网页真实性。独立读者复查相关性。
- 结论编号 R-1 起，引用多个证据用空格分开。已验证和高可信推断必须有证据。待验证假设、未知可写“无”，给出最短反证实验，影响决策选“是”时先补证或缩小承诺。性能无实测不得声称提升。调查与用户现场分别标注边界。
- 调研摘要覆盖 research.md 以及 evidence 目录的文件名和内容。方案摘要包含 Full 的调研摘要及四份设计文件。独立复核与用户批准记录放在摘要外，不能用更新摘要代替真实复核。调研材料变化会影响后续各轮。只改设计文件时独立调研结论可复用，必须复核受影响的方案。

### 评审记录

首轮完成后写 `Review: INDEPENDENT` 和调研行，暂不写正式方案摘要或模板占位行。普通风险没做首轮时可不写调研行，已有退回必须处理。正式轮在前 20 行加 `Digest: <方案摘要>`，表内每名独立审阅者记录同版摘要、核对位置、反例、未覆盖范围及结论“通过”或“退回”。兼任角色用空格分隔。主代理核实返回结果、记录处理，独立读者不改提案。只有 SELF 时只供讨论。

记录当前版角色结论。旧版发现和复查依据保留在意见表，勿混入当前角色表。REV-1 起逐项记录，阶段为调研、范围或方案。Blocker、Major 只有“已复核”或“独立驳回”可结案，必须写依据。Minor、Suggestion 还可填“采纳”“不采纳”“延期”并说明理由。空行会结束 Markdown 表，禁止把意见放在断表之后。无发现删去示例行，保留反例和残余风险。检查器不能证明读者身份、证据语义、意见没有被隐瞒或用户是否真的授权。

现有单层记录、已归档材料不强制重写。之前试写的新版 Full 活动提案应在继续推进前补调研与独立复核。原批准对应的内容有实质变更则重新确认，禁止机械补摘要。

## 规则查询与工具切换

从[能力索引](../../specs/capabilities/README.md)找到已登记的域。运行 `make spec-rules` 按 ID 查看现行规则，`DOMAIN=playback` 限定域，`RULE=playback.range-read` 单查正文、行号、场景、引用和来源。查已移除的 ID 仍可看到档案。旧文档未记录来源或实测时显示未知。凭据失配应回查档案和提交历史，禁止改写历史来消除提示。

- 旧规则仍在 `<域>/spec.md` 原位置维护。新 ID 的落点是 `<域>/rules/<行为>.md`，文件只含一项 `### 域.行为`、完整正文及场景。使用 UTF-8 普通文件，域、文件名和标题的大小写须一致。旧域入口和历史锚点保持原位，不生成逐条更新的共享索引。
- 在规则正文或场景中用完整 ID 引用另一个已登记域的能力。也可写 `[[playback.range-read]]` 显式标注引用。移除要在提案写明迁移或替代，逐项处置原场景，一并调整所有现行引用。遗漏或重复定义会阻止归档。重命名按已有新增与移除流程办理。
- `make spec-diff CHANGE=<id>` 按目标核对 Base、HEAD、索引、工作树、本地主干和本地竞争提案。无关规则的主干推进可重新预览，旧预览指纹随基线变化失效。不同 ID 的新增写入不同文件。同一旧文档内的并行修改仍可能需要人工合并。
- 首次启用时先暂停归档，等旧写进程退出并处理各树遗留日志。先在可信工具和所有读者部署双布局读取、锁和恢复逻辑，再允许新增独立文件。不得混用未升级写者。查询工具未适配或遇锁争用、未结日志、材料变化时，该树能力证据受限，不能用来判定无冲突。
- 合入前，`make spec-check` 同时复查本地新归档。在拥有完整历史的可信主干工具目录，用 `SPEC_BASE=<当前主干完整提交号> SPEC_HEAD=<候选完整提交号> python3 -B .agents/scripts/spec_flow.py verify` 直接复核两棵 Git 对象树及其共同起点。该步骤会检查规则位置、场景、写集和本次变更的回执，不检出候选，也不运行候选脚本。若仍是旧版主干工具，先完成读者升级。历史档案的原有缺口不会被当作新证据。

## 验收和归档

按契约、领域、适配、界面顺序实现。遵守[验证指南](local-verification.md)和[验收 Skill](../../.agents/skills/kirastream-test-guard/SKILL.md)。每条必测各填一行 PASS 或 BLOCKED 与实测证据。Lite 可用 report.md 或在 test-plan.md 末尾添加 `## 实测结果`，下方从 Digest 行开始写结果表，无需五门。Full 独立报告保留五门。只有必做勾完、实测通过、无待决、审阅有效才写 IMPLEMENTED。任何工具都不能证明用户授权、审阅真实性或测试实际执行。

`make spec-archive CHANGE=<id>` 仅预览。核对能力原文、新文、保留场景和目的地，确认该项已获实施授权后，使用 `make spec-archive CHANGE=<id> APPLY=1 EXPECT=<完整预览指纹>`。它只处理指定变更。检查、查询和预览在本树的 Git 管理目录上持共享锁，不创建锁文件。写入与恢复先取同一目录的排他锁，再取原文件锁。工具在落盘前复查材料、候选、基线、索引和目标，先同步工作树私有日志，随后按路径创建、替换或移除，最后写回执并将材料目录移入 specs/archive。相同参数重复执行只核对既有归档和终值。能力更新与档案一起提 PR，合入后才是主干基准。无自动提交、推送、合并或发版。

遇锁占用等原操作结束，目录锁不可用时改在支持 POSIX 目录 flock 的环境重试。意外中断后，在原工作树用 `git rev-parse --git-path spec-archive.pending` 定位私有日志。核对 name 和 preview，重跑原应用命令只做恢复。目录移动前反向还原内容、模式和存在性，移动后核对回执、档案和所有终值。恢复期间再次中断可用相同参数继续。旧版合法日志只允许已登记路径 `specs/capabilities/<域>/spec.md`。外改、链接、未知格式、路径异常时保留现场，另存人工版本并比对后再协调，禁止删除日志强行覆盖。目录锁只约束协作工具，归档期间避免编辑器和 Git 命令同时改写材料。

### 回退到旧布局

先关闭新写入并保留双读。没有独立文件且所有日志处理完毕时，可以恢复旧工具。有独立文件时，在包含待回退完整内容的**隔离副本**操作，先用 `make -s spec-rollback-preview > ../capabilities.patch` 将只读预览保存为补丁。预览按域还原，逐项比对 ID、完整正文、场景、引用和按 ID 关联的来源。先用 `git apply --check ../capabilities.patch` 和人工审查核对补丁，再在副本用 `git apply ../capabilities.patch` 演练。比较两次 `make spec-rules` 的结果，复核旧文档前缀、原锚点、深链、归档文件和凭据不变。回退不重写既有档案。需单独审定迁移和切回工具的顺序后才可正式执行。任何一项无法证明无损时保持双读，禁止直接删除 rules 目录。

用 `make test-agent-check test-lifecycle` 在临时仓库回归命令与 Hook。执行现有快速与全量验证。合并和发布分别按[发布手册](production-deploy.md)核对授权及 CI。
