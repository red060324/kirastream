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
重构迁移后 Android 客户端零新增功能、零 UI 与交互变更，保留 Media3 播放与并发加速及 `WebViewStreamSniffer` 核心不变；既有本地数据路径与格式（`filesDir/kirastream_library_v1.json`、`cacheDir/kirastream_catalog_ttl`、`SharedPreferences` 全部 26 键、`installed-rules.db` SQLite 及旧版规则迁移/只读回退路径）保持 100% 兼容不丢失；原有 32 个单测套件（109 个 `@Test` 用例）对应的全部覆盖点（迁移至 `:core-anime` 与留存 `:app` 的总和）全部通过且无静默删减
- 保留 | 磁盘上已存在由 v1.5.14 写出的 `kirastream_library_v1.json`、`kirastream_catalog_ttl` 缓存（含编码文件名）、26 个设置键值与 `RuleSnapshot` 黄金样本 | 初始化迁移后的 `LocalLibraryStore`、`CatalogTtlCache`、`DeviceSettingsStore`、`KazumiRuleStore` 并执行连续二次覆盖写入与全量单测 | 全部既有数据无损读出并可连续写回原格式，Media3/播放与 UI 行为零变更，32 套基线测试（>=109 非重复用例）覆盖点全部通过
