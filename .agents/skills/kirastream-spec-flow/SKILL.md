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
|Lite 局部单端行为|三份材料、自审反例和明确批准|
|Full 播放或渲染管线、契约、跨端、迁移及持久写入流程|另有方案比较、独立复核及交付报告|

按能否独立验收、撤销和部署拆分。日期裁切可跟随导航，核心续播与服务日志分开。先查可答的问题，再列产品取舍、推荐项及代价。需求明确后刷新 main，建独立分支，保留已有工作。恢复任务先核对分支与授权。试写多份候选可在隔离仓库同分支预演，投产前逐份重设基线并复核。

## 2. 交稿前的退回条件

1. 用[模板](../../../docs/reference/templates/)在 `specs/changes/<id>/` 写完整增量。保留旧链接。明确证据、用户影响、非目标、依赖、方案取舍、失败退出与回退。标出未复现和未测部分。每个 AC 描述完整行为，配具体前提、触发、结果、必做任务和必测断言。每份含正常、边界或失败、保留行为。先读[日期案例](../../../specs/20261219-spec-quality/lite-example.md)。Lite 允许合并章节。
2. 运行 `make spec-check CHANGE=<id>` 和 `make spec-diff CHANGE=<id>`。逐项解决缺失与冲突。结构通过后，遮住实现建议，再试写一个满足文字却损害用户的实现。单纯“优化播放”无论重复多少次都退回。声称短段可播却丢掉剩余字节时，首段为 0 至 16383 时断言下一起点为 16384 并逐字节比较。日期可读仍可能丢圆角、缩字号或点击失效。分别验证外形、字号、触点。已有这些断言的小修不再强加架构章节。
3. Lite 正文写自审反例。Full 请未读对话的独立审阅者只读材料、仓库和脱敏证据。逐项回答现状依据、错误实现反例、老行为、最小替代和安全退出。给出位置、补测和处理。修订后复查并在 review.md 绑定最新 Digest。Full 仅自审写 SELF，仅供讨论，不得申请正式批准。不得伪造、代签或自动调用外部模型。
4. 核对工程边界。
   - **Cross-End Contract Ownership**: SQL schema, `docs/api/openapi.yaml`, `packages/shared-types`, Go DTOs, and Electron `preload.ts` types align cleanly.
   - **Resource Lifecycle**: Explicit TTL on every new Redis key (`0` is forbidden for undecided TTL); stream `pipeline` teardown on `HTTP 206` disconnect; WebGL texture/shader `dispose()` and `Web Worker` termination on unmount; Go WebSocket goroutine `Context` cancellation.
   - **Boundary Error Normalization**: Driver sentinels (`pgx.ErrNoRows`, `redis.Nil`) and raw third-party HTTP errors normalize inside `repository` / `provider` adapters.
   - **Compliance Purity**: Zero hardcoded pirated site URLs in repo; zero video hosting/proxying on the Go cloud server.

### 普通消息交稿后必须停下

列出 DRAFT、证据结论、改变与保护、未定产品项、文档链接，随后结束本轮。禁用弹窗、审批工具、默认选项和超时同意。不在等待中写实现。追问原因只解释，要求改稿仍为 DRAFT。只批准 A 就只改 A。明确批准对应范围且关键项已解决才写 APPROVED。范围变化回到 DRAFT，重审变更。明确撤销旧变更才标 SUPERSEDED。工具和审阅均不能授予用户许可。

## 3. Controlled Implementation

After approval:

1. Recheck the branch and the approved scope with `make agent-check`. Never commit feature work directly on `main`.
2. Implement strictly in **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** order using Conventional Commits (`feat(...)`, `fix(...)`, `test(...)`, `docs(...)`).
3. When touching cross-end contracts, activate `kirastream-contract-bridge`.
4. If scope, schema, or contract changes mid-flight, update the Spec first and obtain approval for the change before modifying affected code.
5. Never place `test-only` branches, temporary hardcoded mocks, `//nolint`, or `@ts-ignore` in production paths.

## 4. Verification & Evidence Handoff

1. Activate `kirastream-test-guard` (and `kirastream-media-bench` when touching streaming, danmaku, or WebGL player pipelines).
2. Run `make pre-merge` and confirm all `[PRE_MERGE]` tasks in `tasks.md` are checked off.
3. For **Full Specs**, generate `specs/changes/<id>/report.md` from `docs/reference/templates/report.md` with the 5-row Gate Evidence Table (`PASS` / `BLOCKED`). Any `BLOCKED` row blocks completion handoff.
4. For Android changes also run the JVM tests and both builds in the [verification guide](../../../docs/guidance/local-verification.md). Record actual outcomes per AC. Unverified required checks are `BLOCKED`. Never mark an unchecked task complete. Set `IMPLEMENTED` only after local requirements pass.
5. Recheck the per-assertion results and five Full gates. Preview `make spec-archive CHANGE=<id>`. Inspect the diff and use the printed fingerprint with `APPLY=1 EXPECT=<fingerprint>` only for this verified change. Include capability updates and archive together. Legacy work stays in place. Push the branch and open a PR against main with the Spec, evidence and remaining risks. Link `report.md` for Full. Record the current head and check workflow policy, PRE_MERGE and Android again after every push or release label change. Merge only on green CI with authorization. Respect existing scoped instructions including local-only work.
6. After merge check applicable deployment runs and health, then fetch main and fast-forward a clean local main. Only clean up this task's merged branches and worktrees when safe. Release only the explicitly authorized version. Never infer release authorization from Spec approval.

## 5. Release and branch handoff

- Follow the [runbook](../../../docs/guidance/production-deploy.md). Before opening a PR, decide whether it should ship. Use exactly one release policy label. Default to `release:skip` for internal work. Include plain Chinese bullet points under `## 用户更新说明` for user-facing changes, including those deferred to the next release.
- Check the version and code in the latest PR summary against the approved scope. If main advanced, refresh the preview before merging. Changing a label alone never authorizes publication. Do not push a manual tag or edit OTA settings.
- Wait for the main CI run including the reusable release job. Check ECS for backend changes. For a release run `make release-check` with the production API and Android build-tools. Report links and verification results. Retry the same main run for interrupted publication. Never republish an existing version.
- In a clean checkout update main by fast-forward. Run `make branch-check`, then preview `make branch-clean BRANCH=...`. Confirm the merged PR head and scope. Apply only with `APPLY=1 TIP=<full SHA>`. Use `WORKTREE=1` only for a clean disposable worktree. Verify remaining branches, remote refs and worktrees. Report any retained work. A clean git status alone does not establish cleanup.
