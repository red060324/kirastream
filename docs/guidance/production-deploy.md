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
