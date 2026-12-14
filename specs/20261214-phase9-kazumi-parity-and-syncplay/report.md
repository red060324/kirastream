# Implementation Report: Phase 9 — Kazumi JSON API Rules, JS Hook Sniffer, Fullscreen Gestures & WebSocket SyncPlay-lite (`v1.2.0`)

- **Branch**: `feat/phase9-kazumi-parity-and-syncplay`
- **Status**: `IMPLEMENTED`

## 1. Summary of Deliverables

1. **P0 — Kazumi JSON API Rule Mode (`ApiRuleConfig.kt`) + WebView JS Hook iframe Sniffing (`WebViewStreamSniffer.kt`)**:
   - Implemented zero-dependency `RestrictedJsonPath` and `ApiRuleExtractor` supporting `searchMode == "api"` / `chapterMode == "api"`, hybrid rules, `nested` and `delimited` (`$$$` / `#` / `$`) chapter formats, `sourceTemplate`, and `episodePage` URL templates.
   - Upgraded `WebViewStreamSniffer.kt` with `@JavascriptInterface KiraSniff` + injected JS hook inspecting `<video>`, `<source>`, nested `<iframe>`, `window.fetch`, and `XMLHttpRequest`, plus `url=...m3u8` query unwrapping.
2. **P1 — Rule Repository Validation, Auto-Refresh & Batch Update**:
   - Added `KazumiRuleCatalogParser.validateRepoUrl` (modeled after Kazumi's `RulesRepositoryConfig`, rejecting `github.com` web pages / query / fragment / userinfo).
   - Upgraded `RuleManagerScreen.kt` to auto-load persisted repo catalog on open and support one-tap batch update for all updatable rules.
3. **P1 — Player Fullscreen Landscape & Brightness / Volume / Seek Gestures (`PlayerScreen.kt`)**:
   - Added fullscreen landscape toggle (`SCREEN_ORIENTATION_SENSOR_LANDSCAPE`, restored cleanly on dispose).
   - Added horizontal drag seek preview HUD, left-half vertical drag brightness HUD, and right-half vertical drag media volume HUD.
4. **P2 — Go WebSocket SyncPlay-lite ("异地一起看")**:
   - Extended `DanmakuHub` (`danmaku_hub.go`, `danmaku_hub_sync_test.go`) with echo-suppressed `sync_state` (`play` / `pause` / `seek`) room broadcast.
   - Wired `DanmakuSocketClient.kt` and `PlayerScreen.kt` with「一起看」toggle, drift-guarded seeking, and real-time room sync.

## 2. Gate Evidence Table

| Gate | Command / Pipeline | Result | Key Metrics / Notes |
| --- | --- | --- | --- |
| Compliance Scan | `bash .agents/skills/kirastream-test-guard/scripts/compliance_scan.sh` | ✅ PASS | Zero violations |
| Go Vet & Race Tests | `cd services/api && go vet ./... && go test -race -count=1 ./...` | ✅ PASS | Includes `TestDanmakuHubBroadcastSyncExcludesSender` |
| TypeScript & Vitest | `npm run typecheck && npm run test` | ✅ PASS | All workspaces passed |
| Android Unit Tests & R8 Release | GitHub Actions `Android Native Gate` | ⏳ Verified in PR #10 CI | Includes `ApiRuleExtractor`, `validateRepoUrl`, and R8 `:app:assembleRelease` |
