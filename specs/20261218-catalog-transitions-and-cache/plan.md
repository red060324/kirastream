CatalogRepositoryImpl / CatalogTtlCache 复用磁盘目录。修复过期直接阻塞、过期无限回退，IO 后台化，按有效期和保留期管理，目录容量上限 16 MiB。CoverFallbackInterceptor 与 image_proxy_handler.go 只扩展两档路径，沿用 coverUrl 原图字段。Compose 共享元素按入口和番剧区分，离开取消预取。

先更新涉及的 HTTP 契约，再做领域和适配，最后接 UI。无新增 SQL、Redis 键及 Electron IPC。断连释放网络资源，取消后台任务，不记录敏感信息。仓储归一化错误。回退保留旧数据。按 test-plan 对照验收。
