# 范围与交付物

- [x] [PRE_MERGE] T-1 AC-1 在 `apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/` 抽离纯函数顶栏折叠策略 `DetailTopBarCollapsePolicy`（计算 `backgroundAlpha`、`titleAlpha` 与语义显隐，区分完整详情/`seed` 预览/无详情兜底三态，基于实测头部标题高度自适应阈值）并补齐单元单测。
- [x] [PRE_MERGE] T-2 AC-1 更新 `DetailScreen.kt` 与 `DetailHeader.kt`：按 `currentBgmId` 提升并重置 `ScrollState`，上报头部主标题实测高度驱动顶栏纯底色（`MaterialTheme.colorScheme.background`、`scrolledUnderElevation = 0.dp`）与单行标题平滑淡入淡出，保持展开态透明虚化与既有详情交互零回归。
- [x] [PRE_MERGE] T-3 AC-1 在 `DetailAndSearchUiTest.kt` 补充展开态单标题、滚动后淡入/回顶复原、实测大高度两行标题边界、换番重置及加载/错误/`seed` 兜底态测试，并执行 Android JVM 单测、双构建（debug/release）与 `make pre-merge` 全量门禁。
