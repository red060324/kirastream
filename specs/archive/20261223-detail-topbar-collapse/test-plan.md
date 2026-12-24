# 验证计划

测试环境：本地 Android JVM（Robolectric + Compose UI Test + JUnit4）与 Gradle `assembleDebug` / `assembleRelease` 双构建；覆盖 `DetailTopBarCollapsePolicy` 纯逻辑单测及 `DetailScreen` / `DetailHeader` Compose UI 断言。所有测试完成后清理临时运行状态，不修改持久数据。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|纯单测 + Compose UI 测试|`detailData != null`，`scrollPx = 0`，实测标题区高度 `titleHeightPx = 120`|策略输出 `backgroundAlpha == 0f` 且 `titleAlpha == 0f`；顶栏标题节点不可见/不重复暴露，仅 `DetailHeader` 主标题展示|必测|
|V-1.b|S-1|Compose UI 测试|同 `V-1.a`，核对顶栏颜色配置|`TopAppBar` 容器色在 `scrollPx == 0` 时全透明（`alpha == 0f`），且 `scrolledUnderElevation` 为 `0.dp`（无灰色阴影顶栏）|必测|
|V-2.a|S-2|纯单测 + Compose UI 测试|`detailData != null`，依次将 `scrollPx` 推进至越过实测标题区高度，再回到 `0`|越过阈值后 `titleAlpha == 1f` 且顶栏显示单行 `displayTitle`；回滚至 `0` 后 `titleAlpha` 归 `0f` 且顶栏标题隐藏|必测|
|V-2.b|S-2|纯单测 + 代码/颜色断言|同 `V-2.a`，观察折叠后顶栏容器色|`backgroundAlpha == 1f` 且融合目标色严格等于 `MaterialTheme.colorScheme.background`（非灰色 elevation 色块），滚动正文不再穿透顶栏|必测|
|V-3.a|S-3|纯单测|固定 `scrollPx = 80`，分别传入单行实测高度 `72` 与两行大字实测高度 `180`|`height = 72` 时标题已开始/完成淡入（`titleAlpha > 0f`），而 `height = 180` 时 `titleAlpha == 0f`（不因写死像素而在大字两行下过早双显）|必测|
|V-3.b|S-3|纯单测|两行大字实测高度 `180`，`scrollPx` 推进至 `>= 180`|`titleAlpha == 1f` 且 `backgroundAlpha == 1f`，不存在永不显示或卡死区间|必测|
|V-4.a|S-4|Compose UI 测试|从 `bgmId = 100` 已深滚状态切换 `bgmId = 200`|新番进入后 `scrollState.value == 0`，顶栏回到全透明且隐藏标题状态|必测|
|V-4.b|S-4|纯单测 + Compose UI 测试|分别渲染 `detailData == null && seed == null`（loading/error）与 `detailData == null && seed != null`|无 `seed` 时顶栏可见「番剧详情」；有 `seed` 预览头时顶栏标题隐藏，仅展示预览区 `seed.title`|必测|
|V-5.a|S-5|现有回归测试 + Compose UI 测试|复用 `DetailAndSearchUiTest` 既有详情用例（Ranked 徽章、追番/找相似番/复制番名、四 Tab 与 FAB 避让）并验证点击返回按钮|所有既有详情断言全绿，返回按钮在展开与收起两态均可正常触发 `onBack`|必测|

## 实测结果

Digest: 178e7474bf9a793059aa98c507687f27e5207b5473ac599befa5dd28c4eb5109

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Android JVM (Robolectric SDK 34)|`detailData != null`，`scrollPx = 0`，`titleSpanPx = 120`|`backgroundAlpha == 0f`、`titleAlpha == 0f`、`showTopBarTitle == false`；UI 仅 1 个主标题节点，`detail_topbar_title` 不存在|`DetailTopBarCollapsePolicyTest` + `DetailAndSearchUiTest.detailTopBar_fullDetailScrollLifecycle_andAnimeSwitchReset`|PASS|
|V-1.b|Android JVM (Robolectric SDK 34)|同 `V-1.a`|`resolveDetailTopBarContainerColor` 返回 `alpha == 0f` 全透明色，`TopAppBar` 无灰色阴影顶栏|`DetailAndSearchUiTest.detailTopBar_fullDetailScrollLifecycle_andAnimeSwitchReset`|PASS|
|V-2.a|Android JVM (Robolectric SDK 34)|滚动 `contentScrollState` 至 `400px` 后回滚至 `0px`|滚过阈值后 `titleAlpha == 1f` 且 `detail_topbar_title` 可见；回滚至 `0` 后 `detail_topbar_title` 消失且恢复单标题|`DetailTopBarCollapsePolicyTest` + `DetailAndSearchUiTest.detailTopBar_fullDetailScrollLifecycle_andAnimeSwitchReset`|PASS|
|V-2.b|Android JVM (Robolectric SDK 34)|折叠态 `scrollPx = 400`|`backgroundAlpha == 1f`，容器色严格等于 `MaterialTheme.colorScheme.background`（无灰底色差）|`DetailTopBarCollapsePolicyTest` + `DetailAndSearchUiTest.detailTopBar_fullDetailScrollLifecycle_andAnimeSwitchReset`|PASS|
|V-3.a|Android JVM (JUnit4)|`scrollPx = 80`，对比 `titleSpanPx = 72` 与 `180`|`72px` 时 `titleAlpha == 1f` 已淡入，`180px` 时 `titleAlpha == 0f` 未过早双显|`DetailTopBarCollapsePolicyTest.fullDetail_measuredTitleHeightAdaptsForTwoLineLargeFont`|PASS|
|V-3.b|Android JVM (JUnit4)|`titleSpanPx = 180`，`scrollPx = 180`|`titleAlpha == 1f` 且 `backgroundAlpha == 1f`|`DetailTopBarCollapsePolicyTest.fullDetail_measuredTitleHeightAdaptsForTwoLineLargeFont`|PASS|
|V-4.a|Android JVM (Robolectric SDK 34)|深滚 `400px` 后 `bgmId` 从 `100L` 切至 `200L`|新番 `contentScrollState.value == 0`，`detail_topbar_title` 隐藏，仅显示新番主标题|`DetailAndSearchUiTest.detailTopBar_fullDetailScrollLifecycle_andAnimeSwitchReset`|PASS|
|V-4.b|Android JVM (Robolectric SDK 34)|`detailData == null` 切换 `hasSeed = false / true`|无 `seed` 时顶栏显示「番剧详情」；有 `seed` 时 `detail_topbar_title` 不存在|`DetailTopBarCollapsePolicyTest` + `DetailAndSearchUiTest.detailTopBar_nonFullDetailModes_fallbackAndSeedPreview`|PASS|
|V-5.a|Android JVM + Debug/Release 双构建|`DetailAndSearchUiTest` 全量 9 项 + 展开/收起点击 `detail_topbar_back`|返回回调两次均触发，既有 7 项详情/搜索回归全绿，`assembleDebug`/`assembleRelease` 与 `make pre-merge` 全过|`DetailAndSearchUiTest` + `gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` + `make pre-merge`|PASS|

说明：以上验证基于本地 JVM + Robolectric Compose UI 测试与 Debug/Release 双构建（未连接物理真机录屏）；逻辑、语义树、颜色计算及全量门禁均已实测通过。
