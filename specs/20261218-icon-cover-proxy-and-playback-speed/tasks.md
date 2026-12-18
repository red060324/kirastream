# Tasks: 正式桌面图标、无状态封面透传、一起看同设备去重与 MP4 并发 Range 提速（v1.5.9）

> 实施分支：`feat/icon-cover-proxy-and-speed`

## 1. Go 后端：无状态封面透传 & 一起看同设备静默接管

- [x] `[PRE_MERGE]` **T1.1**: 新增 `services/api/internal/transport/image_proxy_handler.go` 及单元测试（白名单仅放行 `pic/` 公开 Bangumi 封面，拒绝 `..` 与非 `pic/` 路径，无服务端磁盘/内存缓存，流式 `io.Copy` 透传），在 `main.go` 注册路由
- [x] `[PRE_MERGE]` **T1.2**: 升级 `services/api/internal/transport/watch_party_hub.go` 支持 `clientId` 静默替换旧僵尸连接（不增人数、不刷「加入了房间」、旧连接 `unregister` 不误伤新连接），补充状态机单元测试

## 2. Android 端：方案 E2 自适应图标 & 封面优先走 ECS 透传

- [x] `[PRE_MERGE]` **T2.1**: 基于方案 E2（`icon_anime_e_enlarged_1797575685656.jpg`）生成 Android 全套 `mipmap-mdpi`～`xxxhdpi` 图标及 `mipmap-anydpi-v26` 自适应图标（带同色渐变安全边距），接入 `AndroidManifest.xml`
- [x] `[PRE_MERGE]` **T2.2**: 升级 `CoverFallbackInterceptor.kt` 与 `KiraStreamApp.kt`，优先将 `proxy.redverse.top/img/<path>` 路由至 `apiBaseUrl + "/api/v1/img/<path>"`（失败回退原反代），更新单元测试

## 3. Android 端：MP4 3 路并发 Range 预读、续播阈值调优与干净缓冲 HUD

- [x] `[PRE_MERGE]` **T3.1**: 新增 `ParallelRangeDataSource.kt` 及单元测试（3 路 2MB 滑动窗口并发 Range 预读、Seek 跳过中间数据、非 206 自动降级单连接），在 `KiraMediaCache.kt` 将 `bufferForPlaybackAfterRebufferMs` 调至 `2500ms`、HLS 并发调至 4 路
- [x] `[PRE_MERGE]` **T3.2**: 更新 `WatchPartyClient.kt` 与 `PlayerScreen.kt`：WS 连接携带 `clientId`；单文件 `.mp4` 接入 `ParallelRangeDataSource`；移除视频中央缓冲圈旁的「切线路」按钮

## 4. 版本号与全仓门禁验证

- [x] `[PRE_MERGE]` **T4.1**: 升级后端 `serverVersion` 与 Android `versionName` 至 `1.5.9`（`versionCode = 159`），跑通 `make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon`
