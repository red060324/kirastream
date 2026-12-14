# Spec: Phase 6 — PostgreSQL + Redis 生产存储升级、多数据源自动降级与客户端通用订阅源引擎

- **Spec ID**: `20261214-phase6-pg-redis-multiprovider`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 目标 (Goals)

1. **生产级关系型 + 缓存存储架构（PostgreSQL + Redis）**：
   - 在阿里云杭州 ECS 上部署并调优 PostgreSQL 与 Redis（适配 2GB 内存），执行 `migrations/0001~0003`。
   - Go 后端实现 `PgDanmakuStore`、`PgSyncStore`（SQL 级原子乐观锁 CAS）和 `RedisCache`（TTL 缓存），通过 `DATABASE_URL` / `REDIS_URL` 自动启用；未配置时优雅回退至内存实现，保持本地/CI 零外部依赖。
2. **多数据源自动降级（Multi-Provider Catalog Chain）**：
   - 解决中国大陆机房无法直连 `api.bgm.tv` 的问题：实现 `BilibiliCalendarProvider`（每日放送）+ `AniListProvider`（全球番剧检索与详情）+ `BangumiClient`（海外直连），按配置优先级自动降级，国内机房响应 `< 200ms`。
3. **Android 客户端合规通用订阅源引擎 (`v1.1.0`)**：
   - 参考开源播放器解耦思路，实现标准的 **M3U 播放列表解析器 (`M3uParser`) + 通用订阅源存储 (`MediaSourceStore`)**，本体仅内置合法 CC 开源演示列表（绝不内置任何盗版站点），支持用户自行导入 M3U / WebDAV / 本地片源并叠加云端弹幕与进度同步。
   - 放开 `network_security_config.xml` 对用户自建 `http://` IP 后端的连接限制，发版 `v1.1.0`。

## 2. 验收标准 (Acceptance Criteria)

- **AC-1**：Go 后端接入 `pgx/v5` 与 `go-redis/v9` 后，`make pre-merge` 全绿（含多数据源降级单测与 PG/Redis 工厂配置单测）。
- **AC-2**：杭州 ECS（`121.41.28.41:8080`）实测 `/api/v1/catalog/calendar` 与 `/api/v1/catalog/search` 正常返回真实番剧数据，写入弹幕与播放进度落库 PostgreSQL 重启不丢失。
- **AC-3**：Android `M3uParserTest` 与 R8 Release 编译在 PR #7 双 CI 门禁全绿，发版 `v1.1.0` APK。
