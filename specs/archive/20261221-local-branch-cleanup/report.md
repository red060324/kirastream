# 交付记录

Digest: f716d9abff34000e327dda13b3c44e49d50556a3d996d1fb8099bb1ac58d72c6

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1|临时 Git 仓 + bare 远端 + 受控 gh|本地 main 落后，普通合并 feat/norm 与压缩合并 fix/sq，另含 main、release/keep 与标签 v1.5.14-test|新分支 feat/next-work 基于最新 origin/main 且无上游；两条任务分支被删并输出 PR #101/#102 与 SHA；main、release/keep、远端与标签无变化|.agents/scripts/test_local_branch_cleanup.py::test_v1_normal_and_squash_from_behind_main|PASS|
|V-2|临时 Git 仓 + bare 远端 + 受控 gh|停留在已合入的 fix/prev，依次测目标已存在、锁文件阻断切换、正常启动 feat/after-prev|前两项非零退出且 fix/prev 完好；成功时先输出已开始 feat/after-prev 再输出已清理 fix/prev|.agents/scripts/test_local_branch_cleanup.py::test_v2_switch_before_delete_and_failure_preserves_old|PASS|
|V-3.a|临时 Git 仓 + 独立工作树|依次布置脏文件、未跟踪文件、忽略文件 local.cfg 与主干冲突、rebase-merge、分离 HEAD、未合入 feat/wip、本地 main 领先、另一工作树占用 feat/occupied|危险现场全部拒切且文件内容完好；占用分支始终保留，移除工作树后下轮自动回收|.agents/scripts/test_local_branch_cleanup.py::test_v3a_dangerous_states_and_worktree_occupancy|PASS|
|V-3.b|临时 Git 仓 + 独立工作树|另一工作树对已合入 feat/rebased 变基冲突进入分离 HEAD，原分支 tip 不变|worktree list 不再列该分支时仍拒绝切换与删除，rebase-merge 现场完整；中止变基并移除工作树后允许清理|.agents/scripts/test_local_branch_cleanup.py::test_v3b_other_worktree_rebase_conflict_detached_head|PASS|
|V-4|临时 Git 仓 + bare 远端 + 受控 gh|12 条不合格分支（无 PR 祖先、仅关闭、开放、追加提交、重名多 PR、外仓 PR、非 main 目标、合入不在主干、远端同名仍在、符号引用、非 origin 上游、origin/develop 上游）混入 1 条合格 feat/valid-merged|仅 feat/valid-merged 被删除，其余 12 条（含符号引用及目标）全部保留且逐条给出原因|.agents/scripts/test_local_branch_cleanup.py::test_v4_evidence_matrix|PASS|
|V-5.a|临时 Git 仓 + bare 远端 + 错误注入|依次测错误 origin、fetch 失败、无 gh PATH、gh 第二页部分失败、gh 超时|错误 origin 与 fetch 失败均不建不删；干净 main 上 gh 缺失/分页失败/超时仍成功建新分支且不删除旧分支|.agents/scripts/test_local_branch_cleanup.py::test_v5a_error_injection_from_clean_main|PASS|
|V-5.b|临时 Git 仓 + bare 远端 + 超时注入|停留在干净且已合入的 fix/cur-timeout，主干刷新成功但当前分支 PR 查询超时|非零退出并提示无法确认当前任务，HEAD、全部本地分支、标签与远端零变化|.agents/scripts/test_local_branch_cleanup.py::test_v5b_current_task_query_timeout_preserves_everything|PASS|
|V-6|临时 Git 仓 + 多工作树并发|初检后分别改 tip、新增工作树、新开 PR、变更远端 main；另并发启动两个 task-start 再续开第三任务|四类变动对象均保留（主干变动中止整轮）；并发运行同一分支仅删除 1 次，锁释放后第三任务正常执行|.agents/scripts/test_local_branch_cleanup.py::test_v6_post_check_mutations_and_concurrency|PASS|
|V-7|临时 Git 仓 + trap gh + 仓库文档|核对规范/两份 Skill/Makefile；从 main、旧任务与静默分支分别跑 agent-check 和 Hook|所有文档与入口统一指向 make task-start；Hook 零网络调用、零引用写入、非阻塞|.agents/scripts/test_agent_check.py::test_v7_unified_task_start_entry_and_hook_safety|PASS|
|V-8|临时 Git 仓 + bare 远端 + 受控 gh|只读提问、续做任务、重复 Hook、agent-check，以及手工 branch-check、错 TIP 与对 TIP 的 branch-clean|问答/续做/Hook 零自动删除且非阻塞；错 TIP 被拒，正确 TIP 手工清理仍可用|.agents/scripts/test_agent_check.py::test_v8_readonly_resume_and_hook_nonblocking 与 test_local_branch_cleanup.py::test_v8_manual_branch_check_and_clean_preserved|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|make spec-diff CHANGE=20261221-local-branch-cleanup 核对 AC-1/AC-2 与 8 项场景完整对齐|PASS|
|合入任务|tasks.md 中 T-1 至 T-4 全部完成并逐项对应实现与回归测试|PASS|
|需求追踪|make spec-review-check CHANGE=20261221-local-branch-cleanup 与 make spec-check CHANGE=20261221-local-branch-cleanup 通过，Digest 与 Approval-Digest 一致|PASS|
|合规与资源|compliance_scan.sh 零违规；文件锁经 contextmanager 释放，无 test-only 生产分支或凭据输出|PASS|
|验证执行|make test-agent-check (47/47)、make test-lifecycle (73/73)、make test-quick、make pre-merge 全绿|PASS|

所有 10 项必测均在隔离临时 Git 仓库与受控 PR 响应中实测通过，未对正式仓库本地分支或远端执行破坏性操作。未测内容：在外部第三方 Git 客户端绕过 `kirastream-task-start.lock` 并发写同一引用的极端硬件级竞态（仍受 `git update-ref -d <ref> <old_sha>` 保护）。残余风险：若某工作树由非标准工具持有未知锁且未在 `git-dir` 产生标准标记，无法由脚本主动识别。回退方式：撤销本次分支提交即可回到纯人工 `make branch-check` / `make branch-clean` 流程；被清理分支可按终端记录的完整 SHA 重建引用（压缩合并后原本地提交受 Git GC 周期限制）。后续待维护者确认归档及推送/合并（含控制文件 `Makefile` 变更许可 `--control`）。
