---
name: kirastream-contract-bridge
description: >-
  Cross-language contract synchronization and Electron IPC security auditor for KiraStream.
  Use whenever adding or modifying database migrations, Go REST/WebSocket DTOs,
  docs/api/openapi.yaml, packages/shared-types, or Electron preload IPC channels.
---

# KiraStream Contract & IPC Security Bridge (`kirastream-contract-bridge`)

Use this skill to keep Go backend contracts, Electron Main/Preload IPC bridges, and React renderer types strictly synchronized without security leaks.

## 1. Synchronization Order

Execute contract updates in this exact sequence:

1. **Persistence Schema** (when storage changes): Add numbered up/down SQL migrations under `services/api/migrations/`. Verify composite indexes and vector index definitions.
2. **Cloud API Contract**: Update `docs/api/openapi.yaml` (REST endpoints & schemas) and document WebSocket frame payloads (`type`, `episodeId`, `payload`, `version`).
3. **Shared TypeScript Types**: Update `packages/shared-types/src/` so both `apps/desktop/electron` and `apps/desktop/src` import the exact same DTOs and IPC channel signatures.
4. **Go Transport DTOs**: Update request/response structs in `services/api/internal/transport/` with matching JSON tags and validation rules.
5. **Electron Preload Whitelist**: Expose new IPC methods exclusively through `contextBridge.exposeInMainWorld('kirastream', ...)` in `apps/desktop/electron/preload.ts`.

## 2. Electron Security & Media Boundary Checklist

Before completing any IPC or media contract change, verify:

- [ ] `nodeIntegration` remains `false` and `contextIsolation` remains `true`.
- [ ] Raw `ipcRenderer` or Node `fs` / `net` objects are **never** returned across `contextBridge`.
- [ ] High-bandwidth media bytes (video chunks, large binary buffers) **never** traverse `ipcRenderer.invoke`; IPC returns only a local loopback URL (`http://127.0.0.1:<port>/stream/<token>`) served by the main-process `HTTP 206 Range` proxy.
- [ ] Run `npm run typecheck` at repository root to confirm zero type drift across workspaces.
