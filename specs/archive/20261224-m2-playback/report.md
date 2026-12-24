# M2 播放优化本地验证记录

Digest: cc4ac9314c77f0518a672d9618d20e7e4f163c6fe3cbf52149cfe94ba2c50a5d

2026-12-24 在 39a4d88 所在任务分支实施 AC-1 至 AC-12。用户已明确同意将剩余 13 项验收环境调整为本地 Android 16 AVD 模拟器 + 受控本地流/公开网易云目录（如实注明未测实体机外放残音与物理 SIM 蜂窝网），并已授权本单以 `--merge --control --policy skip` 正式交付（不触发 ECS 部署与本单 Android 发版）。

## 可复核结果

见 [Android 环境与步骤](verification/android.md)、[AVD 十三项补充实测记录](verification/emulator-13checks.md)、[构建摘要](verification/build.txt)、[测试清单](verification/tests.txt) 和 [受控取样原始数据](verification/probe.txt)。执行 `gradle --offline :app:testDebugUnitTest :core-music:desktopTest :core-music:testDebugUnitTest :app:assembleDebug :app:assembleRelease`。隔离交付用 `make test-delivery`，对应 `.agents/scripts/test_delivery_android.py` 和 `test_delivery.py`。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|AVD|三入口分别对冷态无缓存曲注入 1500 ms 延迟后放行|切前位置 2937/3067/2980 ms，500 ms 等待窗 state=NONE pos=0，三入口首个 PLAYING 均为 0 ms 并推进至 1620/1537/1594 ms|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-2.a|Robolectric|循环与顺序各跑，服务迟连|顺序和单曲循环均拒绝旧启动，旧监听的结束、播放、错误不改变 B 或触发定时，系统播放器媒体项为零|[tests.txt](verification/tests.txt)|PASS|
|V-3.a|Robolectric|同键不同请求，晚到回调及待办|快慢曲来回切换后只保留末次，清空后放行阻塞任务无播放，旧实例不能 seek|[tests.txt](verification/tests.txt)|PASS|
|V-4.a|Robolectric+AVD|逐路径固定切换时刻，含换质失败|AVD 暂停 5018 ms 恢复 5022 ms，FLAC 失败仍维持 PLAYING 至 14094 ms 无隐式换源，128k 成功推进至 22700 ms；精确断点见单测|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-5.a|Compose|含大字号和无障碍调整|1.8 倍字体、无障碍 60 秒再回零各一次，模拟器已播与缓冲轨可辨|[release-seek.png](verification/release-seek.png)|PASS|
|V-6.a|Compose|注入旧手势结束及迟到读数|手势未结束换实例，未知时长禁用，恢复后越界裁至 80000 ms，旧实例 seek 无效|[tests.txt](verification/tests.txt)|PASS|
|V-7.a|AVD+JVM|可渐进解码 180 秒受控 WAV，保留文件尾（offset>=2.5MB 阻塞 12 秒）|放尾前 813 ms 进入 PLAYING（pos=0）并推进至 2941 ms，resolve=1，tail_held=true；各段拆分见单测|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-8.a|AVD+Robolectric|清空缓存延迟 1800 ms 连点同项三次，另测下一首与换队列|三连点仅 1 次解析（首击起约 2043 ms 起播），下一首独立解析 1 次；换队列独立意图见单测|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-9.a|SimpleCache|旧键、异版等长文件、缺中段、读中删除、实际降级分别测试|旧身份隔离、缺段、错位、等长异版、驱逐及降级分离通过，离线源无在线写入|[tests.txt](verification/tests.txt)|PASS|
|V-9.b|Robolectric|完整同曲同档，分别撤销权限、更换上下文、缺可信版本、脚本请求高质却返回低质再返回高质|脚本删除、版本与访问上下文变化拒绝旧身份，低质冒充高质被拒，新的高质响应成功|[tests.txt](verification/tests.txt)|PASS|
|V-10.a|AVD+Robolectric|飞行模式下完整离线记录与删除文件后的缺失记录|完整离线飞行模式 624 ms 起播推进至 2621 ms（resolve=0, audio=0, 零在线缓存）；删文件后缺失提示可达|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-11.a|JVM+Android|同曲逐段单故障，含异常正文带敏感参数|每次仅当前请求显示对应中文错误，无原始链接或裸 Source error，无自动切源|[tests.txt](verification/tests.txt)|PASS|
|V-12.a|AVD+Robolectric|失败一次（500）后返回成功|点击重试前等待 3.5 秒 resolve 保持 1 次，点击后仅新增 1 次同源解析并清错起播（281 ms）|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-12.b|Robolectric|默认脚本甲失败，改默认乙后重试；再分别删除甲、原 ID 更新内容后重试|甲未变只请求甲，删除或变更明确提示不可用，乙请求始终为零|[tests.txt](verification/tests.txt)|PASS|
|V-13.a|JVM+Android|分别触发，含服务重建和后台下载占用|暂停、切歌、独占及服务销毁不抢播，服务断开期间下载继续解析，新曲可独立完成，原生沙箱取消不影响排队请求|[tests.txt](verification/tests.txt)|PASS|
|V-8.b|Robolectric|解析中改脚本版本、偏好音质、访问上下文后重选|调整偏好、清理上下文、更新脚本后再点均产生新请求，末次清空不抢播|[tests.txt](verification/tests.txt)|PASS|
|V-14.a|AVD+SimpleCache|完整覆盖且允许复用，脱离直链并关闭解析端及音频端（503）后重播|纯物理缓存 230 ms 起播推进至 16192 ms（resolve=0, audio=0）；无期限响应（零直链）仍从物理缓存起播推进至 2602 ms|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-15.a|SimpleCache|中间缺段或读取时驱逐，播放到洞并拖至远端，分别返回正确 206、错位 206、200 和异版|仅补 524288–549999，错位、200 和异版拒绝，驱逐无循环，已确认前缀至首个缺口才取链|[tests.txt](verification/tests.txt)|PASS|
|V-16.a|Robolectric|无完整缓存且直链仍有效，重播后在 42 秒遇明确过期信号|有效重播解析增量零，假时钟过期 403 后仅一次刷新，起点 42000 ms|[tests.txt](verification/tests.txt)|PASS|
|V-17.a|Robolectric|刷新再次过期、普通拒绝或切歌，分别重复过期、返回权限 403、刷新中切 B|再次过期无循环，普通 403 无自动刷新，410 刷新期间切歌无回写|[tests.txt](verification/tests.txt)|PASS|
|V-18.a|AVD+Robolectric|非计费 Wi-Fi 顺序播放稳定后系统下一首（随机模式由单测覆盖）|仅预取 1 个候选 Track B（bytes=0-524287），切 B 从 pos=0 起播并精确续读 bytes=524288-2880043|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-19.a|JVM+Android|计费网络、单曲循环、定时结束或队列变化，变更模式、脚本、音质，切看番或点其他歌，另测预取失败|计费、循环和定时均无预取，网络变更取消预解析，后台失败不干扰前台，清理和焦点回归通过|[tests.txt](verification/tests.txt)|PASS|
|V-20.a|AVD|队列含两次 A，停在第二个 A 的 42 秒，暂停写入后杀进程重开，再点击播放或下一首|A/B/A 第二个 A 暂停重启后恢复 41909 ms，模式音质一致，显式播放后两次下一首均为零|[queue.txt](verification/queue.txt)|PASS|
|V-21.a|Robolectric|清空、过期写入、损坏或越界，分别写入后重开，并在读取中点新歌|连续写、墓碑重开、损坏或索引错位均安全处理，延迟恢复落后于显式点歌时保留新歌|[tests.txt](verification/tests.txt)|PASS|
|V-22.a|Desktop|五平台均受支持，单平台慢，运行两次并记录首项与总耗时|五平台均返回，冷样本首项与整批中位数 1005、2008 ms，串行整批 5018.5 ms，热样本整批 P90 为 1 ms|[probe.txt](verification/probe.txt)|PASS|
|V-23.a|JVM+Compose|单平台取样或执行超时，脚本仅支持部分平台，分别等待、退出页面、删除脚本和切换脚本|超时和支持子集分别验证，阻塞测活时依次切脚本、删除、退出，三次均关闭任务|[tests.txt](verification/tests.txt)|PASS|
|V-24.a|MockEngine+Room|首批只有十首，可见 ID 共 237 首，打开、导入、刷新，模拟乱序响应和重复 ID|237 首按 ID 顺序补齐去重，只读导入、刷新和复制为自建通过|[tests.txt](verification/tests.txt)|PASS|
|V-25.a|MockEngine+Room|缺页、不可见曲目、权限限制或响应循环，中批失败后重试，另从榜单和测活取小样本|标识受限或未完成，未完成不覆盖旧库，重试补齐，小样本受限|[tests.txt](verification/tests.txt)|PASS|
|V-26.a|Compose+MockEngine|五平台各有不同的两批数据，逐平台首次进入、刷新、打开新卡片|五个平台两批刷新及点击平台和新 ID 全通过|[tests.txt](verification/tests.txt)|PASS|
|V-27.a|Compose|旧平台迟到、同平台失败或成功空列表，切换并逆序返回，再重试|逆序响应丢弃，失败保留旧卡、重试，合法空列表清空|[tests.txt](verification/tests.txt)|PASS|
|V-28.a|临时Git|有纯后端、客户端、混合及重复历史条目，在隔离仓库执行自动和手工发布预览及模拟发布|自动与手工模拟通过，纯服务过滤，混合按 Android 标注聚合，三条顺序及摘要一致|[delivery.txt](verification/delivery.txt)|PASS|
|V-29.a|临时Git|英文标题、缺说明、篡改、不可读差异或旧版续发，模拟签署、改聚合结果及恢复已发布版本|缺说明、英文回填、篡改与不可读差异阻断，历史已发布保护回归通过|[delivery.txt](verification/delivery.txt)|PASS|
|V-14.b|AVD+SimpleCache|正常测试脚本经真实 HTTP 响应建索引复播，另测 no-store|完整命中复播通过；no-store 在 cache/stream/music/ 新增文件 0 个且断解析端不复用|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-16.b|AVD+JVM|无期限、凭据头、no-store 双播 + 全盘扫描，配合单测明确期限与并发过期合并|三组均不跨次复用（resolves=2），9 个缓存元数据文件、队列快照与 logcat 零凭据/URL 泄漏；期限零解析与过期合并见单测|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-18.b|AVD+SimpleCache|预取长文件后前台选别曲，网络切换取消见单测|预取读量精确 524288 B（切 C 后增量 0 B），前台 Track C 228 ms 起播 pos=0 无打断|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-20.b|AVD Debug+Release|五平台各取一首，含敏感 extra、脚本失效和显式系统恢复|no_backup 快照保留 5 平台且零敏感字段，脚本篡改重启点播 resolve=0 无隐式换源；R8 恢复见 queue.txt|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-24.b|AVD+MockEngine|网易云真实公开歌单 18480969427（24 首）导入比对上游 trackIds，缺失受限由单测覆盖|导入 24/24 首与上游 trackIds 顺序 100% 逐 ID 一致；缺失受限保护见 PlaylistSnapshotGuardTest|[emulator-13checks.md](verification/emulator-13checks.md)|PASS|
|V-29.b|临时Git|混合英文历史、重命名、待发旧摘要及缺控制许可|历史混合中文补录、跨目录重命名、旧摘要和控制权限反例通过，无远端副作用|[delivery.txt](verification/delivery.txt)|PASS|
|V-15.b|SimpleCache|两种文件等长、强 ETag 相同，最终 URI 不同|同长度同强 ETag 跨最终地址拒绝拼接，重新打开逐字节等于新文件|[tests.txt](verification/tests.txt)|PASS|
|V-19.b|Desktop+Android|预解析持锁不返回时前台点第三首，保持预解析阻塞|预解析阻塞时前台独立返回，第二后台任务未占槽，取消关闭独立实例，前台与清空竞态通过|[tests.txt](verification/tests.txt)|PASS|
|V-20.c|Release|稳定播放超过两个 5 秒周期，直接终止，另注入上首晚写|B 播放 33991 至 46002 ms 强停，重启仍为 B 暂停 00:44，串行写入及旧实例隔离通过|[restart.txt](verification/restart.txt)|PASS|
|V-27.b|MockEngine|网易云有旧卡时依次返回 200 缺 playlists 字段的空对象及合法 playlists 空数组，其他平台按对应结构复测|五个平台真实适配器均区分缺字段与空数组，结合失败保留和空态 UI 回归通过|[tests.txt](verification/tests.txt)|PASS|
|V-28.b|临时Git|批准预览后分别将历史和当前 PR 改为另一条合法中文、替换产物 ID、删除批准记录|历史及当前说明替换、产物 ID 变化和删除审批记录均阻断，原样回放成功|[delivery.txt](verification/delivery.txt)|PASS|

43 项必测全部 PASS（含经用户授权在 Android 16 AVD 补跑闭环的 13 项与独立三角色复核）。

|门禁|证据|结果|
|---|---|---|
|规格对齐|批准指纹 cc4ac931、spec-check、spec-review-check（avd-prod/avd-tech/avd-qa 全通过）与 spec-diff|PASS|
|合入任务|T-1 至 T-14 全部勾选完成|PASS|
|需求追踪|12 项 AC、29 场景、43 项用例逐项 PASS 并附可复核证据|PASS|
|合规与资源|make pre-merge、make test-delivery、R8、缓存清理、沙箱取消、脱敏扫描（9 缓存文件/快照/logcat 零泄漏）通过，AVD 与服务已清理|PASS|
|验证执行|164 项 Android/KMP 单测 + 53 项交付隔离测试 + AVD 13 项补充实测全部通过|PASS|

## 性能边界与回退

五平台受控结果衡量目录取样与模拟解析，受控整批耗时中位数从 5.02 s 降至 2.01 s。本轮未在实体真机做 20 轮外放录音首响统计，亦未覆盖实体机外放人耳残音、物理 SIM 蜂窝与系统计费网切换，以及线上有损容器、CDN 重定向与真机硬解差异，保留默认首缓冲，不宣称真实公网固定提速百分比。进程内索引仅对公开、不可变、无查询参数、有新鲜期和可信版本的响应复用，普通带签名短链按设计每次重新校验。

回退路径：可按 `plan.md` 分别关闭预取、直链复用与在线缓存，保留原离线文件；播放器与服务一起撤回，停止读写队列快照，不删除歌单与下载；歌单补页回退仍保护旧只读快照；工作流和脚本同批回退，旧审批不得复用。本单以 `--merge --control --policy skip` 合入，不触发 ECS 部署或本单 Android 发版。
