# Android 本地解析

基线 5bc5abd。核对 DetailScreen.searchSingleRule、KazumiRuleEngine 与 WebViewStreamSniffer.completeSession。现有错误与空结果可走同一分支，捕获候选后缺少后续播放证明。均属观察项。历史背景见[规则引擎](../../20261214-phase7-kazumi-rule-engine/spec.md)。

### resolution.search
端侧并发检索各源，按当前作品区分明确匹配和待确认候选。每源自动最多三个不同词，精确命中即停，空或仅候选可补搜，错误或已识别的挑战停止。手动指定词只搜该源一次，保留已有候选、选集选线和其他源结果，拒绝过时回调。
- 正常 | 主词只回错季或为空，精确别名含目标 | 分别搜索甲乙 | 甲继续搜到正确季度，乙首词明确即停
- 边界 | 三词都没有明确匹配 | 同一地址反复出现 | 合并源内候选并停止，不混合其他源
- 失败 | 一源失败或需验证，另一源可用 | 首词即失败或补搜时失败 | 受阻来源停止补搜，保留先前候选与失败或验证操作，不清空其他源
- 保留 | 自动搜索未结束 | 只给甲改词或手选别名 | 甲只查指定词一次，不改变目标，旧结果失效，乙继续
- 边界 | 大小写、全半角及空格变体，多个同义词 | 生成并核对候选 | 等价请求只发一次，保留季数和有意义的数字
- 边界 | 同名系列、重制版、别名不完整 | 仅有标题可比较 | 不能确认的条目保留手选，已知冲突不得算匹配

### resolution.candidate-result
仅把属于本次选集的候选交付给播放器。区分未开始等待、实际等待到期、捕获地址、实际媒体响应、解码和画面。候选不等于播放成功，本地状态不冒充 HTTP。已确认的播放错误走既有同集恢复。
- 失败 | 选集成功但无候选 | 客户端等待到期 | 说明等待视频地址超时
- 正常 | 捕获到候选 | 媒体加载并正常出帧 | 只在证据对应阶段报告结果
- 失败 | 已有候选 | 真实媒体拒绝或容器解析失败 | 保留已知阶段和现有同集恢复
- 边界 | 两段都可解码 | 播放同长合法样片与含错误字样的样片 | 不按长度判断失败或新增操作
- 边界 | 旧页面仍有回调 | 换集后原页面才返回候选 | 不得把旧地址交付给新集

### resolution.search-time
播放源列表随各源有效结果显示本轮搜索总耗时，含实际别名尝试。无可比命中时保留原状态和手动入口，不沿用过期时间，不发额外测速请求。
- 正常 | 甲乙并发 | 甲命中而乙未结束 | 甲显示本轮搜索毫秒数，乙仍显示检索中
- 边界 | 首词失败后别名命中 | 展示结果 | 显示包含两次尝试的总耗时
- 失败 | 旧轮有耗时 | 新轮为空或失败，旧回调迟到 | 旧耗时消失，保留新状态和重搜入口
- 保留 | 验证后直接有条目或需重搜 | 返回列表 | 直接命中无耗时，重搜命中仅计新轮
- 边界 | 当前页面已有结果 | 重开列表、换番或替换规则 | 重开不加请求，换番或替换不沿用旧值

### resolution.source-order
按明确匹配、仅候选、检索中、需验证、无结果、失败分组。组内按本轮实测总耗时升序，无计时排本组末尾，平局按安装序。每源默认预览最可信一条，可展开手选，交互中不移行，保留展开、选择和续播对象。
- 正常 | 来源分布在不同状态 | 响应陆续完成 | 优先明确匹配，按组动态排序，不等待全部完成
- 边界 | 同组耗时相等或没有耗时 | 验证页直接回候选，或原词重搜 | 无计时在本组末尾，同耗时按安装顺序，恢复结果也做作品判断
- 正常 | 同一源有明确、错季和番外 | 预览、展开并手选番外 | 默认仅最可信一条，展开可纠错，点击才获取该条选集
- 保留 | 用户按住条目、打开菜单、滚动或已有历史 | 其他源超越原首位 | 交互中不换位，不抢焦点，不改变展开和续播来源

### resolution.rule-check
进入管理或主动刷新只读检查当前目录，离线可用，区分未装、可更新、来源待确认与检查失败，补装与更新互不遮挡。
- 正常 | 同源甲有新版，乙缺失 | 进入管理 | 补装和更新都可达
- 保留 | 无网络 | 进入、刷新 | 保留本地及手动入口
- 边界 | 地址返回规则正文 | 打开后主动导入 | 先预览后导入

### resolution.rule-write
用户明确操作后按来源、版本和正文逐条校验，手动或未知来源不自动替换。失败保持原规则、历史关联与正在播放的会话。验证码开关本身不影响安装，沿用现有手动入口。
- 正常 | 两项升级一项缺失 | 更新全部后重启 | 逐项保存成功，失败可重试
- 边界 | 旧版或手动同名 | 批量再单独操作 | 批量跳过，单项确认后才绑定
- 失败 | 目录已加载 | 切换地址或镜像并迟到 | 丢弃旧批次
- 失败 | 下载文件不符 | 提交前校验 | 拒绝不匹配项
- 保留 | 播放中有历史 | 升级或注入写失败 | 当前会话和历史不丢

### resolution.onboarding
首次说明用途，允许跳过、手动配置或从当前仓库选来源。按原序预选至多六个，展示真实加载和选择状态，安装结果可判断、可恢复，不覆盖已装规则。
- 正常 | 首次无安装 | 选择来源并安装 | 说明用途，添加成功进入首页
- 保留 | 自定义镜像 | 展开、编辑、返回或手动导入 | 原能力可达，保留已装项
- 边界 | 只有三项或零选择 | 重置、取消全部和全选 | 计数正确，空选不可提交
- 失败 | 目录迟到或不可用 | 从甲切乙后甲返回 | 不显示旧结果，空和失败分开
- 失败 | 部分失败 | 连点安装再重试 | 保留成功，只重试所选失败项
- 保留 | 全失败 | 跳过后重新配置 | 只在明确跳过后进入浏览
- 边界 | 正在安装 | 返回或终止进程再打开 | 读取已提交项，旧回调无写入
- 失败 | 勾选乙 | 收到错误或冲突内容 | 拒绝写入，不覆盖甲乙
- 正常 | 部分安装成功 | 直接继续 | 标记完成，进入首页，保留成功项

### resolution.site-challenge
仅在已启用规则有明确挑战证据时提示网站验证并暂停该源，保留单源菜单兜底，不把空列表或普通失败当作验证。
- 正常 | 甲有启用的验证特征，乙正常 | 甲返回验证页 | 只在甲提示去验证，停止甲的别名，乙仍可选
- 失败 | 正常空、连接失败、无特征的拒绝页 | 各自检索结束 | 空与失败分开，均不提示需要验证
- 保留 | 配置缺失、关闭、无效或网页未命中特征 | 用户从单源菜单打开网页 | 仅由用户发起，仍可原词重试
- 边界 | 正常页和挑战页引用相同资源 | 规则命中公共特征 | 只在有明确挑战内容时提示，普通条目仍可用

### resolution.site-recovery
由用户在站点完成操作，可靠信号触发本轮单源恢复，无信号可手动重试。适用的 GET 结果直接复用，其余原词重搜一次。区分仍需验证和失败，退出释放页面，旧回调无效，不执行规则脚本。
- 正常 | 本人完成同站同词 GET 验证 | 有效结果页就绪并重复回调 | 只应用一次，直接展示候选，不重搜、不计人工耗时
- 正常 | API 或 POST 验证页无法直接复用 | 完成后恢复查询 | 只按原参数重搜一次，保留会话，只计新请求
- 边界 | 网页仍在挑战、空白、中转或离站 | 页面加载结束 | 不自动报成功或提交结果
- 失败 | 加载或恢复超时，或用户取消 | 旧回调迟到 | 可退出并重试，清理页面，不覆盖当前状态
- 边界 | 重复打开、同名规则替换、改词或离开详情 | 收到本轮或旧轮完成信号 | 仅保留当前有效任务，过期任务不写结果或验证标记
- 失败 | 原词重搜已触发 | 分别返回挑战、空列表和网络错误 | 明确显示仍需验证、未找到、重试，均不提示成功
- 边界 | 同站另一关键词也有合法条目 | 旧页面先完成，原词后完成 | 异词不提交，本词有效结果无需再次点击即可恢复

### resolution.core-anime-commonmain
核心领域与数据层（`domain/`、`data/remote/` 4 个 REST API 与 2 个 WebSocket 客户端、`data/repository/`、`data/rule/` 核心逻辑、`data/local/` 核心逻辑与 `data/media/` 指纹计算）迁入 `:core-anime` 的 `commonMain`，不引用任何 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*`；网络层以 Ktor 3 替代（保留 400/404/5xx/断网错误归一化且重抛 `CancellationException`、HTML/API 双路径 20s `request+socket` 搜索超时、双 WebSocket 引擎层 30s 心跳与跨引擎 404 断重连、有序出站通道与释放、不发受限头 `Connection`），文件/哈希/编码、严格 URL 与格式化以 `Okio` 和纯 Kotlin 替代，HTML/XPath 评估通过 `commonMain` 抽象在 Android/Desktop 保留 `Jsoup`、在 `iosMain` 提供编译级占位；`:app` 中既有的 `Media3`/`Coil`/`CoverFallbackInterceptor`/`AppUpdater` 保持不动
- 正常 | Ktor 3 REST 与规则引擎客户端接管 `CatalogApi`/`DanmakuApi`/`SyncApi`/`AiApi`、`WatchPartyClient` HTTP 及 `KazumiRuleEngine` | 使用 `ktor-client-mock` 穿透真实 Ktor 实现测试目录/弹幕/同步/AI/一起看房间、HTML XPath 搜索与选集、API 规则、`fetchRawTextWithFallback` 及 Okio 缓存与指纹计算 | 所有路径/查询/响应解析、`formatRating` 边界、MD5/SHA-256/HMAC、RFC 8089 `file:///` 与 XPath 提取均与基线等价，不携带受限头 `Connection`
- 失败 | Ktor 3 客户端遭遇 HTTP 400、404、500、网络 `IOException`、协程取消、HTML/API 搜索慢响应（>10s 但 <20s）或真实 OkHttp 引擎 `WatchPartyClient` 握手返回 HTTP 404 / 503 | 调用 4 个 Repository、`KazumiRuleEngine`、`WatchPartyClient` 与 `DanmakuSocketClient` | 400/404/5xx/断网准确归一化且协程取消不被吞掉；HTML 与 API 双搜索路径均配置 20s `request+socket` 超时；真实 OkHttp WS 收到 404 握手失败立即停止重连、收到 503 正常重连并在 `disconnectRoom`/`shutdown` 后释放
- 边界 | `iosMain` 仅提供 `HtmlXpathEngine` 编译级占位 | 在 `commonMain` 下编译 `iosArm64` 与 `iosSimulatorArm64` 目标并核查 `iosMain` 源码 | iOS 目标编译通过且不依赖 `org.jsoup.*`；未就绪的 iOS XPath 入口显式抛出 `UnsupportedOperationException` 而非静默返回伪成功

### resolution.platform-adapters
跨模块边界通过显式接口与受控公开 API 解耦：`SniffedMediaStream` 上提至 `:core-anime` `commonMain`；逐跳 Cookie 读写（含 `Set-Cookie` 持久化与防跨域重定向泄漏）及已验证 User-Agent 复用经 `PlatformCookieStore` 由 Android `WebViewCookieJar` 注入；设置、规则快照存储（含失败只读降级）与轻量平台原语经注入边界桥接；`:app` UI 与诊断所需的既有规则、快照与时间线能力通过受控公开 API 暴露且不削弱 `KazumiRuleStore` 原子写保护与 `DiagnosticTimeline` 脱敏/有界不变量；`:app` 显式注入 `BuildConfig.API_BASE_URL`、`KiraStreamApp.reloadContainer()` 释放旧容器资源并保留 `CatalogApi` 目录耗时写入 `LoadTimings`
- 正常 | Android 端站点验证页写入新的 Cookie 与已验证 User-Agent，存在 302 跨域名重定向与 `Set-Cookie` 响应，同时目录请求完成 | 触发 `KazumiRuleEngine` 搜索与设置页读取 `LoadTimings` 并验证 `DiagnosticTimeline` | `KazumiRuleEngine` 经 `HttpSend` 逐跳读写 Cookie（不跨域泄漏）并按优先级复用已验证 UA；`LoadTimings` 记录目录耗时与失败/取消；`DiagnosticTimeline` 仅输出脱敏进程别名与 40 条有界记录
- 失败 | 规则批量更新、手动导入或只读模式遇到版本降级、来源冲突、`addOnly` 冲突、旧快照 `serial` 冲突或损坏正文 | 通过受控公开 API 调用 `KazumiRuleStore` 与 `RuleDirectory` | 既有原子快照写保护与 `readOnly` 禁写全部生效，拒绝冲突或旧版本覆盖，不损坏已安装规则与历史关联

### resolution.android-parity-and-data
将 Android Room `kira_local.db` 由 `v1` 经生产装配的显式非破坏性 `MIGRATION_1_2` 升级至 `v2`（导出 `2.json`，严禁 `fallbackToDestructiveMigration()`，保持 `offline_downloads` 表及既有番剧离线记录 100% 零损，新增 `music_playlists`、`music_playlist_tracks`[含 `FOREIGN KEY(playlistId) ON DELETE CASCADE` 与复合索引 `(playlistId, position)`]、`music_lx_scripts` 并以幂等写入在全新安装与升级双路径均确保 `"system:favorites"` 存在）；音乐偏好仅存 `music_preferred_quality`/`music_play_mode`/`music_active_script_id` 于 `KeyValueStore` 独立前缀键（不做未授权冷启队列恢复）；保持既有持久化数据（`filesDir/kirastream_library_v1.json`、`filesDir/installed-rules.db`、`SharedPreferences` 全部 25 既有键及流缓存配额键）零格式变更兼容、`KiraStreamApp.reloadContainer()` 不重建任何单锁缓存/Room/服务、`:core-common` 全源集零领域污染；保留全部 45 个基线测试文件（>=151 `@Test` 下限，其中 3 处被 `MODIFIED` 处置的 M1 占位断言原地升级为 M2 等价断言，其余 148 个非占位基线用例零退化），以及 `check_kmp_boundaries.sh`、CI 四模块测试与 Release R8/DEX URL + 四 ABI `.so` 门禁不退化
- 保留 | 磁盘按 `1.json` 完整 DDL/索引/`room_master_table` + `user_version=1` 在应用库路径预置 `v1` `kira_local.db`（含番剧离线行），叠加旧 `kirastream_library_v1.json`/`installed-rules.db`/25 设置键；另测全新安装 `v2` 空库 | 经生产构造路径执行 `MIGRATION_1_2` 升级至 `v2`（校验 `2.json` 与 FK 级联删歌单）并测试新装 `v2` 建库，随后运行全量基线与门禁（含带 `-PKIRASTREAM_API_URL=https://...` 的 Release 构建） | 生产 `MIGRATION_1_2` 零损保留既有番剧离线行并建齐 3 张音乐表（含 FK 级联与 `(playlistId, position)` 索引）；升级与新装双路径均幂等具备 `"system:favorites"`；旧 JSON/规则库/25 键兼容零损；全部 45 基线测试文件（>=151 `@Test`，3 处 M1 占位断言原地升级、148 非占位用例零退化）、`check_kmp_boundaries.sh`、`make pre-merge` 与 Release R8/DEX API URL + 四 ABI `.so` 门禁全绿

### resolution.core-common-microkernel
新增四端 KMP 业务无关微内核模块 `:core-common`（Android/Desktop/iOS Arm64/iOS Sim），承接共享网络、存储、原语与 Ktor 支撑，并提供开放式域标识 `DomainId`、存储分层与域注册契约、离线下载状态机与存储/引擎窄接口、极简纯状态 `MediaFocusCoordinator` 与全局偏好接口 `AppPreferences`；模块内所有源集不含任何单业务域概念、封闭业务枚举或平台布尔清单，自配 `consumer-rules.pro` 显式保护 `core.**` 序列化器与枚举；`:core-anime` 单向依赖 `:core-common`（保留 `PlatformHtml`/`RuleStorageException`）并扩展 `AnimeSummary.rank`、`RelatedSubject`、`AnimeCharacter` 与 `AnimeSearchQuery`
- 正常 | `:core-common` 与 `:core-anime` 已按微内核拆分，含 `DomainId`、`StorageTier`、`OfflineDownloadItem`、`DownloadState`、`MediaFocusCoordinator`、`AppPreferences` 与 `consumer-rules.pro` | 执行扩展后的模块边界脚本、4 目标 KMP 编译（Android/Desktop/iOS Arm64/iOS Sim）与 Release R8 打包 | `:core-common` 全源集零平台与单域污染、零封闭域枚举与布尔能力清单；四端编译与单测通过；`consumer-rules.pro` 与 R8 产物明确保留 `core.**` 序列化器、枚举及 Room 生成类
- 边界 | 输入非法 `DomainId`（路径穿越/大写/空格）、非法 `DownloadState` 跃迁（含 `RESOLVING->QUEUED` 等合法边对照），或 `AnimeSearchQuery` 解析 `tag:科幻` / `tag：科幻` / `TAG:科幻` / `tag:校园 青春` / `tag:` / 纯关键词 | 调用纯函数校验器与状态机策略 | 非法 `DomainId` 与非法状态跃迁被确定性拒绝，合法边全部放行；`tag:` 语法兼容大小写与全半角冒号准确拆分 `tag` 与 `keyword` 且空标签降级为普通搜索
- 失败 | `:core-common` 的 `DomainStoragePort` 收到针对 `USER_LIBRARY` 或 `OFFLINE_MEDIA` 的临时缓存清理调用，或 `MediaFocusCoordinator` 收到非持有者释放请求 | 调用对应微内核契约方法 | 清理临时缓存显式拒绝受保护层级不发生任何删文件动作；非持有者释放不破坏当前焦点状态

### resolution.catalog-metadata-api
在 `services/api` 补齐只读 Bangumi 公开元数据能力：解码并透传番剧 `rank`（兼容顶层 `rank` 与 `rating.rank` 及日历条目；详情优先 `BangumiClient` 且仅在非 `ErrNotFound` 上游故障时回退 `BangumiDatasetProvider`，热门/`tag` 搜索/详情及回退至 `BangumiClient` 时均透传真实 `rank`）、新增 `GET /api/v1/catalog/animes/{bgmId}/relations`（仅返回 `anime`/`music` 关联对象封套）与 `GET /api/v1/catalog/animes/{bgmId}/characters`（按主要角色优先排序并截断上限）、放宽 `GET /api/v1/catalog/search` 允许 `q` 或 `tag` 至少其一非空且将 `tag` 纳入无双前缀缓存键并经独立 `POST /v0/search/subjects` 通道检索（不注入默认地区或排名过滤）；所有新增 Redis 缓存均声明显式 TTL（relations/characters 为 24h）并受单飞保护与脱敏访问日志覆盖；同步更新 `docs/api/openapi.yaml`、`packages/shared-types` 与 `:core-anime` API/Repository/本地 `CatalogTtlCache`（含 `CachedAnime.rank` 向后兼容与 7 天关联/角色盘缓存）
- 正常 | 服务端采用默认上游顺序 `bangumi_dataset,bangumi,anilist`，Bangumi 返回详情 `rating.rank`、冷门番 `rank==0`、搜索顶层 `rank`、日历 `rank`、含多类型关联及超 30 条角色 | 依次请求详情（有排名与无排名冷门番）、热门、纯 `tag=科幻` 与 `q+tag` 搜索、`/relations` 与 `/characters` | 有排名番透传真实 `rank`、冷门番直接返回真实中文详情不误降级数据集；纯 `tag` 搜索不注入默认地区或排名过滤；`/relations` 仅返 `anime`/`music` 对象封套；`/characters` 主角在前截断上限；新增 Redis Key 精确无双前缀且带显式 TTL（relations/characters 为 24h）；访问日志输出脱敏模板
- 边界 | 本地盘缓存已存有旧版不含 `rank` 的 `CachedAnime` JSON，且新增 7 天关联/角色缓存；服务端收到 `q=""&tag="   "`、非法 `bgmId` 及同 `q` 异 `tag` 并发请求 | 客户端读写新旧盘缓存，服务端校验参数并查询缓存 | 旧版 `CachedAnime` 无损反序列化且 `rank == 0`，7 天关联/角色盘缓存命中过期与清理正常；空参及非法 `bgmId` 返回 `400`；不同 `tag` 命中不同无双前缀缓存键零串台
- 失败 | Bangumi 上游超时/返回 `503` 不可用，或返回 `404` 不存在 | 请求番剧详情、`/relations` 或 `/characters` | 详情仅在非 `404` 上游故障时自动回退 `BangumiDatasetProvider` 返回基础信息（`404` 透传不存在）；`/relations` 与 `/characters` 归一化返回受控上游错误并记录脱敏访问日志

### resolution.core-music-kernel
新增四端 KMP 垂直业务插件 `:core-music`（Android/Desktop/iOS Arm64/iOS Sim），仅单向 `api(project(":core-common"))`、与 `:core-anime` 零依赖并自配 `consumer-rules.pro` 保护 `io.github.red060324.kirastream.music.**` 序列化器与枚举；注册 `MusicDomainId = DomainId("music")` 与开放 `AudioSourceProvider` SPI（Phase 1 仅注册 `LxScriptProvider`，Phase 2 `PipePipeExtractor` 留待 M3）；`LxScriptProvider` 经 `JsSandboxPort`（`quickjs-kt:1.0.0-alpha13`）兼容洛雪 v2 `.js` 协议（闭包化 `globalThis.lx`、按 `reqKey` 隔离取消的 JS 回调映射、仅放行 HTTP(S) 含重定向校验的独立无 Cookie 客户端、流式 `2MB` 截断上限与错误脱敏、校验/活动沙盒隔离、单线程执行器成对释放且禁止对失联同步死循环实例调用自旋 `close()` 并触发脚本熔断、校验返回直链 `^https?://` 与长度 `<=2048`），支持网易/QQ/酷我/酷狗/咪咕五平台直链解析且严禁暗箱跨源替换；内置五平台公开元数据目录适配器（透传各平台 `songmid`/`hash`/`copyrightId` 等必填字段并单源失败隔离）、`MusicCryptoPort` 隔离加密原语（iOS 显式 `UnsupportedOperationException`）与纯 Kotlin 双语 LRC + LRCLIB（合规 `User-Agent` + `ignoreUnknownKeys` + `/api/get -> /api/search` 回退）解析器；`:app` 严格懒加载 `JsSandboxPort` 保护 Robolectric 单测，边界脚本与 CI 覆盖 `:core-music`
- 正常 | `:core-music` 已接入四端 KMP 配置并携带 `consumer-rules.pro`、闭包化 `globalThis.lx` 与按 `reqKey` 隔离取消的 `LxScriptProvider`、五平台元数据适配及双语 LRC/LRCLIB 解析器 | 执行边界脚本、四目标 KMP 编译、`:core-music:desktopTest`（真实 `QuickJs` 跑五平台解构样本 `.js` 含并发乱序 `lx.request` 回调与 `cancelFn`）、`:core-music:testDebugUnitTest` 与 `:app:assembleRelease` | `:core-common` 零领域污染、`:core-music` 与 `:core-anime` 零依赖；四端编译与双测试全绿；真实 `QuickJs` 准确完成 `inited`、并发异步 `lx.request` 映射与取消，返回准确 URL 且成对释放沙盒与单线程执行器；Release APK DEX 保留 `music.**` 序列化器、`com.dokar.quickjs.QuickJs`、Room v2 生成类与四 ABI `libquickjs.so`
- 边界 | 输入单行多时间戳双语 LRC、`[mm:ss.SSS]`、无时间轴纯文本、纯音乐（`instrumental=true`）、LRCLIB `/api/get` 404 回退 `/api/search` 时长容差与未知扩展字段；另测五平台搜索/榜单/歌单解析中 1 平台返 500 故障 | 运行双语 LRC/LRCLIB 解析器与五平台目录适配器 | 双语同时间戳准确合并原文+译文、纯音乐/纯文本准确降级、LRCLIB 携带合规 `User-Agent` 并顺利回退 `/api/search`；五平台 `songmid`/`hash`/`copyrightId` 无损写入 `AudioTrack.extra`，单平台 500 隔离不影响其余 4 平台
- 失败 | 社区 `.js` 脚本抛出异常、直接返回 `file://` 或 >2048 字符直链、`lx.request` 访问 `file://`/`content://` 或经 `302` 跨协议跳转、收到 `Set-Cookie` 后再发请求、返回无 `Content-Length` 超 `2MB` chunked 流、含敏感 token/Cookie 的请求失败、或评估超时陷入失联死循环；另测 `:app` 启动 `KiraStreamApp.onCreate()` | 在真实 `QuickJs`/受控阻塞评估测试与 `:app` Robolectric 启动测试中触发上述故障 | 所有违规直链/协议/跨协议重定向/超 `2MB` 流均即时拒绝不 OOM、零 `Cookie` 回传、错误脱敏不含敏感 token 且**绝不静默跨源替换**；失联评估超时跳过自旋 `close()` 并触发脚本熔断限流；正常/异常退出必调成对 `close()`；`KiraStreamApp.onCreate()` 严格懒加载不触发原生 `QuickJs` 初始化
