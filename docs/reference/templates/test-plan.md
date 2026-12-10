# Test Plan: <特性名称>

## 1. 单元测试 (Unit Tests)

- **Go (`go test -race`)**: 列出需覆盖的正常分支、错误归一化与并发安全用例。
- **Desktop/Frontend (`vitest`)**: 列出纯算法、状态机或 IPC 参数校验用例。

## 2. 接口与跨进程联调验证 (Integration / Stream Smoke)

- REST / WebSocket 接口验证步骤与预期响应。
- Electron `HTTP 206 Range` 流代理或 IPC 调用冒烟步骤。

## 3. 性能基准与资源指标 (Benchmarks & Resource Guard)

- Go `Benchmark` 目标或前端播放帧率（60fps）/ 显存释放检查项。

## 4. 预期跳过项说明 (Expected Skips)

- 明确列出因环境限制可能跳过的检查及替代验证手段（默认无跳过）。
