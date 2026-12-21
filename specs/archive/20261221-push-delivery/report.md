# 推送交付实施记录

Digest: 9353071ec55651447df07d089f2f26ea66551d7af2c4a5ab5529d75ed1c015c5

## 验收口径变更

维护者在实施后批准精简验收。原评审稿与指纹保留，以下 PASS 按新口径判定，未改变发布、保护或授权行为。真实 GitHub 主链必须有运行证据。允许不同运行分开证明版本与首次推送，边界故障可通过本地回归、模拟 API 和远端配置核对。

未重复执行的组合包括固定基线首次推送、真实 fork、强推、独立重置后发布 major、混合路径远端故障、实际撤权，以及同一次故障中切换人工合入。未对正式环境实际发布或部署。

正式接入前验收使用独立 App、模拟 ECS 和测试签名。生产开关保持关闭，启用验证见 T-7。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|私有仓|首次推送 patch|首次推送 #10 自动建单、校验归档和说明、唯一 patch、三项检查通过，从 1.6.0 / 165 到 1.6.1 / 166。#1 另验 1.5.14 / 164|50739983516、50740104104、50723292870|PASS|
|V-2.a|私有仓|漏信号、重放及人工段|#11 第二次提交无信号，重放第一轮后仍只保留一单，头部和正文对应第二次提交，人工备注、空格和换行不变。关闭后重复对账仍关闭|50740161309 第 2 次、051982f|PASS|
|V-2.b|私有仓和临时 Git|人工、关闭、草稿、启用前静止分支等|#11 关闭不重开，#13 草稿转可审仍无改写。启用前分支与空差异用测试覆盖，异仓检查来源被拒|50740648259、test_ignored_branch_and_manual_states、test_foreign_repo|PASS|
|V-3.a|GitHub 私有隔离仓|全新签名分支仅合入|等待最终 CI 成功，机器人合并一次，删远端，三项主干检查和预检通过，release 未执行，未产生新版本或 ECS 部署|PR 3、主干运行 50724055139|PASS|
|V-4.a|临时 Git|错仓、换分支、无签名、伪造尾注|无签名、错仓、错分支、重放均遭拦截。管理员普通直推 GH006，远端核查管理员受限且禁止强推|test_signed_identity、GH006 与 main 保护配置|PASS|
|V-4.b|私有仓和模拟 API|逐项故障及来源|#4、#7 失败及恢复。模拟逐项缺失、重名、取消、未执行、失败、异仓或异工作流、冲突与旧尝试，核对失败作业 ID 和恢复后合入|test_required_jobs_block_merge_until_all_valid、test_wrong_workflow_same_checks、test_foreign_repo、test_conflict_then_restore_success、test_failure_includes_numeric_job_id、test_failed_new_attempt_blocks_previous_success|PASS|
|V-4.c|私有仓|候选协调器在载入时抛错、伪造 release.json、带命令文本的标题和环境访问|#16 的候选 CI 如预期失败。受信主干仍正常建单，命令替换符被过滤，未获授权。受保护环境拒绝且无步骤成功，最新版本不变。测试未读取任何凭据|50741061795、检查 156576631947|PASS|
|V-5.a|临时仓和模拟 API|正文、预览、标签、合并在途改头|模拟 409 后撤回旧提交授权。正文、双标签及同提交升版被拦，恢复需匹配当前预览。合入后改标签不能触发发布|test_head_change_during_merge_revokes_old_gate、test_same_head_policy_change_requires_fresh_validation、test_wrong_snapshot_and_modified_body、test_fail_closed、GitFixture 合入后改标测试|PASS|
|V-5.b|私有仓和模拟 API|同基线排队、响应丢失和版本变化|#6、#7 串行。模拟合并响应丢失只合一次。模拟前序发布未完成时等待，最终预览读取的 latest 从 v1.5.13 变为 v1.5.14 后拒绝授权并提示核对基线|test_pending_release_then_stale_preview、test_merge_timeout_after_success_rechecks_once、test_version_changes_at_final_preview|PASS|
|V-6.a|私有仓和临时 Git|独立版本基线、去重、测试签名包|从 1.5.13 / 163 独立生成 1.5.14、1.6.0、2.0.0 和 164，验证签名及篡改。#1、#9 验证真实测试发布|50726970553、#1、#9|PASS|
|V-6.b|临时 Git、模拟下载|前序说明超限、标签过旧、证书和校验和不符|说明在预览拒绝，其他三项在 OTA 输出前失败。未模拟线上写入|test_previous_and_version、test_remote_tag_must_resolve_to_approved_commit、ReleaseVerification|PASS|
|V-6.c|私有仓真实主干重跑，模拟检查负载及发布|PR 绿后逐项失败、取消并恢复|前三次发布未执行，接下来三次取消，第七次模拟发布执行一次。无发布凭据、标签或 Release|50729217813、50729255104 第 1 至 7 次|PASS|
|V-7.a|私有仓、模拟 OTA|发布后健康失败和原任务重跑|真实私有 Release，模拟 OTA 还原并重试，发布 ID、三个附件 ID、摘要和标签不变，未连接真实线上|50726628174 两次运行、Recovery|PASS|
|V-8.a|私有仓和模拟 API|混合改动、部署故障及修复|#18 缺许可拒签，授权后核对部署提交。#5、#7 验证故障和恢复。缺失和部分失败由模拟 API 验证|#5、#7、#18、test_mixed_deploy_missing_then_failed_after_publication|PASS|
|V-8.b|临时 Git 和隔离仓|Compose、工作流、移出 API|各路径无许可拒签，带许可合入并逐一核对模拟部署 SHA。差异不可读时拒签|test_deployment_paths_bind_both_sides_of_rename、test_unavailable_diff_rejects_signing、下表|PASS|
|V-8.c|私有仓首次接入|混入 API、Compose，移除后未设置开关与 off|两次混入均在预览处失败。只含流程的 PR 通过，主干两次均未执行预检与模拟部署，无部署记录|50729395961、50729480736、50729537445、50729664394|PASS|
|V-8.d|Colima 隔离容器|健康旧镜像与指定摘要|两个实例均 healthy，运行 ID 只匹配指定镜像。已销毁测试项目|kiraaccept1797825951，见下文|PASS|
|V-9.a|私有仓|仅合并、发布和重复完成|App 发出通知，维护者通知接口分别指向 #3 和 #9 成功评论，重复对账未再次通知|7901016331、7901426147、50727243026|PASS|
|V-10.a|私有仓和模拟 API|取消、故障、通知权限丢失|检查和部署故障实际留痕。模拟通知 403 后恢复只补发一次，取消和 OTA 恢复分开验证|#4、#5、#7、test_retry_notification_after_permission_restored、test_health_failure_restores_then_retries|PASS|
|V-11.a|临时 Git 和私有仓|草稿、审批、异常输入和无本地保护推送|本地回归通过，隔离仓直推被远端拒绝|make test-agent-check、GH006|PASS|
|V-11.b|私有仓|关闭与恢复|缺 App 密钥时创建令牌失败，保护不变。恢复不重发。隔离仓的受保护人工引导合入另行验证|50727333372、50727432794、kirastream-gate-lab-20261221 #2|PASS|
|V-12.a|私有仓|模拟部署持续失败、终止、指定修复、旧任务重放|两单等待，指定修复先合，旧任务预检失败且部署未执行，刷新基线后普通单合入；期间无 APK|#5、#6、#7、50725560840、50726038267、50726389928|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|批准摘要一致，五项行为及测试映射核对|PASS|
|合入任务|T-1 至 T-6 完成，正式启用单独核对|PASS|
|需求追踪|上述 22 条用例分别列出证据和缺口|PASS|
|合规与资源|合规扫描通过。三个生产环境限制 main，维护者决定保留原有 8 项仓库凭据，环境限制仅覆盖环境凭据。App 私钥只配置到受保护环境|PASS|
|验证执行|本地流程、生命周期、快速与全量门禁、actionlint 和隔离仓主链|PASS|

首次接入禁止生产发版和 ECS 部署。正式仓须另验仅合并任务。

## 私有 GitHub 验收

首轮使用 red060324/kirastream-delivery-check。以下实际观察补充本地测试，历史观察按当时口径记录，最终判定见上表。

- [PR 1](https://github.com/red060324/kirastream-delivery-check/pull/1) 最初无授权时即使三项成功，检查仍为 action_required。随后更新同单策略，App 自动合入。提交 730cfce 对应 [运行 50723510399](https://github.com/red060324/kirastream-delivery-check/actions/runs/50723510399)，测试标签 v1.5.14 指向它，附件三件及 V2、SHA-256 通过。OTA 只核验渲染。
- [PR 3](https://github.com/red060324/kirastream-delivery-check/pull/3) 从全新分支自动建单，合入提交 33a4693，收到机器人仅合并评论。远端只剩 main。通过维护者的通知 API 核对了 #1 和 #3 两条 mention。
- 上轮 checkout 与新分支到达时间交错，曾出现一次错误 Issue，下一轮自动恢复。后续在 #4 和 #6 更新协调器。没有使用正式密钥、公开应用或生产 ECS。

## 故障复测

- #4 运行 50724890763 的 PRE_MERGE 失败，授权检查返回 ACTION_REQUIRED。修正签名提交后，50725155773 通过，主干 50725292950 通过。
- #5 主干 780e75f 的模拟部署 50725560840 首次失败。普通单 #6 和修复单 #7 都出现前一单未完成提示。核对此前标签仍为 v1.5.14 后，终止 780e75f，唯一允许 0dba8d9 替代。50725980314 合入 #7，模拟部署 50726038267 通过。重跑旧任务第二次时 preflight 失败，部署 skipped。#6 更新到 897da18 后人工段与换行原样保留，合并为 8e72098。
- #7 的同秒运行 50725658040 比 50725657926 编号高却被并发策略取消。手工重跑原编号通过，#6 移除按 PR 取消的设置。主干一项通过、另一项等待时曾错误提示重跑，已增加回归，混合路径仍需复测。
- 本机 Compose 测试用例不连接 ECS。两个隔离容器禁用网络，先执行健康检查，再对照部署脚本比较 docker image inspect 的目标 Id 和 docker inspect 的运行 Image。mysql:8.4 代替旧镜像，redis:7.4 按摘要作为目标，分别拒绝和通过。
- #9 以 1.5.14 / 164 为前序，首次推送即自动生成归档和报告链接、中文说明及唯一 minor 标签。50726508172 通过，合入 a8d9460。私有仓 50726628174 第一次创建 1.6.0 / 165，运行临时文件和假健康端点的回滚测试后人为使发布作业失败。评论 7901388216 提示勿重发。第二次重跑原任务成功，评论 7901426147 指向 1.6.0。Release 490695047、三个附件 913950515、913950512、913950510 及各自的 SHA-256 全部未变。测试 APK 摘要 b0df049d56a49eb3c294cb21b1134bfb71fca486514f0dcc44a2ecb4529e3fa6。重复对账 50727243026 后成功评论仍仅一条。
- 50726970553 独立三组 GitHub runner 构建均通过，仅使用一次性测试签名。没有给三组分别创建新的 Release。模拟回滚和实际私有仓发布分开记录，不能据此声称生产可用。
- 50727333372 在 observe 模式移除 App 凭据后创建令牌失败，协调步骤 skipped。管理员保护、三项 Actions 检查和授权检查保持启用。恢复 App 后 50727432794 对账成功，仍是 Release 490695047 且只有一条成功评论。最终关闭隔离仓交付，核实无在途作业，删除环境中的 App 私钥副本。

## 主干失败与首次接入演练

使用独立私有仓 red060324/kirastream-gate-lab-20261221，不配置 App 或发布密钥。三项必需检查限定为 GitHub Actions，管理员也受保护。这组运行验证工作流依赖和开关，未运行正式签名与 ECS 部署。

- [PR 1](https://github.com/red060324/kirastream-gate-lab-20261221/pull/1) 通过后，主干 2d41292 使用候选 ci.yml 的 publish 条件和 needs，负载替换为故障注入和无写权限的标记步骤。[同一运行](https://github.com/red060324/kirastream-gate-lab-20261221/actions/runs/50729255104) 的 1 至 3 次分别使版本、PRE_MERGE 和 Android 失败。4 至 6 次等其余两项通过后取消运行，分别核对目标作业为 cancelled。第 7 次三项通过，模拟发布作业 156540213156 成功。未生成标签或 Release。
- [PR 2](https://github.com/red060324/kirastream-gate-lab-20261221/pull/2) 使用候选预览逻辑及部署预检条件，控制器文件用占位工作流表示。先后混入 API 和 Compose，日志均命中禁止夹带业务改动的断言。移除后合并为 2b9385a。[部署运行](https://github.com/red060324/kirastream-gate-lab-20261221/actions/runs/50729664394) 第一次没有配置 DELIVERY_MODE，第二次为 off，预检和部署各跳过两次，部署记录为空。


## 独立测试 App 复测

测试 App 6321949 仅安装到 kirastream-delivery-check，主干第四项保护指定该 App。正式 App 6320623 没有参与。

- [#10](https://github.com/red060324/kirastream-delivery-check/pull/10) 以 80d3216 首次推送，自动合并为 829835f。校验发布元数据的 SHA、版本和前序均正确，成功评论 7903297047。没有重置测试标签。
- [#11](https://github.com/red060324/kirastream-delivery-check/pull/11) 从 a228482 更新为 051982f，后者移除该分支信号工作流。验证没有第二次信号，重复投递旧信号和手动对账后，PR 数、正文提交号、用户说明标题各为一份。
- [#13](https://github.com/red060324/kirastream-delivery-check/pull/13) 为人工草稿。[#16](https://github.com/red060324/kirastream-delivery-check/pull/16) 的环境探针没有引用任何秘密，受保护环境在执行步骤前拒绝。两单均已核实关闭并清理远端分支。
- 哈基米起草的版本竞态用例经修订后，复现最终预览抛错前曾提前写入授权成功。现将成功检查移至最后预览之后，版本变化明确返回待处理。候选本地 93 条回归及全量门禁通过，此修订尚未在远端重复演练。

### 按路径核对 GitHub Actions

每项先验证缺部署许可时拒签，再签名推送。GitHub 实际执行部署预检，后续步骤在 runner 对比检出提交和事件 SHA，不连接生产 ECS。四次均保持测试版本 v1.6.1。

|改动|PR|合并提交|主干 CI|模拟部署|
|---|---|---|---|---|
|仅 API|#12|101f0ec|50740511029|50740511034|
|移出 API|#14|a107153|50740865316|50740865308|
|仅 Compose|#15|80d483a|50741162851|50741162817|
|仅部署工作流|#17|21dae0f|50741531696|50741531672|
|API 和 Android|#18|e4446f2|50741920903|50741920902|

在途换头和版本变化的修正只在本地验证。以上五项远端部署均使用隔离仓原控制器。
