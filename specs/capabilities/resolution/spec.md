# Android 本地解析

基线 5bc5abd。核对 DetailScreen.searchSingleRule、KazumiRuleEngine 与 WebViewStreamSniffer.completeSession。现有错误与空结果可走同一分支，捕获候选后缺少后续播放证明。均属观察项。历史背景见[规则引擎](../../20261214-phase7-kazumi-rule-engine/spec.md)。

### resolution.search
端侧按用户规则并发检索，允许手动重搜，选集与线路保持独立。
- 保留 | 其他规则已返回条目 | 一条规则失败 | 已有结果仍可选择
- 保留 | 已结束自动查询 | 用户改词重搜 | 发起新一轮查询
