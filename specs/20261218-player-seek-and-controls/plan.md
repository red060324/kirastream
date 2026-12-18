# 实施计划

1. PlayerControls.kt 使用固定触摸区和同一绘制坐标，保持无障碍和单次提交。PlayerScreen.kt 用现有 selectedEpisodeIndex 和 activeRoad 边界切集。复用自适应图标图层并核对遮罩。
2. ParallelRangeDataSource.kt 目前整块读完才返回，改为首段流式读取与有界预读。先校验 Content-Range 起止及长度。偏移为零可退回普通流。后续分块同样校验。按会话保留独立请求参数，关闭时显式取消 OkHttp Call 和协程，丢弃迟到结果。
3. 在 PlayerScreen 的位置变化回调中于房间判断前通知 HlsParallelPrefetcher。保留窗口选择逻辑，取消过期队列及 CacheWriter，避免争抢新窗口。覆盖拖动、手势及同步跳转。
4. 用单调时钟跟踪同次跳播，区分命中缓存、无请求、失败与被新操作取代。在现有高级网络与诊断页展示脱敏信息。
5. 保持 SQL、OpenAPI、WS 和桌面 IPC 不变。网络错误在数据源归一化。释放监听器与请求。测试仅用本地生成素材，不新增站点或代理。回归时按模块回退，保留历史数据。
PlayerControls 与 PlayerScreen 使用测量后控件边界。ParallelRangeDataSource 校验首段与续块，分离会话，取消 Call 和 CacheWriter。HlsParallelPrefetcher 清退过期任务。

先更新涉及的 HTTP 契约，再做领域和适配，最后接 UI。无新增 SQL、Redis 键及 Electron IPC。断连释放网络资源，取消后台任务，不记录敏感信息。仓储归一化错误。回退保留旧数据。按 test-plan 对照验收。
