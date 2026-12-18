# Spec: 播放页 UI 重构、全画面画中画（PiP）与时间表顶栏精简（v1.5.10）

- **Spec ID**: `20261218-player-ui-and-pip-redesign`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

解决真机实测暴露的播放页杂乱、画中画（PiP）被顶栏占去一半、以及时间表顶部多余刷新按钮 3 类体验问题（纯 Android 端改造，不改后端与接口契约）：

1. **播放页 UI 对标 Kazumi / B站重构**：
   - **极简顶栏**：仅保留「返回 + 番剧标题/集数 + 画中画 + `⋮` 更多菜单」；原 `+85s` 改名为 **「跳过片头 (85s)」** 收进 `⋮` 菜单，不再占顶栏。
   - **自定义轻量视频控栏（替换 Media3 默认控栏）**：彻底消除「缓冲圈与暂停按钮重影打架」以及无效的灰色 `|◀`/`▶|` 与重复齿轮；缓冲态仅显示居中转圈与实时网速；点击视频画面浮出/收起控栏（3.5 秒自动隐藏），包含居中播放/暂停、底部可拖拽进度条（同步 Watch Party）、时间、倍速切换、弹幕开关、下一集、右下角全屏按钮。
   - **纯净 3 等分导航 Tab**：使用 Material 3 `PrimaryTabRow` 仅放 **`选集` | `弹幕` | `一起看`**（去掉误导的 `弹幕 (1)`，仅在已加入房间时于「一起看」旁展示在线人数或重连状态），不混入播放器开关、不折行。
   - **紧凑线路下拉 + 4 列微圆角选集方格**：多线路改为单行右侧紧凑下拉按钮 `线路 1 ▾`（点击弹出 `DropdownMenu`）；选集按钮由药丸描边框改为 4 列 `RoundedCornerShape(8.dp)` 浅底小方格，当前集主题色高亮。
2. **全画面画中画（PiP）体验重构**（遵循 Android 官方 PiP 最佳实践）：
   - 通过 `ComponentActivity.addOnPictureInPictureModeChangedListener` 实时响应 `isInPipMode`；
   - 进入 PiP 后自动隐藏顶栏、隐藏下方 Tab/选集面板、隐藏视频叠加控栏，视频区域 `fillMaxSize()` **100% 铺满小窗**（彻底消除半截白色顶栏与巨型播放按钮）；
   - 通过 `PictureInPictureParams.Builder` 注入系统原生 `RemoteAction`（播放/暂停按钮，经本地 `BroadcastReceiver` 直接驱动 ExoPlayer 播放/暂停），并配置 `16:9` 比例与 Android 12+ `setSeamlessResizeEnabled(true)`。
3. **全屏横屏返回拦截**：接入 `BackHandler(enabled = isFullscreen)`，横屏全屏播放时按系统返回键/侧滑返回先退出全屏回到竖屏播放页，不再直接退出到番剧详情页。
4. **时间表顶栏去重**：移除 `CalendarScreen.kt` 右上角已被下拉刷新替代的多余刷新图标按钮。

## 2. 非目标 (Non-Goals)

- **不修改 Go 后端（`services/api`）任何接口或协议**。
- **不改变既有播放器内核（ExoPlayer / HLS 4 路预取 / MP4 3 路 Range 预读 / 弹幕渲染 / 一起看同步状态机）逻辑**。
- **不引入新的第三方 UI 库**（完全基于现有 Compose Material 3）。

## 3. 代码证据分类与设计方案 (Code-Grounded Design)

### 3.1 受影响真实文件
- `apps/android/.../ui/player/PlayerScreen.kt`：
  - 关闭 `PlayerView.useController = false`，使用纯 Compose 轻量播控叠加层（支持点击显隐、3.5s 自动隐藏、手势亮度/音量/进度滑动兼容、缓冲态隐藏中央播放按钮）。
  - 顶栏精简为 `← 标题/副标题` + `画中画` + `⋮`（内含「跳过片头 (85s)」与「重搜/重试当前集」）。
  - 下方区域重构为 `PrimaryTabRow`（选集 / 弹幕 / 一起看）+ 紧凑线路 `DropdownMenu` + 4 列 `8dp` 微圆角选集方格。
  - 接入 `addOnPictureInPictureModeChangedListener`、`BroadcastReceiver`（响应 PiP 播放/暂停 `RemoteAction`）与 `setPictureInPictureParams`。
- `apps/android/.../ui/calendar/CalendarScreen.kt`：移除顶部多余的 `Icons.Default.Refresh` `IconButton`。
- `apps/android/app/build.gradle.kts`：升级至 `versionCode = 160`、`versionName = "1.5.10"`。

### 3.2 异常与降级路径
- **不支持 PiP 的老旧/定制 ROM 设备**：`enterPictureInPictureMode` 保持 `runCatching` 保护，失败时不崩溃。
- **PiP `BroadcastReceiver` 生命周期**：绑定 `DisposableEffect`，在 `onDispose` 中 `unregisterReceiver` 与移除 `OnPictureInPictureModeChangedListener`，防止内存泄漏；Android 13+ 注册接收器显式传入 `Context.RECEIVER_NOT_EXPORTED`。
- **自定义控栏进度条拖拽**：拖拽中本地更新预览位置，松手时执行 `exoPlayer.seekTo(targetMs)`（自动触发既有的 `onPositionDiscontinuity(DISCONTINUITY_REASON_SEEK)` 同步全房）。

### 3.3 架构不变量核对
- **跨端契约一致**：纯 Android 端 UI 与生命周期优化，零跨端契约变更。
- **资源生命周期**：`OnPictureInPictureModeChangedListener` 与 `BroadcastReceiver` 均在 `DisposableEffect.onDispose` 确定性注销；控栏自动隐藏协程随状态自动重启与取消。
- **合规纯净**：零第三方违规 URL 或依赖。

## 4. 验收标准 (Acceptance Criteria)

- **AC-1（播放页极简顶栏与菜单收拢）**：非全屏且非 PiP 模式下，顶部栏仅含返回键、标题/副标题、画中画按钮与 `⋮` 菜单；`⋮` 菜单包含「跳过片头 (85s)」，顶栏不再出现 `+85s`、下一集与全屏按钮。
- **AC-2（无重影自定义播控栏）**：`PlayerView.useController == false`；缓冲中（`isBuffering || isSniffing`）仅展示居中转圈与网速，不与中央播放/暂停按钮重叠；点击视频画面可切换控栏显隐，控栏底部包含进度条、时间、倍速、弹幕开关、下一集与全屏按钮。
- **AC-3（纯净 Tab + 紧凑线路下拉 + 4 列选集方格）**：下方采用 3 等分 `PrimaryTabRow`（`选集` / `弹幕` / `一起看`），无 `弹幕 (1)` 误导数字、不混入开关；多线路通过紧凑下拉 `线路 X ▾` 切换；选集采用 4 列 `8dp` 微圆角浅底方格。
- **AC-4（全画面 PiP 与系统播控动作）**：当 `isInPipMode == true` 时，顶栏、下方 Tab 面板与自定义视频控栏全部隐藏，视频区域 `fillMaxSize()` 铺满整个画中画窗口；`PictureInPictureParams` 包含原生播放/暂停 `RemoteAction`，退出页面时注销监听器与广播接收器。
- **AC-5（全屏横屏返回先退全屏）**：在 `isFullscreen == true` 时触发系统返回（`BackHandler`），仅调用 `toggleFullscreen()` 退出全屏回到竖屏播放页，不触发 `onBack()` 离开播放页。
- **AC-6（时间表顶栏去重与全仓门禁）**：`CalendarScreen.kt` 移除顶部多余刷新按钮；`make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon` 全部通过，Android 版本升至 `1.5.10`（`versionCode = 160`）。
