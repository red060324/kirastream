# Spec: Phase 3 — 多端进度乐观锁接力同步 + AC 词库无锁热更新 + Web 运营后台 (`apps/admin`)

- **Spec ID**: `20261211-phase3-sync-and-admin`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

完成 `ROADMAP.md` 第一梯队的第三块核心拼图，使 **Go 后端 + 原生 Android + Web 管理后台 (`apps/admin`)** 形成完整可运营闭环：

1. **Go 多端观看进度同步与 16MB 指纹服务**：
   - `watch_progress` 乐观锁版本控制（`version` CAS 更新，并发写冲突返回 `409 Conflict` 并附带服务端最新进度供客户端平滑合并）。
   - `file_fingerprints` 16MB 视频 MD5 指纹映射（绑定与查询本地视频对应的剧集 ID）。
2. **Go AC 自动机违禁词无锁热更新与运营统计接口**：
   - 将 `DanmakuService` 的 AC 自动机升级为 **`atomic.Pointer[acfilter.Matcher]`**，支持后台实时增删敏感词后零停机、无锁原子热切换，不影响高并发弹幕发送吞吐。
   - 提供 `GET /api/v1/admin/overview` 实时指标接口（在线 WebSocket 弹幕房间数、在线总连接数、已存储弹幕总数、敏感词总数）。
3. **原生 Android 进度自动续播与 16MB 指纹计算**：
   - `PlayerScreen` 进入时自动拉取上次播放进度并无缝 `seekTo`，播放中每 10 秒及退出时自动上报进度。
   - 新增 `MediaFingerprintCalculator`（仅读取前 16MB 流计算 MD5，恒定低内存，附 JVM 单测）。
4. **Web 后台管理系统 (`apps/admin` — React 19 + TypeScript + Vite)**：
   - 落地第一梯队治理控制台：系统实时大盘卡片、一键触发 Bangumi 同步、AC 自动机敏感词库实时增删（立即对正在播放的 Android 端生效！）及最近观看同步流水查看。

## 2. 非目标 (Non-Goals)

- **不做** 完整多租户 OAuth2/JWT 权限系统（Phase 3 以 `profileId` 区分用户，后台管理支持可选 `X-Admin-Token` 环境变量保护）。
- **不做** OpenGL ES `Anime4K` 着色器与 `pgvector` LLM 向量搜番（归属 Phase 4）。

## 3. 验收标准 (Acceptance Criteria)

- **AC-1（乐观锁进度同步）**：`PUT /api/v1/sync/progress/{episodeId}` 校验 `expectedVersion`，版本匹配时递增版本并持久化；版本落后时返回 `409 Conflict` 与当前最新快照；`GET /api/v1/sync/history` 按更新时间倒序返回观看记录。
- **AC-2（16MB 指纹映射）**：`PUT/GET /api/v1/media/fingerprints/{hash}` 校验 32 位十六进制 MD5 格式并完成剧集映射存取。
- **AC-3（AC 自动机无锁热更新与 Admin Overview）**：`POST/DELETE /api/v1/admin/filter/words` 实时重建并原子替换 AC 自动机，新发弹幕立即命中新词；`GET /api/v1/admin/overview` 返回实时房间数与连接数。
- **AC-4（Android 自动续播与指纹器）**：`PlayerScreen` 自动续播并周期同步进度；`MediaFingerprintCalculator` 经 JVM 单测验证前 16MB 截断哈希准确性。
- **AC-5（`apps/admin` Web 控制台）**：支持一键刷新系统大盘、触发 Bangumi 同步、在线增删 AC 敏感词，且通过 `tsc --noEmit`、`vitest`、`vite build` 与全仓 `make pre-merge`。
