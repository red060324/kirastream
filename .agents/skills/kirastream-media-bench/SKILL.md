---
name: kirastream-media-bench
description: >-
  Streaming proxy, high-concurrency danmaku, and WebGL player benchmark skill for KiraStream.
  Use when developing, debugging, or verifying the Electron HTTP 206 Range media proxy,
  Go danmaku sharding/WebSocket hub/AC-automaton filter, or WebGL2 Anime4K and
  OffscreenCanvas 60fps rendering pipelines.
---

# KiraStream Media & Concurrency Benchmark (`kirastream-media-bench`)

## 1. Local `HTTP 206 Range` Proxy Verification

Whenever modifying `apps/desktop/electron/proxy/`, verify byte-range seeking, `206 Partial Content` status headers, and CORS headers for WebGL texture ingestion using [probe_range_proxy.sh](./scripts/probe_range_proxy.sh):

```bash
bash .agents/skills/kirastream-media-bench/scripts/probe_range_proxy.sh "http://127.0.0.1:<port>/stream/<sample>"
```

Confirm:
- Status is `HTTP/1.1 206 Partial Content`
- `Accept-Ranges: bytes` and accurate `Content-Range: bytes 0-1023/<total>` are present
- `Access-Control-Allow-Origin` is set so `<video crossOrigin="anonymous">` frames can bind to WebGL `texImage2D` without security tainting.

## 2. Go Danmaku & Concurrency Benchmarks

Whenever modifying danmaku bucketing, WebSocket room broadcasting, or AC-automaton keyword filtering:

1. Run Go memory & throughput benchmarks:
   ```bash
   make bench-go
   ```
2. Use `services/api/cmd/seeder` (once implemented in Phase 2) to generate 10,000+ realistic burst danmakus and record p99 query latency and `allocs/op` in the spec's `report.md`.

## 3. WebGL2 `Anime4K` & OffscreenCanvas Checklist

- Verify `video` texture uploads avoid redundant shader compilation per frame (compile programs once during initialization).
- Confirm switching episodes or toggling split-screen comparison does not monotonically increase GPU texture count or active Web Workers.
