EpisodeItem 与 RuleEpisode 通过真实集号、标题、季度关联，旧键保留兼容。PlayerScreen、DetailScreen 共用身份解析。复用弹幕渲染、调度、设置存储，修正空集合含义及分集分页。

先更新涉及的 HTTP 契约，再做领域和适配，最后接 UI。无新增 SQL、Redis 键及 Electron IPC。断连释放网络资源，取消后台任务，不记录敏感信息。仓储归一化错误。回退保留旧数据。按 test-plan 对照验收。
