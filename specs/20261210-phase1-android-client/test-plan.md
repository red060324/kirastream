# Test Plan: Phase 1 Android — 原生安卓新番放送中心与 Media3 播放闭环

## 1. Android JVM 单元测试 (`./gradlew :app:testDebugUnitTest`)

- `CatalogModelsTest`: 验证按星期筛选、评分降序排序及 `0.0 -> "N/A"` 格式化边界逻辑。
- `CatalogRepositoryTest`: 验证 Retrofit DTO 正确映射为领域实体、空词搜索在客户端拦截返回 `InvalidQuery`、上游 `404` / 网络异常正确归一化为领域错误。
- `CalendarViewModelTest`: 使用 `StandardTestDispatcher` 验证 `Loading -> Success`、`Loading -> Error -> Retry -> Success` 以及星期切换状态流转。

## 2. APK 编译与打包验证

- 运行 `./gradlew :app:assembleDebug`，确认 Kotlin 编译、Compose 编译器、Resource 合并及 Debug APK 产出全部成功。

## 3. 仓库全量门禁

- 在仓库根目录运行 `make pre-merge`，确认既有 Go 后端、TS 共享类型与合规扫描不受影响。

## 4. 预期跳过项说明 (Expected Skips)

- Instrumentation UI 测试 (`connectedDebugAndroidTest`) 依赖运行中的 Android 模拟器或物理设备，作为 `[FOLLOW_UP]` 联调项；核心业务与构建正确性由 JVM 单测 + `:app:assembleDebug` 在 `PRE_MERGE` 强门禁覆盖。
