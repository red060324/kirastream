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
将 `SettingsSubRoute.STORAGE` 对称分域「存储与离线管理」升级为番剧与音乐双域全能力就绪：`KiraStreamApp` 复用 `:core-music` 的 `MusicDomainId`/`MusicStorageRegistration`，为音乐域装配真实 `onlineMusicCache`（`cacheDir/stream/music/` + `DynamicLruCacheEvictor` + 共享唯一 `standaloneDatabaseProvider`）、`musicOfflineManager`（`filesDir/offline/music/`）与 `musicImageLoader`（`cacheDir/meta_cover/music/covers/` + 歌词缓存 `cacheDir/meta_cover/music/lyrics/`，与 `animeImageLoader` 共享单一 25% `sharedImageMemoryCache`）；修复 `SettingsScreen.kt#L728` 透传目标 `DomainId` 使点击番剧/音乐「管理离线」均精准跳转「收藏 → 离线下载」对应域分段；全部音乐界面与候选面板显式使用 `MusicCoverImage`（`app.musicImageLoader`，不经 `previewUrl`）零裸 `AsyncImage` 严禁串写番剧缓存目录，清理临时缓存后同一缓存/加载器可立即继续读写；拆分 `hasOfflineEngine` 与 `hasStreamCache` 并清理 M1 硬编码文案使未装配引擎的通用域呈现业务无关降级说明，分域清理临时缓存继续硬拒绝并绝不触碰 `USER_LIBRARY`（追番、历史、红心、歌单、已安装规则、已导入音源）与 `OFFLINE_MEDIA`（番剧/音乐离线文件）
- 正常 | 「我的 → 存储与离线管理」已注册番剧与音乐双域且两域均含离线文件、在线流缓存与封面/歌词缓存 | 分别调节音乐与番剧在线流缓存上限、点击番剧与音乐域「管理离线」、经音乐各界面加载封面并抽色、点击音乐域「清理临时缓存」并在清后立即继续读写缓存 | 音乐流上限无死锁即时驱逐超出部分；番剧与音乐「管理离线」因 `DomainId` 透传分别精准定位双域离线对应分段；全部音乐封面仅写入 `cacheDir/meta_cover/music/covers/` 且 `anime/covers/` 为空（零裸 `AsyncImage`、双域共享唯一 25% `MemoryCache`）；清临时缓存后同一 `onlineMusicCache`/`musicImageLoader`/歌词目录可立即继续读写，离线音频、红心、歌单、已装脚本与番剧全部文件丝毫无损
- 边界 | 注册未装配离线/流引擎（`offlineEngine == null`、`streamCache == null`）的第三测试域验证存储页业务无关降级文案；连续两次触发 `KiraStreamApp.reloadContainer()` | 检查通用域卡片文案与 `reloadContainer()` 前后单锁实例引用 | 通用域显示业务无关降级说明（不含历史 M2 字样）不误跳不崩溃；两次 `reloadContainer()` 仅关旧 Ktor `HttpClient`，不重建 `onlineAnimeCache`/`onlineMusicCache`/`offlineAnimeCache`/`standaloneDatabaseProvider`/Room 与进程级 `musicPlaybackController`

### playback.music-player
落地 Android 15 合规音乐后台播放服务（声明 `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 与 `mediaPlayback` `MediaSessionService` + 携带恢复意图的 `sessionActivity`、`ForwardingPlayer` 暴露锁屏/通知队列切歌与按需解析桥接、标准 `AudioAttributes` 系统焦点 + `MediaFocusCoordinator` 进看番自动暂停、`KiraStreamApp` 进程级持有单锁 `onlineMusicCache` 且服务销毁绝不释放该缓存、按曲目构造独立 `MediaSource` 承载每曲请求头与稳定 `customCacheKey` 防签名 URL 缓存失效且区分音质、本地离线 `file:///` 物理绕过 `CacheDataSource`、快速切曲/切音质/换源取消过时解析防乱序覆盖、进程级持有 `SleepTimer` 跨页不失效且兼容 `REPEAT_ONE` 下的 `END_OF_TRACK` 与取消）及沉浸无突兀底栏的全屏音乐播放页：集成 `MaterialKolor` 按封面动态取色（封面经显式 `musicImageLoader` 与下采样软件 Bitmap 抽色防串写与 OOM，叠暗色渐变保对比度，退出还原系统栏图标色）、封面↔沉浸双语滚动歌词（点击歌词行定位、源歌词优先/LRCLIB 回退、纯音乐与失败重试态）、顶部音质胶囊（在线切音质保进度且失败不断播，离线态只读提示不中断）、右上「更多」含显式人工换源（仅限当前曲目切换同平台已装脚本或跨五平台搜索由用户手选新 `AudioTrackKey`，零暗箱替换）与定时关闭、右侧并列 `♥`/`＋`（排除只读歌单且内嵌「新建歌单并加入」）/`⬇`（按当前音质下载且五态点击确定无误删）及播控/模式/待播队列
- 正常 | 用户进入全屏音乐播放页（无底栏），曲目含封面、双语时间轴歌词、多音质与待播队列；开启单曲循环 `REPEAT_ONE` 并设定时关闭「播完当前曲」，另测定时倒计时离开全屏页及中途设为 `OFF` 取消，并快速连切曲目/音质 | 切换封面↔双语歌词并点歌词行定位、点音质胶囊切换音质、执行进程级 `SleepTimer` 全模式验证、快速连切曲目、点击右侧并列 `♥`/`＋`（含无自建歌单时「新建歌单并加入」）/`⬇`（按当前音质）并退出全屏回浅色页 | 无底栏且退出全屏还原系统状态栏图标色；`MaterialKolor` 经 `musicImageLoader` + 下采样软件 Bitmap 取色并带暗色对比遮罩；切音质保进度且同曲异签名产出一致 `customCacheKey`、异音质产出不同 key；快速连切取消旧解析不乱序覆盖；`REPEAT_ONE` 下「播完当前曲」准确拦截循环暂停，离开全屏倒计时仍生效且 `OFF` 取消有效；`♥`/`＋`（内嵌新建且不含只读）/`⬇` 五态交互确定
- 边界 | 点击全屏页右上「更多 → 换源」；或离线播放本地音轨时点击音质胶囊；或在线切音质遇上游失败/不支持；或无封面/无源歌词回退 LRCLIB；或断网起播已离线曲目 | 分别执行仅当前曲目切同平台脚本、跨五平台手选新候选 `AudioTrackKey`、离线态点音质胶囊、在线切音质失败、无封面/LRCLIB 回退与断网离线播歌 | 换源全程显式人工选择且同平台切脚本不篡改全局默认脚本，切至新 `AudioTrackKey` 后红心/下载如实对应新键且不改旧歌单；离线态点音质胶囊只读提示不中断播放；在线切音质失败保持原音频不断播；无封面平滑回落种子色；断网离线经 `DefaultDataSource` 直读物理绕过 `CacheDataSource`（`onlineMusicCache.cacheSpace == 0L`）
- 失败 | 后台音乐服务 `KiraMusicService` 在 Android 15 运行，检验 Manifest 权限/服务与 `ForwardingPlayer` 锁屏切歌、系统音频焦点丢失、服务 `onDestroy()`、音源 403 失败与导入语法损坏 `.js` 脚本 | 核查合并 Manifest 与服务配置、触发锁屏切歌、焦点丢失、服务销毁后二次播歌、403 失败与损坏脚本导入 | Manifest 具备 `FOREGROUND_SERVICE_MEDIA_PLAYBACK`、`mediaPlayback` 与携带恢复意图的 `sessionActivity`；`ExoPlayer` 启用 `USAGE_MEDIA`/`CONTENT_TYPE_MUSIC` + `handleAudioFocus=true`；`ForwardingPlayer` 正确触发按需解析下一首；服务 `onDestroy()` 不释放进程级 `onlineMusicCache`；403 呈现脱敏错误与「重试 / 换源」；损坏脚本在独立临时沙盒被拒且不污染活动沙盒

### playback.music-offline
复用既有 Room `offline_downloads` 表（`domainId = "music"`，不改原表结构，使用 SHA-256 防路径穿越安全文件名与相对路径）与 KMP 可复用 HTTP Range 断点续传文件引擎（`Semaphore(2)` 并发上限），实现单曲离线下载落盘 `filesDir/offline/music/tracks/`、幂等去重、暂停/继续/重试/安全删除（`cancelledIds` + `cancelAndJoin()` 取消屏障防僵尸写盘）/损坏重下（先清后入队兼容既有 `DownloadStatePolicy`）与断网纯离线播放（本地 `file:///` 直读物理绕过 `CacheDataSource` 与脚本解析）；落实一次性串行栅栏 `ensureReconciled()` 冷启仅将 `domainId = "music"` 僵尸 `RESOLVING`/`DOWNLOADING` 任务收敛为 `PAUSED`（绝不误伤番剧任务）并清理孤儿 `.part`、续传/重试遇短时效签名 URL 失效时按原 `AudioTrackKey` 同源重解析（严禁跨源替换）、严格区分 `206 Content-Range` 起点/总长校验追加（兼容首次未知总长回填）与 `200 OK` 截断重写及原子重命名前 `totalBytes` 完整性校验防截断损坏、无播歌退后台断链优雅降级 `PAUSED` 保留断点、本地文件异常缺失或损坏时展示离线专属恢复提示，并将「收藏 → 离线下载」升级为支持番剧与音乐双域分栏/上下文默认域/存储页定向域、进度控制与双域离线直播的统一管理视图
- 正常 | 已激活支持目标平台的洛雪音源，单曲文件支持 HTTP 206 Range 断点续传，且「收藏 → 离线下载」同时存在番剧与音乐离线项 | 点击 `⬇` 发起下载（含重复点击幂等校验与含 `../` `trackId` 安全路径验证），40% 时暂停再继续完成，随后断网删除音源脚本并在双域「收藏 → 离线下载」分别切换起播番剧与音乐离线项 | Room `offline_downloads` 写入 `domainId="music"` 且安全落盘 `filesDir/offline/music/tracks/` 零路径穿越；暂停续传字节逐一校验完整；双域离线页按上下文记忆默认选域且各自隔离展示并成功纯离线起播
- 边界 | 预置 `domainId="music"` 与 `domainId="anime"` 的 `DOWNLOADING` 僵尸行及孤儿 `.part` 执行冷启收敛；续传时首 URL 403；另分别测试 `200 OK`、未知 `totalBytes` 回填的 `206`、偏移/总长错位 `206` 与提前 EOF 截断流 | 执行 `ensureReconciled()` 冷启恢复、403 同源重解析、`200` 续传与异常 `206`/EOF 响应 | 冷启仅收敛音乐僵尸行为 `PAUSED` 并删孤儿 `.part`，**番剧进行中行零修改**；403 仅按原 `AudioTrackKey` 同源重解析；`200 OK` 截断 `.part` 从 0 重写保完整；未知总长由 `206` 正确回填，偏移/总长错位 `206` 与提前 EOF 截断流均拒绝落 `COMPLETED`
- 失败 | 已 `COMPLETED` 的离线音乐文件被外部删除或损坏后触发起播与「重新下载」；在 `RESOLVING` 与流写入挂起屏障点并发调用 `remove(id)`；模拟无播歌退后台流中断 `IOException` | 触发损坏起播与安全重下、屏障并发删除及网络中断 | 缺失/损坏展示离线专属恢复提示，点「重新下载」经先删后入队成功重下（零修改 `DownloadStatePolicy`）；屏障删除后放行迟到协程，Room 零僵尸复活、`.part` 与目标文件零残留；流中断落盘 `PAUSED` 保留 `.part` 断点

### playback.web-player-and-danmaku
交付浏览器合规放映室与实时弹幕能力：支持用户主动选择的本地视频文件、无防盗链普通 HTTPS MP4/WebM 直链、允许 CORS 的 HTTPS HLS（`.m3u8`，Safari/iOS WebKit 优先原生 HLS 不加载 `hls.js`，其余支持 MSE 的 Chrome/Edge/Firefox 按需动态加载 `hls.js` 经 MSE 播放并附异步切源取消守卫与导入失败降级；`hls.js` 忽略非致命 `fatal: false` 瞬态事件，致命 `NETWORK_ERROR` 及其他非媒体致命错误立即销毁并分类提示，致命 `MEDIA_ERROR` 至多恢复 1 次失败即销毁提示）与按需触发的后端演示流（MVP `<video>` 不设 `crossOrigin`；HTTPS 下拦截 `http://` 混合内容与非法协议；媒体失败按网络/CORS/解码/源不支持分类提示，本地文件刷新失效时提示重选并保进度，严禁服务端流代理）；以精确对齐 Android 64 位整数回绕、UTF-16 码元遍历、Unicode 归一化与无符号右移 `ushr(1)` 的 `episodeId` 算法拉取全集历史弹幕（`?all=1`，兼容负数外部 `id` 与 >32 位雪花 `id`）与 5 秒高能热力图（点击热力图定位进度，拉取空/失败不阻断视频且可重试），经 HTTP 发送弹幕并反馈 `400` 校验错误同时无论 WS 广播与 HTTP 响应到达先后均按 `id` 去重，实时展示 `room_stats` 在线人数，提供基础弹幕开关与无重叠纯文本多轨渲染（支持向后 `seek` 重置游标与 3000 条规模流畅检索，暂停/关开关/切后台停帧）；切源、切集、换本地文件或组件卸载时确定性调用 `hls.stopLoad()/detachMedia()/destroy()` 并释放视频源、ObjectURL、WebSocket、观察器、在途请求、定时器与动画帧
- 正常 | 进入某剧集放映室，分别加载本地视频文件、普通无 CORS 头 HTTPS MP4 直链、以及允许 CORS 的 HTTPS `.m3u8` 流（覆盖 Chrome/Edge/Firefox 仅 MSE 分支、以及现代 macOS/iOS Safari 同时具备原生 HLS 与 MSE 的双真分支）；后端返回全集弹幕（`?all=1`，含 3000 条样本与负数外部 `id`）、热力图并开启弹幕 WS（推送 `room_stats`） | 起播三类源、点击热力图定位（含向后 seek `1200s -> 10s`）、分别测试“HTTP 先回/WS 后到”与“WS 先到/HTTP 后回”发送弹幕、切换弹幕开关并观察渲染 | `<video>` 不设 `crossOrigin`；`.m3u8` 在 Safari 双真场景优先直挂 `video.src` 且零 `hls.js` 导入，仅无原生 HLS 且支持 MSE 时动态加载 `hls.js` 挂载；64 位 `BigInt`（含负哈希向量）与 Kotlin 黄金值逐位一致；两种竞态下按 `id` 去重弹幕总数均仅增 1；在线人数随 `room_stats` 更新；3000 条正/反向 seek 准确回显且查询显著快于全量线性扫描；无重叠纯文本绘制且关开关/暂停/隐藏时停帧
- 边界 | HTTPS 页面下用户输入 `http://` 直链（含 `http://.../a.m3u8`）或 `javascript:` URL；演示流/直链分别触发网络/解码/源不支持三类 `MediaError`，以及 `hls.js` 触发非致命 `fatal: false` 瞬态错误、致命 `NETWORK_ERROR`（CORS/403）、致命 `MEDIA_ERROR`（至多恢复 1 次）、致命 `OTHER_ERROR` 兜底、动态 `import('hls.js')` reject 与异步 `import('hls.js')` 未完成即切源、本地文件页刷新失效、含 `<img src=x onerror=alert(1)>` 弹幕；同集换源（HLS->MP4 / 文件 A->B）、切集及卸载放映室 | 触发安全校验、媒体与 `hls.js` 各类错误、异步切源竞态、刷新恢复、渲染与切换/卸载 | 混合内容与非法协议提前拦截；`hls.js` 非致命事件不销毁不中断播放；三类 `MediaError` 与 `hls.js` 致命 `NETWORK_ERROR`/`OTHER_ERROR`/二次 `MEDIA_ERROR`/模块加载失败均给出可读分类提示且致命失败立即销毁 `hls.js` 不死循环；异步 `import('hls.js')` 返回前已切源则直接跳过挂载不泄漏；本地刷新失效提示重选并保进度；弹幕纯文本绘制零 XSS 节点；切源/换文件/切集/卸载确定性调用 `hls.stopLoad()/detachMedia()/destroy()`、清理 `<video>`、ObjectURL、WS、`ResizeObserver`、`AbortController`、定时器与 `rAF`，旧 WS 残余帧不污染新集
- 失败 | 历史弹幕 `?all=1` 或 `/heatmap` 返回空数组/`429`/`503`；发送非法弹幕返回 `400 INVALID_PARAM`；弹幕 WS 断开连接；浏览器既不支持 MSE 也不支持原生 HLS 时尝试加载 `.m3u8` | 触发拉取失败、发送失败、WS 断连与无 HLS 能力播放 | 拉取空/失败不阻断视频播放且弹幕区提供重试；发送明确展示 `400` 校验原因；WS 断连不影响本地视频继续播放并展示断连状态；无 MSE 且无原生 HLS 时明确提示浏览器不支持 HLS 并引导换源

### playback.web-watch-party
交付浏览器端一起看房间协作能力：支持输入合法 `http(s)://` 演示流或直链（含 CORS `.m3u8`）与昵称创建房间（本地 `blob:` 文件明确禁用建房，建房失败可重试，前端基于当前 Web 域名生成 `/watch-party/:code` 分享链接）、凭 6 位房间码或直达 URL 加入房间、实时展示成员在线态与纯文本聊天记录（聊天与发送者名严禁原始 HTML 注入）、同步远程 `play`/`pause`/`seek` 状态（端到端接入 `canplay` 缓冲防回声与 8s 兜底及大偏差自动校准；浏览器 `Autoplay Policy` 拒播时抑制反向暂停广播并提示手动恢复）；当房间携带原生自定义 `referer`/`userAgent` 或直链/HLS 无法直连解码时，按根因透明提示边界并禁用空视频误发同步，支持留在房间聊天/进度同步或复用放映室本地文件入口挂载跟播（就绪后防回声静默对齐）；仅显式点击退出房间时发主动退房（WS 在线发 `"leave"` 等待服务端断开并短超时兜底，离线回退 `POST /leave`），刷新/路由卸载/切后台不发 `"leave"`（同时确定性清理本地 `hls.js`/媒体句柄/ObjectURL/WS/定时器），凭 `sessionStorage` 单标签持久 `clientId` 在回前台/联网时先经 HTTP `GET /rooms/{code}` 探测（遇 `404` 立即停重连并提示过期）再建立 WS 重连接管
- 正常 | 用户持有合法 `https://` 直链（含允许 CORS 的 `.m3u8`）建房（含默认/自定义昵称），第二端经 Web 分享链接 `/watch-party/:code` 加入；另模拟受浏览器 `Autoplay Policy` 拦截远程 `play` 抛出 `NotAllowedError` | 房主与成员互发含 `<img src=x onerror=alert(1)>` 的聊天、触发远程 `seek`/`play`/`pause`，观察缓冲防回声接线、20s 漂移校准与拒播处理 | 建房生成基于 Web 域名的 `/watch-party/:code`；聊天与发送者按纯文本渲染零 XSS；远程 `seek` 至 `canplay` 前（8s 兜底）实际出站 WS `sync` 帧为 0，就绪后本地操作恢复同步；大偏差自动对齐；`NotAllowedError` 时抑制反向暂停广播并提示手动点击恢复
- 边界 | 加入 Android 创建的携带非空 `referer`/`userAgent` 的房间（或无 CORS `.m3u8` 触发 `hls.js` 网络失败）并复用放映室挂载本地视频跟播；本地文件模式下查看建房入口；同浏览器双标签打开同一房间；依次触发 `beforeunload`/`pagehide`、路由卸载、`visibilitychange`（隐藏->可见）及 WS 在线/离线两种状态下的显式「退出房间」 | 操作受限房间、本地跟播、双标签、刷新/卸载与显式退出 | 受限房立显边界提示且禁空视频同步，挂载本地文件 `canplay` 后静默对齐房间实时进度；本地模式禁建房；双标签 `sessionStorage` 各自独立 `clientId` 不互踢；刷新/路由卸载/切后台零 `"leave"` 且清理重连定时器，回可见态凭同 `clientId` 重连；WS 在线显式退出发 `"leave"` 等待断开（短超时兜底），离线显式退出调 `POST /leave`
- 失败 | 输入不存在房间码（`GET` 返回 `404`）；建房 `POST` 返回 `400`/`429`/`503`；已连接房间遇 WS 异常关闭（标准 `CloseEvent code=1006`）后 HTTP 探测 `GET /rooms/{code}` 返回 `404` | 触发加入失败、建房失败与断线探测销毁 | 建房失败展示原因可重试；进房 404 提示房间不存在；WS `1006` 经 HTTP 探测确认 `404` 后彻底停止退避重连并提示房间已过期

### playback.web-progress-sync
交付跨端观看进度同步与五端清晰边界：默认纯本地记录观看进度（首次匿名访问零 `/api/v1/sync/*` 网络请求），仅在用户显式输入或一键生成高熵 `ks_` 同步 ID 开启云同步后复用 `GET/PUT /api/v1/sync/progress/{episodeId}`（首次 `404` 归一化为 `version = 0`）与 `GET /api/v1/sync/history` 展示同步历史与续看入口（第 1/2 段反解 `bgmId` 关联详情，第 3 段单向哈希诚实展示 `#episodeId`/设备/时间；点续看进入放映室带入待恢复 `positionMs`，无直链时引导选源就绪后自动跳转）；按每 `(profileId, episodeId)` 单飞串行队列执行 CAS 乐观锁写入（含暂停/离页落盘、`409 VERSION_CONFLICT` 吸收 `latest.version` 含零值边界有界收敛及切集/切 ID 过期响应丢弃）；严守无鉴权安全护栏——绝不读写 `""`、`"default"`（忽略大小写）或全库通配 `"*"`，同步 ID 校验对齐 Android `^[a-zA-Z0-9_-]{3,64}$`（支持生成 `ks_` + 16–24 位 hex 高熵 ID、查看复制、切换与关闭解绑退出路径不丢数据，严禁写入 URL 或日志，界面明示无密码共享风险），本地存储读写具备受限环境内存降级；全站严格隔离原生端/管理端边界（不含音乐 Tab/抓歌/洛雪脚本、Kazumi 抓源、离线下载、16MB 指纹、暂缓增强或 Admin 治理）
- 正常 | 用户首次匿名访问播放视频；随后在跨端同步页一键生成/输入合规独立 `ks_` 同步 ID 开启云同步（新剧集 `GET /progress` 返回 `404` 归零），先后经历暂停/离页落盘、打开 `/sync` 历史页点击第 1/2 段与第 3 段条目续看，以及并发写触发 `409 VERSION_CONFLICT`（含 `latest.version === 0` 与连续冲突）与切集在途过期响应 | 观察匿名访问行为、执行同步 ID 生成/复制/切换/解绑、历史续看、CAS 409 与并发/切集竞态 | 首次匿名访问纯本地记录且零 `/api/v1/sync/*` 网络请求；开启云同步界面明示无密码共享风险、生成 `ks_` + 16–24 位 hex 且支持查看复制与解绑退出不丢数据；历史页第 1/2 段反解 `bgmId` 并附详情入口、第 3 段诚实展示 `#episodeId`/设备/时间，点击跳放映室带入 `positionMs` 引导选源就绪后自动跳转；单飞串行写队列遇 `409` 有界收敛，切集丢弃旧剧集在途响应
- 边界 | 浏览器处于 `localStorage`/`sessionStorage` 抛 `SecurityError`/`QuotaExceededError` 受限环境；用户尝试输入 `""`、`"   "`、`"default"`、`"DEFAULT"`、`"*"`、`" * "`、超短/含空格或非法符号作为同步 ID | 初始化存储模块并提交各类非法同步 ID | 存储层自动降级内存运行零崩溃；所有不满足 `^[a-zA-Z0-9_-]{3,64}$` 或为 `"default"`/`"*"` 的输入均被前端硬拦截且零 `/api/v1/sync/*` 请求，URL 与日志不含 `profileId`
- 保留 | 静态审计 `apps/web` 路由、源码与依赖清单 | 扫描原生专有能力、音乐模块与管理端越界引用 | 零音乐 Tab/抓歌/洛雪 `.js`、零 Kazumi 抓源/Electron/KMP、零 Admin 路由或服务端媒体代理代码
