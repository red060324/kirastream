# Test Plan: 播放页 UI 重构、全画面画中画（PiP）与时间表顶栏精简（v1.5.10）

## 1. 验收标准与测试用例映射 (AC ↔ Test Case Matrix)

| AC 编号 | 测试类型 | 测试文件 / 验证方式 | 预期断言 |
| :--- | :--- | :--- | :--- |
| **AC-1** | 编译 + UI 核查 | `PlayerScreen.kt` 静态审查 + Gradle 编译 | 顶栏仅保留返回、标题/副标题、画中画、`⋮` 菜单，「跳过片头 (85s)」位于 `DropdownMenu` 内 |
| **AC-2** | 编译 + UI 核查 | `PlayerScreen.kt` 静态审查 + Gradle 编译 | `useController = false`；缓冲态不渲染中央播放/暂停按钮；控栏包含 Slider、倍速、弹幕开关、下一集与全屏 |
| **AC-3** | 编译 + UI 核查 | `PlayerScreen.kt` 静态审查 + Gradle 编译 | `PrimaryTabRow` 仅含选集/弹幕/一起看；线路使用 `DropdownMenu`；选集使用 `GridCells.Fixed(4)` + `RoundedCornerShape(8.dp)` |
| **AC-4** | 编译 + 生命周期核查 | `PlayerScreen.kt` 静态审查 + Gradle 编译 | `isInPipMode` 为 true 时隐藏顶栏、下方内容区与控栏，视频 `fillMaxSize()`；`DisposableEffect.onDispose` 注销 PiP 监听与 `BroadcastReceiver` |
| **AC-5** | 编译 + UI 核查 | `PlayerScreen.kt` 静态审查 + Gradle 编译 | `BackHandler(enabled = isFullscreen) { toggleFullscreen() }` 拦截全屏返回 |
| **AC-6** | 全仓门禁 | `make pre-merge` + `gradle :app:testDebugUnitTest --no-daemon` | `CalendarScreen.kt` 无多余刷新按钮；Go / TS / Android 单测与合规扫描全部退出码 `0` |

## 2. 预期跳过项说明 (Expected Skips)

- 无预期跳过项。真机画中画全画面缩放、系统小窗播控按钮与竖/横屏控栏手感将在 `v1.5.10` 发布后由用户实测验收。

## 本地验收记录

- 全仓 make pre-merge 通过。Android JVM 单测 48 项通过，Debug 构建成功。
- 使用独立包名和本地无声视频，在 Android 模拟器验证了进度条拖动、菜单、线路切换、选集、横屏返回、画中画纯视频和系统暂停动作。
- 未在实体手机、多设备同步房间或真实弱网环境复测。
