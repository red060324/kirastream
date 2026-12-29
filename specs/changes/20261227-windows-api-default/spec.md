# Windows 首次启动使用线上后端

Format: 2
Spec ID: 20261227-windows-api-default
Tier: Lite
Status: DRAFT
Branch: fix/windows-lgpl-and-api-default
Base: c7248c97960059c37fc4ece93d4c650faf5310e7

本稿仅涵盖 Windows 首次启动默认后端地址一项。Windows 许可说明单独核对、提交与回退，按纯文案修正处理。

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|将 Windows 首次启动默认后端地址改为线上地址。|维护者关于 Windows 首次启动默认后端地址的需求说明|
|F-1|现状|线上后端根地址为 `https://kira.redverse.top/`，日历接口自行拼接 `api/v1/catalog/calendar`。|仓库变量 `KIRASTREAM_API_URL` 与 `core-anime` 的 `CatalogApi.kt`|
|F-2|现状|Windows 和 macOS 都注入共享默认值 `http://127.0.0.1:8080/`。设置页区分当前值与默认提示，提示写死为该本机地址。|两端 `Main.kt`、`DesktopPlatformPorts.kt`、`OfflineAndSettingsTabs.kt`|
|F-3|现状|非空白的已存地址优先。有效修改可保存并热重载，非法地址不替换现用地址。|[DeviceSettingsStore.kt](../../../apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/local/DeviceSettingsStore.kt) 与 `DesktopAppContainer.reloadContainer`|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|Windows 没有已配置地址时默认访问线上后端。|U-1|未自行部署服务的用户仍会请求本机。|只改提示无法改变请求目标。|无|
|I-2|EXISTING|使用现有线上根地址和目录路径，保留已保存地址的优先级、设置校验与热重载，保留 macOS 和共享层本机默认值。|F-1 F-2 F-3|改写已存地址会让自建服务用户的请求发往其他主机，改共享值会影响 macOS。|只替换 Windows 注入值，沿用现有读写规则。|无|
|I-3|REQUIRED|设置页默认提示与所在平台的默认地址一致，输入框仍显示当前生效值。|I-1 I-2|用户会在 Windows 看到错误的本机默认值，或将自己的自定义地址误认为出厂值。|共享界面直接显示已注入的默认值，无需增加控件。|无|

## 现场与判断

基线 `c7248c9` 的 [Windows 入口](../../../apps/android/desktop-windows/src/main/kotlin/io/github/red060324/kirastream/desktop/windows/Main.kt#L94) 把共享本机地址传给设置存储。[桌面容器](../../../apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/container/DesktopAppContainer.kt#L272) 用设置存储的返回值创建目录客户端。用户没有保存地址、电脑也没有运行本地服务时，番剧日历请求会发往本机的 8080 端口。[设置页](../../../apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/ui/OfflineAndSettingsTabs.kt#L268) 另有一处写死的默认值。

已读取仓库的线上配置，并对 `https://kira.redverse.top/healthz` 和 `/api/v1/catalog/calendar` 做只读请求，分别得到服务健康响应和七天日历。这证明地址可用。尚未在改动后的 Windows 应用中验证。若基线用空设置启动后捕获的日历请求没有发往本机，应先查找其他覆盖入口。

## 产品结果

Windows 用户首次使用时，无需先去设置页填写后端地址即可请求线上番剧目录。打开「设置 → 后端 API 地址」时，默认提示代表平台默认值，输入框显示当前值。

|启动时的设置|默认提示中的地址|输入框及实际请求所用的根地址|
|---|---|---|
|Windows 未保存或值全为空白|`https://kira.redverse.top/`|`https://kira.redverse.top/`|
|Windows 曾主动保存旧本机地址|`https://kira.redverse.top/`|`http://127.0.0.1:8080/`|
|Windows 已保存自建地址|`https://kira.redverse.top/`|保留自建地址及路径前缀|
|macOS 未保存|`http://127.0.0.1:8080/`|`http://127.0.0.1:8080/`|

用户仍可输入自己的 HTTP 或 HTTPS 地址并点击「保存并热重载」。误填无效协议时，界面提示错误，用户可修改后重试。线上不可达时沿用现有错误和缓存行为，不自动改连本机。

## 改动边界与选择

仅在 Windows 壳通过已有的 `defaultApiBaseUrl` 注入线上根地址。共享设置页用同一平台参数显示默认提示。这样可保留 [共享层与 macOS 的本机默认约定](../../capabilities/resolution/spec.md#resolutiondesktop-shared-boundary)。改共享常量会连带切换 macOS，批量替换旧地址会覆盖用户的主动选择。无需新增配置入口、写入默认值或迁移设置。

不改三核心、其他端入口、Go 服务、OpenAPI、音乐源和本地媒体代理。回退 Windows 注入值即可恢复原默认行为，已保存地址不受影响。此稿按仓库线上配置确定目标，无其他待选产品项。按 `#88` 分文件能力规则，本提案验收归档后新增规则落点为 `specs/capabilities/resolution/rules/windows-api-default.md`，`resolution.desktop-shared-boundary` 保持在 `specs/capabilities/resolution/spec.md` 原位。

**并行共享层联动核对（PR `#85` / `feat/desktop-ui-feature-parity`）**：当前主干 `c7248c9` 尚未合入 PR `#85`，故本稿仍以 `OfflineAndSettingsTabs.kt` 为基线现状。PR `#85` 会在 `:desktop-shared` 中删除 `OfflineAndSettingsTabs.kt` 并替换为 `ui/settings/SettingsDesktopTab.kt`（其 `ApiPanel` 将分组标题改为「番剧服务」、按钮改为「保存」并保留 `settings_api_save_button` 标识，已动态渲染 `app.ports.defaultApiBaseUrl` 且新增「恢复默认」调用 `app.resetApiBaseUrl()`），同时新增读取 `settingsStore::getApiBaseUrl` 的 `DesktopBangumiCoverFallbackInterceptor` 并在 macOS 引入构建期 `-PKIRASTREAM_API_URL`（缺省仍为 `http://127.0.0.1:8080/`）。若 PR `#85` 先于本提案合入主干，获批实施前需将 `T-2` 与 Compose 断言（`V-1.b`/`V-3.b`/`V-4.a`/`V-4.b`/`V-5.a`）对齐至 `SettingsDesktopTab.kt`（无需再改已移除的 `OfflineAndSettingsTabs.kt`），并复核是否补充「恢复默认」、封面回落代理与构建期属性注入边界。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|resolution.windows-api-default|Windows 在后端地址缺失或全为空白时以 `https://kira.redverse.top/` 为目录 API 根地址，不写入默认值、不自动切换主机。已保存的非空白地址优先，包括主动保存的本机地址。设置页分别显示平台默认值和当前值，保留地址校验、保存与热重载。共享层和 macOS 的本机默认值不变。|I-1 I-2 I-3|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|Windows 新配置没有 `api_base_url`|冷启、请求番剧日历并打开设置|日历请求到达 `https://kira.redverse.top/api/v1/catalog/calendar`，输入框及默认提示均为线上根地址，配置中仍无此键。|
|S-2|AC-1|边界|Windows 已有设置文件，地址全为空白|冷启后请求日历，模拟线上服务不可达|仍以线上地址发起请求，失败后不改连其他主机，不把默认值写回设置。|
|S-3|AC-1|保留|Windows 分别保存了带前缀的自建地址、旧本机地址|升级后从原设置启动并请求日历|请求、输入框和保存值均保留用户地址及路径前缀，默认提示仍为线上地址。|
|S-4|AC-1|保留|Windows 当前使用线上默认值|保存有效自建地址，尝试保存非法协议，再重启|有效地址立即生效并持久化，非法输入有错误提示，随后请求及重启后仍使用有效地址。|
|S-5|AC-1|保留|共享默认配置与 macOS 均未保存后端地址|加载设置页并请求日历|默认提示、当前值和请求根地址均为 `http://127.0.0.1:8080/`。|

## 自审反例

最容易漏掉的反例是只改提示或只在测试中注入线上地址。这样界面断言可能通过，实际启动仍会访问本机。V-1.a 从 Windows 正式入口的端口装配创建容器，捕获请求。把当前地址复用成默认提示也能通过首次启动检查，V-3.b 用自建地址区分二者。若按字符串清除旧本机地址，V-3.a 会发现请求误发给线上服务。若直接改共享常量，V-5.a 会失败。
