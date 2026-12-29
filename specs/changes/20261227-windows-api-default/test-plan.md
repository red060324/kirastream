# Windows 后端地址验证计划

在 JDK 17 的桌面测试中使用独立临时目录和真实的 `DesktopKeyValueStore`。Windows 组从 `desktop-windows` 正式入口调用的同一端口装配函数创建容器，测试不得自行覆盖待验证的默认地址。共享组保留 `DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL`，并对照 `desktop-macos` 未传 `-PKIRASTREAM_API_URL` 时的默认解析。通过 `DesktopAppContainer` 已有的 `apiHttpClientFactory` 接入 Ktor `MockEngine`，记录发出的全部目录请求，在网络边界返回合法日历响应或模拟连接失败。测试不向线上或本机服务发送真实流量。

每次通过 `catalogRepository.getCalendar(forceRefresh = true)` 绕过缓存，检查请求协议、主机、端口及完整路径。通过 Compose 语义树对照 `SettingsDesktopTab.kt` 的真实控件与标签（`settings_api_default`、`settings_api_input`、`settings_api_save_button`、`settings_api_reset`、`settings_api_feedback`）分别检查默认提示、输入框当前值、保存反馈与恢复默认。重启用同一临时目录重建容器，结束时关闭容器与客户端并清理临时目录。基线预期在 V-1.a 发往本机，不能把复现记作通过。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|Windows 入口装配与目录请求|空目录，首次读日历|捕获到日历 GET，目标完整等于 `https://kira.redverse.top/api/v1/catalog/calendar`，无其他目标；`settingsStore.getApiBaseUrl()` 返回 `https://kira.redverse.top/`。|必测|
|V-1.b|S-1|Compose 与落盘对照|上述容器打开「设置 → 番剧服务」，不点击保存|`settings_api_default` 包含 `https://kira.redverse.top/`，`settings_api_input` 文本为 `https://kira.redverse.top/`，重新读 `settings.json` 仍无 `api_base_url` 键。|必测|
|V-2.a|S-2|空白值与断网对照|分别预存空串和三个空格，无日历缓存，连接失败|至少捕获一次请求，所有请求只指向 `https://kira.redverse.top/api/v1/catalog/calendar`，返回失败，重新读文件的原始键值未变。|必测|
|V-3.a|S-3|旧设置冷启对照|分别预存 `https://self.example/kira/` 和 `http://127.0.0.1:8080/`|每组实际请求仅到对应根地址追加 `api/v1/catalog/calendar` 的 URL，磁盘地址保持原值。|必测|
|V-3.b|S-3|Compose 对照|分别打开两组的「番剧服务」卡片|`settings_api_input` 等于各自保存值，`settings_api_default` 在两组均包含 `https://kira.redverse.top/`。|必测|
|V-4.a|S-4|保存并热重载|在 `settings_api_input` 输入 `http://127.0.0.1:9095` 并点击「保存」（`settings_api_save_button`）|输入框与持久值均规范化补齐末尾斜线，`settings_api_feedback` 提示已保存并热重载，下一次日历请求到达 9095 端口，数据库与本地媒体代理实例保持不变。|必测|
|V-4.b|S-4|错误恢复与重启|接着输入 `ftp://invalid` 点击「保存」，再用原目录重启|`settings_api_feedback` 显示非法地址错误，失败后与重启后日历请求仍到达 9095 端口，持久值不变。|必测|
|V-4.c|S-4|恢复默认|在已保存 9095 端口的容器上点击「恢复默认」（`settings_api_reset`）|`settings_api_feedback` 提示已恢复默认地址，`settings_api_input` 切回 `https://kira.redverse.top/`，磁盘中 `api_base_url` 键已清除，下一次日历请求回到 `https://kira.redverse.top/api/v1/catalog/calendar`。|必测|
|V-5.a|S-5|共享层及 macOS 对照|共享端口缺省值、macOS 未传 `-PKIRASTREAM_API_URL` 时的默认入口，均无已保存地址|两组日历请求均到达 `http://127.0.0.1:8080/api/v1/catalog/calendar`，`settings_api_input` 与 `settings_api_default` 均保留 `http://127.0.0.1:8080/`。|必测|

验收时在 `apps/android` 运行 `gradle -Pkirastream.desktopOnly=true :desktop-shared:test :desktop-windows:test :desktop-macos:test`，核对相关用例实际执行数与各模块的 `build/test-results/test/`；在仓库根目录运行 `check_kmp_boundaries.sh` 与 `make pre-merge`。本稿为 `DRAFT` 计划，尚未实施地址变更或执行以上新增断言。
