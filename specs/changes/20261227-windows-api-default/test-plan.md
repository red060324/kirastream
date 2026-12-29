# Windows 后端地址验证计划

在 JDK 17 的桌面测试中使用独立临时目录和真实的 `DesktopKeyValueStore`。Windows 组从正式入口使用的端口装配创建容器，测试不得自行指定待验证的默认地址。共享组保留原端口默认值，并对照 macOS 入口。通过已有的 `apiHttpClientFactory` 接入 Ktor `MockEngine`，记录发出的全部目录请求，在网络边界返回合法日历响应或模拟连接失败。测试不向线上或本机服务发送数据。

每次通过当前 `catalogRepository.getCalendar(forceRefresh = true)` 绕过缓存，检查请求协议、主机、端口及完整路径。通过 Compose 语义树分别检查输入框的可编辑文本和默认提示。重启用同一临时目录重建容器，结束时关闭容器与客户端并清理临时目录。基线预期在 V-1.a 发往本机，不能把复现记作通过。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|Windows 入口装配与目录请求|空目录，首次读日历|捕获到日历 GET，目标完整等于 `https://kira.redverse.top/api/v1/catalog/calendar`，无其他目标。|必测|
|V-1.b|S-1|Compose 与落盘对照|上述容器打开「设置」，不点击保存|输入框和默认提示均包含完整的 `https://kira.redverse.top/`，重新读文件仍没有 `api_base_url`。|必测|
|V-2.a|S-2|空白值与断网对照|分别预存空串和三个空格，无日历缓存，连接失败|至少捕获一次请求，所有请求只指向线上日历，返回失败，重新读文件的原始键值未变。|必测|
|V-3.a|S-3|旧设置冷启对照|分别预存 `https://self.example/kira/` 和 `http://127.0.0.1:8080/`|每组实际请求仅到对应根地址追加 `api/v1/catalog/calendar` 的 URL，磁盘地址保持原值。|必测|
|V-3.b|S-3|Compose 对照|分别打开两组的后端设置|输入框等于各自保存值，默认提示在两组均为线上根地址。|必测|
|V-4.a|S-4|保存并热重载|输入 `http://127.0.0.1:9095` 并保存|输入框及持久值均补齐末尾斜线，下一次日历请求到该端口，数据库和本地媒体代理实例保持不变。|必测|
|V-4.b|S-4|错误恢复与重启|接着输入 `ftp://invalid` 并保存，再用原目录重启|出现地址校验错误，失败后与重启后日历请求仍到本机 9095 端口，持久值不变。|必测|
|V-5.a|S-5|共享层及 macOS 对照|共享端口缺省值、macOS 入口的原有配置，均无已保存地址|两组日历请求均到 `http://127.0.0.1:8080/api/v1/catalog/calendar`，输入框与默认提示均保留本机根地址。|必测|

验收时在 `apps/android` 运行 `gradle -Pkirastream.desktopOnly=true :desktop-shared:test :desktop-windows:test :desktop-macos:test`，核对相关用例实际执行数与各模块的 `build/test-results/test/`。在仓库根目录运行 KMP 边界检查和 `make pre-merge`。本稿为计划，尚未实施地址变更或执行以上新增断言。
