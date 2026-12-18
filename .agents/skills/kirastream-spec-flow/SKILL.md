---
name: kirastream-spec-flow
description: >-
  Primary Spec-Driven Development (SDD) workflow controller for KiraStream.
  Use for any new milestone phase, feature request, cross-stack behavior change,
  storage addition, or refactoring in the KiraStream repository. Enforces Fast/Lite/Full
  tiering, upfront clarification, human spec approval gates, contract-first implementation,
  and evidence-mapped handoff reports.
---

# KiraStream Spec-Driven Workflow (`kirastream-spec-flow`)

## 1. Intake & Triage

Run `make agent-check` on entry and after switching tasks or branches. Read the
[check guide](../../../docs/guidance/spec-driven-development.md) for output and
fallbacks. The shared checker and optional PreInvocation reminder provide advice.
Always verify the actual user approval and scope yourself. Research, questions and
requirements discussion need neither a new branch nor a Spec.

1. Read `AGENTS.md`, `ARCHITECTURE.md`, and `docs/guidance/spec-driven-development.md` from the repository root.
2. Inspect relevant neighboring code and active specs under `specs/`. Classify existing code patterns as **reusable standard**, **tech debt**, or **uncertain** (never blindly copy tech debt).
3. Run focused clarification rounds (at most 3 concise questions per round) until scope, non-goals, edge/degraded behavior, and acceptance criteria are unambiguous.
4. Select the execution tier and state why:
   - **Fast Path**: Pure UI styling, copy tweak, or narrow local fix with zero public contract, schema, or product behavior impact (or explicit user request to skip spec).
   - **Lite Spec**: Single-end localized feature (`spec.md`, `tasks.md`, `test-plan.md`).
   - **Full Spec**: Cross-end feature, milestone phase, new DB table / Redis key, OpenAPI / WebSocket / Electron IPC contract change, or WebGL/stream pipeline change (`spec.md`, `plan.md`, `tasks.md`, `test-plan.md`, plus final `report.md`).

Once scope is clear, fetch main and create the appropriate independent branch
from the updated base **before drafting**. Preserve unrelated work in a separate
worktree. When resuming, verify the existing branch and Spec instead of recreating
them. Fast Path applies only to the current change. Never inherit a skip or
approval from another task.

## 2. Spec & Architecture Gate (Human Stop Gate)

For `Lite` or `Full` work:

1. Create one authoritative directory `specs/YYYYMMDD-<feature-name>/` using templates from `docs/reference/templates/`. Record `Branch`, `Tier` and `DRAFT`. On approval, mark any replaced spec `SUPERSEDED`.
2. In `plan.md` (or `spec.md` for Lite), verify all four KiraStream architectural invariants against `docs/reference/engineering-standards.md`:
   - **Cross-End Contract Ownership**: SQL schema, `docs/api/openapi.yaml`, `packages/shared-types`, Go DTOs, and Electron `preload.ts` types align cleanly.
   - **Resource Lifecycle**: Explicit TTL on every new Redis key (`0` is forbidden for undecided TTL); stream `pipeline` teardown on `HTTP 206` disconnect; WebGL texture/shader `dispose()` and `Web Worker` termination on unmount; Go WebSocket goroutine `Context` cancellation.
   - **Boundary Error Normalization**: Driver sentinels (`pgx.ErrNoRows`, `redis.Nil`) and raw third-party HTTP errors normalize inside `repository` / `provider` adapters.
   - **Compliance Purity**: Zero hardcoded pirated site URLs in repo; zero video hosting/proxying on the Go cloud server.
3. Classify every task in `tasks.md` as `[PRE_MERGE]` or `[FOLLOW_UP]`.
4. **Pre-Approval Spec Quality Gate** (self-check before showing `DRAFT` to user, grounded in ISO/IEEE 29148, Google Design Docs, and BDD/RTM):
   - **Code-Grounded**: References real affected files/contracts and explicitly separates reusable patterns from existing tech debt.
   - **Explicit Boundaries**: Defines concrete `Non-Goals` and at least one failure/degraded path (network timeout, empty data, concurrency/reconnect).
   - **Verifiable AC (No Fluff)**: Every `AC-N` states a deterministic trigger -> observable result (no vague adjectives like "faster", "smoother", "handle properly").
   - **AC <-> Test Plan Traceability**: Every `AC-N` in `spec.md` maps to at least one concrete test case in `test-plan.md`.
   - **Invariant & Approval Check**: All 4 architectural invariants above are verified, and `Status` remains `DRAFT` until explicit user approval.
5. **STOP before editing production code** and present the spec artifacts for explicit user approval (update `Status` to `APPROVED` only after user confirms).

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
3. For **Full Specs**, generate `specs/YYYYMMDD-<feature-name>/report.md` from `docs/reference/templates/report.md` with the 5-row Gate Evidence Table (`PASS` / `BLOCKED`). Any `BLOCKED` row blocks completion handoff.
4. For Android changes also run the JVM tests and both builds in the [verification guide](../../../docs/guidance/local-verification.md). Record actual outcomes per AC. Unverified required checks are `BLOCKED`. Never mark an unchecked task complete. Set `IMPLEMENTED` only after local requirements pass.
5. Push the branch and open a PR against main with the Spec, evidence and remaining risks. Link `report.md` for Full. Record the current head and check workflow policy, PRE_MERGE and Android again after every push or release label change. Merge only on green CI with authorization. Respect existing scoped instructions including local-only work.
6. After merge check applicable deployment runs and health, then fetch main and fast-forward a clean local main. Only clean up this task's merged branches and worktrees when safe. Release only the explicitly authorized version. Never infer release authorization from Spec approval.

## 5. Release and branch handoff

- Follow the [runbook](../../../docs/guidance/production-deploy.md). Before opening a PR, decide whether it should ship. Use exactly one release policy label. Default to `release:skip` for internal work. Include plain Chinese bullet points under `## 用户更新说明` for user-facing changes, including those deferred to the next release.
- Check the version and code in the latest PR summary against the approved scope. If main advanced, refresh the preview before merging. Changing a label alone never authorizes publication. Do not push a manual tag or edit OTA settings.
- Wait for the main CI run including the reusable release job. Check ECS for backend changes. For a release run `make release-check` with the production API and Android build-tools. Report links and verification results. Retry the same main run for interrupted publication. Never republish an existing version.
- In a clean checkout update main by fast-forward. Run `make branch-check`, then preview `make branch-clean BRANCH=...`. Confirm the merged PR head and scope. Apply only with `APPLY=1 TIP=<full SHA>`. Use `WORKTREE=1` only for a clean disposable worktree. Verify remaining branches, remote refs and worktrees. Report any retained work. A clean git status alone does not establish cleanup.
