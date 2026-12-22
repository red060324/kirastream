# KiraStream

> Next-generation multi-platform media client (Android / iOS / macOS / Windows / Web) powered by **Go**, **Kotlin Multiplatform (KMP)**, **Jetpack Compose / Media3**, and **React 19 / Electron**.

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](./LICENSE)

## Before changing code

Start with [AGENTS.md](AGENTS.md), [architecture](ARCHITECTURE.md) and the
[development workflow](.agents/skills/kirastream-spec-flow/SKILL.md).
Run `make agent-check` from the repository root with Python 3 and Git.
No personal Skill installation is required. For read-only research, keep the current checkout. For implementation, clarify scope, run `make task-start BRANCH=<branch>` to refresh main, auto-clean verified merged local task branches, and create a new branch, then draft the applicable Spec for review. Wait for explicit approval before implementing Lite or Full work. Present drafts in a normal chat message and stop. Consult [current behavior](specs/capabilities/README.md)
and the [format and recovery guide](docs/guidance/spec-driven-development.md).
For Full work start with `research.md` and `make research-check CHANGE=<id>`.
Review high-risk, performance and architecture research independently before design
with `make spec-review-check CHANGE=<id> STAGE=research`.
Before design, record user sources and scope. For Full and elevated Lite, an independent reader first returns a baseline from the original request alone, then checks the proposed scope. Run `make spec-review-check CHANGE=<id> STAGE=scope`. Suggestions require explicit user confirmation before delivery.

Run `make spec-check` and `make spec-diff CHANGE=<id>` on proposals under
`specs/changes/`. Use `make spec-review-check CHANGE=<id>` for independent
Full and elevated Lite reviews. Confirm actual user approval separately. Preview verified changes with `make spec-archive CHANGE=<id>`.
Only explicitly applied archives update capabilities. Legacy Specs stay in place.

## Android releases and branch cleanup

Read the [release runbook](docs/guidance/production-deploy.md) before merging.
Next time you start a new task, `make task-start BRANCH=<branch>` automatically
cleans verified merged local task branches before creating the new branch.
For manual inspection or targeted cleanup, use `make branch-check` for branch
inventory, `make branch-clean` for a preview and `make release-check` for
read-only production validation. A merged PR with a release label can publish
automatically. No label means skip.

## Architecture Overview

KiraStream separates **cloud intelligence** from **local media playback**:

- **Cloud Backend (`services/api` — Go 1.22 + PostgreSQL `pgvector` + Redis)**
  - Public anime metadata & airing schedule sync (Bangumi Open API + `bangumi-data`)
  - Self-built sharded Danmaku engine (time-bucket storage, Redis hot cache, WebSocket episode rooms, AC-automaton filtering, high-energy heatmap)
  - Multi-device playback progress handoff with optimistic locking
  - AI semantic anime discovery (`pgvector` RAG) & spoiler-shield danmaku tagging
- **Desktop Client (`apps/desktop` — Electron + React 19 + TypeScript)**
  - Strict multi-process isolation (`contextIsolation: true`, `nodeIntegration: false`, typed `ContextBridge` IPC)
  - Main-process `HTTP 206 Range` loopback streaming proxy with backpressure control & CORS headers (local files, WebDAV/Alist, extensible clean plugin interface)
  - WebGL2 `Anime4K` real-time upscaling shader pipeline with split-screen comparison
  - `OffscreenCanvas` + `Web Worker` 60fps high-density Danmaku renderer & Wasm ASS subtitle engine
- **Multi-Platform Shared Core & Android Client (`apps/android` — KMP + Compose + Media3 + Room)**
  - Business-agnostic KMP microkernel (`:core-common`) + independent vertical domain plugins (`:core-anime`, `:core-music`, and future domains)
  - Narrow Port + constructor injection across platforms (`commonMain` -> `jvmCommonMain`/`appleMain` -> thin platform shells)

## Quick Start

```bash
# 1. Start local PostgreSQL (pgvector) & Redis
make infra-up

# 2. Run PRE_MERGE verification gate (compliance scan, Go vet/race tests, TS checks)
make pre-merge
```

## Engineering & SDD Workflow

This repository follows a Spec-Driven Development (SDD) workflow governed by [AGENTS.md](./AGENTS.md), [ARCHITECTURE.md](./ARCHITECTURE.md), and workspace-native skills under `.agents/skills/`:

- `kirastream-research` — investigate source versions, evidence, alternatives and limitations
- `kirastream-spec-review` — independent research, product, technical and testing reviews
- `kirastream-spec-flow`: Adaptive Fast / Lite / Full Spec lifecycle & approval gates
- `kirastream-kmp-architecture`: Business-agnostic 5-platform KMP microkernel, vertical domain plugins, AI-friendly conventions & boundary checker
- `kirastream-contract-bridge`: Cross-language contract sync (SQL / OpenAPI / Shared TS / Electron IPC)
- `kirastream-test-guard`: Open-source test & compliance gate (`go test -race`, `Vitest`, compliance scan)
- `kirastream-media-bench`: `HTTP 206 Range` proxy probe, Go concurrency benchmarks & GPU resource checks
