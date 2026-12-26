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

### workflow.web-deploy-and-gates
交付 `apps/web` 容器部署资产（仅交付独立 `apps/web/Dockerfile` 与配置 SPA `try_files` 回退、静态缓存头、`X-Content-Type-Options: nosniff` 与 `Referrer-Policy: no-referrer` 的 `nginx.conf`，记录同域反代 `/api/`+`/healthz`+WS `proxy_read_timeout >= 75s`+`X-Forwarded-For` 规范，不改动共享 `deploy/docker-compose.prod.yml`、`deploy/Caddyfile` 与线上 `deploy/docker-compose.ecs.yml`）与自动化验证门禁：更新 `package-lock.json` 并按 `apps/admin/Dockerfile` 4 文件隔离上下文核验锁文件兼容，`apps/web` 的 Vitest 单元与 DOM 集成测试（`.test.ts` 兼容 `compliance_scan.sh`）自动纳入 `make pre-merge` 与 CI，显式验证 `vite build` 生产构建零错误，并交付可复用 Playwright 浏览器 E2E 方案文档（不入仓脚本、不改动 `.github/workflows/ci.yml`）
- 正常 | 新增 `apps/web`、更新 `package-lock.json` 并编写 `apps/web/Dockerfile`、`apps/web/nginx.conf` 与反代/E2E 验证方案文档 | 执行 `make pre-merge`、`npm run build --workspace=@kirastream/web`，核对 `nginx.conf` 安全头、`try_files` 与首屏 chunk 不含 `hls.js`，并在仅含 `apps/admin/Dockerfile` 声明的 4 文件隔离临时目录运行 `npm ci --workspace=@kirastream/shared-types --workspace=@kirastream/admin --dry-run` | `make pre-merge` 与 `vite build` 退出码 0；`hls.js` 拆分为独立按需 chunk；`nginx.conf` 含 `try_files $uri $uri/ /index.html;`、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer` 与缓存头；`apps/admin` 4 文件隔离上下文 `npm ci` 兼容通过，共享 `deploy/` 与线上 `deploy/docker-compose.ecs.yml` 零改动
- 保留 | 核对 `Makefile`、`.github/workflows/{ci,deploy-backend}.yml` 与 `deploy/{docker-compose.ecs.yml,docker-compose.prod.yml,Caddyfile}` | 比对变更前后门禁与部署文件 | 既有 Go/Android/Admin/Desktop 门禁、自托管模板与 ECS 生产编排全部零改动零退化
