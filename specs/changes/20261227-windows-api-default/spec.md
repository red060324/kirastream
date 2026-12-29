# Windows 首次启动使用线上后端

Format: 2
Spec ID: 20261227-windows-api-default
Tier: Lite
Status: DRAFT
Branch: fix/windows-lgpl-and-api-default
Base: e2b7ef9b7e205593fb18e55dc65c3a77a605be29

本稿仅涵盖 Windows 首次启动默认后端地址一项。此前同分支的 Windows 许可声明修复已单独拆出并经 PR #96（`282fcfbb`）合入主干；PR #85（`a7f4729e`）已合入主干并将设置页迁移至 `SettingsDesktopTab.kt`，本稿已对齐最新主干 `e2b7ef9b`。

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|将 Windows 首次启动默认后端地址改为线上地址。|维护者关于 Windows 首次启动默认后端地址的需求说明|
|F-1|现状|线上后端根地址为 `https://kira.redverse.top/`，日历接口自行拼接 `api/v1/catalog/calendar`。|仓库变量 `KIRASTREAM_API_URL` 与 `core-anime` 的 `CatalogApi.kt`|
|F-2|现状|Windows 入口仍注入共享默认值 `http://127.0.0.1:8080/`；macOS 入口已改由 `DesktopBuildConfig.apiBaseUrl()` 读取构建属性（本地未传仍默认 `http://127.0.0.1:8080/`）；共享设置页 `SettingsDesktopTab.kt` 的 `ApiPanel` 已动态渲染 `app.ports.defaultApiBaseUrl`（`settings_api_default`）并提供「保存」（`settings_api_save_button`）与「恢复默认」（`settings_api_reset` -> `app.resetApiBaseUrl()`）。|[Main.kt](../../../apps/android/desktop-windows/src/main/kotlin/io/github/red060324/kirastream/desktop/windows/Main.kt#L94)、[SettingsDesktopTab.kt](../../../apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/ui/settings/SettingsDesktopTab.kt#L89-L125) 与 [DesktopBuildConfig.kt](../../../apps/android/desktop-macos/src/main/kotlin/io/github/red060324/kirastream/desktop/macos/DesktopBuildConfig.kt)|
|F-3|现状|非空白的已存地址优先。有效修改可保存并热重载，非法地址不替换现用地址；「恢复默认」会清除已保存键并回退到 `ports.defaultApiBaseUrl`；番剧封面回退拦截器 `DesktopBangumiCoverFallbackInterceptor` 通过 `settingsStore::getApiBaseUrl` 复用同一生效地址。|[DeviceSettingsStore.kt](../../../apps/android/core-anime/src/commonMain/kotlin/io/github/red060324/kirastream/data/local/DeviceSettingsStore.kt) 与 [DesktopAppContainer.kt](../../../apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/container/DesktopAppContainer.kt#L122-L154)|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|Windows 没有已配置地址时默认访问线上后端。|U-1|未自行部署服务的用户仍会请求本机 `127.0.0.1:8080`。|只改提示无法改变请求目标。|无|
|I-2|EXISTING|使用现有线上根地址和目录路径，保留已保存地址的优先级、设置校验、热重载、封面回退拦截器动态读取与「恢复默认」语义，保留共享层常量与 macOS 未传构建参数时的本机默认值。|F-1 F-2 F-3|改写已存地址会让自建服务用户的请求发往其他主机，改共享常量会影响 macOS 与共享单测。|只替换 Windows 入口注入值，沿用现有容器与设置页实现。|无|
|I-3|REQUIRED|设置页「番剧服务」卡片的默认提示（`settings_api_default`）与平台默认值一致，输入框显示当前生效值，点击「恢复默认」（`settings_api_reset`）后回到 Windows 线上默认地址且不落盘写死默认键。|I-1 I-2|用户会看到错误的本机默认值，或点击「恢复默认」后无法切回线上地址。|复核已动态绑定 `app.ports.defaultApiBaseUrl` 的 `SettingsDesktopTab.kt`，无需改共享 UI。|无|

## 现场与判断

主干 `e2b7ef9b` 的 [Windows 入口](../../../apps/android/desktop-windows/src/main/kotlin/io/github/red060324/kirastream/desktop/windows/Main.kt#L87-L95) 将 `DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL`（`http://127.0.0.1:8080/`）传给 `DesktopAppContainer`。容器使用 `settingsStore.getApiBaseUrl()` 创建 `CatalogApi` 与 `DesktopBangumiCoverFallbackInterceptor`。用户未保存自定义地址且本机未启动服务时，Windows 安装包（如 `windows-v1.0.0`）首次启动后番剧目录请求会直接发往 `127.0.0.1:8080`。

PR #85 合入后，共享设置页已重构为 [SettingsDesktopTab.kt](../../../apps/android/desktop-shared/src/main/kotlin/io/github/red060324/kirastream/desktop/shared/ui/settings/SettingsDesktopTab.kt#L89-L125)，其 `ApiPanel` 已直接渲染 `"默认地址  ${app.ports.defaultApiBaseUrl}"`（`testTag = settings_api_default`），无需再修改共享设置页代码。此前已对 `https://kira.redverse.top/healthz` 与 `/api/v1/catalog/calendar` 做只读核验返回健康响应与七天日历。尚未在修改后的 Windows 应用中实测；若基线空设置启动后日历请求未发往本机，应先排查其他覆盖入口。

## 产品结果

Windows 用户首次使用时，无需先去设置页填写后端地址即可请求线上番剧目录。打开「设置 → 番剧服务」卡片时，「默认地址」提示代表当前平台的默认后端地址，输入框显示当前生效值：

|启动时的设置|默认提示（`settings_api_default`）|输入框及实际请求所用的根地址|
|---|---|---|
|Windows 未保存或值全为空白|`默认地址  https://kira.redverse.top/`|`https://kira.redverse.top/`|
|Windows 曾主动保存旧本机地址|`默认地址  https://kira.redverse.top/`|`http://127.0.0.1:8080/`|
|Windows 已保存自建地址|`默认地址  https://kira.redverse.top/`|保留自建地址及路径前缀|
|Windows 已保存自建地址后点击「恢复默认」|`默认地址  https://kira.redverse.top/`|清除已存键并切回 `https://kira.redverse.top/`|
|macOS 未保存（且未传 `-PKIRASTREAM_API_URL`）|`默认地址  http://127.0.0.1:8080/`|`http://127.0.0.1:8080/`|

用户仍可在输入框填写自建 HTTP/HTTPS 地址并点击「保存」（`settings_api_save_button`）热重载，或点击「恢复默认」（`settings_api_reset`）回到平台默认值。误填非法协议时显示校验错误且保留原生效地址；线上不可达时沿用现有错误与缓存行为，不自动切回本机。

## 改动边界与选择

- **最小方案（本稿采用）**：仅在 `apps/android/desktop-windows` 抽出供正式入口与测试共用的端口装配函数（注入 `WINDOWS_DEFAULT_API_BASE_URL = "https://kira.redverse.top/"`），`:desktop-shared`、`SettingsDesktopTab.kt`、`DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL`、macOS、三核心、Go 服务与发布工作流均零改动。回退该注入值即可完全恢复原默认行为，已保存地址不受影响。
- **对比方案（未采用，供审批确认）**：仿照 macOS PR #85 改为「源码保留 `http://127.0.0.1:8080/` + 新增 `build.gradle.kts` 生成属性 `-PKIRASTREAM_API_URL` + 修改 `release-windows.yml` 透传仓库变量」。该方案会触发 `--control` 控制文件改动、扩大 Gradle 图指纹影响，且本地直接运行 Windows 仍不会默认连线上。若维护者希望 Windows 改为与 macOS 相同的构建期注入模式（避免源码中出现公网域名），请在批准前指明切换。
- **能力落点**：按 `#88` 分文件能力规则，本提案验收归档后新增规则落点为 `specs/capabilities/resolution/rules/windows-api-default.md`，`resolution.desktop-shared-boundary` 保持原位。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|resolution.windows-api-default|Windows 在后端地址缺失或全为空白时以 `https://kira.redverse.top/` 为目录 API 根地址（同时由 `settingsStore::getApiBaseUrl` 供封面回退拦截器读取），不自动落盘默认值、不自动切换主机。已保存的非空白地址优先，包括主动保存的本机地址。设置页「番剧服务」卡片分别展示平台默认提示与当前值，保留地址校验、「保存」热重载及「恢复默认」（清除持久化键并切回 `https://kira.redverse.top/`）。共享层常量与 macOS 未传构建属性时的本机默认值不变。|I-1 I-2 I-3|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|Windows 新配置没有 `api_base_url`|冷启、请求番剧日历并打开「设置 → 番剧服务」|日历请求到达 `https://kira.redverse.top/api/v1/catalog/calendar`，输入框与默认提示均为线上根地址，配置文件仍无 `api_base_url` 键。|
|S-2|AC-1|边界|Windows 已有设置文件，地址全为空白|冷启后请求日历，模拟线上服务不可达|仍以线上地址发起请求，失败后不改连其他主机，不把默认值写回设置。|
|S-3|AC-1|保留|Windows 分别保存了带前缀的自建地址、旧本机地址|升级后从原设置启动并请求日历，再打开设置|请求、输入框和保存值均保留用户地址及路径前缀，默认提示仍为线上地址。|
|S-4|AC-1|保留|Windows 当前使用线上默认值|保存有效自建地址，尝试保存非法协议，重启后再点击「恢复默认」|有效地址立即生效并持久化，非法输入有错误提示且不破坏生效值；点击「恢复默认」后清除 `api_base_url` 键且后续请求切回线上默认根地址。|
|S-5|AC-1|保留|共享默认配置与 macOS 未传 `-PKIRASTREAM_API_URL` 且无已存地址|加载设置页并请求日历|默认提示、当前值和请求根地址均为 `http://127.0.0.1:8080/`。|

## 自审反例

最容易漏掉的反例是只在测试中手动构造带线上地址的 `DesktopPlatformPorts`，导致测试绿但 Windows `Main.kt` 实际仍传 `DEFAULT_DESKTOP_API_BASE_URL`；`V-1.a` 从 Windows 正式入口调用的同一端口装配函数创建容器并捕获实际请求。把当前值复用为默认提示也能蒙混首次启动检查，`V-3.b` 用自建地址把 `settings_api_input` 与 `settings_api_default` 区分开。若「恢复默认」把 `https://kira.redverse.top/` 硬写入磁盘或误回到 `127.0.0.1:8080`，`V-4.c` 会通过请求目标与磁盘键检查立即检出。若直接改共享常量，`V-5.a` 会失败。
