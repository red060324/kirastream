# AI-Friendly Codebase Conventions

These conventions combine **Vertical Slice Architecture** (macro layout) with **Functional Core, Imperative Shell** (micro structure) so both human maintainers and AI coding agents can orient quickly, modify safely, and verify deterministically.

---

## 1. Predictable Vertical Layout (Screaming Architecture)

Every KMP domain plugin mirrors the same package layout:

```text
core-<domain>/src/
├── commonMain/kotlin/io/github/red060324/kirastream/
│   ├── domain/
│   │   ├── model/        # Pure immutable Value Objects, Entities, sealed Errors/Results
│   │   ├── policy/       # Functional Core: pure functions & deterministic state machines (0 I/O)
│   │   └── port/         # Inbound & Outbound narrow interfaces (consumer-defined)
│   └── data/
│       ├── remote/       # Ktor APIs & Wire DTOs (*Dto.kt) + explicit toDomain() mappers
│       ├── local/        # Portable local stores / TTL caches (Okio)
│       └── repository/   # Port implementations: remote + cache + boundary error normalization
├── commonTest/           # Fast zero-mock / MockEngine tests for models, policies, mappers
├── jvmCommonMain/        # Shared Android + Desktop JVM adapters (OkHttp, Jsoup, PipePipe)
├── jvmCommonTest/        # Real loopback socket & JVM-specific tests
└── iosMain/              # Darwin engine & Apple adapters
```

*(Existing `:core-anime` uses `domain/repository/` for repository ports; keep existing stable package paths where avoiding churn matters, and place new pure policies under `domain/policy/`.)*

---

## 2. Functional Core, Imperative Shell

- **Functional Core (`domain/model/` + `domain/policy/`)**:
  - Zero I/O, zero database/network/UI imports, zero global mutable state.
  - Inject clocks or pass `nowMs: Long` as explicit parameters so unit tests never call `Thread.sleep`.
  - Encode domain invariants in Kotlin types (`value class`, `sealed interface`, transition tables) so illegal states cannot be represented.
- **Imperative Shell (`data/` + Platform Shell Adapters + Compose/SwiftUI/React UI)**:
  - Thin glue that fetches data, feeds it to the Functional Core, and executes the returned decision/side-effects.
  - Strictly isolate **Wire DTOs** (`*Dto`), **Storage Entities** (Room `@Entity` / `Cached*`), and **Domain Models** — never pass DTOs or `@Entity` directly to UI.

---

## 3. Explicit Wiring Over Implicit Magic

- Prefer **explicit constructor injection** via a visible Composition Root (`AppContainer` / factory functions) over reflection-heavy DI frameworks or hidden `applicationContext as MyApp` casts.
- Avoid adding new global mutable `object` singletons (like legacy `KiraMediaCache` or `PlaybackSessionStore`); instantiate scoped managers in `AppContainer` so domains stay isolated and testable.

---

## 4. File-Size Budgets & Strangler Fig Evolution

Legacy files like `PlayerScreen.kt` (1519 lines), `DetailScreen.kt` (1222 lines), and `SettingsScreen.kt` (900 lines) increase context load and regression risk.
- **Target ~200–450 lines per file** for all new features and refactored screens, split along natural seams:
  1. `*UiState.kt` / `*ViewModel.kt`: UDF `StateFlow<UiState>`, intents, coroutine orchestration.
  2. `*Policy.kt` (in `commonMain` when reusable): pure sorting, filtering, permissions, visibility rules.
  3. `*Components.kt` / `*Tab.kt`: stateless UI sub-components taking immutable state + callbacks.
  4. `*Screen.kt`: thin screen container wiring state to stateless sub-components.
- **Strangler Fig, not Big-Bang**: decompose screens when a milestone touches them (e.g., M1 decomposes `DetailScreen` and `SettingsScreen/Storage`), while applying minimal safe incisions to untouched stable giants (like `PlayerScreen`) until their dedicated milestone.

---

## 5. T04 Anti-Over-Engineering Rule

- **Do not** create 1-line pass-through `UseCase` classes (`ViewModel -> Repository` is fine for simple reads).
- **Do not** split every feature into 6 horizontal Gradle modules (`:model`, `:api`, `:domain`, `:data`, `:presenter`, `:ui`). Keep vertical Gradle modules (`:core-common`, `:core-anime`, `:core-music`, `:app`) and use packages inside.
- **Do** extract a `Policy` or `Coordinator` whenever real multi-source orchestration, permissions, parsing, or state transitions exist.

---

## 6. Mechanical Verification Over Prose Rules

Enforce critical boundaries mechanically:
- **KMP module & kernel purity**: `bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`
- **Multi-target compile & JVM tests**: `:core-*:desktopTest`, `:core-*:testDebugUnitTest`, `:core-*:compileKotlinIosArm64` (on macOS)
- **Cross-end contracts**: `docs/api/openapi.yaml` + `packages/shared-types` (`npm run typecheck`) + Go `go test -race ./...`
- **Release R8 & DEX gate**: `:app:assembleRelease` + inspect R8 `mapping.txt`/`usage.txt` + `classes*.dex` API URL check
- **Static code hygiene**: `make compliance-scan` (zero `//nolint`, `@ts-ignore`, insecure Electron flags, or test-only fixtures in production code)
