# 交接范围与核对任务

**当前状态为 DRAFT。** 只交接治理草案及独立复核。未获准实施或更新能力，勾选仅表示文档核对完成。站点恢复另行处理。本轮未启用任何治理操作。

- [ ] [PRE_MERGE] T-1 AC-1 按基线查能力索引、新旧规则、分支差异、Admin 全部文件和单测、调用链、存储、契约与三份编排，在调查与附件区分事实、推断和未知。
- [ ] [PRE_MERGE] T-2 AC-2 核对隔离、复用和停用选项，检查契约对齐、资源、接口和部署判断，以及无法安全回退时的保护条件。
- [ ] [PRE_MERGE] T-3 AC-3 核对验证设计的输入、预期、环境、停止和清理条件，将实测、历史观察和未执行的联调分开。
- [ ] [PRE_MERGE] T-4 AC-5 对照附件 D 第 7 项，检查单人、入口和服务权限条件，排除多人共用、现场人数已知和已经开放的推论。
- [ ] [PRE_MERGE] T-5 AC-6 对照附件 D 第 8 项，核对所有身份均关闭跨档案读取，后台文案、请求与缓存同步退出，保留具体档案回显和过滤的兼容要求。
- [ ] [PRE_MERGE] T-6 AC-7 对照附件 D 第 9 项，核对拒写、映射五字段、末次确认进度、双存储重载和回退、冲突恢复以及不自动复写的要求。
- [ ] [PRE_MERGE] T-7 AC-4 对照来源摘要、历史问题和实际差异，复查调研、两轮范围及同一版本的产品、技术与测试独立审阅。逐条记录处理。
- [ ] [PRE_MERGE] T-8 AC-4 核实原件完整及公开材料范围，检查差异预览和本地门禁，在本分支交接七份文档、待核实事项与复查入口，保持草稿状态。

## 如何接手

交接点是 `feat/admin-console` 上包含本目录七份材料的文档提交。上游同步后，使用有完整历史的副本，先根据提交记录确认分支和版本，避免依赖旧会话、私有备份或其他工作区。若此提交之后已有修订，先比较差异，不要覆盖后续工作。

1. 在仓库根目录运行 `make agent-check`、`git status --short --branch -u`（展开全部未跟踪文件）。对照 [Spec 头部](spec.md)的 Base、当前主干和 `git log -1 -- specs/changes/20261224-admin-console-governance`，确认所看的是同一组材料。再读 `AGENTS.md`、`ARCHITECTURE.md`、[能力索引](../../capabilities/README.md)与本地适用的流程。
2. 先查[三项设计](spec.md#改动边界与选择)、[来源与证据](research.md)、[核对记录](evidence/admin-baseline-audit.txt)、[复核处置](review.md)。未确认的工程选项仍留在[方案](plan.md)中。验证范围见[测试计划](test-plan.md)。本提交不含运行配置或任何访问资料。
3. 在 `feat/admin-console` 分支复跑下列只读检查（若在其他分支查看，`make spec-check` 需显式传 `CHANGE="$change"`），比较调研、范围和方案三份摘要。检查 `workflow` 新增候选分别落在 `rules` 目录的七个独立文件，现有播放和诊断规则保持原位。仅看预览，不写入能力文件。离线进度与并行检查只反映本地可见信息。

```sh
change=20261224-admin-console-governance
make project-status OFFLINE=1
make parallel-check OFFLINE=1
make spec-rules DOMAIN=workflow
make spec-rules RULE=playback.sync-conflict-recovery
make spec-rules RULE=diagnostics.api-request
make research-check CHANGE="$change"
make spec-review-check CHANGE="$change" STAGE=research
make spec-review-check CHANGE="$change" STAGE=scope
make spec-check CHANGE="$change"
make spec-diff CHANGE="$change"
make spec-review-check CHANGE="$change"
```

4. 依赖齐备时按[本地验证指南](../../../docs/guidance/local-verification.md)运行 `make test-quick` 和 `make pre-merge`，并可复跑下列基线定向检查对照附件 E（仅证明 `c7248c9796` 基线健康，不代表拟议治理行为已实现）。若脚本、规则、调用方或保护边界变化，先重查证据、更新草稿并重做受影响的独立评审。同名规则或并行方案冲突先协调，不强行归档。

```sh
npm run typecheck --workspace @kirastream/admin
npm run test --workspace @kirastream/admin
(cd services/api && go test -race -count=1 ./internal/transport ./internal/repository \
  -run '^(TestAccessLogPrivacyAndShortCircuits|TestAccessLogProgressConflict|TestAccessLogWebSockets|TestImageProxyHandler_AllowsBangumiPicAndRejectsUnsafePaths|TestImageProxyHandler_DiskCacheHitAndConditional304|TestImageProxyHandler_SingleflightCallerCancelIsolation|TestAiHandler_RecommendAndReindex|TestAppVersionContract|TestHealthHandler|TestSyncHandler_OptimisticLockCASAndFingerprints|TestAdminHandler_LockFreeACFilterHotReloadUnderConcurrency|TestSnapshots_RoundTripPersistence)$')
```
5. 仍缺 I-18 所列现场事实，真实浏览器、设备、持久存储及故障恢复未验证。相关调查需另有授权。下一步限于核实差异和补充获准证据。若要进入开发，先重新界定获准的产品范围、运行时验收和验证，再按流程独立评审并取得对应版本的明确批准。

本分支的文档提交不授予签署、推送、合入、发布或部署许可。
