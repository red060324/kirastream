# 社区洛雪音源兼容性修复、五平台目录修正与音源仓库管理调研

Kind: feature
Risk: high
Branch: feat/lx-source-compat-and-catalog
Base: 093b5bbb0c2fdb3b6828efd0f4dc74a0c2106053

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|选择方案 A：直接调研社区常用洛雪 `.js` 音源的实际运行需求，补齐沙盒兼容与五平台实测故障，让社区常用源能直接导入并稳定播放|当前会话 2026-12-23 用户指令（“A，你直接找社区里的比较常用的直接拿来用，然后看一下怎么管理的”）|
|U-2|目标|设计并实现清晰的音乐音源管理方式（覆盖来源记录/去重覆盖/手动更新、清晰状态与防误删，以及由用户拍板的仓库索引/测活策略）|当前会话 2026-12-23 用户指令（“然后看一下怎么管理的”）|
|U-3|限制|遵循 KiraStream 合规红线与既有 Kazumi 规则仓库范式：主仓库 `red060324/kirastream` 绝不内嵌第三方受版权/盗链风险 `.js` 脚本源码，也不硬编码第三方侵权音源地址|仓库规范 `AGENTS.md` 与 `apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/RecommendedKazumiRules.kt#L11-L18`|
|U-4|限制|严格保持 KMP 微内核边界：`:core-common` 零业务污染，`:core-music` 与 `:core-anime` 零依赖，`commonMain` 禁止平台 import，不做暗箱跨源替换|仓库规范 `AGENTS.md`、`.agents/skills/kirastream-kmp-architecture/SKILL.md`|
|U-5|限制|保持 Room `v2` 非破坏兼容（不新增不必要的 Room schema 迁移），既有歌单、已安装脚本、番剧数据与基线测试零退化|M2 基线 `093b5bbb` (`apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicRoomEntities.kt#L77-L89`)|
|F-1|现状|当前主仓库遵循零第三方侵权源站/脚本红线，`LxScriptProvider` 严格按曲目 `sourceCode` 单激活脚本或显式 `overrideScriptId` 解析（禁止暗箱跨源替换），`MusicSourceConfigScreen` 提供 HTTPS/粘贴/本地文件三种导入入口与音质偏好|`apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/RecommendedKazumiRules.kt#L11-L18`、`apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/LxScriptProvider.kt#L24-L158`、`apps/android/app/src/main/java/io/github/red060324/kirastream/ui/music/MusicSourceConfigScreen.kt#L68-L215`|
|F-2|现状|当前 `apps/android` 包含四端 KMP 微内核 `:core-common`（业务无关）、`:core-anime` 与 `:core-music`（彼此零依赖，`commonMain` 零平台 import），Room `kira_local.db` 当前为 `v2`（含 `offline_downloads` 与三张音乐表），基线全部 50 个测试文件 / 175 `@Test` 绿灯|`apps/android/app/src/main/java/io/github/red060324/kirastream/data/music/MusicRoomEntities.kt#L1-L89`、`apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/port/MusicPorts.kt#L121-L159`、`.agents/skills/kirastream-kmp-architecture/scripts/check_kmp_boundaries.sh#L1-L80`|
|U-6|确认|确认采纳提议 A（`I-7`）：对称番剧「规则管理」`RecommendedKazumiRules` 模式实现音乐音源仓库推荐与订阅（默认指向用户自托管 `red060324/kirastream-rules/main/music/index.json`，支持自定义标准 JSON 清单地址、一键安装与版本更新，镜像加速默认关闭且走镜像下载 `.js` 强制 `sha256` 校验）|当前会话 2026-12-24 用户明确批复（“1、我们也做像类似番剧这里的片源推荐，做音源推荐可以吗？”）|
|U-7|确认|确认采纳提议 B（`I-8`）：在音源卡片提供手动一键「测活」（使用独立隔离沙盒槽位抽样检测各宣称平台直链可用性，不打断后台播放、不连坐活跃源熔断）|当前会话 2026-12-23 用户明确批复（“B可以”）|
|U-8|确认|确认默认策略 C：严格保持全局单激活脚本 + 手动点击更新，不做后台静默自动更新，也不在 UI 展示脚本推送的 `updateAlert` 外部公告|当前会话 2026-12-24 用户明确批复（“2、行”）|

## 用户现场与影响

当前 `main`（`093b5bbb0c2fdb3b6828efd0f4dc74a0c2106053`，已合入 M2 `20261223-m2-core-music`）已具备洛雪 `.js` 导入入口（HTTPS/粘贴/本地文件）与基础 QuickJS 沙盒，但 M2 阶段仅以合成脚本通过了单元测试，**尚未针对真实主流社区洛雪脚本进行全量兼容性审计，也未逐一实测五平台目录接口与管理生命周期闭环**。

受影响范围：
1. **所有尝试导入真实社区洛雪 `.js` 音源的用户**：主流社区脚本（如 `liuyunss/LX-source@1c4b3a40` 与 `pdone/lx-music-source@6e1489f1` 中的代表源）会在初始化或取链时因缺失 JS 运行时全局对象、或因 `MusicHttpGuard` 在 `HEAD` 请求上误拦截 `Content-Length > 2MB` 而失败。
2. **音乐发现、歌单导入、榜单封面与歌词用户**：全量 26 项五平台目录实测揭示 **4 项彻底失效**（`MG discover`、`MG playlistDetail`、`MG fetchLyrics` 回退接口、`KG playlistDetail`）、**1 项退化**（`KW fetchLyrics`），源码核查另发现 **3 处真实解析/网络 Bug**（`CatalogJsonSupport` 重复 `User-Agent` 头、`KgCatalogPlatform.parseMobileSong` 封面恒空、`KgCatalogPlatform.parseSearchSong` 丢弃 `HQFileHash`/`SQFileHash`/`ResFileHash`）。
3. **音源日常维护用户**：当前 `MusicSourceConfigScreen` 重复导入会不断生成 `lx_<uuid>` 重复记录、无来源 URL 记忆与原地更新、删除无确认、不区分 `updateAlert`、也无法在后台播歌时安全测试其他脚本可用性（单 `activeSlot` 直接驱逐当前播放槽且存在并发/关闭竞态）。

排除信息：本调研不将任何第三方 `.js` 脚本提交至仓库；仅只读分析运行时依赖模式并以安全合成复现用例验证兼容性。

## 当前实现和替代解释

从入口追踪三条链路并核实深层并发与字段缺陷：
1. **LX 沙盒、并发与生命周期链路**：
   - `QuickJsSandboxAdapter.kt#L116-L993` 除缺失 `console`/`setTimeout`/`clearTimeout`/`atob`/`btoa`/`URL`/`URLSearchParams`/`Buffer.{isBuffer,alloc,concat}`、`lx.on` 返回 Promise、`currentScriptInfo.rawScript`、`parseSupportedSources` 过滤 `actions.includes("musicUrl")`、`musicInfo.{title,artist,album,_types}` 外，还存在 **4 项结构性生命周期缺陷**：
     - (a) **单 `activeSlot` 驱逐与熔断连坐**：直接用 `resolveMusicUrl` 测活非活跃脚本会驱逐正在播放的活跃槽，且失败/死循环会污染全局 `MAX_ORPHANED_THREADS` 连累健康脚本；
     - (b) **异步回调/定时器死循环漏检 + `_activeReqKey` 丢失**：`__lx_invoke_request` 在 `finally` 立即清空 `_activeReqKey`，导致 `async` 脚本首个 `await` 后的 `lx.request`/`setTimeout` 脱离归属无法取消；且回调/定时器在 `evalCompleted == true` 后持 `evalMutex` 死循环时，`resolveMusicUrl` 超时会跳过 `markSlotWedged` 造成永久死锁；
     - (c) **原地更新缺口与熔断残留**：`LxScriptProvider` 无原地更新方法，`importFromText(activate=true)` 不驱逐旧活跃槽，`deleteScript` 仅在删除活跃脚本时驱逐，`evictScript` 不清除 `circuitOpenUntil[scriptId]`；
     - (d) **`ScriptSlot.closeNormally()` 跨线程竞态**：在调用线程直接调 `runtime.close()` 未序列化到 `slot.dispatcher`/`evalMutex`，与进行中的 HTTP/定时器回调存在原生层竞态。
   - `MusicHttpGuard.kt#L100-L196` 在 `HttpMethod.Head` 上误用 `declaredLen > maxBytes (2MB)` 阻断音频体积验真，且缺少单请求 `timeoutMs`、`statusMessage` 与 `method.trim()`。
2. **五平台目录与公共 HTTP 链路**：
   - `CatalogJsonSupport.kt#L50-L76` 无条件追加 `DESKTOP_UA`，导致 `KgCatalogPlatform` 传 Mobile UA 时产生双 `User-Agent` 头；
   - `MgCatalogPlatform` 新版 `MIGUM3.0/resource/playlist/song/v2.0` 返回 `singerList`、`img1`/`img2`/`img3`、`lrcUrl`（单页上限 50 首），与现有 `parseSong` 读取的 `singers`/`imgItems`/`lyricUrl` 字段不同，须兼容两套字段；`MG fetchLyrics` 回退接口 `music.migu.cn/v3/api/music/audioPlayer/getLyric` 返回 HTML，须改为 `resourceinfo.do` 取 `resource[0].lrcUrl`；
   - `KgCatalogPlatform.parseMobileSong`（L134）封面恒空（实为 `trans_param.union_cover` 替换 `{size}`），`parseSearchSong`（L100-L120）丢弃了 `HQFileHash`/`SQFileHash`/`ResFileHash`。
3. **音源管理与存储链路**：
   - `MusicRoomEntities.kt#L77-L89`（Room `v2`）存脚本本体；`MusicPreferences`（`MusicPorts.kt#L121-L159`，底层 `SharedPreferencesKeyValueStore.kt#L8-L41`）共享 `DeviceSettingsStore.PREFS_NAME`，无读写锁，需用 `PlatformLock` 串行化 JSON 元数据读写并更新既有 KDoc/单测对键前缀的声明，同时对 `importUrl` 展示/报错脱敏、对 `updateAlert` 限长并校验协议。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/QuickJsSandboxAdapter.kt#L116-L993|Base|全量审计 `activeSlot`、`wireHostBridges`、`launchGuardedHttpForJs`、`parseSupportedSources`、`buildLxRequestPayload`、`closeNormally` 与 `buildLxBootstrapJs`|确认缺失 `console`/`setTimeout`/`clearTimeout`/`atob`/`btoa`/`URL`/`URLSearchParams`/`Buffer.{isBuffer,alloc,concat}`、`lx.on` Promise 返回、`currentScriptInfo.rawScript`、`actions` 过滤、`musicInfo.{title,artist,album,_types}`；并确认单槽驱逐、异步回调死循环漏 wedge、`_activeReqKey` 丢失、`evictScript` 不清熔断、`closeNormally` 跨线程竞态；上限 `16MB`/`5s`|
|E-2|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/provider/MusicHttpGuard.kt#L100-L196|Base|审计 `MusicHttpGuard.execute` 与 `GuardedHttpResponse`|L141-L147 对 `HttpMethod.Head` 误用 `declaredLen > 2MB` 阻断音频验真；缺少 per-request `timeoutMs`、`statusMessage` 与 `method.trim()`|
|E-3|外部|https://raw.githubusercontent.com/lyswhut/lx-music-desktop/84b463818107c13933505d937519f3554225f537/src/main/modules/userApi/renderer/preload.js|LX Desktop `84b46381`|核对官方 `initEnv` / `handleInit` / `handleShowUpdateAlert` / `request`|官方 `lx.on` 返回 `Promise.resolve()`；`lx.request` 支持 `timeout`、宽松 `JSON.parse(resp.body)`、返回 `statusCode/statusMessage/headers/raw/body`；`currentScriptInfo` 含 `rawScript`；`handleInit` 过滤 `actions.includes('musicUrl')`；`updateAlert` 限长 1024 与 http(s) URL|
|E-4|实验|evidence/lx-and-catalog-audit.txt|本地替代环境：macOS ARM64 Python 3，2026-12-23 只读拉取 `liuyunss/LX-source@1c4b3a40` 与 `pdone/lx-music-source@6e1489f1` 共 9 份脚本|静态扫描全局 API、脚本体积、`HEAD`/`Range` 与 `musicInfo` 字段|高频使用 `console.*`、`setTimeout`/`clearTimeout`、`atob`/`btoa`（Latin-1）、`new URL(...)`、`Buffer.isBuffer`、`HEAD`/`Range` 音频头校验及 `musicInfo.{title,artist,album,_types}`；`juhe.js` 达 `808.3 KB`、`fish-music.js` 达 `639.6 KB`|
|E-5|实验|evidence/lx-and-catalog-audit.txt|本地替代环境：macOS ARM64 Python 3，2026-12-23 实网全量探活|实测五平台全部 **26 项**生产目录接口（含 KG/MG 歌词）|21 项 OK；**4 项失效**：`MG discover`（`299996`）、`MG playlistDetail`（`299996`）、`MG fetchLyrics` 回退接口（返回 HTML）、`KG playlistDetail`（缺尾斜杠返回 HTML）；**1 项退化**：`KW fetchLyrics`（`m.kuwo.cn` 对 `228908` 返回空 `lrclist`）|
|E-6|外部|https://raw.githubusercontent.com/lyswhut/lx-music-desktop/84b463818107c13933505d937519f3554225f537/src/renderer/utils/musicSdk/mg/songList.js|LX Desktop `84b46381` + 2026-12-23 实网 JSON 字段抽样（见 `evidence/lx-and-catalog-audit.txt`）|验证替代接口并抽样完整 JSON 字段结构|`MG discover` 换 `playlist-square-recommend/v1.0` 得 125 条 `resType=2021`（`resId/txt/txt2/img`）；`MG playlistDetail` 换 `MIGUM3.0/resource/playlist/song/v2.0`（单页上限 50，`singerList/img1..3/lrcUrl`）+ `resource/playlist/v2.0`；`MG fetchLyrics` 换 `resourceinfo.do` 取 `resource[0].lrcUrl`；`KG playlistDetail` 补尾斜杠+Mobile UA 得 JSON 且 `trans_param.union_cover` 可用；`KW lyrics` 加主接口 `kuwo.cn/openapi/v1/www/lyric/getlyric` 对 `228908` 得 63 行|
|E-7|源码|apps/android/core-music/src/commonMain/kotlin/io/github/red060324/kirastream/music/catalog/CatalogJsonSupport.kt#L50-L76|Base|审计 `CatalogJsonSupport`、`KgCatalogPlatform.kt#L100-L145` 与 `LxScriptProvider.kt#L99-L157`|`CatalogJsonSupport` 无条件附加 `DESKTOP_UA` 造成双 `User-Agent`；`KgCatalogPlatform.parseMobileSong` L134 封面恒空；`parseSearchSong` 丢弃 `HQFileHash`/`SQFileHash`/`ResFileHash`；`LxScriptProvider` 缺原地更新与驱逐逻辑|
|E-8|源码|apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/rule/KazumiRuleCatalog.kt#L118-L162|Base|核对番剧规则仓库镜像回退（`RuleManagerScreen.kt#L1-L200`、`KazumiRuleCatalog.kt#L118-L162`）与音乐存储（`MusicRoomEntities.kt#L77-L89`、`MusicPorts.kt#L121-L159`、`SharedPreferencesKeyValueStore.kt#L8-L41`）|`red060324/kirastream-rules/main/index.json` 在线（含 `sha256`）；`pdone/site/data.js` 去前缀后满足严格 JSON；`MusicPreferences` 可加 `PlatformLock` 在不改 Room `v2` 下持久化音源元数据（含可选 `sha256`/来源 URL/更新提示）|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|QuickJS 沙盒存在明确运行时缺口（`console`、host 定时、`atob`/`btoa` Latin-1、`URL`/`URLSearchParams`、`Buffer` 补全、`lx.on` Promise、`currentScriptInfo.rawScript`、`actions` 过滤、`musicInfo` 别名与 `_types`）以及 4 项并发/生命周期缺陷（单槽驱逐、回调死循环漏 wedge + `_activeReqKey` 丢失、原地更新不清熔断、`closeNormally` 跨线程竞态）|E-1 E-3 E-4|在 `:core-music:desktopTest` 编写覆盖异步回调死循环、`await` 后取消、Latin-1 `atob`/`btoa`、`HEAD` 验真、大脚本加载与测活不驱逐活跃槽的原生 QuickJS 回归测试|是|
|R-2|已验证|`MusicHttpGuard.execute` 需仅对 `HttpMethod.Head` 豁免 `declaredLen > maxBytes` 预检，并补齐 per-request `timeoutMs`、`statusMessage` 与 `method.trim()`，同时严守实际读取字节 2MB 上限、协议/重定向/无 Cookie/脱敏红线|E-2 E-3 E-4|用 `MockEngine` 验证 `HEAD` 35MB 放行、`GET` 35MB 拦截、`Range` 忽略返 200 超限仍拦截及超时生效|是|
|R-3|已验证|五平台目录全部 26 项接口存在 4 项失效（MG discover/playlistDetail/lyrics 回退、KG playlistDetail）、1 项退化（KW lyrics）及 3 处源码解析/请求头缺陷（`CatalogJsonSupport` 双 UA、KG 榜单/歌单无封面、KG 搜索丢弃高音质 hash），替代接口与真实 JSON 字段均已实网验证|E-5 E-6 E-7|修复 `CatalogJsonSupport` UA 覆写、`MgCatalogPlatform` 两套字段与分页、`KgCatalogPlatform` 尾斜杠/Mobile UA/`union_cover`/多音质 hash、`KwCatalogPlatform` 主备歌词并补固定 JSON fixture 单测|是|
|R-4|已验证|在不修改 Room `v2` schema 的前提下，可通过 `PlatformLock` 保护的 `MusicPreferences` 独立 `music_*` 键扩展音源来源 URL、去重覆盖/原地手动更新、删除确认、`updateAlert` 脱敏展示，并支持用户可选的独立音源仓库索引（标准 JSON 清单支持可选 `sha256` 校验 + 可选 `pdone` `data.js` 兼容）与隔离槽位手动测活|E-7 E-8|与用户确认仓库默认地址、镜像默认开关及测活/仓库支持取舍后再实施；同步更新 `MusicPorts.kt` KDoc 与相关偏好键测试|是|
|R-5|未知|真实第三方社区 `.js` 脚本在真机上受外部服务端波动/反爬影响的长期可用性、808KB 级聚合源在 QuickJS 32MB 内存上限下的实机峰值占用，以及 `MusicCryptoPort.ios.kt` 在无 Xcode 环境下的运行期表现均属自动化前未验证边界|无|实施阶段在 `desktopTest` 以 ~850KB 合成脚本验证内存峰值（不足再调至 48MB），线上外部接口波动通过单源失败隔离与手动“测活”向用户透明呈现|否|

## 选择与限制

- **推荐架构边界**：
  1. **沙盒与网络安全**：`QuickJsSandboxAdapter` 补齐上述运行期全局对象（`atob`/`btoa` 严格 Latin-1）、宿主定时器（`slot.ioScope` + 上限 128 + `isEvalRunning` 原子标志统一接入 `markSlotWedged` + 按请求闭环绑定 `ownerReqKey`）、序列化到 `slot.dispatcher` 的 `closeNormally()`、32MB 内存 / 10s 初始化上限、以及**测活专用一次性隔离槽（绝不驱逐 `activeSlot` 且不消耗活跃槽熔断额度）**。
  2. **五平台目录**：修复 `CatalogJsonSupport` UA 去重、`MgCatalogPlatform` 三处失效接口与字段兼容、`KgCatalogPlatform` 尾斜杠+Mobile UA+`union_cover`+多音质 hash、`KwCatalogPlatform` 主备歌词接口。
  3. **音源管理与合规**：主仓零内嵌脚本、零硬编码第三方源站；`LxScriptProvider` 新增 `updateScriptInPlace`（保 ID、驱逐旧槽、清熔断）、同来源/同名导入去重覆盖与 `deleteScript` 同步驱逐；`MusicSourceConfigScreen` 补全删除确认、GitHub `blob` 自动转 `raw`、来源 URL 记忆与手动一键更新、`updateAlert` 脱敏提示，以及待用户拍板的「自定义仓库索引订阅（支持可选 `sha256` 校验与镜像开关）」和「手动按平台测活」。
- **舍弃方案**：
  - 舍弃在主仓打包或硬编码第三方 `.js` 脚本（违反 U-3 合规红线）；
  - 舍弃后台静默自动更新 `.js`（可执行代码供应链风险，且超出用户授权）；
  - 舍弃 Room `v2 -> v3` 迁移（`KeyValueStore` + `PlatformLock` 轻量元数据足够且零迁移风险）。
- **需用户拍板的产品取舍（将在 Spec 交稿中明确列出）**：
  1. 音源获取方式：是否启用与番剧规则对称的**“自定义/自托管音源仓库索引”**（默认留空，不硬编码第三方源站；支持标准 JSON 清单含可选 `sha256`，以及可选兼容社区 `data.js`），还是仅保留手动 HTTPS/粘贴/文件导入？
  2. GitHub 镜像加速开关（`gh-proxy.org`/`ghfast.top`）：因下载的是可执行 `.js`，建议**默认关闭**（由用户按需手动开启，清单带 `sha256` 时强制校验），确认是否接受？
  3. 管理页是否提供手动**“测试可用性”**按钮（使用隔离沙盒槽位，抽样验证该脚本宣称的各平台能否解析出直链，不打断当前播放）？
