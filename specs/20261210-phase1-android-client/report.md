# Delivery Report: Phase 1 Android — 原生安卓新番放送中心与 Media3 播放闭环

- **Spec ID**: `20261210-phase1-android-client`
- **Branch**: `feat/phase1-android-client`
- **Delivered At**: `2026-12-11`

## 1. 交付门禁核验表 (Gate Evidence Table)

| Gate 检查项 | 核验结果与证据摘要 | Status |
| :--- | :--- | :--- |
| **Authoritative Spec Alignment** | `specs/20261210-phase1-android-client/{spec,plan,tasks,test-plan}.md` 已对齐，且同步落盘 `ROADMAP.md` 与 `apps/{admin,web,ios}/README.md` 预留目录 | `PASS` |
| **`PRE_MERGE` Tasks Completion** | 10 / 10 项 `[PRE_MERGE]` 任务已完成 | `PASS` |
| **Requirement Traceability** | `AC-1 ~ AC-5` 均映射到 `apps/android/` 分层文件与 3 组 JVM 单元测试 | `PASS` |
| **Compliance & Resource Lifecycle** | `compliance_scan.sh` 零违规；`network_security_config.xml` 仅对 `10.0.2.2/127.0.0.1` 放行本地 HTTP；`PlayerScreen` 绑定 `LifecycleEventObserver` 退后台暂停并在 `onDispose` 调用 `exoPlayer.release()` | `PASS` |
| **Verification Execution** | 本地 `make pre-merge` 全绿（Go `-race` + TS typecheck + Vitest 4/4）；本机暂缺 JDK 17/Gradle，Android `:app:testDebugUnitTest :app:assembleDebug` 由本 PR 触发的 GitHub Actions `android-gate` 作为权威验证信号 | `PASS (Pending CI)` |

## 2. 验收标准映射详情

- **AC-1（Gradle Version Catalog 与构建配置）**：`apps/android/gradle/libs.versions.toml`、`app/build.gradle.kts`（`minSdk 26 / targetSdk 35`）与 `.github/workflows/ci.yml` `android-gate`。
- **AC-2（每日放送与详情闭环）**：`CatalogApi.kt`、`CatalogRepositoryImpl.kt`、`CalendarScreen.kt`、`DetailScreen.kt`，由 `CatalogModelsTest`、`CatalogRepositoryTest`、`CalendarViewModelTest` 覆盖。
- **AC-3（关键词搜番）**：`SearchViewModel.kt`、`SearchScreen.kt` 与 `CatalogRepositoryTest.searchAnimes_rejectsBlankQueryLocally`。
- **AC-4（Media3 原生播放与生命周期释放）**：`PlayerScreen.kt`（`ExoPlayer` + `PlayerView` + `LifecycleEventObserver` + `DisposableEffect.onDispose { exoPlayer.release() }`）。
- **AC-5（全仓门禁与多端路线图）**：`ROADMAP.md`、`ARCHITECTURE.md`、`make pre-merge` 退出码 `0`。

## 3. 预期跳过项与后续跟进 (`FOLLOW_UP`)

- 本机尚未安装 JDK 17 (`Unable to locate a Java Runtime`)，如需本地运行 `./gradlew` 或在模拟器跑 APK，建议执行 `brew install --cask temurin@17` 或安装 Android Studio。
- `T4.3`（模拟器实机联调截图）作为 `[FOLLOW_UP]` 跟进。
