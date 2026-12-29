# Admin 单服务恢复与隔离演练

只恢复已经运行的 `admin`。禁止整栈构建、改写路由、修改 API 或数据、重建其他服务。Web 缺少构建入口不影响 Admin 的判断。生产样例只给出 build，ECS 配置没有 admin。两者、Web 站点和首页 200 均不能证明目标存在。

**先核准再操作。** 这里的命令面向断开生产、没有用户数据的一次性 Compose 主机。真实恢复另需针对目标、读取权限、时间窗与复原的独立许可。脚本校验输入，不能签发许可、发现所有写者或代替运维人员确认有效路由。不得用示例记录代替现场证据。

## 1. 核对主机与原件

在干净检出根目录使用 Python 3.9+ 标准库、支持 `!reset` 和 `config --hash admin` 的 Docker Compose（实测 5.7.0）。真实浏览器演练还需 Node.js 22+、本机 Chrome 和可访问的隔离回环端口。只运行本地回归时用 `npm ci`、`npm --workspace=@kirastream/admin run build`、`python3 -B .agents/scripts/test_admin_recovery.py`。回归夹具与新编译产物不能替代历史原件。

1. 从可信记录取得两版配置、镜像仓与不可变摘要、对应平台和本地镜像 ID、静态资源清单、来源提交和运行尝试。仅允许原项目、同一组配置和相同路由下的镜像替换。缺历史记录、只有样例或标签、重新构建同名镜像、需要改挂载、网络或代理才能回退时停止。
2. 核对独占窗口与所有写者，排空涉及该主机、配置或 API 兼容性的操作。旧 OTA 的 env 模式会重建 API，live 模式单独更新快照仍需确认依赖未漂移。队列、ECS 与 OTA 许可均不授予 Admin 权限。不能约束并发写者、出现撤权或状态不明时停下。
3. 指定已核实的 Docker 上下文 `CTX`、项目 `PROJECT`、绝对路径 `BASE`、本次私有目录 `RUN` 和该主机所有写者共用的锁路径 `LOCK`。锁须在受控目录，不能用各自的临时路径。按原顺序保留所有 Compose 文件及环境文件，在以下命令中分别追加 `-f` 或 `--compose-file` 及 `--env-file`。不要改变默认上下文。关闭命令跟踪、敏感日志与抓包，禁止打印渲染配置。

```bash
set -euo pipefail
umask 077
tool=.agents/scripts/admin_recovery.py
python3 -B "$tool" check-isolation
python3 -B "$tool" docker-inspect-target --docker-context "$CTX" --project "$PROJECT"
for image in "$CURRENT_REF" "$TARGET_REF"; do
  docker --context "$CTX" pull "$image"
  docker --context "$CTX" image inspect --format '{{.Id}} {{.Os}}/{{.Architecture}} {{json .RepoDigests}}' "$image"
  docker --context "$CTX" compose -p "$PROJECT" -f "$BASE" config --format json |
    python3 -B "$tool" fingerprint --image "$image"
done
```

核对 `docker info` 的引擎 ID、唯一运行实例的完整 ID、镜像 ID 与 Compose 服务哈希。指纹为渲染项目移除 Admin build、代入指定镜像后对规范 JSON 的 SHA-256，须与独立存档比对。记录其他容器、卷、网络、Web 站点及持久文件指纹。每次执行前后人工对照。此执行器要求同一项目内唯一运行的 `api`、`caddy` 和 `admin`，无法确认时停下。

## 2. 先验读旧版和隔离候选

对每版分别使用可信产物目录 `DIST`、可信清单文件 `MANIFEST`、独立核定的 API 源 `API`、源站 `SOURCE` 和外部入口 `ENTRY`。从历史构建原件生成清单时使用 `build-manifest --dist-dir "$DIST" --output "$MANIFEST"`，禁止从待验页面反推。构建时 `VITE_API_BASE_URL` 已固化，默认回退到回环地址。静态审计只检查包内线索，不能证明浏览器可用。

```bash
python3 -B "$tool" audit-bundle --bundle-dir "$DIST" --expected-api-origin "$API" --allow-loopback-origin
python3 -B "$tool" probe-assets --origin-url "$SOURCE" --external-url "$ENTRY" --manifest "$MANIFEST"
node .agents/scripts/admin_browser_drill.mjs "$CHROME" "$ENTRY" "$API" "$MANIFEST" token --isolated-no-user-data
```

仅隔离演练允许回环。浏览器命令仅支持两个 `http://127.0.0.1:端口` 源，`CHROME` 指向可执行文件。先以非执行方式核对首页和清单内 JS、CSS 的路径、类型及解码后字节摘要。错误缓存、缺块、200 HTML 兜底或跳转都须停止。受限浏览器用空白临时配置，在导航前经 CDP Fetch 限定精确静态 GET、概览 GET 和必要 OPTIONS。禁止注入令牌、伪造成功响应或访问历史、词表、索引和写接口。核对首次加载、重试、5 秒轮询、DOM 渲染与服务端脱敏计数。无隔离条件或无法阻断则不开页面，记录缺口。

按已有策略另用受限探测端验读。预先准备 `counts.json`，六个非负整数键为 `activeRooms`、`onlineConnections`、`totalDanmakus`、`filterWordCount`、`trackedProgressCount`、`fingerprintCount`。令牌只在该进程的环境中提供。以下示例中 `API` 为独立批准源，`OBSERVED_API` 为核验的实际目标。

```bash
python3 -B "$tool" probe-overview --api-url "$OBSERVED_API" --allowed-api-origin "$API" \
  --auth-policy token --token-env ADMIN_PROBE_TOKEN --expected-version "$VERSION" --baseline "$RUN/counts.json"
```

- 只发 `GET /api/v1/admin/overview`，禁重定向，核对协议、主机、端口和路径。令牌模式缺令牌和错令牌均须 401 UNAUTHORIZED，有效令牌须 200 且版本与六数相符。浏览器如原本受限，分列受限与已验证读取两项结果。原可读而换包后不可读判失败。
- 无令牌时两条命令都选 `tokenless` 并去掉 `--token-env`。存在实际独立登录层时受限探测改用 `--auth-policy login_layer --session-env ADMIN_PROBE_COOKIE`，核对拒绝与合法会话。浏览器脚本不模拟登录，单独按获准登录层做同等网络隔离验证。不能由受限端成功推定浏览器已登录。

## 3. 许可、观察和定向替换

在私有目录准备两份独立 JSON。字段示例可对照 [测试夹具](../../.agents/scripts/test_admin_recovery.py) 的 `_sample_permit` 和 `_observations`。所有值都要来自实际核准与观察。

- `permit.json` 绑定 `permit_type=admin_recovery`、`repository=red060324/kirastream`、`service=admin`、`data_scope=isolated_overview_read_only`、`host_id`、`docker_context`、`compose_project`、`current_container_id`、`admin_origin`、`expected_api_origin`、`proxy_mapping`、`auth_policy`。两版分别有 `current_image_ref`、`target_image_ref`（仓库名加 `@sha256:` 与 64 位十六进制）、`current_local_image_id`、`target_local_image_id`。`config_fingerprints` 和 `trusted_static_manifest` 均以 `current`、`target` 为键。还须有 `origin_sha`、`origin_attempt`、`operation_id`、带时区的 `valid_until`、布尔值 `rollback_allowed`。撤权立即停用并标记 `revoked`。
- `observations.json` 从独立运行记录核对 `operation_id`、`origin_attempt`、实际生效的 `proxy_mapping`（`external_origin`、`upstream_service`、`upstream_port`）、`proxy_container_id`、`api_container_id`、`api_origin`、`auth_policy`。实际验读并确认两版兼容、冲突已排空、许可仍有效后，才能将 `current_compatible`、`target_compatible`、`conflicts_cleared`、`permission_active` 分别记为真。不得从许可反填现场值。

```bash
args=(--permit "$RUN/permit.json" --observations "$RUN/observations.json" --compose-file "$BASE" --lock-file "$LOCK")
python3 -B "$tool" validate-permit --permit "$RUN/permit.json"
python3 -B "$tool" docker-apply "${args[@]}"
# 复核预览和独立执行许可后，仅执行一次，使用尚不存在的回执文件
( set -C; python3 -B "$tool" docker-apply "${args[@]}" --execute > "$RUN/applied.json" )
```

执行器在互斥内复查身份、指纹和文件，临时覆盖只设置 `services.admin.image` 并用 `build: !reset null` 禁用构建。整份渲染清单只能有这一处服务变化。实际命令尾部固定为 `up -d --no-build --pull never --no-deps admin`。不得添加清理孤儿、重建依赖等选项。记录新容器和镜像 ID、配置指纹及兄弟服务身份。临时覆盖退出后删除，后续按原模板构建不会自动保留该版本。

## 4. 复核、复原和退出

释放锁后从真实入口重复第 2 节，再核对归属及其他服务。只在确认失败、现役实例仍属于本次、复原许可有效、原件可取且原版仍兼容时重新加锁复原一次。保留原回执不改，以副本 `failure.json` 记录 `operation_id`、`replaced_container_id`、`applied_config_fingerprint`、`applied_service_hash` 及实测 `outcome=failed`、`failure_confirmed=true`、`rollback_attempts=0`、`original_artifacts_available=true`。更新现场观察，原版 API 兼容检查结果另存为 `compat.json`，仅成功时 `ok` 为真。

```bash
restore=(--operation-state "$RUN/failure.json" --original-api-compat "$RUN/compat.json")
python3 -B "$tool" docker-rollback "${args[@]}" "${restore[@]}"
# 在受限操作记录登记本次尝试后执行，禁止复用回执重放
( set -C; python3 -B "$tool" docker-rollback "${args[@]}" "${restore[@]}" --execute > "$RUN/restored.json" )
```

复原后重复身份、资源、浏览器和概览检查。失联、强停、丢回执或重复通知先按原操作与尝试核查，已切换只核实。存在接管、状态未知、原件不可取、依赖漂移或复原失败时冻结操作，另行修复。撤权只停本端新动作。退出时关闭浏览器与轮询、连接、临时配置和认证材料。残锁先核对原进程与在途操作，不按超时强删。仅回收本次隔离环境，禁止对共享项目执行 down。受限保存必要的操作与指纹记录，公开结果只列代号、状态、摘要和计数，不留请求头、查询串、响应正文、会话、HAR 或用户数据。
