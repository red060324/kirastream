---
name: kirastream-kmp-architecture
description: >-
  Business-agnostic 5-platform (Android, iOS, macOS, Windows, Web) microkernel
  architecture, vertical domain plugin modeling, AI-friendly code conventions,
  and boundary verification for KiraStream. Use whenever designing or modifying
  KMP modules (:core-common, :core-anime, :core-music, or future domains),
  domain models, state machines, storage/offline contracts, platform
  ports/adapters, or multi-platform UI wiring.
---

# KiraStream 5-Platform AI-Friendly Architecture (`kirastream-kmp-architecture`)

Use this skill to keep KiraStream **business-decoupled, extensible to new domains and platforms (Android / iOS / macOS / Windows / Web), human-readable, and AI-friendly**.

> **Progressive Disclosure** — read only the reference file(s) needed for your task:
> - Microkernel, vertical plugins, 3-tier multi-platform reuse, Port vs `expect/actual` rules & 5-platform relationship: [multi-platform-architecture.md](./references/multi-platform-architecture.md)
> - AI-friendly conventions (Vertical Slices, Functional Core / Imperative Shell, explicit wiring, file-size budget, T04 restraint): [ai-friendly-conventions.md](./references/ai-friendly-conventions.md)
> - Verified KMP / Android / iOS / Desktop / Web footguns (R8, Ktor, Room 2.7, Media3 `targetSdk=35`, Coil, Bangumi JSON): [platform-footguns.md](./references/platform-footguns.md)
> - Evolving concrete blueprints for current domain plugins (Anime, Music, and how a 3rd domain plugs in): [current-domain-blueprints.md](./references/current-domain-blueprints.md)

---

## 1. Core Architectural Laws (100% Business-Agnostic)

1. **Business-Agnostic Microkernel (`:core-common`) + Vertical Domain Plugins**
   - `:core-common` **never** knows about any specific business domain (no `anime`, `music`, `lx`, `pipepipe`, closed domain enums, or feature boolean structs).
   - `:core-common` owns only: cross-platform infra primitives (`PlatformHttp`, `KeyValueStore`, `PlatformCookieStore`, `PlatformPrimitives`, `UrlUtils`, `KtorApiSupport`) and open extension contracts (`DomainId(String)`, `StorageTier`, `StorageDomainRegistration`, `OfflineDownloadItem/Store/Engine`, `MediaFocusCoordinator`, `AppPreferences`).
   - Every business domain (`:core-anime`, `:core-music`, or any future `:core-<domain>`) is an equal vertical plugin depending **only** on `:core-common`. Sibling domains **never** depend on each other; cross-domain navigation or coordination lives strictly in the platform shell or via microkernel contracts (such as `MediaFocusCoordinator`).

2. **Capability by Presence + Open Source Provider SPI (No Boolean Flag Soup)**
   - **Never** create a central platform boolean bag (`hasX`, `supportsY`). Availability is expressed by what the platform shell registers:
     - Optional platform capability -> nullable narrow Port (`offlineEngine: OfflineDownloadEngine?`, `streamSniffer: StreamSnifferPort?`). Missing on Web? Pass `null`.
     - Extensible content sources -> open `SourceProviderId(String)` + `List<SourceProvider>` SPI registry. Adding a new engine/source touches **zero** existing domain models or kernel code.

3. **3-Tier Multi-Platform Reuse (`commonMain` -> Platform Family -> Thin Shell)**
   - **85% Interface Port + Constructor Injection**: use regular Kotlin `interface`s for stateful, mockable, or optional platform capabilities.
   - **Platform-Family Intermediate Source Sets**: share JVM libraries (`OkHttp`, `Jsoup`, `PipePipe`) across Android + Desktop in `jvmCommonMain` (and future Apple-shared code in `appleMain`).
   - **15% `expect/actual`**: reserve strictly for tiny stateless OS primitives (`currentTimeMillis`, `PlatformLock`, `randomUuid`, `createPlatformHttpClient`).

4. **Functional Core, Imperative Shell + 3-Layer Model Isolation (ACL)**
   - Inside every domain plugin, separate **Functional Core** (`commonMain`: pure immutable models + zero-I/O pure state machines/policies) from **Imperative Shell** (thin repositories, DB/media adapters, stateless UI).
   - Never leak **Wire DTOs** (`*Dto`) or **Storage Entities** (Room `@Entity`, disk `Cached*`) into UI or domain policies.
   - Never expose `okio.Path`, `java.io.File`, or framework types in public domain models; use logical `String` refs and **stable natural keys or UUIDs** (never local auto-increment DB IDs) plus `updatedAtEpochMs`.

5. **AI-Friendly Locality & T04 Restraint**
   - Use **explicit constructor wiring** (`AppContainer` / factories), never hidden reflection or global mutable singletons for new subsystems.
   - Follow `T04`: do **not** create 1-line pass-through `UseCase` classes or 6 horizontal Gradle modules per feature.
   - Keep new or refactored files focused (~200–450 lines): split large screens into `State/ViewModel` + pure `Policy` + stateless UI components + thin `Screen` container.

---

## 2. Design & Verification Checklist

Before designing or modifying architecture/models:
1. Classify the change into **Microkernel (`:core-common`)**, **Vertical Domain Plugin (`:core-*`)**, **Cloud Contract (`services/api` + `openapi.yaml` + `shared-types`)**, or **Platform Shell**. If touching cloud/client contracts, also activate `kirastream-contract-bridge`.
2. Verify every new symbol obeys the **4-Line Placement Rule** in [multi-platform-architecture.md](./references/multi-platform-architecture.md) and check applicable traps in [platform-footguns.md](./references/platform-footguns.md).
3. After code changes, run the mechanical boundary checker:
   ```bash
   bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh
   ```
4. Then run module JVM/Desktop tests, multi-target compiles (on macOS), Android Debug/Release builds, and `make pre-merge`.
