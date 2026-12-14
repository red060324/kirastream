# Implementation Report: Phase 8 — Kazumi-Style 4-Tab Navigation, Rule Shop (`index.json`), Unified Preferences & Player Speed (`v1.1.1`)

- **Branch**: `feat/phase8-kazumi-ux-and-rule-shop`
- **Status**: `IMPLEMENTED`

## 1. Summary of Deliverables

1. **Removed M3U / WebDAV / Local File Clutter & Refactored to Kazumi-Style 4-Tab Layout**:
   - Removed `M3uParser`, `MediaSourceResolver`, `MediaLibraryScreen`, and corresponding obsolete tests.
   - Refactored `KiraNavGraph.kt` into 4 clean tabs: **每日放送 (`calendar`) / 搜索 (`search`) / 历史 (`history`) / 我的 (`settings`)**.
   - Added `HistoryScreen.kt` powered by live Hangzhou ECS PostgreSQL `GET /api/v1/sync/history`.
   - Added first-launch empty-rule onboarding banner on `CalendarScreen.kt`.
2. **Kazumi-Style Rule Repository Browser (`index.json`) & Unified Preferences**:
   - Added `KazumiRuleCatalog.kt` (`parseIndex`, `resolveIndexUrl`, `resolveRuleFileUrl`, `computeStatus` -> `INSTALL` / `INSTALLED` / `UPDATE`) + JVM unit tests in `KazumiRuleEngineTest.kt`.
   - Added dedicated `RuleManagerScreen.kt` accessible from「我的 → 规则管理」, supporting persisted `index.json` repository browsing, search filtering, one-tap Install/Update, and Clipboard JSON/Base64 import.
   - Upgraded `DeviceSettingsStore.kt` to a reactive `StateFlow<DeviceSettings>` storing `profileId`, `apiBaseUrl`, `ruleRepoUrl`, `defaultPlaybackSpeed`, `danmakuOpacity`, and `adBlockerEnabled`.
3. **Sniffer AdBlocker & Player Speed Controls**:
   - Upgraded `WebViewStreamSniffer.kt` to block non-media static assets (images/fonts/CSS) when `adBlockerEnabled` is on, speeding up `.m3u8`/`.mp4` stream extraction.
   - Upgraded `PlayerScreen.kt` with playback speed chip (`0.75x ~ 2.0x`) and user-configured danmaku opacity; bumped version to `v1.1.1` (`versionCode = 111`).

## 2. Gate Evidence Table

| Gate | Command / Pipeline | Result | Key Metrics / Notes |
| --- | --- | --- | --- |
| Compliance Scan | `bash .agents/skills/kirastream-test-guard/scripts/compliance_scan.sh` | ✅ PASS | Zero violations |
| Go Vet & Race Tests | `cd services/api && go vet ./... && go test -race -count=1 ./...` | ✅ PASS | All 5 packages passed |
| TypeScript & Vitest | `npm run typecheck && npm run test` | ✅ PASS | All workspaces passed |
| Android CI & R8 Release | GitHub Actions `Android Native Gate` | ⏳ Verified in PR #9 CI | Tests `KazumiRuleCatalogParser` + R8 `:app:assembleRelease` |
