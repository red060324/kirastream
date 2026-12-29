# 能力规则文件实施与验证

Digest: 006c9dc74e0561bba147a1aa5f6ef3fbf9548c68cb9ccd7e708d7fd4a4f6dd22

## 2026-12-29 独立交付复验

本次以 #87 合入后的 `062472e8` 为基线。归档前共有 115 条现行规则，44 份历史档案。与上一轮相比，新加入的是进度总览的 5 条规则和 1 份档案。原有域文档及历史档案不迁移。独立分支仅接入规则处理和复核工具，不包含其他单元的工作流、发布或部署改动。

复审在临时 Git 仓中复现了四类问题。新增回归与下表中的必测对应，范围和设计保持不变。

- V-1.a 用 `ArchiveProof.test_inline_result_locations_keep_original_lines` 覆盖 LF 与 CRLF，按原文件行号定位 Lite 内联实测。
- V-4.a 和 V-6.b 用 `Rules.test_index_only_collision_across_layouts`、`test_index_duplicate_of_legacy_target_and_new_consumer` 检查只在索引中出现的同名规则、域入口删除、反向引用及无关改动。
- V-5.b 用 `Rules.test_sentence_end_reference_prevents_dangling_migration` 对照英文句末点和多段文件名。
- V-5.a 和 V-6.b 用 [ArchiveProof](../../../.agents/scripts/test_spec_verify.py) 的 `test_cannot_drop_retired_scene_or_scope_with_reissued_receipt`、`test_full_review_is_more_than_matching_digests` 核对重出回执后的旧场景处置、范围、独立基线和评审结论。

2026-12-29 在 macOS 独立工作树通过 84 项流程测试、109 项交付与生命周期测试、41 项进度查询测试，以及 `make test-quick pre-merge`、`actionlint` 和分阶段规格检查。最后补入域入口删除的反例后，单独复跑 13 项规则回归全部通过。调研、范围和方案的独立复核对应[本版评审](review.md)。

在 19 个已登记工作树逐个核对新旧锁和待恢复日志，均未见占用或未结写入。冻结已复审的脚本另存于隔离工具目录。完整历史的隔离副本按预览指纹归档，新增 3 份独立文件。用 `make -s spec-rollback-preview` 生成补丁，再在第二个隔离副本执行 `git apply --check` 和 `git apply`。回退前后 118 条规则的正文、引用和场景相同，域入口原文前缀及 375 个档案文件字节保持不变。`062472e8` 的旧读取器复核 118 条定义全部相同。回退仅在副本执行。继续开发的旧工作树在归档前须先更新读取与恢复工具。

## 2026-12-28 原始实测

以下保留原分支在 `c56ad2f85` 上的测试范围、工作树状态和当时的计数。2026-12-28 在 macOS、Python 3.9.6、Git 2.50.1 上验证。归档、进程终止、恢复、合并和回退均在自建临时 Git 仓内执行。当前仓库只读对照工作树与 HEAD，110 条现行规则的内容、场景和位置一致。

下表的 Rules、Recovery、Changes 分别指 [规则回归](../../../.agents/scripts/test_spec_rules.py)、[事务回归](../../../.agents/scripts/test_spec_archive.py) 和 [原有流程回归](../../../.agents/scripts/test_spec_flow.py) 中的测试类。查询兼容试验在独立的 `chore/project-workspace-overview` 分支完成，使用该分支的 `test_project_boundaries.py`，本变更不依赖查询工具。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|临时 Git 仓|旧域、独立文件、导航引用、草稿和历史|按 ID 与按域查看同一段落，显示位置、双向引用、AC、场景、测试和回执。无来源显示未知，修改报告后提示凭据失配|Rules.test_lookup_domain_id_cross_reference_and_receipt|PASS|
|V-1.b|临时多工作树及独立命令|已提交独立规则、主干前移、工作区删除与同 ID 草稿|组合版分别指出提供方和主干关联。旧工具保留路径及读者受限提示。无查询模块时对象与工作树读取仍可独立运行|Boundaries.test_split_main_local_delete_and_active_intent、Rules.test_blob_adapter_committed_working_deletion_and_intent|PASS|
|V-2.a|临时 Git 仓及目录读取计数|重复、双标题、域和路径错配、大小写、空文件、异常编码、链接、不可读文件、管道和可执行文件|检查、差异和应用拒绝，双定义同时报告两个位置。链接目录越界读取 0，外部文件和能力目标写入 0|Rules.test_malformed_catalog_aborts_every_consumer、Boundaries.test_capability_alias_and_mode_are_not_rule_evidence|PASS|
|V-3.a|真实历史对象和临时分支|同起点 3 条与 6 条并行新增|旧布局产生 1 块冲突。新布局两边能力路径交集 0，双向合并整树相同，9 条新增各有一份定义，共 27 个场景，归档复核通过|[历史对照](evidence/baseline.txt)、Rules.test_three_and_six_two_orders|PASS|
|V-4.a|临时完整历史|同键新增、改对删、文件迁移、暂存改写后还原工作区、无关主干推进|冲突指出具体 ID。无关变更可预览，旧指纹不能复用。两个不同旧段落先后归档后写入链可核对|Rules.test_same_id_and_unrelated_main_advance、test_staged_unstaged_renamed_and_changed_main、test_two_confirmed_archives_on_distinct_legacy_paragraphs|PASS|
|V-5.a|临时 Git 仓|带 CRLF、多段落和行末空格的旧文档，独立文件修改和移除|缺少处置被拒。原位置修改后未改段落和档案逐字节一致，仅移除目标文件，原 ID 仍能查到 REMOVED 和档案|Rules.test_existing_positions_and_incoming_references|PASS|
|V-5.b|临时跨域目录|导航仍引用待删的 play.old，随后改为 play.new|遗漏时预览和应用均停止，全树文件摘要不变。迁移后新目标唯一，导航引用可解析，旧来源保留|Rules.test_existing_positions_and_incoming_references|PASS|
|V-6.a|真实子进程退出|原 10 个事务步骤，另在 12 个准备与发布边界退出，恢复时再中断文件还原和暂存清理|发布日志前工作树不变。目录提交前按原指纹恢复字节、模式及原本不存在的路径，提交后只确认终值。重复恢复收敛，空文件与缺失可区分，未留下规则目录内的临时文件|Recovery.test_crash_matrix_and_second_interruption、test_syscall_boundaries_before_and_after_publication、test_syscall_boundaries_during_rollback、test_empty_file_absence_and_unclaimed_receipt|PASS|
|V-6.b|临时 Lite 与 Full 仓|修改材料、批准摘要、模式、存在性、回执、终值或加入竞争提案|旧预览和失配回执被拒，未创建假档案。受信对象复核拒绝重复、改写或过期证据|Recovery.test_fingerprint_binds_existence_evidence_mode_and_competitors、test_commit_only_when_receipt_and_all_finals_match、Changes.test_full_and_mixed_delta、Rules.test_trusted_reader_rejects_stale_receipt_duplicate_and_late_edit|PASS|
|V-6.c|并行 Git 子进程及组合查询|新文件出现、旧文件尚未移除时暂停，再终止写者|检查、diff、规则定位、回退预览及第二写者均停止。查询标出受限并排除已提交与本地的规则判断，恢复后仅见原规则|Recovery.test_mid_write_and_pending_reject_other_consumers、Boundaries.test_single_tree_archive_snapshot、test_pending_on_committed_rules_and_drafts|PASS|
|V-7.a|临时仓、升级前 c56ad2f85 读取器|旧日志、外改、链接替换和隔离副本回退|合法旧日志恢复。外改时保留文件和日志。回退补丁可检查并应用，旧读者读到全部 6 条正文和场景，引用与新增规则来源一致|Recovery.test_foreign_content_and_symlinks_remain_untouched、Rules.test_read_only_rollback_round_trip、下方回退复查|PASS|
|V-7.b|目录 flock 与独立写进程|共享锁读旧文件后启动同时更新两项的写事务|排他申请失败，两次读取均为原值。索引字节、修改时间和 Git 目录清单不变。释放后完整写入，旧写者占用原锁时查询受限|Recovery.test_reader_first_no_lock_or_index_writes、test_draining_old_writer_blocks_shared_reads|PASS|
|V-7.c|临时仓及互斥不可用故障注入|合法 spec.md、specXmd、大小写别名、目录越界、未知日志版本、ENOTSUP|仅合法旧路径恢复。其余保留现场，拒绝继续。查询未创建锁文件|Recovery.test_original_legacy_journal_and_invalid_paths、test_unknown_version_suspicious_path_and_unsupported_directory_lock|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|核对批准摘要、spec-check、spec-review-check 与 spec-diff。AC-1 至 AC-3 均指向独立规则文件，旧域文档和历史档案保持原位|PASS|
|合入任务|T-1 至 T-4 完成。双布局定位、投影、归档恢复、受信复核及回退指引均有对应实测|PASS|
|需求追踪|7 个场景对应上表 13 项必测。保留历史链接、原场景处置、审批和竞争核对，未引入批量迁移|PASS|
|合规与资源|合规扫描零违规。读锁不建文件，写锁按目录再文件取得，异常和进程退出均释放。测试持有真实锁并对比文件、索引及外部路径|PASS|
|验证执行|make test-agent-check test-lifecycle、make test-quick、make pre-merge 均通过。独立查询和组合工具最终分别通过 41 项。macOS 和 Linux 各跑 78 项流程回归、250 项生命周期回归。临时仓另做新旧读者回退对照|PASS|

## 六份实际提案的并行试合

用进度总览与本轮五份提案的 22 个真实编号做了[同基线双版本复验](checks/parallel-previews.txt)。对旧工具生成的能力文件，15 对均有冲突。新工具保留 5 条老规则的位置，17 条新增规则各自独立。三对仍同时改一份旧文件，但改动位置不同。15 对均可自动试合。此结果仅覆盖能力内容。

进度工具与本工作树共同修改的 Makefile 和本地验证手册也可三方试合。合成临时 Git 仓后，两条离线查询、41 项查询回归和全仓 Windows 二进制扫描均通过，工作区保持干净。未执行真实分支合并或归档。

## V-6.a 中断复查

独立复核先在临时仓复现四次恢复失败。刚建好目录即退出时，原日志还没有目录身份。日志、能力文件或回执建立硬链接后即退出时，同一文件仍有两个链接。四次重跑原命令都以 2 退出。

[归档事务](../../../.agents/scripts/spec_archive.py)现在先在本工作树的 [Git 管理目录](../../../.agents/scripts/spec_staging.py) 准备目标、反向恢复副本和新目录。私有日志 v3 登记身份后才能公开移动，回执沿用 v2。新增文件和目录要求同一文件系统支持无覆盖原子改名，不支持时停止。尚未发布日志的准备阶段可用相同参数重试。已发布日志时，重跑原命令只恢复或核实本次结果。

运行 `python3 -B .agents/scripts/test_spec_archive.py -v` 复查。除表中断点外，`test_no_clobber_and_unclaimed_directories` 和 `test_no_partial_rollback_on_missing_or_replaced_backup` 验证未知目录、硬链接、备用副本缺失或被替换时不提前还原其他文件。`test_v2_restore_interrupted_during_private_preparation` 验证旧日志恢复时连续退出两次，第三次还原原文。另在临时链接工作树的首项新增后退出，只有该树的管理目录留下待恢复日志。按原指纹恢复后，日志和暂存均清空，主工作树保持原样。

Ubuntu 24.04.4 ARM64 隔离副本使用 Python 3.12.3、Git 2.43.0 和 umask 0002 复跑 `make test-agent-check`，78 项全部通过，其中归档测试 15 项用时 11.757 秒。macOS 另用 umask 0002 和 0077 验证同内容、同权限的文件替换，均因身份变化被拒绝。

macOS 还用 `Recovery.prepare()` 的五项写集做了单独的同步点复查。每轮在临时子进程中让第 N 次 `os.fsync` 正常返回后立即以 86 退出，从第一次同步遍历到目录提交后的第一次同步。日志发布前的 22 次退出均保留初始内容并可重新准备，发布后的 18 次退出均可按原指纹恢复或确认完成，最终没有残留待恢复日志或暂存文件。

## 回退复查和交付边界

在测试用的 play 与 nav 两域生成三个独立文件，运行 `make -s spec-rollback-preview`，将原始字节补丁传给隔离副本的 `git apply --check` 和 `git apply`。再取基线 c56ad2f85 的五个 spec 脚本到临时目录，用原有 `sections` 对还原后的域文件逐段比对。六项 ID、正文和场景相同，原档案没有改写。正式回退顺序见[操作指南](../../../docs/guidance/spec-driven-development.md#回退到旧布局)。

同一旧文档中的两处修改仍可能需要人工合并。43 份存量档案中，`20261221-push-delivery` 的原回执与现存材料不符，查询明确提示失配，未改写该档案。此次复核以本次新增或改变的档案为准。仓外深链与不遵循互斥的编辑器无法由本地锁覆盖。进程中断实测不代表硬件掉电或所有文件系统的持久性验证。

正式切换前须先排空旧写者、处理各树未结日志，并启用受信主干的读者和复核工具。2026-12-28 的原始实测止于隔离副本，未执行真实归档、主干合入、生产部署或发布。
