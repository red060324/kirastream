# Android 媒体读取

基线 5bc5abd。[旧验收](../../20261218-player-seek-and-controls/test-plan.md)与 ParallelRangeDataSourceTest 的 openDoesNotConsumeTheFirstChunk、rejectsWrongOffsetAndIgnoredRange、readsParallelChunksAndSkipsIntermediateBytesOnSeek 交叉核对。观察于 v1.5.11，Session.verify 对有效短段也要求到达请求末端，模拟器重复首读失败。尚无手机同次 HTTP 证据。

### playback.range-read
支持流式首读与目标读取。连续消费起点和声明正确的短段，拒绝错位、越界、无进展及截断，取消过时请求，不用从头下载代替远跳。
- 正常 | 起点为零且返回 200 | 从头播放 | 单流顺序读
- 保留 | 非零请求收到 200 | 读取 | 拒绝从头丢弃到目标
- 保留 | 旧跳转尚未结束 | 再次跳转 | 旧请求取消且不交付旧数据
- 正常 | 服务每段上限 16384 | 打开 95737 字节样本 | 依次补至末尾且不重复起点
- 边界 | 非零起点且限制读取长度 | 跨逻辑块取短段 | 只交付所需区间
- 失败 | 响应不可信 | 读下一段 | 退出并释放旧流

### playback.resume-result
区分首次打开、恢复和手动跳转。恢复得到本次目标画面证据后才提示成功并恢复正常保存。失败或过期回调不覆盖原进度。
- 失败 | 历史在 420 秒 | 打开未就绪或起点已出画面但恢复未完成时失败退出 | 不提前报成功或覆盖历史
- 正常 | 历史在 420 秒 | 本次定位完成并显示目标画面 | 继续播放后恢复正常保存
- 边界 | 有待恢复的旧集 | 手动改位置或切集，旧帧迟到 | 不抢回旧目标
- 失败 | 首播未发生用户跳转 | 打开时索引读取失败 | 保留重试，不误报已执行跳转
- 失败 | 已向 420 秒发出定位但失败 | 原地重试或同集内部回退 | 新尝试保留未完成的续播目标

### playback.startup-check
新番不显示按列表、封面和媒体启动逐步核对，已证实的失败在原入口恢复，未复现分支单列。
- 正常 | 已知列表、图和样片均可用 | 从新番入口逐步点播 | 列表有对应卡片、封面可见、首帧出现

### playback.speed-picker
横竖屏点倍速可直接选择现有五档，标明当前项。仅选新档时应用到本次播放并更新按钮。取消不改变速度、播放状态或全屏状态，菜单不因控栏定时器消失，不改默认倍速。
- 正常 | 播放速度为 1.5× | 打开并点 1.0× | 先标明 1.5×，随后直接恢复原速并收起
- 边界 | 全屏已暂停 | 打开后点当前档、点外部或返回 | 各自只关闭菜单，保持全屏、暂停和原速率
- 保留 | 控栏有自动隐藏计时 | 打开菜单并等过原时限 | 菜单仍能操作，关闭后控栏恢复原有显隐
- 保留 | 默认 1.25× | 暂停时选择 2.0×，恢复播放后退出再新开播放器 | 暂停时不自动播放，恢复后使用 2.0×，新会话仍为 1.25×
- 边界 | 竖屏窄屏和横屏大字 | 依次选择各档 | 每档可达，按钮与播放器一致，邻近按钮无误触

### playback.anime-offline
引入 Android Room 2.7.0（独立 `kira_local.db`）承接离线下载索引表，实现番剧选集单集与批量离线下载（对已排队/下载中/已完成集幂等去重）、队列状态机与暂停/继续/重试/异步安全删除（「收藏 → 离线下载」与详情选集双向联动）及纯离线播放通路；满足 `targetSdk = 35` `dataSync` 前台服务权限/声明与超时优雅暂停处置、进程级共享单一 `StandaloneDatabaseProvider`、按集注入规则请求头且同时兼容 `https://` 与本地 `file:///` 清单（强制复制至 `filesDir/offline/anime/manifests/`）的零反射下载执行、前台在线播放优先抢占嗅探让出，以及播放器命中已完成离线剧集时（不论是否携带播放规则）均优先走纯离线只读分支（绕过 `WebViewStreamSniffer` 与 `ParallelRangeDataSource`、禁用 `HlsParallelPrefetcher`、`autoFallbackStep` 与断网弹幕重连，精准写回该集序号与标题续播历史，文件损坏时呈现离线专属恢复提示）
- 正常 | 已选定含自定义 `Referer`/`User-Agent`/Cookie 的番剧源（含 HTTPS MP4 与本地重写 `file:///` m3u8 两种样本） | 选集 Tab 批量勾选 2 集下载完成（含重复勾选幂等校验），随后在断网条件下分别从「收藏 → 离线下载」（`rule == null`）与详情「选集」（`rule != null`）起播第 5 话 | 本地 `file:///` 清单复制到 `filesDir/offline/anime/manifests/` 后下载完成写入 `kira_local.db`；双入口均优先命中纯离线只读 `CacheDataSource` 绕过嗅探/`ParallelRangeDataSource`/预取/在线回退与弹幕重连，正确写出第 5 话序号与标题续播历史
- 边界 | 后台正在批量嗅探下载第 2 集时，用户前台点击在线播放；或下载服务触发 Android 15 `dataSync` 超时回调、后台启动受限异常、通知权限被拒及暂停/继续 | 发起前台起播、注入超时/异常/拒权并执行暂停继续 | 前台播放抢占取消后台嗅探使受让集回归 `QUEUED`；超时与暂停优雅落盘 `PAUSED` 保留分片可续传；后台启动受限与拒权均优雅降级提示不崩溃
- 失败 | 同批 2 集下载中第 1 集遇挑战/403 失败；另分别在 `RESOLVING`/`DOWNLOADING` 与 `COMPLETED` 态删除任务；以及模拟已离线文件损坏起播 | 观察批处理、删除回调清理与损坏离线起播 | 失败集落盘 `FAILED` 且不阻断同批他集、支持重试；进行中删除立即取消嗅探无僵尸写回，已入队删除经 `onDownloadRemoved` 后清零 Room/缓存/清单无孤儿文件；离线损坏提示离线专属恢复文案不走在线回退
- 保留 | 用户播放未离线下载的在线 HLS 或 MP4 剧集 | 正常在线起播、拖动远跳与触发续播 | 在线播放完全沿用既有 `ParallelRangeDataSource`、在线流缓存、并发预取、续播目标画面证据与五档倍速行为零退化

### playback.domain-storage
扩展 `SettingsSubRoute.STORAGE` 为基于 `StorageDomainRegistration` 动态驱动的对称分域「存储与离线管理」，物理隔离各域离线目录（`filesDir/offline/{domainId}`）、在线流缓存目录（`cacheDir/stream/{domainId}`，支持运行时无死锁动态调整容量上限并立即驱逐超出部分且按开放前缀键持久化）与封面/目录缓存目录（`cacheDir/meta_cover/{domainId}/{catalog_ttl,covers}`）；全进程统一 `SingletonImageLoader` 返回番剧域实例并与音乐域 `ImageLoader` 共享单一 `MemoryCache`（维持 25% 堆上限不翻倍）；切换新目录后后台一次性幂等清理旧版 `kira_exo_media_cache`、`kirastream_catalog_ttl` 与 `kira_image_cache` 临时目录；未装配离线引擎的域呈现轻量说明不误跳不崩溃，任何分域清理临时缓存操作均拒绝且绝不触碰用户库、已安装规则、设置键或离线媒体
- 正常 | 设置页「存储与离线管理」已注册番剧与音乐双域，番剧域含离线文件、在线流缓存、封面与目录缓存 | 查看分域统计、多线程并发写流缓存同时调低上限再调高上限、再点击清理番剧临时缓存并继续写入新缓存 | 调低上限无死锁即时按 LRU 顺序驱逐超出部分，调高不误删；清理后番剧流与封面目录归零且同一 `SimpleCache` 可继续正常写入，番剧离线目录、用户库、25 既有设置键与音乐域目录丝毫不受影响
- 边界 | 设备升级残留三大旧临时缓存目录及受保护用户文件；初始化双域 Coil `ImageLoader` 与 `SingletonImageLoader`；且连续两次触发 `KiraStreamApp.reloadContainer()` | 首次启动执行旧目录清理与双域图片加载，随后两次修改 `apiBaseUrl` 触发 `reloadContainer()` | 仅白名单三大旧目录被一次性幂等清理（部分失败不置完成标、不误删新目录与 `filesDir/*`）；`SingletonImageLoader === animeImageLoader` 且与 `musicImageLoader` 共享唯一 `MemoryCache`；`reloadContainer()` 仅关旧 `HttpClient` 不重建单锁 `SimpleCache`/`StandaloneDatabaseProvider`/Room
- 失败 | 音乐域在 M1 未装配 `OfflineDownloadEngine`（`null`）；且模拟缓存目录存在短暂被占用文件导致清理失败 | 打开存储管理点击音乐域与调节音乐流缓存上限，并触发受阻域清理 | 音乐域显示零离线与 M2 开放说明（无错跳番剧列表或死按钮），流上限偏好按开放前缀键独立保存；清理受阻返回受控失败并保留真实剩余字节不虚报归零
