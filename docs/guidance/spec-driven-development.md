# 如何写一份可验收的变更

入口为[流程 Skill](../../.agents/skills/kirastream-spec-flow/SKILL.md)。只需 Git、Make 和 Python 3.9+，归档锁使用 POSIX flock。Windows 请用 WSL。仓库根目录先跑 `make agent-check`。它检查当前分支相对主干和工作树的变动，含只改任务的目录。首轮 PreInvocation 复用轻量检查，非阻塞，5 秒预算。无 Hook、无 Git、分离 HEAD 或超时，人工核对分支、主干、文档和用户授权。只读咨询直接回答。显式跳过仅适用本项。

## 从问题到草稿

1. 阅读[能力索引](../../specs/capabilities/README.md)、当前测试、受影响代码、历史决策。列出用户看见的现象、已知原因、假设、反证实验和证据边界。没有基线须先补录核实范围并提交，不能把已知缺陷写成应有行为。`git fetch origin main` 后从最新主干建分支。无关旧任务保持原状。
2. 无行为变化的样式、文案可 Fast，记录最小验证。局部行为 Lite 写 spec、tasks、test-plan。核心播放、持久数据、跨端契约与流程写入 Full 另写 plan、review 和交付时的 report。按可独立回退范围拆分。参考[模板](../reference/templates/)和[带断言的 Lite 案例](../../specs/20261219-spec-quality/lite-example.md)。
3. 在 `specs/changes/YYYYMMDD-短名/` 写增量，短名用英文小写、数字、连字符。头部在前 20 行，Base 为完整提交。表头按模板原文，首尾保留竖线，单元格内竖线写 `\|`。示例放代码围栏，注释放 HTML 注释。检查忽略示例和注释。每个变更的编号独立，任务按模板用空格隔开多个 AC。场景类型为正常、边界、失败、保留。测试级别为必测或可选。多断言拆子编号。
4. ADDED 仅针对新 ID。MODIFIED 写完整新行为。REMOVED 写明迁移或替代。重命名配对新增和移除，双向写明旧新 ID。旧场景原样保留，替代或退役则在正文单独写一行 `处置 playback.range-read#1 S-3 覆盖同一降级路径` 或 `处置 playback.range-read#1 退役 旧入口已下线`。编号按旧行为内的顺序。先看 diff，逐项确认处置是否合理。并行草稿触及同一行为时先合并需求或明确撤销一方。工具只能看见本地材料。
5. `make spec-check` 检查本分支所有候选，`make spec-check CHANGE=<id>` 定向检查。`make spec-diff CHANGE=<id>` 对比 Base、工作树和本地 origin/main，缺远端引用时回退 main。两者离线只读。旧单层目录只核对头部和附件。多个候选不默认选最新。Python 入口 `python3 -B .agents/scripts/spec_flow.py check` 读取同名环境变量，成功、内容问题、输入或环境错误依次退出 0、1、2。Make 将配方失败统一报告为 2。
6. 结构通过后执行 Skill 反例复核。Full 先填 SELF，独立审阅修订后的材料，将最新 Digest 和审阅结论写进 review.md。摘要覆盖 spec、plan、tasks 与测试设计，忽略状态、任务勾选和 Lite 实测附录。真实产品待决用 OPEN-编号，只在草稿允许，解决后改写为决策。用户能决定的才交给用户。普通消息附证据、取舍与路径并停下，无弹窗。咨询不改状态。明确批准后仅对应范围改 APPROVED。若改变范围，回到 DRAFT 重审。

## 验收和归档

按契约、领域、适配、界面顺序实现。遵守[验证指南](local-verification.md)和[验收 Skill](../../.agents/skills/kirastream-test-guard/SKILL.md)。每条必测各填一行 PASS 或 BLOCKED 与实测证据。Lite 可用 report.md 或在 test-plan.md 末尾添加 `## 实测结果`，下方从 Digest 行开始写结果表，无需五门。Full 独立报告保留五门。只有必做勾完、实测通过、无待决、审阅有效才写 IMPLEMENTED。任何工具都不能证明用户授权、审阅真实性或测试实际执行。

`make spec-archive CHANGE=<id>` 仅预览。核对能力原文、新文、保留场景和目的地，确认该项已获实施授权后，使用 `make spec-archive CHANGE=<id> APPLY=1 EXPECT=<完整预览指纹>`。它只处理指定变更，先在当前 Git 工作树私有目录加锁、复核、写恢复清单，再逐文件替换、最后移动材料到 specs/archive。相同参数重复执行只核对已归档凭据。能力更新与档案一起提 PR，合入后才是主干基准。无自动提交、推送、合并或发版。

遇锁占用等原操作结束。普通异常自动恢复。意外中断后在该工作树用 `git rev-parse --git-path spec-archive.pending` 定位清单，核对 name 和 preview，重跑原应用命令仅恢复或确认已完成，随后重新预览。发现人工修改会保留现场，先另存人工版本并比对清单的原文和目标版本，人工协调后再恢复。不要删除清单强行覆盖。多文件写入期间避免其他编辑器同时修改。主干推进、浅克隆或同 ID 分歧先补全历史、刷新基线并重审。回退可单独撤回流程 PR，保留历史文档。

用 `make test-agent-check test-lifecycle` 在临时仓库回归命令与 Hook。执行现有快速与全量验证。合并和发布分别按[发布手册](production-deploy.md)核对授权及 CI。
