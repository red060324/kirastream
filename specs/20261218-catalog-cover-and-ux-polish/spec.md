# Spec: 封面原图加载优化、多标签分桶缓存、中文别名提权与 UI 组件升级（v1.5.7）

- **Spec ID**: `20261218-catalog-cover-and-ux-polish`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

解决 Android 客户端（`apps/android`）在日常浏览与找番中的 4 类核心痛点，不修改后端存储或公共契约：

1. **封面原图大面积加载失败与空白灰框**：保持 Bangumi `large` 原图 URL 不降质，复刻 Mihon 的 Coil `SingletonImageLoader.Factory` 并发/解码限流 + `100MB` 磁盘缓存 + 超时重试/直连回退，并为海报卡片补齐柔和占位与淡入过渡。
2. **首页推荐与时间表切页闪烁、丢进度、缺刷新与回顶**：
   - 首页推荐（`Popular`）按 `(sort, tag)` 分桶维护内存状态与独立 `LazyGridState`，并接入 `CatalogTtlCache`（首屏 15 分钟 TTL），消除切换「近期热播 / 高分榜 / 热度总榜」时残留旧页 1 秒与丢失滚动进度的 Bug；
   - 时间表（`Calendar`）去掉周几后的番剧计数，历史季度接入 `CatalogTtlCache`（6 小时 TTL），7 天各自维护独立 `LazyGridState`（切排序/切季度/再点当前星期回顶）；
   - 两页均接入 Material 3 原生 `PullToRefreshBox` 下拉强制刷新与 `KiraScrollToTopFab` 一键回顶，首次加载展示 `KiraPosterGridSkeleton` 骨架屏。
3. **热门番剧中文别名选源 0 命中（如《超辉夜姬！》→《超时空辉耀姬！》）**：在 `RecommendedKazumiRules.deriveSearchCandidates()` 中将中文别名优先级提至日文/英文之前，0 命中时自动依次兜底前 2 个中文别名，并在 `DetailScreen` 中引入按规则维度的请求版本号防止并发竞态覆写。
4. **AI 找番空态页视觉堆砌**：将 `SearchScreen` AI 空态从 12 个描边框精简为融合式圆角搜索胶囊 + 3 条浅底提示行 + 「换一批」轮换题库。

## 2. 非目标 (Non-Goals)

- **不降级封面分辨率**：严禁将 `large` 原图改为 `common` 或 `medium`，也不在 Go 服务端（`services/api`）新增图片存储或图片反代接口。
- **不为规则选源搜索加缓存**：遵循 Kazumi `plugin_search_service.dart` 原则，不缓存第三方番剧源搜索结果，避免新番更新或过验证码后命中陈旧/空结果。
- **不修改一起看（Watch Party）逻辑**：重连 UI 提示、远程 Seek 状态机防回声与 20 秒大偏差校准独立留待下一批（`v1.5.8`）单独走 Spec。
- **不修改数据库表结构、OpenAPI / WebSocket / Electron IPC 契约，也不改动弹弹play 后端缓存（`6h/24h/30m`）**。

## 3. 代码证据分类与设计方案 (Code-Grounded Design)

### 3.1 现有代码分类
- **可复用标准（直接沿用）**：
  - `apps/android/.../data/local/CatalogTtlCache.kt`：基于 `context.cacheDir/kirastream_catalog_ttl/` 的 JSON 文件 TTL 缓存，与用户数据（`LocalLibraryStore`）隔离，清缓存安全。
  - `apps/android/.../ui/designsystem/KiraDesignSystem.kt` & `ui/theme/Theme.kt`：统一的 Material 3（`composeBom 2025.01.01`）色盘与组件沉淀入口。
- **需清理的现有技术债（禁止照抄）**：
  - `KiraStreamApp.kt` 未实现 `SingletonImageLoader.Factory`，导致 Coil 默认无并发上限、无独立大磁盘缓存、无失败重试/回退。
  - `PopularViewModel.kt` 仅维护单一 `items` 与 `currentOffset`，切榜时不清空旧列表且未接 `CatalogTtlCache`；`PopularScreen.kt` 仅共享单一 `LazyGridState`。
  - `CalendarScreen.kt` 在 `HorizontalPager` 内使用匿名 `LazyVerticalGrid`（无独立可控 `LazyGridState`），切换排序时 Compose 按 `key = it.bgmId` 锚定旧首项导致列表自动滚偏；第 282 行周几文案附带 `($count)`。
  - `RecommendedKazumiRules.kt` 的 `deriveSearchCandidates()` 将日文/英文别名排在中文别名之前，且 `DetailScreen.kt` 的 `searchSingleRule()` 仅尝试 1 次 fallback 且无并发 session 取消保护。

### 3.2 核心异常与降级路径
- **封面反代超时 / 5xx**：Coil OkHttp 拦截器在请求 `https://proxy.redverse.top/img/...` 发生 `IOException` 或非 2xx 时，自动重试 1 次；若仍失败且原地址为 `proxy.redverse.top/img/<path>`，自动回退请求 `https://lain.bgm.tv/<path>`；全部失败时 `KiraAnimeGridCard` 渲染柔和图标占位，不崩溃、不留纯色死框。
- **首页/历史季度断网降级**：`CatalogRepositoryImpl.getPopular`（`offset == 0`）与 `getSeasonCalendar` 网络失败时，自动降级返回 `CatalogTtlCache` 中已过期但仍可读的旧缓存（`allowStale = true`）；若无缓存则展示 `KiraStateView` 重试页。
- **选源并发竞态**：同一规则发起新检索（手动改词/选别名/重试）时递增该规则 `sessionToken`，旧在途请求返回时因 token 不匹配直接丢弃，不覆写新结果。

### 3.3 架构不变量核对
- **跨端契约一致**：本次纯 Android 端优化（外加 `versionCode`/`versionName` 升至 `157`/`1.5.7`），不改 OpenAPI/WS/IPC 契约。
- **资源生命周期**：Coil `DiskCache` 固定上限 `100MB` 落于 `context.cacheDir/kira_image_cache`，`MemoryCache` 限制为可用堆 `25%`，`CatalogTtlCache` 全部设置显式 TTL（Popular `15m`、SeasonCalendar `6h`）。
- **边界错误归一化**：`CatalogRepositoryImpl` 继续通过 `runNormalized` 将网络/HTTP 异常归一化为 `CatalogError`。
- **合规纯净**：主仓不新增任何第三方站点 URL 或服务端视频/图片代理。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（原图 Coil 配置与回退）**：`KiraStreamApp` 实现 `SingletonImageLoader.Factory`，配置 `fetcherCoroutineContext` 并发上限 `6`、`decoderCoroutineContext` 并发上限 `3`、`DiskCache` 上限 `100MB`、`crossfade(200)`；当 `proxy.redverse.top/img/<path>` 返回 `5xx` 或抛出 `IOException` 时，拦截器自动回退请求 `https://lain.bgm.tv/<path>` 且不改动原图 `large` 路径。
- **AC-2（中文别名提权与自动兜底）**：调用 `RecommendedKazumiRules.deriveSearchCandidates("超辉夜姬！", "超かぐや姫！", listOf("Chou Kaguya-hime!", "超时空辉夜姬！"))` 时，返回的候选列表中 `"超时空辉夜姬"` 排在 `"Chou Kaguya-hime!"` 与 `"超かぐや姫"` 之前；`DetailScreen` 在主词 0 命中时自动按序尝试最多 2 个中文候选别名，且并发重搜时旧 session 结果不会覆写新 session 状态。
- **AC-3（首页分桶状态、本地缓存与防旧页残留）**：`PopularViewModel` 按 `(sort, tag)` 独立缓存 `items`、`offset`、`hasMore`；首次从「近期热播」切换至未加载过的「高分榜」时，UI 立即进入加载骨架屏态（`items` 为空且 `isLoading == true`），不残留「近期热播」条目；切回已加载过的「近期热播」时 0 次网络请求即展示原列表；`CatalogTtlCache` 在 15 分钟 TTL 内命中 `getPopularPage(sort, tag)`，超期后重新拉网，断网时降级读取 `allowStale = true` 旧缓存。
- **AC-4（时间表去数字、历史季度缓存与独立滚动状态）**：`CalendarScreen` 周几标签仅显示 `周一`～`周日`（当日显示 `周X · 今日`），不含 `($count)` 括号数字；`CatalogTtlCache` 为 `getSeasonCalendar(year, season)` 提供 6 小时 TTL 缓存；7 天页面各自持有独立 `LazyGridState`，切换排序或季度时当前页自动滚回 `index = 0`。
- **AC-5（下拉刷新、一键回顶与骨架屏组件）**：`KiraDesignSystem.kt` 新增 `KiraPosterGridSkeleton` 与 `KiraScrollToTopFab`；`PopularScreen` 与 `CalendarScreen` 均接入 `PullToRefreshBox`（下拉触发 `forceRefresh = true` 绕过本地缓存），当列表 `firstVisibleItemIndex >= 6` 时显示回顶按钮，点击或再次点击当前选中标签均滚回顶部。
- **AC-6（AI 找番页精简空态）**：`SearchScreen` 在 AI 模式未搜索态下，展示融合发送按钮的搜索框、固定 3 条示例提示行与「换一批」按钮（点击换一批切换到下一组不同示例），不再展示旧版 6 个「+ 拼装词」与 6 条长描边框。
- **AC-7（全仓门禁通过）**：`make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon` 全部通过，且版本升至 `1.5.7`（`versionCode = 157`）。
