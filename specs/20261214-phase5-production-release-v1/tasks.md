# Tasks: Phase 5 — v1.0 公开发版生产化

## 1. Go 后端限流、原子持久化与版本检查

- [x] `[PRE_MERGE]` **T1.1**: 实现 `internal/transport/ratelimit.go`（IP 令牌桶限流 + 过期清理）与 `-race` 单测
- [x] `[PRE_MERGE]` **T1.2**: 实现 `internal/repository/snapshot.go`（临时文件原子落盘持久化）并在 `cmd/server/main.go` 接入重启恢复与优雅停机保存 + 单测
- [x] `[PRE_MERGE]` **T1.3**: 新增 `GET /api/v1/app/version` 版本检查接口与单测

## 2. Docker 生产编排与自动 HTTPS 部署文档

- [x] `[PRE_MERGE]` **T2.1**: 编写 `services/api/Dockerfile`、`apps/admin/Dockerfile`、`deploy/docker-compose.prod.yml`、`deploy/Caddyfile` 与 `deploy/.env.example`
- [x] `[PRE_MERGE]` **T2.2**: 编写 `docs/guidance/production-deploy.md`（公网部署、域名 HTTPS、Keystore 生成与 GitHub Releases 发版指南）

## 3. Android 多用户同步码、设置页与 Release R8 配置

- [x] `[PRE_MERGE]` **T3.1**: 实现 `DeviceSettingsStore.kt`（自动生成唯一 `profileId` + 可配置 `apiBaseUrl`）并接入 `SyncRepository` 与 `PlayerScreen`
- [x] `[PRE_MERGE]` **T3.2**: 实现 `SettingsScreen.kt` 并挂载到 `KiraNavGraph.kt` 底部导航，补充纯逻辑单测
- [x] `[PRE_MERGE]` **T3.3**: 升级 `apps/android/app/build.gradle.kts`（环境变量签名 + `-PKIRASTREAM_API_URL` 注入 + R8 混淆压缩）与 `proguard-rules.pro`

## 4. 自动发版流水线与全量门禁

- [x] `[PRE_MERGE]` **T4.1**: 新增 `.github/workflows/release-android.yml`（推送 `v*` Tag 自动构建发布 GitHub Release APK），并在 `ci.yml` 增加 Release 构建校验
- [x] `[PRE_MERGE]` **T4.2**: 跑通 `make pre-merge` 与 `npm run build`，产出 `report.md` 并发起 PR #6 验证双 CI 全绿
