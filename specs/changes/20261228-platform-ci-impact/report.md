# 各端独立 CI 验证记录

Digest: 45e5b0ceab92af0a725975746e835eab29a766902fad59f2b34c8d9d63554ca5

2026-12-29，分支 `chore/platform-ci-impact`，主干 `c7248c97960059c37fc4ece93d4c650faf5310e7`，代码 `d1825d47892acd8b9c1602e7b5e46ca970c9ca1e`。当前保持 **APPROVED** 和 **shadow**。公共与桌面步骤仍全跑，尚未切换受管门禁或允许免跑。部署、发布、队列及线上保护设置未调整。

[调研附件](evidence/baseline.txt)来自 c56ad2f，仅供历史对照。[复核记录](review.md)列出迁移前后摘要。19 项必测中 15 项通过，4 项阻断。[本地复验](checks/local.md)与[隔离仓 Actions 记录](checks/actions.md)分别列出命令、事件和运行编号。隔离仓临时分支使用 filter，第二组另做 macOS 串行诊断。接口替身只验证本地判断，未接入真实合入授权。未提供的尝试号、排队时间和执行耗时不作推算。

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|路径矩阵与 YAML 校验|文档、API、共享类型、后台、Android 应用、API 加 TS|重项依次为空、Go、TS、TS、Android、Go 加 TS。三项常驻作业名称受保护，缺少应执行的成功步骤时拒绝|[路径矩阵](../../../.agents/scripts/test_ci_impact.py) test_v1a、[步骤校验](../../../.agents/scripts/test_ci_evidence.py) test_v9b|PASS|
|V-1.b|本地 Git 与受信控制器测试|分类器、工作流与业务代码同改|核验阶段在查询运行之前要求独立控制审核，候选声明不能授予免检|[控制变更](../../../.agents/scripts/test_ci_evidence.py) test_v1b|PASS|
|V-1.c|隔离仓 PR 与 push|Windows 私有源 ffc20361|PR 52470187309 不跑无关 Go、TS，push 52470339780 完整执行 pre-merge。Windows 52470187397、52470339800 通过，均未分配 macOS 与 Android 重构建|[隔离运行](checks/actions.md)和[路径矩阵](../../../.agents/scripts/test_ci_impact.py) test_v1a_v1c|PASS|
|V-2.a|临时 Git、命令变异|中文和换行、删改迁移、主干前进、空差、浅历史、多祖先、非祖先、残缺输出|剔除主干独有输入，无法证明差异时扩大验证或停止，未登记路径拒绝受管合入|[差异](../../../.agents/scripts/test_ci_split.py) 与 [异常历史](../../../.agents/scripts/test_ci_impact.py) test_v2a|PASS|
|V-2.b|仓库清单与反例|客户端样本、schemas、glob、未知目录和双份 iOS 清单|跟踪路径无漏登，客户端均命中 Android。未登记根目录、应用、服务和包的 12 个事件反例由失败转为阻断|[路径边界](../../../.agents/scripts/test_ci_split.py) test_v2b、test_v2c、[未知目录](../../../.agents/scripts/test_ci_impact.py) test_v2b_unknown_roots|PASS|
|V-2.c|临时 Git|新增 OpenAPI 再移动到普通文档|两次均要求 Go、TS、Android、iOS 和两桌面。旧路径未被改名折叠|[契约变动](../../../.agents/scripts/test_ci_impact.py) test_v2a_v2c_v6a|PASS|
|V-3.a|工作流变异、本地构建与隔离仓|七类事件、作业名、Android 九个任务、发布依赖和六个具名输入|配置变异被拒绝，本地 Android 508 项通过。隔离仓 PR 52471629876 在 AnimeOfflineDownloadTest 第 525 行失败。缺七类事件完整通过和独立授权记录|[主工作流](../../../.agents/scripts/test_ci_split.py) test_v3a、[本地验证](checks/local.md)及[隔离运行](checks/actions.md)|BLOCKED|
|V-3.b|YAML 变异、Swift 单测与隔离仓|四类代码事件、标签、主干、手工入口、路径与并发|事件与路径静态校验、17 个 Swift 测试通过。旧 PR 运行取消，最新 iOS PR 52471218926、push 52470623109 和独立手工运行 52470841110、52470872733 均通过|[iOS 规则](../../../.agents/scripts/test_ci_split.py) test_v1b_v4b、[原生工作流](../../../.agents/scripts/test_ci_native.py) test_v3b 和[隔离运行](checks/actions.md)|PASS|
|V-4.a|本地原生验证与隔离仓|两桌面私有源码、故障注入、损坏包、挂载中断|Windows 正向通过，两端故障 52471675925、52471702894 均被拦截。本地 DMG 及串行 167 项通过。macOS PR 52470574961、push 52470584371 失败，串行实验仍有失败。观察到 QuickJS 超时、V-5a 失败及 V-12a P95 19.124 毫秒超过 16.6 毫秒|[原生反例](../../../.agents/scripts/test_ci_native.py) test_v4a、[本地验证](checks/local.md)及[隔离运行](checks/actions.md)|BLOCKED|
|V-5.a|源码集与依赖表|桌面共享、公共核心、JVM、Android、iOS、桥接与桌面专属代码|公共核心覆盖手机和两桌面并增加主干 iOS，JVM 不增加 iOS，桌面共享命中两桌面，消费链可追溯|[消费链](../../../.agents/scripts/test_ci_impact.py) test_v5a、test_reviewed_gradle_declarations|PASS|
|V-5.b|本地 Gradle、XML 反例与隔离仓|公共及 JVM 源集和测试、删除消费边、空报告、跳过、失败|旧报告及未执行用例被拒。Windows 两组 JVM 的 PR 和 push、公共测试 iOS push 52472164137 和 Windows push 52472164160 通过。macOS 仍失败，另有 MusicServiceAndControllerTest 失败、Maven 429 与 WebView2 超时|[执行证据](../../../.agents/scripts/test_ci_native.py) test_v5b、[本地验证](checks/local.md)及[隔离运行](checks/actions.md)|BLOCKED|
|V-6.a|完整临时 Git|共享源移入 Windows、302 条差异、版本目录、脚本、新模块与动态边|原共享路径仍命中 macOS，无法验证的图保守扩大或停止|[构建图](../../../.agents/scripts/test_ci_impact.py) test_v6a、test_v2a_v2c_v6a|PASS|
|V-6.b|固定历史路径|#80、#85、#86|按路径分别命中 iOS，Android 加两桌面和公共套件，Android 加两桌面。构建图校验单列|[样本](../../../.agents/scripts/ci_fixtures/) 和 [重放](checks/local.md)|PASS|
|V-7.a|临时 Git 与实际扫描器|含换行、空格、大小写变体的四类二进制和越界业务依赖|各自独立失败，去除后扫描恢复，桌面重步骤不影响常驻检查|[边界检查](../../../.agents/scripts/test_ci_impact.py) test_v7a|PASS|
|V-8.a|受管 PR 本地测试|单端、多端、纯手机、共享核心、不同完成顺序|只取命中端，漏作业与手动替代被拒。隔离仓关闭自动交付，未核验真实控制器收到乱序完成信号后的合入授权|[控制器测试](../../../.agents/scripts/test_ci_evidence.py) test_v8a 和[隔离边界](checks/actions.md)|BLOCKED|
|V-9.a|运行元数据变异|仓、事件、路径、PR、头、基线、标题、时间、尝试号、重复、取消、删除、手工|逐项拒绝，只有本次完整内联 iOS 成功可回退。超窗无运行提示拆分|[身份检查](../../../.agents/scripts/test_ci_evidence.py) test_v9a|PASS|
|V-9.b|受信基线与步骤变异|伪造摘要、关键步骤跳过、非法归档|即使作业呈绿色，跳过任一必要步骤仍拒绝。归档从受信基线按两棵对象树复核|[成功证据](../../../.agents/scripts/test_ci_evidence.py) test_v9b、test_archive_must_be_checked_by_base|PASS|
|V-10.a|临时 Git 与接口替身|旧提交迟到、重试、无关联 PR、查询异常后恢复|按第一父链与当前尝试重查，告警去重，无 PR 时使用 Issue。超时释放闹钟，生产依赖不变|[对账](../../../.agents/scripts/test_ci_audit.py) test_v10a、test_deadline|PASS|
|V-10.b|大差异 Git 和受控时间|PR 300 与 301 条，主干 3000 与 3001 条，旧成功、手工补验和分页失败|PR 无运行分别等待、停止。主干 1799 秒未告警，满 1800 秒按提交去重。原始缺口只接受同 SHA 的独立补验，分页失败不越过缺口|[窗口](../../../.agents/scripts/test_ci_audit.py) test_v10b 和 [缺运行](../../../.agents/scripts/test_ci_evidence.py) test_v9a_v10b|PASS|

|门禁|证据|结果|
|---|---|---|
|规格对齐|原版与迁移版范围、任务、验收相同，[复核](review.md)覆盖调研、范围和三个方案角色|PASS|
|合入任务|[任务单](tasks.md) T-3 尚缺 macOS 正向通过、受管授权与分阶段核验|BLOCKED|
|需求追踪|AC-1 对应 V-1 至 V-3 及 V-7，AC-2 对应 V-4 至 V-7，AC-3 对应 V-8 至 V-10。19 项均有结果或缺口|PASS|
|合规与资源|合规、KMP、全仓二进制扫描通过。已观察到 iOS 自动取消，尚缺 Windows 与 iOS 取消后的资源清理记录|BLOCKED|
|验证执行|[本地清单](checks/local.md)与[隔离运行](checks/actions.md)合计覆盖 19 项必测，15 项通过，V-3.a、V-4.a、V-5.b、V-8.a 阻断|BLOCKED|

## 接手与回退

先补 V-3.a、V-4.a、V-5.b、V-8.a 对应的隔离证据。若交付控制器或主干发生变化，按最新基线重查合入前复核和主干告警，检查原发布顺序、依赖和权限。按[分阶段启用与回退](../../../docs/guidance/ci-impact.md)单独核准审计起点和切换。未完成之前保持 shadow、T-3 未勾选及活动提案状态。出现误判先恢复全量，再恢复原受信门禁，保留常驻扫描。
