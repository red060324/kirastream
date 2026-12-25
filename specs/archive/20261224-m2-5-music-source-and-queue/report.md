# 交付记录

Digest: 916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|JVM+KMP+Robolectric|OkHttp `Interceptor` 与 Ktor `MockEngine` 提供 `audio/mpeg`、二进制 `application/octet-stream`、空 `Content-Type` 及 `206` 偏移 `>0` 含 `<!DOCTYPE` 音频流|单曲首包 HTTP 计数均为 `1`、64 B `peek` 读出字节 `assertArrayEquals`/`assertContentEquals` 逐字节一致，偏移 `>0` 放行，离线完整落盘 `COMPLETED`|M25PlaybackStreamAndQueueTest、M25PipelineAndGuardTest、verification/m25-gates.txt|PASS|
|V-2.a|JVM+KMP+Robolectric|注入 `200 application/json`、`200 TEXT/HTML; charset=utf-8`、分块 BOM + `<!doctype html>` `octet-stream`、包装异常与离线 `resumeOffset>0` 假 200|播放抛 `MusicStreamNonAudioException`、`SimpleCache.cacheSpace == 0`、`loadErrorHandlingPolicy` 遍历 `cause` 链均返 `C.TIME_UNSET`；离线先嗅探后 `truncatePart`（`truncateCount == 0`）、终态删 `.part` 且 `downloadedBytes == 0`|M25PlaybackStreamAndQueueTest、M25PipelineAndGuardTest、verification/m25-gates.txt|PASS|
|V-3.a|JVM+KMP+Robolectric|注入 `https -> http` 302 降级重定向与错位 `206 Content-Range`|既有降级重定向与范围校验全部拒绝抛出预期异常，既有测试零退化|M25PlaybackStreamAndQueueTest、MusicCorePoliciesAndCatalogTest、verification/m25-gates.txt|PASS|
|V-4.a|KMP+Robolectric|同平台 3 源 A/B/C（A 解析错、B 播放首包假 200、C 成功）；离线 A 假 200 带旧 `.part` 顺延 B|播放按 A→B→C 顺延起播、发含「星海C」的 `NoticeEvent` 并落盘 `(sC, ver)`、二次播直接命中 C（A/B 计数 0）；离线清旧 `.part` 用 B 从 0 重下字节完全一致|M25PlaybackStreamAndQueueTest、M25PipelineAndGuardTest、verification/m25-gates.txt|PASS|
|V-5.a|KMP+Robolectric|A/B/C 全返假 200、关顺延、手动 `switchCurrentTrackScript` 成败、5 分钟 TTL 失败缓存（命中/过期/更新脚本/全缓存保底）与删主源|全败各试 1 次即停无循环；手动切源失败不顺延、成功更新单曲绑定不改全局主源；TTL/过期/更新/保底均通过；删主源清理排序与绑定并按顺序晋升下一主源|M25PlaybackStreamAndQueueTest、M25PipelineAndGuardTest、verification/m25-gates.txt|PASS|
|V-6.a|KMP+Robolectric|触发 `preResolveForNext`、协程取消、缓存命中、切 FLAC 失败与旧 `Base64(SHA-256)` 校验|后台预解析仅试首选源 1 次且不写失败缓存/单曲绑定；取消重抛不污染缓存；`scriptVersionHash` 与旧 Android `Base64(SHA-256)` 逐字节相等；既有缓存绕过与 `QuickJsSandboxAdapter` 单槽单测全绿|M25PipelineAndGuardTest、M25PlaybackStreamAndQueueTest、MusicServiceAndControllerTest、verification/m25-gates.txt|PASS|
|V-7.a|KMP+Compose|0 音源打开 `MusicHubScreen`/`MusicSourceConfigScreen` 并点击「一键启用推荐音源」，测试加载禁连点与自定义配置|进页时仓库请求计数严格为 `0`；点击后防连点安装 2 源（首为主源、次为备源），有源后空态条自动消失；排序与开关持久化通过|M25MusicUiAndDebounceTest、M25PipelineAndGuardTest、MusicSourceConfigScreenTest、verification/m25-gates.txt|PASS|
|V-8.a|KMP+Compose|源 A（`wy` 主源）与源 B（`tx`），单曲 T 绑定 B；测开/关顺延平台放行、SHA-256 篡改、部分失败与删主源|开顺延放行 `{wy, tx}`，关顺延 OST 仅 `{wy}`、搜索放行 `{wy}` 与已绑定 T；SHA-256 篡改抛 `SecurityViolation` 零写盘；部分失败保留成功项；删主源 A 清理绑定并晋升|M25PipelineAndGuardTest、M25MusicUiAndDebounceTest、verification/m25-gates.txt|PASS|
|V-9.a|Compose|0 音源空态点关闭按钮（含 `RelatedOstPreviewContent`）及有源静置 `MusicSourceConfigScreen`|关闭后空态条隐藏且仓库请求为 `0`，OST 保留 `ost_go_sources_btn` 兜底；有源进入配置页零自动联网，既有导入/更新/测活/删除全绿|M25MusicUiAndDebounceTest、MusicSourceConfigScreenTest、verification/m25-gates.txt|PASS|
|V-10.a|Compose+虚拟时钟|`mainClock.autoAdvance = false` 下经真实 `MiniPlayerVisibilityPolicy.evaluate` 驱动冷播（`isPlaying=false, isResolving=true`）及 `rememberDebouncedLoading`|番剧详情页加载期迷你条保 `Expanded(PLAYING_PAUSE)`；120 ms/288 ms 全程无转圈、显示暂停图标；满 300 ms 转圈出现；出声后立即消失|M25MusicUiAndDebounceTest、verification/m25-gates.txt|PASS|
|V-11.a|Compose+虚拟时钟|加载中切新曲（`instance` 1→2）、150 ms 点暂停取消及真正暂停态校验|切歌第 0 帧同步归零无 1 帧残留并重计 300 ms；点暂停立即取消退出忙态；真正暂停态迷你条回落暂停+关闭 `X` 与番剧页隐藏|M25MusicUiAndDebounceTest、verification/m25-gates.txt|PASS|
|V-12.a|Robolectric+Compose+AVD|覆盖歌单/在线预览/离线/搜索/OST 五入口、「播放全部」、待播队列弹窗、顺序与 `SHUFFLE` 连续「下一首播放」（含前置去重与 `removeFromQueue` 校准）及 AVD 安装启动|同歌单保插队/点当前曲不归零、搜索/OST 单曲插播保原队列、递增 `NoticeEvent` 连续触发、`SHUFFLE` 严格实播插队曲且删队校准 `pendingPlayNextCount`、OST 点「下一首」不关弹窗；AVD `medium_phone` 安装启动零崩溃|M25PlaybackStreamAndQueueTest、M25MusicUiAndDebounceTest、verification/emulator-smoke.txt、verification/m25-gates.txt|PASS|
|V-13.a|Robolectric+Compose|空队列插播/下一首、当前曲点下一首、在线重复 `[A, B, A]` 渲染与点行 2、原始旧 `v1` 无 `queueContextId` JSON 字面量与非法值双向清洗|空队列均建队起播、当前曲轻提示不重插、重复列表渲染零崩溃且精确切至索引 2；原始旧 `v1` JSON 无损恢复且 `queueContextId == null`，读写双端脱敏无 URL/凭据|M25PlaybackStreamAndQueueTest、M25MusicUiAndDebounceTest、verification/m25-gates.txt|PASS|
|V-14.a|Gradle+脚本+R8|`check_kmp_boundaries.sh`、四目标 KMP 编译、350 项 Android/KMP 单测（含 9 键并发/201 条 LRU/坏 JSON）、`compliance_scan.sh`、Release R8 `dexdump` 与 `make pre-merge`|边界、四端编译、350 项单测、合规扫描与 `make pre-merge` 全绿；`dexdump` 确认保留 `TrackSourceBinding$$serializer`/`MusicQueueSnapshot$$serializer` 及全部既有序列化器与四 ABI `libquickjs.so`|M25PipelineAndGuardTest、MusicCorePoliciesAndCatalogTest、verification/m25-gates.txt|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|make spec-check 与 make spec-review-check 通过，Digest `916e484999a4972bd41231f87318f495e6ee8c9490f700b933714d3519b11910` 与批准指纹一致|PASS|
|合入任务|tasks.md T-1 至 T-7 全部完成勾选并覆盖 AC-1 至 AC-6|PASS|
|需求追踪|14 项必测 V-1.a 至 V-14.a 全部对应实测与证据文件并通过，无未授权范围漂移|PASS|
|合规与资源|check_kmp_boundaries.sh 与 compliance_scan.sh 零违规，Room v2 零迁移，QuickJs 单槽 32 MB 不变，Release R8 `dexdump` 与四 ABI `.so` 完整|PASS|
|验证执行|350 项 Android/KMP 单测、四目标 KMP 编译、AVD `medium_phone` 启动冒烟、make test-quick 与 make pre-merge 全绿|PASS|

### 残余风险、回退与后续

- **未测与残余风险**：本次在本地受控替身与 `medium_phone` AVD 完成全链路验证，未在真实运营商弱网环境下穷举全部第三方社区源的防盗链头变化；单活动槽首次顺延至备源时仍有一次 QuickJS VM 切换冷启（命中后已持久化单曲绑定，后续重播不重复切槽）。
- **回退方式**：用户可在「音源配置」关闭「同平台自动顺延」即时退回单主源行为；工程按本分支回滚至 `74b10c5` 即可无损恢复 Room `v2` 歌单/红心/离线/脚本数据（旧版读含 `queueContextId` 快照会安全降级为空队列不崩溃）。
- **后续**：Phase 2 `PipePipeExtractor` 与跨平台自动换源按既定路线图留待 M3；待用户确认后可提交、归档本变更并按交付流程提 PR。
