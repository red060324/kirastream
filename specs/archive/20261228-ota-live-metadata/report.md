# Android 更新信息独立生效的验收记录

Digest: bb8bb5075d44895ff67c787ade8dd2689c9103d7a8bd86ce604325f2abdd24ad

## 2026-12-29 交付范围更新

本次交付获准归档并签署 #89，合入交付流程和后端改动，在空闲时先部署兼容 API，再切换外置更新信息。切换前分别复核房间、在途写入和弹幕持久化。出现异常则停止推进并保护原服务。验证通过后恢复自动交付。Android 继续使用 1.8.4，版本码 174，不发布新包。

镜像仓库沿用现有配置，本次不新增账号或调整镜像仓库权限。独立只读凭据另行处理。宿主公钥、受限命令、角色隔离和旧入口撤销已核对。原签署和公开发行资料分别核验，原始说明、标签、提交、安装包身份与线上四字段一致。生产部署和模式切换以合入后的运行记录与宿主回查为准。

## 2026-12-29 首次拆分时的交付边界

独立分支基于 #88 合入后的 `335e0acc`。本次只推 PR 验证，保留活动提案。没有合并、部署、发版、切换生产、修改环境策略或凭据的授权。GitHub 的交付签署与需求评审分开核对。当前主干保持现有更新路径。

规格与调研只替换分支名和基线。Go 服务、快照存储、Dockerfile 与 Compose 沿用原版。两份工作流保留现行串行协调、主干核对、预览和六项具名输入。只提取本项依赖的镜像复用、实际部署回执和 Android 制品核验，未接入并行合入队列或新的 CI 分流。GitHub 的工作流检查不等于生产启用。

- V-1.a 通过 [草稿交叉核验](../../../.agents/scripts/test_delivery_draft.py) 补测整套 APK、校验文件和说明同时被替换的情形。即使三者互相一致，也必须与本次构建记录完全相同。15 项草稿、Android 与发布回归在本地临时副本通过。
- V-3.a 和 V-7.a 通过 [发布路径](../../../.agents/scripts/test_ota_release.py) 核对单发 Android 不要求 API 部署，混合路径则核对执行尝试、镜像、容器镜像 ID 和完整分页。[镜像重试](../../../.agents/scripts/test_ota_registry.py) 核对推送丢回执时复用原摘要，记录不完整或标签异常时拒绝重复推送。
- 临时 Git 副本的 33 份代码、测试、工作流和说明文件逐字节一致，Makefile 追加的 OTA 测试命令一致。Go 竞态检查、Linux amd64 交叉编译、Gradle 8.10.2 的 `AppUpdaterTest` 三项验证通过。仓库、ecs-production 和 android-production 的变量列表均未见 `ECS_HOST_KEY`，无法凭本地验证确认真实宿主挂载、旧会话隔离或兼容镜像状态。

### 拆分复审中的补充实测

2026-12-29 在独立工作树复跑 53 项 OTA 回归。用 `python3 -B -m unittest discover -v -s .agents/scripts -p 'test_ota*.py'` 复查。新增反例纳入原有验收项。

- V-1.a 和 V-7.a 在 [制品验证](../../../.agents/scripts/test_ota_release.py) 中分别替换或移除公开附件、复用编号、改变上传状态，并在外部探测过程中删除 APK。准备或确认被拦截，已待验的版本不被错误确认。只读提取正式版 `android-v1.8.4` 的公开清单、校验文件及 `release.json` 复核，三个摘要及说明格式匹配。此次只核对附件契约，未重签或重新发布。
- V-3.a 和 V-7.a 在查询部署回执期间删除公开 APK。首次准备和已公开恢复两条路径均只读宿主状态，操作记录及版本不变。另在独立副本中将最后的附件复核限制为仅在确认前执行，新增测试的两条路径均能检出异常。
- V-3.a 和 V-7.a 对照完整空列表与缺页、错误尝试，只有尚未出现的部署记录和已知在途状态可等待。[部署恢复测试](../../../.agents/scripts/test_ota_recovery.py) 让正常应答缺字段、版本漂移或私有提交回执不匹配，不产生成功输出。正常回复和丢失回复都只做一次只读回查，部署请求仅一次。
- V-7.a 和 V-8.a 用 [宿主测试](../../../.agents/scripts/test_ota_host.py) 模拟进程重开、旧回执重放、其他运行接管和新代写入前中断。原任务的新尝试能恢复同代，旧尝试无法重领回执，缺失或损坏的在途操作记录不放行。发布工作流的真实摘要脚本另测首次公开、已公开续发、回复不明、准备和确认失败与未公开对照。
- V-4.a、V-6.a 和 V-6.b 在 macOS 临时副本中以当前测试用户写入私有目录。使用 Go 竞态检测编译实际 OTA 仓储、服务、版本处理器与健康处理器，接入回环 `httptest`，通过本版 Python Store 执行 12 次准备与确认。两轮分别有 1,795 和 1,309 次并发读取，每轮 6 个读者、13 代、48 次额外定点检查。同轮 PID 保持不变，未见拼接或倒退。另重启两次核对坏副本和旧指针，冷启两份副本均坏、下界损坏均返回 503，恢复可信副本后可读。这项实测不覆盖生产 UID、容器、SSH 或受限密钥。
- V-7.a 和 V-8.a 另做 12 次宿主进程中断测试。分别在操作记录、主快照、恢复快照、待确认状态、活动指针、确认状态原子替换的前后退出。每例启动独立 Go 进程，保留原磁盘目录并重开 Python 宿主。先核对 HTTP 响应为完整旧值或新值，已有操作记录时拒绝其他任务和更早尝试。原运行第 3 次尝试均在第 2 代确认 1.8.9，旧确认回执不能重放。Go 进程持续运行，未请求重建。容器身份使用本地适配器，此轮未连接生产或重建真实容器。

独立分支的 `make test-agent-check test-lifecycle test-project-status` 合计 290 项通过，分别为流程 84、生命周期及交付 165、项目进度 41 项，包含上述 53 项 OTA 回归。`make test-quick pre-merge`、KMP 边界检查和 `actionlint` 通过。

## 2026-12-28 原始验收

以下为原工作树在 `c56ad2f85` 上的完整实测与后续隔离演练，计数按当时组合的变更记录。容器和签名演练沿用原始证据。

2026-12-28 在 `chore/platform-delivery-isolation` 上验收。隔离主机从 `v1.8.0` 环境值切到同值快照，单发 `android-v1.8.1` 时 API 容器和进程均保持运行。后续故障演练恢复到 `1.8.13`，无在途代。实际生产仍需单独批准安装、冻结、权限收回、兼容部署和启用，详见[宿主接入与恢复](../../../docs/guidance/ota-live.md)。

## 逐项实测

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|临时发行列表、Android SDK 34.0.0 工具与一次性本地签名 APK|多页 Android、桌面、草稿与预发布，替换包名、签名、版本、服务地址、标签目标或摘要|选中 1.8.10，版本码 171 增到 172，下一补丁 1.8.11。仅分页查询。有效 APK 通过，错误样本均停在写入前|下方签名演练，test_ota_release.ProbeTests 分页与标签用例，test_delivery_recovery.ReleaseVerification|PASS|
|V-2.a|v1.8.0 和本树 AppUpdater 源码分别编译，JVM 拦截 HTTP|旧版发布页、新版 APK、交换地址|旧客户端保留两个镜像和原始直链，次级页仍拼 v 标签。当前客户端识别两种发布页。核验端拒绝交换地址|下方客户端演练，AppUpdaterTest，test_lifecycle.ReleaseTests.test_verify_ota_dual_state_and_mismatch|PASS|
|V-2.b|Go HTTP 与两版 JVM 客户端|默认值、空说明、无更新、releaseUrl 回退和直链|四个字符串、最低 0.1.0 和 JSON 媒体类型不变，GET 无认证或跳转，其他方法 405，旧回退保留|services/api/internal/transport/health_test.go TestAppVersionContract，客户端演练|PASS|
|V-3.a|隔离工作流、假任务历史、真实预检脚本|六项输入逐一移除，混合部署等待、失败、错误提交、错误尝试、缺回执及成功|缺任一首发输入都阻止发包，已公开恢复沿用恢复输入。仅同提交同次尝试且有镜像身份和健康证明时放行。主 CI 依赖、预览和分支清理回归通过|test_delivery_inputs 3 项，test_ota_release.ProbeTests.test_mixed_release_requires_exact_deployment_and_attempt，make test-lifecycle|PASS|
|V-3.b|本机 Python 3.9、隔离 Linux Python 3.12.3|四个宿主模块按 3.6 语法解析并核对受限 API，屏蔽 fcntl 导入版本函数，错误校验和与证书|语法、API 约束与无 POSIX 锁模块导入通过。错误校验和、证书均在 OTA 写入前失败|test_lifecycle.ReleaseTests.test_host_helpers_python36_and_windows_version_import，test_delivery_recovery 2 项|PASS|
|V-4.a|同配置 Compose 与 Go 竞态检测|常驻 API 从 1.8.0 切换到 1.8.1，同时读版本与健康并延迟旧代读取|7 次均健康，完整旧值 3 次、完整新值 4 次，后续只见新值。容器、进程及启动时间不变，生命周期事件和日常重建次数均为 0。迟到读无法覆盖新代|下方容器实测，TestOTAConcurrentCutover，HostTests.test_simultaneous_reordered_stale_and_idempotent|PASS|
|V-5.a|同配置 Compose、新旧 Go 二进制|旧环境导入，错误 UID、缺失或可写挂载、不可读文件、错误模式、仅有兼容标签的旧二进制、兼容镜像回退|错误条件均阻断。切换前后同值，兼容镜像和回退后均返回 1.8.2。投影后再启用，最终四字段与 1.8.13 完全一致|下方双模式演练，test_ota_host.DockerChecks 与 HostTests.test_transition_requires_matching_approval_and_readable_mount|PASS|
|V-5.b|独立 SSH 服务、回环 TLS 镜像仓库和真实宿主锁|旧任务排空、撤权、重试封锁、未知结果逐一缺证。旧密钥和旧脚本重放。暂存新 Compose 时 OTA 抢先完成|缺证时拒绝切换，旧操作写入为 0。拉取期间活动文件未变，重取锁后拒绝迟到部署。错误摘要、模式、提交或前置镜像均未替换|下方 SSH 演练，HostTests.test_bound_roles_freeze_drain_and_old_commands 和 test_deploy_stage_lock_and_compare_again|PASS|
|V-6.a|Go 故障注入与隔离容器|截断、超限、非法字段、摘要不符、权限与挂载错误、双份损坏、请求取消|暖进程只用已证同代副本或缓存，冷启动双份坏返回 503，普通健康仍正常。更高代损坏后不退回旧缓存。恢复同代后重新可读，错误无原文或路径|TestOTAFiles，TestOTASnapshotValidation，TestOTARecoveryAndFloor，TestAppVersionContract，容器故障演练|PASS|
|V-6.b|真实冷启动与文件回放|确认 N+1 后换回 N 的合法指针，同代改值、指针超前、下界缺失|重启仍为 1.8.1，未采信旧指针。同代冲突、无法证明的超前指针或缺失下界均拒绝。恢复可信原记录后再次正常|StoreTests.test_state_pointer_replay_and_missing_floor，TestOTARecoveryAndFloor，容器故障演练|PASS|
|V-7.a|实际写进程中断、模拟发布与恢复|五处替换前后共十次终止，另注入磁盘满、本机不符和外部超时|切换前可读旧值，切换后只按在途记录继续。十次原任务均恢复，进程不重启。模拟公开后超时仍待确认，新尝试拒绝旧回执。创建标签与公开各 1 次，恢复重新发布 0 次|下方中断实测，StoreTests.test_cutover_faults_and_durable_recovery 和 test_atomic_sync_and_failure_cleanup，PublicationTests.test_after_publication_timeout_then_resume_never_republishes|PASS|
|V-7.b|原始签署、受保护预览与公开记录夹具，同代快照损坏|原文、同标签重签异文、提交或摘要不同、地址漂移、公开正文末尾多换行|仅原签署且原公开正文逐字相同可恢复。重装同代双份后读回原文，未重建 API，公开记录未修改。其他组合均阻止确认|PublicationTests.test_original_signed_aggregate_and_public_record_both_required，StoreTests.test_current_and_pending_recovery，容器故障演练|PASS|
|V-7.c|本机与独立回环 HTTP 探测|每侧四字段逐项缺失、数值、空值、空串、错误版本及错误地址，另测异常健康与重复键|48 个回环反例全部拦截，包含最低版本 9.9.9、空说明和旧地址。两侧健康与原四字段完全相等时才可确认|test_ota_release.ProbeTests.test_each_omission_type_and_value_blocks_both_sides，下方回环实测|PASS|
|V-8.a|并发任务、共享文件锁、真实部署和 OTA 交错|两任务读取相同旧代后并发，旧恢复迟到、相同请求重复、非法内容和部署争锁|同时仅一方切换。原值重放幂等且无额外写入。低版本、同版异文、重复键、旧回执和迟到部署均被拒绝。锁可复用，未生效暂存清理完成|HostTests.test_simultaneous_reordered_stale_and_idempotent，HostTests.test_deploy_stage_lock_and_compare_again，StoreTests.test_untrusted_files_and_noncanonical_records|PASS|

## 实测环境与复核线索

### 签名与客户端

- 本地 `aapt`、`d8` 与 `apksigner` 生成带真实应用包名、版本 1.8.10、版本码 171 和测试服务地址的最小 APK。只在夹具内固定一天有效的测试证书。分别改用不匹配证书、不同包名、不同版本码、不同版本名、缺失地址及环回地址，六项均被 `release.check_apk` 拒绝。未使用发布私钥。
- 在 `apps/android` 运行 `gradle --offline --no-daemon --max-workers=2 :app:testDebugUnitTest --tests '*AppUpdaterTest'`，3 项通过。另取 `git show v1.8.0:apps/android/app/src/main/java/io/github/red060324/kirastream/data/update/AppUpdater.kt` 与同路径工作树源码分别用 Kotlin 2.1.0 编译，OkHttp 4.12 拦截请求，模拟已安装 1.8.0。新版直链产生 gh-proxy.org、ghfast.top 与直接下载三个候选。旧次级页仍生成 v1.8.1，新版生成 android-v1.8.1。旧版只保证主下载。两者均保留空说明、无更新和旧 releaseUrl 处理。
- 检查 `docs/api/openapi.yaml` 和 `packages/shared-types`，两处原本均未单列这个版本接口。对照 Go HTTP 输出与客户端实际解析，未修改公开字段、认证、客户端代码或其他平台契约。

### 容器、权限与回环实测

临时 Colima 独立主目录，禁用用户目录挂载及端口转发。Ubuntu 24.04.4 arm64、Docker 29.5.2、Compose 5.1.4、Python 3.12.3。Go 1.22.12 交叉编译本树与 Base `c56ad2f85` 的 Linux API，构造本地镜像。使用 `deploy/docker-compose.ecs.yml` 的 API 服务，内部网络、UID 10001、同宿主路径与只读挂载。只在临时夹具中将镜像仓库改成回环 TLS 地址，外部核验用独立回环端口。没有连接真实数据库、发行平台或生产主机。

- 首次部署和模式切换可重建。其后 1.8.0 → 1.8.1 的容器 ID 为 `6335a14eb307bad384d8eaa2be8191b39ff0fbde49ca8da4dc9a94b323664441`，PID 2393，开始时间 `2026-12-28T08:01:06.585307448Z`，重启计数 0。更新前后完全相同，Docker 的 start、die、restart、kill 事件均为 0。
- UID 0、漏挂状态目录、可写挂载和模式错误的容器逐一被拒。root 独占 0600 的状态文件导致读取 503。截断主快照后重启可用同代副本。双份损坏，暖进程保留已验值，重启后 503。同代修复恢复成功。丢失受保护状态时冷热均为 503，恢复独立留存的正确状态后恢复。回放旧指针重启仍为 1.8.1。
- 旧二进制镜像 `8e5188b5b5be…` 即使标签正确也无法在清空版本环境后读新快照，未替换活动容器。兼容镜像 `453748280d2c…` 部署成功，随后恢复上一兼容镜像 `fb1b99ec400a…`，两者的版本均为 1.8.2。多次投影到环境并重新启用，在 1.8.1、1.8.12 和 1.8.13 核对相同值。内外读数正确后才解除冻结和轮换标识。
- 回环 SSH 使用临时角色公钥与强制命令。两种角色可读状态。执行旧 Python 脚本、直接写文件、SCP 或交叉角色均返回 1，已撤销临时密钥返回 255，标记文件未创建，错误主机公钥被拒绝。真实受限命令完成 1.8.12 → 1.8.13，第 14 代，pending 为 false。两侧分别替换四字段中的一项，每项六种异常，共 48 个反例。全部测完后清理临时容器、卷、SSH、镜像仓库、测试密钥与虚拟机，独立配置下的虚拟机列表为空。

### 十次进程中断与恢复

每项记录写入前的补丁号、SIGKILL 后客户端所见补丁号、原任务恢复后的确认补丁号，均属 1.8 系列。宿主在两个副本就绪后将意图写进独立记录，新值从此可见。十轮 API 容器 `6b68e89cce68…`，PID 8037，开始时间 `2026-12-28T08:07:31.972440982Z` 均未变化。

|中断点|原子替换前终止|原子替换后终止|
|---|---|---|
|主快照|2 → 2 → 3|7 → 7 → 8|
|恢复副本|3 → 3 → 4|8 → 8 → 9|
|待验意图|4 → 4 → 5|9 → 10 → 10|
|活动指针|5 → 6 → 6|10 → 11 → 11|
|确认下界并清除意图|6 → 7 → 7|11 → 12 → 12|

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|与已批准 Digest 核对，保留原接口和历史标签，新增外置读取、同代恢复与原任务确认。范围和签署正文未改|PASS|
|合入任务|T-1 至 T-4 已完成。本报告记录首启、日常更新、旧写入隔离、回退与中断，并更新部署和恢复手册|PASS|
|需求追踪|AC-1 对应 V-1.a 至 V-3.b，AC-2 对应 V-4.a 至 V-6.b，AC-3 对应 V-7.a 至 V-8.a。共 8 个场景、14 项必测|PASS|
|合规与资源|仓储归一化错误，服务校验，HTTP 按请求读取。16 KiB 上限、关闭文件与限时互斥、只读挂载、受限身份。无新增数据库、缓存键或后台轮询。隔离环境已清理|PASS|
|验证执行|make test-quick、make pre-merge、make test-agent-check、make test-lifecycle 已在本工作树通过。另跑 OTA 19 项、ReleaseTests 15 项、交付输入 3 项、恢复 2 项、Android 3 项和 Go 竞态检测|PASS|

Go 竞态检测在 `services/api` 运行 `go test -race -ldflags="-linkmode=external" -run TestOTA -count=30 ./internal/repository ./internal/service`。早期并发测试暴露迟到读与新代缓存同时更新时可短暂返回不可用。将最后一次受保护状态读取和缓存发布串行化后，重复 30 轮通过。另以 `-run 'TestOTA|TestAppVersion|TestHealth' -count=2` 覆盖仓储、服务与 HTTP 三层。

## 与新版部署入口的集成复验

在另一台一次性 Ubuntu arm64 虚拟机，用本工作树的 Go 程序、只读挂载和精简 Compose 再测。首次部署成功后丢失应答，仅执行一次只读核实。相同运行第 2 次尝试不再拉取或重建容器，PID 与启动时间未变。OTA 从 1.8.0 切至 1.8.1 后，旧部署回执无法证明新状态。镜像切换中断回退到旧版，已确认更新仍有效。另在空白主机首启失败后，四种错误重试都在拉取前被挡住，正确重试安装一次并通过重启回读。

以上使用虚拟机内的本地镜像和请求转交，独立于前一组 SSH 试验。完整回归在 macOS、Ubuntu 分别通过 78 项流程与 250 项生命周期检查，其中 [OTA 回归](../../../.agents/scripts/test_ota_recovery.py) 所在套件共 38 项。执行 `python3 -B -m unittest discover -s .agents/scripts -p 'test_ota*.py'` 可复核离线部分。

## 边界与回退

- 这是隔离主机、回环端口、本地签名与模拟发行历史的验收。没有执行生产部署、GitHub 写入、真实权限收回或 Android 公开发包。生产目录权限、镜像和旧会话隔离必须另行取证。Python 3.6 以指定语法与 API 约束验证，Windows 场景以无 fcntl 导入验证。未在真实 Python 3.6、Windows 或手机上运行。SIGKILL 覆盖进程中断，未模拟物理断电。
- 生产启用前先排空旧权限，校对原签署和原公开记录，验证受保护目录、实际镜像身份和读端。外部超时保留待确认代，从原任务继续。证据不足时冻结两侧写入。回退优先同一确认代的兼容镜像，停用前须投影最新值并再次核实本机与外部响应。整机恢复须由独立发行历史核对最新版本。
