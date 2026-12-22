# Current Domain Blueprints (Evolving Concrete Plugins)

> **Note**: This file documents the **currently planned domain plugins** implementing KiraStream's business-agnostic microkernel (`:core-common`). Nothing in this file is allowed to leak back into `:core-common` or restrict future domains.

---

## 1. Microkernel Contracts (`:core-common` — Business-Agnostic)

| Symbol | Kind | Role & Invariants |
|---|---|---|
| `DomainId` | `value class(val value: String)` | Open domain namespace (`^[a-z0-9_]+$`), safe for paths and DB columns; replaces any closed domain enum |
| `StorageTier` | Enum | `USER_LIBRARY`, `OFFLINE_MEDIA`, `STREAM_CACHE`, `META_COVER_CACHE` |
| `StorageDomainRegistration` | Value Object | `(domainId, displayName, defaultStreamLimitBytes, defaultCoverLimitBytes)` — drives Settings Storage & Offline UI dynamically |
| `DomainStorageUsage` | Value Object | `(domainId, offlineBytes, streamCacheBytes, metaCoverBytes, offlineItemCount)` |
| `DomainStoragePort` | Outbound Port | `inspectUsage(domainId)`, `clearTemporaryCache(domainId, tier)`, `updateStreamQuota(domainId, maxBytes)` — rejects `USER_LIBRARY` / `OFFLINE_MEDIA` |
| `DownloadState` | Enum + Transition Policy | `QUEUED`, `RESOLVING`, `DOWNLOADING`, `PAUSED`, `COMPLETED`, `FAILED` with pure `canTransition(from, to)` |
| `OfflineDownloadItem` | Entity | Natural key `id: String`, `domainId: DomainId`, `groupId`, `groupTitle`, `itemKey`, `title`, `subtitle`, `coverUrl`, `state`, `downloadedBytes`, `totalBytes`, `localRef: String` (no `okio.Path`), `errorReason`, `updatedAtEpochMs` |
| `OfflineDownloadStore` / `OfflineDownloadEngine` | Outbound Ports | Room/SQLite index store + optional platform download engine (`null` on platforms without persistent background downloads) |
| `MediaFocusCoordinator` | Cross-Domain Port/Service | `requestExclusiveForeground(ownerId)` / `release(ownerId)` / `isExclusiveForegroundActive: StateFlow<Boolean>` — decouples foreground video domains from background audio domains |
| `AppPreferences` | Port / Store | Global-only settings (`profileId`, `apiBaseUrl`, `themeMode`, `themeSeed`, `useDynamicColor`, `pureBlackDarkTheme`, `onboardingCompleted`) preserving legacy `SharedPreferences` keys |

---

## 2. Plugin A: `:core-anime` (M1 Extensions)

- **Registration**: `AnimeDomainId = DomainId("anime")`, `AnimeStorageRegistration`.
- **Settings**: `AnimePreferences` (danmaku, default speed, auto-play next, rule repo, timeline sort — preserving legacy `SharedPreferences` keys).
- **Domain Extensions**:
  - `AnimeSummary` (+ `rank: Int = 0`, UI hides `Ranked` when `<= 0`).
  - `RelatedSubject` (`bgmId`, `kind: ANIME | MUSIC | OTHER`, `relation`, `title`, `titleCn`, `coverUrl`).
  - `AnimeCharacter` (`id`, `name`, `relation`, `avatarUrl`, `cvName` — lazy-loaded on Characters tab).
  - `AnimeSearchQuery` (`parse(raw)` supporting `tag:<label>` and `tag:<label> <keyword>`).
  - `AnimeOfflinePayload` (per-episode headers/manifest metadata serialized into `DownloadRequest.data`).
- **Source SPI**: `KazumiRuleEngine` (preserving `resolution.*` capabilities, `HtmlXpathEngine`/`Jsoup` and `RuleStorageException` stay inside `:core-anime`); future WebDAV / Emby / Jellyfin anime sources plug into the same domain without touching `:core-common`.

---

## 3. Plugin B: `:core-music` (M2 / M3)

Zero dependency on `:core-anime`. Depends only on `api(project(":core-common"))`.

- **Registration**: `MusicDomainId = DomainId("music")`, `MusicStorageRegistration`.
- **Open Source Provider SPI**:
  - `value class SourceProviderId(val value: String)` + `interface AudioSourceProvider` (declares `providerId`, `displayName`, supported actions).
  - M2 registers `LxScriptProvider` (`"lx_script"`, 5 platforms via `JsSandboxPort` -> `quickjs-kt` on Android/Desktop, `JavaScriptCore`/`quickjs-kt` on iOS).
  - M3 registers `PipePipeProvider` (`"pipepipe"`, `jvmCommonMain` for Android/Desktop).
  - Future sources (`Navidrome`, `WebDavAudio`, `LocalAudio`) implement `AudioSourceProvider` and plug into the shell's `List<AudioSourceProvider>` with **zero edits** to track keys, playlists, offline, or player.
  - **No silent cross-source substitution**: switching source explicitly selects another `AudioTrackKey`.
- **Domain Objects & Pure Policies**:
  - `AudioTrackKey(providerId, sourceCode, trackId)` (global natural PK), `AudioQuality`, `AudioTrack`, `ResolvedAudioStream`.
  - `Playlist` (`FAVORITES` fixed `"system:favorites"`, `CUSTOM`, `IMPORTED_READONLY`) + `PlaylistPolicy` (domain-level `ReadOnlyDenied` on `addTrack`/`removeTrack` for `IMPORTED_READONLY`, allowing only `refresh` and `forkAsCustom`).
  - `LyricsDocument` (bilingual LRC/timestamp parser + LRCLIB fallback).
  - `MiniPlayerVisibilityPolicy` (pure function taking `route`, `playbackState`, `dismissedWhilePlaying`, and generic `exclusiveForegroundActive` from `MediaFocusCoordinator`).

---

## 4. Adding a Future Domain Plugin (Extensibility Litmus Test)

To add `:core-manga`, `:core-podcast`, or `:core-live` later:
1. Create `:core-<name>` depending only on `:core-common` and declare `DomainId("<name>")`.
2. Register its `StorageDomainRegistration` and `SourceProvider` list in the platform shell's `AppContainer`.
3. If it has exclusive foreground playback, call `MediaFocusCoordinator`; background music pauses automatically.
4. Expected edits to `:core-common`, `:core-anime`, `:core-music`, Room `offline_downloads` schema, and Settings Storage UI: **0 lines**.
