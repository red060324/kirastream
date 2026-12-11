# Spec: Phase 1 Android — 原生安卓新番放送中心与 Media3 播放闭环

- **Spec ID**: `20261210-phase1-android-client`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

在 `apps/android` 构建 KiraStream 主力消费端 —— **原生 Android App（Kotlin + Jetpack Compose + Media3 ExoPlayer）**，直接复用 `services/api`（Go 后端）已上线的 Catalog REST API，交付端到端可编译、可运行的原生看番闭环：

1. **大厂标准原生工程架构**：采用 **Kotlin + Jetpack Compose (Material 3 Dark Theme) + UDF / MVVM (`ViewModel` + `StateFlow`) + Coroutines + Media3 (ExoPlayer) + Coil 3**，使用 Gradle Version Catalog (`libs.versions.toml`) 规范管理依赖。
2. **新番发现核心体验**：
   - **每日放送（Calendar）**：底部导航 Tab + 周一至周日切换条 + 双列高清海报网格（带评分徽章、下拉刷新与加载/错误重试状态）。
   - **搜索发现（Search）**：关键词即时搜番，展示结果列表与空态提示。
   - **番剧详情（Detail）**：展示封面、评分、标签、简介、分集列表与外链跳转（Bangumi）。
3. **Media3 原生硬解播放闭环**：点击任意分集或“开源高清演示源”进入原生 `PlayerScreen`，基于 `androidx.media3.exoplayer.ExoPlayer` 实现流畅硬解播放、进度拖拽与生命周期安全释放。

## 2. 非目标 (Non-Goals)

- **不做** WebDAV 自定义 `DataSource` 与本地磁盘扫描（归属 Android Phase 2）。
- **不做** 120Hz 高刷自研弹幕画布与 WebSocket 实时房间（归属 Android Phase 2）。
- **不做** 画中画（PiP）悬浮窗与 OpenGL ES / Vulkan `Anime4K` 实时超分（归属 Android Phase 2~3）。
- **不做** 用户登录、多端进度接力同步与 AI 语义找番（归属 Phase 3~4）。

## 3. 澄清记录与假设 (Clarifications & Assumptions)

- **SDK 与包名**：`applicationId = "io.github.red060324.kirastream"`，`minSdk = 26`（Android 8.0+），`targetSdk = 35`，`compileSdk = 35`。
- **本地联调地址**：默认配置 `BuildConfig.API_BASE_URL = "http://10.0.2.2:8080"`（Android 官方模拟器直连宿主机 `127.0.0.1:8080` Go 后端，支持在设置/BuildConfig 切换真机局域网 IP），并在 `debug` 变体允许明文 HTTP 本地联调（`network_security_config.xml` 仅放行 `10.0.2.2` 与 `127.0.0.1`）。
- **合规纯净性**：延续仓库总宪法，主仓零违规盗版源，演示播放直连后端返回的开源 CC 高清流。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（工程可构建与依赖规范）**：`apps/android` 使用 Gradle Version Catalog，执行 `./gradlew :app:testDebugUnitTest :app:assembleDebug` 零报错产出可安装 APK。
- **AC-2（每日放送与详情闭环）**：对接 Go 后端 `GET /api/v1/catalog/calendar` 与 `GET /api/v1/catalog/animes/{bgmId}`，正确展示星期分组海报墙与番剧详情/分集；后端不可达时优雅展示错误卡片与“重试”按钮，不崩溃。
- **AC-3（关键词搜番）**：对接 `GET /api/v1/catalog/search?q=...`，空白输入拦截不发无效请求，正常输入展示匹配番剧卡片。
- **AC-4（Media3 原生播放与生命周期安全）**：进入播放页流畅播放演示流；退出播放页或退到后台时确定性释放 `ExoPlayer` 解码器，无音频继续播放或内存泄漏。
- **AC-5（工程门禁与 CI）**：更新 `.github/workflows/ci.yml` 增加 Android 路径过滤检查，执行 `make pre-merge` 与 Android Gradle 校验全绿并生成 `report.md`。
