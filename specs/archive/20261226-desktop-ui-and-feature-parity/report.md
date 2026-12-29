# macOS 桌面端 Phase 2A 交付记录

Digest: 0f802813a8bb0eaa145b1141c9f11e44dd553777ad8714a11c1d921291faaee1

## 验收环境与边界

- 2026-12-27 至 28 日，Apple M3 Pro，36 GiB，macOS 26.6.2 arm64，Gradle 8.10.2，OpenJDK 17.0.21.1，打包用 Eclipse Temurin 17.0.21.1，Kotlin 2.1.0。验证时使用隔离目录、合成媒体、回环 HTTP/HTTPS 服务与 Ktor 夹具。
- 获批草稿以 `75c9264` 为基线。实施前先快进至 `3f13389`，包含已合入的 #75、#76 与 #77。初次验收前快进至 `c4098a8`，同步 #81 的 Windows MSI 校验、#82 的 CI 拆分和 #83 的 M4 指标。归档前快进至 `5fbfa85`，包含 #80 的 iOS 进度同步及 #84 的音乐离线恢复，重新编译、测试和打包。同步前后 6 项行为、23 个场景的提案及批准摘要一致。保留新版音乐偏好键、Windows 适配及安装包校验，以及已移除的 Electron 目录状态。本次变更没有更改 API、数据库结构或其他端的产品范围。
- 下表的 `Desktop…Test` 均位于 `apps/android/desktop-shared/src/test/kotlin/io/github/red060324/kirastream/desktop/shared/`，`MacOs…Test` 位于 `apps/android/desktop-macos/src/test/kotlin/io/github/red060324/kirastream/desktop/macos/`。原 Phase 1 测试名沿用当时的编号，映射以本表为准。Gradle 实测明细在各模块 `build/test-results/<任务>/TEST-*.xml`。

## 必测结果

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|Compose Desktop，1280×800 和窄窗|7 套配色，明暗、纯黑与重启，Cmd+F、输入、组合文字、焦点交接与关闭弹窗|主题值与绘制像素一致，纯黑背景为黑色，重启保留琥珀橙和暗色。番剧及音乐搜索路由按预期聚焦，其他页面不误跳转，编辑和输入法组合态的空格不切换播放|DesktopPresentationTest，图 17、18、24|PASS|
|V-1.b|Compose 和容器，5 个目录适配器及 Bilibili 搜索|切换 7 天、搜索及清除、详情和播放，发现、榜单、分页搜索、歌单及离线，切换和复位 API|按本地日期选中，3∶4 海报、零排名隐藏，直链和本地规则入口可用。发现、榜单与搜索分页去重，B 站无脚本播放且隐藏空源横幅，全屏返回保留状态。三类歌单、详情往返后的数量与卡片、下载控件、API 热重载、跨域封面回退及延后项断言通过|DesktopAnimeCalendarTest，DesktopCatalogTest，DesktopLibraryTest，DesktopUiAndControllerTest，DesktopArtworkTest|PASS|
|V-2.a|Compose 720×700，Temurin 17 实窗和模拟不支持环境|收窄窗口、全屏进退、只读歌单写入及刷新、分域离线管理|紧凑栏 76 dp，原生全屏和回落均无额外上边距。只读写操作受限，失败或空刷新保留快照，删除不伤收藏和离线，只有具备引擎的域开放管理|DesktopPresentationTest，DesktopCatalogTest，DesktopLibraryTest，MacOsShellConfigurationTest，图 20–27|PASS|
|V-3.a|Compose 虚拟时钟与媒体会话|空闲、暂停、120 ms 与 500 ms 的解析和缓冲，独占视频、展开、关闭|快加载没有延后闪烁，持续加载 300 ms 后显示进度。前景视频暂停音乐并隐藏底栏，关闭清空队列和媒体会话|DesktopPlayerPresentationTest，DesktopUiAndControllerTest|PASS|
|V-4.a|Ktor MockEngine，Compose，规则引擎|旧搜索晚于新搜索返回、单源 500、目录超时含敏感参数、畸形规则及脚本、私网、WebView 规则及非法服务地址|新代际覆盖旧结果，单源重试不影响其余源。目录错误不显示原始地址，重试 1 次恢复。错误输入保留原配置和连接，需要 WebView 的规则有明确提示|DesktopCatalogTest，DesktopAnimeCalendarTest，DesktopUiAndControllerTest，DesktopMusicSourceTest|PASS|
|V-5.a|Skia 画布和自签回环 HTTPS|异比例和零尺寸帧，跨主机 302 与回跳|画面居中且比例误差小于 1 px，边缘黑色，帧中心颜色正确。HTTPS 跨主机及回跳仅携带允许的上游业务头|DesktopVideoCanvasTest，DesktopRedirectTest，图 06|PASS|
|V-5.b|控制器、真实回环代理、可控播放器、临时数据库|队列插播、随机和单曲循环、定时、HTTP 200 返回错误页、过期、切质、显式换源、替播及恢复|插播去重，后插先播，删项校准，曲终定时优先于重播。假 200 转 502 并顺延，403 仅刷新一次，42 秒保位切质，失败保留旧流。同曲同音质手动切 A→B→A 只访问各源一次，脚本更新重新取流。替播收藏和加入歌单归原曲，阻止跨源下载。持久化清除敏感信息，重启暂停且首次起播使用断点|DesktopMusicPlaybackTest，DesktopPlayerPresentationTest，DesktopRapidPlaybackTest，DesktopPersistenceTest|PASS|
|V-5.c|macOS 真 libmpv 0.36.0，回环分段服务|同实例从 1000 ms 和 0 ms 起播，替换、停止、自然播完、上游断供和 Range|非零起播达到 800 ms 以上，下一次从零播放。旧 EOF 不触发连跳，缓存暂停及缓冲末端可观测，完整 206 再播只请求上游 1 次，探测和中段请求不写全量缓存|MacOsNativeAndPlaybackTest 中起播、缓存和断供三项，首日探针见下文|PASS|
|V-6.a|NIO 代理、HTTP 和本地 TLS 链|令牌、伪造 ID、私网及符号链接、HLS、Range、分片 BOM、半关闭、慢读及中断|HEAD 保留完整长度且无响应体，403、416 和拒绝路径正确。伪装成成功响应的错误页面在发送响应头前被拦截且未写缓存。合法音频前缀原样回吐，非零偏移和缓存回读内容一致。番剧不套用音频守卫，HTTPS 降级没有明文请求，跨主机头剥离在派生地址持续生效，两个被中止的请求均释放上游写入端，背压有界。旧曲解析晚于新曲返回时只启动新曲。3 轮真实音视频播放期间均有离线分片挂起，每轮 3 秒内完成退出，无残留作业|DesktopLocalMediaProxyTest，DesktopRedirectTest，DesktopUiAndControllerTest，MacOsNativeAndPlaybackTest 的 V-6b|PASS|
|V-7.a|macOS 原生双实例与媒体桥|代理播放 MP4、ASS MKV、WAV、OGG、HLS，倍速、焦点、快捷键|格式、字幕、拖动、音量、5 档倍速、全屏返回、菜单和远控互斥回归通过。直载音频端口时也可暂停和继续|MacOsNativeAndPlaybackTest，DesktopLocalMediaProxyTest|PASS|
|V-8.a|AppKit、Swift/JNI、libmpv|截断媒体、已附着与未附着线程、抛错回调、释放期间并发远控和重复销毁|损坏流显示可恢复错误，无原始地址、挂死、残留回调或重复分发。3 轮播放和离线并发退出后句柄计数归零|MacOsNativeAndPlaybackTest 的损坏文件、会话压力和并发退出测试|PASS|
|V-9.a|音乐控制器与代理|禁用自动顺延后选择不支持平台，另触发本地解码错误|不支持平台解析 0 次。无代理故障时 sourceError 为 false，不记录源失败或自动换源|DesktopMusicPlaybackTest|PASS|
|V-10.a|Skia、Coil 3、Compose、Bilibili 与 LRCLIB 夹具|红、蓝、纯白、亮黄及坏图，宽窄全屏，纯音乐、纯文本、双语歌词，拖动和编辑队列|55 个样本共 320 ms，最大采样边长 128 px，后台取色不写共享内存缓存，LRU 上限 32，高亮色遮罩后对比度至少 4.5∶1。无图回退，B 站歌词缓存可读。暂停时定位后继续播放，队列跳转、移除和清空正确|DesktopArtworkTest，DesktopCatalogTest，DesktopPlayerPresentationTest，DesktopRapidPlaybackTest，图 11、12、22、23、35|PASS|
|V-11.a|Compose 虚拟时钟和延迟 HTTP|程序滚动、手拖后空闲 3000 ms、跨平台替播、A→B→C 快切|程序更新没有定位框，手拖松开满 3 秒回归当前行。替播来源可见，延迟封面和歌词不能覆盖 C 曲结果|DesktopPlayerPresentationTest，DesktopRapidPlaybackTest|PASS|
|V-12.a|Ktor、SQLite、本地服务及 Compose|无脚本退出、302 和 Cookie、三路导入、仓库批量安装、旧数据、优先级、隔离测活、B 站及 LX 离线|未使用时沙盒保持惰性。长连接与导入客户端生命周期分开，重定向策略各自生效，无 Cookie 泄漏。进页未自动请求仓库，安装首个后批次继续完成，存量无来源隐藏更新，测活并发槽峰值 1。B 站文件为 m4a、Q320K、audio/mp4，离线直读不触发网络解析|DesktopMusicSourceTest，DesktopCatalogTest，DesktopMusicPlaybackTest，MacOsFilePickerAdapterTest|PASS|
|V-13.a|桌面容器、真实 QuickJS 核心测试|校验和缺失与篡改、镜像、非法地址及编码路径、2 MiB 加 1 字节、无限循环、双域异常中断|非法来源及超限文件均未写入。探测限流独立，主槽仍可解析。冷启动只把音乐遗留任务转为 PAUSED，清理音乐孤立分片，番剧行未改。磁盘分片为 4096 字节时，重启后按实际长度显示 25%，显式继续才发起请求|DesktopMusicSourceTest，DesktopPersistenceTest，DesktopLibraryTest，core-music 的 QuickJsCompatibilityAndProbeTest|PASS|
|V-14.a|真实存储、Compose、可控慢沙盒|离线文件缺失或截断，手动重下，更新 500 或非法脚本，删除取消和确认后马上切页|损坏文件不走在线解析，重下恢复。更新失败旧流继续，取消删除数据不变。确认后即使原卡已销毁，主源、元数据、沙盒与熔断清理仍完成|DesktopLibraryTest，DesktopCatalogTest，DesktopMusicSourceTest 的延迟驱逐回归|PASS|
|V-15.a|双域磁盘、设置页、真实 Coil 与回环 HTTP|两域各写 135 MiB，配额降至 128 MiB 并重开，封面 500 回退，临时清理后再写入|即时驱逐至不超过 128 MiB，重建后两域的实际流缓存配额均为 134217728 字节。设置页操作和跨重启均验证。音乐清理不影响番剧，歌词读写、封面重载及日志正常|DesktopPersistenceTest，DesktopPresentationTest，DesktopArtworkTest|PASS|
|V-16.a|阻塞写盘夹具和真实数据库|并发写入、EDT 连写 100 次、最终位置 130000 ms，退出后立即重开|独立写盘线程无交叉阻塞，调用方及时返回。最后设置和停播前位置保存，无临时文件残留，首次播放从断点开始|DesktopPersistenceTest，DesktopMusicPlaybackTest|PASS|
|V-17.a|原生 macOS 路径和双域存储|含空格的 Application Support 路径，断网播放和跨域清理|本地 URI 编码正确，离线直读无代理请求和流缓存新增，清理后两域可继续工作|MacOsNativeAndPlaybackTest，DesktopBoundaryAndStorageTest|PASS|
|V-18.a|分域缓存、双 ImageLoader|清理用户库、离线层、占用中的流文件及两域封面|受保护层抛 ProtectedStorageTierException，受占返回 PartialFailure。磁盘物理分离，共享内存上限为堆上限的 25% 和 256 MiB 两者较小值，清理后可重新加载|DesktopBoundaryAndStorageTest，DesktopArtworkTest|PASS|
|V-19.a|SQLite JDBC 与续传回环服务|冷启动二次重开、8 协程并发写入、关闭检查点、200 与 206 续传|单库 v1 外键和级联删除生效，更新通知有序，WAL 收敛，没有独立规则库，续传结果逐字节 SHA-256 一致|DesktopBoundaryAndStorageTest，DesktopUiAndControllerTest，DesktopAnimeOfflineAndMusicGuardTest|PASS|
|V-20.a|Gradle 8.10.2、Temurin、Python 和 actionlint|未传、空参数、HTTPS、非法协议、端口 67890、换行、损坏配置，设置覆盖与复位|按 AC-6 和 REV-32，空参数与未传均为 http://127.0.0.1:8080/，合法 HTTPS 补尾斜线，非空非法值构建失败。损坏配置运行时回落本机。应用包内 properties 正确，工作流参数经 env 与数组传递，未引入设计工具文件|MacOsShellConfigurationTest，DesktopUiAndControllerTest，test_platform_release.py，构建矩阵及包内资源|PASS|
|V-20.b|打包的 KiraStream.app，隔离 HOME、CFFIXED_USER_HOME 和 JVM user.home|回环目录和封面、合成 MP4 与 WAV、30 行双语测试文本、多套色板、宽窄窗口和原生全屏|首轮 34 张窗口原图核对通过，媒体等比、控件和文字可用，红绿灯区域无覆盖。原生全屏 0→1→0，标题占位 28→0→28 dp。合成 WAV 自然播完至 ENDED，正常退出。最终包新拍放送表并复核 6 张海报，另有 17 张离屏对照图逐像素一致。真实用户目录文件数和时间戳不变|下方实机验收摘要及本地截图清单|PASS|
|V-21.a|Gradle 8.10.2 和仓库标准门禁|CI 同版 Android、desktopTest、双架构 iOS klib、桌面套件、pre-merge、lifecycle 与 KMP 检查|Android Debug 单测 323 项、三核心桌面 138 项、桌面共享 51 项、macOS 14 项，共 526 项通过。两份 APK 和 8 份 klib 存在。桌面 stdlib 为 2.1.0，受保护端和契约无差异|各模块 JUnit XML、APK 与 klib 产物，下方命令及补充验证|PASS|
|V-22.a|Apple Silicon，Temurin 打包，挂载只读 DMG|直出和卷内应用的启动器、20 个动态库、声明、签名、镜像及隔离冷启|两套均为 arm64，2 个桥接库 minos 13.0，18 个媒体库不高于 13.0，含 @loader_path 且无开发机依赖。两套哈希一致，签名和镜像校验通过，诊断全部成功|下方原生包核验及 MacOsDiagnostics.kt|PASS|
|V-23.a|M3 Pro、Temurin 17、libmpv 0.36.0、Skia|854×480 非对齐色条、720p→1080p、120 帧动态样本、退出回收|110 帧实测 P50 12.118 ms，P95 15.813 ms，Max 24.620 ms。三列色条方向正确，蓝色与渐变通道、切分辨率均通过。RSS 增长 21.47 MiB，原生实例、渲染上下文与堆外缓冲余量均为 0|MacOsNativeAndPlaybackTest 的 V-12a 原生基准，详见性能复核|PASS|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|已批准的方案摘要为 `0f802813…`，调研、范围、产品、技术和测试的独立记录有效。6 项行为，23 个场景，27 条必测。原有 7 条无冲突场景逐字保留|PASS|
|合入任务|T-1 至 T-7 均已落地。首日实验、播放与缓存、队列、外观和路由、音乐及番剧、平台壳与构建、实机和打包均有实测|PASS|
|需求追踪|I-1 至 I-9 逐项映射 AC-1 至 AC-6，S-1 至 S-23 均有必测结果。没有开放的 Blocker 或 Major，审阅建议依批准边界处理|PASS|
|合规与资源|KMP 边界和生产扫描、受保护目录、重定向与头清理、慢盘、断连、独占音视频和退出检查通过。直出与卷内 20 个库逐个核对，未跟踪安装包、动态库、测试媒体或设计工具|PASS|
|验证执行|pre-merge、test-agent-check、test-lifecycle、actionlint、三核心、桌面共享、macOS、CI Android 及 iOS 双架构编译通过。隔离目录下两轮实机截图、只读卷冷启动及直出与挂载包各 51 项桌面测试均通过|PASS|

## 保护项及实测方法

- `make spec-diff` 对照 4 项修改和 2 项新增。原样保留 `playback.macos-media-and-controls` 的正常、失败，`playback.macos-domain-storage` 的正常、失败、边界，以及 `workflow.macos-packaging-and-verification` 的正常、边界，合计 7 条。导航正常与失败升级到 S-1、S-4，媒体边界升级到 S-6。合入时同时保留以上能力正文与场景。
- 首日实验在 Homebrew OpenJDK 和 Temurin 两个 17.0.21.1 环境将 `apple.awt.application.appearance` 设为 `system`。4 个根窗格属性生效后 AWT top inset 从 32 到 0，AppKit 的透明、标题隐藏、完整内容标记均为真。原生全屏 0→1→0 时 AWT 的 `fullScreenWindow` 仍未识别，故采用 AppKit 通知和可撤销的异步观测。无支持时保留标准标题栏。真实 AWT peer 用具体布尔值恢复，避免直接写回空值触发异常。
- 原生 libmpv 0.36.0 首请求实收 `Range: bytes=0-`。同实例 `start=+1.000` 然后 `start=none` 可从 1 秒恢复到 0。命令回执早于上一条目的结束事件，故将请求代际和播放条目编号一并核对。代理提前判断音乐媒体的类型和首段内容，番剧 HLS 继续沿原路径处理。
- 测试反例先行验证了两个容易误放行的问题。用延迟驱逐锁住删除过程，列表项卸载后立即切页，原实现超时。删除改由应用生命周期管理后，断言沙盒已驱逐、熔断已清、主源已重选。让目录服务报出含令牌的超时，原错误卡可检索到该令牌，统一传输错误提示后令牌不可见且可单次重试。
- `make test-quick`、`make test-agent-check`、`make test-lifecycle`、`make pre-merge`、`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`、`actionlint .github/workflows/release-macos.yml` 和 `git diff --check` 均通过。Go 竞态测试 6 个包有用例，`cmd/seeder`、`cmd/server`、`internal/domain` 及 `internal/pkg/singleflight` 输出 `no test files`，四者无本轮修改，不计入覆盖。Go 链接器出现 `LC_DYSYMTAB` 警告。Admin 两项 Vitest 通过。`test-agent-check` 运行 47 项，`test-lifecycle` 运行 111 项，均使用本地夹具，未执行线上发布。补跑 `make bench-go`，AC 过滤、混合检索、弹幕分桶查询分别为 2154、1025803、64735 ns/op 和 5、205、2 allocs/op。Go 结果仅作为回归参考。
- Gradle 8.10.2 在 `apps/android` 下执行三个核心的 `desktopTest`、`testDebugUnitTest` 及 `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`。桌面核心为 8 + 81 + 49，Android 为 8 + 81 + 40 + 194。三个核心及 `:shared-ios` 各执行 `compileKotlinIosArm64` 和 `compileKotlinIosSimulatorArm64`。另执行 `:desktop-shared:test :desktop-windows:test` 与单独的 `:desktop-macos:test`。
- `-PKIRASTREAM_API_URL` 用增量任务先后运行缺省、合法 HTTPS、空串、非法协议、含换行、非法端口和恢复缺省，后三个非法输入均退出非零，最终核对应用包 `kira-desktop-build.properties` 为 `apiBaseUrl=http://127.0.0.1:8080/`。发布工作流只透传仓库变量，既有用户设置优先。

## 安装包与实机画面

在 `apps/android` 用 Temurin 17 运行 `gradle -Pkirastream.desktopOnly=true :desktop-macos:packageDmg --no-daemon`。`-Pcompose.desktop.packaging.checkJdkVendor=false` 仅适用于 Phase 1 所述的本地 Homebrew JDK 跨厂商诊断。本轮打包和 `release-macos.yml` 都使用 Temurin，保留 JDK 厂商检查。Gradle 输出了 9.0 弃用提示，现有两处 JNA 数组转换仍有 Kotlin 警告。本地输出根目录为 `desktop-macos/build/compose/binaries/main/`，版本沿用项目默认的 `1.8.0`。

- `app/KiraStream.app` 的 JAR 内各类与本轮编译输出逐字节相符，含 579 个桌面共享类、47 个 macOS 类以及三个核心的 50、415、464 个类。内含 `kotlin-stdlib 2.1.0`。启动器和 20 个动态库经 `file`、`lipo -archs` 确认为 arm64，`LSMinimumSystemVersion=13.0`。`vtool` 显示两个 Swift/JNI 桥接库的最低系统版本为 13.0，18 个媒体库为 11.0。`otool -l`、`otool -L` 显示各库有 `@loader_path`，没有 Nix、Homebrew、`/usr/local` 或个人目录依赖。
- `dmg/KiraStream-1.8.0.dmg` 共 146007802 字节。SHA-256 为 `18086ea267cc092804ffe488b4c4fd2a193a6eef87f16fdec98bb8ef4accdced`，`hdiutil verify` 返回 CRC32 `F4D3A5EA`。只读挂载后重复核验，全部库与直出应用哈希一致，卷已卸载。相邻的 `KiraStream-1.8.0.dmg.sha256` 经 `shasum -a 256 -c` 核对成功。直出应用和卷内应用均通过 `codesign --verify --deep --strict`。`LGPL-2.1.txt`、`LGPL-3.0.txt`、`THIRD_PARTY_NOTICES.txt` 与仓库原件一致。
- 两次冷启动均清空 `DYLD_*`，使用独立目录和 `--diagnostics`。诊断均返回 `KIRA_DIAGNOSTICS_PASSED=true`，`BRIDGE_LOADED=true`，`BRIDGE_VERSION=1`，libmpv 0.36.0 与 FFmpeg 6.0 取自应用包内 `Contents/app/resources/libmpv`，`AVCODEC_LICENSE=LGPL version 3 or later`，`LGPL_COMPLIANT=true`，`QUICKJS_EVAL=42`，`SQLITE_USER_VERSION=1`，`SQLITE_FK_ON=true`，`GBK_CHARSET_OK=true`，`TLS_CONTEXT_OK=true`。
- 为避免开发目录掩盖打包遗漏，分别使用直出应用和只读卷内 `KiraStream.cfg` 所列的应用 JAR 加载生产类。另加载测试类及其测试依赖，逐个确认桌面与三核心代表类的加载位置。两轮均为 51 项通过、0 失败、0 跳过，包含源文件边界检查。重复运行未计入 526 项。

### 实机验收摘要

本地构建目录 `desktop-macos/build/reports/phase2a/index.html` 可按页面筛选原图，`screens.json` 记录文件名、尺寸和完整 SHA-256。浏览器实测 7 个筛选项、预览、键盘翻页和全部原图尺寸。截图仅使用合成封面、测试文本和本地媒体。以下为 `c4098a8` 基线上验收包的 34 张 Retina 2× 截图，分为 1280×800 窗口 19 张、720×700 窗口 6 张、660×580 窗口 8 张和 1512×949 全屏 1 张。摘要列取每行首张原图的 SHA-256 前 12 位。

|图号|实机核对结果|摘要|
|---|---|---|
|02、04、05、19|浅色及暗色的番剧海报保持 3∶4，周一及周日选择正确，宽窗展开详情可见分集与播放入口|`23d76f3b87af`|
|06|854×480 红绿蓝色条方向、通道和间距正确，画面等比居中，上下留黑，底部控制可操作|`7f132113f22c`|
|07、08、09、10|音乐发现、歌单预览、榜单与六源搜索的网格、列表和底部播放条均可用|`601004ada8f5`|
|11、12、35|宽屏双栏显示封面、逐行双语文本与当前行高亮。抽屉中当前曲可辨识，空歌词有提示|`8894aee0eedd`|
|13、14、15、16|音质、导入、推荐仓库和镜像可见，系统红心与自建歌单分开，离线空态有引导|`f0d925ad64fe`|
|17、18、24|浅色、紫罗兰暗色与琥珀橙纯黑背景均可辨识选中项、服务地址和双域存储控件|`3c6c7778811f`|
|20、21、22、23、25|窄窗图标栏释放横向空间，封面与歌词可切换，纯黑音乐首页仍显示底部播放控制|`09f42655824b`|
|26、27|原生全屏展开及恢复后无额外上边距，侧边栏和标题区没有覆盖红绿灯|`fd507117ed7f`|
|28、29、30、31、32、33、34、36|最小窗口可浏览、搜索、展开播放器和队列、打开音源、歌单与番剧详情。长页可滚动，标签可读|`082a1ab7c35c`|

实机运行期间隔离 `HOME`、`CFFIXED_USER_HOME` 和 `user.home`。首轮包在隔离目录内播放静音合成 WAV，依次观测到 `PLAYING` 与 `ENDED`。应用正常退出，测试服务已关闭。真实应用支持目录和缓存目录内条目分别保持 7 和 13，目录修改时间与子项最新修改时间均一致。

### 同步 `5fbfa85` 后的补验

- 直接运行最终应用的 `Contents/MacOS/KiraStream`。隔离目录中仅预置本地服务地址和主题，回环服务收到 1 次放送表请求和 6 次经 `/api/v1/img/` 的海报请求，请求头符合项目 User-Agent 要求。窗口为 1200×800，6 张合成海报和标题均可见，第一张隐藏零排名。2400×1600 窗口原图 SHA-256 为 `0aecd70ea625e8ce003a1265e7b04eb3b0fdbcf4d35be3ada8fbf086e9945214`。进程正常退出，真实应用目录统计未变。
- 初次补验将封面指定为回环 HTTP 地址，共享核心按约定把该地址升级为 HTTPS，页面显示回退图标。改用符合 Bangumi 路径规范的封面地址后，桌面拦截器将请求送到本地图片代理，以上 6 张图均成功加载。未改动生产端地址策略。
- 在相同数据下，用打包的生产类在 Compose 测试环境中离屏重绘 17 张图，歌词拖动使用虚拟时钟。画面覆盖窄窗下载暂停与完成、歌词、队列、发现、预览、榜单、搜索、三种主题、放送表、详情、歌单和收藏。对照组使用上一轮桌面共享 JAR 和同一套新版核心，逐像素比较差异均为 0。离屏图与实机窗口原图分开计数。补验图及尺寸、哈希见本地 `desktop-macos/build/reports/phase2a/verification.html` 和 `verification.json`。

## 归档前复测与修复

- 歌单导入、收藏、复刻、删除及返回的完整操作在原实现 25 轮中有 3 次超时。定位时数据库与页头已有 4 张歌单，返回的网格仍没有卡片。现在页头和网格使用同一次列表快照，首批数据到达前显示加载占位。修复后该操作连续 60 轮通过，最终打包的 JAR 再跑 25 轮均通过。新增的详情往返用例在最终包上复测 20 轮，每轮交替进入红心和自建歌单 8 次，返回后同时核对数量和两张卡片。
- 针对 #84 的队列恢复，建立含音乐与番剧两域 `QUEUED` 记录的数据库，音乐记录进度 128/16384，实际分片长 4096 字节。重开后界面显示 25%，未请求网络，点击继续才发出 `Range: bytes=4096-`。上游忽略 Range 返回 200 时，完整 96 KiB 内容正确替换分片，番剧行仍为 `QUEUED`。单独重复 12 轮均通过。
- 代理断连测试现直接等候两个上游写入端感知断连，验证连接释放。另对 HEAD 响应断言长度及空响应体。
- 并发构建时，`QuickJsCompatibilityAndProbeTest` 的第 749 行有一次未观察到第三个请求超时。前两次各延迟 170 ms，第三次在两段 20 ms 间隔后入队，超时为 280 ms，调度余量约 20 ms。保留原阈值及核心源码，单项复测、独立连续 10 轮及三核心桌面测试均通过。

- 同步主干后，桌面截断文件测试有一次在准备数据时触发 `NoSuchFileException`。用例直接写入 `tracks/`，绕过了正常下载入队时的目录创建，偶尔先于异步冷启动初始化执行。测试改为写入前等待 `ensureReconciled()`，仍需识别截断且播放器加载和在线解析次数均为零。用 50 个全新的临时目录连续执行 50 次均通过。
- 显式换源复现了同曲同音质缓存串用。用回环 HTTP 为两个脚本返回不同的测试字节，首先请求完整 `bytes=0-` 两次证明 A 已缓存。旧实现选 B 后仍读到 A。现在桌面 LX 缓存键同时区分脚本标识和版本，保留内置源原有缓存键。回归核对实际响应体、42 秒位置、主源不变和命中次数，A→B→A 共两次上游请求，A 原位升级后第三次取流。历史未分脚本的流缓存随配额自然淘汰，离线媒体不变。
- 720p 首帧和临近 EOF 的起播曾在同一轮原生复测失败。用应用同版 libmpv 逐帧记录 30 组 854×480→720p→1080p 切换，90 次加载中有 16 次报出新尺寸却仍画出上一条内容。16 次都没有 `MPV_RENDER_FRAME_INFO_PRESENT` 标记。依据 [mpv 0.36 渲染头文件](https://github.com/mpv-player/mpv/blob/v0.36.0/libmpv/render.h#L478-L540)，在渲染线程用 `mpv_render_context_get_info` 核对待渲染帧，回收查询缓冲。复测 90 次首帧颜色错误为 0。在 `c4098a8` 基线验收包中用打包的类与动态库再做 30 组切换，90 次首帧颜色全部正确。正式单测另在渲染回调中捕获 720p 和 1080p 第一帧的中心像素，避免 30 ms 轮询漏检瞬时旧帧。
- 实测连续 4 次替换短音频再暂停于 2 秒 WAV 的 1700 ms 位置，`ao=null` 默认设置下 180 轮中 44 轮未达到 1600 ms，部分停在约 1502 ms。缩小音频缓冲的对照仍有 20/100 轮异常。将共享音频播放器设为 [mpv 的 `gapless-audio=no`](https://github.com/mpv-player/mpv/blob/v0.36.0/DOCS/man/options.rst#L1879-L1902) 后，单独对照 100 轮和更新后的 180 轮均无偏差超限。代价是切曲可能有短暂停顿。正式测试保留 250 ms 内恢复播放和 550 ms 内无旧 EOF 断言，另加 90 ms 暂停位置稳定性检查，并连做 3 轮。自然 EOF 仍须到达。
- 旧版 V-6b 用例名包含下载，实际只启动了音视频。本轮用 `PendingMusicDownload.kt` 给 Bilibili 适配器提供本地响应，在写满 1024 字节分片后保持响应体挂起，确认数据库状态为 `DOWNLOADING` 后才开始退出计时。3 轮均在时限内完成，验证应用作业结束、回环端口关闭、数据库关闭、媒体句柄和原生缓冲清空。

## 性能复核

- 原有 `SW bgr0` 基准在本机负载不同时出现明显波动。调整前通过的一次 P50/P95/Max 为 13.709/14.612/16.494 ms，随后两次 P95 为 19.484 和 19.666 ms，均超过门槛。在其他编译和虚拟机同时高负载的早期运行还出现过 64.278 ms。保留全部时延门槛，采样回调仅计入确为 1920×1080 的帧，排除切换时可能迟到的低分辨率帧。
- 以相同的 120 帧 1920×1080 合成条纹测试源检查渲染线程，热点在 libswscale 从 NV12 转为 bgr0。调整线程优先级缺乏稳定收益。使用相同时间戳 1.000 s 的帧核对 RGB 通道，以默认 Lanczos 输出作数值参照。快速模式最大通道差 205，双线性 39，双三次 14。双三次平均绝对差为 0.1331，PSNR 为 51.185 dB。这是单份合成样本的对照，不能外推到每种内容。
- 第一版用双三次插值时，原生全套曾测得 110 帧 P50/P95/Max 为 11.950/12.699/13.530 ms。同步到 `c4098a8` 后并发负载下有一轮为 13.258/17.856/24.461 ms，超出 P95 门槛。再用同一应用的动态库和同一测试源交替运行，每次采 110 帧，单次格式转换的三轮 P95 在双三次下为 29.846、58.844、27.000 ms，改用 `bicublin` 后为 16.212、14.267、15.826 ms。二者测试时系统负载变化，以上仅用于选择插值方式，最终验收采用下方完整播放器测试。
- 最终使用 [mpv 0.36 的 `sws-scaler=bicublin`](https://github.com/mpv-player/mpv/blob/v0.36.0/video/sws_utils.c#L55-L69)。[FFmpeg 6.0 缩放器](https://github.com/FFmpeg/FFmpeg/blob/n6.0/doc/scaler.texi#L37-L39) 对亮度用双三次、色度用双线性。对照同一个 1.000 s 的样本帧，RGB 平均绝对差 0.2906，最大通道差 39，PSNR 43.983 dB。高对比彩色边缘可能稍软。保留 `hwdec=auto-copy`、原始分辨率、`SW bgr0`、Skia BGRA 和原有双缓冲。720p 检查蓝色通道，1080p 另取 8 个列点检查移动白条外的红色通道，防止有尺寸而无正确内容的帧误过关。在 `c4098a8` 基线上，14 项原生测试通过，110 帧 P50/P95/Max 为 7.860/11.039/14.633 ms，RSS 增长 8.17 MiB。
- 同步 `5fbfa85` 后的前两轮分别为 111 帧 9.295/16.074/80.260 ms、110 帧 12.190/12.930/27.607 ms，RSS 增长 23.70、22.56 MiB。归档前随打包重跑 14 项原生测试全部通过。110 帧 P50/P95/Max 为 12.118/15.813/24.620 ms，前后 RSS 为 277888/299872 KiB，增长 21.47 MiB。三轮均满足 P95 小于 16.6 ms 和 RSS 增长小于 32 MiB 的门槛，仍有少量长帧。

## 验证边界与回退

- 额外执行的 `:desktop-windows:test` 有 9 项在 macOS 上执行通过，2 项 WebView2 集成测试依赖 Windows 环境。Windows 原生播放效果、安装包和真实硬件媒体键不在本轮 macOS 实测范围。iOS 检查到 klib 编译，未在设备上运行。音源和目录使用回环服务、已有项目测试夹具与合成数据，不据此宣称外部音源实时在线。
- 额外运行了 CI 和本地验证手册未要求的 Android Release 单测。三核心 129 项通过。`:app:testReleaseUnitTest` 的 194 项中有 121 项通过，73 项因 Robolectric 找不到 `androidx.activity.ComponentActivity` 失败。在 `git archive 5fbfa85 apps/android` 建立的独立副本中，逐项对比 XML，失败用例、异常类型和完整报错文本均一致。`:app` 只在 Debug 引入 `ui-test-manifest`。仅在临时副本中用 Gradle 初始化脚本补入该清单后，Release 的 194 项全部通过。工作树及交付 APK 均未加入该依赖。CI 要求的 Debug 单测与两种 APK 均已通过。
- 本地包使用仓库默认版本号和 ad-hoc 签名，未做 Developer ID 签名或公证。应用包沿用仓库的许可声明、全文链接、来源及替换说明。本报告只记录本地验收，未签署合并、发版或部署授权。实机截图来自原生应用窗口，驱动使用独立的本地测试进程与启动参数，未注入生产代码路径。原生文件框单飞与取消由受控对话框验证，真实输入法候选窗、AirPods 和音响听感仍需相应设备确认。
- 回退可整体撤销本次变更，保留同步后的主干以及用户的 `kira_local.db`、`settings.json` 和双域离线目录。没有 schema 迁移，新增 `music_queue_v1.json` 可由旧版本忽略。独立发生标题栏兼容问题时自动恢复标准标题栏。

## 合流 `c7248c9`、能力分文件归档与交接记录

- **基线同步与提交历史**：保留原 PR 提交历史 `1217763`，未改写历史。通过标准合并提交 `d006674` 合入 `origin/main` `c7248c9`（包含 `#86` Android 播放交互、`#87` 工作区概览、`#88` 能力规则分文件工具与 `#89` OTA 实时元数据），保持已批准范围与摘要 `0f802813a8bb0eaa145b1141c9f11e44dd553777ad8714a11c1d921291faaee1` 不变，未扩展新需求。
- **`playback` 规则冲突处理与完整性核对**：原提交 `1217763` 由旧版单文件归档将 `playback.desktop-music-fullscreen-lyrics` 追加在 `specs/capabilities/playback/spec.md` 尾部，与主干 `#86` 在同一位置追加的 6 条 Android 播放规则产生文本冲突。合流提交 `d006674` 先完整恢复 `origin/main` 全部 120 条现行规则（含 `#86` 6 条 `playback.*`、`#87` 5 条 `workflow.*`、`#88/#89` 5 份 `specs/capabilities/workflow/rules/*.md` 独立规则及更新后的 `workflow.release-continuity`），并将 8 份原验收材料迁回 `specs/changes/20261226-desktop-ui-and-feature-parity/`。逐 ID 比对确认主干新增/更新的 17 条规则与本变更 6 条规则零交集。随后由新版归档工具按原批准摘要重新归档，生成 2 份独立规则文件（`specs/capabilities/playback/rules/desktop-music-fullscreen-lyrics.md` 与 `specs/capabilities/resolution/rules/desktop-music-source-and-offline.md`）、就地更新 4 条 macOS 既有规则并写入 Format 2 归档回执；归档后全仓共 122 条规则，无丢失、无重复。
- **共享桌面 Gradle 依赖与 Windows 兼容性**：
  - `apps/android/desktop-shared/build.gradle.kts` 与 `apps/android/desktop-macos/build.gradle.kts` 仅对各自模块的解析期配置（`compileClasspath`、`runtimeClasspath`、`testCompileClasspath`、`testRuntimeClasspath`）固定 `org.jetbrains.kotlin:kotlin-stdlib:2.1.0`，不修改导出配置。
  - 通过 `gradle -Pkirastream.desktopOnly=true :<module>:dependencyInsight --dependency kotlin-stdlib --configuration runtimeClasspath --no-daemon` 核实：`:desktop-shared` 与 `:desktop-macos` 均解析为 `kotlin-stdlib:2.1.0`，未改动的 `:desktop-windows` 保持与主干 `c7248c9` 一致的 `kotlin-stdlib:2.1.10`。
  - `DesktopPlatformPorts` 新增的 `windowChrome`、`filePicker` 均提供默认值 `null`，`DesktopAudioPlayerPort` 保留 2 参 `load(url, autoPlay)` 签名，`DesktopShellApp`、`DesktopShellNavigationState` 与 `DesktopTab` 维持原包路径，收藏页与设置页继续依据 `storageManager.hasOfflineEngine(...)` 动态门控番剧离线入口。`:desktop-windows` 源码零改动。注：本次重构将旧单文件 `OfflineAndSettingsTabs.kt` 拆分为 `ui/settings/LibraryDesktopTab.kt` 与 `ui/settings/SettingsDesktopTab.kt`，若并行 Windows 分支引用旧文件路径需对接新文件位置。
- **发布工作流与业务改动边界**：
  - 本变更触及 `.github/` 与 `.agents/` 的文件仅限已批准 `I-7`/`AC-6` 范围的 2 项：`.github/workflows/release-macos.yml`（仅在手动 `workflow_dispatch` 的 `build-unsigned-dmg` 作业经 `env:` 与 bash 数组可选透传仓库变量 `vars.KIRASTREAM_API_URL` 至 `-PKIRASTREAM_API_URL`，未设时省略，源码零硬编码公网域名；未改动 `preflight`、`publish-release`、`publish-notarized-dmg` 或任何密钥与受保护环境）及 `.agents/scripts/test_platform_release.py`（扩展禁止 `run:` 块直接插值 `inputs`/`vars`，并校验上述参数传递与桌面源码 URL 白名单）。
  - 未修改 `release-android.yml`、`release-ios.yml`、`release-windows.yml`、`release-web.yml`、`deploy-backend.yml`、`ci.yml`、`ci-ios.yml`、`ci-windows.yml`、`services/api`、`deploy/` 或 `Makefile`。
  - 按 `.agents/scripts/delivery.py` 与 `.agents/scripts/ci_changes.py` 判定：`needs_ecs == False`（无需后端部署许可）、`android_notes.impact == "other"`（Android 保持 `release:skip`）、`ci_changes` 分类为 `android=true, ios_pr=false, ios_push=true, unknown_paths=[]`（因包含桌面模块 `build.gradle.kts`）；由于变更包含 `.github/` 与 `.agents/` 路径，后续合入签署时必须显式授权 `--control`。
- **`c7248c9` 合流后可复现本地验证记录（2026-12-29，macOS arm64，OpenJDK 17.0.21.1，Gradle 9.9.4）**：
  - `make test-quick && make pre-merge`：通过（Go `vet`、6 包 `-race`、Admin TypeScript 检查与 2 项 Vitest、合规扫描均通过；Go 4 个无测试包未修改）。
  - `bash .agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh`：通过。
  - `actionlint .github/workflows/release-macos.yml`：退出码 0。
  - `make test-agent-check && make test-lifecycle && make test-project-status`：通过（分别运行 84、167、41 项，共 292 项全绿，覆盖 `test_spec_archive`、`test_spec_verify*`、`test_delivery*`、`test_platform_release`、`test_ci_split`、`test_ota*` 与 `test_project*`）。
  - 桌面核心、共享层与 Windows 回归（`cd apps/android && gradle -Pkirastream.desktopOnly=true :core-common:desktopTest :core-anime:desktopTest :core-music:desktopTest :desktop-shared:test :desktop-windows:test --rerun-tasks --no-daemon --max-workers=1 --no-parallel`）：`:core-common` 8、`:core-anime` 90（含 `#86` 新增 9 项）、`:core-music` 49、`:desktop-shared` 51 全通过；`:desktop-windows` 9 通过 / 2 跳过（依赖 Windows 真实 WebView2/JobObject 环境）。
  - Android CI 同版门禁与 iOS 双架构编译（`cd apps/android && gradle :core-common:testDebugUnitTest :core-anime:testDebugUnitTest :core-music:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :core-common:compileKotlinIosArm64 :core-common:compileKotlinIosSimulatorArm64 :core-anime:compileKotlinIosArm64 :core-anime:compileKotlinIosSimulatorArm64 :core-music:compileKotlinIosArm64 :core-music:compileKotlinIosSimulatorArm64 :shared-ios:compileKotlinIosArm64 :shared-ios:compileKotlinIosSimulatorArm64 --no-daemon --max-workers=1 --no-parallel`）：Android Debug 单测 8 + 90 + 40 + 223 = 361 项通过，产出 `app-debug.apk`、`app-release.apk` 及 8 个 iOS klib 目录。
  - macOS 原生套件（`cd apps/android && gradle -Pkirastream.desktopOnly=true :desktop-macos:test --rerun-tasks --no-daemon --max-workers=1 --no-parallel`）：首轮在宿主机高并发负载下 13/14 通过，1080p P95 波动至 18.515 ms；负载回落后保留原 `< 16.6 ms` 断言完整重跑，14/14 全部通过，110 帧 P50/P95/Max 为 7.834/13.734/19.390 ms，RSS 增长 21.61 MiB（287472→309600 KiB）。
  - `-PKIRASTREAM_API_URL` 参数矩阵（`generateDesktopBuildConfig`）：合法 HTTPS 规范化写入、空串及缺省回落 `http://127.0.0.1:8080/`，非法协议、超界端口、含查询串与含换行均在构建期非零拒绝，复核后已恢复默认配置。
  - 隔离目录冷启动 `--diagnostics`（清空 `DYLD_*` 并隔离 `HOME`）：既有 Temurin 打包 `KiraStream.app` 与合流后新编 5 模块 JAR 均输出 `KIRA_DIAGNOSTICS_PASSED=true`（`BRIDGE_LOADED=true`、`MPV_VERSION=mpv 0.36.0`、`LGPL_COMPLIANT=true`、`QUICKJS_EVAL=42`、`SQLITE_USER_VERSION=1`、`SQLITE_FK_ON=true`、`GBK_CHARSET_OK=true`、`TLS_CONTEXT_OK=true`）。
- **剩余边界与 GitHub 接手说明**：
  - 本地未跟踪 DMG（`KiraStream-1.8.0.dmg`）构建自合流前的 `5fbfa85` 基线且为 ad-hoc 签名；合流 `c7248c9` 在客户端仅向 `:core-anime` 新增 Android 路线选择策略，macOS 端已由新编 JAR 冷启动诊断与全部 147 项核心桌面测试复验，最终合规 Temurin 17 arm64 DMG 须在合入主干后经 `release-macos.yml`（`macos-15`）构建。
  - Windows 2 项真实 Edge WebView2/JobObject 集成测试与 MSI 原地升级须在推送后由 `ci-windows.yml`（`windows-latest`）补验；主干合入后 iOS 运行时门禁按 `ci-ios.yml` 规则执行。
  - 接手复核可在干净工作树执行：`make spec-check`、`make spec-rules`、`SPEC_BASE=$(git rev-parse origin/main) SPEC_HEAD=$(git rev-parse HEAD) python3 -B .agents/scripts/spec_flow.py verify` 与 `make pre-merge`。本分支仅完成本地提交，不自行推送、签署、合并、部署或发版。
