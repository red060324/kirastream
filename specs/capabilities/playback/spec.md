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

### playback.music-transition
两入口切新曲停止旧媒体，从零开始，仅现行请求更新应用与系统，同曲合法断点保留。
- 正常 | A 播至 83 秒 | 分别点列表 B、应用下一首、下拉下一首 | A 停止，B 加载从零，出声后各端同步
- 失败 | A 切 B，B 等待或失败 | 注入 A 的位置、错误、结束与延迟启动 | 不跳 C、不重启 A，失败只属于 B
- 边界 | A→B→A 快切 | 逆序返回并在另一轮清空会话 | 只采纳最后请求，清空后保持静止
- 保留 | 同曲在 42 秒 | 暂停恢复、手动重试、切音质或同平台脚本 | 按本曲原有断点规则继续，换质解析失败保留原流

### playback.music-progress
全屏细轨显示已播与缓冲，小圆点拖动只作用于当前播放实例。
- 正常 | 当前曲已播 20 秒、缓冲 35 秒、长 100 秒 | 拖到 60 秒松手，再拖回零 | 圆点跟手，缓冲与已播可辨，松手按新位置更新
- 边界 | 拖动 A 未松手 | 切到时长未知的 B 后松手 | 旧手势失效，未知时长不显示虚假比例

### playback.music-start
完整离线优先，相同加载中的重复点播不重启解析，独立加载按同源渐进播放，隔离不同资源。
- 正常 | 首次在线点播，无可用缓存 | 延迟音频尾部，阻塞歌词 | 解析完成即按需读流，尾部和歌词均未返回时可起播
- 边界 | 同一列表同一项在线解析尚未返回 | 重复点播该项后放行 | 沿用进行中的解析，只有一次启动，切歌命令不合并
- 失败 | 缓存存在洞、读中驱逐或身份不符 | 切脚本版本、换曲或偏好音质降级后重播 | 独立解析不能拼接旧字节，无法确认时同源加载或明确失败
- 保留 | 完整下载或登记完成但文件丢失 | 断网点播 | 完整文件可播，丢失沿用恢复提示

### playback.music-failure
首次及重复点播区分解析等待阶段与取流失败，保留手动同源重试，取消不抢播。
- 失败 | 冷播被阻塞 | 分别阻塞初始化、排队、脚本返回，另测空地址与音频 HTTP 403 | 区分超时阶段、解析失败和音频请求失败，结束等待
- 正常 | B 解析失败后服务恢复 | 点击已有重试 | 同源重新请求，成功清错并播放 B
- 保留 | 旧解析等待中 | 切新歌、暂停、进看番或销毁服务 | 取消不报失败，迟到结果不能抢播

### playback.music-cache
同曲可信完整缓存直接播放，部分缓存按需续读，绝不拼接异版。
- 正常 | 完整覆盖且允许复用 | 清直链并关闭解析端后重播 | 缓存直接出声，解析和音频网络计数均为零
- 边界 | 中间缺段或读取时驱逐 | 播放到洞并拖至远端，分别返回正确 206、错位 206、200 和异版 | 同版只补缺段，错位拒绝，忽略范围或变版不拼接，失败可重试

### playback.music-link
复用有效同源直链，确认过期时刷新一次，保留本曲位置。
- 正常 | 无完整缓存且直链仍有效 | 重播后在 42 秒遇明确过期信号 | 命中不取链，失效仅刷新一次，同版从断点继续
- 边界 | 刷新再次过期、普通拒绝或切歌 | 分别重复过期、返回权限 403、刷新中切 B | 不循环，权限错误零重试，旧结果不启动，不换源

### playback.music-next
当前稳定播放后只为下一首预解析，在允许网络上预取开头，前台点播优先。
- 正常 | 非计费网络顺序或随机播放 | 稳定播放后自动切歌或手动下一首 | 只预取一个候选，命中复用开头，实际下一首与候选一致，从零开始
- 边界 | 计费网络、单曲循环、定时结束或队列变化 | 变更模式、脚本、音质，切看番或点其他歌，另测预取失败 | 受限时无后台取流，失效任务取消，失败不打断当前或阻塞前台

### playback.music-restore
重启恢复一份队列和本曲断点，默认暂停，用户明确播放才继续。
- 正常 | 队列含两次 A，停在第二个 A 的 42 秒 | 暂停写入后杀进程重开，再点击播放或下一首 | 顺序、索引、模式、音质与断点一致，点击前静音，继续从断点，下一首从零
- 边界 | 清空、过期写入、损坏或越界 | 分别写入后重开，并在读取中点新歌 | 无旧队列复活、错曲或自动响，坏记录安全丢弃，显式操作优先

### playback.music-probe
网易、QQ、酷我、酷狗、咪咕并行取样，逐项回显脚本测活结果。
- 正常 | 五平台均受支持，单平台慢 | 运行两次并记录首项与总耗时 | 快项先展示，复用有效样本，五项均结束，受控耗时低于串行基线
- 边界 | 单平台取样或执行超时，脚本仅支持部分平台 | 分别等待、退出页面、删除脚本和切换脚本 | 单项失败不取消其他项，不支持不误报，外部取消无迟到结果

### playback.music-wy-list
网易云详情、导入和刷新拉全授权可见歌曲，按上游顺序展示，保护只读快照。
- 正常 | 首批只有十首，可见 ID 共 237 首 | 打开、导入、刷新，模拟乱序响应和重复 ID | 全部可见唯一曲目按首次位置排列，导入仍只读可复制
- 边界 | 缺页、不可见曲目、权限限制或响应循环 | 中批失败后重试，另从榜单和测活取小样本 | 标识受限或未完成，未完成不覆盖旧库，重试补齐，小样本不全量拉取

### playback.music-discover
发现页展示当前平台动态歌单，支持手动刷新、空态和失败重试。
- 正常 | 五平台各有不同的两批数据 | 逐平台首次进入、刷新、打开新卡片 | 展示对应平台最新顺序和封面标题，详情平台及 ID 正确
- 边界 | 旧平台迟到、同平台失败或成功空列表 | 切换并逆序返回，再重试 | 无串台，失败标明旧内容可重试，无旧数据给失败态，成功空列表清旧卡

### playback.music-stream-guard
在播放首包响应（`MusicStreamRequest`/`MusicStreamCache`）与离线下载首包响应（`MusicOfflineManager`）原地校验音频响应类型：对所有 HTTP `200`/`206` 响应拒收 `text/*`、`application/json`、`application/xml`、`application/xhtml+xml`（忽略大小写与参数）；严格仅在逻辑偏移为 `0`（播放 `position == 0`；离线 `status == 200` 或 `status == 206` 且 `resumeOffset == 0`）且 `Content-Type` 为空或 `application/octet-stream` 时检查首包前 64 字节（跳过 UTF-8 BOM 与前导空白），命中 `<!DOCTYPE`/`<html`/`<?xml`/`{"code"`/`{"msg"`/`{"error"`/`{"status"` 即拒收并立即关闭连接，不写入流缓存、不提前截断既有 `.part`、不落 `COMPLETED` 且终态失败时清理残片归零已下载字节；播放端抛类型化 `MusicStreamNonAudioException`，`KiraMusicService` 的 `DefaultLoadErrorHandlingPolicy` 遍历异常 `cause` 链对 `MusicStreamNonAudioException` 返回 `C.TIME_UNSET` 零退避重试立刻交由控制器处理；合法 `audio/*`、`video/*`、二进制 `application/octet-stream`、空类型流与非零偏移 `206` 分片零额外 HTTP 请求、零字节丢失直接放行，同时保留 `https -> http` 禁降级重定向与既有 `Content-Range`/ETag 校验
- 正常 | 播放与离线下载指向合法 `audio/mpeg`、二进制 `application/octet-stream`（ID3 头）、空 `Content-Type` 音频流，以及非零偏移 `206` 中间块恰好含 `<!DOCTYPE` 字节序列 | 分别发起在线起播、非零偏移续读与离线下载 | 全部直接放行且经 64 字节首包预读后读出字节与源流逐字节一致（零丢字节）；单曲首包 HTTP 请求计数严格等于 1；离线正确落盘 `COMPLETED`
- 失败 | 上游返回 `HTTP 200 application/json`（83 B）、`HTTP 200 TEXT/HTML; charset=utf-8`（107 KB）、伪装 `application/octet-stream` 带 UTF-8 BOM + 空白 + `<!doctype html>`、以及包装在 ExoPlayer 异常内的 `MusicStreamNonAudioException`；另测离线 `resumeOffset > 0` 续传遇伪装 `200 octet-stream` HTML | 分别发起在线起播与离线下载/续传 | 播放端立即关闭连接抛 `MusicStreamNonAudioException`、`DefaultLoadErrorHandlingPolicy` 遍历 `cause` 链返回 `C.TIME_UNSET` 零退避重试、上游请求数为 1 且流缓存增量字节为 0；离线首包校验先于 `truncatePart`，终态失败清理 `.part`（残片为 0）并归零 `downloadedBytes`、绝不标 `COMPLETED`
- 保留 | 上游返回 `https -> http` 302 降级重定向或错位 `206 Content-Range` | 发起在线起播与离线续传 | 既有降级重定向拦截与范围校验依然准确拒绝，不退化

### playback.music-loading-debounce
活跃加载态（`isResolving` 或 `isBuffering`）在 `MiniPlayerVisibilityPolicy` 与全屏播放页均视为播放意图（迷你条保持展开播放态而非落入暂停+关闭 `X` 或误隐藏）；全屏播放页（`MusicPlayerScreen`）与迷你播放器（`MiniPlayerBar`）的播放按钮在进入加载态时施加 300 ms 延迟显圈防抖：连续加载未满 300 ms 期间显示暂停图标、不展示带专属标记的 `CircularProgressIndicator`，且全程响应点击暂停立即取消加载；连续加载满 300 ms 后平滑显示转圈；一旦起播完成、暂停、报错或切歌导致 `state.instance` 变更，立即取消并重置计时器，绝不残留错误转圈；仅真正暂停/出错且不在加载中时，迷你条按既有规则展示暂停态与关闭 `X`
- 正常 | 经真实 `MiniPlayerVisibilityPolicy` 与全屏页驱动冷播加载态（`isPlaying = false, isResolving = true`），构造 120 ms 快加载与 600 ms 慢加载 | 在全屏页与迷你播放器观察 0 ms、120 ms、299 ms、300 ms、600 ms 视图与可见态 | 加载期迷你条保持展开 `PLAYING_PAUSE`（不落入「已暂停 + X」亦不在番剧页误隐藏）；120 ms 快加载全程两处均显示暂停图标、无转圈；慢加载在 0–299 ms 显示暂停图标、满 300 ms 出现转圈、600 ms 出声后转圈立即消失
- 边界 | 加载进行到 150 ms 与 450 ms 时分别点击暂停、触发报错或连续切歌 A→B；另测真正暂停后迷你条显示 | 操作播放按钮、注入错误、快切与暂停 | 任意时刻点暂停均立即取消加载退出忙态；150 ms 切 B 重新按 B 的 300 ms 计时，报错或暂停后绝不残留转圈；真正暂停后迷你条按既有规则显示暂停态与关闭 `X`

### playback.music-queue-semantics
统一本地歌单、在线歌单/榜单预览、离线音乐列表、搜索结果、番剧 OST 共 5 处入口及「播放全部」/全屏「待播队列」弹窗的队列语义并新增「下一首播放」：歌单、在线预览与离线列表传入显式 `queueContextId` 与行索引（在线列表使用索引安全 key 防重复曲目崩溃），异上下文或「播放全部」替换队列并写入 `queueContextId`，同上下文保留既有队列（含已插队曲目）并结合索引/出现次序精准定位（点当前正在播的那一行不归零、暂停/出错从断点恢复，点重复曲目的另一行精准切播）；待播队列弹窗点击保留 `queueContextId` 且点当前索引不归零；搜索与番剧 OST 点击单曲执行单曲插播（空队列新建起播，已是当前曲不归零，其余去重插入 `currentIndex + 1` 并立即切播不冲毁原歌单）；全部 5 处入口提供「下一首播放」（窄屏编辑态歌单收进轻量「更多（⋮）」菜单防挤压，OST 弹窗点「下一首播放」保持弹窗不关闭），空队列建队起播、当前曲全局轻提示不重插、其余去重（含位于当前索引之前的去重索引修正）插入 `currentIndex + 1`（后点先播 LIFO），经递增序号全局轻提示即时反馈，在顺序与随机（`SHUFFLE`）模式下均优先消费插队曲目并同步刷新下一首预加载目标；`MusicQueueSnapshot` 保持 `version == 1`、使用 `ignoreUnknownKeys = true` 并以读写双向白名单脱敏的可选字段 `queueContextId` 无损兼容旧版快照
- 正常 | 当前播放歌单 P1 `[A, B, C]` 在索引 1（B，42s）并插队 N；另切 `PlayMode.SHUFFLE` 验证插队实播；覆盖全部 5 处入口与「播放全部」/待播队列弹窗 | 依次：1) 点 P1 的 B；2) 点 P1 的 C；3) 搜索/OST 点 S；4) 顺序与 `SHUFFLE` 模式下连续对 X、Y 点「下一首播放」（含 A 位于当前前方的去重）并触发切下一首；5) 点 P2 的 E 或「播放全部」与待播队列弹窗 | 1) 点 B 不归零（暂停从 42s 恢复）；2) 点 C 保留插队 N 且从 0s 播 C；3) 点 S 插入当前后立即播并保留 P1 其余曲目；4) 连续「下一首」X/Y 均弹出全局轻提示、队列顺序 `[..., 当前, Y, X, ...]`、前置去重不漂移、顺序与 `SHUFFLE` 模式均预加载并实播 Y 后播 X、OST 弹窗点「下一首」不关闭弹窗；5) 点 P2/播放全部替换队列并更新 `queueContextId`，待播队列弹窗保上下文且点当前行不归零
- 边界 | 空队列点 S / 点「下一首播放」；非空对当前曲点「下一首播放」；在线预览含重复曲目 `[A, B, A]` 在播行 0 时点行 2；读取不含 `queueContextId` 键的原始旧版 `v1` JSON 快照与含非法字符 `queueContextId` 快照 | 依次执行上述边界操作、列表渲染与快照编解码 | 空队列均建 1 首队列起播；当前曲点「下一首」弹出全局轻提示不重插；在线重复列表渲染零崩溃且点行 2 精准切至索引 2（不误判为当前曲）；原始旧 `v1` JSON 无损恢复且 `queueContextId == null`，读写双端均脱敏清洗，序列化快照零 URL/凭据

### playback.macos-media-and-controls
落地统一 LGPL `libmpv` 本地直连音视频播放、JDK 17 NIO 回环代理、Now Playing 与顶部系统菜单栏：共享层提供仅绑定 `127.0.0.1` 的 NIO `ServerSocketChannel + Selector` 本地回环代理（随机端口 + 恒定时间校验会话 Token + `accessOrder` 有界 LRU 不透明 `<mediaId>` 映射表防任意目标 SSRF 与自环 + 上游 `followRedirects(false)` 手动逐跳且通过挂接 OkHttp 自定义 `Dns` 的可注入 `UpstreamAddressValidator` 单次解析拦截 `0.0.0.0/8`/回环/RFC1918/`100.64.0.0/10`/链路本地/IPv6 `fc00::/7`/自身端口防 DNS 重绑定与 SSRF + 跨源重定向含 `https -> http` 降级及跨主机子清单剥离 `Cookie`/`Authorization` + 本地路径 `toRealPath()` 边界防 `../` 与符号链接逃逸 + 清单体积 2MB 硬上限 + 规范文件扩展名与准确 MIME 路由 + 自定义 `Referer`/`User-Agent`/`Cookie` 注入 + 主/子 `.m3u8` 与全部 `#` 标签 `URI="..."` 含 `#EXT-X-KEY`/`#EXT-X-MAP`/`#EXT-X-MEDIA` 递归本地化改写 + Range 感知与按域隔离 LRU `STREAM_CACHE` 跳过 `bytes=0-1` 整文件污染、支持 `HEAD`/`416` 与上游 `200 OK` 忠实透传不伪造 `206` + 阻塞上游读与 `Selector` `OP_WRITE` 经每连接有界缓冲队列解耦实现真实背压，绝不单独因合法 HTTP 半关闭 `read() == -1` 误杀请求，经写异常/RST/读超时确定性取消上游流 + 全路径日志凭据脱敏）；共享层通过统一双实例 LGPL `libmpv` 内核（经规范绝对路径加载且每次建实例前幂等初始化 `setlocale(LC_NUMERIC, "C")`；视频 `vo=libmpv` + `hwdec=auto-copy` + `MPV_RENDER_API_TYPE_SW` `"bgr0"` 受锁保护可复用堆外 Ping-Pong 双缓冲输出至 Skia `BGRA_8888 OPAQUE`，渲染回调仅发唤醒信号绝不重入 `mpv_*` 且强引用直至释放上下文后；音乐 `vid=no`）原生覆盖全格式矩阵 MP3/AAC/M4A/FLAC/ALAC/OGG/Opus/WAV/MP4(H.264/HEVC)/MKV/WebM/HLS 及内嵌 ASS 软字幕（对损坏或极端不支持编码返回清晰错误提示不崩溃），与播放控栏（返回详情/播停/进度拖动/五档倍速 `0.75x–2.0x`/音量/全屏）同层合成零遮挡；macOS 精简原生桥接接入 `MPNowPlayingInfoCenter`（显式维护 `playbackState` 且退出清空）与 `MPRemoteCommandCenter` 媒体键远控（播停/上曲/下曲/跳转）、顶部系统菜单栏与快捷键（`Cmd+Option+P`/`Cmd+Option+Left`/`Cmd+Option+Right`/`Cmd+F`/`Cmd+,`/`Cmd+Q`，禁绑裸 `Space` 与 `Cmd+Left`/`Cmd+Right` 保护文本编辑与中文 IME，裸 `Space` 仅在非文本输入聚焦且非 IME 组合态生效）；AppKit 调用禁在 AWT EDT 上 `DispatchQueue.main.sync`、远控回调按 `GetEnv` 条件附着并 `ExceptionClear`、按句柄隔离 `targetToken` 排空后再 `DeleteGlobalRef`；进入番剧独占前景时通过 `MediaFocusCoordinator` 自动暂停后台音乐并隐藏底部音乐播控条，独占期间顶栏播停/裸 `Space`/远控播停跳转路由至前景番剧且严禁外部或上下曲复播后台音乐，退番保持暂停；默认关闭窗口或 `Cmd+W` 按确定顺序先取消应用任务与离线下载协程、再无死锁释放双实例 `libmpv`/原生桥接/代理/沙盒/双域 Coil `ImageLoader`/单库 WAL checkpoint 与剩余 `HttpClient` 后退出，切集/切曲按代际丢弃过时解析并确定性释放原生资源
- 正常 | NIO 本地回环代理绑定 `127.0.0.1` 随机端口，托管带会话 Token 与自定义 `Referer`/`User-Agent`/`Cookie` 的合成彩色 `.mp4`/含内嵌 ASS 软字幕的 `.mkv`/`.wav`/`.ogg` 及含 `#EXT-X-KEY`/`#EXT-X-MAP`/`#EXT-X-MEDIA` 的主/子 `.m3u8`；窗口与顶部 `MenuBar` 已挂载 | 在非 C `LC_NUMERIC` 与 AWT 共存下经共享 LGPL `libmpv` 双实例内核播放音视频并拖动进度/切五档倍速（`0.75x–2.0x`）/调音量/切全屏与返回详情、触发顶部 `MenuBar` 快捷键（`Cmd+Option+P`/`Cmd+Option+Left`/`Cmd+Option+Right`/`Cmd+F`/`Cmd+,`/`Cmd+Q`）与在输入框按 `Space`/`Cmd+Left`/`Cmd+Right`、验证远控上/下曲与跳转、并从播歌切入看番独占期触发外部复播/切曲再退番 | 代理返回准确 MIME 与 `HTTP 206`（`bytes=0-1` 探测不污染缓存、上游 `200 OK` 忠实透传不伪造 `206`），主/子 `.m3u8` 及全部 `#` 标签 `URI="..."` 均递归本地化改写并透传请求头，分域 `STREAM_CACHE` 命中与单域 LRU 驱逐不波及他域；视频经 `libmpv` 输出非零准确 BGRA 像素帧（含 MKV/ASS 与 OGG 样本）且控栏无遮挡；Now Playing 同步元数据与 `playbackState`；顶部 `MenuBar` 正常响应且输入框按 `Space`/`Cmd+Left`/`Cmd+Right` 均不误触播控；进看番自动暂停音乐并隐藏底部播控条，独占期间远控/顶栏播停跳转路由至前景番剧且绝不恢复后台音乐，退番保持暂停
- 边界 | 向 NIO 本地代理发送非法 Token、伪造/过期 `<mediaId>`、越界 Range、延迟多块流上的 HTTP 请求半关闭（`shutdownOutput()`）、夹带 `file://`/回环/私网/IPv6 ULA/自身端口/超 2MB 的恶意 `.m3u8`、跨源重定向（含 `https -> http`）携带 `Cookie`、含 `../` 与符号链接的本地路径、持续慢速滴流中途主动断连与多 MB 慢读背压，以及 300ms vs 20ms 乱序切集切歌与活跃播画+下载进行中的应用级关闭退出 | 分别触发上述安全、半关闭、断连背压、乱序与并发关闭退出操作 | 非法 Token 返 `403`、伪造 ID 拒播零上游请求、越界 Range 返 `416`、生产默认校验器与代理均拦截全部私网/ULA/自环/符号链接逃逸、跨源含 `https -> http` 剥离 `Cookie`/`Authorization`、日志零敏感明文；合法延迟流半关闭完整收到全部字节绝不误杀；持续慢流主动断连 1000ms 内取消上游 `Call`；慢读背压上游缓冲严格受控；乱序仅最新代际生效；活跃播放+离线下载并发下关闭退出限时无死锁完成，按序停任务/释双实例 `libmpv`/清 Now Playing/关代理与沙盒/关双域 Coil/WAL checkpoint 关库与 `HttpClient`
- 失败 | 输入损坏/截断媒体流；另从后台线程并发调用 AppKit 桥接，并在已附着线程/未附着线程及释放期并发触发多次 `MPRemoteCommandCenter` 回调（含反复初始化/销毁与抛异常回调） | 触发损坏流播放、并发原生调用与反复初始化销毁回调测试 | 损坏流返回清晰错误提示不崩溃；AppKit 派发零 `SIGTRAP` 零死锁且不在 EDT 同步阻塞；已附着线程触发远控不破坏 JVM 线程、异常安全清理、释放期并发回调零悬空访问、反复初始化销毁后单次远控仅触发 1 次

### playback.macos-domain-storage
落地 macOS 对称分域存储与纯 Java `sqlite-jdbc` 单库持久化适配：基于 `:core-common` `StorageTier` × `DomainId` 开放契约经双根目录窄接口 `DesktopAppDirsPort(appDataRoot, cacheRoot)` 映射至 `~/Library/Application Support/KiraStream/`（`kira_local.db`、加锁原子写的 `settings.json`、预留受保护契约文件位 `kirastream_library_v1.json` 与 `offline/{domainId}/`）及 `~/Library/Caches/KiraStream/`（`stream/{domainId}/`、`meta_cover/{domainId}/{catalog_ttl,covers,lyrics}` 与 `sqlite-native/` 临时解压目录）；共享层落地基于 `org.xerial:sqlite-jdbc:3.49.1.0`（零 `kotlin-stdlib` 版本升级）、受单一并发锁保护并每次建连强制配置连接级 `PRAGMA foreign_keys=ON`、`PRAGMA journal_mode=WAL`、`PRAGMA busy_timeout=5000`、`PRAGMA user_version = 1` 与退出 `PRAGMA wal_checkpoint(TRUNCATE)` 的统一单库 `kira_local.db`（覆盖 `offline_downloads`、`music_playlists` 含 `"system:favorites"` 种子、`music_playlist_tracks` 级联外键、`music_lx_scripts` 与同步 `kazumi_rule_snapshot` 持久化，零 `installed-rules.db` 遗留双库，全部 DB I/O 跑在 `Dispatchers.IO` 并经单调递增 `MutableStateFlow<Long>` 广播表失效通知）；双域封面盘缓存物理隔离且共享单一上限不超过 `min(25% maxHeap, 256 MB)` 的内存缓存池，清理 `META_COVER_CACHE` 调用 `imageLoader.diskCache?.clear()` 并跳过删除 `covers/` 目录保护磁盘索引使清后可立即续写；复用 `:core-music` 音乐离线引擎实现单曲断点续传下载与断网纯离线播歌（以规范编码的 `Path.toUri().toASCIIString()` 本地 `file://` URI 物理绕过代理、在线流缓存与脚本解析），番剧域离线引擎传 `null` 呈现业务无关降级提示；清理临时缓存通过流缓存协调器原子执行（遇活动句柄占用返回 `PartialFailure` 而非崩溃）、严格拒绝 `USER_LIBRARY` 与 `OFFLINE_MEDIA`（抛 `ProtectedStorageTierException`）且分域清理绝不误删他域缓存或任何持久化用户数据
- 正常 | 隔离沙盒目录中已按 macOS 路径映射（含 `Application Support` 空格路径）写入番剧与音乐双域离线、在线流缓存、封面缓存与单库记录 | 在设置页依次清理音乐域与番剧域临时缓存、清后立即重新写入新缓存，随后断网起播已下载音乐 | 双域目录精准落在 `Application Support/KiraStream/` 与 `Caches/KiraStream/`；分域清理仅清空目标域临时缓存且清后可立即续写，不波及另一域缓存及任何持久化用户数据/离线文件；断网纯离线播歌经规范 `file://` URI 起播（代理请求数 `0`、脚本解析 `0`、流缓存写入 `0`）
- 失败 | 向 `DomainStoragePort.clearTemporaryCache` 传入 `USER_LIBRARY` 或 `OFFLINE_MEDIA`；经协调器活跃句柄登记与只读目录模拟不可删流文件触发清理；并按双不同 URL 两步加载音乐与番剧封面后清理再重载 | 调用受保护层级清理接口、受占流缓存清理，并核查双域 Coil 3 磁盘目录、`catalog_ttl`、`covers/journal`、内存池引用与上限及清后重载 | 受保护层级清理立即抛 `ProtectedStorageTierException` 零文件删除；受占流文件返回 `PartialFailure`（`freedBytes > 0`、`remainingBytes > 0`、`reason` 非空）不崩溃；音乐封面仅落 `meta_cover/music/covers/` 而番剧目录为空，番剧封面仅落 `meta_cover/anime/covers/` 且不改音乐目录；双域共享同一 `MemoryCache`（上限 `<= min(25% maxHeap, 256 MB)`）且清后 `anime/covers/` 不变、`music/catalog_ttl/` 清空、`covers/journal` 完好并重载写盘正常
- 边界 | 空库与二次冷启重开 `sqlite-jdbc` 单库 `kira_local.db`；执行三类歌单权限拦截、8 协程并发高频写（离线进度+歌单+同步规则快照）、二次冷启后 `ON DELETE CASCADE` 与脚本/规则快照持久化、退出 `wal_checkpoint(TRUNCATE)`，以及音乐离线 `206` 断点追加与 `200` 截断重写 | 运行冷启初始化、二次重开外键、权限写拦截、多线程并发读写、退出 checkpoint 与 Range 断点续传 | 两次冷启幂等存在 `"system:favorites"`、`PRAGMA foreign_keys=ON`（二次重开仍生效 `ON DELETE CASCADE`）、`PRAGMA user_version == 1`、原生库落于隔离 `org.sqlite.tmpdir` 且磁盘零 `installed-rules.db`；非法歌单写删被拒；8 协程并发写零 `SQLITE_BUSY` 且单调 `MutableStateFlow<Long>` 观察者收到更新；退出后 `-wal` 截断清空；重启后脚本与规则快照无损；离线续传 SHA-256 一致
