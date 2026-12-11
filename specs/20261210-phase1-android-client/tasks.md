# Tasks: Phase 1 Android — 原生安卓新番放送中心与 Media3 播放闭环

> 实施顺序严格遵循：`Project Setup & Contract -> Domain & Data -> UI & Media3 Player -> Verification & Handoff`。

## 1. 工程初始化与构建基建

- [x] `[PRE_MERGE]` **T1.1**: 初始化 `apps/android` Gradle KTS + Version Catalog (`libs.versions.toml`)，配置 `minSdk 26 / targetSdk 35`、`network_security_config.xml`
- [x] `[PRE_MERGE]` **T1.2**: 在 `.github/workflows/ci.yml` 增加独立的 Android CI Job（JDK 17 + Gradle 8.10.2 执行 `:app:testDebugUnitTest :app:assembleDebug`）

## 2. 领域模型与数据层 (Domain & Data)

- [x] `[PRE_MERGE]` **T2.1**: 实现 `domain/model/CatalogModels.kt` 与 `CatalogRepository` 接口（含星期排序与评分格式化纯逻辑）
- [x] `[PRE_MERGE]` **T2.2**: 实现 `data/remote/CatalogDtos.kt`、`CatalogApi.kt`（Retrofit + Kotlinx Serialization，严格对齐 `openapi.yaml`）与 `CatalogRepositoryImpl.kt`（错误归一化）
- [x] `[PRE_MERGE]` **T2.3**: 编写 `CatalogModelsTest` 与 `CatalogRepositoryTest` JVM 单元测试

## 3. Jetpack Compose UI 与 Media3 播放器

- [x] `[PRE_MERGE]` **T3.1**: 实现暗色 Material 3 主题 (`ui/theme/Theme.kt`)、底部导航壳与 `KiraNavGraph.kt`
- [x] `[PRE_MERGE]` **T3.2**: 实现 `CalendarScreen` / `CalendarViewModel`、`SearchScreen` / `SearchViewModel`、`DetailScreen` / `DetailViewModel` 及 ViewModel 状态流转单测
- [x] `[PRE_MERGE]` **T3.3**: 实现 `PlayerScreen.kt`（Media3 `ExoPlayer` + `PlayerView` + 生命周期自动暂停与 `onDispose` 确定性 `release()`）

## 4. 门禁验证与交付

- [x] `[PRE_MERGE]` **T4.1**: 根仓 `make pre-merge` 全绿通过；Android Gradle 编译与 JVM 单测交由 GitHub Actions `android-gate` CI 权威验证
- [x] `[PRE_MERGE]` **T4.2**: 产出 `specs/20261210-phase1-android-client/report.md`（5 项门禁证据表），推送分支并提 GitHub PR #2
- [ ] `[FOLLOW_UP]` **T4.3**: 本机安装 JDK 17 / Android Studio 后在模拟器运行 APK 实机联调截图验收
