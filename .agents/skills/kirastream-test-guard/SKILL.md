---
name: kirastream-test-guard
description: >-
  Self-contained open-source unit test generator, defect reviewer, and PRE_MERGE
  verification gate for KiraStream. Use in quick mode after incremental commits to
  add and run narrow Go/Vitest tests, or in full mode before milestone delivery
  to audit git diffs for concurrency/boundary defects and run make pre-merge.
---

# KiraStream Test & Verification Guard (`kirastream-test-guard`)

100% open-source verification workflow powered by `go test -race`, `Vitest`, `TypeScript`, and [compliance_scan.sh](./scripts/compliance_scan.sh).

## 1. Execution Modes

| Mode | When to Use | Actions |
| :--- | :--- | :--- |
| **`quick`** | During implementation after completing a task or module | 1. Add/update unit tests for the touched Go package or TS module.<br>2. Run narrowest target (`go test -race ./internal/<pkg>/...` or workspace test) + `make test-quick`. |
| **`full`** | Before completing a Lite/Full Spec or milestone handoff | 1. Inspect `git diff` across 4 defect lenses: **concurrency/goroutine leaks**, **nil/empty boundary & error normalization**, **resource cleanup (stream/WebGL/Worker)**, and **optimistic-lock/version races**.<br>2. Add missing boundary tests.<br>3. Run `make pre-merge` and capture exact terminal output for `report.md`. |

## 2. Testing Rules

1. **Behavior Over Mocks**: Test observable domain behavior, HTTP/WS handler contracts, Range header byte slicing, and danmaku track layout math. Do not write tautological mock assertions.
2. **No Silent Zero-Test Pass**: If `go test` outputs `[no test files]` on a changed core package (`service`, `pkg`, `proxy`, `player`), add real unit tests before claiming coverage.
3. **Compliance Gate**: Always run [compliance_scan.sh](./scripts/compliance_scan.sh) (included in `make pre-merge`) to block leftover `//nolint`, `@ts-ignore`, insecure Electron flags, or temporary test fixtures in production files.

## 3. Release verification

Run `make test-agent-check test-lifecycle` and lint changed Actions workflows with actionlint.
For Android version changes verify both Gradle builds and test that an unexpected signing certificate fails.
Check skip, conflicting policies, stale main, failed OTA rollback and same-commit retries.
The public release check verifies the APK, version, SHA-256, production endpoint and OTA.
Never create a public release as a test. Distinguish local simulation from live verification in the report.
