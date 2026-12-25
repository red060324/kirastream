# 验证计划

测试环境：本地 Android JVM（JUnit4 + Robolectric SDK 34 + Compose UI Test + `mainClock` 虚拟时钟）与 Gradle `:app:testDebugUnitTest` / `:app:assembleDebug` / `:app:assembleRelease` 双构建，及 `make pre-merge` 全量门禁。测试完成后不修改持久数据。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|Compose UI 测试|全屏播放页封面态，使用固定宽度屏幕坐标点击上部舞台边缘留白（封面 `0.82f` 正方形之外）与封面中心|两次点击分别触发进入歌词视图（`music_lyrics_view` 显示），点留白不再无响应|必测|
|V-1.b|S-1|Compose UI 测试|封面态分别点击 `music_player_back`、`music_player_quality_pill`、`music_player_more`、`music_player_fav_btn`、`music_player_play_pause`|各按钮均触发原功能且不会误切入歌词视图|必测|
|V-2.a|S-2|Compose UI 测试|30 行同步歌词，`positionMs` 处于第 18 行，由封面态切换 `showLyrics = true`（`mainClock.autoAdvance = false` 首帧检查）|首帧完成组合后列表直接定位在第 18 行附近且第 18 行可见（无从第 0 行开始滚动动画）|必测|
|V-2.b|S-2|Compose UI 测试|歌词态下 `positionMs` 由第 18 行推进到第 19 行，再切为另一份 `LyricsDocument`（第 0 行）|推进时当前行高亮切换并跟随；换曲后立即归位展示新曲第 0 行|必测|
|V-3.a|S-3|Compose UI 测试|同步歌词静置态，分别点击 `lyrics_line_1` 文字行与 `music_lyrics_view` 空白区|两次均触发 `onToggleBackToCover` 且 `onSeekTo` 调用计数严格为 `0`|必测|
|V-4.a|S-4|纯单测 + Compose UI 测试|同步歌词视图执行真实 `performTouchInput { swipeUp(...) }` 进入定位态|弹出 `lyrics_scrub_bar`，左侧 `lyrics_scrub_time_btn` 显示中心对准句的 `mm:ss` 格式时间，右侧 `lyrics_scrub_play_btn` 可见|必测|
|V-4.b|S-4|Compose UI 测试|定位态下分别点击 `lyrics_scrub_time_btn`、`lyrics_scrub_play_btn`、定位框主体及可见 `lyrics_line_*`（含当前处于暂停态的播放页联调）|均回调精确目标 `timeMs`、在暂停态同步调用 `resume()` 起播，并立即隐藏 `lyrics_scrub_bar` 退出定位态|必测|
|V-5.a|S-5|Compose UI 测试 + 虚拟时钟|1) 未手动拖动时推进 `positionMs` 触发自动滚行；2) 手动滑动进入定位态后松手，用 `mainClock.advanceTimeBy` 分别推进 `2800 ms` 与 `3200 ms`|1) 自动滚行全程 `lyrics_scrub_bar` 不存在；2) `2800 ms` 时定位框仍在，超过 `3000 ms` 自动消失并恢复跟随|必测|
|V-5.b|S-5|纯单测 + Compose UI 测试|纯单测验证首行/末行/空列表中心索引计算与半屏留白；UI 测加载中/暂无歌词/纯音乐/纯文本态点击|首末行均能命中中心索引且空列表安全返 `-1`；非同步态点击仍回封面且绝不显示 `lyrics_scrub_bar`|必测|
|V-6.a|S-6|回归单测 + 双构建 + `make pre-merge`|运行 `MusicUiAndShellIntegrationTest`、`M25MusicUiAndDebounceTest`、Android `:app:testDebugUnitTest`、Debug/Release 构建与 `make pre-merge`|全部回归单测、R8 Release 构建与 5 项合入门禁全绿，双语歌词与既有播控零退化|必测|

## 实测结果

Digest: 387a6ccc0b8270ab2b819bb6a79e45564cc6625022c06ac7d8786c4955368ac9

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Android JVM (Robolectric SDK 34)|全屏播放页封面态点击上部舞台左上/右下外缘留白（`Offset(6f, 8f)` 与 `Offset(width-6f, height-8f)`）|均立即切入歌词视图（`music_lyrics_view` 显示），点封面外留白不再无响应|`MusicPlayerLyricsUxTest.musicPlayerScreen_coverStageOuterMarginTogglesLyrics_andScrubResumesPausedPlayback`|PASS|
|V-1.b|Android JVM (Robolectric SDK 34)|封面态点击 `music_player_back` 及既有全屏顶栏/底栏回归用例|返回按钮正常触发回调且未误切歌词，顶栏/底栏按钮保持独立交互|`MusicPlayerLyricsUxTest` + `M25MusicUiAndDebounceTest`|PASS|
|V-2.a|Android JVM (Robolectric SDK 34 + `mainClock`)|30 行同步歌词，`positionMs = 91_000L`（第 18 行），由封面点击切入歌词|首帧 `lyrics_line_18` 立即显示、`lyrics_line_0` 不在视口、`lyrics_scrub_bar` 不存在（零从顶滑落）|`MusicPlayerLyricsUxTest.lyricsView_entersDirectlyAtCurrentProgress_followsAdvance_andResetsOnTrackChange`|PASS|
|V-2.b|Android JVM (Robolectric SDK 34 + `mainClock`)|进度推进至 `96_000L`（第 19 行），再切新曲 `SongB`（`0L`）|第 19 行平滑跟随且无定位框；经 `key(syncedLyrics)` 隔离切新曲后 `SongB #0` 立即居中显示|`MusicPlayerLyricsUxTest.lyricsView_entersDirectlyAtCurrentProgress_followsAdvance_andResetsOnTrackChange`|PASS|
|V-3.a|Android JVM (Robolectric SDK 34)|静置态分别点击 `lyrics_line_2`（及 `lyrics_line_1`）文字行与顶部空白区|均触发 `onToggleBackToCover`，`onSeekTo` 计数严格为 `0`|`MusicPlayerLyricsUxTest.lyricsView_idleTapOnTextOrBlankArea_returnsToCoverWithoutSeeking` + `MusicUiAndShellIntegrationTest.lyricsViewTapSeek_andAddToPlaylistSheetExcludesReadOnly`|PASS|
|V-4.a|Android JVM (JUnit4 + Robolectric SDK 34)|对 `lyrics_list` 执行真实 `swipeUp()`|立即显示居中高亮定位框 `lyrics_scrub_bar`、左侧 `lyrics_scrub_time_btn`（`mm:ss`）与右侧 `lyrics_scrub_play_btn`|`LyricsScrubPolicyTest` + `MusicPlayerLyricsUxTest.lyricsView_userDragOpensNetEaseScrubBar_tapsSeek_andIdleAutoDismissesAt3s`|PASS|
|V-4.b|Android JVM (Robolectric SDK 34)|定位态下分别点击 `lyrics_scrub_time_btn`、`lyrics_scrub_play_btn` 与 `lyrics_line_1`（含暂停态全屏页联调）|均回调目标 `timeMs` 并立即隐藏 `lyrics_scrub_bar`；暂停态全屏页点击右侧播放按钮同步触发 `backend.setPlayWhenReady(true)` 起播|`MusicPlayerLyricsUxTest` + `MusicUiAndShellIntegrationTest.lyricsViewTapSeek_andAddToPlaylistSheetExcludesReadOnly`|PASS|
|V-5.a|Android JVM (Robolectric SDK 34 + `mainClock`)|1) 未拖拽推进 `positionMs`；2) 拖拽松手后用虚拟时钟推进 `<3s` 与 `>3s`|1) 自动滚行全程 `lyrics_scrub_bar` 不存在；2) 静止未满 3 秒定位框保留，超过 3 秒自动消失|`MusicPlayerLyricsUxTest.lyricsView_userDragOpensNetEaseScrubBar_tapsSeek_andIdleAutoDismissesAt3s`|PASS|
|V-5.b|Android JVM (JUnit4 + Robolectric SDK 34)|首行/末行/空列表中心行算法与加载中/暂无歌词/纯音乐/纯文本态点击|首末行均准确命中且空列表返 `-1`；4 种非同步态点击均返回封面且绝不显示 `lyrics_scrub_bar`|`LyricsScrubPolicyTest` + `MusicPlayerLyricsUxTest.lyricsView_nonSyncedStates_returnToCoverOnTapWithoutScrubBar`|PASS|
|V-6.a|Android JVM + Debug/Release + `make pre-merge`|`check_kmp_boundaries.sh`、129 项 `:app:testDebugUnitTest`、Debug/Release 双构建与 `make pre-merge`|129/129 单测全绿（无失败）、KMP 边界通过、R8 Release 构建与 5 项合入门禁全绿|`gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` + `make pre-merge`|PASS|

说明：按用户确认采用本地 JVM / Robolectric + Compose UI 虚拟时钟与 Debug/Release 双构建验证（未连接物理真机录屏）；所有 10 项必测均已实测通过。
