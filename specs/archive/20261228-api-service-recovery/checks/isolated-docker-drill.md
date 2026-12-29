# API 恢复隔离复验

2026-12-29，时间为 UTC+8。使用 c7248c9 的服务源码与恢复工具，在 macOS arm64 的一次性 Colima 环境内运行。Compose 项目仅连接内部网络，PG 与 Redis 无发布端口，凭据每次随机生成。宿主回环探测经独立 TCP 转发到容器，业务入口可暂停，运维探测另走只读入口。使用合成数据，拒绝上游访问，未访问任何正式服务、发行附件或密钥。

## 可复验材料

在一次性主机上按[单服务手册](../../../../docs/guidance/production-deploy.md#五按固定镜像摘要恢复单个-api-服务)准备证据和共享锁。下表为本次 Docker RepoDigests 中的 SHA-256，另用 image inspect 核对 linux/arm64 本地 ID 及运行实例的 .Image。本地镜像存储返回的 ID 与对应下列摘要一致。重建演练应重新核准本次摘要。

|标识|构建与用途|摘要|
|---|---|---|
|A|c7248c9，Go 静态构建保留调试信息|b690dbc418eb1f05a1e04cb08cdc76f0ec1bdeb77884a785c4ffa5a49c39cf18|
|B|c7248c9，另以 -ldflags="-s -w" 构建|12e974d0c7844831f79e7b5144050a2aab3898d15886fa56394adc5094b3c197|
|C|c56ad2f85，旧环境读端的拒绝对照|aff6e2e24c46f6e0b781135ad8dc54b201f43fae1f39d479fcbe76c2a2c8cf44|

A、B 是同一版真实服务的两份独立构建。均用 CGO_ENABLED=0、GOOS=linux、GOARCH=arm64、go build -trimpath ./cmd/server，在 Alpine 3.20 上以 UID 10001 运行。仅供本机演练。未证明任意历史正式镜像兼容。

- 依赖为 pgvector/pgvector:pg17、redis:7-alpine，实例分别为 1e7ac6b5820e、8fd1d8aeef5c。控制 API 及对照容器只读绑定两份 root 所有的目录至 /run/kirastream-ota/state 和 /run/kirastream-ota/snapshots。按 OTA 格式 1 写入 state.json、active.json、7.json、7.recovery.json。确认代 7，下界 1.8.7，最低支持 0.1.0，说明 proof-7，下载地址为 android-v1.8.7 标签对应的 KiraStream-android-v1.8.7.apk 直链。旧环境故意设为 1.0.2。
- 从 v1.5.11（7c48dea）和 c7248c9 分别提取 Android 的 AppUpdater.kt 原文。Kotlin 2.1.0、序列化插件 2.1.0、JSON 1.7.3、OkHttp 4.12.0。独立入口固定当前版本 1.5.11，通过 checkForUpdates 发起真实 HTTP 请求，断言 UpdateAvailable 中的版本、说明和 APK 直链。D8、AAPT2 生成两份无签名测试 APK（摘要前缀 a8eae315dfcf、d50dfef1a2c7），在一次性 Android 35 arm64 模拟器用 app_process 加载，通过 adb reverse 仅访问宿主回环探测点。未安装正式 APK 或使用真机。旧端额外推导的详情页标签仍为 v1.8.7，新端为 android-v1.8.7。接口和 APK 直链兼容，未验证该旧详情页可达性。
- 核验位置为本页脱敏数据、报告中的专项测试及手册。保留原件仅适用于实际受控恢复。此次无未决操作，销毁隔离宿主、合成数据、临时配置及原始日志。

## 先阻断错误切换

|时间与必测|操作及实际结果|
|---|---|
|15:01–15:06 V-10.a/f|按 0001 至 0004 初始化的负例缺 embed_model，向量表为 1536 维。建索引报告 SQLSTATE 42703，健康 200 但回落 local-hybrid，校验器判 FAKE_HEALTHY_DEGRADED_DEPENDENCY。独立断 PG 样本 609afbd408b5 进度 404，断 Redis 样本 0d739801ea65 仍可读 PG 42000/v7。两者健康 200 均被拒。禁止从旧演练的表名一致推断兼容。|
|15:03、15:10 V-10.b|A 和候选 3799ec91cef7 的四字段与第 7 代一致。C 只返回 1.0.2，拒绝 CANDIDATE_LEGACY_ENV_ONLY。B 仅挂 snapshots 返回 503，拒绝 EXTERNAL_OTA_MOUNT_MISSING。第 6 代返回 1.8.6，拒绝 OTA_GENERATION_DOWNGRADE。第 7 代尚有 pending 8 已返回 1.8.8，拒绝 INFLIGHT_OTA_ACTIVE。向两版解析器单独注入 latestVersion 为对象的 HTTP 200，均返回 Error，拒绝 LEGACY_CLIENT_INCOMPATIBLE。旧端对缺挂载的实际 503 亦返回 Error。两个对照窗口前后 .env 摘要和受保护 API 分别保持 db4980fe4378b8 / 01ae8c14033e、07bed086bfe282 / 54ed4556dc2c。|
|15:03:13–15:04:20 V-10.k|PG 降级副本两份快照的初始 inode 132232、132241，60 秒保存变为 132260、132232，正常退出变为 132233、132243。定时和退出两次内容摘要前缀均为 6930e108e19a、1213b7c4c9a5。即使摘要相同仍识别替换，专项测试拒绝未授权重写。|
|15:04:20 V-10.i|预热剧集 9918，经隔离候选接收 1841692529140737，标记 drill-8733306cbc。PG 对 danmakus 持 SHARE 锁到批写等待超过 5 秒，Redis ZSET 可见、PG 零行，解除后仍零行。分别拒绝 DANMAKU_ARCHIVE_INCOMPLETE 和 DANMAKU_DRAIN_EVIDENCE_UNAVAILABLE，配置和实例前后相同，未停止或替换。|
|15:10:42 V-4.a、V-10.c、V-11.b|两个独立持锁进程分别代表 OTA 与部署，占用同一文件时 switch 均报 SHARED_LOCK_BUSY。强停持锁进程后再次取得锁。另渲染增加 9090 端口的覆盖，报 COMPOSE_DIFF_REJECTED。前后 07bed086bfe282 / 54ed4556dc2c，两个依赖未变。|

## 在独立兼容数据上切换

另建空白隔离库，先应用 0001 至 0003，由运行时 EnsureSchema 首次建表并写入 45 条 256 维种子，之后固定基线。原不兼容库保留至演练结束。15:07 依次启动 B、A 后均为 local-hybrid+pgvector，均可读进度与第 7 代。对扩展、索引、列定义和按 bgm_id 排序的向量全行取摘要，前后均为 1738b2d41c552b42c0ba59874e531f66fb12cc52eddc56ab4801c346ff008d09。两组正例分别用独立库和 API 实例，第二组从隔离业务表复制固定数据并独立预置进度。没有覆盖第一组的新写入。

15:06:48 预热 9908。接收 1841692681009154，Redis 可见 drill-5c8e218ac6，PG 零行。暂停入口，确认批写等待后在超时前释放 SHARE 锁，原路径写入唯一 PG 行 2。内容与标记相同，episode_id=9908、time_ms=12345、mode=1、color=#FFFFFF、sender_name=demo、is_spoiler=false。另有 9907 的 PG 行 1，一并列入排空清单。切换、重建和复原后均直查同一标记，仍恰好一行且字段不变。没有重发。正常快照 inode 131408、131410，摘要前缀 37517e5f3dc6、ca3d163bab05，连同修改时间保持不变。

|尝试与时间|配置和 API 实例（摘要前缀）|依赖、入口与客户端回读|
|---|---|---|
|proof-0641dac30f，15:07:48–15:08:16|A 891cd2611e90 → B 0a75cc3586eb。向外部解析探测注入异常，错误归属先报 CURRENT_CONTAINER_MISMATCH。合法条件下只复原一次至 A 3adbf8d0dd3a。.env 从 db4980fe4378b8 到 07bed086bfe282 再回原摘要。|B、A 的首次日历标记依次为 calendar-0e4fdb7ad13f、calendar-11c1e1141c4a。房间 W5YQYY 在 77982 ms 冻结，TTL 从 299 降至 279 秒，重连仍暂停，播放后读到 78515 ms。恢复入口后 PUT、GET 与 PG 均为 43000/v8。|
|proof-9ab5c49a9a，15:09:23–15:09:47|A 3340375e8574 → B ab0a821b479a。无临时环境或覆盖文件，按持久配置强制重建 api 得 B 54ed4556dc2c。.env 从 db4980fe4378b8 到 07bed086bfe282，重建后保持该摘要与 0600。|两次 B 的日历标记依次为 calendar-d13fc744a261、calendar-5958d03eb37b。房间 V5ZGZ3 在 88761 ms 冻结，TTL 从 299 降至 280 秒，重连仍暂停，播放后读到 89274 ms。恢复入口后 PUT、GET 与 PG 均为 43000/v8。|

两次均先经原业务入口建房、WS seek，最后成员意外断开后直查 Redis。暂停时业务探测 503。两次均在真实切换前分别替换排空证据为保存失败、位置偏差 1 ms、剩余 2 秒（预算 120 秒），均拒绝且配置和容器未动。正例重连前直查冻结快照原文未变。没有人工延长 TTL。

四次完整回读均核对实际镜像、容器、网络、挂载、兄弟服务、卷、健康 kirastream-api 1.5.11、发行四字段、PG demo/17 的 42000/v7、Admin 未授权 401 与授权 200，启动无降级。Redis 每次预置 TTL 300 秒的唯一条目，首次请求 cached=true 且 keyspace_hits 增加 1。两版模拟器解析器逐次通过。业务开放后仅在各自隔离库提交 expectedVersion=7 的写入。清理后 Docker 默认上下文仍为 default。
