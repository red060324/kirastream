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
保持 Room `kira_local.db` 处于 `v2` 零 schema 迁移，保持 `:core-common` 全源集零业务污染、`:core-music` 与 `:core-anime` 零依赖、`:core-music` `commonMain` 零平台 import、主仓零内嵌第三方 `.js` 与 Phase 2 `PipePipeExtractor` 留待 M3；`MusicPreferences` 独立 `music_*` 键集合从 6 键平滑扩展为 9 键（新增 `music_script_order_json`、`music_auto_fallback_enabled`、`music_track_source_overrides_json`，全部结构化读写受 `PlatformLock` 并发保护、损坏 JSON 安全降级为空集合、单曲覆盖 LRU 200 条裁剪且与既有 25 番剧/应用设置键零交集）；`consumer-rules.pro` 显式保护 `TrackSourceBinding` 及其 `$$serializer`，确保离线优先、缓存隔离、快照脱敏与四端 KMP 编译、边界脚本、Release R8 DEX 门禁零退化
- 保留 | 运行模块边界检查、四端 KMP 编译、`MusicPreferences` 9 键零交集/并发写/201 条 LRU 淘汰/损坏 JSON 降级测试、Room `v2` 测试、离线优先起播、合规扫描与 Release R8 `dexdump` 校验 | 执行全量单测、边界、合规与 Release 门禁 | `:core-common` 零业务污染、`:core-music` 与 `:core-anime` 零依赖、`commonMain` 零平台 import、Room `v2` 零改动、`MusicPreferences` 9 键与 25 旧键零交集、并发写零丢失、LRU 淘汰与坏 JSON 降级正确、离线直读绕过在线解析、Release DEX 含 `TrackSourceBinding$$serializer`/`MusicQueueSnapshot$$serializer` 及既有全部音乐序列化器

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
保持四端 KMP 垂直业务插件 `:core-music` 微内核边界（仅单向 `api(project(":core-common"))`、与 `:core-anime` 零依赖、`commonMain` 零平台 import、`consumer-rules.pro` 显式保护 `music.**` 序列化器与全部 `@Serializable` 枚举含 `LxScriptImportKind`、`:app` 严格懒加载 `JsSandboxPort`、禁止暗箱跨源替换与保持单激活/`overrideScriptId` 契约）；补齐 `QuickJsSandboxAdapter` 社区洛雪 v2 `.js` 运行时兼容（`console.*`、宿主 `setTimeout`/`clearTimeout`/`setInterval`/`clearInterval` 含最小周期与并发上限、严格 Latin-1 `atob`/`btoa`、`URL`/`URLSearchParams`、`Buffer.isBuffer` 及基础 Buffer、`global`/`self` 兜底、`lx.on` 返回 Promise、`lx.send(updateAlert)` 安全无异常返回 Promise、经宿主函数注入 `currentScriptInfo.rawScript`、`actions` 存在时过滤 `musicUrl`、`musicInfo` 透传 `title`/`artist`/`album`/`_types` 及多音质 hash、承载大体积聚合社区脚本初始化与解析），并落实排队超时与执行超时解耦（排队超时不触发 wedge）、初始化与回调共用的无 `java.*` `isEvalRunning` 标记接入 `markSlotWedged`、创建期捕获 `ownerReqKey` 并在请求 `finally` 统一清理残留 HTTP/定时器、以及经 `withContext(NonCancellable)` 保护的 `ScriptSlot.closeNormally()` 串行化释放（卡死退化同时跳过 `runtime.close()` 与 `dispatcher.close()` 并计入孤立配额）；修复 `MusicHttpGuard.execute` 仅对 `HttpMethod.Head` 豁免 `declaredLen > 2MB` 预检以放行音频体积验真，补齐全重定向链总超时 `timeoutMs`（不依赖客户端必装 `HttpTimeout`）、`statusMessage`、HTTP 方法白名单校验与安全 `TextContent` `Content-Type` 处理，同时守住实际读取字节 `2MB` 硬上限、HTTP(S) 协议与重定向校验、零 `Set-Cookie` 回传及敏感凭据脱敏；修复五平台公开目录全部实测故障与源码缺陷：`CatalogJsonSupport` 在 `getText`/`postJsonObject` 均仅当调用方未提供非空 `User-Agent` 时补默认 UA、`MgCatalogPlatform` 迁移发现歌单至 `playlist-square-recommend`（深度上限 + 数量截断）与歌单详情至 `MIGUM3.0/resource/playlist/song/v2.0` + `resource/playlist/v2.0`（兼容 `singerList`/`img1..3`/`lrcUrl`、100 首分页上限与局部降级）及歌词回退至 `resourceinfo.do` -> `normalizeHttpsUrl(lrcUrl)`、`KgCatalogPlatform` 修复歌单详情尾斜杠+Mobile UA、`trans_param.union_cover` 封面与搜索保留有效 `HQFileHash`/`SQFileHash`/`ResFileHash`、`KwCatalogPlatform` 优先 `kuwo.cn/openapi/v1/www/lyric/getlyric` 并在空结果或非取消异常时回退旧接口
- 正常 | 真实原生 `QuickJs` 沙盒挂载合成社区模式脚本（使用 `console.*`、`setTimeout`/`clearTimeout` 竞速、严格 Latin-1 `atob`/`btoa`、`new URL(...)`/`URLSearchParams`、`Buffer.isBuffer`、`lx.on` Promise 链式调用、`lx.send(updateAlert)`、脚本内断言 `currentScriptInfo.rawScript` 与 `musicInfo.{title,artist,album,_types}`，并经 `HEAD` 校验 35MB FLAC 音频头）；另含仅声明 `actions:["lyric"]` 与省略 `actions` 的平台及真实可执行代码构成的 ~850KB 大体积合成脚本 | 执行 `validateScript` 与五平台 `resolveMusicUrl` | 省略 `actions` 平台保留、仅声明 `lyric` 平台被过滤；`HEAD` 35MB 放行；Latin-1 `0x80..0xFF` 往返无损、无 `=` Base64 可解码且 `btoa("中")` 抛异常；脚本内 `rawScript` 与 `musicInfo` 字段校验通过；~850KB 实代码脚本正常初始化解析；正常退出成对串行释放沙盒与执行器
- 边界 | 脚本并发注册超 128 上限定时器；同一槽位并发发起两笔 `resolveMusicUrl`（A `await` 后发慢 `lx.request` 并中途取消，B 正常 `await` 后发 `lx.request`）；竞速脚本快请求完成后仍有慢请求/慢定时；`lx.request` 传单请求 `timeout` 对照值、对象 `body`、对象/字符串 `form` 与前后空白 `method = " post "` | 执行取消、并发解析、竞速完成与对照超时请求 | 超限定时器被安全拒绝；取消 A 不误取消 B 且 B 正常返回直链；竞速成功返回后 `finally` 立即清理落败 HTTP/定时零残留；`form` 与对象 `body` 自动补无重复 `Content-Type`，单请求 `timeout` 在快慢对照下精确生效，前导空白 JSON 与 `resp.statusMessage` 正常返回
- 正常 | `MockEngine` 提供实网采样 fixture 覆盖 `CatalogJsonSupport`（GET 与 POST）、`MgCatalogPlatform`（发现含非 `2021` 与重复 `resId`、歌单详情两页 64 首含 `singerList`/`img1..3`/`lrcUrl` + `resource/playlist/v2.0` 元数据、歌词回退 `resourceinfo.do` -> `lrcUrl`）、`KgCatalogPlatform`（歌单详情尾斜杠+Mobile UA、`trans_param.union_cover`、搜索 `HQFileHash`/`SQFileHash`/`ResFileHash`）、`KwCatalogPlatform`（主接口命中及主接口空/HTTP 500 回退旧接口） | 分别调用 `CatalogJsonSupport` 及三平台目录方法 | `CatalogJsonSupport` 的 GET 与 POST 在自定义非空 UA 时 `headers.getAll(UserAgent)` 长度均严格等于 `1`；咪咕发现准确去重过滤且不超 `limit`、两页合并 64 首含完整元信息与 `img1/img2/img3` 回退、歌词回退成功；酷狗封面非空且 `extra` 多音质 hash 映射至 `musicInfo._types`；酷我主接口命中及空/500 平滑回退
- 边界 | 咪咕超大歌单声明 `totalCount = 500` 及元数据/第 2 页接口失败；五平台并发搜索中 1 平台返 HTTP 500；既有双语 LRC/LRCLIB 解析输入 | 执行咪咕歌单详情、五平台搜索与歌词解析 | 咪咕分页最多 2 页 / 100 首且元数据或第 2 页失败局部降级保留第 1 页曲目（不吞取消）；单平台 500 隔离不影响其余 4 平台；双语 LRC/LRCLIB 零退化
- 失败 | 恶意或异常脚本执行：`GET` 超 2MB（含 `Range` 返 `200` 35MB）、`HEAD` 302 至 `file://`、本地协议、`Set-Cookie`、违规直链、敏感报错；受控阻塞测试分别阻塞 `lx_http_cb_` 与 `lx_timer_cb_`、模拟等待 `resolveQueueMutex` 排队超时、以及 `evalMutex` 被占时调用 `closeNormally()`/`close()` | 执行安全拦截与受控阻塞超时测试 | 非 `HEAD` 超 2MB、`HEAD` 跨协议 302 等均拒绝且零 `Cookie`/错误脱敏/零跨源替换；`lx_http_cb_` 与 `lx_timer_cb_` 阻塞均触发 `markSlotWedged`（跳过 `runtime.close()` 与 `dispatcher.close()`）并开熔断；排队超时仅抛 `ScriptTimeout` **绝不**误杀健康活跃槽；`closeNormally()` 遇阻塞短超时返回且同时跳过 `runtime.close()` 与 `dispatcher.close()`
- 保留 | 应用进程冷启动（`KiraStreamApp.onCreate()` 并推进后台队列）及四端 KMP 编译、边界脚本与 Release R8 构建 | 运行 `:app:testDebugUnitTest` 懒加载断言、四目标编译、`check_kmp_boundaries.sh` 与 `:app:assembleRelease` 产物检查 | `KiraStreamApp` 中 `jsSandboxPort$delegate` 的 `Lazy.isInitialized() == false` 且未触发原生 `QuickJs`；四端编译与边界脚本通过；Release APK 含四 ABI `libquickjs.so` 且 DEX 保留 `LxScriptOriginMeta$$serializer`、`LxScriptImportKind`（未混淆枚举常量）、`MusicSourceCatalogItem$$serializer`、`LxPlatformProbeResult$$serializer` 与 `com.dokar.quickjs.QuickJs`

### resolution.music-source-lifecycle
在主仓零内嵌第三方 `.js`、零硬编码第三方源站且保持 Room `v2` 无 schema 迁移的前提下，补齐洛雪音源本地生命周期管理：`MusicPreferences` 在 `PlatformLock` 保护下以独立 `music_script_meta_json` 键持久化各脚本的导入方式（`LxScriptImportKind`：`HTTPS_URL`/`TEXT_PASTE`/`LOCAL_FILE`，显式受 R8 `-keep` 保护）与规范化 HTTPS 来源 URL（异常脏数据安全降级为空映射不影响脚本本体）；导入 HTTPS 链接经 `LxUrlNormalizer` 严格执行 HTTPS-only 校验（拒收 `http://` 含 `http://github.com/.../blob/...` 与非 HTTP(S) 协议），自动小写 host、剥离 `#fragment` 并将 `github.com/<owner>/<repo>/blob/<ref>/<path>` 规范化为 `raw.githubusercontent.com` 地址；`LxScriptProvider` 写盘时先写元数据再写脚本（失败回滚元数据），按规范化来源 URL 去重覆盖（保留原 `scriptId`、驱逐旧槽并清熔断；HTTPS 导入框重导按 `existing.isActive` 或 `activate` 决定激活态并在切活时驱逐原活跃槽），对不同来源 URL、粘贴/文件导入或默认名 `"未命名音源"` 始终新建独立记录绝不静默跨源覆写；`updateScriptInPlace(scriptId)` 严格保留最新 `isActive`（写盘前复核记录仍存在防并发删后复活、拉取或校验失败完整保留旧版不断播），`importFromText(activate=true)` 与 `deleteScript` 均同步驱逐对应沙盒槽位、清熔断并清理元数据；`MusicSourceConfigScreen` 卡片采用分层排版简洁展示作者/描述、平台与聚合音质摘要及去 query/fragment/userinfo 的干净来源标签（历史 `meta == null` 脚本隐藏来源标签与更新按钮），文件选择器传 `LOCAL_FILE`，HTTPS 卡片提供更新中互斥禁用的手动「更新」按钮（更新成功后清除旧测活结果），导入失败保留用户输入文本，操作反馈经 `SnackbarHost` 视口可达，删除提供二次确认对话框（活跃脚本提示暂停解析影响）
- 正常 | 空库起通过 `MusicSourceConfigScreen`（注入假沙盒与 `MockEngine`）输入 `https://github.com/u/r/blob/main/s.js?token=SECRET#L10` 导入脚本 A，另导入非活跃 HTTPS 脚本 B；模拟触发熔断后分别测试：等价 `raw.githubusercontent.com` 链接重导、对非活跃脚本 B 点击卡片手动「更新」 | 依次触发首次导入、等价 `raw` 重导、手动点「更新」并检查 Store/Prefs/UI | 下载 URL 规范化为 `https://raw.githubusercontent.com/u/r/main/s.js?token=SECRET`；卡片来源仅展示干净 `host/path`（无 `SECRET`、无 `#L10`）与作者/描述/平台音质摘要；等价 `raw` 重导命中同 `scriptId` 去重、驱逐旧槽清熔断并按激活态展示精准提示；对非活跃脚本 B 点「更新」严格保持 `isActive == false` 且不切换当前活跃脚本 A，原活跃槽不被误驱逐，提示通过 `SnackbarHost` 可见
- 边界 | 本地已有 HTTPS 源 A（`@name 同名源` 与无 `@name` `"未命名音源"`）及 M2 历史无元数据脚本 C（`meta == null`）；分别测试：输入 `http://github.com/u/r/blob/main/s.js` 与 `file://`、不同 HTTPS 源 B / 粘贴 / 本地文件导入同名与无名脚本、手动「更新」失败（HTTP 500/非法 JS）与更新进行中并发删除、以及损坏 `music_script_meta_json` | 依次触发上述边界操作并检查 Store/Prefs/UI | 非 HTTPS 链接被拒并保留弹窗输入文本；不同来源/粘贴/文件导入均新建独立记录不覆写源 A，且卡片分别展示「粘贴导入」「文件导入」（无「更新」按钮）；历史 `meta == null` 脚本隐藏来源标签与「更新」按钮；更新失败保留旧版源 A 并在 `SnackbarHost` 展示脱敏错误；更新期间禁用该卡测活/更新/删除按钮且若已删除写盘前中止不复活；损坏 JSON 安全降级为空映射
- 正常 | 已安装活跃脚本 A 与非活跃脚本 B（含元数据），在 `MusicSourceConfigScreen` 点击删除图标先点「取消」再点「确认」 | 对活跃脚本 A 与非活跃脚本 B 分别测试删除弹窗取消与确认 | 弹窗对活跃脚本提示暂停直链解析影响；点「取消」无任何删除；点「确认」后删除 Store 记录、清理对应 `MusicPreferences` 元数据，并对活跃与非活跃脚本均调用 `evictScript(id)` 与 `clearCircuit(id)`

### resolution.music-source-repository
对称番剧「规则管理」自托管仓库范式，在 `:core-music` 新增中立标准 JSON 音源仓库推荐与订阅能力（主仓零第三方 `.js` 与零第三方侵权源站硬编码，与 `:core-anime` 零依赖）：默认仓库指向用户自托管 `https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json`（支持一键恢复默认与自定义 HTTPS 标准 JSON 清单地址，复用 `LxUrlNormalizer` 转换 GitHub `blob -> raw` 并严拒非 HTTPS、空白/控制字符、`userinfo` 与非 `blob` 网页链接；合法地址持久化至 `MusicPreferences`，非法地址不覆写旧值）；纯 Kotlin `MusicSourceCatalogParser` 解析标准 JSON 数组（校验非空唯一 `id`/非空 `name`/版本/HTTPS URL 或防路径穿越相对路径——拒收 `//`/`/`/`\`/`..`/`://` 且须落在 `repoBaseDir/` 内、大小写不敏感归一的 64 位 hex `sha256`、剥离镜像代理前缀防绕过、数值分段版本比较）；仓库状态（「添加」/「更新」/「已安装」）严格按规范化 `sourceUrl` 与本地已安装脚本匹配（绝不按 `name` 匹配）；当启用镜像加速（默认关）、清单条目带 `sha256`、归属默认仓库（按 `repoUrl` 或 `item.url` 判定）或实际经镜像域名下载可执行 `.js` 时，强制按原始响应字节 `Sha256.hex(resp.bodyBytes)` 校验，缺失或不匹配一律抛 `SecurityViolation` 立即终止（绝不经镜像回退静默吞错）；首次「添加」默认启用，已有同来源「更新」严格保最新 `isActive` 并落盘原始规范化 URL；`MusicSourceConfigScreen` 「推荐音源仓库」区默认不自动联网、手动点「检查仓库」触发，改地址/还原默认/切镜像开关立即清空列表并递增 `generation` 丢弃迟到响应，404 与网络错误展示清晰温和引导不阻断手动导入
- 正常 | 配置默认自托管仓库与自定义 HTTPS 标准 JSON 清单（含 1 条相对路径与 1 条完整 HTTPS URL、均带原始字节 64 位 `sha256`；本地预置 1 条非活跃旧版 `v1.2.0` 同来源源与 1 条粘贴导入同名脚本，清单版本为 `v1.10.0`）；另测开启镜像时 `gh-proxy.org` 502 回退 `ghfast.top` 200 | 手动点击「检查仓库」，对未安装项点「添加」、对同来源旧版点「更新」、并测试「使用默认仓库」一键还原 | 进入页面不自动联网；按规范化 `sourceUrl` 匹配（粘贴同名脚本对应的清单项仍显示「添加」不跨源误盖）；数值比较 `1.10.0 > 1.2.0` 正确显示「更新」；点「更新」严格保非活跃态、清除旧测活结果并保留原 `scriptId`；镜像回退经原始字节 `Sha256.hex(bodyBytes)` 校验通过并落盘原始规范化 URL（无代理前缀）；「使用默认仓库」准确还原地址
- 失败 | 测试五类异常与安全红线：1) 开镜像下载无 `sha256` 或 `sha256` 不匹配脚本（含主镜像篡改不得静默回退备用镜像）；2) 默认仓库在 `useMirror = false` 下缺 `sha256` 或清单携带镜像代理前缀 URL；3) 清单相对路径 `"../escape.js"`、`"//evil.com/x.js"`、非法 hex `sha256`、`http://` 或重复/空 `id`；4) 仓库返回 HTTP 404 与输入含 `userinfo`/`http://` 的非法自定义仓库地址；5) 检查中改地址/切镜像触发迟到响应 | 执行检查仓库与下载安装 | 所有缺失/非法/不匹配 `sha256` 与路径穿越/协议逃逸均抛 `SecurityViolation` 或被拦截拒绝写盘（篡改不回退吞错）；仓库 404 展示温和引导且不阻断手动导入；非法自定义仓库地址报错不覆写已保存地址；改地址/切镜像立即清空旧列表且 `generation` 丢弃迟到响应

### resolution.music-source-probe
在 `:core-music` 与 `MusicSourceConfigScreen` 实现音源手动一键「测活」（平台连通性检测）：`JsSandboxPort.probeScript` 为每次测活创建独立一次性隔离沙盒槽位，其初始化（`createAndBootSlot`）与逐平台解析两阶段卡死均严格路由至独立的 `markProbeSlotWedged`（仅递增独立 `probeOrphanedThreadCount` 上限，**绝不触碰 `activeSlot`、全局 `orphanedThreadCount` 或 `circuitOpenUntil`**），且在 `finally` 经 `withContext(NonCancellable)` 串行关闭释放隔离槽；`LxScriptProvider.probeScript` 仅对该脚本宣称的支持平台逐一从公开目录短超时取样曲目（显式重抛 `CancellationException`，非取消失败标记「目录取样失败」不阻塞其余平台）并在单平台短超时内调用隔离槽解析（优先 `128k` 或首个支持音质），返回每平台 `LxPlatformProbeResult(sourceCode, reachable, latencyMs, errorSummary)`（错误脱敏）；`MusicSourceConfigScreen` 卡片提供手动「测活」按钮（空平台经 `SnackbarHost` 提示），测活中显示 `测活中…` 并互斥禁用该卡「测活」「更新」「删除」，完成后在卡片底部 `FlowRow` 就地展示各平台结果与耗时；页面销毁自动取消协程并经 `NonCancellable` 释放隔离槽（切换活跃脚本不误中断测活），脚本更新成功后自动清除旧测活结果
- 正常 | 后台已有活跃脚本 A（植入闭包计数器返回 `.../a/1`）正在使用 `activeSlot`；用户对另一非活跃脚本 B（声明 `wy` 成功、`tx` 失败）点击卡片「测活」，并测更新脚本后旧测活结果清理与空平台脚本点击「测活」 | 执行 `probeScript(B.id)` 前后各调用一次 A，并在 UI 验证测活状态、更新清结果与空平台提示 | 测活在独立隔离一次性槽位完成并经 `NonCancellable` 串行关闭（活跃槽关闭计数为 `0`）；A 测活前返回 `.../a/1`、测活后返回 `.../a/2`（实证未曾被驱逐重建）；B 卡片就地展示 `wy` 可达耗时与 `tx` 脱敏失败；测活中该卡互斥禁用「测活」「更新」「删除」；更新后旧测活结果清空；空平台弹出清晰 `SnackbarHost` 提示
- 失败 | 分别构造**初始化阶段同步死循环**与**回调阶段死循环**两类劣质非活跃脚本 C 反复测活至耗尽 `MAX_PROBE_ORPHANED_THREADS` 独立上限；另测进行中取消 `probeScript` 与单平台公开目录 500/超时 | 对 C 连续测活后立即调用活跃脚本 A 解析直链；测活中途取消协程；单平台目录 500/超时后测活 | 初始化与回调两类死循环均仅递增独立 `probeOrphanedThreadCount` 限流后续测活，**绝不触发活跃脚本 A 的 `ScriptCircuitOpen` 或驱逐其 `activeSlot`**（A 立即解析成功）；中途取消透传 `CancellationException` 且经 `NonCancellable` 关闭隔离槽零泄漏；单平台目录失败仅标记「目录取样失败」，其余平台照常完成测活

### resolution.music-resolution-pipeline
保持 `:core-music` `commonMain` 纯函数内核（`Base64(SHA-256)` 脚本版本一致、5 分钟失败短缓存、单曲绑定 LRU 200、后台 `preResolveForNext` 严格只读不级联、`QuickJs` 单槽位 32 MB 边界与离线下载严禁跨源替换）；在开启自动顺延且非手动锁源/非离线时，将在线播放期白名单上游源错误（含非过期或单次刷新后仍失败的 HTTP 4xx/5xx、假 200 非音频、网络 IO/超时、容器解析/解码错、`versionChanged` 刷新失败、同源刷新解析失败与快照恢复失败；其中快照旧版脚本已更新不误排斥新版健康脚本）统一清理流缓存与直链缓存、上报失败短缓存并按 `(trackKey, scriptId)` 维度顺延同平台候选，同时通过白名单严格隔离本地服务绑定失败、本地音频输出/offload、解码器资源回收、DRM 与运行时错误（不删健康缓存、不写失败缓存、不换源）并避免底层对上游源错误多轮长退避阻塞；当同平台全部脚本失败或无脚本支持原平台时，经 `:core-music` `commonMain` 纯函数差分匹配器（ASCII 词边界 + CJK 变体词过滤、全平台多歌手分词与时长护栏）在单轮至多一次有界检索与超时保护下执行透明跨平台自动换源并限制候选尝试上限；跨平台切源时保护中途越界进度、向用户发出过渡与命中来源提示，并在播放期保留队列原曲目身份与系统通知元数据（不改写歌单与红心、不写原曲单曲绑定或错配快照脚本），以实际在播音轨隔离流缓存键、处理缺段回填、在播切音质、服务分离恢复与双时序无竞态歌词回落；所有候选耗尽或超时按真实原因精准报错并支持手动重试复位，`REPEAT_ONE` 不重复弹切换提示；关闭自动顺延、手动锁源、在线手动切音质失败或切歌/暂停/进看番/清空会话取消时均严格不自动换源且迟到回调不抢播
- 正常 | 已装同平台主源 A、备源 B、备源 C 且开启自动顺延，装配真实流缓存；模拟 A 播放期非过期 403、B 播放期 500 及容器解析/解码错、C 正常出声；另测冷启快照恢复首源失败及快照旧版脚本升级 `v1->v2` | 点播原曲并在播放期注入错误，成功后二次点播；另从恢复快照触发播放 | 每次上游源失败均清理 `StreamLinks` 与真实 `MusicStreamCache`、写入失败短缓存并顺延至 C 起播，全局轻提示含 C 名称并写同平台单曲绑定；二次点播直达 C；快照首源失败正常顺延且脚本升级 `v1->v2` 优先命中新版健康主源不被误排斥
- 正常 | 开启自动顺延，装多平台聚合脚本 `S1(wy+tx)`，原曲 `wy:1001`（240s）在同平台失败；`tx` 返回 10 条候选（含精确匹配 228s 候选 1、候选 2、正常英文曲 `"Alive"`/`"Discovery"`、多歌手 `、` 及伴奏/翻唱/超 15s 干扰项）；另测中途 235s 失败切 228s 候选、候选 1 播放期 500 多跳、服务分离后复播、切音质、真实缓存洞回填、双完成时序歌词回落与 `REPEAT_ONE` | 依次执行跨平台起播、多跳、切音质、缺段回填、服务分离复播、歌词回落、快照落盘与单曲循环 | 单轮最多触发 1 次跨平台检索且尝试 `<= 3` 候选，`S1` 在 `tx` 不被自排斥；匹配器准确留真去伪不误杀英文词与多歌手；中途 235s 切 228s 自动归零防瞬跳；候选 1 播放期 500 无循环顺延候选 2；队列与 `mediaId` 保持 `wy:1001`，快照不写错配脚本、不写原曲单曲绑定，缓存/切音质/缺段回填/服务分离恢复均基于实际在播音轨成功，双时序歌词无竞态回落，`REPEAT_ONE` 不重复弹切换提示
- 失败 | 1) 注入真实 `KiraMusicService` 本地服务绑定失败、`AUDIO_TRACK_*`（含 offload `5003`）、`DECODING_RESOURCES_RECLAIMED (4006)`、`DRM_*` 与 `FAILED_RUNTIME_CHECK (1004)`；2) 同平台与前 3 跨平台候选全败、无匹配候选、及跨平台检索超时；3) 跨平台检索挂起中触发切歌/暂停/进看番/清空会话；另测 `loadErrorHandlingPolicy` 5xx 与 IO 重试 | 分别注入上述故障、取消事件与加载重试策略校验 | 全部本地/非源错均判 `sourceError=false`，不删健康缓存、失败缓存与跨平台检索计数严格为 0；全败/无匹配/超时分别精准脱敏报错无循环，5xx 零退避、IO 仅允 1 次重试；外部取消不报错、不污染失败缓存且迟到回调绝不抢播
- 保留 | 1) 关闭自动顺延或手动锁定脚本；2) 在播手动切 FLAC 失败；3) 触发后台 `preResolveForNext`；4) 离线完整音频播放与 `autoFallback=true` 仅装异平台脚本时发起离线下载；5) 检查 KMP 边界、`MusicPreferences` 9 键、容器懒加载与 Release R8 构建 | 执行全部既有保护回归与边界门禁 | 关闭顺延与手动锁源不顺延不跨平台；切 FLAC 失败保原流不降级不跨平台；`preResolveForNext` 严格只读零级联；离线直读绕过在线解析且离线下载在开顺延下仍严格失败零跨平台搜索；9 键隔离、懒加载、KMP 边界与 Release 构建全绿

### resolution.music-source-defaults
严格保持既有进入音乐页/搜索页/OST 面板/音源配置页对音源仓库零自动联网、主仓零内嵌 `.js`、SHA-256 强制校验与规范化 `sourceUrl` 匹配、空态显式「一键启用推荐音源」、自定义主源/排序与「自动顺延」开关（在开关旁补充覆盖同平台与跨平台的简短说明，不增新偏好键）；更新平台放行规则：开启自动顺延且本地存在至少一个支持任一音乐平台的已装脚本（排除零平台空脚本）时，`canPlayTrack` 允许搜索点播进入播放并由控制器执行同平台→跨平台自动换源（OST 仍取已装脚本支持平台并集检索）；关闭自动顺延时严格保持原契约（OST 仅查主源支持平台，搜索点播仅放行主源支持平台及该曲有效单曲绑定源，无支持脚本清晰提示不支持且不做伪播放）
- 正常 | 本地已装 0 音源，默认仓库含 2 个带合法 SHA-256 的推荐脚本 | 打开音乐页、搜索页、OST 面板与音源配置页观察仓库请求，查看「自动顺延」开关说明并点击一键启用及持久化配置 | 四页进入仓库请求为 0；配置页开关旁明确展示覆盖同平台与跨平台说明；一键启用校验 SHA-256 安装并持久化配置
- 边界 | 已装脚本 `A(仅wy 主源)` + `B(仅tx)`，另备仅装空平台脚本 `E(supportedSources=empty)`；曲目 `T(kw)` 与已绑定 B 的 `M(tx)`；另测删主源 A 与篡改 SHA-256 | 在开/关自动顺延下测试 `canPlayTrack`、搜索点播、OST 支持平台集、删主源与篡改拦截 | 开顺延且有有效脚本时 `canPlayTrack(T) == true` 放行入播，仅装空平台脚本 `E` 时 `canPlayTrack(T) == false`；关顺延时 `T` 被拦截提示不支持、`M` 因绑定放行、OST 仅查 `{wy}`；删主源晋升 B、篡改抛安全拦截零写盘
- 保留 | 0 音源空态点击关闭，以及有源状态进入音源配置页静置 | 关闭空态条并检查音源仓库请求 | 空态条本会话隐藏且仓库请求为 0，OST 保留前往配置入口；有源静置仓库请求为 0

### resolution.ios-kmp-xcframework
新增避开 `core-*` 命名且不含 Android 插件或配置期 macOS 依赖的单一静态聚合导出模块 `:shared-ios`，统一导出 `:core-common`、`:core-anime` 与 `:core-music` 产出同时含真机与模拟器双架构的单一 `KiraStreamKit.xcframework`、主队列派发响应式桥接及 Kotlin 侧反向响应式存储适配器（以纯 `String` 路径与协议收口跨语言契约，且重载网络容器不重建本地单实例）；在 `apps/ios` 建立目标 iOS 17.0+ 的三层解耦工程（纯 Swift 本机可测核心包 `KiraIOSCore`[不依赖 `KiraStreamKit`/`UIKit`/`AVAudioSession`] + iOS 跨语言桥接层 `KiraIOSBridge` + SwiftUI 应用壳 `KiraStreamIOS`）；固化无本地 Xcode 时的本机必检边界（KMP 双架构 `ios*` klib 编译、`KiraIOSCore` `swift test`、模块边界脚本与 `make pre-merge`）并在 CI 新增与既有 Android 发版解耦的独立 `macos-15` `ios-gate` 作业，实测 XCFramework 链接、三模块 iOS 模拟器原生单测、`KiraIOSCore` 单测及 iOS 17+ 模拟器应用编译与单元测试
- 正常 | 已新增 `:shared-ios` 静态导出模块（含反向响应式存储适配器）、三层 iOS 17.0+ `apps/ios` 工程与 `ios-gate` 工作流 | 无 Xcode 本机执行 6 项 KMP `compileKotlinIos*`、`KiraIOSCore` `swift test` 与边界脚本；macOS CI 执行 `ios-gate` | 本机无 Xcode 6 项 klib 编译、`KiraIOSCore` 单测与边界脚本全绿；macOS CI 成功产出双架构 `KiraStreamKit.xcframework`、跑通三模块 `iosSimulatorArm64Test` 与 iOS 17+ Simulator 编译及 XCTest
- 边界 | `KiraIOSCore` 严格隔离于 `KiraStreamKit`/`UIKit`/`AVAudioSession`，且 `:shared-ios` 配置主队列 `FlowWatcher` 与 Kotlin 侧反向存储适配器 | 静态检查 `KiraIOSCore` 导入清单；模拟从 `Dispatchers.IO` 发射 `StateFlow` 更新并取消 `CancellableHandle`；验证反向存储适配器 `.first()` 与状态刷新 | 零非法框架导入；`FlowWatcher` 回调在主线程送达，取消句柄后不再收到后续事件且释放协程；反向存储适配器原生支持 `.first()` 无挂起或取消泄漏
- 保留 | GitHub Actions 执行既有 `release-plan`、`pre-merge-gate`、`android-gate`（Ubuntu）与 `publish` | 核查 `.github/workflows/ci.yml` 作业依赖图并在 Ubuntu 环境加载含 `:shared-ios` 的 Gradle 工程 | 既有 Android 发版 `publish` 不被新 `ios-gate` 阻断；`:shared-ios` 在 Ubuntu 配置期零报错；既有 Ubuntu 门禁全绿无退化

### resolution.ios-native-primitives
以 Apple 原生能力补齐 `MusicCryptoPort.ios.kt`（MD5 小写 32 位 hex、AES-ECB/CBC PKCS#7 及 16/24/32 字节密钥校验与 16 字节 IV 补齐/截断、兼容 X.509 SPKI 多字节 DER 与 PKCS#1 公钥且全路径显式释放 CoreFoundation 对象的 RSA PKCS#1、调用实际导出符号且与 JVM 空输入等价的 RFC 1950 zlib 编解码与 16 MB 解压膨胀硬上限，全部 5 方法具空输入防卫），按平台隔离 `QuickJsRuntimeFactory` 的 JVM JNI 重锚点兜底以复用 `quickjs-kt` iOS 静态 CInterop 沙盒承载洛雪社区源校验/解析/推荐仓库/一键测活（其模拟器真实运行期强绑定 `ios-gate` 实测，暴露不可解缺陷即停下回报决策）；修复 `PlatformHttp.ios.kt` 在 Darwin 会话显式禁用默认 Cookie 存储与隐式磁盘缓存（含忽略本地缓存策略）、保持 `followRedirects = false` 与显式 `User-Agent` 透传并解包 `DarwinHttpRequestException` 归一化超时；在 `PlatformHtml.ios.kt` 暴露窄 Port（未注册时保持抛出 `UnsupportedOperationException`，零自定义 CInterop 守住无 Xcode 本机编译）由 `KiraIOSCore` 系统 `libxml2`（引用计数文档盒、`xmlCopyNode` 隔离与 `ancestor-or-self` 匹配）注入覆盖 `KazumiHtmlExtractor` 与 `Challenge` 全调用面，并提供线程安全的纯 Swift `PlatformCookieStore`（零 `WKWebView` 依赖）
- 正常 | 运行于 macOS CI `iosSimulatorArm64Test` 原生 iOS 环境，准备 JVM 参考测试向量（含多种 IV 与 SPKI/PKCS#1 两种 RSA 公钥）与合成洛雪 v2 脚本 | 执行 `MusicCryptoPort` 5 项加解密/zlib 交叉向量测试（RSA 经私钥解密验真）及 `QuickJsSandboxAdapter` 活动槽存活期间执行并关闭校验槽与测活槽用例 | MD5、AES-ECB/CBC（含空/短/长 IV）、RSA PKCS#1（SPKI 与 PKCS#1）、zlib 编解码与 JVM 等价；`QuickJs` CInterop 完成初始化、解析与隔离测活且关闭临时槽后活动槽继续解析成功
- 边界 | 向 `MusicCryptoPort.ios.kt` 传入空 `ByteArray(0)`、非法长度 AES 密钥、损坏/截断 zlib 字节与超 16 MB 膨胀负载、非法 RSA PEM；使用真实 `createPlatformHttpClient`（Darwin 引擎）访问本地回环 mock HTTP 服务 | 分别调用 5 个加密/压缩方法；发起含 `Set-Cookie`/`Cache-Control`/`302` 重定向/自定义 `User-Agent`/超时的连续真实 HTTP 请求 | 空输入零越界崩溃且与 JVM 等价（`zlibInflate(empty)==empty`、`zlibDeflate(empty)` 为 8 字节合法 zlib 流）；非法密钥/PEM/损坏与超限解压确定性拒绝不死循环；Darwin 会话零 Cookie 回传、零磁盘缓存命中、`302` 不自动跳转、保留合规 `User-Agent` 且准确归一化超时
- 失败 | 未注册 `HtmlParserBackend` 时调用 `HtmlXpathEngine.parse`；随后注入 `Libxml2HtmlParser` 解析多卡片/多线路/含 `(//a)[1]` 隔离/未闭合标签 HTML 及 `<input type="hidden">` 自身隐藏与隐藏祖先挑战样本；并发读写 `ThreadSafeCookieJar` | 分别执行未注册调用、注入后解析与多线程 Cookie 读写测试 | 未注册时显式抛 `UnsupportedOperationException`；注入后多卡片/多线路严格隔离零串扰、残缺 HTML 不崩溃、`<input type="hidden">` 自身与隐藏祖先均准确识别不误报验证码；`ThreadSafeCookieJar` 并发安全不跨域泄漏

### resolution.ios-parity-and-guardrails
守住仓库全局架构宪法与既有全端资产零退化：`:core-common` 全源集保持业务无关、`:core-anime` 与 `:core-music` 彼此零依赖（含番剧详情关联 OP/ED/OST 壳层桥接）、`:shared-ios` 仅含薄桥接不含领域复制或 JVM/Android 导入、媒体数据流保持客户端本地直连不经 Go 中转、外部开放 API 保持合规 `User-Agent`、`services/api` / `docs/api/openapi.yaml` / `packages/shared-types` 与 Android Room `schemas` 零变更、主仓零内嵌第三方 `.js` 与源站硬编码；Android 既有持久化数据、53 套既有测试（201 `@Test`，含 `MusicServiceAndControllerTest` 原断言零削弱）及新增 `MusicPlaybackController` 并发单测、`check_kmp_boundaries.sh`、`make pre-merge` 与既有 Android 发版流水线全部零回归通过
- 保留 | 本分支合入全部 Stage 1 KMP 共享层修改（含 `MusicPlaybackController` 上提、`:shared-ios` 与 `iosMain` 补齐）及 `apps/ios` 后，执行全仓既有门禁与静态扫描 | 运行 `check_kmp_boundaries.sh`、`make pre-merge`、`git diff` 核查 `services/api`/`docs/api/openapi.yaml`/`packages/shared-types`/`apps/android/app/schemas`、扫描 `:shared-ios/src` 与主仓第三方 `.js`、跑全量 Android/KMP 单测及 Debug/Release APK 构建 | `:core-common` 零域污染、兄弟模块零依赖、`:shared-ios/src` 零 JVM/Android 导入与领域复制、Go/OpenAPI/`shared-types`/Room `2.json` 零变更、主仓零第三方 `.js`/源站硬编码、53 套既有测试（201 `@Test`，原断言零削弱）+ 新增并发测试与 Release 构建全绿

### resolution.desktop-shared-boundary
建立面向 macOS 与并行 `client-windows` 复用的桌面共享层契约与 macOS 薄壳骨架：直接复用既有 `:core-common`、`:core-anime`、`:core-music` 与 `docs/api/openapi.yaml` 契约，将 OS 无关的桌面编排、单库存储、NIO 本地流媒体代理、共享双实例播放内核与窄平台适配接口（双根目录 `DesktopAppDirsPort`、`DesktopNativeMediaHost` 及可空能力端口 `DesktopSystemMediaSessionPort?`/`DesktopTrayPort?`/`DesktopSingleInstancePort?`/`DesktopWebViewSnifferPort?`）收口至共享桌面层，将 macOS 目录/媒体会话桥接/菜单栏/原生库打包收敛至 macOS 独占薄壳；桌面模块支持无 Android SDK 环境独立编译与测试，且非 macOS 宿主机（含 Linux CI）配置期零原生工具链依赖；桌面默认 API 地址显式注入桌面本地默认值（严禁落回 Android 模拟器 `10.0.2.2`）；扩展边界检查守卫桌面共享层生产源码零 OS 专属 API 或硬编码动态库名导入且不反向依赖平台壳；同时保证 `:core-common` 零业务污染、兄弟核心模块零互依、`commonMain` 零平台 import、`consumer-rules.pro` 完整、主仓 `kotlin-stdlib:2.1.0` 零升级、Android `:app` 与三核心测试构建零退化、既有 `apps/desktop/` 与 `make pre-merge` 全绿、Go 后端与 `docs/api/openapi.yaml` 零改动，且不创建或修改任何 Windows 端壳文件
- 正常 | 桌面共享层与 macOS 薄壳按窄平台接口拆分完成，且 `ANDROID_HOME` 指向不存在路径、不含原生编译工具链环境 | 执行无 Android SDK 桌面编译与单测，并核查共享层生产源码导入、桌面默认 API 地址与跨 OS 配置隔离 | 桌面共享层与 macOS 薄壳在无 Android SDK 下编译测试通过；共享层生产源码零 macOS/Windows 专属 API 或硬编码动态库名导入且不反向依赖平台壳；冷启默认 API 地址为桌面本地默认值而非 `10.0.2.2`；受限无原生工具链配置期零 `swiftc`/macOS SDK 触发
- 保留 | 仓库同时存在既有 `:core-common`/`:core-anime`/`:core-music`、Android `:app`、`apps/desktop/`（Electron 种子）、`services/api` 与 `docs/api/openapi.yaml` | 执行 `check_kmp_boundaries.sh`、三核心 `desktopTest`、Gradle `8.10.2` 对齐 `ci.yml` 全量 Android 测试与 Debug/Release APK + 桌面联合构建及 `make pre-merge`，并检查变更文件集与依赖树 | 所有既有门禁全绿、`:desktop-shared`/`:desktop-macos`/`:app` `kotlin-stdlib` 严格保持 `2.1.0`、基线 109 项 `desktopTest` 零退化（且各套件 `executed > 0`）；`apps/desktop/`、`services/api`、`docs/api/openapi.yaml` 零破坏且未创建任何 Windows 端壳文件

