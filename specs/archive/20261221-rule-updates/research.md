# 调查 · 已安装规则的检查、选择和安全替换

Kind: feature
Risk: high
Branch: feat/rule-updates
Base: b71f3cbad5e5f8176ecb188ae5bcf372ab40e244

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|关于规则的配置，你看一下kazumi的规则配置怎么做的呗？如果对应的源更新规则了咋整，他们会动态更新吗？还是他们也是固定的？|规则配置讨论，结合本轮要求把改动写成待审稿|
|U-3|目标|前面都可以。我们待会再搞这个，先把之前的任务做完|用户同意去掉仅因启用验证码配置拒装的限制，保留现有手动入口，专项调整以后再做|
|U-2|限制|规则仓库就按方案B来|本轮确认仅指仓库，不授权手机静默安装|
|F-1|现状|已安装规则可离线读取，设置页支持当前仓库、手动导入、单条和批量更新|KazumiRuleStore.kt 17–69、RuleManagerScreen.kt 68–127、233–285、342–374|
|F-2|现状|详情按安装列表检索，历史记规则名，正在播放时使用启动传入的规则|DetailScreen.kt 255–267、PlayerScreen.kt 187–201、LocalLibraryStore.kt 102–119|

## 先区分检查与安装

如果启动已加载远端规则并完成版本比较，缺的可能只是入口。如果用户改过规则，按名称更新反而会覆盖本地配置。沿启动、进入规则设置、读取目录、下载、持久化、继续看追查。这里核实更新机制，不能证明某次视频打不开由规则过旧引起。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/navigation/KiraNavGraph.kt#L99-L133|Base|沿启动检查调用|存在应用 OTA 检查和本地规则列表，未从该入口触发规则更新|
|E-2|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/rules/RuleManagerScreen.kt#L77-L128|Base|进入页面并跟踪目录返回|加载目录后计算更新。目录解析失败会尝试直接导入，不能把这段用于纯检查|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/rules/RuleManagerScreen.kt#L232-L282|Base|同时有缺少的推荐项和更新|两个按钮为互斥分支，更新逐条下载后按导入数量计成功|
|E-4|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRuleStore.kt#L17-L72|Base|追踪同名导入与重启读取|本地整表按名称写入，未持久化仓库归属，apply 后更新内存|
|E-5|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRuleCatalog.kt#L175-L195|Base|比较大小写、数字段和异常段|忽略名称大小写，非数字段按零处理，判断用目录版本|
|E-6|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/detail/DetailScreen.kt#L876-L898|Base|跟踪继续看入口|历史按名称找已安装规则，保留原选集信息|
|E-7|外部|https://github.com/Predidit/Kazumi/blob/2.5.0/lib/pages/init_page.dart#L275-L311|2.5.0|追踪启动、失败和用户操作|检查后提示数量，点击才批量更新|
|E-8|外部|https://github.com/Predidit/Kazumi/blob/2.5.0/lib/plugins/plugins_controller.dart#L378-L435|2.5.0|核对下载后的二次判断|校验实际名称、客户端要求及新版条件，镜像旧版会跳过|
|E-9|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/rule/KazumiRule.kt#L48-L122|Base|检查数组和 API 标识|多个对象可部分解析，缺失版本有默认值。解析出一条不足以证明下载文件符合所选版本|
|E-10|实验|evidence/paths.txt|v1.5.12 代码分支对照|在受控输入下走读原条件|不需要网络故障即可解释批量入口消失及镜像旧版风险|
|E-11|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/ui/onboarding/RuleOnboardingScreen.kt#L449-L474|Base|追踪首次导入|引导也直接导入，必须覆盖这个来源写入点|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|可以复用设置页的目录检查，检查入口与直接导入应分开|E-1 E-2 E-7|断网或给出完整规则正文时核对检查前后本地内容|是|
|R-2|已验证|存在可更新项时仍可能只看到补装推荐按钮|E-3 E-10|同时构造未装和待更新项|是|
|R-3|已验证|名称和目录版本不能证明来源和下载正文，旧安装记录无法普遍反推出原仓库|E-4 E-5 E-9 E-10 E-11|自定义同名及旧镜像对照，核对本地仍保持旧值|是|
|R-4|已验证|保留原规则名称关系可保护既有历史查找，下载后校验需适配本端能力|E-6 E-8 E-9|用重启及同名不同来源验证，不照抄其他客户端的 API 上限|是|
|R-5|未知|某个用户现场是否因规则过旧无法播放|无|需同一请求证据，不能用版本号替代可播性验证|否|

## 取舍

只改按钮能暴露入口，挡不住错误覆盖；按同名静默更新无法证明用户希望替换手工配置。优先沿用设置页检查，让用户看清当前仓库、本地版本、目标版本后操作。旧数据未记录来源，需单独处理不能确定归属的情形。启动提示与静默安装分别评估，均不能从仓库 B 推导。旧测试覆盖规则检索、失败和关键词，仍缺升级写入失败、配置切换和跨仓同名对照。
