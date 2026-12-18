# 验证报告

|检查|证据|状态|
|---|---|---|
|范围|本目录 spec.md 对应批准的清单|PASS|
|任务|tasks.md 合入前项目已核对|PASS|
|验收映射|test-plan.md 逐项关联，执行范围见下|PASS|
|资源|无新增服务器图片存储，检查了取消、资源释放和错误路径|PASS|
|验证|make pre-merge 和 Android 54 项 JVM 测试、Debug / Release 构建通过|PASS|

独立模拟器包播放合成视频，验证竖屏底部面板、横屏右侧面板、显示和过滤页签、四来源全部关闭后重开和旋转仍未选中、恢复默认、返回仅关闭侧栏。未实测真实外部弹幕、多人房间、旧客户端跨版本联调及弹幕面板与画中画组合。分集测试覆盖 0、1、99、100、101、SP、编号歧义及标题消歧。对不可靠身份不自动迁移历史。

本地内存仓储写入 10000 条合成弹幕，服务层轮询 8 个桶 1000 次，p99 约 0.96 ms。未包含生产网络、Redis 或外部服务。服务层和仓储层竞态测试通过。

## v1.5.11 集成复核

AC-8 至 10 模拟器覆盖显示与来源设置。AC-11 用 TestDetailEpisodePaginationAndSpecials 和 TestOldAndNewEpisodeKeys 检查跨页去重、SP、旧键、新键与歧义隔离，ResolvedEpisodeTest 覆盖重名、错集续播和标题冲突。一同运行 WatchPartySyncControllerTest 的漂移和远端跳转测试。未进行生产弹幕及多设备联调。

集成版本通过 make test-quick、make pre-merge、make bench-go、57 项 Android JVM 测试和 Debug / Release 构建。上表记录本地门禁，未测环境不计为实测通过。
