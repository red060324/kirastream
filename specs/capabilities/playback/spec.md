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
保留 Android 15 合规音乐后台播放服务与全屏播放页全部既有能力（动态取色、封面↔双语歌词、音质胶囊、定时关闭、待播队列、`♥`/`＋`/`⬇` 与右上「更多 → 手动换源」不篡改歌单与全局默认主源）；演进透明换源体验：开启自动顺延并命中跨平台替播期间，全屏页在 2.6 秒轻提示消失后仍展示低侵入常驻替播来源标识（标明目标平台与音源），`♥`/`＋` 归属原曲、手动换源选定脚本或候选时清零替播态；严守离线不跨源红线，当处于跨平台替播态且原曲未完成离线时点击 `⬇` 直接弹出原平台离线引导提示（不误报已加入离线下载、不引发静默失败重试死循环）
- 正常 | 全屏播放页处于跨平台替播态（`currentTrack = wy:1001`, `fallbackPlaybackTrack = tx:2002`，原曲未完成离线）；同时保留动态取色、歌词、音质胶囊、定时关闭与队列 | 等待 2.6 秒轻提示消失后观察常驻来源标识；依次点击 `♥`、`＋`、`⬇`、右上「更多 → 手动换源」并选定新脚本/候选，再测 `skipNext` 切歌 | 常驻轻量标识清晰展示目标平台与音源；`♥`/`＋` 准确落于原曲 `wy:1001`；点击 `⬇` 严守离线不跨源红线直接给原平台离线引导提示、不误报入队不进失败重试死循环；手动换源或切歌立即清零替播态；既有全屏播放能力零退化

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
复用有效同源直链，遇明确过期（`401/403/410` 且已过期）或版本变化时仍先按当前在播音轨与脚本刷新一次保留本曲断点（透传本轮已试记录防刷新后再败循环）；关闭自动顺延或手动锁定脚本时，刷新再次过期、普通权限 403 或切歌严格不循环、零额外重试、旧结果不启动、不换源；开启自动顺延且非手动锁源时，非过期 403、二次 403 或刷新解析失败后转交解析管线执行受控自动换源而非原地停滞
- 边界 | 直链具备明确过期时间并在 42 秒过期返回 403；另测同平台与跨平台在播遇过期 403 / `versionChanged`、刷新后二次 403、刷新解析期抛错、非过期 403 与刷新中切歌，在关顺延与开顺延双态对照 | 分别在关顺延与开顺延下注入上述事件 | 两态均先对当前在播音轨同源刷新 1 次保 42 秒断点且刷新中切歌丢弃旧结果；关顺延或手动锁源下非过期/二次 403 严格零重试不换源；开顺延下非过期 403、二次 403 与刷新解析失败透传已试集安全转入自动换源无循环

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
发现页展示当前平台动态歌单，保留手动刷新替换批次、失败保旧卡精准重试、防旧平台迟到串台与首页真实空响应清旧卡契约；支持五平台通过向后兼容的分页目录重载翻页浏览（WY/TX/KW/KG 真实翻页，MG 先校验单次全集非空再切片且尾页不误报异常）：点击刷新按已知分页状态翻至下一批新歌单（已知达尾页或上限则在请求前归第 1 页，若刷新 `page > 1` 恰遇尾页越界返回空列表则自动回卷请求第 1 页，仅当第 1 页返回空列表才清空旧卡显示暂无推荐歌单），网格滚动至底部且满足可续载条件时自动去重追加下一页并展示底部加载/重试/已全部加载状态（单卡或未满页不误触发触底加载，切平台/刷新立即取消并复位进行中触底任务）
- 正常 | 五平台发现页各准备至少 3 页不重叠数据（每页满 18 张，含 MG 单次 124 条去重全集切片） | 逐平台进入发现页加载第 1 页、滑到底部触底加载第 2 页、点击顶部刷新切至第 3 批并点击新卡片 | 首屏展示第 1 页 18 张；触底自动去重追加第 2 页至 36 张；点刷新拉取第 3 批新歌单并替换当前网格；点击新卡片传入正确平台与歌单 ID
- 边界 | 1) 单卡测试桩旧平台迟到、刷新失败与首页返回空列表；2) 平台总数恰为 18 整数倍（第 1 页满 18 张、第 2 页为空）与 MG 越界切片及脏空响应；3) 触底加载中切平台/刷新，以及第 2 页刷新失败后点击重试 | 依次执行单卡刷新/空态、18 整数倍满页刷新、MG 越界与脏空校验、触底并发切平台回切及刷新失败重试 | 单卡桩不误触发底部分页，首页真为空严格清旧卡显暂无推荐歌单；18 整数倍满页刷新遇第 2 页为空自动回卷第 1 页不假空屏；MG 越界返空而脏空抛错；触底被切换/刷新立即取消并复位，回切仍可触底；第 2 页刷新失败点重试精准重发第 2 页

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

### playback.music-lyrics-interaction
全屏音乐播放页在封面态时，点击上部整个封面舞台区域（含封面本体及四周留白）均可切换至歌词视图且不拦截顶栏与底栏控件；切入歌词、歌词就绪或切歌时，列表通过动态半屏留白与无动画首帧定位直接居中展示当前播放进度行，消除从顶部滑落现象，播放推进期继续平滑跟随；歌词静置态点击歌词文字或空白任意位置均返回封面页；仅由真实用户拖拽触发网易云式定位态，暂停自动跟随并在视口正中展示高亮定位框（左侧显示中心对准句 `mm:ss` 时间、右侧显示播放按钮），定位态下点击歌词行、左侧时间、定位框或右侧播放按钮均跳转对应时间并在暂停态同步恢复播放且退出定位态，松手无操作约 3 秒后自动收起定位框并平滑归回当前播放行；程序自动滚动绝不误触发定位框，既有顶栏、底栏、300 ms 加载防抖及无歌词/纯音乐/纯文本/双语展示零退化。
- 正常 | 全屏播放页处于封面态，顶部栏与底部控制栏可见 | 分别点击封面正方形外缘的上部舞台留白与封面本体，另测顶部收起/音质/更多及底部红心/播控按钮 | 点击封面外上部留白与封面本体均切入歌词态；顶部与底部按钮仍精准触发各自原功能无误触
- 正常 | 曲目含 30 行同步歌词，当前进度位于第 18 行（如 `01:45`） | 从封面态切入歌词态，随后播放进度推进至第 19 行，再切至另一首处于第 0 行的新曲 | 切入歌词首帧直接定位至第 18 行（无从第 0 行下滑过程）；第 18→19 行推进时平滑跟随；切新曲后直接归位至新曲首行
- 正常 | 歌词处于静置跟随态（未滑动） | 点击歌词文字行（如 `lyrics_line_1`）以及点击歌词空白区域 | 两次点击均直接触发返回封面页（`onToggleBackToCover`），绝不误触发 `onSeekTo`
- 正常 | 歌词处于同步滚动视图，当前播放暂停在第 15 秒 | 手指上下滑动歌词使第 0 行或第 10 行对准视口正中，随后分别测试点击左侧时间按钮、右侧播放按钮与可见歌词行 | 拖动后自动跟随暂停并展示居中定位框，左侧显示对准句 `mm:ss`、右侧显示 `▶`；点击左侧时间/右侧 `▶`/歌词行均精确回调目标 `timeMs`、在暂停态同步恢复播放并收起定位框
- 边界 | 1) 播放中程序自动推进 `activeIndex`；2) 用户滑动歌词进入定位态后松手不点击等待 3 秒；3) 拖动首行或末行对准中心；4) 处于加载中/暂无歌词/纯音乐/纯文本态 | 依次验证程序滚动、3 秒超时归位、首末行居中与非同步歌词态点击 | 1) 程序自动滚动全程不弹出 `lyrics_scrub_bar`；2) 满 3 秒无操作自动隐藏定位框并归回当前播放行；3) 动态半屏留白确保首末行均可对准中心槽计算；4) 非同步歌词态点击仍返回封面页且无定位框
- 保留 | 全屏播放页展示双语歌词翻译、300 ms 加载防抖、进度条拖动、定时胶囊与换源/队列弹窗 | 回归既有全屏播放页与音乐 UI 自动化测试集 | 双语翻译、300 ms 防抖、细轨拖动、红心/加歌单/下载及顶栏/底栏全部既有能力零退化

### playback.music-search-pagination
音乐搜索支持五平台按平台独立分页触底加载更多（首次搜索仍并发查五平台第 1 页并按曲目键去重，滚至当前平台底部时仅按已提交搜索词请求该平台下一页并去重追加，返回空或去重后新增为 0 自动终止加载并提示已全部加载，加载失败支持底部单平台重试且保留已加载条目与既有单曲插播语义）；搜索页状态绑定至搜索路由生命周期（防新旧搜索乱序与重复触底），从搜索页点击迷你播放条拉起全屏播放页再返回时完整保留输入与已提交关键词、所选平台、五平台已加载结果、各平台分页进度与列表滚动位置（配音源返回自动刷新过时不支持提示），退出搜索页出栈后自动回收不跨无关会话残留
- 正常 | 五平台搜索均准备至少 2 页各 20 条不重叠曲目（含首页上游重复 ID 样本），且已配置支持对应平台的音源 | 输入关键词搜歌，浏览 WY 第 1 页后滚至底部触发加载第 2 页，再切至 TX 验证第 1 页与翻页，并点单曲播放 | 首次并发查五平台第 1 页并去重不崩溃；WY 触底仅请求 WY 第 2 页并去重追加至 40 条，不干扰 TX 第 1 页；点单曲延续既有单曲插播语义
- 正常 | 用户在真实路由中的搜索页搜歌（含经 `prefillQuery` 进入）、切至目标平台并翻至第 2 页滚动浏览，另测改输入框未提交直接下滑触底，及从不支持提示跳配音源开启顺延后返回 | 点击底部迷你播放条导航至全屏播放页再返回搜索页；退出搜索页回音乐页后再重进搜索页 | 往返播放页完整保留输入与已提交词、选中平台、2 页结果、滚动位置且不重发首搜；改框未提交触底仍按已提交词翻页；配音源开顺延返回自动清旧提示；退出搜索页重进恢复干净初始态
- 边界 | 搜索尾页返回空列表或全部与第 1 页重复；第 2 页加载失败；以及慢搜词 A 与快搜词 B 并发、词 A 翻页中发起新搜 B、翻页中连续触底 | 依次触发上述尾页、故障重试与并发操作 | 空页或去重新增为 0 自动置无更多并展示已显示全部结果；加载失败保第 1 页并支持底部单平台重试；乱序迟到响应与旧词翻页均被丢弃，翻页中连滑仅发 1 次请求

### playback.ios-background-music
将 `MusicPlayerBackend`、`MusicPlaybackUiState` 与 `MusicPlaybackController` 经 `PlatformLock` 并发加固（原子包裹递增代数、取消旧任务与惰性创建并登记 4 个 `Job?`，严禁持锁调用后端或挂起回调）后上提至 `:core-music` `commonMain`（Android `:app` 保留兼容包装与既定播控语义零退化）；在 iOS 壳实现后台持续播歌与系统媒体控制（声明 `audio` 后台模式、`AVAudioSession` 会话激活、拔耳机立即暂停、来电/Siri 中断暂停且仅在打断前播放中+系统允许恢复+非独占焦点时恢复、`MPNowPlayingInfoCenter` 锁屏/控制中心元数据、`MPRemoteCommandCenter` 远程播控、在线渐进式音频经 `AVAssetResourceLoaderDelegate` 携带每曲自定义头与精确 UTI[含 FLAC `org.xiph.flac`]读写音乐 `STREAM_CACHE` 且支持 `200 OK` 顺序流降级与 `didCancel` 立即取消、离线裸 POSIX 路径经 `URL(fileURLWithPath:)` 直读绕过在线缓存、无主队列阻塞进度读取与 `REPEAT_ONE` 异步 Seek 串联）；挂载复用 `:core-music` `MiniPlayerVisibilityPolicy`（SwiftUI 路由 1:1 映射）的全局悬浮 `MiniPlayer`（播放中下滑隐藏不断歌且底部居中留无文字拉回条、转入暂停自动清零隐藏标记防幽灵态、暂停态仅精确白名单路由显示 `▶`+`X` 且点 `X` 清空会话与锁屏信息、全路由动态底部避让）；实现无底栏全屏音乐播放页（显式经音乐域图片缓存与低内存下采样位图在后台线程提取封面主色驱动动态深色主题配暗色对比遮罩、无封面平滑回落默认色、封面↔双语滚动歌词与源优先/LRCLIB 回退及纯音乐/无歌词/重试态、音质胶囊在线保进度切音质失败不断播与离线只读提示、右上显式人工换源与进程级定时关闭含 `REPEAT_ONE` 拦截、右侧 `♥`/`＋`[排只读且内嵌新建]/`⬇` 五态不误删与待播队列、对 `.ogg`/`.ape` 不支持音频格式清晰降级提示）；独占焦点经 `MediaFocusCoordinator` 激活时自动暂停音乐并拒绝远程/外部复播、释放焦点保持暂停不自动续播
- 正常 | 后台播歌中，在 4-Tab 与子页间切换、下滑隐藏 `MiniPlayer` 后测试底部无文字拉回条与转暂停再恢复、点暂停态 `X` 清空会话、进入全屏播放页验证封面动态主色主题（含亮色/暗色/无封面回落）、切换封面↔双语歌词（点击歌词行定位、源优先/LRCLIB 回退、纯音乐/重试态）、切音质、设定时关闭（含 `REPEAT_ONE` + `END_OF_TRACK`）、点 `♥`/`＋`/`⬇` 与待播队列 | 驱动 `MiniPlayerVisibilityPolicy`、`MusicPlaybackController`、`ProgressiveAssetResourceLoader`、`CoverDynamicThemeExtractor` 与 `AVMusicPlayerBackend` | 在线渐进式流携带每曲 Header 与精确 UTI（含 `org.xiph.flac`）播放并写音乐流缓存；锁屏与控制中心同步信息并响应播控；下滑隐藏不断歌、转暂停清零隐藏、点 `X` 清空队列且 `MPNowPlayingInfoCenter.nowPlayingInfo == nil`；封面动态取色经音乐域缓存下采样提取并带暗色对比遮罩（绝不写番剧盘缓存），无封面平滑回落默认色；切音质保进度、`REPEAT_ONE` 拦截「播完当前曲」、`＋` 排只读且内嵌新建、`⬇` 已完成不误删
- 边界 | 后台播歌中触发 `MediaFocusCoordinator.requestExclusiveForeground` 并在独占期间派发锁屏复播与中断恢复后释放焦点；非独占下测中断三态矩阵与拔耳机；渐进式代理遇 `200 OK`/无长度与 `didCancel`；多线程并发 50 次交替调用 `playTrack`/`switchQuality`/`setSleepTimer`/`pause`/`clearSession`（含延迟解析与延迟歌词） | 依次触发焦点切换、中断三态、`didCancel` 取消与多线程并发压测 | 独占期间自动暂停并拒绝远程与中断复播、释放保持暂停；非独占仅「播中+shouldResume」自动恢复，拔耳机立即暂停；`200 OK`/无长度顺序交付不崩溃、`didCancel` 500ms 内取消上游 `URLSessionDataTask`；并发收敛后零旧流/旧歌词覆盖，`clearSession()` 后 4 类作业全归 `0` 且无主线程死锁
- 失败 | 在线切音质遇上游失败、离线播歌时点击音质胶囊、导入语法损坏 `.js`、音源返回 403 以及返回 `.ogg`/`.ape` 不支持音频格式 | 触发五类异常场景 | 在线切音质失败保持原音频不断播；离线点音质胶囊仅只读提示零网络调用；损坏脚本被拒不污染活动槽；403 与 `.ogg`/`.ape` 均展示脱敏/明确降级提示并提供重试或显式换源入口

### playback.ios-symmetric-offline
补齐 `MusicOfflineFilePort.ios.kt`（防路径穿越、空写防卫、`.part` 断点追加/截断、POSIX 原子重命名与对根目录及子目录设 `NSURLIsExcludedFromBackupKey = true`）；在 `KiraIOSCore` 基于系统 `SQLite3`（单一串行队列 + `busy_timeout` + `PRAGMA foreign_keys=ON` + `WAL` + 显式事务）实现与 Android Room `v2` 语义对称的 4 表持久化（`offline_downloads`、`music_playlists`、`music_playlist_tracks` 含外键级联与复合索引、`music_lx_scripts` 及幂等 `"system:favorites"` 种子）；按四层分域存储桶映射 iOS 沙盒路径（`USER_LIBRARY` 与 `OFFLINE_MEDIA` 硬拒绝临时缓存清理、离线目录设免 iCloud 备份、双域封面共享单一 25% 内存上限且盘缓存物理隔离、音乐流缓存配额夹紧 128MB–1GB 并即时 LRU 驱逐、番剧域 Stage 1 按能力即注册装配空离线引擎与空流缓存呈现业务无关降级说明）；打通音乐离线下载全链路（入队去重、暂停/续传/重试/安全取消删除防僵尸写盘、403 同源重解析、`200`/`206`/EOF 校验、无音频退后台遇挂起或断链优雅落 `PAUSED` 保断点、冷启仅收敛 `music` 僵尸行与孤儿 `.part` 绝不误伤他域记录、断网纯离线直读播放绕过在线缓存与离线文件损坏专属恢复提示）
- 正常 | iOS 存储管理注册番剧与音乐双域（番剧域 Stage 1 `offlineEngine == null`、`streamCache == null`；音乐域全能力就绪） | 分别验证 `MusicOfflineFilePort.ios.kt` 直接非法路径拦截、音乐断点下载（40% 暂停续传完成）与断网纯离线播歌（绕过在线缓存）、离线目录 `NSURLIsExcludedFromBackupKey`、调低音乐流缓存配额即时驱逐、双域封面共享单一 25% 内存上限且盘隔离、检查番剧域存储卡降级文案及清理临时缓存 | 直接非法文件名抛异常，音乐离线完整落盘且 `isExcludedFromBackup == true`；离线音乐由 `URL(fileURLWithPath:)` 直读且在线流缓存写入为 `0`；配额夹紧 128MB–1GB 即时 LRU 驱逐；双域封面共享内存上限且盘路径物理分离；番剧域显示业务无关降级说明不崩溃；清临时缓存后离线音频、SQLite 歌单/红心/脚本与追番 JSON 零丢失
- 边界 | 预置 `offline_downloads` 中 `music` 与 `anime` 双域 `DOWNLOADING` 僵尸行与孤儿 `.part`；测试 `clearTemporaryCache` 传入 `USER_LIBRARY`/`OFFLINE_MEDIA`、续传遇 403 / `200 OK` / 错位 `206` / 提前 EOF、无音频退后台断链、挂起屏障并发 `remove(id)` 与 16 线程并发 SQLite 事务写入 | 分别执行音乐冷启收敛、受保护层清理、异常续传、退后台断链、并发删除与并发 SQLite 事务 | 音乐冷启收敛仅改 `music` 僵尸行为 `PAUSED` 并删孤儿 `.part`（`anime` 预置行零修改）；受保护层抛 `ProtectedStorageTierException` 零删文件；403 同源重解析、`200` 截断重写、错位 `206`/提前 EOF 拒落 `COMPLETED`；退后台断链优雅落 `PAUSED` 保断点；并发删除零僵尸写盘；SQLite 串行事务零锁冲突
- 失败 | 外部删除或破坏已完成离线音乐文件后在断网下起播，并点击「重新下载」 | 断网起播损坏项并在恢复网络后触发重新下载 | 展示离线专属恢复提示（不走在线回退）；点击「重新下载」经先清后入队安全重建，零修改 `DownloadStatePolicy`

### playback.non-lx-stream-redirect-snapshot-offline
补齐非 LX / Bilibili 音频源在流媒体重定向、Seek 恢复、队列快照与离线下载全链路的结构兼容：`MusicStreamRequest` 与 `MusicOfflineManager` 在跟踪跨主机重定向（严格限定状态码 `301`/`302`/`303`/`307`/`308`，最多 5 跳，迭代跟跳释放 3xx 响应，每跳解析相对/协议相对 `//` 路径并清旧 query/fragment，拒收缺失 `Location`、`userinfo`、`https -> http` 降级与非法 URL，且校验 `MusicHttpGuard.validateResolvedStreamUrl`）时采用粘性 `crossOriginRedirect` 标记（`A -> B -> A` 永不复带敏感头），仅在 `crossOriginRedirect && current.isHttps && next.isHttps` 时严格采用双头白名单透传 `Referer` 与 `User-Agent`，其余跨源（含 `http -> http`）全剥头，始终严厉剥离 `Authorization`、`Cookie`、`X-*` 及所有其他请求头并保持断点 `Range` 续传；`MusicPlaybackController` 保持既有 `refreshing` 对 `401`/`403`/`410` 过期直链的单次刷新契约不变，并将 Seek 异边缘 `versionChanged` 恢复解耦为独立有界计数（`consecutiveVersionRecoveries` 上限 1，仅在用户显式 `seekTo` 或非恢复新起播时归零、绝不在 `onBackendIsPlayingChanged(true)` 归零；`totalVersionRecoveries` 单曲总上限 3，仅非恢复新起播时归零），确保首次触发 `MusicStreamVersionException` 时带 `retry = true` 保留位置恢复起播，未再 `seekTo` 连续二次触发立即终止防死循环，且再次 `seekTo` 后在总上限内允许后续有效恢复；`MusicQueueSnapshot` 写入端 `from()` 清洗 `?@#` 封面与非白名单 `extra` 并保留 `bvid`/`cid`，读取端 `restore()` 放宽至接受符合 `^[a-z0-9_]{1,32}$` 的开放 `providerId`/`sourceCode` 并维持 fail-closed 完整性校验（非法 `providerId`/`sourceCode` 或未清洗 `?@#` 封面一律返回 `null`），历史 `v1` `LX_SCRIPT` 快照无损兼容；`MusicOfflineManager` 在入队阶段经已注册 `AudioSourceProvider` 归一支持音质（避免高品/无损偏好下 B 站错标 `FLAC`）、解析容器扩展名/MIME（Bilibili 为 `.m4a`/`audio/mp4`）与源显示名（`"Bilibili"`），落盘 `COMPLETED` 前同步 `resolved.quality` 至 `localRef`，复用 Room `v2` 与 `AudioResponseGuard`（含 302 后偏移 0 分片 64B 魔数嗅探先于 `truncatePart`）完成跨 302 断点续传与离线优先起播；在本地 Android 16 模拟器完成 Media3 `ProgressiveMediaSource` 对 fMP4（`audio/mp4`, `mp4a.40.2`）起播、拖动 Seek 与离线 `.m4a` 播放闭环验证
- 正常 | 0 LX 脚本前提下构造跨主机 HTTPS `302`（`upos.bilivideo.com -> edge.yirujs.com`，含多跳 `A -> B -> A` 与混合大小写头名），原请求带 `Referer`/`User-Agent`/`Authorization`/`Cookie`/`X-Token`，边缘校验缺 `Referer` 返 403、带 `Referer+UA` 返 `206 video/mp4` + 强 `ETag`；离线预置 64B `.part` 并以偏好 `AudioQuality.FLAC` 入队 B 站曲目 | 分别执行 `MusicStreamRequest`（OkHttp）在线渐进读取与 `MusicOfflineManager`（Ktor）离线跨 302 断点续传并二次点播 | 在线与离线两条路径边缘节点均仅收到 `Referer` 与 `User-Agent` 且 `Authorization`/`Cookie`/`X-Token` 严格为 `null`（回跳原域 `A` 仍粘性剥离）；在线 206 字节完整；离线第 2 跳携带 `Range: bytes=64-` 且 `truncateCount == 0`，落盘 `tracks/<hash>.m4a`（逐字节等于 `part + tail`）、`payload.quality == Q320K`（非 `FLAC`）、`mimeType == "audio/mp4"`、`groupTitle == "Bilibili"` 并标 `COMPLETED`，二次点播走离线且在线解析计数为 0
- 边界 | 构造 3 类边界：1) 在线与离线分别遭遇 `https -> http` 降级 302、6 跳循环、`file://`、含 `userinfo` 及缺失 `Location`；2) 302 后边缘返假 200 `text/html` 与分片 BOM `<!doctype html>` `application/octet-stream`（叠加既有 `.part`）；3) Seek 阶段二次 302 落异边缘节点触发 `MusicStreamVersionException`（覆盖首次恢复成功、未再 `seekTo` 直接连续第 2 次触发、以及再次 `seekTo` 后触发恢复直至总上限 3） | 分别执行在线播放、Seek 恢复与离线下载 | 在线与离线均拒绝降级/超跳/`file://`/`userinfo`/缺 `Location`；假 200（含偏移 0 魔数）零缓存写入、离线 `truncateCount == 0` 且终态清 `.part` 归零字节；Seek 异边缘 302 触发 `C.TIME_UNSET` 零退避，首次 `onBackendError(versionChanged = true)` 绕过脏链重解析（`resolveCount == 2`）并在原 `positionMs` 恢复 `isPlaying == true`，未再 `seekTo` 连续第 2 次即终止报错且 `resolveCount` 维持 `2`，再次 `seekTo` 后在总上限 3 内允许后续有效恢复，同时既有 `403` 单次过期刷新契约不变
- 正常 | 1) 写入含 `LX_SCRIPT` + `BILIBILI`（含 `bvid`/`cid`、并测试写入端对带 `?@#` 封面与 `Cookie` `extra` 的清洗）的混合队列快照；2) 原始旧版 `v1` 仅 `LX_SCRIPT` JSON；3) 磁盘篡改脏 JSON（非法 `providerId`/`sourceCode` 或未清洗 `?@#` 封面）；4) 含未注册 `providerId` 的回退快照 | 执行写入 `MusicQueueSnapshot.from`、冷启恢复 `MusicQueueStore.restore()` 及 `controller.retryCurrentTrack()` | 写入端清洗 `?@#` 封面与敏感 `extra` 且保留 `bvid`/`cid`，混合队列与旧 `v1` 快照无损恢复并由 `retryCurrentTrack` 在原 `positionMs` 续播；篡改脏 JSON（非法 `providerId`/`sourceCode` 或未清洗 `?@#` 封面）严格 fail-closed 返回 `null`；含未注册 `providerId` 快照恢复不崩溃、点播返回 `"当前音源不可用"`
- 正常 | 本地 Android 16 AVD（`medium_phone`）：1) 确定性 `ExoPlayer` + `KiraMusicService.buildMediaSource` 经本地回环 302 播放标准 fMP4（`audio/mp4`, `mp4a.40.2`）及本地 `.m4a`；2) 安装 `app-debug.apk`（0 LX 脚本）实跑冷启与烟雾 | 运行 AVD 确定性 Media3 仪器/连接测试与安装实跑冒烟 | 确定性验证达到 `Player.STATE_READY`、选中 `TRACK_TYPE_AUDIO`、`duration > 0`、`currentPosition > 0`、`seekTo(mid)` 重新 `STATE_READY`、本地 `.m4a` 达 `STATE_READY` 且 0 条 `PlaybackException`/`ExoPlayerImplInternal:E`；安装冷启 0 条 `AndroidRuntime:E` 与 `ExoPlayerImplInternal:E` 并留存脱敏证据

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
