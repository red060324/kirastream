# Tasks: Phase 7 — Kazumi 兼容规则引擎 + WebView 媒体流嗅探

- [x] `[PRE_MERGE]` **T1.1**: 配置 `.gitignore` 忽略 `rules.local.json`，新增 `rules.example.json`、Jsoup XPath 与 `media3-exoplayer-hls` 依赖
- [x] `[PRE_MERGE]` **T1.2**: 实现 `KazumiRule`、`KazumiHtmlExtractor`、`KazumiRuleStore`、`KazumiRuleEngine` 及 `KazumiRuleEngineTest` 单测
- [x] `[PRE_MERGE]` **T2.1**: 实现 `WebViewStreamSniffer` 受控媒体流嗅探器并在 `PlayerScreen` / `KiraNavGraph` 支持 `Referer` 透传与 HLS 播放
- [x] `[PRE_MERGE]` **T2.2**: 升级 `MediaLibraryScreen`（剪贴板/URL 导入规则管理）与 `DetailScreen`（自动搜源、多线路切换、选集嗅探播放）
- [x] `[PRE_MERGE]` **T3.1**: 跑通 `make pre-merge` 与 PR #8 双 CI，合并主干并打 `v1.1.0` 标签发布正式 APK
