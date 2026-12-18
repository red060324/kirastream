# Tasks: 封面原图加载优化、多标签分桶缓存、中文别名提权与 UI 组件升级（v1.5.7）

> 实施分支：`feat/catalog-cover-and-ux-polish`

## 1. 封面原图 Coil 优化与公共 UI 组件 (Image Pipeline & Design System)

- [x] `[PRE_MERGE]` **T1.1**: 新增封面图片 OkHttp 回退拦截器（`proxy.redverse.top/img/` 失败重试并回退 `lain.bgm.tv/`），并在 `KiraStreamApp.kt` 实现 `SingletonImageLoader.Factory`（网络并发限 6、解码限 3、100MB 磁盘缓存、25% 内存缓存、`crossfade(200)`）
- [x] `[PRE_MERGE]` **T1.2**: 在 `KiraDesignSystem.kt` 沉淀 `KiraPosterGridSkeleton`（3 列呼吸骨架屏）、`KiraScrollToTopFab`（悬浮一键回顶按钮），并升级 `KiraAnimeGridCard` 封面加载/失败柔和占位与淡入

## 2. 首页与时间表分桶状态、本地缓存及交互补强 (Popular & Calendar)

- [x] `[PRE_MERGE]` **T2.1**: 扩展 `CatalogTtlCache.kt` 与 `CatalogRepositoryImpl.kt`：为 `getPopular`（`offset == 0`，15 分钟 TTL，支持 `forceRefresh` 与断网 stale 降级）和 `getSeasonCalendar`（6 小时 TTL，支持 `forceRefresh` 与断网 stale 降级）接入本地磁盘缓存
- [x] `[PRE_MERGE]` **T2.2**: 重构 `PopularViewModel.kt` 与 `PopularScreen.kt`：按 `(sort, tag)` 分桶缓存列表与独立 `LazyGridState`，首次切榜清空旧页并显示 `KiraPosterGridSkeleton`，接入 `PullToRefreshBox` 下拉强制刷新与 `KiraScrollToTopFab` / 二次点标签回顶
- [x] `[PRE_MERGE]` **T2.3**: 更新 `CalendarViewModel.kt` 与 `CalendarScreen.kt`：去掉周几后的 `($count)` 数字，7 天维护独立 `LazyGridState`（切排序/切季度/再点当前星期回顶），接入 `PullToRefreshBox`、`KiraPosterGridSkeleton` 与 `KiraScrollToTopFab`

## 3. 中文别名提权兜底与 AI 找番页精简 (Rule Search & AI Search UX)

- [x] `[PRE_MERGE]` **T3.1**: 升级 `RecommendedKazumiRules.deriveSearchCandidates()` 将含中文别名提权到日文/英文之前，并在 `DetailScreen.kt` 中支持 0 命中自动兜底最多 2 个中文别名 + 按规则 sessionToken 防竞态覆写（不缓存选源结果）
- [x] `[PRE_MERGE]` **T3.2**: 精简重构 `SearchScreen.kt` AI 找番空态页（融合搜索胶囊 + 3 条浅底示例行 +「换一批」轮换题库）

## 4. 版本号、单测与发布门禁 (Verification & Release)

- [x] `[PRE_MERGE]` **T4.1**: 补充 Android 单元测试覆盖 AC-1 ~ AC-4（回退拦截器、中文别名排序、`CatalogTtlCache` Popular/Season TTL 与 stale 降级、`PopularViewModel` 分桶切换与刷新）
- [x] `[PRE_MERGE]` **T4.2**: 升级 `apps/android/app/build.gradle.kts` 至 `1.5.7`（`versionCode = 157`）及 `services/api` 默认版本文案（若需 OTA 同步），跑通 `make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon`
