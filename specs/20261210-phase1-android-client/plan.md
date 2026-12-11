# Technical Plan: Phase 1 Android — 原生安卓新番放送中心与 Media3 播放闭环

## 1. 原生 Android 分层架构（Clean MVVM / UDF）

```text
apps/android/
├── gradle/libs.versions.toml          # 统一依赖版本目录 (Kotlin / Compose BOM / Media3 / OkHttp / Coil)
├── build.gradle.kts & settings.gradle.kts
└── app/
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── res/xml/network_security_config.xml  # 仅允许本地联调 10.0.2.2 / 127.0.0.1 明文 HTTP
        │   └── java/io/github/red060324/kirastream/
        │       ├── KiraStreamApp.kt                 # 轻量手动依赖容器 (AppContainer)
        │       ├── MainActivity.kt                  # Compose 宿主入口 (Edge-to-Edge Dark Theme)
        │       ├── data/
        │       │   ├── remote/CatalogApi.kt         # Retrofit + Kotlinx Serialization (严格对齐 openapi.yaml)
        │       │   ├── remote/CatalogDtos.kt        # Wire DTOs (仅留存在 data 层)
        │       │   └── repository/CatalogRepositoryImpl.kt  # HTTP 错误归一化为领域 Result
        │       ├── domain/
        │       │   ├── model/CatalogModels.kt       # 不可变领域实体 + 纯逻辑工具 (星期排序/评分格式化)
        │       │   └── repository/CatalogRepository.kt
        │       └── ui/
        │           ├── theme/Theme.kt               # 深空暗色 Material 3 主题 (对齐桌面端视觉语言)
        │           ├── navigation/KiraNavGraph.kt   # Compose Navigation (Calendar / Search / Detail / Player)
        │           ├── calendar/                    # CalendarViewModel + CalendarScreen
        │           ├── search/                      # SearchViewModel + SearchScreen
        │           ├── detail/                      # DetailViewModel + DetailScreen
        │           └── player/                      # PlayerScreen (Media3 ExoPlayer + 生命周期管理)
        └── test/                                    # JVM 单元测试 (JUnit4 + Coroutines Test)
```

## 2. 跨端契约对齐与资源生命周期

| 资源类型 | 标识 / 组件 | 生命周期策略与防泄漏设计 |
| :--- | :--- | :--- |
| **OpenAPI DTO 对齐** | `CatalogDtos.kt` | 字段名 1:1 严格对齐 `docs/api/openapi.yaml`（`bgmId`, `titleCn`, `coverUrl`, `airWeekday`, `demoStreamUrl` 等），启用 `ignoreUnknownKeys = true` 保证后端向后兼容演进 |
| **HTTP 连接池** | `OkHttpClient` 单例 | 配置 10s 连接/读取超时，全局复用单例连接池，不重复创建 |
| **协程作用域** | `viewModelScope` | 所有网络请求挂在 `viewModelScope`，页面销毁自动取消在途请求 |
| **Media3 解码器** | `ExoPlayer` 实例 | 绑定 `LifecycleEventObserver`（`ON_PAUSE/ON_STOP` 自动暂停，`DisposableEffect.onDispose` 必须调用 `exoPlayer.release()` 释放硬件解码器与音频焦点） |
| **图片缓存** | Coil `ImageLoader` | 自动内存 + 磁盘 LRU 缓存，避免海报墙快速滑动 OOM |

## 3. 错误归一化与安全边界

- **Repository 边界归一化**：HTTP 404 / 503 / `IOException` 在 `CatalogRepositoryImpl` 中统一映射为 `CatalogError`（`NotFound`、`NetworkUnavailable`、`InvalidQuery`），UI 层仅消费结构化 `UiState`，不感知 Retrofit/OkHttp 异常细节。
- **网络安全**：`network_security_config.xml` 仅对 `10.0.2.2` 和 `127.0.0.1` 放行明文 HTTP（模拟器联调本地 Go 服务），公网域名强制 HTTPS。

## 4. 需求追溯矩阵 (Requirement Traceability)

| 验收项 | 涉及模块与文件计划 | 验证方式 |
| :--- | :--- | :--- |
| `AC-1` | `apps/android/{settings,build}.gradle.kts`, `gradle/libs.versions.toml`, `app/build.gradle.kts` | `./gradlew :app:testDebugUnitTest :app:assembleDebug` |
| `AC-2` | `data/remote/*`, `data/repository/CatalogRepositoryImpl.kt`, `ui/calendar/*`, `ui/detail/*` | JVM 单元测试（`CatalogRepositoryTest`, `CalendarViewModelTest`）+ 模拟器联调 |
| `AC-3` | `ui/search/SearchViewModel.kt`, `ui/search/SearchScreen.kt` | JVM 单元测试（空词拦截 + 正常查询状态流转） |
| `AC-4` | `ui/player/PlayerScreen.kt` | 代码审查生命周期 `DisposableEffect` 释放 + Debug APK 编译/模拟器运行验证 |
| `AC-5` | `.github/workflows/ci.yml`, `specs/20261210-phase1-android-client/report.md` | `make pre-merge` + Gradle 构建门禁全绿 |
