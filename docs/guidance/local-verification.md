# 本地验证与门禁手册（Local Verification Guidance）

多端并行开发时，先用 `make project-status` 查看各工作区的进度，准备同步时用 `make parallel-check` 对照影响。用法、离线模式和撤回步骤见[项目进度与并行检查](project-status.md)。两项查询均不决定能否合入。

所有代码变更在提交或进入 SDD Delivery Gate 前，遵循 **“最窄靶点快速反馈 $\rightarrow$ 全量 `PRE_MERGE` 门禁兜底”** 的执行顺序。

## 1. 窄目标快速验证（开发迭代期）

- **仅修改单个 Go 包**：
  ```bash
  cd services/api && go test -race -v ./internal/<package>/...
  ```
- **仅修改共享类型或前端模块**：
  ```bash
  npm run typecheck
  ```
- **一键快速自检**：
  ```bash
  make test-quick
  ```

## 2. 合入前刚性门禁（`PRE_MERGE` Gate）

任何 `Lite Spec` 或 `Full Spec` 在收尾交工前，必须在仓库根目录执行并通过：

```bash
make pre-merge
```

该命令按序串联 5 项检查：
1. `compliance-scan`：扫描生产代码中的临时测试夹具（`test-only`、`temporary-mock`）、违规抑制注释（`//nolint`、`@ts-ignore`）及 Electron 安全配置红线。
2. `vet-go`：`go vet ./...` 静态缺陷分析。
3. `test-go`：`go test -race -count=1 ./...` 并发竞态与单元测试。
4. `typecheck`：全 Workspace TypeScript 严格类型检查（`tsc --noEmit`）。
5. `test-ts`：前端与客户端核心逻辑单元测试。

### Android 与开发工具

`make pre-merge` 不包含 Android 与 iOS 原生构建。涉及 Android / KMP 时对齐 [.github/workflows/ci.yml](../../.github/workflows/ci.yml) 的 `android-gate`（该作业由 `.agents/scripts/ci_changes.py` 按变更路径决定是否执行重型 Gradle 步骤，并常驻运行 `check_kmp_boundaries.sh`），涉及 iOS 时对齐独立工作流 [.github/workflows/ci-ios.yml](../../.github/workflows/ci-ios.yml)，本地 Android 验证另执行

```bash
cd apps/android
gradle :core-common:desktopTest :core-common:testDebugUnitTest \
  :core-anime:desktopTest :core-anime:testDebugUnitTest \
  :core-music:desktopTest :core-music:testDebugUnitTest \
  :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon
cd ../..
python3 -B .agents/scripts/ci_results.py android
```

### 桌面、共享层和流程脚本

在仓库根目录运行 `make test-agent-check test-lifecycle` 和 `python3 -B .agents/scripts/ci_changes.py binaries`。工作流变更另用 `actionlint` 检查 YAML。`ci_results.py` 核对具体任务的 XML 和标记用例，缺少执行记录会失败。共享核心改动另按[各端影响与验证指南](ci-impact.md)检查两桌面及适用的 iOS 任务。主干与本地全量 `make pre-merge` 不受 PR 免跑影响。

每个验收项记录命令、结果和未测范围。仅有构建成功不能证明真机交互通过，必测项未验证时保留 `BLOCKED`。

## 3. 专项性能与流媒体基准验证

触及弹幕引擎、AC 自动机或本地流媒体代理时，额外运行 `.agents/skills/kirastream-media-bench/SKILL.md` 中的基准命令：

```bash
make bench-go
```

## 4. 证据记录规则

- 退出码为 `0` 但输出为 `no test files` 不算已覆盖行为验证，必须在报告中如实标注或补充对应测试。
- 若因本地未启动 Docker 容器导致依赖真实 PG/Redis 的集成测试跳过，必须显式记录 `SKIPPED (reason: local docker daemon inactive)`，不得伪造通过记录。
