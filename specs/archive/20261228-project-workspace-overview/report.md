# 项目进度与多工作区依赖检查 · 本地交付记录

### 真实历史回放

用隔离副本取四棵树，固定 Web `e5550514e`、macOS `1217763d5` 和播放器 `f17a9ae61` 的真实对象，只在副本内切换 `refs/remotes/origin/main`。用当前两条命令离线复查。各轮总览与详情证据版本和关联键集合相同，未改变原仓库的工作区或引用。

|副本中的主干|播放器独有路径|Web 与播放器重叠|播放文档冲突归属|两视图的关联数|
|---|---:|---|---|---:|
|`5fbfa852b`|117|仅 playback|macOS 与播放器，3 和 6 条规则没有交集|12|
|`c56ad2f85`|0|无|macOS 与主干，1 处，主干活动报告仅出现一次|11|

两轮 Web 对主干的 navigation 均为文本干净。Web 与 macOS 对应文件起点不同，均保留未试合说明。这项回放与九树测试承担不同验证目的，真实对象用于核实历史关系，临时构造用于稳定复现故障与负例。

Digest: 6bc214ded0aa1d679c31d73554413bffaf737e92e61a17947af8f8575ed03f0c

**2026-12-28，已通过本地验收。** [用法与回退](../../../docs/guidance/project-status.md) · [两次历史取样](plan.md#两次取样) · [复核与批准版本](review.md)。保留获批原文及摘要，规格、任务和验证计划中的提案时态记录的是交稿时点。实施结果以本页及状态字段为准。范围限 I-1 至 I-7。原设计基线 `5fbfa85` 后已纳入 #86，当前验证基线为 `c56ad2f85a1776fe51822da19a3cbc103d069536`。

## 使用与实测

- 开工运行 `make project-status`，同步前运行 `make parallel-check`。同一证据版本下，用关联键定位对方和引用位置。只看本地追加 `OFFLINE=1`。总览可以用 `DEPENDENCIES=0` 单独运行。
- macOS、Python 3.9.6、Git 2.50.1。`make test-project-status` 在临时仓和模拟响应上执行 36 个测试方法，用时 80.690 秒。一个方法可覆盖多项断言，40 项验收逐项列在下方。测试过程中不使用真实账号。独立的现场抽查才读取现有 GitHub 配置。
- `make test-quick` 与 `make pre-merge` 均成功。合规扫描零违规，Go vet 和六个有测试的包通过竞态检测，shared-types 和 admin 类型检查通过，Admin Vitest 2/2 通过。`make test-agent-check test-lifecycle` 九组分别为 16、12、9、10、62、19、10、9、9，共 156 项通过。新增工具测试为独立入口，没有挂入各端工作流。

### 现场只读抽查

在本页落盘前，12 月 28 日 15:40（上海）对同一份登记表连续执行。GitHub 主干和本地跟踪引用相同。登记包含原先九棵树及本轮另建的方案工作区，共十棵。表内版本是当次取样值，补写本报告或任何任务变化后均应重新查询。

|模式|总览|详情|证据版本|双方关联键|前后核对|
|---|---:|---:|---|---|---|
|离线|3.65 秒|3.62 秒|`e3d16685a282784e`|16 项一致|一致|
|读取 GitHub|17.40 秒|18.50 秒|`27a7c2c9979d225b`|16 项一致|一致|

每次前后比较登记和头、引用、对象数量统计、各树索引字节摘要与纳秒修改时间、逐树状态。四次均相同。只留脱敏摘要，未保存私有正文、凭据或完整响应。现场耗时包含网络波动，不能推作性能承诺。

1. 主干只列一份 `20261227-player-episode-switch` 活动材料，定位 V-1.b 第 32 行、合入任务第 75 行与验证执行第 78 行。该报告记录的是先前验收时点，未据此判断当前设备状态。
2. [#85](https://github.com/red060324/kirastream/pull/85) 的头为 `1217763d5`、基线为 `5fbfa852b`。[#78](https://github.com/red060324/kirastream/pull/78) 的头为 `e5550514e`、基线为 `829a3b30d`。两者均为旧基线，CI 与 Windows 的成功只作观察，交付记录为 `action_required`。另有 #61、#80、#84、#86 精确匹配已合入。Admin 与 Windows 仍各有七条本地路径。
3. 相对当时主干，macOS 的 playback 和 Web 的 playback、resolution、workflow 各有一处单文件文本冲突。四份对照的规则编号交集均为空。需由各任务作者核对同步结果。当前没有足够证据确认这两份 PR 在最新基线上的合并状态。
4. Windows 草稿第 16 行引用的桌面共享文件一处已改，一处已删。第三条引用来自本工具规格对旧例子的说明。引用需要核实用途，不能据此断定运行时依赖或规定合入顺序。

### 资源与复现

[临时仓构造](../../../.agents/scripts/test_project_fixture.py)使用真实 Git 对象。九树样本的旧头、播放器、桌面、Web 分侧路径数分别按直比 466、增量 117、87、60 固定。另在十一棵树上放置互不相交的本地文件。以下为单独压测的样本，逐视图重新构造查询实例，Git 调用计入仓库初始化的两次读取。峰值为该次测试进程的最大常驻字节数。

|规模|视图|Git 调用|耗时|峰值字节|证据版本|
|---|---|---:|---:|---:|---|
|九树|总览|103|2.605 秒|22544384|8aaf64b3b6178e18|
|九树|详情|103|2.107 秒|23511040|8aaf64b3b6178e18|
|十一树|总览|63|1.214 秒|21594112|6fbccda066c73bcf|
|十一树|详情|63|1.238 秒|21594112|6fbccda066c73bcf|

## 必测结果

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|九树和两页 PR|Admin 7 份、Windows 许可与草稿 4＋3、播放器一树多任务|9 棵树，两端本地各 7 路径。六份归档和一项活动可定位，同一开放 PR 仅计一次|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[远端 L225](../../../.agents/scripts/test_project_remote.py#L225)|PASS|
|V-1.b|九树及 Lite|正式表、附录、注释与代码块混合|同一报告定位第 32、75、78 行。Lite 仅取附录第 111 行，报告提示和当前阻塞分列|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[总览 L60](../../../.agents/scripts/test_project_status.py#L60)、[边界 L108](../../../.agents/scripts/test_project_boundaries.py#L108)|PASS|
|V-1.c|临时仓|单独调研、旧目录、撤销、重复编号及归属不足|阶段与冲突可见，撤销退出在途，证据不足为未知，无百分比|[总览 L60](../../../.agents/scripts/test_project_status.py#L60)、[总览 L176](../../../.agents/scripts/test_project_status.py#L176)|PASS|
|V-2.a|九树及特殊登记|落后 466 路径的旧头、同名目录、分离头、锁定和失效登记、裸仓记录|旧树独有 0，同名键可区分，保留登记标记，不把受限结果当空项目|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[总览 L103](../../../.agents/scripts/test_project_status.py#L103)|PASS|
|V-2.b|临时仓|空主干，端文件先暂存再在工作区恢复|先报无可见任务，随后暂存与未暂存各 1，本地按路径合计 1|[总览 L60](../../../.agents/scripts/test_project_status.py#L60)、[总览 L152](../../../.agents/scripts/test_project_status.py#L152)|PASS|
|V-3.a|临时仓|坏材料、不可达目录、丢失缓存和本地分支，再恢复|健康树可见，缺口按树提示，回落本地 main 有标识，缺基线仍保留本地需求|[总览 L103](../../../.agents/scripts/test_project_status.py#L103)、[总览 L127](../../../.agents/scripts/test_project_status.py#L127)|PASS|
|V-3.b|临时仓|同名标签指向其他头，依次删除正式引用|依次读取远端跟踪分支、本地分支、无基线，标签不参与取值|[总览 L127](../../../.agents/scripts/test_project_status.py#L127)|PASS|
|V-4.a|模拟与现场|开放 #85，CI 与 Windows 成功、独立交付记录要求操作|技术与交付分列，来源受限时仅作观察，旧基线未推断为已授权或已合入|[远端 L64](../../../.agents/scripts/test_project_remote.py#L64)、[远端 L211](../../../.agents/scripts/test_project_remote.py#L211)|PASS|
|V-4.b|模拟与现场|已合入、只关闭、头不符、合入时间异常、同树另有草稿|精确合入材料才确认，头不符和异常时间不确认，仍显示本地文件。现场 #84 已合入|[远端 L84](../../../.agents/scripts/test_project_remote.py#L84)、[远端 L225](../../../.agents/scripts/test_project_remote.py#L225)|PASS|
|V-4.c|模拟|固定同仓头和尝试，更改主干、PR 基线及可合并状态|先受限，再显示当前成功及不可合并。真值解除此层阻塞，空值待核实，交付独立显示|[远端 L64](../../../.agents/scripts/test_project_remote.py#L64)|PASS|
|V-5.a|模拟|逐次替换仓、分支、事件、头、基线、编号、发布时间关系与标签|失配不呈现当前成功，早于 PR 的运行与不合法时间同样受限|[远端 L98](../../../.agents/scripts/test_project_remote.py#L98)、[远端 L64](../../../.agents/scripts/test_project_remote.py#L64)|PASS|
|V-5.b|模拟|旧成功、新失败、新进行中、重复尝试及不同来源同名记录|优先最新尝试，歧义不自动选择，检查保留来源限制|[远端 L119](../../../.agents/scripts/test_project_remote.py#L119)、[远端 L211](../../../.agents/scripts/test_project_remote.py#L211)|PASS|
|V-5.c|模拟与临时仓|远端头不同、本地有文件、合并计算中或空检查|本地材料不丢，头差、检查缺失、合并未知单列，不推断许可|[远端 L119](../../../.agents/scripts/test_project_remote.py#L119)、[远端 L225](../../../.agents/scripts/test_project_remote.py#L225)、[远端 L64](../../../.agents/scripts/test_project_remote.py#L64)|PASS|
|V-6.a|模拟与离线|缺工具、认证失败、限流、重定向、分页完整或截断|第二页命中，缺页、拒绝与异常只提示受限，保留本地输出，恢复可重查|[远端 L172](../../../.agents/scripts/test_project_remote.py#L172)、[远端 L184](../../../.agents/scripts/test_project_remote.py#L184)、[远端 L225](../../../.agents/scripts/test_project_remote.py#L225)、[边界 L161](../../../.agents/scripts/test_project_boundaries.py#L161)|PASS|
|V-6.b|模拟|两次取样间改变主干、头、基线、尝试或运行|受影响结果不再显示当前成功，旧响应不覆盖新值，重查以新记录为准|[远端 L134](../../../.agents/scripts/test_project_remote.py#L134)|PASS|
|V-6.c|模拟|提交不变，改 PR 状态、检查结果、标签或同头运行|变动项待重查。只改交付记录时技术成功保留，未误报缓存滞后|[远端 L134](../../../.agents/scripts/test_project_remote.py#L134)|PASS|
|V-7.a|九树与历史对象|播放规则两端追加、导航对主干及对异起点任务|两视图证据版本与定位键一致，3 与 6 条规则交集为 0 仍有文本冲突。导航分清可试合与起点不一致|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[关联 L34](../../../.agents/scripts/test_project_links.py#L34)|PASS|
|V-7.b|临时仓|同编号改不同段、同值、删除、活动提案、撤销提案|即使文本干净仍显示规则差异，同值另列，拟改和已改分开，撤销退出|[关联 L20](../../../.agents/scripts/test_project_links.py#L20)、[关联 L34](../../../.agents/scripts/test_project_links.py#L34)|PASS|
|V-8.a|九树与临时仓|Web 和播放器直接比较的四条交集，另造双方同一最终对象|按各侧起点只剩 playback，起点不一致不判冲突，相同对象标为共同内容|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[关联 L52](../../../.agents/scripts/test_project_links.py#L52)|PASS|
|V-8.b|九树与模拟|固定两头推进远端与缓存，另造缺对象和分叉|可达才判缓存滞后。播放器独有路径由 117 到 0，任务间交集由 1 到 0，桌面与主干冲突由 0 到 1，另加本地项可见|[总览 L9](../../../.agents/scripts/test_project_status.py#L9)、[边界 L161](../../../.agents/scripts/test_project_boundaries.py#L161)|PASS|
|V-8.c|九树与单主干|主干保留活动任务，多树继承，随后撤销或归档|活动项仅一份含三行证据。撤销、归档后退出，旧碰撞不再显示|[总览 L87](../../../.agents/scripts/test_project_status.py#L87)、[总览 L9](../../../.agents/scripts/test_project_status.py#L9)|PASS|
|V-8.d|临时仓|不同层对同 ID 报告只改一行结果|主干保留一份，索引与本地有单独版本，未覆盖原结果或吞掉本地变化|[总览 L152](../../../.agents/scripts/test_project_status.py#L152)、[总览 L9](../../../.agents/scripts/test_project_status.py#L9)|PASS|
|V-9.a|临时仓|覆盖、暂存、改名、删除、本地新增、真实未合并索引|两侧路径可见，覆盖不沿用已提交试合结果，未解决索引优先报阻塞|[关联 L52](../../../.agents/scripts/test_project_links.py#L52)、[边界 L108](../../../.agents/scripts/test_project_boundaries.py#L108)|PASS|
|V-9.b|临时仓与故障注入|缺对象、异常对象、过大文本、二进制、重复标题、工具不支持或错误、索引不可读|不产生虚假干净或冲突，限制可见，其他合法项保留|[关联 L82](../../../.agents/scripts/test_project_links.py#L82)、[关联 L52](../../../.agents/scripts/test_project_links.py#L52)、[关联 L203](../../../.agents/scripts/test_project_links.py#L203)、[边界 L65](../../../.agents/scripts/test_project_boundaries.py#L65)|PASS|
|V-9.c|临时仓|浅历史、无祖先、多个共同祖先及独立本地路径|缺少唯一依据时限制提交比较，保留本地证据|[关联 L99](../../../.agents/scripts/test_project_links.py#L99)、[关联 L114](../../../.agents/scripts/test_project_links.py#L114)|PASS|
|V-10.a|临时仓与现场|Windows 草稿第 16 行，文件短名或相对路径，对方删除|指向修改共享层的任务，列出行号、双方版本和删除。提醒核对引用迁移，无强制先后顺序|[关联 L128](../../../.agents/scripts/test_project_links.py#L128)、[总览 L9](../../../.agents/scripts/test_project_status.py#L9)|PASS|
|V-10.b|临时仓|把删除纳入主干，消费头不变|提供者改为主干，旧任务不再作为等待对象|[关联 L128](../../../.agents/scripts/test_project_links.py#L128)|PASS|
|V-11.a|临时仓|提供方提交后，消费方依次未纳入、纳入、回退|依次为未纳入且内容不同、已纳入且内容一致、已纳入但内容不同|[关联 L150](../../../.agents/scripts/test_project_links.py#L150)|PASS|
|V-11.b|临时仓|只摘取文件、仅本地覆盖、提供方尚无提交|相同内容不推导提交关系，覆盖与无提交分别提示待核实|[关联 L150](../../../.agents/scripts/test_project_links.py#L150)|PASS|
|V-11.c|临时仓|桌面共享、核心公共与 JVM 源集、条件声明、删除声明|两个桌面有直接关系，JVM 未误连 iOS。仅 Windows 更改声明或改为条件依赖时该端待核实，macOS 仍为直接声明|[关联 L170](../../../.agents/scripts/test_project_links.py#L170)|PASS|
|V-12.a|临时仓|重名、注释、代码块、自然语言、无增量任务与未合并索引|未从歧义构造确定方向，冲突独立保留，撤销索引冲突后可正常重查|[关联 L128](../../../.agents/scripts/test_project_links.py#L128)、[边界 L108](../../../.agents/scripts/test_project_boundaries.py#L108)、[关联 L170](../../../.agents/scripts/test_project_links.py#L170)|PASS|
|V-13.a|临时仓与十树|两条命令前后分别核对引用、对象、索引、工作区文件与请求|临时仓文件内容和时间一致，真实仓四次查询前后快照一致。只请求固定仓库远端已知标识，使用 GET|[边界 L24](../../../.agents/scripts/test_project_boundaries.py#L24)、[远端 L184](../../../.agents/scripts/test_project_remote.py#L184)|PASS|
|V-13.b|临时仓与模拟|外部 origin、重定向、非法编号与敏感标记|未识别来源保留离线，未跟随重定向，终端与请求中无哨兵、绝对路径或原始异常|[远端 L184](../../../.agents/scripts/test_project_remote.py#L184)、[边界 L24](../../../.agents/scripts/test_project_boundaries.py#L24)|PASS|
|V-13.c|隔离副本|单独关闭依赖，再撤销两入口，重跑原有检查|总览提示依赖未检查。撤回后回到 c56ad2f85 干净副本，agent-check、现有 Spec 校验及 156 项原有回归通过|[总览 L145](../../../.agents/scripts/test_project_status.py#L145)|PASS|
|V-14.a|临时仓|过滤器、文件监视、钩子、合并驱动、Gradle、Python 模块、工作树配置|哨兵均未触发，外部过滤器和独立配置有明确限制，保留其余证据|[边界 L24](../../../.agents/scripts/test_project_boundaries.py#L24)|PASS|
|V-14.b|临时仓|换链、FIFO、伪根、越界、控制符、非法字节及同名目录|无越界、挂起、串树及控制符输出，反向登记不一致时拒绝读取，好树仍可见|[边界 L65](../../../.agents/scripts/test_project_boundaries.py#L65)、[边界 L93](../../../.agents/scripts/test_project_boundaries.py#L93)、[总览 L103](../../../.agents/scripts/test_project_status.py#L103)、[边界 L24](../../../.agents/scripts/test_project_boundaries.py#L24)|PASS|
|V-14.c|九树及稀疏十一树|分别耗尽路径、正文、关联、请求、时间和输出预算|每视图 103 和 63 次 Git 调用，超限注明缺口，分离索引时间未变，超时子进程组已回收|[边界 L179](../../../.agents/scripts/test_project_boundaries.py#L179)、[边界 L237](../../../.agents/scripts/test_project_boundaries.py#L237)、[远端 L172](../../../.agents/scripts/test_project_remote.py#L172)、[边界 L198](../../../.agents/scripts/test_project_boundaries.py#L198)|PASS|
|V-15.a|临时仓|取样中切换分支、替换头、增减登记、移动基线|失效项及派生结果不再采用，新增登记提示未覆盖，其他树的本地证据可查|[边界 L125](../../../.agents/scripts/test_project_boundaries.py#L125)|PASS|
|V-15.b|临时仓|维持名称、时间、状态与长度替换引用，另行改写报告|重验发现内容变化，旧引用与旧报告不再生效，独立重查恢复|[边界 L125](../../../.agents/scripts/test_project_boundaries.py#L125)|PASS|
|V-16.a|临时仓与子进程|根清单失败、SIGTERM、输出管道关闭、父子进程超时及重查|全局失败和中断均非零，子进程清理，局部风险保持可读，随后重跑成功|[边界 L198](../../../.agents/scripts/test_project_boundaries.py#L198)、[边界 L24](../../../.agents/scripts/test_project_boundaries.py#L24)|PASS|

## 两种归档工具的兼容回归

首轮 36 个测试方法之外，补充独立规则、共享锁、已提交规则与本地草稿同时遇到归档中断、同编号跨布局重叠、目录别名及文件模式等边界，详见[材料边界测试](../../../.agents/scripts/test_project_boundaries.py#L246)。在同一机器先后验证未升级的读取器和采用独立规则的受信工具组合。第一组执行 `make test-project-status`，41/41 通过，106.233 秒。第二组把两套工具组合在私有临时副本中执行同一测试集，41/41 通过，106.847 秒。两次均使用模拟远端。

旧版能提示覆盖受限。新版先检查全目录唯一性和规则引用，再展示跨文件编号关联。归档中断或目录身份可疑时，两版均未把受影响的材料标为无冲突。现场数据另列，不能以曾经通过的测试或过去的 PR 状态认定当前任务可直接合入。

## 五项门禁

|门禁|证据|结果|
|---|---|---|
|规格对齐|[批准记录](review.md)与本页同摘要。AC-1、AC-2 的总览和 AC-3、AC-4 的依赖查询单独可用，AC-5 的只读边界两边适用。|PASS|
|合入任务|[T-1 至 T-6](tasks.md) 完成。变动限独立工具、测试、Make 入口、本地指引与本项材料，原交付代码与线上配置不动。|PASS|
|需求追踪|[测试设计](test-plan.md) 的 16 个场景、40 项必测逐行对应上表。九树再现与十树现况分开记录。|PASS|
|合规与资源|合规扫描零违规。V-13 至 V-16 核对只读、隔离、预算、失效和进程组回收。没有新增契约、表、键、端侧运行时或常驻任务。|PASS|
|验证执行|两种归档工具各 41 项总览回归、156 项原有回归、快速与全量门禁通过。独立副本回退及四次只读抽查结果见本页。|PASS|

## 回退与限制

在独立的基线副本应用两入口，先验证总览、依赖详情和关闭依赖后的单独总览。移除工具和专用用例、恢复 Make 与指引后，原 `make agent-check`、`make spec-check CHANGE=20261227-player-episode-switch` 和 156 项原有回归均通过，副本回到干净基线。无需迁移或恢复业务数据。

仅验证本机 POSIX 文件接口。未覆盖其他设备和独立克隆、动态 Gradle 语义、生产环境与实际签署。路径比较只对支持的能力文本做三方试合，不能替代整仓合并、重新验收和授权。采样有起止时刻，取样后仍可能变化。归档先预览核对，远端提交、推送、合入、部署与发版均独立办理。
