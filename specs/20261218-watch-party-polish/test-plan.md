# Test Plan: 一起看体验打磨——重连状态 UI、远程 Seek 状态机防回声与 20 秒大偏差校准（v1.5.8）

## 1. 验收标准与测试用例映射 (AC ↔ Test Case Matrix)

| AC 编号 | 测试类型 | 测试文件 / 验证方式 | 预期断言 |
| :--- | :--- | :--- | :--- |
| **AC-1** | Android Unit Test | `WatchPartySyncControllerTest.kt` | 远程 `didSeek=true` 后在 `t+2500ms` 未 Ready 仍返回 `shouldBroadcastLocalEvent=false`；收到 `onPlaybackReady` 后 400ms 稳定期内为 `false`，超过 400ms 恢复为 `true` |
| **AC-2** | Android Unit Test | `WatchPartySyncControllerTest.kt` | 远程 `didSeek=true` 始终不触发 Ready 时，超过 `8000ms` 安全上限后自动返回 `shouldBroadcastLocalEvent=true` |
| **AC-3** | Android Unit Test | `WatchPartySyncControllerTest.kt` | 偏差 `2000ms` 返回 `null`；偏差 `4000ms` 且播放中非缓冲返回预期进度 `30000L`；`localIsBuffering=true` 或房间暂停态返回 `null` |
| **AC-4** | 编译 + UI 核查 | `gradle :app:testDebugUnitTest --no-daemon` + `PlayerScreen.kt` 核查 | `isPartyReconnecting` 接入 Tab 胶囊与房间头部，渲染呼吸点与 `"重连中…"` 文案，编译零报错 |
| **AC-5** | 全仓门禁 | `make pre-merge` + `gradle :app:testDebugUnitTest --no-daemon` | Compliance Scan、Go `vet`/`test -race`、TS `typecheck`、Vitest、Android Unit Tests 全部退出码 `0` |

## 2. 预期跳过项说明 (Expected Skips)

- 无预期跳过项。真机双人弱网 Seek 与切后台重连 UI 提示将在 `v1.5.8` APK 发布后由用户实测验收。
