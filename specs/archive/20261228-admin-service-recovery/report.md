# Admin 单服务恢复验收

Digest: d31c9e577206f6820753e61e649c26ba1e948d2567c6b79db877e8e0c5b2f6bb

2026-12-29 在 `chore/admin-recovery-live`（主干 `c7248c97960059c37fc4ece93d4c650faf5310e7`）复验。原批准范围和 16 条断言不变，迁移与独立复核见[审阅记录](review.md)。保留[前次 16 项摘要](checks/isolated-docker-drill.md)，本表依据[本轮隔离记录](checks/current-drill.md)、[回归测试](../../../.agents/scripts/test_admin_recovery.py)和[恢复手册](../../../docs/guidance/admin-recovery.md)。未对生产执行任何操作。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS arm64 工作树|12 份工作流、两份 Compose、Web 占位预检、Admin 构建|未接入 Admin 工作流或新环境。Web 缺少 package.json 仍被拒绝。Vite 成功构建 1637 个模块|test_v1a、check-isolation、actionlint、npm build|PASS|
|V-2.a|本机离线|ECS 文件、仅 build 样例、缺任一原件或用 Web 代替|拒绝无 admin、无实例、缺配置、无可信清单或预拉镜像、站点冒充等输入，零替换|test_v2a|PASS|
|V-3.a|隔离 Docker 和受控命令回放|错主机、上下文、项目、尝试、容器、平台、双实例或指纹漂移|错项目在写入前停止。同名双实例拒绝。配置对象、路径、文件名和 JSON 文本对相同漂移返回指纹不符|test_v3a、test_multiple_admin_containers、[隔离记录](checks/current-drill.md)|PASS|
|V-4.a|真实 Compose 渲染和锁内回放|错仓、跨端许可、撤权、锁冲突、代理端口变更或缺字段|未获得完整许可时零写入。代理端口改为 51990:80 即使覆盖前后相同也拒绝。重复操作未删原锁|test_v4a、test_v10c/g、test_duplicate_attempt|PASS|
|V-10.a|隔离 API 与受控回放|缺字段、布尔冒充数值、策略不符或核验期间 API 更换|字段与鉴权不符即停。API 实例变动须重查，禁止逆向修改 API 或依赖|test_v10a、test_v10c|PASS|
|V-10.b|真实 Vite 与 Chrome、CORS 失败对照|固化错误 API 地址，独立受限探测成功|错误包可渲染但概览目标错误，CDP 拦截且拒绝连接。正确包命中预期目标，CORS 失败对照被拒绝|test_v10b、[浏览器记录](checks/current-drill.md)|PASS|
|V-10.c|一次性 Docker Compose、Caddy 2 和 Go API|基准项目含 build，两版按摘要预拉，先错项目再切换|错项目零写入。定向 up 仅替换 admin，镜像 ID 和配置哈希符合预期，五个兄弟容器与原配置保持不变，零构建|test_v10c、[切换记录](checks/current-drill.md)|PASS|
|V-10.d|源站、代理和双回环|源站对照外部入口，注入缓存、缺 JS、错 CSS、200 HTML 及额外引用|两版均命中三份资源的类型、路径和摘要，页面渲染。所有故障均拒绝，未抓取清单外路径|test_v10d、test_untrusted_entry、[资源摘要](checks/current-drill.md)|PASS|
|V-10.e|令牌保护的 Go API|缺令牌、错令牌和受限端有效令牌|依次得到 401 UNAUTHORIZED、401 UNAUTHORIZED、200。serverVersion 为 1.5.11，filterWordCount 为 5，其余五项为 0|test_v10e_and_v10h、[鉴权记录](checks/current-drill.md)|PASS|
|V-10.f|无令牌 Go API 和独立登录层回环对照|按原策略分别验读|无令牌 200。登录层无会话 401、有效会话 200，未将受限端读取误报为浏览器登录。写入为零，计数不变|test_v10f、[鉴权记录](checks/current-drill.md)|PASS|
|V-10.g|真实 Compose 复原与回放|外部入口核验失败，另测已接管、原件不兼容、复原失败及丢锁|安全分支复原一次，重新命中原镜像、入口、资源及只读概览。不安全分支停止。写入期间失权冻结且不补偿|test_v10g、[复原记录](checks/current-drill.md)|PASS|
|V-10.h|Chrome 与受限端对照|原本受限及原可读后退化|浏览器未获得令牌，页面统计不可读，受限端可读。原可读变不可读判失败|test_v10e_and_v10h、[浏览器记录](checks/current-drill.md)|PASS|
|V-10.i|双回环 HTTP 服务|首跳或已带授权时收到 302、307|四组均首跳拒绝，第二主机请求及带令牌请求均为 0，报告无正文或令牌|test_v10i、test_require_explicit_authorization|PASS|
|V-10.j|真实 Chrome CDP、Caddy、Go API|先非执行取资源，再开启网络白名单后加载原始页面和轮询|实际 API 日志只含概览 GET 和预检。历史、词表、索引及写方法均为 0。无隔离条件的对照拒绝加载|test_v10j、[服务端计数](checks/current-drill.md)|PASS|
|V-11.a|本地状态回放|断线、丢回执、重复和错目标通知、后继先完成|未知冻结，已切换仅复核，重复与错误目标忽略，后继未被覆盖|test_v11a|PASS|
|V-11.b|互斥锁、在途回放和隔离环境|撤权、取消、锁换主与退出|停止本端新动作并保留原尝试。写后失权不重放，不删后继锁。浏览器、临时材料和一次性 VM 回收|test_v11b、test_duplicate_attempt、[清理记录](checks/current-drill.md)|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|research-check、spec-review-check 的调研、范围及方案阶段与 spec-check、spec-diff 均确认同版|PASS|
|合入任务|T-1 至 T-6 完成。确认未触及 ECS、工作流或客户端代码，交付设施授权须单独核对|PASS|
|需求追踪|AC-1、S-1 至 S-7 对应上表全部 16 条断言。独立部署、登录改造、生产恢复均不在交付范围|PASS|
|合规与资源|合规扫描零违规。未改 API、鉴权、存储、线上配置、工作流或受保护环境。仅使用隔离演练材料|PASS|
|验证执行|全部 16 项通过。流程测试 269 项、工作区测试 41 项、Admin 构建、actionlint、快速和全量门禁通过，命令见下表|PASS|

## 本地命令与计数

|命令|结果|
|---|---|
|`make test-agent-check test-lifecycle test-delivery`|84 项流程检查与 185 项生命周期测试通过。后者含交付 64、生命周期 20、多端 10、CI 9、OTA 53、分支 9、Admin 20。交付作为前置目标仅计一次|
|`make test-project-status`|41 项通过|
|`python3 -B .agents/scripts/test_admin_recovery.py`|本机 20 项通过。另用包含所需 Python 模块、工作流与 Compose 文件的干净临时目录复跑 20 项通过。该目录没有前端依赖和 Docker CLI，仅检验离线与回环路径|
|`actionlint`、`node --check .agents/scripts/admin_browser_drill.mjs`、`npm --workspace=@kirastream/admin run build`|actionlint 1.7.7 检查 12 份工作流无诊断，浏览器脚本语法及 Vite 构建通过|
|`make test-quick`、`make pre-merge`|Go vet、6 个含测试包的 race 测试、共享类型与 Admin 类型检查、合规扫描和 2 项 Vitest 通过|
|`make research-check`、`make spec-check`、`make spec-diff`、`make spec-review-check`|指定本变更核对调研、范围、独立方案、单条能力新增以及七个场景，无额外范围|

## 限制与回退

- 在主干已有的图片缓存 60 ms TTL 用例间歇观察到 MISS，两轮定向重复各三次、各有两次出现同一现象。最终以 `GOMAXPROCS=3 GOFLAGS=-p=1` 按顺序重跑 `make test-quick` 和 `make pre-merge` 全部通过。未改动代理代码或测试。macOS 链接器输出 LC_DYSYMTAB 警告。Go 的 seeder、server、domain 和 singleflight 包无测试文件，未计为有效单测。
- 真实实例、镜像可得性、权限、实际登录层与代理配置需按目标单独核查。受限核验记录由操作方提供，工具不授予许可，也无法替代外部写者的互斥。演练不证明生产恢复或发布成功。
- 停用时停止本端新操作，先核对在途实例。可通过回退本次工具、测试接入与手册撤销入口。已切换实例须按手册单独判断复原资格，禁止连带重建其他服务。
