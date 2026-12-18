# Test Plan: 封面原图加载优化、多标签分桶缓存、中文别名提权与 UI 组件升级（v1.5.7）

## 1. 验收标准与测试用例映射 (AC ↔ Test Case Matrix)

| AC 编号 | 测试类型 | 测试文件 / 验证方式 | 预期断言 |
| :--- | :--- | :--- | :--- |
| **AC-1** | Android Unit Test | `CoverFallbackInterceptorTest.kt`（模拟 OkHttp `Interceptor.Chain`） | ① `proxy.redverse.top/img/pic/cover/l/a.jpg` 返回 `502` 或抛 `IOException` 时，拦截器自动回退请求 `https://lain.bgm.tv/pic/cover/l/a.jpg` 且保持 `l/` 原图路径；② `200` 响应直接透传不触发回退 |
| **AC-2** | Android Unit Test | `RecommendedKazumiRulesTest.kt` | ① `deriveSearchCandidates("超辉夜姬！", "超かぐや姫！", listOf("Chou Kaguya-hime!", "超时空辉夜姬！"))` 返回 `"超辉夜姬"` 后紧跟 `"超时空辉夜姬"`，排在英文与日文之前；② 去重且过滤长度 `< 2` 的碎片词 |
| **AC-3** | Android Unit Test | `CatalogTtlCacheTest.kt` + `PopularViewModelTest.kt` | ① `CatalogTtlCache` 写入/读取 `PopularPage` 在 15m TTL 内命中、过期返回 `null`、`allowStale=true` 返回旧值；② `PopularViewModel` 从 `RECENT` 首次切 `RANK` 时 `items` 为空且 `isLoading=true`（不残留 `RECENT` 数据）；③ 切回 `RECENT` 命中内存分桶，`repository.getPopular` 调用次数不增加；④ `refresh()` 传 `forceRefresh=true` 强制刷新 |
| **AC-4** | Android Unit Test + 代码审查 | `CatalogTtlCacheTest.kt` + `CalendarScreen.kt` 静态核查 | ① `getSeasonCalendar` 6h TTL 命中/过期/断网 stale 降级全通过；② `CalendarScreen` 周几标签构建逻辑不含 `($count)`；③ `LaunchedEffect(state.sortMode, state.selectedSeason)` 触发 `gridState.scrollToItem(0)` |
| **AC-5** | 编译 + UI 代码核查 | `gradle :app:testDebugUnitTest --no-daemon` | `KiraPosterGridSkeleton`、`KiraScrollToTopFab` 与 `PullToRefreshBox` 编译通过并在 `PopularScreen` / `CalendarScreen` 正确接线 |
| **AC-6** | 编译 + UI 代码核查 | `gradle :app:testDebugUnitTest --no-daemon` | `SearchScreen` AI 空态仅渲染 3 条示例提示行 + 「换一批」按钮，点击「换一批」索引循环递增展示不同 3 条示例 |
| **AC-7** | 全仓门禁 | `make pre-merge` + `gradle :app:testDebugUnitTest --no-daemon` | Compliance Scan、Go `vet`/`test -race`、TS `typecheck`、Vitest、Android Unit Tests 全部退出码 `0` |

## 2. 预期跳过项说明 (Expected Skips)

- 无预期跳过项。真机端上视觉与 4G/5G 弱网刷图体验将在 `v1.5.7` APK 发布后由用户实测验收。
