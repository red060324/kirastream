# KiraStream v1.0 公网部署与正式发版运维指南

自动交付的开关、授权、引导、重试和保护设置见[交付手册](push-delivery.md)；全端（Android / iOS / macOS / Windows / Web）统一平台前缀 Tag、独立发布工作流与受保护环境规划见[全端独立发布与部署规范](multi-platform-release.md)。启用后由 GitHub App 管理 PR 和策略，正式发布额外核对合并父链与签署数据。生产秘密仅放受保护的对应环境。

## 一、 公网一键部署 Go 后端 + Web 运营后台（自动 HTTPS）

任意一台 **2核 2G Linux 云服务器**（已安装 Docker Compose）即可承载数千人在线：

1. 将域名 `api.your-domain.com` 与 `admin.your-domain.com` 的 DNS `A` 记录解析到服务器公网 IP，并放行防火墙 `80 / 443` 端口。
2. 克隆仓库并填写环境变量：
   ```bash
   git clone https://github.com/red060324/kirastream.git && cd kirastream
   cp deploy/.env.example deploy/.env
   # 编辑 deploy/.env 填入你的域名与 KIRASTREAM_ADMIN_TOKEN
   ```
3. 一键启动（Caddy 自动签发并续期免费 Let's Encrypt HTTPS 证书，弹幕与同步数据原子落盘至 `api_data` 卷）：
   ```bash
   docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env up -d --build
   ```

## 二、 生成正式 Android 签名密钥（仅需做一次）

```bash
keytool -genkeypair -v \
  -keystore kirastream-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias kirastream
```

> **安全铁律**：严禁将 `.jks` 文件提交到 Git！请妥善备份，以后每次升级新版都需同一把密钥签名。

## 三、Android 发布与回滚

### 提交前

仓库使用 `release:patch`、`release:minor`、`release:major` 和 `release:skip`。示例基线 v1.5.11 / 161，三种递增分别得到 1.5.12、1.6.0 和 2.0.0，版本码均为 162。缺标签跳过，多个标签或未知策略报错。纯工程 PR 明确选 skip。跳过发布的业务 PR 也应填写中文更新说明，下次按主干顺序收集。

在 PR 的 `## 用户更新说明` 下写单行 `- ` 列表。仅使用纯文本，不放凭据、控制字符、引号、反斜线、美元符号、反引号或井号。合并后的 OTA 文案上限 1200 字符。核对最新 CI 的流程摘要。若版本基线变化，在合并前重新检查预览和授权。紧邻发版的 PR 按顺序合入，先等上一版完成。直接推送、手动 Tag 或事后改标签均不是发布入口。

### CI 和发布

- Android 保留六项具名输入。四项签名 Secrets 为 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEY_ALIAS`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_PASSWORD`，两项宿主输入为 `ECS_HOST` 和 `ECS_SSH_KEY`。另配置 Actions 变量 `KIRASTREAM_API_URL` 和 `ECS_HOST_KEY`。后者为经独立渠道核对的主机公钥，格式为 `ssh-ed25519 <Base64 公钥>`，不含注释。不同生产环境分别放置只能调用各自宿主动作的密钥。先按[宿主接入与切换手册](ota-live.md)隔离旧凭据及旧任务，缺少条件时禁止切换。
- 主干流程检查、全仓门禁和 Android 构建成功后调用 release-android.yml。若本次触发了 ECS，等待相同提交部署通过。只接受最新 main 的已合入 PR，保留串行交付。后端版本独立，旧任务不得覆盖已确认的更新。
- 正式版从最新 Release 的 release.json 获取版本，仅 v1.5.11 以 161 引导。Gradle 通过 KIRASTREAM_VERSION_NAME / KIRASTREAM_VERSION_CODE 注入；普通本地构建保留开发基线。公开前验证正式证书指纹、包名、生产地址、版本和校验和。保留迁移基线版本的签名身份，合法轮换前先单独评审。
- 同一任务创建草稿、上传 APK、SHA-256 和 release.json，公开后下载核验。先对照原签署或原预览审批、原公开说明和附件，再检查 OTA。客户端可能先在 GitHub 看到正式版。出现「制品已公开，核对更新信息」时，按原任务、原标签核验，禁止再次发布或改写说明。
- 宿主默认 `env` 模式继续更新环境和重建 API，本机验证失败时恢复原环境及原镜像。首次启用 `live` 需要独立授权并部署兼容镜像。启用后单发 Android 只更换受保护的版本快照，保持 API 容器和进程运行。混合交付仍先部署后端。内外健康和全部四字段通过后才能确认。
- 失败后核对日志、公开状态和[当前代及恢复条件](ota-live.md#按失败阶段恢复)。只在原许可仍有效时重跑对应流程，重新取得该尝试所需的授权。已有同提交正式版只复核并补齐缺步。遇到陌生标签、版本冲突或旧任务时保留现场，使用新 PR 解决，禁止覆盖已发版本。需要回退代码走 revert PR 和更高版本码。

### 本地验收与收尾

正常推送交付后无需立刻手动清理本地分支：下次明确开始新任务时运行 `make task-start BRANCH=<任务分支>`，会在安全核实同仓已合入 PR、最新提交相符且空闲后自动回收旧本地任务分支（未合入、有新提交、被其他工作树占用、远端同名仍存在或网络异常均保留）。

需要人工核验线上版本或手工定向清理时，在项目根目录使用 Git、gh（已登录）、Python 3.9+、Make、JDK 17 和 Android SDK，确保已获取正式标签。下列版本检查与预览只读。

```bash
git fetch --prune --tags origin
git switch main
git merge --ff-only origin/main
API_URL="$(gh variable get KIRASTREAM_API_URL)" BUILD_TOOLS="$ANDROID_HOME/build-tools/35.0.0" make release-check
make branch-check
make branch-clean BRANCH=feat/example
```

将 SDK 目录改为已安装的构建工具版本。手工清理先预览并核对本次 PR 对应的分支及完整提交号，再用 `make branch-clean BRANCH=feat/example TIP=<完整SHA> APPLY=1` 清理本地引用。仅在本次临时工作树确认无任何改动和忽略文件时追加 `WORKTREE=1`。再次运行 `make branch-check` 验证。GitHub 只自动处理已合入 PR 的远端分支，其他远端分支或无法核实的本地分支保留，另行核对。不要用强制清理代替审核。

## 四、仅恢复现有 Admin 服务

[Admin 恢复与隔离演练](admin-recovery.md)说明如何核对独立许可、历史镜像和现行 API，定向替换或复原后台并从浏览器和受限端分别验读。第一节的整栈构建只适用于新部署。Admin 恢复期间禁止执行该命令，禁止重建 API、Caddy、存储或 Web。

## 五、按固定镜像摘要恢复单个 API 服务

**只在断开生产的受控副本演练。** [API 恢复工具](../../.agents/scripts/api_recovery.py)不会签发授权，也不提供生产写入口。旧部署会先同步 Compose。#89 后，常规部署先核对原推送，必要时拉取，再持锁复查、安装。现有 [宿主入口](../../.agents/scripts/ota_host.py) 的 `restore-image` 绑定上一份快照，`install` 可替换 Compose，`up` 没有保证 `--pull never`。即使版本一致也不能借用它恢复任意历史摘要。已接管的主机若无经批准且满足下述全部条件的受限入口，**保持冻结，转前向修复**。禁止绕过入口、改用直接 SSH 或自建另一把锁。

### 先核实许可、原件和兼容性

1. 分开核验独立恢复许可、部署许可和业务入站控制权。记录操作号、来源任务、提交与尝试、时限、撤权和替代状态。绑定 Docker 引擎 ID、显式上下文、操作人、项目、唯一 API 容器、双方仓库清单摘要与平台本地镜像 ID。用 `docker --context "$CTX" image inspect "$TARGET"` 在本地核实平台、RepoDigests 和 Id。缺镜像、配置或授权就停止。禁止临时拉取、构建、整栈重建、迁移、清缓存或恢复数据卷。
2. 受限保存原 Compose 文件集、项目 .env、服务环境文件和实际配置，记录属主、模式、摘要及其他服务、挂载、卷、网络。只允许变动 `KIRASTREAM_IMAGE`。配置指纹用 `compute_config_fingerprint` 输入干净进程的完整渲染与项目环境文件名到 `sha256_file` 的映射。原件与探测记录仅放受限目录，禁止把配置或诊断原文随报告发布。
3. 使用隔离 PG、Redis 和副本数据先运行候选，再运行原版。比较启动 SQL、表、扩展、索引、种子与向量行。特别核实 `anime_embeddings.embed_model` 和 256 维本地向量。仅应用历史 0004 可能出现列不符且健康正常。检查 /data/danmakus.json 和 sync.json 的摘要、inode 与替换事件，另在降级副本检查 60 秒保存与退出。发现任何重写就拒绝。
4. 按[宿主接管步骤](ota-live.md)核实实际模式。live 下两镜像须从同一对只读目录读取已确认代，逐字核对 state、active、双份快照及独立发行四字段，验证最低支持版本与版本下界。对照旧环境值及旧客户端解析结果。有 pending、缺挂载、回落旧环境或代号不符就停止。若隔离队列已启用，核对相关部署与 Android 任务，禁止拿无关合入放行。
5. 冻结部署、OTA、人工及重试入口，排空已过预检、传输中、断线和未决的远端命令。旧 OTA 独锁不能覆盖部署。接管后写者须共用宿主的 `/var/lock/kirastream-ota.lock`，按原协议保持冻结到外部复核和 `finish` 身份复查均完成。演练仅使用已建立并由所有隔离写者遵守的对应锁。

### 在隔离副本操作

从仓库根执行。使用 Bash，预先指定仅含内部网络的隔离上下文 CTX、引擎 HOST_ID、项目 PROJECT、完整配置 COMPOSE、环境文件 ENV_FILE、受限证据目录 E、共享锁 LOCK、固定目标 TARGET 和受控探测入口 PROBE。多配置按实际顺序重复 `-f`。文件结构可对照[测试材料构造函数](../../.agents/scripts/test_api_recovery.py)，禁止复用示例作为证据。

- permit.json 对应 `make_valid_permit`。另填真实的 `active`、`isolated_drill`、`shared_lock` 绝对路径、`operator_principal` 有效 UID 字符串、live 模式的完整 `confirmed_ota`。核对文件外的许可来源。JSON 本身不证明授权。
- compat.json、mutex.json、drain.json 分别对应 `make_valid_compat_audit`、`make_valid_mutex_state`、`make_valid_drain_state`，均绑定同一 operation_id。隔离副本使用 direct_controlled_host 且保持 freeze_active。部署冻结与业务暂停分别记录。
- live 模式下，compat.json 的 `ota.confirmed_ota` 与许可中的五字段身份一致。锁内从只读挂载读取规范的 state 和 active，再按代号核对快照原文摘要和发行字段。主本失效时仅接受同一确认代且完全匹配的恢复副本，另行排查副本损坏。核对两份降级文件的前后摘要、inode 与重写事件。文件确实全程不存在时记录 `verified_absent: true` 及两个空摘要，任何重写均停止。
- 先记录原入站状态，再停新写入与新 WS，等 HTTP 和 WS 排空。逐条核对接收清单，接收 ID 与 PG 主键分别保存。用唯一标记及剧集、时间、模式、颜色、发送者、剧透标记和完整内容核对恰好一行。归档超时或关联不明禁止切换，不能补写。核对每个房间最后断线后的 Redis 冻结位置、暂停状态和剩余 TTL。记录带 UTC 时区的 `observed_at` 和 `emptySince`。切换、复原和重连各用正整数秒预算，合计须同时满足 Redis 剩余 TTL 和原五分钟窗口。每次写前重新取证，禁止续期或复活。
- expected.json 采用 `make_healthy_verify_pair` 的预期结构，补齐 expected_image_ref。预置隔离 demo 进度和带 TTL 的唯一日历样本，断开上游。Admin 令牌只通过本次隔离进程环境传入。

```bash
set -euo pipefail
tool=(python3 -B .agents/scripts/api_recovery.py)
project=(--docker-context "$CTX" --project-name "$PROJECT" -f "$COMPOSE" --env-file "$ENV_FILE")
check=("${project[@]}" --host-id "$HOST_ID" --permit-file "$E/permit.json"
       --compat-file "$E/compat.json" --mutex-file "$E/mutex.json")
write=("${check[@]}" --lock-file "$LOCK" --drain-file "$E/drain.json")
"${tool[@]}" preflight "${check[@]}"
"${tool[@]}" render-check "${project[@]}" --target-image "$TARGET"
"${tool[@]}" drain-check --drain-file "$E/drain.json"
# 逐项核实原件、锁和本次暂停归属后才执行
"${tool[@]}" switch "${write[@]}" --backup-dir "$E/backups" > "$E/switch.json"
```

只执行 `up -d --no-build --pull never --no-deps api`。切换回执不代表验收完成。锁外探测期间仍冻结写者并保留在途记录。核对启动日志、PG 连接和进度 42000/v7、Redis 连接及首次日历命中、Admin 401/200、向量模式、内外健康、版本四字段和真实客户端。通过独立 Redis 命中证据后才传入下方标志。另从无临时覆盖的常规配置重建一次并复验，核对同一 PG 弹幕行、卷和其他容器。

```bash
"${tool[@]}" verify "${project[@]}" --expected-file "$E/expected.json" \
  --base-url "$PROBE" --redis-hit-verified
```

### 中断、复原和恢复入站

- 回执丢失时先只读核对实际配置、容器和远端结果。`query-op --state-file "$E/incident.json"` 仅分析已取得的现场记录。只写了配置且原实例未动时，持共享锁核对本次写入摘要、原件和许可，只还原配置。已生效只补确认，未知、迟到、接管或失权绝不重放。
- 确认探测失败后，在仍冻结、无后继接管或新业务写入、许可允许、原镜像仍兼容的前提下，重新取证并更新排空材料。按 `evaluate_conditional_rollback` 准备 rollback.json，含本次 switched_container_id、switched_config_fingerprint、expected_current_env_sha256 与 expected_original_env_sha256。仅一次执行 `"${tool[@]}" rollback "${write[@]}" --state-file "$E/rollback.json" --backup-file "$BACKUP"`，BACKUP 取自原切换回执。重新执行全套验证。复原失败立即冻结，不循环尝试。
- 重新持锁核实身份、配置、权限和暂停归属后，只恢复本次暂停且原本开放的入口。核对房间在原宽限期内恢复并可播放。只在隔离样本 PUT 43000、expectedVersion=7，GET 与 PG 同为 43000/v8。出现新写入立即作废原补偿许可。原停、失权、接管或结果不明均不解冻。关闭本次连接、进程与临时资源，保留受限原件及未决证据。
