# Windows 默认地址的实施范围

以下任务待本 Lite Spec 获维护者批准后实施（当前 `Status: DRAFT`，尚未修改生产或测试代码）。

- [ ] [PRE_MERGE] T-1 AC-1 用独立临时设置与 `MockEngine` 目录请求固定基线，覆盖缺失、空白、主动保存的本机地址、自建路径以及共享层/macOS 对照，记录修改前 Windows 入口仍请求本机 `127.0.0.1:8080` 的基线事实。
- [ ] [PRE_MERGE] T-2 AC-1 仅在 `apps/android/desktop-windows` 抽出正式入口与测试共用的端口装配，将 `defaultApiBaseUrl` 注入为 `https://kira.redverse.top/`；不改动 `:desktop-shared` 的 `SettingsDesktopTab.kt`、`DesktopPlatformPorts.DEFAULT_DESKTOP_API_BASE_URL` 或 macOS 入口。
- [ ] [PRE_MERGE] T-3 AC-1 核验目录请求、`SettingsDesktopTab` 语义树（`settings_api_default`/`settings_api_input`/`settings_api_save_button`/`settings_api_reset`/`settings_api_feedback`）、保存/非法校验/重启/恢复默认后的请求与存储状态，运行桌面单测、KMP 边界检查与 `make pre-merge`，并将实测结果与证据位置写入验证计划。
