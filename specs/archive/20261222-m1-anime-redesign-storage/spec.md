# M1：KMP `:core-common` 微内核、4-Tab 导航与番剧详情重构、番剧离线下载及对称分域存储

Format: 2
Spec ID: 20261222-m1-anime-redesign-storage
Tier: Full
Status: IMPLEMENTED
Branch: feat/music-ui-redesign
Base: a80b79fba8b881af972a5b98f5ae9b175f23890f

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|拆分四端 KMP 业务无关微内核 `:core-common`（下沉共享网络/存储/时间/URL 原语与 Ktor 支撑，提供开放式域标识 `DomainId`、存储分层与域注册、离线下载契约、媒体焦点协调及全局偏好窄接口，不含单业务域概念、封闭业务枚举或平台布尔能力清单），由 `:core-anime` 单向依赖并扩展排名、关联、角色与 `tag:` 查询模型|U-3|无法在不倒置领域依赖或污染 `Jsoup` 的前提下承载对称存储/离线抽象及后续垂直域插件|将共享原语留存 `:core-anime` 会导致未来业务模块反向依赖番剧模块|无|
|I-2|USER|在 `services/api` 新增只读 Bangumi 公开元数据字段与路由（番剧 `rank`、`/relations`、`/characters` 与支持 `tag` 过滤的目录搜索），全部新增缓存声明显式 TTL，并同步 `docs/api/openapi.yaml`、`packages/shared-types` 与 `:core-anime` 客户端及本地目录缓存|U-3 U-2|番剧详情无法展示 Ranked、关联条目、角色懒加载与标签检索，跨端契约失配|客户端直连 `api.bgm.tv` 绕过服务端单飞缓存与跨端统一契约|无|
|I-3|USER|Android 底部导航直接切换为「番剧 / 音乐 / 收藏 / 我的」4 个对等 Tab：番剧顶栏「推荐 \| 每日放送 + 搜索」、音乐顶栏「发现 \| 榜单 + 搜索 + 配置齿轮（无首屏工具方块，M1 轻量引导占位）」、收藏顶部分段「追番 \| 歌单（M1 轻量占位）\| 离线下载」带上下文记忆、我的页整合影音足迹/历史 OTA/内容来源/存储与离线管理/播放弹幕外观网络与关于|U-1|无法交付既定四栏信息架构与收藏上下文记忆，音乐与番剧入口继续割裂|保留旧四栏再二次切换会产生重复迁移与状态兼容成本|无|
|I-4|USER|番剧详情页重构为 Kazumi 轻盈风格：顶部大标题大海报、右侧放送开始/评分五星人数/Bangumi Ranked（无排名隐藏）、胶囊追番与右下悬浮开始观看/继续看 FAB（支持按外部底部叠加栏高度上移避让）；四 Tab 为概览（点击标签跳现有 `SearchScreen` 普通搜番并填入 `tag:<标签>`，保持两栏不变、不加第 3 栏或以图搜番）、选集（4 列网格+线路+批量离线下载）、关联（系列番剧互跳 + OP/ED/OST 元数据展示，M1 不做伪播放）与角色（切换时懒加载）|U-2|详情页仍为单列旧结构且点击标签误跳 AI 搜番，无法承载选集网格、关联互跳与角色懒加载|仅局部堆叠字段无法承接四 Tab 信息组织与批量离线交互|无|
|I-5|USER|引入 Android Room 数据库承接新增离线下载索引表，实现番剧选集单集/批量离线下载、队列状态管理与纯离线播放通路，并在「收藏 → 离线下载」提供查看、管理与起播入口|U-2 U-3|用户无法批量离线缓存番剧或在断网/离线列表管理与播放已下载剧集|复用在线 LRU 流缓存会被在线播放驱逐，无法持久化离线剧集|无|
|I-6|USER|扩展 `SettingsSubRoute.STORAGE` 为基于开放域注册驱动的对称「存储与离线管理」，物理隔离各域离线下载（`filesDir/offline/{domainId}`）、可实时调节上限的在线流缓存（`cacheDir/stream/{domainId}`）及封面与目录缓存（`cacheDir/meta_cover/{domainId}`），清理缓存绝不删除追番、历史、红心、歌单或已安装规则|U-4|各业务域存储无法独立计量、限额与安全清理|单一全局缓存目录无法按域独立调额且易跨域互相驱逐|无|
|I-7|EXISTING|保持既有本地持久化数据 100% 兼容不改格式（`filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 全部 25 个设置键与只读回退路径），并保持原有单测覆盖点与 CI/发布门禁不退化|F-1 F-4|升级后会导致用户追番、观看历史、已安装规则与既有设置丢失或破坏发版校验|强行迁移既有库表进 Room 风险高且违背零格式变更要求|无|
|I-8|EXISTING|保留既有高频浏览、搜索、解析、播放与诊断入口及行为：推荐页未装规则提示/继续看横滑条/排序题材筛选/AI 导视横幅、每日放送季度切换/行内排序/一起看、详情页找相似番/复制番名与 `PosterSession` 过渡、`SearchScreen` 双栏、按源预检与点击取选集顺序、在线播放加速/续播/倍速以及「我的」页网络诊断与关于子页|F-3 F-5|导航与详情重构会造成续看、一起看、AI 搜番、选源播放及设置诊断等既有能力回归|裁撤旧入口后再恢复会破坏用户习惯与已归档能力基线|无|
|I-9|REQUIRED|为 `:core-common` 配备独立 `consumer-rules.pro` 保护 `core.**` 序列化器与枚举；双域 Coil `ImageLoader` 共享单一 `MemoryCache` 并统一默认 `SingletonImageLoader`；切入新分域临时缓存目录后后台一次性回收三大旧临时缓存目录（`kira_exo_media_cache`、`kirastream_catalog_ttl`、`kira_image_cache`）|I-1 I-6 I-7 R-1|缺少 `core.**` 混淆规则会导致 Release 序列化崩溃；双独立或第三份图片内存池会令堆占用翻倍至 50% 引发 OOM 并复活旧目录；不清理旧目录将永久残留至多约 372MB 孤儿缓存|仅依赖主模块规则易漏保跨模块模型；保留旧目录会让用户白白损失磁盘空间|无|
|I-10|REQUIRED|Android 离线下载落实 `targetSdk = 35` `dataSync` 前台服务声明与超时优雅暂停、进程级共享单一 `StandaloneDatabaseProvider`、按集注入请求头且兼容 `https://` 与本地 `file:///` 清单的零反射下载执行、本地 `file:///` 清单强制复制到持久化离线目录、前台播放优先嗅探让出及 `PlayerScreen` 纯离线播放分支（绕过 `ParallelRangeDataSource`、禁预取与在线回退并保准续播历史）|I-5 I-8 R-3|Android 15 启动下载会因缺少 `dataSync` 类型崩溃；默认下载工厂丢请求头且有反射裁剪风险；不复制本地清单会被 6 小时淘汰导致离线失效；不补离线播放分支与历史元数据透传将使离线 MP4/无网起播失败或写坏观看历史|直接复用默认反射下载工厂或在线播放器分支在 Media3 1.5.1 与现行源码下不可用|无|

## 现场与判断

当前 `main`（`a80b79f`）已完成 Android 核心层向 KMP `:core-anime` 的迁移，具备 4 目标 KMP、Ktor 3.1.0、Okio 3.10.2 与 Media3 1.5.1 / Coil 3.0.4 基础。基于 `research.md` 的全仓审计、Media3 1.5.1 字节码实证与隔离 Gradle 探针，M1 启动前存在五个已确认事实：

1. **共享微内核与混淆边界**：`:core-anime` 中除 `PlatformHtml`（`Jsoup`）与 `RuleStorageException` 外，其余跨平台网络/存储/原语与 `KtorApiSupport` 均业务无关，可下沉至独立四端 KMP `:core-common`；既有 `proguard-rules.pro` 与 `:core-anime/consumer-rules.pro` 仅保护 `data.**` 未保护 `core.**`，且隔离探针已验证 Room 2.7.0 + KSP 2.1.0-1.0.29 在三模块 + R8 Release 下构建全绿（见 `R-1`、`E-4`、`E-5`）。
2. **云端元数据缺口与缓存冲突**：`services/api`、OpenAPI、shared-types 与 `:core-anime`（含 `CatalogTtlCache.CachedAnime`）均缺少 `rank`、`/relations`、`/characters`；`main.go` 默认上游把无 `rank`/英文类型/合成选集的 `BangumiDatasetProvider` 排在 `BangumiClient` 前；`CatalogService.SearchAnimes` 强制要求 `q != ""` 且缓存键未含 `tag`（见 `R-2`、`E-6`–`E-13`、`E-27`）。
3. **导航与详情重构的既有入口保护**：当前底栏为旧 4 项（`popular`/`calendar`/`favorites`/`settings`），`PopularScreen` 承载未装规则提示、继续看横滑条、排序/题材筛选与 AI 导视横幅，`CalendarScreen` 承载季度选择、行内排序与「一起看」，`DetailScreen` 为单列滚动且点击标签误跳 AI 找番、选集未内嵌、活跃快捷操作为「追番 / 找相似番 / 复制番名」（`showDiagnosticsDialog` 为死代码，真实诊断在「我的 → 高级网络与诊断」），`SettingsScreen` 另含「关于 KiraStream」子页（见 `R-5`、`E-16`–`E-18`）。
4. **Android 15 离线下载与播放器字节码约束**：`targetSdk = 35` 下 Media3 1.5.1 `DownloadService` 硬编码 `dataSync` 前台类型、`DefaultDownloaderFactory` 存在静态 Header 与反射限制、`StandaloneDatabaseProvider` 固定打开 `exoplayer_internal.db`、`M3u8LocalRewriter` 写 `cacheDir` 且 6 小时自动淘汰、`PlayerScreen` 对 MP4 走 `ParallelRangeDataSource`、就绪后启动 `HlsParallelPrefetcher`、出错触发 `autoFallbackStep`，且无选集列表时写历史会默认回落为第 1 话（见 `R-3`、`R-4`、`E-4`、`E-15`、`E-20`、`E-22`–`E-24`）。
5. **存储与内存边界**：现有在线流缓存（硬编码 256MB）、目录缓存（16MB）与单一 Coil `SingletonImageLoader`（25% 堆 + 100MB 盘）均未分域；若未统一 `SingletonImageLoader` 或双域各自持有 25% `MemoryCache` 将令堆占翻倍引发 OOM 并复活旧目录，且切换目录后若不一次性清理三大旧临时目录将残留至多约 372MB 孤儿空间（见 `R-4`、`E-19`、`E-21`）。

自动化未测边界（见 `R-6`）：Android 15 真机 `dataSync` 6 小时系统超时回调与国产 ROM 后台 WebView 嗅探冻结表现、Bangumi v0 `/v0/search/subjects` 线上限流与 ECS（256MB API / 64MB Redis）负载余量、Ubuntu CI `-Xmx2048m` 下三模块+KSP+Room+R8+Robolectric 实测峰值内存、无 Xcode 下的 iOS 运行期行为，以及横屏大字体/关闭系统动画/SharedTransition 像素级视觉表现，将在交付与验收中如实标明边界。

## 产品结果

1. **4-Tab 底部导航与全入口承接**
   - 底部常驻 4 个对等 Tab：**番剧 / 音乐 / 收藏 / 我的**（首次引导 `onboarding` 完成后直接进入「番剧」Tab）。
   - **番剧**：顶栏「推荐 | 每日放送」切换 + 右侧搜索图标（点击默认进入 `SearchScreen` 的「精确搜番名」栏，与列表内「AI 语义导视」横幅分流）。「推荐」子页保留未装规则引导条、「继续看」横滑条、三档排序与题材筛选、以及轻量「AI 语义导视」入口横幅；「每日放送」子页保留季度选择器、行内排序条与「一起看」入口；两子页各自持有独立封面过渡键，切换子页无封面跨页飞跃，标题与日期完整不裁切。
   - **音乐（M1 轻量入口壳）**：顶栏「发现 | 榜单」可切换 + 搜索图标 + 低调配置齿轮，无任何首屏工具方块；两子页、搜索与配置齿轮在 M1 均呈现清晰的非破坏性轻量引导（说明音乐内核与音源配置将于 M2 开放，不留死控件，不引入伪播放）。
   - **收藏**：顶部分段「追番 | 歌单 | 离线下载」，带上下文记忆——从「番剧」切入默认落「追番」，从「音乐」切入默认落「歌单」；保留追番状态筛选与列表能力，「歌单」在 M1 呈现轻量占位引导，「离线下载」按番剧分组呈现下载中/已暂停/已完成/失败剧集、实时进度、暂停/继续/重试/删除与离线直播入口。
   - **我的**：保留普通页面导航稳定性与既有 OTA 更新弹窗行为，统一分组呈现：影音足迹、观看历史 / 检查更新（OTA）、内容来源（番剧规则管理 + 「音乐音源与音质」M1 轻量引导入口）、扩展后的「存储与离线管理」、播放与弹幕 / 外观与主题 / 高级网络与诊断（唯一规则诊断入口） / 关于 KiraStream（`SettingsSubRoute.ABOUT`）。
2. **番剧详情页（Kazumi 轻盈四 Tab）**
   - **顶部信息区**：大标题 + 大海报（保留 `PosterSession` 共享过渡与点击放大查看）+ 右侧「放送开始 / 评分五星+评分人数 / Bangumi Ranked（`rank <= 0` 时隐藏）」+ 胶囊追番按钮；保留既有活跃快捷操作「找相似番」「复制番名」；右下悬浮「开始观看 / 继续看」FAB，支持按外部底部叠加栏高度自动上移避让，其点击行为遵循确定状态矩阵：
     - 存在续播记录（或匹配已完成离线集）→ 直接续播；
     - 已在「选集」Tab 选定播放源且加载到选集 → 直接播放该源首集；
     - 未装任何规则但存在已完成离线集 → 直接播放最近/首条离线集；
     - 未装任何规则且无离线集 → 引导前往规则管理；
     - 已装规则且尚未选源 → 打开 `SourceSheet` 选源。
   - **概览 Tab**：简介与标签；点击任意标签直接跳转现有 `SearchScreen` 的「精确搜番名」栏并自动填入 `tag:<标签>` 发起检索；`SearchScreen` 严格维持「精确搜番名 | AI 语义导视」两栏不变，不增第 3 搜索 Tab，不增以图搜番。
   - **选集 Tab**：严格遵守既有按源预检与点击源条目才获取该条选集顺序。若存在历史续播源可按需为该单源加载选集；从「选集」Tab 打开 `SourceSheet` 并点击源条目时，获取该单源选集回填展示在「选集」Tab 4 列网格中（不强制直接跳转播放器），顶部工具行呈现「当前源名称 + 换源」与线路切换、批量离线模式开关；加载中、空集与获取失败均提供加载/重试/换源恢复态；若未装任何规则且无离线剧集则展示“尚未安装规则 · 前往规则管理”引导态（若有已完成离线剧集仍展示离线可播剧集）。
   - **关联 Tab**：展示 Bangumi 关联条目，分为「相关番剧」（点击直接跳转对应番剧详情页，保留导航返回栈）与「原声音乐（OP/ED/OST）」（M1 展示封面、关系标签、曲目/专辑标题与 M2 开放试听说明，不做伪播放）；支持加载、空态、失败与重试。
   - **角色 Tab**：仅在用户首次切至「角色」Tab 时按需发起懒加载，按主要角色优先展示角色头像、姓名、角色定位与 CV 信息，支持加载、空态、失败与重试；切换番剧 `bgmId` 时自动取消过期请求防串数据。
3. **番剧批量离线下载与纯离线播放**
   - 用户可在详情页「选集」勾选单集或多集发起离线下载（对已处于排队/解析/下载/完成态的剧集自动幂等去重标记、不可重复入队），或在「收藏 → 离线下载」管理全部任务（查看状态/进度/体积、暂停、继续、重试、单集或整番删除）。
   - 已完成下载的剧集无论从「收藏 → 离线下载」还是从详情页「选集」（即便规则仍存在）进入，在飞行模式、断网或对应规则已删除时均优先走纯离线通路直接播放，精准写入该集 `episodeIndex`、`episodeTitle` 与 `episodeId` 续播历史（绝不回落篡改为“第 1 话”），弹幕与云同步在纯离线断网下静默跳过不产生无限重连或错误弹窗；若离线文件异常缺失或损坏，呈现离线专属失败恢复提示（返回或前往离线管理重下/删除，不展示“切换其他线路”）；前台在线播放始终抢占嗅探优先级不被后台批量下载卡死。
4. **对称分域「存储与离线管理」（`SettingsSubRoute.STORAGE`）**
   - 界面按已注册业务域动态对称呈现（M1 注册番剧与音乐双域存储概况）：每域独立展示「离线下载占用与明细入口」「在线流缓存占用与多档可调上限（默认 256MB，调整后即时生效并驱逐超出部分）」「封面与目录缓存占用」与一键分域清理缓存。
   - 当某域未装配离线引擎（如 M1 音乐域）时，显示零离线与“M2 开放离线能力”轻量说明（不提供指向番剧列表的错跳入口或死按钮）；其在线流缓存上限偏好仍可独立保存（待 M2 流引擎接入生效），分域清缓存正常清理该域临时目录。
   - 清理任何临时缓存绝不删除追番、观看历史、已安装规则、既有设置键、红心/歌单或已下载离线剧集。

## 改动边界与选择

- **本次交付目标**：落地 M1 六大核心范围（`I-1`–`I-6`）与四项兼容性/稳定性护栏（`I-7`–`I-10`），使 M1 成为可独立验收、独立发布、独立回退的完整里程碑。
- **明确非目标（留待 M2–M4）**：
  - 不创建 `:core-music`，不引入 `quickjs-kt`、`PipePipeExtractor`、`MaterialKolor`、`MediaSessionService`、真实 MiniPlayer、洛雪/视频源音乐抓取、歌单导入或关联 OP/ED/OST 真实试听；
  - 不新增第 3 搜索 Tab 或以图搜番，不在音乐 Tab 放首屏工具方块，不改造 AI 语义搜番算法；
  - 不在详情页新增未授权的“规则诊断”入口（保留「我的 → 高级网络与诊断」唯一入口）；
  - 不迁移既有持久化数据（`kirastream_library_v1.json`、`installed-rules.db`、`SharedPreferences` 25 键）进 Room 或变更其磁盘格式；
  - 不实现 Desktop/Web/Admin/iOS 页面 UI（仅保持 KMP 4 目标编译与 `openapi.yaml`/`packages/shared-types` 同步），不让服务端代理第三方音视频流；
  - M1 中 `:core-common` 的 `MediaFocusCoordinator` 仅提供极简纯状态协调契约与单测，不提前引入 Android `AudioManager` 音频焦点实现或 M2 音乐联动。
- **最小方案与舍弃方案**：
  - 采用四端业务无关 `:core-common` 微内核（开放 `DomainId` + 窄 Port + `StorageDomainRegistration`），舍弃封闭领域枚举与中心化平台布尔清单；
  - 采用 `services/api` 只读元数据扩展 + 显式 TTL Redis 缓存 + 跨端契约同步，舍弃客户端直连 `api.bgm.tv`；
  - 采用 Android Room 2.7.0 仅存新离线索引表 + 进程级单锁设施（`KiraStreamApp` 持有）+ Media3 合规 `dataSync` 前台下载服务 + 自定义每集 Header 零反射下载工厂 + 无死锁 `DynamicLruCacheEvictor` + 统一 `SingletonImageLoader` 共享 `MemoryCache`，舍弃强迁旧库、`AppContainer` 持有单锁缓存、默认反射下载工厂、在线/离线共用 `SimpleCache` 或多份堆内存池。
- **待决产品项**：无阻塞级待决产品项（M1 四项关键决策与微内核架构约束均已在当前会话获用户确认）。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|resolution.core-common-microkernel|新增四端 KMP 业务无关微内核模块 `:core-common`（Android/Desktop/iOS Arm64/iOS Sim），承接共享网络、存储、原语与 Ktor 支撑，并提供开放式域标识 `DomainId`、存储分层与域注册契约、离线下载状态机与存储/引擎窄接口、极简纯状态 `MediaFocusCoordinator` 与全局偏好接口 `AppPreferences`；模块内所有源集不含任何单业务域概念、封闭业务枚举或平台布尔清单，自配 `consumer-rules.pro` 显式保护 `core.**` 序列化器与枚举；`:core-anime` 单向依赖 `:core-common`（保留 `PlatformHtml`/`RuleStorageException`）并扩展 `AnimeSummary.rank`、`RelatedSubject`、`AnimeCharacter` 与 `AnimeSearchQuery`|I-1 I-9|
|AC-2|ADDED|resolution.catalog-metadata-api|在 `services/api` 补齐只读 Bangumi 公开元数据能力：解码并透传番剧 `rank`（兼容顶层 `rank` 与 `rating.rank` 及日历条目；详情优先 `BangumiClient` 且仅在非 `ErrNotFound` 上游故障时回退 `BangumiDatasetProvider`，热门/`tag` 搜索/详情及回退至 `BangumiClient` 时均透传真实 `rank`）、新增 `GET /api/v1/catalog/animes/{bgmId}/relations`（仅返回 `anime`/`music` 关联对象封套）与 `GET /api/v1/catalog/animes/{bgmId}/characters`（按主要角色优先排序并截断上限）、放宽 `GET /api/v1/catalog/search` 允许 `q` 或 `tag` 至少其一非空且将 `tag` 纳入无双前缀缓存键并经独立 `POST /v0/search/subjects` 通道检索（不注入默认地区或排名过滤）；所有新增 Redis 缓存均声明显式 TTL（relations/characters 为 24h）并受单飞保护与脱敏访问日志覆盖；同步更新 `docs/api/openapi.yaml`、`packages/shared-types` 与 `:core-anime` API/Repository/本地 `CatalogTtlCache`（含 `CachedAnime.rank` 向后兼容与 7 天关联/角色盘缓存）|I-2|
|AC-3|ADDED|navigation.tab-shell|Android 底部导航直接切换为「番剧 / 音乐 / 收藏 / 我的」4 个对等 Tab（首次引导完成落「番剧」）：番剧顶栏为「推荐 \| 每日放送」与搜索图标（默认进 `SearchScreen` 精确搜番栏；推荐保留未装规则提示、继续看横滑条、排序题材筛选与 AI 导视横幅，每日放送保留季度切换、行内排序与一起看，两子页封面过渡键独立不跨页飞跃，卡片日期完整不裁切）；音乐顶栏为「发现 \| 榜单」、搜索图标与配置齿轮（无首屏工具方块，M1 各交互均呈现明确的非破坏性轻量引导）；收藏顶部分段为「追番 \| 歌单（M1 轻量占位）\| 离线下载」并具备按来源 Tab 记忆默认分段的上下文记忆；我的页按普通导航组织影音足迹、历史/OTA（保留既有更新弹窗行为）、内容来源（番剧规则 + 音乐音源与音质 M1 轻量引导）、存储与离线管理、播放弹幕/外观/高级网络与诊断（唯一规则诊断入口）/关于 KiraStream|I-3 I-8|
|AC-4|ADDED|navigation.anime-detail|番剧详情页重构为 Kazumi 轻盈四 Tab 布局：顶部呈现大标题、大海报（保留 `PosterSession` 共享过渡与点击放大）、右侧放送开始/评分五星人数/Bangumi Ranked（无排名时隐藏）、胶囊追番按钮、既有活跃快捷操作（找相似番、复制番名）与右下悬浮开始观看/继续看 FAB（支持按外部底部叠加栏高度自动上移避让，按续播/已选源/仅离线/无规则/待选源五态矩阵响应）；概览 Tab 点击标签跳转现有 `SearchScreen` 精确搜番栏并填入 `tag:<标签>` 触发 `tag` 检索（保持两栏不变，不增第 3 栏或以图搜番）；选集 Tab 严守按源预检与点击选源才取选集顺序，支持点击 `SourceSheet` 源条目回填 4 列网格、当前源与换源入口、线路切换、批量离线下载及加载/空集/失败/无规则恢复态；关联 Tab 展示系列番剧互跳与 OP/ED/OST 音乐元数据（M1 不做伪播放）；角色 Tab 仅在首次切入时懒加载且切换番剧取消过期回调，四 Tab 均具备加载、空态、失败与重试恢复|I-4 I-8|
|AC-5|ADDED|playback.anime-offline|引入 Android Room 2.7.0（独立 `kira_local.db`）承接离线下载索引表，实现番剧选集单集与批量离线下载（对已排队/下载中/已完成集幂等去重）、队列状态机与暂停/继续/重试/异步安全删除（「收藏 → 离线下载」与详情选集双向联动）及纯离线播放通路；满足 `targetSdk = 35` `dataSync` 前台服务权限/声明与超时优雅暂停处置、进程级共享单一 `StandaloneDatabaseProvider`、按集注入规则请求头且同时兼容 `https://` 与本地 `file:///` 清单（强制复制至 `filesDir/offline/anime/manifests/`）的零反射下载执行、前台在线播放优先抢占嗅探让出，以及播放器命中已完成离线剧集时（不论是否携带播放规则）均优先走纯离线只读分支（绕过 `WebViewStreamSniffer` 与 `ParallelRangeDataSource`、禁用 `HlsParallelPrefetcher`、`autoFallbackStep` 与断网弹幕重连，精准写回该集序号与标题续播历史，文件损坏时呈现离线专属恢复提示）|I-5 I-10|
|AC-6|ADDED|playback.domain-storage|扩展 `SettingsSubRoute.STORAGE` 为基于 `StorageDomainRegistration` 动态驱动的对称分域「存储与离线管理」，物理隔离各域离线目录（`filesDir/offline/{domainId}`）、在线流缓存目录（`cacheDir/stream/{domainId}`，支持运行时无死锁动态调整容量上限并立即驱逐超出部分且按开放前缀键持久化）与封面/目录缓存目录（`cacheDir/meta_cover/{domainId}/{catalog_ttl,covers}`）；全进程统一 `SingletonImageLoader` 返回番剧域实例并与音乐域 `ImageLoader` 共享单一 `MemoryCache`（维持 25% 堆上限不翻倍）；切换新目录后后台一次性幂等清理旧版 `kira_exo_media_cache`、`kirastream_catalog_ttl` 与 `kira_image_cache` 临时目录；未装配离线引擎的域呈现轻量说明不误跳不崩溃，任何分域清理临时缓存操作均拒绝且绝不触碰用户库、已安装规则、设置键或离线媒体|I-6 I-9|
|AC-7|MODIFIED|resolution.android-parity-and-data|在 M1 落地 `:core-common` 拆分、4-Tab 导航、番剧详情重构、番剧离线下载与分域存储后，既有本地持久化用户数据路径与磁盘格式（`filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db` SQLite、`SharedPreferences` 全部 25 个既有设置键及旧版规则迁移/只读回退路径）保持 100% 兼容零损失；新增离线索引严格隔离在独立 Room 数据库 `kira_local.db` 且进程级单锁设施在 `reloadContainer()` 时零重建崩溃；仅临时目录缓存由旧路径迁至分域目录 `cacheDir/meta_cover/anime/catalog_ttl` 并一次性回收旧临时目录；既有在线播放加速/续播/倍速、本地规则解析与设置页诊断脱敏行为不退化，原有 39 个基线测试类（>=126 非重复基线用例）覆盖点全部保留通过且 CI/发版门禁不退化|I-7 I-8 I-9|

处置 resolution.android-parity-and-data#1 S-20 保留全部既有持久化用户数据（kirastream_library_v1.json、installed-rules.db 与 SharedPreferences 25 键）及 39 个基线测试类覆盖点，仅放开 M1 已获批的导航详情重构与临时目录缓存分域迁移

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|`:core-common` 与 `:core-anime` 已按微内核拆分，含 `DomainId`、`StorageTier`、`OfflineDownloadItem`、`DownloadState`、`MediaFocusCoordinator`、`AppPreferences` 与 `consumer-rules.pro`|执行扩展后的模块边界脚本、4 目标 KMP 编译（Android/Desktop/iOS Arm64/iOS Sim）与 Release R8 打包|`:core-common` 全源集零平台与单域污染、零封闭域枚举与布尔能力清单；四端编译与单测通过；`consumer-rules.pro` 与 R8 产物明确保留 `core.**` 序列化器、枚举及 Room 生成类|
|S-2|AC-1|边界|输入非法 `DomainId`（路径穿越/大写/空格）、非法 `DownloadState` 跃迁（含 `RESOLVING->QUEUED` 等合法边对照），或 `AnimeSearchQuery` 解析 `tag:科幻` / `tag：科幻` / `TAG:科幻` / `tag:校园 青春` / `tag:` / 纯关键词|调用纯函数校验器与状态机策略|非法 `DomainId` 与非法状态跃迁被确定性拒绝，合法边全部放行；`tag:` 语法兼容大小写与全半角冒号准确拆分 `tag` 与 `keyword` 且空标签降级为普通搜索|
|S-3|AC-1|失败|`:core-common` 的 `DomainStoragePort` 收到针对 `USER_LIBRARY` 或 `OFFLINE_MEDIA` 的临时缓存清理调用，或 `MediaFocusCoordinator` 收到非持有者释放请求|调用对应微内核契约方法|清理临时缓存显式拒绝受保护层级不发生任何删文件动作；非持有者释放不破坏当前焦点状态|
|S-4|AC-2|正常|服务端采用默认上游顺序 `bangumi_dataset,bangumi,anilist`，Bangumi 返回详情 `rating.rank`、冷门番 `rank==0`、搜索顶层 `rank`、日历 `rank`、含多类型关联及超 30 条角色|依次请求详情（有排名与无排名冷门番）、热门、纯 `tag=科幻` 与 `q+tag` 搜索、`/relations` 与 `/characters`|有排名番透传真实 `rank`、冷门番直接返回真实中文详情不误降级数据集；纯 `tag` 搜索不注入默认地区或排名过滤；`/relations` 仅返 `anime`/`music` 对象封套；`/characters` 主角在前截断上限；新增 Redis Key 精确无双前缀且带显式 TTL（relations/characters 为 24h）；访问日志输出脱敏模板|
|S-5|AC-2|边界|本地盘缓存已存有旧版不含 `rank` 的 `CachedAnime` JSON，且新增 7 天关联/角色缓存；服务端收到 `q=""&tag="   "`、非法 `bgmId` 及同 `q` 异 `tag` 并发请求|客户端读写新旧盘缓存，服务端校验参数并查询缓存|旧版 `CachedAnime` 无损反序列化且 `rank == 0`，7 天关联/角色盘缓存命中过期与清理正常；空参及非法 `bgmId` 返回 `400`；不同 `tag` 命中不同无双前缀缓存键零串台|
|S-6|AC-2|失败|Bangumi 上游超时/返回 `503` 不可用，或返回 `404` 不存在|请求番剧详情、`/relations` 或 `/characters`|详情仅在非 `404` 上游故障时自动回退 `BangumiDatasetProvider` 返回基础信息（`404` 透传不存在）；`/relations` 与 `/characters` 归一化返回受控上游错误并记录脱敏访问日志|
|S-7|AC-3|正常|应用已启动并处于新 4-Tab 底部导航（含 `onboarding` 刚完成）|依次在「番剧（推荐\|每日放送）」与「音乐（发现\|榜单）」间切换，点击番剧顶栏搜索图标，分别从「番剧」和「音乐」切入「收藏」，并打开「我的」各分区（含关于页）|引导完成后落「番剧」；番剧搜索图标默认进精确搜番栏；从番剧进收藏默认落「追番」、从音乐进收藏默认落「歌单」；我的页影音足迹/历史 OTA/内容来源/存储/播放外观/网络诊断/关于完整可达|
|S-8|AC-3|边界|用户停留在 M1「音乐」Tab（发现/榜单/搜索/齿轮）、「收藏 → 歌单」或「我的 → 内容来源 → 音乐音源与音质」|点击各音乐入口与子页切换|无首屏工具方块，所有交互均给予清晰的 M2 轻量引导提示、无死按钮且不触发任何音频播放或崩溃|
|S-9|AC-3|保留|推荐页已存续看记录与未装规则状态、推荐与每日放送含同一番剧、我的页滚动至中部并收到历史格式 OTA 更新说明|切换推荐/每日放送、核对排序筛选与一起看、核对封面过渡键、卡片日期及我的子页与 OTA 弹窗|推荐保留未装规则条/继续看横滑条/排序题材筛选/AI 导视横幅，每日放送保留季度选择/行内排序/一起看，两子页封面键独立不跨页飞跃，卡片日期、我的子页/网络诊断/关于与 OTA 弹窗零退化|
|S-10|AC-4|正常|番剧详情返回非零 `rank`、标签、关联番剧与 OP/ED/OST 音乐、角色列表，且已装规则并存在续播源或手选源|进入详情，点概览标签、在选集 Tab 经 `SourceSheet` 选源与换源、点关联番剧互跳、首次切角色 Tab 并快速切番剧验证乱序取消|顶部大海报/日期/五星人数/Ranked/胶囊追番/FAB 完整；点标签切 `SearchScreen` 精确搜番并按 `tag` 参数检索；`SourceSheet` 选源回填 4 列网格且可换源；角色首次切入才加载、连点不重发、切番剧取消过期回调不覆盖新页|
|S-11|AC-4|边界|某冷门番 `rank == 0`；传入非零底部叠加栏高度；未装任何规则（区分有无已完成离线集）；点关联 OP/ED/OST；或选集/关联/角色为空或失败|渲染各状态并点击 FAB 与重试/换源按钮|无排名隐藏 `Ranked` 不显示 `#0`；FAB 按传入高度上移并严格按五态矩阵响应（无规则无离线引导规则管理、无规则有离线直播离线集）；OP/ED/OST 展示元数据与 M2 说明不做伪播放；选集/关联/角色空态与失败态均可重试恢复|
|S-12|AC-4|保留|尚未选择播放源但已存在多条已装规则，详情页展示既有活跃快捷操作|进入详情「选集」Tab 查看预检行为，核对找相似番/复制番名、`PosterSession` 与 `SearchScreen` 栏位|未点源条目时绝不自动抓取全部规则选集；保留找相似番与复制番名快捷操作（不在详情页新增未授权诊断入口）；`SearchScreen` 严格维持精确搜番与 AI 语义两栏且无第 3 栏或以图搜番|
|S-13|AC-5|正常|已选定含自定义 `Referer`/`User-Agent`/Cookie 的番剧源（含 HTTPS MP4 与本地重写 `file:///` m3u8 两种样本）|选集 Tab 批量勾选 2 集下载完成（含重复勾选幂等校验），随后在断网条件下分别从「收藏 → 离线下载」（`rule == null`）与详情「选集」（`rule != null`）起播第 5 话|本地 `file:///` 清单复制到 `filesDir/offline/anime/manifests/` 后下载完成写入 `kira_local.db`；双入口均优先命中纯离线只读 `CacheDataSource` 绕过嗅探/`ParallelRangeDataSource`/预取/在线回退与弹幕重连，正确写出第 5 话序号与标题续播历史|
|S-14|AC-5|边界|后台正在批量嗅探下载第 2 集时，用户前台点击在线播放；或下载服务触发 Android 15 `dataSync` 超时回调、后台启动受限异常、通知权限被拒及暂停/继续|发起前台起播、注入超时/异常/拒权并执行暂停继续|前台播放抢占取消后台嗅探使受让集回归 `QUEUED`；超时与暂停优雅落盘 `PAUSED` 保留分片可续传；后台启动受限与拒权均优雅降级提示不崩溃|
|S-15|AC-5|失败|同批 2 集下载中第 1 集遇挑战/403 失败；另分别在 `RESOLVING`/`DOWNLOADING` 与 `COMPLETED` 态删除任务；以及模拟已离线文件损坏起播|观察批处理、删除回调清理与损坏离线起播|失败集落盘 `FAILED` 且不阻断同批他集、支持重试；进行中删除立即取消嗅探无僵尸写回，已入队删除经 `onDownloadRemoved` 后清零 Room/缓存/清单无孤儿文件；离线损坏提示离线专属恢复文案不走在线回退|
|S-16|AC-5|保留|用户播放未离线下载的在线 HLS 或 MP4 剧集|正常在线起播、拖动远跳与触发续播|在线播放完全沿用既有 `ParallelRangeDataSource`、在线流缓存、并发预取、续播目标画面证据与五档倍速行为零退化|
|S-17|AC-6|正常|设置页「存储与离线管理」已注册番剧与音乐双域，番剧域含离线文件、在线流缓存、封面与目录缓存|查看分域统计、多线程并发写流缓存同时调低上限再调高上限、再点击清理番剧临时缓存并继续写入新缓存|调低上限无死锁即时按 LRU 顺序驱逐超出部分，调高不误删；清理后番剧流与封面目录归零且同一 `SimpleCache` 可继续正常写入，番剧离线目录、用户库、25 既有设置键与音乐域目录丝毫不受影响|
|S-18|AC-6|边界|设备升级残留三大旧临时缓存目录及受保护用户文件；初始化双域 Coil `ImageLoader` 与 `SingletonImageLoader`；且连续两次触发 `KiraStreamApp.reloadContainer()`|首次启动执行旧目录清理与双域图片加载，随后两次修改 `apiBaseUrl` 触发 `reloadContainer()`|仅白名单三大旧目录被一次性幂等清理（部分失败不置完成标、不误删新目录与 `filesDir/*`）；`SingletonImageLoader === animeImageLoader` 且与 `musicImageLoader` 共享唯一 `MemoryCache`；`reloadContainer()` 仅关旧 `HttpClient` 不重建单锁 `SimpleCache`/`StandaloneDatabaseProvider`/Room|
|S-19|AC-6|失败|音乐域在 M1 未装配 `OfflineDownloadEngine`（`null`）；且模拟缓存目录存在短暂被占用文件导致清理失败|打开存储管理点击音乐域与调节音乐流缓存上限，并触发受阻域清理|音乐域显示零离线与 M2 开放说明（无错跳番剧列表或死按钮），流上限偏好按开放前缀键独立保存；清理受阻返回受控失败并保留真实剩余字节不虚报归零|
|S-20|AC-7|保留|磁盘上已存在由旧版写出的 `filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 全部 25 个设置键与 `RuleSnapshot` 黄金样本|初始化 M1 迁移后的 `LocalLibraryStore`、`AppPreferences`/`DeviceSettingsStore`、`KazumiRuleStore`、新 `CatalogTtlCache`（新目录）与 Room `kira_local.db`，叠加写入新流缓存配额键并执行全量基线与门禁测试|全部既有持久化用户数据与 25 键无损读出并按原格式写回；`installed-rules.db` 与 `kira_local.db` 共存互不干扰；原有 39 个基线测试类（>=126 非重复基线用例）覆盖点全部通过且 CI/Release DEX 门禁无退化|

## 自审反例

1. **反例 A（边界脚本漏扫全源集/封闭域枚举或 R8 漏保序列化器）**：若仅扫描 `commonMain` 且不拦截 `enum class MediaDomain` / `PlatformCapabilities` 或仅检查 `consumer-rules.pro` 文件存在，违规代码可绕过门禁并在 Release R8 崩溃。**新断言排除**：`S-1` / `V-1.a` 扩展 `check_kmp_boundaries.sh` 扫描 `:core-common` 全源集与 `consumer-rules.pro` 实质规则，并在 `:app:assembleRelease` 核验 R8 `seeds.txt`/DEX 保留 `core.**` 序列化器与 Room 生成类。
2. **反例 B（`RedisCatalogStore` 漏传 TTL、纯 `tag` 搜索夹带 `"日本"`、冷门番 `rank==0` 误降级）**：仅测 `MemoryCatalogStore` 会被其默认 TTL 兜底掩盖 `TTL=0` 漏洞，不查 POST 请求体与冷门番详情会让过滤错误与英文假选集上线。**新断言排除**：`S-4` / `V-4.a` 穿透真实 `RedisCatalogStore`（RESP stub）与记录型缓存验证 4 个无双前缀键与显式 TTL、校验 `POST /v0/search/subjects` 请求体零默认过滤、验证 `rank==0` 不回退旧数据集并挂真实 `WithAccessLog` 验收脱敏日志。
3. **反例 C（离线 `rule != null` 误走嗅探、离线起播写坏历史、进行中删除遗留僵尸任务）**：若仅测 `rule == null` 离线起播或仅测完成后删除，用户从详情选集断网起播仍会触发嗅探、从离线列表播放第 5 话会把历史覆盖为“第 1 话”、解析中删除会残留幽灵任务与清单。**新断言排除**：`S-13`、`S-15` / `V-13.a`、`V-13.b`、`V-15.b` 以真实 Room/SQLite + `DefaultDataSource` 覆盖双入口纯离线闭环、精确集号标题历史写回与进行中删除零残留。
4. **反例 D（`DynamicLruCacheEvictor` AB-BA 死锁、`reloadContainer()` 双开 `SimpleCache` 崩溃、默认 `AsyncImage` 创建第三份 `MemoryCache`）**：单线程串行测试抓不住 `SimpleCache` 监视器与 `evictorLock` 的死锁，也抓不住修改 API 地址重建容器锁崩溃与新页 `AsyncImage` 复活 `kira_image_cache`。**新断言排除**：`S-17`、`S-18` / `V-17.a`、`V-18.a`、`V-18.b` 覆盖多线程并发调额与清理后继续写入、`SingletonImageLoader === animeImageLoader` 唯一内存池断言及连续两次 `reloadContainer()` 单例存活断言。
5. **反例 E（以死代码冒充既有入口或旧基线用例数留出删测漏洞）**：将 `DetailScreen.kt` 未置真的 `showDiagnosticsDialog` 当既有入口会强制增加未授权 UI，沿用过时的 32/109 门槛会允许重构中静默删除 15+ 既有测试。**新断言排除**：移除伪详情诊断入口并将诊断保留锚定在「我的 → 高级网络与诊断」，`AC-7`/`S-20`/`V-20.a` 锁定当前主干真实的 39 个测试类（>=126 非重复基线用例）零删减。
