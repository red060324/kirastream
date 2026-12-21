# 独立复核记录

Review: INDEPENDENT
Digest: f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6
Approval-Digest: f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6
独立基线: local_scope 仅据两次原话，清理现有及每次开发前确认已合入的本地分支，同步开发规范、Skill 和 Hook。保留未合入、状态不明及工作树占用的分支。不能推定可删远端或强删。待核实目标分支、合入判据、保护名单及触发入口。

|阶段|角色|审阅者|摘要|判断依据与反例|残余风险|结论|
|---|---|---|---|---|---|---|
|调研|调研|local_research|cf24ec4b52a439523f097ac392ccec9da9560bf00e3752289583040767fcef11|复跑 proof，同 SHA 新分支没有 PR 返回 ancestor，有开放 PR 则拒绝，核对 Hook 与两条占用记录|未联网复查 #47，未执行删除|通过|
|范围|范围|local_scope|f3b68d6941764cb257d669295116f8ac6c3862a8551c75f48dfad1ea0031d00e|对照原话逐项通过 I-1 至 I-4，旧分支均被工作树占用，祖先不足以判定|审阅工作区的表，摘要由门禁核对|通过|
|方案|产品|local_scope|f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6|对照原话和开发入口，确认变基或查证超时保留现场，无 PR 不自动删除|只核对用户结果|通过|
|方案|技术|local_research|f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6|核查工作树私有目录、删除前复查和旧 SHA 保护，变基漏判已补|外部并发仍需实测|通过|
|方案|测试|local_qa|f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6|复核 V-3.b 与 V-5.b，核实分离 HEAD 与当前任务超时保护|未运行实施测试|通过|

|编号|阶段|等级|位置|风险与反例|建议与验证|处理|依据与复核|
|---|---|---|---|---|---|---|---|
|REV-1|方案|Major|9ef61d70 计划第 4 步|另一工作树变基冲突，worktrees() 仅剩 main，原任务仍被占用|临时仓复现，检查 rebase-merge/head-name，新增 V-3.b|已复核|local_research 复查 f716d9ab 的操作标记和复查步骤|
|REV-2|方案|Major|9ef61d70 V-5|只覆盖当前 main 的查询失败，未防止从旧任务强行切走|新增 V-5.b 核对全部本地引用和现场|已复核|local_qa 复查 f716d9ab 的不切换和不删除断言|
