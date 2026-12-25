# 范围与交付物

- [x] [PRE_MERGE] T-1 AC-1 在 `apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/` 新增纯函数策略 `LyricsScrubPolicy`（计算视口中心最接近歌词行、动态半屏留白高度、以及同步跳转后的自动定位态收敛规则）并编写 JVM 单元测试 `LyricsScrubPolicyTest`。
- [x] [PRE_MERGE] T-2 AC-1 升级 `MusicLyricsView.kt` 与 `MusicPlayerScreen.kt`：封面态将无涟漪点击覆盖至整个上部舞台（避开顶栏、定时胶囊与底栏控件）；歌词态使用按 `lyrics` 键控的 `LazyListState(initialFirstVisibleItemIndex = ...)` + 动态半屏留白实现首帧零动画居中定位；区分静置态（点歌词/空白均回封面）与真实 `DragInteraction` 触发的网易云式定位态（正中圆角高亮框：左 `mm:ss` 时间、右 `▶` 按钮，点击左/右/框/歌词行跳转并暂停态同步 `resume()`，松手 3 秒自动收起归位）。
- [x] [PRE_MERGE] T-3 AC-1 更新 `MusicUiAndShellIntegrationTest.kt` 并补齐 `MusicPlayerLyricsUxTest.kt` 覆盖 `V-1.a` 至 `V-6.a`（含虚拟时钟 3 秒自动收起与程序滚动不误触发定位框验证），执行 Android JVM 全量单测、Debug/Release 双构建与 `make pre-merge` 全量门禁。
