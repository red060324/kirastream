# Tasks: Phase 6 — PG/Redis 存储升级 + 多数据源 + 客户端订阅源

- [x] `[PRE_MERGE]` **T1.1**: 在阿里云杭州 ECS 安装并调优 PostgreSQL 与 Redis，初始化 `kirastream` 库表
- [x] `[PRE_MERGE]` **T2.1**: Go 后端引入 `pgx/v5` 与 `go-redis/v9`，实现 `PgDanmakuStore`、`PgSyncStore` 与 `RedisCache`
- [x] `[PRE_MERGE]` **T2.2**: Go 后端实现 `BilibiliCalendarProvider` + `AniListProvider` + `MultiProviderCatalog` 自动降级链与单测
- [x] `[PRE_MERGE]` **T3.1**: Android 实现 `M3uParser`、`MediaSourceStore`、升级 `MediaLibraryScreen` 与 `M3uParserTest`
- [x] `[PRE_MERGE]` **T3.2**: 更新 `network_security_config.xml` 支持自建 HTTP IP，升级 `v1.1.0`
- [x] `[PRE_MERGE]` **T4.1**: 跑通 `make pre-merge` 与 PR #7 双 CI，部署至杭州 ECS 验证真实 PG/Redis 与接口，发布 `v1.1.0` APK
