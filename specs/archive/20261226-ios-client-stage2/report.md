# iOS 客户端 Stage 2 交付记录

Digest: 9aa13c8a297a2770249f8661f6e2eb968ee3ed49e7b1c0db59766d73930d5f7b

[PR #80](https://github.com/red060324/kirastream/pull/80) 的验收对象为 [ed6ce1b](https://github.com/red060324/kirastream/commit/ed6ce1bad6757e46c16aa652c27456ca92fc18eb)。交付覆盖 I-1 至 I-7、AC-1 至 AC-6。I-8 的音乐能力同步延后，I-9 的第三方解码器未引入。归档与能力更新沿用上述规格摘要。

## 执行环境和结果

- [主验证流水线](https://github.com/red060324/kirastream/actions/runs/52010482308) 的路径分类、发布策略、PRE_MERGE 和 Android 门禁全部通过。本次按 [#82](https://github.com/red060324/kirastream/pull/82) 合入的分端规则执行 iOS 作业，Android 门禁执行边界检查，未重复构建 APK。分端前，`23ebd30` 的 [Android 单测与 Debug / Release APK 作业](https://github.com/red060324/kirastream/actions/runs/52007708767/job/160802492639) 已通过。[Windows x64](https://github.com/red060324/kirastream/actions/runs/52010396296) 通过。
- [iOS 作业](https://github.com/red060324/kirastream/actions/runs/52010396346/job/160811157456) 运行于 macos-15、Xcode 16.4、模拟器 SDK 18.5，目标设备显示 iOS 26.2。三个共享模块的 `iosSimulatorArm64Test` 通过，`KiraStreamKit.xcframework` 生成设备和模拟器切片。Swift Testing 17 项、XCTest 25 项通过，失败 0 项。三个 XCTest 套件分别为 `KiraStreamIOSBridgeTests` 7 项、`Stage2BridgeAndPlayerTests` 11 项、`Stage2VerificationTests` 7 项。
- 本机 macOS 使用 Command Line Tools、Swift 6.3.3、JDK 17 和 Gradle 8.10.2。同步 [#83](https://github.com/red060324/kirastream/pull/83) 的共享模块后再次验证。四个 KMP 模块的设备及模拟器 klib、三个共享模块的模拟器测试编译、KMP 边界检查、Android 四个单测目标和双 APK、Desktop 显式测试通过。Gradle 的 XML 结果中，`:core-common`、`:core-anime`、`:core-music` 与 `:app` 分别通过 8、78、40、183 项，合计 309 项。`:desktop-shared` 与 `:desktop-macos` 分别通过 13、7 项。Swift 纯核心 17 项通过。Xcode 构建与 iOS 运行结果取自上面的远端作业。
- `make test-quick`、`make pre-merge`、`make test-agent-check test-lifecycle`、`make bench-go`、`actionlint`、`git diff --check` 均通过。Docker 守护进程不可用，本机没有连接真实 PostgreSQL 或 Redis 做集成验证。Go 图片代理 TTL 测试首次失败后，在竞态检测下单独重复 8 次通过，之后全量门禁通过。
- 本机桌面端既有 1080p 软渲染基准在并发构建期间曾超过 16.6 ms 门槛，四次 P95 分别为 16.664、17.299、16.753、23.951 ms。待其他编译结束，单独运行 `gradle -Pkirastream.desktopOnly=true :desktop-shared:test :desktop-macos:test --max-workers=1 --offline --no-daemon --no-parallel` 通过，首次通过时 110 帧 P50 为 13.953 ms，P95 为 15.057 ms。同步共享计时模块后再次独立运行，110 帧 P50 为 13.894 ms，P95 为 14.494 ms。桌面实现、基准和阈值均未改动。

### 构建耗时

下表采用工作流各步输出的秒数，基线来自 [Stage 1](https://github.com/red060324/kirastream/actions/runs/51755291482)。缓存命中和模拟器启动时间会影响各次运行，数据只反映构建与测试成本。

|步骤|Stage 1|本次|变化|
|---|---:|---:|---:|
|KMP 模拟器测试和 XCFramework|616 s|728 s|+112 s|
|KiraIOSCore|15 s|27 s|+12 s|
|XcodeGen 和 xcodebuild test|120 s|451 s|+331 s|

## 复现与修复

`99ca4c4` 的同版模拟器曾出现[一次失败](https://github.com/red060324/kirastream/actions/runs/51968880109/job/160678945177)与[一次通过](https://github.com/red060324/kirastream/actions/runs/51968941537/job/160679136921)。失败时 GET 回填次数为 0，页面弱引用仍在。旧日志无法确定是哪个加载阶段耗尽等待时间，也不能证明存在永久泄漏。本次将大用例拆开，分别等待真实请求、导航、回填、视图卸载与弱引用释放。

[后续验证一](https://github.com/red060324/kirastream/actions/runs/52001544294/job/160782722573)和[验证二](https://github.com/red060324/kirastream/actions/runs/52001611230/job/160782939764)均完成了 GET 回填，但新增的自签 HTTPS 和页面卸载验证暴露了问题。第二轮还出现立即退出后保存的进度仍为 420 秒。对这些失败的处理记录如下。

- 对相同的回环监听器做 macOS 复现时，使用非空端口判断会读到 0，WebKit 打开空白页且服务器没有收到连接。测试改为等待监听器就绪并取得非零端口，分别核对可见页与隐藏页的连接计数和握手后的 HTTP 请求数。沿用系统信任校验。
- 卸载页时两次模拟器进程异常终止，日志没有足够的调用栈定位具体根因。改为在父控制器的视图树中挂载，使用同步释放池隔离临时引用。确认页面可见且已请求后替换根视图，保留父宿主以验证 `onDisappear`。取消路径避免重复调用关闭。SQLite 的焦点引用环和删除前关闭数据库另行修复，未将其认定为崩溃根因。
- 进度保存改为读取当前已就绪播放项的有效时间，并用播放项身份和请求序号过滤过期回调。原计划的 1.8 秒样本短于续播阈值，改用 30 秒合成 AAC/MP4。macOS 上提取同一组播放方法，替代外层 UI 与 KMP 记录存储。首次 3 秒启动窗口内有一轮未就绪。以 7 秒有界等待重测，修改前后各完成 25 轮文件播放和 24 轮回环 HTTP 播放，均通过。该探针未复现原竞态。验收采用 iOS 模拟器上的 420 秒旧记录保护、连续拖动、立即退出、同集续播与同一会话换项断言。
- `5f23806` 的[第一轮](https://github.com/red060324/kirastream/actions/runs/52005113004/job/160794153368)与[第二轮](https://github.com/red060324/kirastream/actions/runs/52005173513/job/160794345228)均通过了续播、重绑和全部 7 项 WebKit 用例，没有出现原来的进程重启与 SQLite 文件占用日志。两轮唯一失败的用例均为番剧离线流程。旧测试要求在 8 秒内同时看到下载状态与请求，第一轮随后完成下载，第二轮未观察到完成状态。旧日志无法确定第二轮停在何处。
- 在 macOS 用真实 Swift 下载器、SQLite 和回环 HTTP，以主队列通知替代 KMP 观察器。把发起请求推迟 9 秒，旧条件先报失败，随后仍有一次 GET 且文件完成。改为由指定剧集的首次 `DOWNLOADING` 回调放行响应，等下载结束后独立检查 GET 和主线程状态顺序。相同延迟、请求先到及普通时序均完成。生产下载逻辑和网络超时保持原样。
- [`23ebd30` 的第一次](https://github.com/red060324/kirastream/actions/runs/52007708767/job/160802492263)及[第二次模拟器验证](https://github.com/red060324/kirastream/actions/runs/52007758057/job/160802657525)各通过 25 项 XCTest、17 项 Swift 测试。离线用例均于约 0.118 秒收到首次 GET，0.123 秒内进入完成状态，并观察到重下请求。
- 同步 [CI 拆分](https://github.com/red060324/kirastream/pull/82)后，本地一次断点测试超时。单独创建空文件并写入 4096 字节后，复用 URL 查询文件大小连续 4 次仍读到 0，同一时刻文件属性均为 4096。测试改为每次向文件系统查询实际长度，维持 5 秒上限，超时会报告集号及任务状态。完整 17 项通过，断点、暂停与删除用例单独连续 20 次通过。生产下载器原本已按文件属性读取。

- 旧验证页超时后仍保留轮询和页面。修订后超时令旧会话失效，重试创建新页面。macOS 隔离探针首次以 1 秒触发超时，只有一次请求到达，未能证明重试成功。改为跟踪请求数、设置 4 秒超时并让首次响应延迟 12 秒后，连续三轮均有两次请求到达。每轮超时后回调 0 次，重试成功仅回调 1 次，向目标 URL 和规则基址各写入一次 UA。以模拟器实测为验收依据。
- 旧冷启动快照可让删除的记录重现，监听重绑抛错也可能遗留锁。新增快照停顿和绑定失败反例。在 `17cf2cf` 复现前台抢占期间数据库仍显示 `RESOLVING`，新版本在取得后台执行权后才写入解析状态。
- 音源原地更新后，旧测活响应曾重新填入过期结果。相同异步时序在修改前后分别得到旧结果重现、旧结果被丢弃。独立复核见 [review.md](review.md)。

## 逐项验证

以下证据列指向实际测试文件。场景和原始判据见 [test-plan.md](test-plan.md)。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|iOS 模拟器|预存 420 秒记录，立即退出、HTTP 500、后台音乐正在播放、两条线路及 30 秒本地 AAC/MP4|未就绪退出和加载失败均保留 420 秒。进入播放页隐藏迷你播放器并暂停音乐。暂停切五档倍速不自启。暂停时连续拖至 4 秒和 20 秒，立即退出保存第 3 话约 20 秒，重进 7 秒内定位，切线后记录变为第 4 话|[播放器 testV1][player]|PASS|
|V-2.a|iOS 模拟器|同一 AVPlayerItem、跨 Tab、恢复、直接关闭及切番|模拟器不支持系统画中画窗口，测试驱动生命周期处理方法。 切到音乐页后同一项时间推进超过 0.25 秒，点歌被拦截。恢复全屏成功，直接关闭清理播放项和焦点，旧会话收尾不影响新番|[画中画 testV2][player]|PASS|
|V-3.a|Swift 与模拟器|嗅探超时、HTTP 500、FLV、MKV、WebM、MIME、AVError -11828 及有效 MP4/HLS|超时结束会话。错误页重试发出新请求，仍失败时保留提示。格式不支持时提示切换，切至本地 MP4 后恢复播放|[播放策略][core]、[testV1 与 testV3][player]、[嗅探][verify]|PASS|
|V-4.a|Swift|96 KiB MP4、HEAD、Range、200、分层 HLS、带 MAP 与无 MAP 分片、纯本地清单|2 字节探测后全量内容一致，两个 16 KiB 范围逐字节相等。HEAD 无正文，200 原样返回。密钥、子清单和 MAP 路径重写，纯离线清单的远端引用返回 403|[代理协议][core]|PASS|
|V-4.b|Swift|8 MiB 条目、64 KiB 区间、131073 字节区间、65 MiB 条目、暂停读取时写入并降低配额|两个区间分别得到 65536 和 65536＋65536＋1 字节。中止清理临时文件，超限拒绝入缓存。读者持有文件时写入可提交，最旧的未占用项被淘汰|[流式缓存与 concurrentReadAndEviction][core]|PASS|
|V-5.a|Swift|TCP 半关闭、慢流断开、注册表容量溢出|半关闭收齐正文，断开后 500 ms 内活跃上游归零，驱逐条目返回 404。另用本地客户端并发读取 16 个 64 KiB 区间，全部返回 206 且范围与正文一致，停服后活跃上游为 0|[代理生命周期][core]|PASS|
|V-5.b|Swift 与模拟器|监听套接字关闭、重绑首次抛错、再次启动与前台回调|失败后端口可读，再次探活可重绑，原令牌和注册项仍有效。重写后的清单及播放器重建 URL 均使用当前监听端口。播放项替换后保持暂停，位置约 1.5 秒|[代理重绑][core]、[testV5b][player]|PASS|
|V-5.c|Swift 与模拟器|正在读的文件 A 和未占用的 B，调用清缓存|B 已清理，A 可继续读取。Kotlin 收到 PartialFailure 且释放和剩余字节均大于零，关闭读者后再清理剩余为 0|[Pinned 读取][core]、[KMP 清缓存][player]|PASS|
|V-6.a|Swift|错误令牌、目录外符号链接、越界范围、换行头、超过 2 MiB 的清单|令牌错误返回 403，越界文件在注册时被拒绝，非法范围返回 416，非法头被拒绝，超限清单返回 502|[代理边界][core]|PASS|
|V-6.b|Swift|保留地址、混合 DNS 记录、地址变化、本地 TLS、重定向与分块传输|受限地址被拒绝。自签证书默认不受信，隔离测试锚下主机匹配才通过并记录预期 SNI。第六次重定向被拒绝，分块完整数据保真、提前 EOF 报错|[固定地址与 TLS][core]|PASS|
|V-6.c|Swift 与模拟器|跨端口 A 到 B 再回 A、跨域及本地清单子资源、HTTPS 页面嵌入 HTTP 或子域媒体|跨源后 Cookie 和 Authorization 不再回流，本地清单不向远端子项透传二者。媒体 URL 按目标选 Cookie，安全且仅限原主机的 Cookie 只出现在匹配请求|[playlistCredentialScope][core]、[Cookie 作用域][verify]|PASS|
|V-7.a|iOS 模拟器|隐藏 iframe、video、POST 清单，GET 挑战、空白、异词、有效同查询页及手动 POST 重搜|隐藏视图以 1×1 挂载且不可交互，三种流均被识别。前三类 GET 页面不回填，有效结果仅回填一次。回调时 Cookie 和双主机 UA 均就绪，重搜覆盖再验证、空结果和错误|[真实 WebKit GET 与 POST][verify]|PASS|
|V-8.a|Swift 与模拟器|活跃会话替换、旧 nonce、并发两个后台请求、前台抢占真实 SQLite 离线任务|旧消息被丢弃，后台不重入。前台持有期间任务为 QUEUED，解析器仅进入一次，释放后第二次执行并完成下载|[preemptedEpisodeRemainsQueued][core]、[会话替换][verify]|PASS|
|V-8.b|Swift 与模拟器|主机 Cookie、域 Cookie、Secure、HttpOnly、WebKit 往返与 16 个并发读取任务|主机、子域和协议匹配符合预期，HttpOnly 往返保留。提交 16 个并发读取任务并执行 WebKit 同步，400 次读取均在 10 秒内返回，验证 UA 能在重建存储后读回|[Cookie 存储][core]、[Cookie 镜像][verify]|PASS|
|V-9.a|iOS 模拟器|隐藏超时、可见超时、重试、连续取消、移除 SwiftUI 验证页、提交后切番和自签 HTTPS|页面卸载，弱引用在有界等待内归零，旧提交无回写，取消只通知一次。可见页无注入脚本，两类 WebView 均产生独立的回环连接并拒绝本地不可信证书，服务端收到 0 个 HTTP 请求|[testV9 系列][verify]、[TLS 监听器][tls]|PASS|
|V-10.a|Swift、KMP 与模拟器|多码率 HLS、MAP、AES-128、相对路径、MP4 和实际离线观察器|选择高码率变体，恢复后首段只下载一次，清单无远端地址，目录迁移后可读。模拟器主线程依次收到目标剧集的 QUEUED（0.036 s）、DOWNLOADING（0.781 s）、COMPLETED（0.802 s）。实际 MP4 GET 在 0.797 s 到达，音乐域无对应变更|[离线执行][core]、[下载状态][player]、[音乐路径][music]|PASS|
|V-11.a|Swift、KMP 与模拟器|双域旧记录、孤儿目录、冷启动期间入队和删除、暂停及删除、音乐断点、受保护层清理、16 线程 SQLite 事务|两域冷启动分别只改本域。快照期间写入等待，旧记录未复活，新任务未误删。暂停保留非空断点，删除后记录及目录消失。音乐 403 后重新解析并从 40 字节续传，200 从头重写，错位 206 及提前 EOF 均失败。拒绝清理用户库和离线媒体。400 次并发写入均可读回，重开数据库后记录完整|[番剧下载与冷启动][core]、[音乐冷启动与续传][offline]、[存储保护][bridge]、[SQLite 并发][base]|PASS|
|V-12.a|Swift 与模拟器|不支持的 HLS、断点 200 和错位 206、EOF、403、缺分片或密钥、离线文件损坏|不支持的任务失败后后续项可完成。403 最多重新解析一次，成功时从字节 768 续传并校验内容。详情和收藏使用的实际播放参数均可断网起播并保存进度，损坏后可重下并删除|[断点与损坏][core]、[离线双入口][player]|PASS|
|V-13.a|Swift、KMP 与模拟器|离线音乐、封面取色、迷你播放器、音质切换、单曲循环和定时结束|离线使用文件 URL，后台音频配置有效，路由和清会话行为通过，封面对比度与降级色符合策略，KMP 音质与定时回归通过|[Swift 策略][base]、[既有桥接][bridge]、[音乐回归][music]|PASS|
|V-14.a|KMP 与模拟器|播放中取得独占焦点、六类远程指令、匹配曲目的迟到封面、延迟暂停、三态中断和拔耳机|独占期间音乐命令计数不变，番剧标题、封面、速率和进度均未覆盖。释放后可正常设置封面。中断矩阵、200 顺序交付与 500 ms 内取消上游通过|[远程路由与资源加载][player]、[播放回归][music]、[并发与清会话][concurrency]|PASS|
|V-15.a|Swift、KMP 与模拟器|OGG、APE、损坏脚本、切音质失败、离线音质、上游 403|不支持的格式有明确分类，坏脚本不影响活跃槽位，切换失败保留原流，离线音质只读，资源加载器按错误路径结束请求|[音频策略][base]、[脚本与音质][music]、[资源加载][player]|PASS|
|V-16.a|iOS 模拟器|四 Tab 切换、空 OST 查询、带本地 PNG 的真实候选行、重复导入和刷新、播放中切换服务地址|收藏保留媒体上下文。候选封面只写音乐盘，清内存后可回读。只读歌单 ID 保持且能复制为自建。网络容器变更后本地对象保留，播放器进度继续推进|[导航与缓存][bridge]、[testV16 系列][player]|PASS|
|V-17.a|Swift 与模拟器|系统与只读歌单非法操作、空刷新、无规则且空追番、有一条离线番剧、双域离线跳转|拒绝越权并保留原快照，删除自建歌单级联清理曲目。收藏页挂载后请求特定离线剧集封面并写入番剧域。两个管理入口均定向到选定域|[SQLite 权限][base]、[收藏与存储][player]|PASS|
|V-18.a|KMP 与模拟器|仓库身份匹配、校验摘要、更新保态、打开音源页、手动检查、旧探测迟到|仓库校验及隔离测活通过。实际配置页出现后 500 ms 内本地仓库连接为 0，显式检查产生连接，自签证书未获信任。脚本替换清除旧结果，在途结果不会回写，其他脚本仍可正常更新|[来源管理][player]、[仓库策略][catalog]、[QuickJS][music]|PASS|
|V-19.a|本机、Ubuntu、Windows 与 macOS|框架导入、模块边界、受保护路径差异、Cookie 请求隔离及跨端构建|核心禁止导入命中 0，KMP 边界和消费者规则检查通过。后端、契约、数据库架构、Android 应用及桌面业务代码无差异，仓库未改动 JavaScript 文件。显式 Cookie 可传递，下一请求无泄漏。各平台门禁通过，Android 构建证据见执行环境|[导入边界][base]、[HTTP 测试][http]、[主 CI](https://github.com/red060324/kirastream/actions/runs/52010482308)、[iOS CI](https://github.com/red060324/kirastream/actions/runs/52010396346)|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|`make spec-diff`、`make spec-check`、`make spec-review-check` 校验本变更，规格摘要与批准摘要一致。|PASS|
|合入任务|[tasks.md](tasks.md) 的 T-1 至 T-8 全部完成。|PASS|
|需求追踪|6 项验收条件覆盖 19 个场景，25 条必测记录与 [test-plan.md](test-plan.md) 一一对应。|PASS|
|合规与资源|并发读取与配额回收、监听重绑、WebKit 拆页、上游取消与离线删除均有实测。未修改交付控制文件、服务端、OpenAPI、shared-types、Room schemas 或仓库 JavaScript。|PASS|
|验证执行|本机快速自检、PRE_MERGE、分支与交付工具回归、原生构建及上述同版 CI 均通过。|PASS|

## 覆盖边界与回退

- 模拟器中的 PiP 事件由测试驱动，页面移除触发真实 `onDisappear`。未在物理设备操作下滑手势或回主屏幕的悬浮窗，未模拟系统长时间挂起后回收套接字。验证材料使用本地受控页面、生成的媒体与证书，未访问真实挑战站点或请求真实歌曲。候选展示和磁盘隔离使用本地图片，未做五个外部平台的在线可用性验收。
- 物理设备的长时间 HEVC 硬解功耗、Jetsam 内存回收、真实站点 Turnstile 通过率和伪造 PNG 字节的强混淆流均未验证。仅按扩展名伪装的 TS 片段已覆盖。
- 若需回退，可通过独立 PR 还原本次合并并同步恢复能力文档。没有数据库迁移。回退保留本地媒体目录，避免误删已有用户文件。本次不发布版本，也不部署后端。

[core]: ../../../apps/ios/Packages/KiraIOSCore/Tests/KiraIOSCoreTests/Stage2CoreTests.swift
[base]: ../../../apps/ios/Packages/KiraIOSCore/Tests/KiraIOSCoreTests/KiraIOSCoreTests.swift
[player]: ../../../apps/ios/Tests/KiraStreamIOSTests/Stage2BridgeAndPlayerTests.swift
[verify]: ../../../apps/ios/Tests/KiraStreamIOSTests/Stage2VerificationTests.swift
[tls]: ../../../apps/ios/Tests/KiraStreamIOSTests/LoopbackTLS.swift
[bridge]: ../../../apps/ios/Tests/KiraStreamIOSTests/KiraStreamIOSBridgeTests.swift
[http]: ../../../apps/android/core-common/src/iosTest/kotlin/io/github/red060324/kirastream/core/PlatformHttpIosTest.kt
[music]: ../../../apps/android/core-music/src/iosTest/kotlin/io/github/red060324/kirastream/music/MusicCryptoAndOfflineIosTest.kt
[catalog]: ../../../apps/android/core-music/src/commonTest/kotlin/io/github/red060324/kirastream/music/LxCatalogAndProviderTest.kt
[offline]: ../../../apps/android/core-music/src/commonTest/kotlin/io/github/red060324/kirastream/music/MusicCorePoliciesAndCatalogTest.kt
[concurrency]: ../../../apps/android/core-music/src/commonTest/kotlin/io/github/red060324/kirastream/music/MusicPlaybackControllerConcurrencyTest.kt
