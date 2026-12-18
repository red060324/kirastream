# Tasks: 播放页 UI 重构、全画面画中画（PiP）与时间表顶栏精简（v1.5.10）

> 实施分支：`feat/player-ui-and-pip-redesign`

## 1. 播放页 UI 重构与自定义播控栏

- [x] `[PRE_MERGE]` **T1.1**: 重构 `PlayerScreen.kt` 顶栏（仅保留返回、标题/集数、画中画与 `⋮` 菜单；将 `+85s` 改名「跳过片头 (85s)」收进 `⋮` 菜单）
- [x] `[PRE_MERGE]` **T1.2**: 关闭 `PlayerView.useController`，实现轻量 Compose 叠加播控栏（缓冲态隐藏中央播控零重影、点击显隐 + 3.5s 自动隐藏、进度条拖拽、倍速、弹幕开关、下一集、右下角全屏）
- [x] `[PRE_MERGE]` **T1.3**: 重构下方内容区为纯净 3 等分 `PrimaryTabRow`（选集 / 弹幕 / 一起看）+ 紧凑线路下拉 `DropdownMenu` + 4 列 `8dp` 微圆角浅底选集方格

## 2. 全画面画中画（PiP）与时间表顶栏清理

- [x] `[PRE_MERGE]` **T2.1**: 在 `PlayerScreen.kt` 接入 `ComponentActivity.addOnPictureInPictureModeChangedListener`（进 PiP 自动全画面铺满、隐藏顶栏/面板/控栏）、`PictureInPictureParams` 原生播放/暂停 `RemoteAction` 与 `BackHandler(enabled = isFullscreen)` 横屏返回先退全屏
- [x] `[PRE_MERGE]` **T2.2**: 移除 `CalendarScreen.kt` 右上角多余的刷新图标按钮

## 3. 版本号与全仓门禁验证

- [x] `[PRE_MERGE]` **T3.1**: 升级 `apps/android/app/build.gradle.kts` 至 `1.5.10`（`versionCode = 160`），跑通 `make pre-merge` 与 `gradle :app:testDebugUnitTest --no-daemon`
