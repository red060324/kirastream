# 隔离仓 Actions 运行记录

以下为 2026-12-29 验收方提供的实测摘要。获授权维护者可在私有仓 `red060324/kirastream-delivery-check` 的 Actions 中按运行编号复查。使用临时分支 `kscheck-291527/*`，仅保留四个只读 CI 工作流，关闭自动交付，不接入生产凭据、发布环境或写作业。受测代码来自 `d1825d47892acd8b9c1602e7b5e46ca970c9ca1e`。隔离仓试验按 filter 运行，交接分支仍为 shadow。

第二组实验 series2 的基线是 `e24d819dc7e2d59853b4245cfe703181f44979ce`。仅在实验分支拆分 macOS 执行顺序并观察 XML，没有调整测试断言。下表中 limited 表示部分重步骤未分配，skipped 表示对应原生作业跳过。运行编号按工作流分别列出，除明确给出的尝试外，不推断尝试号、排队时间或执行耗时。未测生产授权，不能用手工运行替代 PR 证据。

## V-1.c 与 V-3.b

|输入与事件|主 CI|Windows|macOS|iOS|
|---|---|---|---|---|
|Windows 私有源 ffc20361，PR|52470187309 判定和工具通过，Android、Go 和 TS 重步骤未运行|52470187397 通过|52470187395 跳过|无要求|
|Windows 私有源 ffc20361，push|52470339780 完整 pre-merge 通过，Android 重步骤未运行|52470339800 通过|52470339797 跳过|无要求|
|apple-only 最终 PR|52471218836 按范围执行|52471218881 跳过|52471218911 跳过|52471218926 通过|
|apple-only 推送|52470623231 Go 和 TS 通过|52470622977 跳过|52470623045 跳过|52470623109 通过|

apple-only 涉及 321ff0b5、30e3458a、5b837f7a。旧 PR 的 iOS 运行 52470612812、52471141766、52471183216 和 macOS 运行 52471183146 取消。两次独立手工 iOS 运行 52470841110、52470872733 都通过。事件集合、标签编辑不触发原生工作流及路径一致性另由本地工作流回归核对。

## V-4.a 与 V-5.b 的部分证据

|输入|通过或正确阻断|未通过的正向运行|
|---|---|---|
|win-bad 33b79293，PR|Windows 52471675925 按预期失败，macOS 52471675845 跳过，主 CI 52471675751 按范围通过|故障注入|
|mac-bad 6f2e07c7，PR|macOS 52471702894 按预期失败，Windows 52471702918 跳过，主 CI 52471702829 按范围通过|故障注入|
|macos-only 1aadf721|Windows PR 52470574906、push 52470584307 均跳过|macOS PR 52470574961 两次尝试、push 52470584371 均失败|
|shared-desktop 6f7c4786，PR|Windows 52471651484 通过，主 CI 52471651499 按范围通过|macOS 52471651456 失败|
|series2 e24d819d，首次推送|主 CI 52472029057 因缺少可验证差异在 Reject unverifiable impact 停止|macOS 52472029107 失败|
|mac-serial 945195fd|Windows PR 52472054626、push 52472062247 均跳过|macOS PR 52472054710、push 52472062215 失败|
|jvm-test dbc79f4c|Windows PR 52472084724、push 52472096061 通过|macOS PR 52472084714、push 52472096129 失败。主 CI PR 52472084720 在 MusicServiceAndControllerTest.kt 第 279 行失败|
|jvm-source 911540da|Windows PR 52472118459、push 52472127116 通过。主 CI push 52472127236 的 Android、Go、TS 和工具均成功|macOS PR 52472118445、push 52472127186 失败。主 CI PR 52472118448 拉取 robolectricSdk34 时 Maven Central 返回 HTTP 429|
|common-tests 8d70cbdc|iOS push 52472164137、Windows push 52472164160 通过|macOS PR 52472153913、push 52472164065 失败。Windows PR 52472153945 在 WindowsWebView2RealIntegrationTest V-13a 超时|

在共享 macos-15 上，失败 XML 指向既有 QuickJsCompatibilityAndProbeTest.kt 第 517 行的 v5b_callbackWedge_queueTimeoutIsolation_andSafeCloseSerialization。串行通过 QuickJS 后仍见 MacOsNativeAndPlaybackTest V-5a 与 V-12a 失败，1080p 软件渲染 P95 为 19.124 毫秒，超过 16.6 毫秒门槛。候选相对主干未更改客户端源码或测试。分组执行未消除全部失败，不能据此放行 macOS。相同改动的推送成功也不能抵消 PR 失败。

## V-3.a 与 V-8.a

android-only PR 的主 CI 52471629876 在 AnimeOfflineDownloadTest.kt 第 525 行失败，两个桌面均跳过。七类真实 PR 事件仍缺完整通过记录。验收仓没有启用受管交付，亦未验证真实控制器收到不同顺序的多端完成信号后能否签发合入授权。两项均保留 BLOCKED。
