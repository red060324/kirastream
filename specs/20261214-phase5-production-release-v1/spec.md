# Spec: Phase 5 — v1.0 公开发版生产化（限流持久化 + Docker HTTPS 部署 + 多用户隔离 + 自动发 APK）

- **Spec ID**: `20261214-phase5-production-release-v1`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

将 KiraStream 从“本地开发联调版”升级为 **可公网部署、支持多人同时使用、支持一键发版分发 APK 的 v1.0 生产形态**：

1. **Go 后端生产级防护与重启零丢失持久化**：
   - **IP 令牌桶限流中间件**：保护公开写/计算接口（发弹幕、AI 语义搜番、搜索），防恶意刷接口，超限返回 `429 Too Many Requests`。
   - **原子快照持久化（`KIRASTREAM_DATA_DIR`）**：支持将自研弹幕、多端播放进度、16MB 指纹与 AC 敏感词库持久化到挂载卷，容器重启零数据丢失。
   - **客户端版本更新检查接口 (`GET /api/v1/app/version`)**：下发最新版本号与 GitHub Releases 下载地址。
2. **一键公网生产部署套件 (`deploy/`)**：
   - `services/api/Dockerfile`（多阶段构建，最终运行镜像 `< 20MB`）与 `apps/admin/Dockerfile`（Nginx 静态托管）。
   - `deploy/docker-compose.prod.yml` + `deploy/Caddyfile`（Caddy 自动申请续期 Let's Encrypt HTTPS 证书，反向代理 API 与 Admin）。
   - `docs/guidance/production-deploy.md`（从服务器部署到签名密钥配置的一站式运维手册）。
3. **原生 Android 多用户隔离与生产发版配置 (`apps/android`)**：
   - **每设备独立同步码（Profile ID）**：首次启动自动生成唯一同步码（彻底解决多人共用 `default` 串进度问题），支持在「设置」页自定义同步码与自定义后端服务器地址，并支持一键测试连接与检查更新。
   - **Release 签名与 R8 混淆瘦身**：`build.gradle.kts` 支持通过环境变量安全读取签名密钥（`.jks` 绝不入库），开启 `isMinifyEnabled = true` 与 `isShrinkResources = true`，完善 Retrofit / Kotlinx Serialization / Media3 ProGuard 规则。
4. **GitHub Releases 自动打 APK 流水线 (`.github/workflows/release-android.yml`)**：
   - 推送 `v*` 标签（如 `v1.0.0`）自动跑完单测、编译 APK 并发布到 GitHub Releases 供任何人直接下载安装。

## 2. 非目标 (Non-Goals)

- **不做** 手机号/邮箱短信注册登录系统（v1.0 采用轻量化“每设备唯一同步码”，零隐私收集负担、开箱即用）。
- **不做** 应用商店自动上架提交脚本。

## 3. 验收标准 (Acceptance Criteria)

- **AC-1（IP 限流与版本接口）**：超出阈值的突发请求返回 `429 Too Many Requests` 与 `Retry-After` 头（`-race` 并发单测通过）；`GET /api/v1/app/version` 返回标准版本检查 JSON。
- **AC-2（重启持久化）**：启用 `KIRASTREAM_DATA_DIR` 时，写入的弹幕、进度与敏感词在重新加载 Store 后完整恢复，且采用临时文件 + `os.Rename` 原子落盘防损坏。
- **AC-3（Android 多用户隔离与 Release 构建）**：`DeviceSettingsStore` 自动生成并持久化独立 `profileId` 与可配置 `apiBaseUrl`；`apps/android` Release 变体（R8 混淆开启）在 CI 中编出正式包零报错。
- **AC-4（生产部署与自动发版流水线）**：`services/api/Dockerfile`、`apps/admin/Dockerfile`、`deploy/docker-compose.prod.yml`、`deploy/Caddyfile` 与 `.github/workflows/release-android.yml` 语法规范齐全，且 `make pre-merge` 与双 CI 全绿。
