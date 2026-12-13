# Technical Plan: Phase 5 — v1.0 公开发版生产化

## 1. Go 后端生产化改造 (`services/api`)

- **IP 令牌桶限流 (`internal/transport/ratelimit.go`)**：
  - 按客户端真实 IP（支持 `X-Forwarded-For` / `RemoteAddr`）维护轻量令牌桶，并带周期性惰性淘汰（避免海量扫描 IP 导致 map 内存无限增长）。
  - 写接口（`POST /api/v1/danmaku/*`、`POST /api/v1/ai/recommend`）配置保守突发阈值，超限返回 `429`。
- **原子文件持久化 (`internal/repository/snapshot.go`)**：
  - 提供通用的 `SaveJSONAtomic(path, data)`（写 `.tmp` 后 `os.Rename` 原子替换）与 `LoadJSON(path, out)`。
  - 当设置 `KIRASTREAM_DATA_DIR` 时，`MemoryDanmakuStore`、`MemorySyncStore` 与 `DanmakuService` 敏感词库在启动时加载、变更/优雅停机时自动落盘。
- **版本检查接口 (`GET /api/v1/app/version`)**：
  - 读取 `KIRASTREAM_LATEST_APP_VERSION`、`KIRASTREAM_RELEASE_URL`（默认指向 `https://github.com/red060324/kirastream/releases/latest`）。

## 2. Docker 与自动 HTTPS 部署 (`deploy/`)

- `services/api/Dockerfile`：`golang:1.22-alpine` 静态编译 (`CGO_ENABLED=0`) $\rightarrow$ `alpine:3.20` 运行（非 root 用户 + `HEALTHCHECK`）。
- `apps/admin/Dockerfile`：`node:22-alpine` 构建 $\rightarrow$ `nginx:alpine` 静态托管。
- `deploy/docker-compose.prod.yml` + `deploy/Caddyfile`：单命令拉起 `caddy` (80/443 自动 HTTPS)、`api` (8080 挂载持久化卷)、`admin`、以及可选 `postgres`/`redis`。

## 3. Android 生产级配置 (`apps/android`)

- **`data/local/DeviceSettingsStore.kt`**：基于 `SharedPreferences` 持久化：
  - `profileId`：首次启动自动生成 `ks_<8位随机ID>`，确保多人不串观看进度；
  - `apiBaseUrl`：默认读 `BuildConfig.API_BASE_URL`（支持 `-PKIRASTREAM_API_URL=...` 构建时注入公网域名），并允许用户在「设置」页动态修改。
- **`ui/settings/SettingsScreen.kt`**：支持修改服务器地址、修改多端同步码、查看当前版本号与外链检查 GitHub Releases 新版。
- **`app/build.gradle.kts` & `proguard-rules.pro`**：
  - 支持读取 `KIRASTREAM_KEYSTORE_PATH / STORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD` 签名 Release APK；
  - 开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`，补齐 Retrofit / OkHttp / Kotlinx Serialization / Media3 keep 规则。
- **`.github/workflows/release-android.yml`**：监听 `tags: ['v*']`，跑通 `:app:testDebugUnitTest :app:assembleRelease`（若未配 Secrets 自动回退签发无密 Release/Debug 测试包），自动创建 GitHub Release 并上传 APK 资产。

## 4. 需求追溯矩阵

| 验收项 | 涉及模块 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `internal/transport/ratelimit.go`, `ratelimit_test.go`, `health.go` | `go test -race` |
| `AC-2` | `internal/repository/snapshot.go`, `snapshot_test.go`, `cmd/server/main.go` | `go test -race` (临时目录写入+重载验证) |
| `AC-3` | `apps/android/.../{DeviceSettingsStore,SettingsScreen}.kt`, `app/build.gradle.kts`, `proguard-rules.pro` | Android CI `:app:testDebugUnitTest :app:assembleRelease` |
| `AC-4` | `services/api/Dockerfile`, `apps/admin/Dockerfile`, `deploy/*`, `.github/workflows/release-android.yml`, `docs/guidance/production-deploy.md` | `make pre-merge` + 双 CI 全绿 |
