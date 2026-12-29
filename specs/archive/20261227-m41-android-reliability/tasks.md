# M4.1 范围与交付物

- [x] [PRE_MERGE] T-1 AC-1 加固 `SearchViewModel` 递增代次归属、协程取消、同步前置无效校验与切模式/无效提交加载态复位，保持 `leaveSearch()` 仅中断 M4.0 计时，并补齐关键词与 AI 双非协作替身、在途抢返、后台短返与 `ViewModelStore.clear()` 回归单测
- [x] [PRE_MERGE] T-2 AC-2 在 `:core-anime` 向后兼容新增全可空 `WatchProgressSnapshotDto`/`ProgressConflictResponseDto`、`SyncApi` 与 `SyncRepository` 默认扩展方法及严格 409/404 校验，实现 `:core-anime` `commonMain` 的 `CloudProgressSyncCoordinator` 并抽取 `PlayerCloudSyncEffect` 接入 `PlayerScreen`，补齐 Ktor `MockEngine`、协调器与真实 Compose 接线单测
- [x] [PRE_MERGE] T-3 AC-3 扩展 `MusicOfflineManager` 在 `Dispatchers.IO` 执行含 `QUEUED` 的一次性整理并接入 `LibraryHubScreen`/`MusicPlayerScreen` 冷读；修复 `AnimeOfflineManager` 暂停/超时/失唤醒并发竞态与同进程请求保留，新增不唤醒 Media3 的空地址冷读收敛与 `canRetryOrResume`，接入 `DetailScreen`/`LibraryHubScreen` 并替换无地址无请求项的死按钮（保留有效行与紧凑布局），补齐双域并发与非空库三入口懒加载回归单测
- [x] [PRE_MERGE] T-4 AC-4 扩展 `WatchPartySyncController` 播放意愿广播、播完重播与退页/切流抑制门控，更新 `PlayerControls.togglePlayback`（含 `playWhenReady == false` 重播不双发）与 `PlayerWindow`（`rememberUpdatedState`），抽取 `PlayerScreen` 一起看生产桥接并修复 `onPlayerError` 重入派发与远端 `STATE_ENDED` seek 边界，补齐 JVM 单测与直接调用生产桥接的 API 35 模拟器真 ExoPlayer 仪器回归
- [x] [PRE_MERGE] T-5 AC-1 AC-2 AC-3 AC-4 执行 KMP 边界检查、共享模块与桌面/Android 单测、本机可用 iOS 编译、`assembleDebug`/`assembleRelease`（`dexdump` 核验 `WatchProgressSnapshotDto`/`ProgressConflictResponseDto` R8 保留）、`make test-quick` 与 `make pre-merge`，按 `test-plan.md` 产出完整 `report.md` 实测证据
