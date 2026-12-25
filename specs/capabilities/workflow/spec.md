# 需求调查与审批

基线 96e0a7f。依据 kirastream-spec-flow 和 test_spec_flow.py。原检查只核对 Full 的摘要与关键词，无法判断证据有效性。

### workflow.review
Full 需独立审阅，草稿交给用户后停止。仅自审时只能讨论。普通 Lite 允许作者复核。
- 保留 | 只读咨询或追问 | 收到问题 | 只解释，不更改文件或审批状态
- 保留 | 普通 Lite | 交稿 | 作者自审反例后用普通消息提交草稿并停下

### workflow.independent-review
Full 先有可追溯调研，再独立审阅产品、技术和测试。高风险或性能、架构先独立复查调研。严重问题解决并复核后才可正式交稿，用户批准才可实施。普通 Lite 保留自审，复杂 Lite 需独立综合复核。所有需批准的草稿均以普通消息附路径交稿后立即结束本轮，不弹窗、不等待中实施。
- 保留 | 只读咨询或追问 | 收到问题 | 只解释，不更改文件或审批状态
- 保留 | 普通 Lite | 交稿 | 作者自审反例后用普通消息提交草稿并停下
- 正常 | 高风险 Full | 先独立复核调研，再并行检查同版材料 | 可区分调研和三类正式评审，仍需用户明确批准
- 失败 | Full 或复杂 Lite 仅自审、严重项未解决或摘要过期 | 尝试交稿和归档 | 阻止晋级，保留原材料
- 边界 | Full 评审通过，尚未获用户批准 | 交付草稿 | 普通消息给链接后立即结束，状态为 DRAFT，无弹窗、默认同意或后续实施
- 边界 | 同一 Lite 范例 | 切换普通与复杂档位 | 普通允许自审，复杂仅自审时只可讨论，独立复核后可交稿

### workflow.evidence
明确目标的离线命令核对引用、结论、版本和未决项。证据变化使旧评审失效。Hook 只提示当前步骤，不替用户授权。
- 边界 | 仅有调研文件 | 运行提醒和显式检查 | 提醒调查阶段，不索取后续材料
- 失败 | 源码行不存在、缺实验、关键假设未解或证据变动 | 核查证据并尝试沿用旧结论 | 定位错误并要求补查或重审
- 正常 | 真实有效的证据与非阻塞未知 | 执行结构检查 | 保留未知边界，通过可判定项，禁止自动授权
- 失败 | 断开的记录行、失效批准摘要或后加的必测项 | 执行检查 | 不得漏掉退回意见、关键未知及测试变化

### workflow.scope
Lite 与 Full 在验收设计前记录原话、约束和最小行为。普通 Lite 自查，复杂 Lite 及 Full 先由独立读者仅据原始输入定界，回传后再对照候选。后续评审反查交付行为，建议保留来源。仅交稿的请求以普通消息交稿后停下。
- 正常 | 仅给故障和限制 | 独立读者先定界再看候选 | 逐项指出不能由证据推出的产品行为，保留必要保护
- 保留 | 普通 Lite 和已确认的提议 | 作者自查 | 无需独立读者，保留原提议及其独立确认出处
- 边界 | 沿用相同目标编号却偷偷改写验收 | 遮住作者理由对照原话 | 读者必须退回越界行为，不能用脚本绿灯代替语义核对

### workflow.scope-check
Hook 分阶段只提醒。显式命令核对来源、必要性字段、独立范围摘要和交付引用。未确认提议、未知及未决引用不能成为验收、任务、测试或归档。读者核对语义、来源真实性与授权。
- 失败 | 未知、读者建议、未决或未验证引用 | 直接写入交付 | 命令非零，指出文件和引用
- 正常 | 定义必要保护 | 有直接目标和两项论证，或缺其中之一 | 仅完整的记录能过结构检查
- 边界 | 仅完成范围材料 | 触发提醒及检查，随后改动范围 | 提醒不阻断，早期检查无需后置文件，旧范围结论失效
- 失败 | 验收改为无依据行为 | 用旧指纹申请归档 | 不移动或覆盖材料

### workflow.push-pr
同仓任务推送后，开发机离线也能建立唯一 PR，自动生成说明、策略与检查，更新不破坏人工内容。
- 正常 | 已确认含补丁的任务 | 首次推送后断开开发机 | 自动填好一单、一个策略、真实 CI 无需点批准
- 边界 | 重复事件、手工 PR 或非任务推送 | 重投或补提交 | 不重复开单、不覆盖手工内容、不误接管

### workflow.merge-policy
主干强制 PR 和当前必需检查，合并与发布分别核对授权。仅合入确认过的内容，替换、乱序或并发不得用旧结论。
- 正常 | 仅合并获准且无需部署 | 当前三项 CI 和授权门禁成功 | 无人值守合并、删远端、跳过发版
- 失败 | 普通推送、过期授权或必需检查异常 | 尝试直推、换头或绕开检查 | 合并前阻止，给出具体原因
- 边界 | 并发任务或同一提交修改发布信息 | 旧结果迟到或主干前进 | 重新核验，过期结果不能起效

### workflow.release-continuity
保留删远端、签名发布、版本标签和独立部署，按授权执行，恢复时不重复发布。
- 保留 | 合并和发版均获准 | 主干通过检查 | 版本、标签目标、签名、公开附件和 OTA 一致
- 失败 | 公开附件校验或 OTA 失败 | 重跑本次发布 | 保留原版本和可恢复状态，不重复打包发布已公开的版本
- 边界 | 命中既有部署路径 | 有或没有部署许可 | 无许可停在合并前，有许可跟踪独立部署结果
- 失败 | 合入后因代码问题部署持续失败 | 维护者授权替代修复 | 原单停止重试，只放行经授权且通过检查的修复单，保留两单结果

### workflow.delivery-result
任务维护者在 GitHub 获知等待、成功或失败的位置、影响和下一步。
- 正常 | 维护者已指定 | 只合并或发布全部成功 | 能在站内看到真实结果与链接
- 失败 | 建单失败、检查失败或部分上线 | 任务停止或恢复 | 失败有入口，已发生的副作用可辨，恢复后无过期成功消息

### workflow.delivery-guidance
规范、Skill、Hook 和命令行采用同一授权与验收规则，缺少本地提示仍能安全交付。
- 保留 | 草稿、已授权或 Hook 不可用 | 请求交稿或推送 | 草稿停下，提醒不阻塞，命令行和远端均按授权工作

### workflow.local-cleanup
明确开始新开发任务时，在动手修改前自动检查并回收同仓已合入主干、最新提交相符且已空闲的本地任务分支。保留无法核实或仍被使用的分支，说明结果。
- 正常 | 当前在干净主干，存在多个已合入且空闲的旧分支 | 开始新任务 | 从最新主干创建，普通及压缩合并分支自动回收，结果可追溯
- 边界 | 电脑仍在干净且已确认合入的旧任务 | 创建并切换新分支 | 先切换后清理，创建失败时保留原分支
- 保留 | 当前未完成、工作区不干净、其他工作树占用或处于 Git 操作中 | 请求新任务 | 不打断未完成工作，不删占用分支、工作树和保护引用
- 边界 | 无可靠合入证明、存在新提交或同名冲突 | 自动核对 | 只删除证据完整的任务，列出跳过原因
- 失败 | 远端不可用或凭据、查询、分页失败 | 启动任务 | 不使用过期结果删除，清理故障不妨碍从已核实主干开始开发
- 失败 | 校验后分支、工作树或主干变化，或两个入口并发 | 提交删除 | 变化对象保留，重复运行不重复删除或报假成功

### workflow.local-entry
开发规范、Skill 和非阻塞 Hook 指向同一新任务入口。只读问答、继续原任务不自动清理，保留原有人工核对方式。
- 正常 | 有或没有 Hook | 助手开始开发 | 两种路径都调用统一入口，规范与提示一致，用户无需额外清理命令
- 保留 | 只读咨询、继续原任务或人工预览 | 运行对应入口 | 不自动删分支，手工预览和指定提交清理能力保留

### workflow.kmp-module-boundary
`apps/android` 在保留 `:app` 目录位置、包名与 APK 输出路径不变的前提下配置为 KMP 多模块 Gradle 工程并新增 `:core-anime`（独立 `android.namespace` 与 `JVM_17`），同时声明 `androidTarget`、`jvm("desktop")`、`iosArm64` 与 `iosSimulatorArm64` 四个目标，由 `:app` 依赖 `:core-anime`，且 `:core-anime` 在 macOS 本地可独立通过四端编译检查、在 Android 与 Desktop JVM 上独立运行单测
- 正常 | `apps/android` 已新增 `:core-anime` KMP 模块并由 `:app` 依赖 | 在 macOS 本地执行 `:core-anime` Android/Desktop/iOS 四端编译与 Android/Desktop 单测，并检查 `:app` 构建 | 四端编译任务与 Android/Desktop 单测均成功，`:app` 产出路径保持 `apps/android/app/build/outputs/apk/release/app-release.apk`
- 边界 | 某开发者在 `:core-anime/src/commonMain` 中误引入 `android.*`、`androidx.*`、`java.*`、`javax.*`、`retrofit2.*`、`okhttp3.*` 或 `org.jsoup.*` | 执行 `commonMain` 多目标编译（含 Desktop / iOS）与静态边界扫描 | 编译器与静态扫描立即报错阻止合入，确保共享层隔离边界不可被静默穿透

### workflow.ci-release-and-r8-gates
保持既有 Android 自动发版与 OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）及 `make pre-merge`（含现有 `apps/desktop` Electron）零退化；`proguard-rules.pro` 补齐 Ktor/`slf4j`/`kotlinx.io`/`kotlin.Metadata` 与全部迁移后 DTO 保护规则，使 `:app:assembleRelease` R8 混淆构建成功、R8 映射核验关键序列化器与 `KiraSniffJsBridge` 留存、且 Release APK 的 `classes*.dex` 仍包含注入的生产 API URL；`.github/workflows/ci.yml` 的 `android-gate`（由 `release-android.yml` `publish.needs` 依赖）在 Ubuntu 宿主机增量运行 `:core-anime:desktopTest :core-anime:testDebugUnitTest` 与既有 `:app` 任务
- 正常 | 传入带正式域名 `-PKIRASTREAM_API_URL=https://api.example.com/` 执行 `:app:assembleRelease` 并运行 `make pre-merge` | 检查 Release APK 构建、R8 `usage.txt`/`mapping.txt`、`classes*.dex` 与 `make pre-merge` | R8 混淆构建成功且关键 DTO 序列化器与 `KiraSniffJsBridge` 留存，`classes*.dex` 包含 `https://api.example.com/`，`make pre-merge` 全绿
- 保留 | 在 Ubuntu Linux CI（`android-gate`）环境下执行 `.github/workflows/ci.yml` 配置的 Gradle 任务集合 | 核查 `ci.yml` 任务配置并在本地预演相同命令序列 | `:core-anime:desktopTest`、`:core-anime:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:assembleRelease` 全部执行且不在 Linux 强跑 iOS 编译任务

### workflow.android-notes
Android 用户更新说明只含客户端影响的中文内容，签署、预览与发布结果一致。
- 正常 | 有纯后端、客户端、混合及重复历史条目 | 在隔离仓库执行自动和手工发布预览及模拟发布 | 排除纯服务和工程项，混合只留客户端，按先后去重，签名摘要与展示一致
- 边界 | 英文标题、缺说明、篡改、不可读差异或旧版续发 | 模拟签署、改聚合结果及恢复已发布版本 | 新发布缺合格说明或核验失败即阻断，不回填提交标题，不改已发布元数据

### workflow.macos-packaging-and-verification
落地 Apple Silicon（`arm64`）原生打包（`.app`/`.dmg`）、LGPL 动态库合规校验与分层本地实测验证闭环：构建并产出原生 `arm64` `.app` 应用包与 `.dmg` 安装镜像，嵌入精简 Swift/JNI 媒体会话桥接库、固定版本与 SHA-256 的 18 个松散可替换 LGPL `libmpv` 动态库（仅落构建目录、全部剥离 `/nix/store` `LC_RPATH` 并补齐 `@loader_path` 重签）、`quickjs-kt` 运行时与跨端对齐的 `jlink` 模块集及 UTF-8 JVM 参数，随包附带 `LGPL-2.1.txt`、`LGPL-3.0.txt` 与 `THIRD_PARTY_NOTICES.txt`（含对应源码/构建配方出处与 macOS 替换重签说明）；统一 `Info.plist` `LSMinimumSystemVersion=13.0`、全部自编 `.dylib` Mach-O `minos == 13.0` 与全部 18 个 `libmpv` `.dylib` `minos <= 13.0`；打包产物及挂载 `.dmg` 只读卷内 `.app` 均通过全量 20 个 `.dylib` `file`/`lipo`（`arm64`）、`vtool`/`otool -l`/`otool -L`（零 `/nix/store`、`/opt/homebrew`、`/usr/local` 或 `/Users/` 路径，且 `LC_RPATH` 含 `@loader_path`）、`codesign --verify --deep --strict`、`hdiutil verify` 及零 `test-only` 残留的正式诊断入口冷启健康校验（清空 `DYLD_*` 与隔离 `HOME`，实证自卷内 `resources/` 加载自编桥接库、`libmpv` 含 `-Dgpl=false` 无 `-Dgpl=true`、`libavcodec` `avcodec_license()` 以 `LGPL` 开头且无 `--enable-gpl`/`--enable-nonfree`、原生 `QuickJs`、`sqlite-jdbc` 在只读 `.dmg` 下提取至隔离缓存建库、以及 `GBK` 字符集与 TLS `SSLContext` 全部成功）；建立完整本地与合入验证闭环，包含 KMP 三核心 `desktopTest`（基线 `>=109` 零退化且断言 `executed > 0`）、桌面共享与 macOS 适配单测、1080p `libmpv` 帧输出定量吞吐/步长/回收测试、CI 同版 Gradle `8.10.2` 下对齐 `ci.yml` 的 Android 全量测试与 Debug/Release APK + 桌面联合构建回归、`check_kmp_boundaries.sh` 与 `make pre-merge` 全绿，并在交付报告如实单列自动化、本机打包与人工真机边界
- 正常 | 在 Apple Silicon macOS 完成精简原生桥接编译、固定 SHA-256 18 个 LGPL `libmpv` 动态库 RPATH 修复与桌面打包 | 产出 `.app` 与 `.dmg`，依次核查全部 20 个 `.dylib` 的 `file`/`lipo`、`vtool`/`otool -l`、`otool -L`、`Info.plist`、三份许可证声明文件（含源码/配方与替换重签说明）、`codesign --verify --deep --strict`、`hdiutil verify`，并挂载只读 `.dmg` 清空 `DYLD_*` 与隔离 `HOME` 调用正式诊断入口检验卷内 `.app` | 主程序与全部 20 个 `.dylib` 均为 `arm64`，`LSMinimumSystemVersion == 13.0`、自编 `minos == 13.0` 且 `libmpv` 18 库 `minos <= 13.0`；全量 `.dylib` 零 `/nix/store`、`/opt/homebrew`、`/usr/local`、`/Users/` 且含 `@loader_path`；三份许可证与声明文件齐全；直出 `.app` 与只读 `.dmg` 卷内 `.app` 签名及镜像校验全过；冷启自卷内 `resources/` 加载桥接库、`libmpv`（`-Dgpl=false` 无 `-Dgpl=true`）、`libavcodec`（`LGPL` 无 `--enable-gpl`/`--enable-nonfree`）、原生 `QuickJs`、`sqlite-jdbc` 建库查询、`GBK` 字符集与 TLS `SSLContext` 全成功且零 `test-only` 生产路径
- 边界 | 核对本机 Homebrew JDK 门禁开关与合规 JDK 边界说明；在 854×480 彩条（非 64 字节对齐）、720p→1080p 变分辨率及 1080p 连续视频帧样本上运行 `libmpv` `SW "bgr0"` -> Skia `BGRA_8888` 端到端帧输出基准 | 执行多行垂直对齐步长/色彩校验、ABR 实际分辨率切换与 1080p 连续帧端到端性能及回收压测 | 854×480 顶/中/底同列对齐无斜切且红蓝通道准确（零 RB 反转）；720p→1080p 实际输出帧尺寸由 `1280×720` 切换为 `1920×1080` 且像素非零无越界；1080p 端到端单帧 P95 `< 16.6ms`（P50/P95/Max 与宿主机型记入 `report.md`）、停止后双实例 `libmpv`/渲染上下文与堆外缓冲计数归零且 RSS 增量 `< 32 MB`；清晰区分本地 Homebrew JDK 开关与 CI 合规 JDK 环境边界
