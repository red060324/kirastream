# Multi-Platform Microkernel & 3-Tier Reuse Architecture

KiraStream targets **Android, iOS, macOS, Windows, and Web** with a design that is both easy for humans to hold in their head and frictionless for AI agents to extend without breaking existing domains.

---

## 1. Three-Sentence Mental Model

1. **Microkernel (`:core-common`) is 100% business-agnostic** — it provides only infra primitives (`HTTP`, `KeyValueStore`, `Clock`, `Lock`, `UrlUtils`, `KtorApiSupport`) plus open extension contracts (`DomainId`, `StorageTier`, `StorageDomainRegistration`, `OfflineDownloadItem/Store/Engine`, `MediaFocusCoordinator`, `AppPreferences`).
2. **Every business domain (`:core-anime`, `:core-music`, future `:core-<domain>`) is an equal vertical plugin** — zero dependency on sibling domains, split internally into a pure **Functional Core** (`commonMain`) and thin adapters, with extensible **Source Provider SPIs** instead of hardcoded enums or boolean flags.
3. **Every platform shell (`Android`, `iOS`, `macOS/Windows`, `Web`) is a thin composition root** — it registers only the domains, providers, and hardware adapters available on that OS and renders responsive UI (`NavigationBar` on phones, `NavigationRail`/`Sidebar` on wide screens).

---

## 2. The 3-Tier Multi-Platform Reuse Seam

When a single business workflow has **both shared logic and platform-divergent implementations**, split it across three tiers — never copy business orchestration per platform and never leak OS APIs into `commonMain`:

```text
Tier 1: commonMain (Pure Orchestration & Domain Decisions — ~70–85% shared)
   Models, pure state machines, deduplication, retry/fallback policies, narrow Port interfaces
        | calls narrow Ports only
Tier 2: Platform-Family Intermediate Source Sets (Shared by OS Family)
   • jvmCommonMain: Android + Desktop JVM share OkHttp engine, Jsoup, PipePipeExtractor
   • appleMain (future): iOS + macOS native share Darwin engine, NSFileManager
        | delegates only OS/hardware atoms
Tier 3: Single-Platform Thin Adapters (Last ~10–15%)
   Android (Media3 / Room / WebView / Coil) | iOS (AVPlayer / WKWebView / JSCore)
   Desktop (libmpv / OS AppData)            | Web (HTML5 / IndexedDB / OpenAPI)
```

### Interface Port vs `expect/actual` Rule
- **Use regular `interface` Ports + Constructor Injection (~85% of cases)** whenever an implementation is stateful, needs fakes/mocks in `commonTest`, has multiple providers, or may be absent on some platforms:
  - Missing capability on a platform (e.g. Web has no background offline download or cross-origin WebView sniffing)? **Pass `null` or an empty `List<SourceProvider>`**. UI and coordinators react to presence (`offlineEngine != null`, `providers.isNotEmpty()`). No central boolean struct, no fake `actual` stubs.
- **Use `expect/actual` (~15% of cases)** strictly for tiny, stateless OS primitives (`currentTimeMillis`, `monotonicTimeMillis`, `PlatformLock`, `randomUuid`, `normalizeNfkc`, `createPlatformHttpClient`). Keep the total count small.

### The 4-Line Placement Cheat Sheet
1. **Pure data, business rules, state machines, workflow orchestration** -> `commonMain` (one copy for all platforms).
2. **Present across platforms with different implementations, or optional on some platforms** -> narrow `interface` Port in `commonMain`, injected by platform shell (`null` / `List<Provider>`).
3. **Shared by Android + Desktop JVM (`OkHttp`, `Jsoup`, `PipePipe`)** -> `jvmCommonMain` (write once, share across both).
4. **Tiny stateless OS primitives** -> `:core-common` `expect/actual`.

---

## 3. Native 4 Platforms (KMP) vs Web (TypeScript)

Be explicit about how Web fits without forcing premature `wasmJs` build overhead:
- **Android / iOS / macOS / Windows**: compile and link the same KMP `:core-common` + `:core-*` source code directly (**code-level reuse**).
- **Web (`apps/web`, `apps/admin`, and current `apps/desktop` Electron)**: align via the **Cloud Contract Anchor** (`docs/api/openapi.yaml` <-> `packages/shared-types` <-> `services/api` <-> KMP `*Dto.kt`) plus identical **natural business keys** (`bgmId`, `DomainId`, `AudioTrackKey`, `playlistId`) and state semantics (**contract-level reuse**).
- **Forward-compatible escape hatch**: because `commonMain` Functional Core models avoid `okio.Path` and JVM/Android types, adding a `wasmJs()`/`js()` target later to share pure policies with Web requires zero domain rewrite.

---

## 4. Open Storage & Focus Contracts (Zero Hardcoded Domains)

- **Logical Storage Buckets (`DomainId` × `StorageTier`)**:
  - `USER_LIBRARY` (never cleared by cache cleanup)
  - `OFFLINE_MEDIA` (persisted downloads; never cleared by cache cleanup)
  - `STREAM_CACHE` (LRU-bounded online stream cache)
  - `META_COVER_CACHE` (TTL/LRU metadata & cover cache)
  - Each domain registers a `StorageDomainRegistration(domainId, displayName, defaultStreamLimitBytes)`. Platform shells map `(domainId, tier)` to OS paths (Android `filesDir/offline/${id}`, `cacheDir/stream/${id}`, `cacheDir/meta_cover/${id}`; iOS `Application Support` / `Caches`; Desktop OS AppData / Caches; Web IndexedDB / CacheStorage). Adding a 3rd domain automatically appears in Settings Storage & Offline screens with zero changes to existing domains.
- **Generic Media Focus (`MediaFocusCoordinator`)**:
  - Any full-screen / exclusive foreground media session (anime, future live stream, local cinema) claims exclusive focus via `MediaFocusCoordinator`; background audio sessions observe `isExclusiveForegroundActive` and automatically pause/yield without ever referencing another business domain.
