# 实施选择

## 现状和证据

本方案基于已通过独立复核的 `research.md`（`R-1`–`R-5`、`E-1`–`E-8`、`U-6`–`U-8`）及 `spec.md`（`I-1`–`I-8`、`AC-1`–`AC-5`）：
- **可复用底座**：`:core-music` 四端 KMP 结构、`QuickJsSandboxAdapter` 单线程派发器与 `markSlotWedged` 防自旋锁死机制、`MusicHttpGuard` 无 Cookie/重定向/流式 2MB 截断守卫、`Sha256` 纯 Kotlin 实现（`MusicHttpGuard.kt#L211-L358` 已内置 `Sha256.hex(ByteArray)`）、`LxScriptStore`（Room `v2` `music_lx_scripts` 表）与 `MusicPreferences`（`KeyValueStore` 独立 `music_*` 键）均可直接演进，无需改动 Room schema 或触碰 `:core-common`/`:core-anime`。
- **对称架构参考**：番剧 `RecommendedKazumiRules.kt` / `KazumiRuleCatalog.kt` / `RuleUpdates.kt` / `RuleManagerScreen.kt` 提供了经验证的自托管仓库推荐模式（主仓零第三方源站、默认指向 `red060324/kirastream-rules`、`sha256` 完整性校验与镜像回退）。音乐域在 `:core-music` 独立实现对称版本，保持与 `:core-anime` 零依赖。

## 最小替代与推荐

严格按 **`Contract -> Core Engine/Domain -> Adapter -> UI Wiring`** 顺序实施：

### 阶段 1：契约、元数据模型、URL 规范化与 R8 守卫（`:core-music` `commonMain` + `consumer-rules.pro`）
1. **`MusicModels.kt` & `core-music/consumer-rules.pro`**：
   - 新增 `@Serializable enum class LxScriptImportKind { HTTPS_URL, TEXT_PASTE, LOCAL_FILE }`、`@Serializable data class LxScriptOriginMeta(val scriptId: String, val importKind: LxScriptImportKind, val sourceUrl: String? = null, val updatedAtEpochMs: Long = 0L)`、`@Serializable data class MusicSourceCatalogItem(val id: String, val name: String, val version: String, val url: String, val author: String = "", val description: String = "", val sha256: String? = null, val platforms: List<String> = emptyList())` 与 `@Serializable data class LxPlatformProbeResult(val sourceCode: String, val reachable: Boolean, val latencyMs: Long = 0L, val errorSummary: String = "")`。
   - **R8 显式保护**：在 `apps/android/core-music/consumer-rules.pro` 显式新增 `-keep class io.github.red060324.kirastream.music.domain.LxScriptImportKind { *; }`（`LxScriptOriginMeta$$serializer`、`MusicSourceCatalogItem$$serializer` 与 `LxPlatformProbeResult$$serializer` 由通配规则保护，并在 `V-6.a` 实测全部 4 项 DEX 保留）。
2. **`MusicPorts.kt` & `LxUrlNormalizer`**：
   - `MusicPreferences` 新增 `PlatformLock` 串行读写，独立 `music_*` 前缀键扩展为 6 键（与既有 25 个番剧/应用设置键及流缓存配额键零交集；同步更新类 KDoc 与单测）：
     - 原 3 键：`music_preferred_quality`、`music_play_mode`、`music_active_script_id`
     - 新增 3 键：`music_script_meta_json`、`music_source_repo_url`、`music_source_repo_mirror`（`isSourceRepoMirrorEnabled()` 默认 `false`）
     - 提供 `getAllScriptMeta()`、`getScriptMeta(scriptId)`、`putScriptMeta(meta)`、`removeScriptMeta(scriptId)`、`findScriptIdBySourceUrl(normalizedUrl)`、`getSourceRepoUrl()`/`setSourceRepoUrl(url)`、`isSourceRepoMirrorEnabled()`/`setSourceRepoMirrorEnabled(enabled)`；JSON 解析异常安全降级为空映射。
   - 新增 `LxUrlNormalizer`：
     - `normalizeScriptHttpsUrl(rawUrl: String): String`：先调 `MusicHttpGuard.validateHttpUrl(rawUrl, requireHttps = true)` 严拒 `http://`（含 `http://github.com/.../blob/...`）及非 HTTPS 协议；去空白、去 `#fragment`、小写 scheme 与 host；支持将 `https://github.com/<owner>/<repo>/blob/<rest>` 转换为 `https://raw.githubusercontent.com/<owner>/<repo>/<rest>`（保留 query）；
     - `formatDisplaySource(url: String): String`：剥离 `userinfo`、全部 `?query` 与 `#fragment`，仅展示干净的 `host/path`。
   - `JsSandboxPort` 新增 `clearCircuit(scriptId: String)` 与 `probeScript(script: LxScriptRecord, probeTracks: List<Pair<AudioTrack, AudioQuality>>, perPlatformTimeoutMs: Long = 8_000L): List<LxPlatformProbeResult>`（均提供默认实现以兼容假替身）。

### 阶段 2：沙盒兼容、并发安全、隔离测活与 `MusicHttpGuard`（`:core-music` `commonMain`）
1. **`MusicHttpGuard.kt`**：
   - `GuardedHttpResponse` 新增 `val statusMessage: String = ""`。
   - `execute(...)` 新增 `timeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS`（钳制在 `100L..15_000L`）：外层 `withTimeout(clampedTimeoutMs)` 包裹全重定向链（超时归一化为脱敏 `MusicError.NetworkFailure`），仅在 `client.pluginOrNull(HttpTimeout) != null` 时设 Ktor `timeout {}`；HTTP 方法 `.trim().ifBlank { "GET" }.uppercase()` 校验白名单（`GET`/`POST`/`PUT`/`DELETE`/`HEAD`/`PATCH`/`OPTIONS`）；仅当 `currentMethod != HttpMethod.Head` 时检查 `declaredLen > maxBytes`，`bodyAsChannel()` 循环保持 2MB 硬上限；剥离原始 `Content-Type` 后经安全 `TextContent(currentBody, resolvedContentType)` 发包。
2. **`QuickJsSandboxAdapter.kt`**：
   - **Bootstrap 运行时补齐**：`console.*`、严格 Latin-1 `atob`/`btoa`（`>255` 抛 `InvalidCharacterError`，支持无 `=` Base64）、`URL`/`URLSearchParams`、`Buffer.{from,isBuffer,alloc,concat,byteLength}`、`global`/`self` 兜底、`lx.on` 返回 Promise、`lx.send(updateAlert)` 静默返回 Promise、`__host_get_raw_script()` 注入 `currentScriptInfo.rawScript`、`lx.request` 大小写不敏感查重 `Content-Type`（兼容对象/字符串 `form` 与对象 `body`）+ 透传 `timeout` + 宽松 `JSON.parse(body.trim())` + 完整响应字段。
   - **初始化与载荷补齐**：`parseSupportedSources` 在 `actions` 数组存在时过滤包含 `"musicUrl"`（省略 `actions` 保持兼容）；`buildLxRequestPayload` 补充 `title`/`artist`/`album`/`_types`（`kg` 始终含 `128k: { hash }` 及有效高音质 hash）；默认 `MEMORY_LIMIT_BYTES = 32L * 1024L * 1024L`、`DEFAULT_INIT_TIMEOUT_MS = 10_000L`（在 T-2 以真实可执行代码 ~850KB 合成脚本实测校准，如逼近上限调至 48MB）。
   - **并发、定时器与生命周期加固**：
     - 状态变量 `evalRunning`/`currentActiveReqKey` 均在 `PlatformLock` 下读写（零 `java.*`）；
     - 排队超时与执行超时解耦：`withTimeoutOrNull(resolveTimeoutMs) { slot.resolveQueueMutex.lock(); true }` 排队失败仅抛 `ScriptTimeout` **绝不** `markSlotWedged`；持锁后独立 `withTimeout(resolveTimeoutMs)` 执行并在 `finally` 解锁；
     - `createAndBootSlot(..., onWedged: suspend (ScriptSlot) -> Unit)` 与持锁 `resolveMusicUrl` 超时均检查 `!evalCompleted || slot.isEvalRunning()`；
     - HTTP/Timer Job 捕获创建期 `ownerReqKey`，`resolveMusicUrl` `finally` 无论成败统一 `cancelPendingRequestsFor(reqKey)` 并清理 JS 回调表、重置 `currentActiveReqKey = ""`；
     - 宿主定时器上限 `MAX_TIMERS_PER_SLOT = 128`、`setInterval` 最小周期 `>= 16L` ms；
     - 拆分 `suspend fun closeNormally()`（短超时 `300ms` 抢 `evalMutex` 在 `slot.dispatcher` 上 `runtime.close()` 后 `dispatcher.close()`；抢不到则**同时跳过双 `close()`** 并记 `wedged` + 递增对应孤立计数器）与非阻塞 `override fun close()`（禁止 `runBlocking`）；**全部 `finally` 与 `catch (CancellationException)` 中调用 `closeNormally()` 的路径强制包裹 `withContext(NonCancellable) { slot.closeNormally() }`**，杜绝页面销毁取消协程时跳过原生释放造成泄漏；
     - `clearCircuit(scriptId)` 移除 `circuitOpenUntil[scriptId]`。
   - **隔离一次性测活槽位（`probeScript`）**：
     - 维护独立计数器 `probeOrphanedThreadCount`（独立上限 `MAX_PROBE_ORPHANED_THREADS = 3`，**绝不共享或触碰活跃槽的 `orphanedThreadCount`、`circuitOpenUntil` 或 `activeSlot`**）；
     - `createAndBootSlot(..., onWedged = ::markProbeSlotWedged)` 使得测活槽无论在**初始化阶段**还是**逐平台解析阶段**卡死，均严格只走 `markProbeSlotWedged(slot)`（仅增 `probeOrphanedThreadCount`、跳过双 `close()`），绝不污染 `circuitOpenUntil` 或连坐健康活跃脚本；
     - 测活 `finally` 强制 `withContext(NonCancellable) { if (!slot.isWedged) slot.closeNormally() }` 确保正常退出与中途取消均 100% 释放隔离槽。

### 阶段 3：五平台目录修复（`:core-music` `commonMain`）
1. **`CatalogJsonSupport.kt`**：`getText` 与 `postJsonObject` 均在 `headers.entries.none { it.key.equals(HttpHeaders.UserAgent, true) && it.value.isNotBlank() }` 时才补 `DESKTOP_UA`。
2. **`MgCatalogPlatform.kt`**：发现歌单迁至 `playlist-square-recommend/v1.0`（递归深度上限 8、按 `resId` 去重、按 `limit.coerceIn(1, 30)` 截断）；歌单详情迁至 `MIGUM3.0/resource/playlist/song/v2.0`（分页硬上限 2 页 / 100 首）+ `resource/playlist/v2.0` 元数据（次要请求局部降级不吞 `CancellationException`）；`parseSong` 兼容 `singerList`/`img1..3`/`lrcUrl` 且规范化 `lrcUrl`；歌词回退迁至 `resourceinfo.do` -> `normalizeHttpsUrl(resource[0].lrcUrl)`。
3. **`KgCatalogPlatform.kt`**：三个 `m.kugou.com` 接口统一 Mobile UA、歌单详情补尾斜杠、`parseMobileSong` 取 `trans_param.union_cover` 替换 `{size}` 为 `400`、`parseSearchSong` 保留非全零有效 `HQFileHash`/`SQFileHash`/`ResFileHash`。
4. **`KwCatalogPlatform.kt`**：歌词优先 `kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=...&httpsStatus=1`，显式重抛 `CancellationException`，空结果或非取消异常回退旧接口。

### 阶段 4：自托管推荐音源仓库（`:core-music` `commonMain`）
1. **`RecommendedMusicSources.kt` & `MusicSourceCatalog.kt`**：
   - `RecommendedMusicSources.DEFAULT_REPO_URL = "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json"`，`DEFAULT_REPO_PREFIX = "https://raw.githubusercontent.com/red060324/kirastream-rules/"`（零第三方源站域名）；
   - `MIRROR_PREFIXES = listOf("https://gh-proxy.org/", "https://ghfast.top/")`；
   - `MusicSourceCatalogParser`：
     - `validateAndNormalizeRepoUrl(raw)`：唯一确定规则——先校验非空、无空白/控制字符、无 `userinfo`（`@` in authority）、必须 `https://`；经 `LxUrlNormalizer.normalizeScriptHttpsUrl` 自动将 GitHub `blob` 链接转为 `raw`，若转换后 host 仍为 `github.com` 则明确拒绝（「请使用 raw 或 GitHub blob 文件链接」）；不以 `.json` 结尾时规范化追加 `/index.json`；非法地址抛明确中文错误且调用方**不覆写**已保存的 `music_source_repo_url`；
     - `isDefaultRepo(url)`：剥离任何 `MIRROR_PREFIXES` 后严格判定是否以 `DEFAULT_REPO_PREFIX` 开头（忽略大小写）；
     - `isMirrorProxyUrl(url)`：判定 URL 是否以任一 `MIRROR_PREFIXES` 开头；
     - `buildCandidateUrls(rawUrl, useMirror)`：先剥离既有镜像前缀还原原始 URL；仅当 `useMirror == true` 且为 `https://raw.githubusercontent.com/...` 时生成 `[mirrors..., raw]`，否则仅返回 `[raw]`；
     - `parseIndex(rawJson, repoUrl)`：通过 Ktor `Url` 安全解析 `repoUrl` 得 `repoBaseDir`（末尾无 `/`）；严格解析 JSON 数组，校验非空唯一 `id`、非空 `name`、非空 `version`：
       - `url` 若为绝对地址：必须 `https://` 开头（拒收 `http://`/`//`/`file://`/`javascript:`），剥离任何 `MIRROR_PREFIXES` 防止清单借代理前缀绕过校验，再经 `LxUrlNormalizer.normalizeScriptHttpsUrl` 规范化；
       - `url` 若为相对路径：严禁以 `/`、`\`、`//` 开头，严禁包含 `..` 路径段、`\`、控制字符、空白或 `://`，拼接 `"$repoBaseDir/$rel"` 后校验最终 URL 严格以 `"$repoBaseDir/"` 为前缀防仓库逃逸；
       - `sha256`：若非空先 `.trim().lowercase()` 再严检 `^[a-f0-9]{64}$`（不合法拒绝该条目）；
     - `compareVersions(remote, local)`：去除前导 `v`/`V` 后按 `.` 分段逐段数值比较（保证 `v1.10.0 > v1.2.0`）；
     - `computeStatus(item, installedScripts, scriptMetaMap)`：**严格按规范化 `item.url` 匹配 `LxScriptOriginMeta.sourceUrl`**（绝不按 `name` 匹配！），未命中为 `ADD`，命中后若 `compareVersions(item.version, existing.metadata.version) > 0` 为 `UPDATE`，否则为 `INSTALLED`。
   - `LxScriptProvider` 新增：
     - `fetchSourceCatalog(repoUrl, useMirror): List<MusicSourceCatalogItem>`：先 `validateAndNormalizeRepoUrl`，再遍历 `buildCandidateUrls(normalizedRepoUrl, useMirror)` 拉取（非 2xx 保留 HTTP 状态码以便 UI 精准区分 404 与一般网络失败；`SecurityViolation` 与 `CancellationException` 立即抛出不回退），最后调用 `parseIndex`；
     - `installFromCatalogItem(item, repoUrl, useMirror, activateForNew = true): LxScriptRecord`：
       - **安全红线**：`val requireSha256 = useMirror || !item.sha256.isNullOrBlank() || isDefaultRepo(repoUrl) || isDefaultRepo(item.url)`；若 `requireSha256 && item.sha256.isNullOrBlank()` 立即抛 `MusicError.SecurityViolation("通过镜像或默认仓库安装可执行脚本必须提供有效 sha256 校验值")`；
       - 遍历 `buildCandidateUrls(item.url, useMirror)` 下载：若某候选 URL 为镜像代理则强制要求 `item.sha256 != null`；收到 2xx 响应后按**原始响应字节 `Sha256.hex(resp.bodyBytes)`** 核对 `expectedSha256`，不匹配立即抛 `MusicError.SecurityViolation("音源脚本 sha256 校验失败，已拒绝安装")` 且**绝不回退到下一个候选静默吞错**（仅网络/非 2xx 故障可回退下一个候选）；
       - 沙盒 `validateScript(rawScript)` 通过后，按原始规范化 `item.url`（不含代理前缀）查本地同来源记录：
         - **已存在同来源记录（仓库「更新」）**：写盘前复核记录仍存在，**严格保留最新 `latest.isActive`**（不顶掉当前活跃源）、保留原 `scriptId`、先写 meta 再存库（失败回滚）、驱逐旧槽并清熔断；
         - **首次安装（仓库「添加」）**：新建记录，按 `activateForNew`（默认 `true`）启用并在切活时驱逐旧活跃槽，持久化原始规范化 `item.url` 元数据。

### 阶段 5：`LxScriptProvider` 生命周期、一键测活与 `MusicSourceConfigScreen` UI（`:core-music` + `:app`）
1. **`LxScriptProvider.kt`**：
   - 本地 `importFromText` / `importFromHttpsUrl` / `updateScriptInPlace` / `deleteScript` 按阶段 4/前轮规范实现；
   - `probeScript(scriptId, catalogService)`: 取出脚本宣称的合法五平台列表（若空则直接返回空列表供 UI 提示）；逐平台在 `withTimeout(5_000L)` 内经 `catalogService` 获取 1 首公开目录热曲（显式 `catch (e: CancellationException) { throw e }`，仅将非取消异常/超时记为「目录取样失败」而不阻塞其余平台）；将取样成功的 `(track, quality)` 列表交 `sandboxProvider().probeScript(script, pairs)`，合并并按声明顺序返回 `List<LxPlatformProbeResult>`。
2. **`MusicSourceConfigScreen.kt` & `KiraNavGraph.kt`**：
   - `KiraNavGraph.kt` 向 `MusicSourceConfigScreen` 注入已有 `app.musicCatalogService`；
   - `MusicSourceConfigScreen`：
     - 接入 `SnackbarHost`、`updatingScriptIds`、`probingScriptIds`、`probeResults`（在脚本任意路径更新成功后执行 `probeResults -= scriptId` 清除旧结果）；
     - 卡片采用防挤压分层排版：首行名称+版本+右侧启用徽标；中段作者/简介、紧凑平台+聚合音质、干净 `host/path` 来源标签（`meta == null` 隐藏来源与更新按钮）；独立底部操作行（「测活」「更新」「删除」，测活中显示 `测活中…` 并互斥禁用该卡三按钮，更新中互斥禁用该卡三按钮）；最下方 `FlowRow` 展示各平台测活结果标签；切换启用另一脚本不取消测活，页面销毁自动取消协程并经 `NonCancellable` 释放隔离槽；
     - `filePickerLauncher` 传 `LOCAL_FILE`，弹窗失败保留 `urlText`/`pasteText`；删除弹窗对活跃源附简短暂停解析提示；
     - 底部「推荐音源仓库」区：**默认不自动联网**；维护 `repoAddress`（初始为 `preferences.getSourceRepoUrl().ifBlank { RecommendedMusicSources.DEFAULT_REPO_URL }`）、`repoMirror`（默认 `false`，旁附简短安全提示）、`repoGeneration`（修改地址、点「使用默认仓库」或切换镜像开关立即清空 `catalogItems` 并 `repoGeneration++` 丢弃迟到响应）；点「检查仓库」校验地址（非法地址报错且不覆写已保存地址）后拉取清单，区分 HTTP 404 与一般网络失败给出温和引导，列表项按规范化 `sourceUrl` 计算并展示「添加」/「更新」/「已安装」与单卡安装进度。

## 约束与清理

- **SQL / Room**：`KiraLocalDatabase` 严格保持 `version = 2` 及 `2.json` 不变；6 个 `music_*` 键经 `PlatformLock` 串行化并与既有 25 键零交集。
- **Redis / Go API / OpenAPI / WS / Electron IPC**：纯客户端 `:core-music` + Android 壳改造，不涉及服务端与桌面 IPC。
- **资源生命周期、KMP、R8 与供应链安全**：`ScriptSlot` 零 `java.*`、全部 `finally` 关闭受 `NonCancellable` 保护、测活隔离槽全阶段（含初始化）独立配额、代理镜像/默认仓库下载 `.js` 强制校验原始字节 `Sha256.hex(resp.bodyBytes)` 且篡改不回退吞错、相对路径严防逃逸、`consumer-rules.pro` 显式保护 `LxScriptImportKind`、主仓零第三方 `.js` 或第三方侵权源站。

## 风险与回退

- 全部改动在独立特性分支 `feat/lx-source-compat-and-catalog`，不改 Room schema，新增 `music_*` 偏好键具备空降级能力；如线上出现异常可直接 `git revert` 整个 PR 无损回退，绝不损失用户既有歌单、已安装脚本、番剧库或离线文件。
