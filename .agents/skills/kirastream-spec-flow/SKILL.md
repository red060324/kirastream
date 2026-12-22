---
name: kirastream-spec-flow
description: >-
  Use when researching, reviewing, changing or handing off KiraStream behavior,
  contracts, tooling, branches, or releases. Applies to read-only questions too.
---

# KiraStream Spec-Driven Workflow (`kirastream-spec-flow`)

## 1. 先看请求和基线

先识别只读意图，不刷新引用、建分支或触发写操作。再读仓库的 [AGENTS](../../../AGENTS.md)、[架构](../../../ARCHITECTURE.md) 与[指南](../../../docs/guidance/spec-driven-development.md)，在根目录运行 `make agent-check`。Hook 缺失或超时时照常手工核对。查 [能力索引](../../../specs/capabilities/README.md)、相关实现和测试。区分可复用行为、已知回归和未知项。历史提案只作线索。遇到分歧写出当前实际、已确认预期、可证伪实验。影响验收而未解的标 OPEN。

|意图|本轮结束条件|
|---|---|
|只问原因、比较或只读评审|用普通消息答复。无文件、状态、授权变化|
|Fast 纯文案或样式且无行为影响，或用户明确仅本次跳过|写清边界，最小验证。涉及状态或导航重新分档，不继承跳过|
|Lite 局部单端行为|普通 Lite 三份材料、自审反例和明确批准。复杂 Lite 加独立综合复核|
|Full 播放或渲染管线、契约、跨端、迁移及持久写入流程|先调查，再有方案比较、独立复核及交付报告|

按能否独立验收、撤销和部署拆分。日期裁切可跟随导航，核心续播与服务日志分开。先查可答的问题，再列产品取舍、推荐项及代价。需求明确开始新任务时，无论是否启用 Hook，统一在动手改业务文件前运行 `make task-start BRANCH=<任务分支>`，刷新 `origin/main`、自动核实并回收已合入且空闲的本地任务分支后建新分支，保留未完成和被占用工作。只读问答与继续原任务不触发自动清理。恢复任务先核对分支与授权。试写多份候选可在隔离仓库同分支预演，投产前逐份重设基线并复核。

## 2. 先调查，后写提案

1. 按 [kirastream-research](../kirastream-research/SKILL.md) 区分故障、新功能、性能、交互和架构。确认原始问题、可推翻的解释和证据边界。优先向用户说明现象、原因、可信程度、影响与建议。没有现场就不能替用户断定根因。
2. 普通 Lite 内联依据。复杂 Lite 在头部写 Risk: elevated，附 review.md。Full 先只写 research.md，核实附件与结论，跑 `make research-check CHANGE=<id>`。核心播放、迁移、发布安全等按 high 分档。high、performance、architecture 必须先按 [kirastream-spec-review](../kirastream-spec-review/SKILL.md) 另起无对话上下文的独立调研评审，再跑 `make spec-review-check CHANGE=<id> STAGE=research`。证据不足先补，不提前锁定方案。
3. 在设计前按[范围规则](../kirastream-spec-review/references/scope-review.md)写来源和范围表。普通 Lite 自查。复杂 Lite 和 Full 先启动无上下文独立读者，只发送原始要求与约束。保留第一份回信后才给候选，查漏项与额外行为。`make spec-review-check CHANGE=<id> STAGE=scope` 通过后再写 AC、计划、任务和测试。缺独立判断只能讨论。范围改变须重新对照。不要把每个实现细节交给用户选择。
4. 通过范围复核再补全 spec.md，聚焦用户问题、确认程度、预期操作、保留行为、交互和产品取舍。技术证据与备选细节分放 research.md、plan.md。先定测试再拆任务。只读讨论始终走第 1 节，不转入文件编写。

### 交稿前的退回条件

1. 用[模板](../../../docs/reference/templates/)在 `specs/changes/<id>/` 写完整增量。保留旧链接。明确证据、用户影响、非目标、依赖、方案取舍、失败退出与回退。标出未复现和未测部分。每个 AC 描述完整行为，配具体前提、触发、结果、必做任务和必测断言。每份含正常、边界或失败、保留行为。先读[日期案例](../../../specs/20261219-spec-quality/lite-example.md)。Lite 允许合并章节。
2. 运行 `make spec-check CHANGE=<id>` 和 `make spec-diff CHANGE=<id>`。逐项解决缺失与冲突。结构通过后，遮住实现建议，再试写一个满足文字却损害用户的实现。单纯“优化播放”无论重复多少次都退回。声称短段可播却丢掉剩余字节时，首段为 0 至 16383 时断言下一起点为 16384 并逐字节比较。日期可读仍可能丢圆角、缩字号或点击失效。分别验证外形、字号、触点。已有这些断言的小修不再强加架构章节。
3. Lite 正文写自审反例。Full 和复杂 Lite 按[独立评审 Skill](../kirastream-spec-review/SKILL.md)固定同版，按风险并行分派产品、技术、测试。主代理逐条核验、处理并提交修订版复核，重新运行 `make spec-review-check CHANGE=<id>`。Blocker 和 Major 未结清、独立评审缺失或旧摘要失效时只能讨论。不得把已审阅当作用户批准，也不得调用第三方模型。
4. 核对工程边界。
   - **Cross-End Contract Ownership**: SQL schema, `docs/api/openapi.yaml`, `packages/shared-types`, Go DTOs, and Electron `preload.ts` types align cleanly.
   - **Resource Lifecycle**: Explicit TTL on every new Redis key (`0` is forbidden for undecided TTL); stream `pipeline` teardown on `HTTP 206` disconnect; WebGL texture/shader `dispose()` and `Web Worker` termination on unmount; Go WebSocket goroutine `Context` cancellation.
   - **Boundary Error Normalization**: Driver sentinels (`pgx.ErrNoRows`, `redis.Nil`) and raw third-party HTTP errors normalize inside `repository` / `provider` adapters.

### 普通消息交稿后必须停下

列出 DRAFT、证据结论、改变与保护、未定产品项、文档链接，随后结束本轮。禁用弹窗、审批工具、默认选项和超时同意。不在等待中写实现。追问原因只解释，要求改稿仍为 DRAFT。只批准 A 就只改 A。明确批准对应范围且关键项已解决才写 APPROVED。Full 和复杂 Lite 将用户实际批准版本的 Digest 记在 review.md 头部的 Approval-Digest，核对会话原文，禁止只改摘要。范围变化回到 DRAFT，重审变更。明确撤销旧变更才标 SUPERSEDED。工具和审阅均不能授予用户许可。

## 3. Controlled Implementation

After approval:

1. Recheck the branch and approved scope with `make agent-check`, `make spec-check CHANGE=<id>` and the actual approval message. Never commit feature work directly on `main`.
2. Implement strictly in **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** order using Conventional Commits (`feat(...)`, `fix(...)`, `test(...)`, `docs(...)`).
3. When designing or modifying KMP modules, domain models, multi-platform ports/adapters, or client shell wiring, activate `kirastream-kmp-architecture`. When touching cross-end contracts, activate `kirastream-contract-bridge`.
4. If scope, schema, or contract changes mid-flight, update the Spec first and obtain approval for the change before modifying affected code.
5. Never place `test-only` branches, temporary hardcoded mocks, `//nolint`, or `@ts-ignore` in production paths.

## 4. Verification & Evidence Handoff

1. Activate `kirastream-test-guard` (and `kirastream-media-bench` when touching streaming, danmaku, or WebGL player pipelines).
2. Run `make pre-merge` and confirm all `[PRE_MERGE]` tasks in `tasks.md` are checked off.
3. For **Full Specs**, generate `specs/changes/<id>/report.md` from `docs/reference/templates/report.md` with the 5-row Gate Evidence Table (`PASS` / `BLOCKED`). Any `BLOCKED` row blocks completion handoff.
4. For Android changes also run the JVM tests and both builds in the [verification guide](../../../docs/guidance/local-verification.md). Record actual outcomes per AC. Unverified required checks are `BLOCKED`. Never mark an unchecked task complete. Set `IMPLEMENTED` only after local requirements pass.
5. Recheck the per-assertion results and five Full gates. Preview `make spec-archive CHANGE=<id>`. Inspect the diff and use the printed fingerprint with `APPLY=1 EXPECT=<fingerprint>` only for this verified change. Include capability updates and archive together. Legacy work stays in place. 按[推送交付手册](../../../docs/guidance/push-delivery.md)核对启用状态。授权归档和交付必须分开。用户只要求写草稿就停止。若已启用，最终提交前核对合并、部署、控制文件和发布版本许可，签署后推送。普通推送只建单检查，不重复创建 PR。没有启用时按既有人工流程执行授权范围内的步骤。

## 5. Release and branch handoff

- 自动交付依赖受信签名和当前主干。更改标签不能授予许可。说明取已确认的公开材料，核对中文说明、测试结果和版本。release:skip 不会阻止 ECS。
- 开发机可离线。仅在用户要求跟踪或核实交付时查询 PR、主干、发布和线上结果。失败按手册区分重试和替代任务，绝不重复发布。禁止从 Spec 批准推导上线许可。
- 正常交付推送后无需每次手工清分支，下次开始新任务时由 `make task-start BRANCH=<任务分支>` 自动核实并回收已合入的空闲本地任务分支。
- 若需手工核对、预览或回收一次性临时工作树：In a clean checkout update main by fast-forward. Run `make branch-check`, then preview `make branch-clean BRANCH=...`. Confirm the merged PR head and scope. Apply only with `APPLY=1 TIP=<full SHA>`. Use `WORKTREE=1` only for a clean disposable worktree. Verify remaining branches, remote refs and worktrees. Report any retained work. A clean git status alone does not establish cleanup.
