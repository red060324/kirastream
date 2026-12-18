# Test Plan: 正式桌面图标、无状态封面透传、一起看同设备去重与 MP4 并发 Range 提速（v1.5.9）

## 1. 验收标准与测试用例映射 (AC ↔ Test Case Matrix)

| AC 编号 | 测试类型 | 测试文件 / 验证方式 | 预期断言 |
| :--- | :--- | :--- | :--- |
| **AC-1** | Go Unit Test | `services/api/internal/transport/image_proxy_handler_test.go` | ① `GET /api/v1/img/pic/cover/l/a.jpg` 透传返回 `200` + `image/jpeg` + `Cache-Control`；② 路径穿越 `..` 或非 `pic/` 路径返回 `400`；③ 客户端 `CoverFallbackInterceptorTest` 验证优先走 ECS `/api/v1/img/`、ECS 5xx 时回退 `proxy.redverse.top` |
| **AC-2** | Go Unit Test | `services/api/internal/transport/watch_party_lifecycle_test.go` | 同 `clientId` 重复加入房间后：`len(room.clients) == 1`、成员列表无重复、不新增「加入了房间」系统消息；旧连接随后断开触发 `unregister` 不移除新连接也不触发空房冻结 |
| **AC-3** | Android Unit Test | `ParallelRangeDataSourceTest.kt` | ① 对支持 `206` 的模拟分块流按 2MB 并发拉取并完整拼出字节；② `open(position = 10MB)` 直接从 `10MB` 起发 Range 请求，不请求前 10MB；③ 返回 `200`（不支持 Range）时无缝降级单连接完整读出 |
| **AC-4** | Android Unit Test + 静态核查 | `KiraMediaCache.kt` + `PlayerScreen.kt` | `bufferForPlaybackAfterRebufferMs == 2_500`，`PlayerScreen` 缓冲 HUD 无「切线路」按钮 |
| **AC-5** | 全仓门禁 + 资源检查 | `make pre-merge` + `gradle :app:testDebugUnitTest --no-daemon` | `mipmap-anydpi-v26` 与 `mdpi`～`xxxhdpi` 图标齐全且 `AndroidManifest.xml` 引用正确；所有 Go / TS / Android 单测与合规扫描退出码 `0` |

## 2. 预期跳过项说明 (Expected Skips)

- 无预期跳过项。真机端上桌面图标、5G/Wi-Fi 封面秒开、《超辉夜姬！》MP4 并发提速与一起看切 QQ 去重将在 `v1.5.9` 发布后由用户实测验收。
