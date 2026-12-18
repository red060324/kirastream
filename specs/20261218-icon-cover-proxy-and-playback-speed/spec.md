# Spec: 正式桌面图标、无状态封面透传、一起看同设备去重与 MP4 并发 Range 提速（v1.5.9）

- **Spec ID**: `20261218-icon-cover-proxy-and-playback-speed`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

集中解决真机实测暴露的 5 个问题：

1. **正式桌面图标（方案 E2）**：基于用户选定的二次元耳机少女放大版（`icon_anime_e_enlarged_1797575685656.jpg`），生成 Android 全套自适应图标（`mipmap-anydpi-v26` 前景安全边距 + 同色晴空蓝渐变背景、以及 `mdpi`～`xxxhdpi` 传统圆角/方角图标）并接入 `AndroidManifest.xml`。
2. **国内稳定加载 Bangumi 原图封面（无服务端缓存）**：在杭州 ECS Go 后端新增纯无状态透传接口 `GET /api/v1/img/{path...}`（严格白名单校验 `pic/` 路径，**不存服务器磁盘、不占服务器内存缓存**，`io.Copy` 流式透传并带 `Cache-Control: public, max-age=2592000`），Android 封面统一经 ECS 阿里云 BGP 直连并由客户端 Coil 100MB 磁盘缓存兜住。
3. **一起看重连同设备静默接管去重**：客户端 WebSocket 建连携带持久化 `clientId`；Go 服务端 `watch_party_hub.go` 在 `registerClient` 时若发现同 `clientId`（或同昵称）旧连接仍在房间内，静默关闭并替换旧连接，**不增加在线人数、不重复广播「加入了房间」**。
4. **单文件 `.mp4` 并发 Range 提速与降低续播卡顿**：
   - 将 `DefaultLoadControl` 的 `bufferForPlaybackAfterRebufferMs` 从 `6000ms` 降至 `2500ms`，并将 HLS 并发预取上限从 3 路提至 4 路；移动数据省流预取默认关闭（设置页可选开启）；
   - 新增轻量 `ParallelRangeDataSource`（3 路并发 2MB 滑动窗口预读进内存环形缓冲，仅用于单文件 `.mp4` 顺播/跳转），突破免费源站对单条 TCP 连接 300～500 KB/s 的限速，且跳转进度时直接按目标 `Range` 偏移重新发起，不拉取中间数据。
5. **净化缓冲 HUD**：移除 `PlayerScreen` 视频中央缓冲圈旁突兀的「切线路」按钮（参考 Kazumi `player_item.dart` 第 1373 行），仅保留干净的转圈与实时网速。

## 2. 非目标 (Non-Goals)

- **不在 ECS 服务端落盘或内存缓存任何图片**：`/api/v1/img/` 严格做无状态流式透传（上游 Cloudflare 已缓存 30 天，端侧由 Coil 100MB 磁盘缓存承接）。
- **严禁代理任何第三方视频流**：`/api/v1/img/` 严格白名单限制仅转发 `pic/` 路径下的 Bangumi 公开静态封面图，拒绝路径穿越（`..`）与任意 URL 转发。
- **不改数据库表结构或 Redis Key 结构**。

## 3. 代码证据分类与设计方案 (Code-Grounded Design)

### 3.1 受影响真实文件
- **后端（`services/api`）**：
  - `internal/transport/image_proxy_handler.go`（新增）：`GET /api/v1/img/{path...}`，校验 `strings.HasPrefix(path, "pic/") && !strings.Contains(path, "..")`，透传至 `KIRASTREAM_IMAGE_PROXY_URL`（默认 `https://proxy.redverse.top/img/`），支持 `r.Context()` 取消防协程泄漏，透传 `Content-Type`、`Cache-Control`、`ETag`。
  - `internal/transport/watch_party_hub.go`：解析 WS query 参数 `clientId`，在 `registerClient` 中按 `clientId`（若为空回退 `nickname`）查找并静默替换旧 `*watchPartyClient`，替换时不追加 `"加入了房间"` 系统消息、不重复累加在线人数。
  - `cmd/server/main.go` & `internal/transport/health.go`：注册 `/api/v1/img/` 路由，版本升至 `1.5.9`。
- **Android 端（`apps/android`）**：
  - `app/src/main/res/mipmap-*/` & `res/drawable/ic_launcher_background.xml` & `AndroidManifest.xml`：接入方案 E2 全套自适应图标。
  - `data/remote/CoverFallbackInterceptor.kt` & `KiraStreamApp.kt`：将 `proxy.redverse.top/img/<path>` 优先路由至当前配置 `apiBaseUrl + "/api/v1/img/<path>"`（失败时自动回退 `proxy.redverse.top/img/<path>`），保持原图 `large` 路径。
  - `data/remote/WatchPartyClient.kt` & `PlayerScreen.kt`：WS URL 携带稳定 `clientId`（来自 `DeviceSettingsStore.getOrCreateProfileId()`）；移除缓冲圈旁「切线路」按钮；接入 `ParallelRangeDataSource` 给单文件 `.mp4`。
  - `ui/player/KiraMediaCache.kt`、`HlsParallelPrefetcher.kt`、`ParallelRangeDataSource.kt`（新增）：`bufferForPlaybackAfterRebufferMs = 2_500`，HLS 并发 4 路，MP4 3 路 2MB 分块并发 Range 预读（seek 时立即取消旧窗口协程，绝不加载中间数据）。

### 3.2 异常与降级路径
- **ECS `/api/v1/img/` 不可用或非 2xx**：客户端拦截器自动回退一次直连 `proxy.redverse.top/img/<path>`；若上游拒绝非法路径（如 `../etc/passwd` 或非 `pic/` 开头），后端直接返回 `400 Bad Request`。
- **MP4 源站不支持 `HTTP Range`（返回 `200` 而非 `206` 或无 `Content-Length`）**：`ParallelRangeDataSource` 探测失败或遇到非 `206` 时自动无缝降级为标准单连接 `OkHttpDataSource`，绝不影响正常播放。
- **一起看旧连接被替换后的清理**：旧连接被标记 `replaced = true` 后关闭，其 `unregisterClient` 不会误删新连接、不会误触发空房冻结或误广播离开。

### 3.3 架构不变量核对
- **跨端契约一致**：`clientId` 为向后兼容的可选 Query 参数（旧版客户端不传时按 `nickname` 兜底去重）；`/api/v1/img/` 为新增只读路由。
- **资源生命周期**：`/api/v1/img/` 绑定 `r.Context()` 并在 `defer resp.Body.Close()` 立即回收；`ParallelRangeDataSource` 内存块池上限固定为 3 块 × 2MB = `6MB`，`close()` 时立即取消全部预读协程并释放字节数组。
- **合规纯净**：严格禁止代理任意域名或视频流，仅白名单透传 Bangumi `pic/` 公开封面。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（无状态封面透传与安全白名单）**：请求 `GET /api/v1/img/pic/cover/l/test.jpg` 时返回 `200`、`Content-Type: image/jpeg` 与 `Cache-Control` 透传响应且无服务端文件落盘；请求 `/api/v1/img/../../etc/passwd` 或 `/api/v1/img/video.mp4` 时返回 `400 Bad Request`。
- **AC-2（一起看同设备静默接管去重）**：同一 `clientId` 在旧连接尚未断开前再次连入同一房间，房间在线人数保持 `1`、成员列表仅含 1 条该用户记录、不追加新的 `"加入了房间"` 系统消息；旧连接随后触发 `unregisterClient` 时不会移除新连接、也不会触发空房冻结。
- **AC-3（MP4 并发 Range 预读与 Seek 跳过中间数据）**：`ParallelRangeDataSource` 对支持 `206 Partial Content` 的模拟流按 `2MB` 块并发拉取并按字节序准确返回数据；`open(DataSpec(position = 10MB))` 直接从 `10MB` 发起 Range 请求，不请求 `0..10MB` 中间区间；对不支持 Range（返回 `200`）的源自动降级单连接正常读取。
- **AC-4（续播缓冲阈值与干净缓冲 HUD）**：`KiraMediaCache.buildLoadControl()` 中 `bufferForPlaybackAfterRebufferMs == 2500`；`PlayerScreen` 缓冲指示器不再渲染「切线路」按钮。
- **AC-5（正式桌面图标与全仓门禁）**：`AndroidManifest.xml` 配置 `android:icon="@mipmap/ic_launcher"` 与 `android:roundIcon="@mipmap/ic_launcher_round"` 且 `mipmap-anydpi-v26` 及 `mdpi`～`xxxhdpi` 资源齐全；`make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon` 全部通过，版本升至 `1.5.9`（`versionCode = 159`）。
