# 端侧诊断与自有 API

基线 5bc5abd。RuleDiagnosticEntry 与 KazumiRuleEngine.diagnosticsFlow 为进程内记录，原始内容可能含请求地址。services/api/cmd/server/main.go 由 WithCORS 包裹限流和 mux。当前没有逐请求的统一完成日志。服务器没有第三方视频请求视角。

### diagnostics.local
规则执行诊断在设备上可查看和清空，视频直连留在设备侧。
- 保留 | 已有规则记录 | 清空诊断 | 列表为空
- 保留 | 仅访问外部媒体 | 检查自有服务请求 | 不代理媒体或上传媒体地址
