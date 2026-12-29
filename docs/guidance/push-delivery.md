# 推送后的交付

**启用条件**　先运行 `make delivery-check`，核实仓库变量 DELIVERY_MODE 和最近一次真实演练。全端独立发布流水线与 `<platform>-vX.Y.Z` 前缀 Tag 规范见[全端独立发布与部署规范](multi-platform-release.md)。未配置时自动建单、Android 发布和自动部署默认关闭。observe 模式会发起 PR、检查和通知，禁止自动合并与生产写入。merge 模式才允许按下列规则交付。严禁在尚未迁移凭据、启用保护、完成隔离验收的仓库直接开启。

默认严格串行。允许独立候选在发布期间先合入的条件、隔离验收、逐阶段许可与回退见[交付队列手册](queue-isolation.md)。缺少真实调度、恢复或撤权证据时不得启用。已有正式起点时清空模式仍需排空原任务。

## 开发者如何判断推送结果

同仓 feat/、fix/、chore/、docs/、refactor/ 任务分支采用英文、数字、点、下划线、短横线和斜杠。推送后可以关机。GitHub 按最新提交创建或更新一个 PR，预览版本、检查当前提交并提及配置的维护者。建单前故障查 Issues，写评论也失败时查 Actions 的 Reconcile delivery。定期对账补漏。手建、草稿和关闭的 PR 不由机器人接管，请勿复用已关闭的分支名。通知能否转为邮件由个人设置决定。

|许可|结果|
|---|---|
|仅批准需求|完成开发和本地验收后按用户要求推送，未签名的提交只开单和检查|
|允许合并|有可信签署且检查通过后合入，默认跳过 Android 发版|
|允许发布|另绑定策略、上版、版本号和版本码，预览一致才合入|
|涉及 API、ECS Compose 或部署工作流|必须同时允许部署，skip 仅影响 Android|

合并前出错在原分支修正后绑定新 head。主干有变化先刷新基线，不沿用旧绿灯。合并后 GitHub 删除远端分支，独立核对主干、ECS、正式包和 OTA。没有确认完成时只能报告已推送或已合并。除非用户要求，正常发布无需本机再下载。本地已合入任务分支在下次开始新任务时由 `make task-start BRANCH=<任务分支>` 自动核实并回收；手工核对与定向清理仍按 [发布手册](production-deploy.md) 执行，不删除未提交工作。

## 签署操作

在可信工作区使用已审查的主干工具，完成 Spec 审批、验证和归档后再提交。先核对实际授权和 diff。普通推送不要求签名。具备合并许可时，使用仓库外的受信 SSH 签署设施。在本地设置 DELIVERY_SIGNERS 为维护者批准的 SSH allowed_signers 公钥文本、DELIVERY_BOOTSTRAP 为首次接入提交。签署程序生成一个签名的空提交，原业务提交不改写。不要让候选代码、构建工具或其他模型接触签署密钥，确认未配置不可信 Git Hook 或签名程序。签署者对原始许可负责。

以下示例要求已有合并许可且不触发部署。变量分别取已审核的工具目录、任务、批准材料摘要、公开测试说明、签名公钥绝对路径和核准基线。Fast Path 也须提供已批准范围的摘要。

```sh
git fetch origin main --tags
python3 -B "$TRUSTED_SCRIPTS/delivery.py" --repo red060324/kirastream \
  --task "$TASK" --approval "$APPROVED_DIGEST" --evidence "$PUBLIC_RESULT" \
  --key "$SIGNING_PUBLIC_KEY" --base "$APPROVED_BASE" --merge
git push -u origin HEAD
```

需要上线后端则另加 --deploy。改交付流程、部署配置或 Makefile 需明确许可并加 --control。发版另加 --policy patch、minor 或 major 之一，以及 --version 和 --code，先按批准值核对。新发布逐条传 `--note`，不从提交标题提取。纯后端 skip 可省略说明。签署前审核全部公开文字，严禁凭据和会话原文。受信工具需要能访问前一版元数据。不可为通过检查伪造批准、测试、签名或改标。

Android 新版只展示客户端中文说明。纯客户端可直接写中文。混合改动中，给每条客户端说明加 `[Android] ` 前缀。历史混合改动需人工逐条挑出客户端影响，按 `[Android 完整合并提交SHA] 中文说明` 另行补录。历史纯客户端英文按原顺序逐条补录，原中文保留。预览按历史顺序去重，人工核对最终列表与摘要，摘要变化需重新签署。

手工 PR 在「用户更新说明」下用 `- ` 列出同格式条目。合入前从 main 运行 Preview manual Android release，指定 PR 编号。审核成功运行的列表、版本、基线与产物后，由有权审批者将摘要页的 `运行ID:产物ID:ZIP的SHA256` 写入受保护环境 android-production 的 `ANDROID_PREVIEW_APPROVAL`，仅用于本次手工发布。标准双亲合并且主干 CI 通过后，从 main 手工运行 Release Android APK，输入同一串值。审批缺失、过期或内容变化需重新预览并审批。已签署任务仍走原自动链路。

## 管理员启用与回退

1. 保存现有仓库设置和活动分支快照。先在隔离仓以测试 App、测试身份、模拟发布端和假 ECS 演练。生产脚本固定主项目，隔离副本需将仓库常量、工作流仓库限制、签名证书、镜像地址和线上端点全部换为测试值，禁止携带生产秘密。保留可复查的运行和收件证据。
2. 要求 main 仅经 PR、严格最新分支、禁止强推及删除，管理员也不绕过。先要求 CI 中原有三个完整作业名通过。首次接入只允许经过人工复核的流程 PR，禁止夹带 API 或 Compose 改动，保持开关关闭。确认旧部署任务已排空。迁移凭据前不得合入。修改部署工作流本身会触发路径过滤，预检必须在取生产密钥之前跳过。
3. 创建仅允许 main 分支的 delivery-control、android-production 和 ecs-production 三个环境，不许可同名标签。将 Android 密钥及 OTA SSH 凭据、ECS 的 ACR 和 SSH 凭据分别配置到对应环境。按维护者决定保留仓库级的 8 项原有配置，直到维护者另行授权删除。仓库级凭据不受环境分支策略限制。检查只核对名称，无法由此确认新旧值相同或可用。App 仅安装主项目，授予 Contents、Pull requests、Issues、Checks 写入及 Actions 读取。私钥只进 delivery-control 的 DELIVERY_APP_KEY。协调器写权限按此单仓安装限定，勿给管理权限或保护绕过。
4. 配置仓库变量 DELIVERY_APP_ID、DELIVERY_MAINTAINER（GitHub 登录名）、DELIVERY_SIGNERS（公钥）、DELIVERY_BOOTSTRAP（引导合并 SHA）、DELIVERY_EXISTING（启用前分支到 SHA 的 JSON 对象）。保留生产 API 地址。先启用 observe。核验真实 PR 能跑检查，设置必需检查 KiraStream delivery authorization 并锁定签发 App，三项标准检查锁定 GitHub Actions。确认合并提交方式与合并后自动删分支开启。通过 admin 审核后切到 merge。使用一单获准的 skip 任务验证，无须开启原生自动合并。
5. 以 PR 结果和 Actions 记录核对版本、附件、线上响应、部署镜像以及维护者的站内通知。后端手动 dispatch 仅允许在明确授权时临时设置 DELIVERY_MANUAL_ECS 为目标主干 SHA，用后清除。已公开版本的 OTA 失败仅重跑同一主干任务，禁止重复打标签。

## 故障时谁可以继续

暂停新合并先回到 observe。保留保护规则，人工取消在途写任务，确认已停止并核对已写资源。仓库变量变化不会撤回已签发的令牌。持续失败须维护者明确授权终止，将失败 SHA 加入 DELIVERY_STOPPED（空格分隔），以 DELIVERY_REPLACEMENT 指定失败 SHA、冒号与获准修复 head。修复单仍需完整授权和检查。旧任务禁重放，原失败记录不删除，修复完成清除替代映射。若仅临时故障直接重跑同 SHA，不设置替代。无法恢复 App 时，先配置等效人工保护再停用 App，保留发布记录及签名材料。已有公开版本只允许更高版本修复。

## 核对密钥数量

运行 `gh secret list` 查看仓库级名称，使用 `gh secret list --env <环境名>` 单独核对各环境。只检查名称和更新时间，不输出凭据值。

|环境|用途|配置数量|
|---|---|---|
|android-production|Android 签名四项和 OTA 连接两项|6|
|ecs-production|镜像仓库登录两项和部署连接两项|4|
|delivery-control|协调器 App 私钥|1|

两个生产环境都使用 `ECS_HOST` 和 `ECS_SSH_KEY`，所以前两行合计有八个不同名称。仓库级保留的八项不能替代缺失的环境配置。检查警告不代表需要删除，任何清理都要等维护者明确授权。

## Android 签名与 OTA 输入回归

[首次失败](https://github.com/red060324/kirastream/actions/runs/50757008559)及同提交重跑均在签名前缺少 ANDROID_KEYSTORE_BASE64。环境清单能核对名称，无法证明运行器能读到值。恢复 [V-6.a 发布验收](../../specs/archive/20261221-push-delivery/test-plan.md) 时，按以下步骤检查。

1. 在调用方 publish 逐项传递四项 Android 签名输入和两项 OTA 输入，在被调方 workflow_call 逐项声明。只有经过主干预检的 release 作业绑定 android-production。参见 [GitHub 可复用工作流的密钥传递规则](https://docs.github.com/en/actions/how-tos/reuse-automations/reuse-workflows#using-inputs-and-secrets-in-a-reusable-workflow)。
2. 运行 make test-delivery。回归测试核对两端名称，在合成环境逐一删除输入执行实际预检脚本。首次发布须六项齐备。已公开版本恢复 OTA 时只要求两项 OTA 输入。错误只记录缺少的变量名。
3. 修改传递方式后，在私有验收仓创建独立环境。仅在环境中放入本地生成的短期测试证书、配套参数及两个无连接能力的模拟值。预先保存测试证书指纹。禁止使用生产材料。运行器必须从环境恢复证书，禁止现场生成替代证书。
4. [隔离对照记录](https://github.com/red060324/kirastream-delivery-check/actions/runs/50759807509)中，两组共用环境。未传参组断言六项均为空。具名传参组通过预检，恢复证书，签署无业务代码的测试 APK，验证证书 SHA-256 和版本 1.5.14 / 164。模拟值只验证传入，不连接 ECS。正式发布仍须核对公开附件、签名、OTA 版本、下载地址与健康检查。
