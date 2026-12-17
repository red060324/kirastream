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

> **自动提醒钩子**：仓库根目录 `.agents/hooks.json` 已挂载 `PreInvocation` 钩子（`./skills/kirastream-spec-flow/scripts/check_spec_reminder.sh`）。当在 `kirastream` 工作区内开启新需求且当前分支尚无活跃 `specs/*/spec.md` 时，会自动向 Agent 注入无弹窗提醒（用户若明确回复「走 Fast Path / 跳过 spec / 直接改」，同会话该分支将自动静默）。

1. Read `AGENTS.md`, `ARCHITECTURE.md`, and `docs/guidance/spec-driven-development.md` from the repository root.
2. Inspect relevant neighboring code and active specs under `specs/`. Classify existing code patterns as **reusable standard**, **tech debt**, or **uncertain** (never blindly copy tech debt).
3. Run focused clarification rounds (at most 3 concise questions per round) until scope, non-goals, edge/degraded behavior, and acceptance criteria are unambiguous.
4. Select the execution tier and state why:
   - **Fast Path**: Pure UI styling, copy tweak, or narrow local fix with zero public contract, schema, or product behavior impact (or explicit user request to skip spec).
   - **Lite Spec**: Single-end localized feature (`spec.md`, `tasks.md`, `test-plan.md`).
   - **Full Spec**: Cross-end feature, milestone phase, new DB table / Redis key, OpenAPI / WebSocket / Electron IPC contract change, or WebGL/stream pipeline change (`spec.md`, `plan.md`, `tasks.md`, `test-plan.md`, plus final `report.md`).

## 2. Spec & Architecture Gate (Human Stop Gate)

For `Lite` or `Full` work:

1. Create one authoritative directory `specs/YYYYMMDD-<feature-name>/` using templates from `docs/reference/templates/`. Mark any overlapping older spec `SUPERSEDED`.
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

1. **Never commit feature work directly on `main`**: create and switch to a dedicated feature branch first (`git checkout -b feat/<feature-name>` from `main`).
2. Implement strictly in **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** order using Conventional Commits (`feat(...)`, `fix(...)`, `test(...)`, `docs(...)`).
3. When touching cross-end contracts, activate `kirastream-contract-bridge`.
4. If scope, schema, or contract changes mid-flight, **update the active Spec first** before modifying code.
5. Never place `test-only` branches, temporary hardcoded mocks, `//nolint`, or `@ts-ignore` in production paths.

## 4. Verification & Evidence Handoff

1. Activate `kirastream-test-guard` (and `kirastream-media-bench` when touching streaming, danmaku, or WebGL player pipelines).
2. Run `make pre-merge` and confirm all `[PRE_MERGE]` tasks in `tasks.md` are checked off.
3. For **Full Specs**, generate `specs/YYYYMMDD-<feature-name>/report.md` from `docs/reference/templates/report.md` with the 5-row Gate Evidence Table (`PASS` / `BLOCKED`). Any `BLOCKED` row blocks completion handoff.
4. Push the feature branch and open a GitHub Pull Request referencing the active Spec and `report.md` evidence table (merge to `main` only after CI passes).
