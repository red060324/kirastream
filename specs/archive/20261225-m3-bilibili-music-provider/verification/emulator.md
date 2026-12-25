# M3 Android 16 AVD 实测记录（V-10.a / S-10）

- **设备**：本地 Android 16 模拟器 `medium_phone(AVD) - 16`（`emulator-5554`）
- **分支 / 基线**：`feat/m3-pipepipe-music-provider`（基于 `origin/main` `bdd9d492`）

## 1. 确定性 Media3 ExoPlayer fMP4 + 302 + 本地 `.m4a` 连接测试

- **命令**：
  ```bash
  cd apps/android && export ANDROID_HOME=$HOME/Library/Android/sdk && \
  gradle :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=io.github.red060324.kirastream.data.music.M3BilibiliFmp4PlaybackTest
  ```
- **夹具**：
  - `apps/android/app/src/androidTest/assets/sample_bili_fmp4.m4s`（20,904 B，4.06 s，CoreAudio 编码真实 AAC-LC `mp4a.40.2` 帧封装为标准 DASH fMP4：`ftyp[iso5/dash]` + `moov[mvex/trex]` + `sidx` + 4x `moof/mdat`）
  - `apps/android/app/src/androidTest/assets/sample_bili_offline.m4a`（22,491 B，标准本地 `.m4a`）
- **实测链路**：
  1. 真实 `ExoPlayer` + `KiraMusicService.buildMediaSource` + `MusicStreamCache` 经本地回环 `127.0.0.1` HTTP `302 Found`（强制校验 `Referer: https://www.bilibili.com/` 与 `User-Agent`，边缘返回 `206 Partial Content` + `Content-Type: video/mp4` + 强 `ETag: "bili-fmp4-v1"`）加载 `sample_bili_fmp4.m4s`；
  2. 断言达到 `Player.STATE_READY`、`player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) == true`、`duration > 0`；播放 600ms 后断言 `currentPosition > 0`；执行 `seekTo(2000L)` 后再次达到 `Player.STATE_READY` 且 `currentPosition` 落于 `[1500, 3800]` 窗口；`redirectCount >= 1`、`edgeCount >= 1`、`rejectedRefererCount == 0`；
  3. 切换 `KiraMusicService.buildMediaSource(..., isOfflineLocalFile = true)` 播放本地 `.m4a`，断言达到 `Player.STATE_READY`、`C.TRACK_TYPE_AUDIO` 选中、`duration > 0`；
  4. 全程 `PlaybackException` 计数严格为 `0`。
- **结果**：`PASS`（`tests="1" failures="0" errors="0" skipped="0" time="0.989s"`，`BUILD SUCCESSFUL`）。

## 2. `app-debug.apk` 安装与 0 LX 脚本冷启冒烟

- **命令**：
  ```bash
  adb install -r apps/android/app/build/outputs/apk/debug/app-debug.apk
  adb logcat -c
  adb shell pm clear io.github.red060324.kirastream
  adb shell am start -W -n io.github.red060324.kirastream/.MainActivity
  adb logcat -d -s AndroidRuntime:E ExoPlayerImplInternal:E
  ```
- **实测输出**：
  - 安装成功（`Success`）、清数据成功（`Success`）；
  - 冷启动完成：`LaunchState: COLD`、`Status: ok`、`TotalTime: 1073ms`、进程存活（`PID=4839`）；
  - `uiautomator dump` 正常渲染首启引导页；
  - `AndroidRuntime:E` 与 `ExoPlayerImplInternal:E` 均严格为 **0 条**；
  - 线上 B 站匿名接口与实时风控表现已在调研实测证据 [evidence/m3-source-probe.txt](../evidence/m3-source-probe.txt) 单列记录，与确定性 AVD 验证严格分层。
