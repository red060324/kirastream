# Spec: Phase 7 — Kazumi 标准兼容自定义规则引擎 + 受控 WebView 媒体流嗅探 + HLS 防盗链硬解

- **Spec ID**: `20261214-phase7-kazumi-rule-engine`
- **Tier**: `Full`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 目标 (Goals)

1. **100% 兼容 Kazumi 开源社区 JSON 规则格式 (`KazumiRule` + `KazumiHtmlExtractor`)**：
   - 兼容单对象与数组 JSON，兼容布尔与字符串型 `useWebview`/`usePost` 字段。
   - 基于 `Jsoup 1.18.3` 原生 XPath 实现搜索列表提取与多线路（`chapterRoads`）选集解析，纯 JVM 单测全覆盖。
2. **代码与配置物理隔离（纯净开源）**：
   - 仓库仅提供 `assets/rules.example.json` 格式示例模板；`assets/rules.local.json` 加入 `.gitignore`，若本地存在则自动预载入，同时支持 App 内从剪贴板或订阅 URL 一键导入。
3. **受控无头 `WebView` 媒体流嗅探器 (`WebViewStreamSniffer`) + Media3 HLS 硬解**：
   - 拦截 `shouldInterceptRequest` 捕获 `.m3u8` / `.mp4` 真实媒体流与 `Referer` 请求头，15s 超时与 `finally` 强制销毁防泄漏。
   - 引入 `androidx.media3:media3-exoplayer-hls` 并在 `PlayerScreen` 透传 `Referer`，无缝叠加阿里云 PostgreSQL 实时弹幕与跨端进度。
4. **番剧详情页多线路选集面板**：
   - 在 `DetailScreen` 内按番剧标题自动检索已启用规则、切换线路与集数并一键嗅探起播。
