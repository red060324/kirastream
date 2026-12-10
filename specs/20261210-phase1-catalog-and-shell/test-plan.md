# Test Plan: Phase 1 — 新番放送中心与客户端基础播放闭环

## 1. Go 单元测试 (`go test -race`)

- `internal/repository/bangumi_client_test.go`:
  - 验证请求头包含合规 `User-Agent`；
  - 验证 `/calendar`、`/v0/subjects/{id}`、`/v0/episodes` JSON 正常解析；
  - 验证上游 `404` 归一化为 `domain.ErrNotFound`，`500`/超时归一化为 `domain.ErrUpstreamUnavailable`。
- `internal/service/catalog_service_test.go`:
  - 验证 Cache-Aside 命中与未命中回源行为；
  - 验证高并发下 `singleflight` 将 N 次同时请求合并为 1 次上游调用（通过 `-race` 校验无竞态）；
  - 验证上游异常时优雅降级返回已有缓存。
- `internal/transport/catalog_handler_test.go`:
  - 验证 `/api/v1/catalog/calendar`、`animes/:id`、`search?q=` 的 `200 / 400 / 404 / 503` 状态码与 JSON 结构。

## 2. Desktop / Frontend 单元测试 (`vitest` & `tsc --noEmit`)

- `packages/shared-types`: `tsc --noEmit` 严格类型校验通过。
- `apps/desktop`:
  - 外链安全校验函数测试（允许 `https://bgm.tv/...`，拦截 `file:///etc/passwd`、`javascript:alert(1)`、`http://`）；
  - 放送表按星期分组与排序纯逻辑单测；
  - `npm run build` 验证 Vite 渲染端与 Electron 主进程/Preload 编译零报错。

## 3. 接口冒烟与端到端联调

- 启动 Go 后端，通过 `curl` 验证 `/healthz` 与 `/api/v1/catalog/calendar` 返回合法 JSON。
- 执行 `make compliance-scan` 确认零安全红线与临时 Mock 违规。

## 4. 预期跳过项说明 (Expected Skips)

- 若运行环境未启动本地 Docker Desktop 守护进程，依赖真实 PostgreSQL/Redis 容器的持久化集成测试将自动跳过并如实标注，核心仓储与业务单测通过内存适配与 `httptest` 100% 覆盖。
