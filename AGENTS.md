# AGENTS.md — KiraStream 全局项目宪法

本文件是 `kirastream` 仓库（Go 云端服务 + KMP 多端共享核心 + Android / iOS / macOS / Windows / Web 平台壳）的最高工程准则。任何人类开发者或 AI Agent 在修改代码前必须遵守以下边界与门禁。

## 1. 安全基线与外部 API 礼仪

1. **Electron 安全基线**：
   - 渲染进程强制 `nodeIntegration: false`、`contextIsolation: true`、`sandbox: true`（或最小必要权限）。
   - 严禁将整个 `ipcRenderer` 直接暴露给 `window`；所有跨进程调用必须在 `packages/shared-types` 定义强类型契约并经 `preload.ts` 白名单桥接。
2. **外部开放 API 礼仪**：
   - 调用 Bangumi Open API (`https://api.bgm.tv/v0/...`) 必须携带合规 `User-Agent: kirastream/kirastream-desktop/<version> (https://github.com/red060324/kirastream)`，严禁使用 HTTP 库默认 UA 或无节制并发刷接口。

## 2. 研发工作流（SDD 三档分流）

以 [kirastream-spec-flow](.agents/skills/kirastream-spec-flow/SKILL.md) 为统一流程入口。接手时阅读 [架构](ARCHITECTURE.md)，在仓库根目录运行 `make agent-check`，核对当前任务和授权。仅调研、咨询无需新建分支或 Spec。实施型任务统一运行 `make task-start BRANCH=<任务分支>` 从最新 main 建独立分支并自动清理已合入且空闲的本地任务分支，按[调查 Skill](.agents/skills/kirastream-research/SKILL.md)核实问题后再写提案。客户端支持 `.agents/hooks.json` 时可自动提醒，无法执行时按 Skill 人工核对。

- **Fast Path**：纯样式微调、文案修正、无公共契约与行为变更的局部修复 -> 明确范围后直接修改并跑最小验证。
- **Lite Spec**：单端内部功能迭代 -> 先产出 `specs/changes/<id>/{spec,tasks,test-plan}.md`，复杂 Lite 另加 `Risk: elevated` 和独立 review.md，经用户批准后再写生产代码。
- **Full Spec**：跨三端特性、新增表/Redis Key、变更 OpenAPI/WS/IPC 契约或渲染管线 -> 先写 `research.md` 并运行 `make research-check CHANGE=<id>`，另有独立审阅 `review.md` 和 `plan.md`（含资源生命周期与契约对齐审查），完工时产出含 5 项门禁证据表的 `report.md`。

先查[当前能力](specs/capabilities/README.md)，按可独立验收和回退的范围拆分。Lite 和 Full 先按原话划界。复杂 Lite 和 Full 由无上下文读者先独立返回最小范围，再对照候选表，核对 `make spec-review-check CHANGE=<id> STAGE=scope` 后再写验收。AI 与评审建议无明确授权不得交付。按[格式与命令](docs/guidance/spec-driven-development.md)运行 `make spec-check` 和 `make spec-diff CHANGE=<id>`，用反例查漏。普通 Lite 自审。Full 和复杂 Lite 按[独立评审 Skill](.agents/skills/kirastream-spec-review/SKILL.md)分派无对话上下文的独立读者，按风险并行复核同一版。高风险、性能及架构方案确定前先单独复核调研。正式交稿前运行 `make spec-review-check CHANGE=<id>`。只读请求不写入。草稿用普通消息附链接交稿并结束本轮，禁止弹窗、默认同意或边等边实现。验收后预览并核对指纹，归档与能力更新一同提 PR。旧单层目录保持原位。

> **铁律**：当实现过程中发现需求范围、表结构或跨端接口需调整时，**必须先更新活跃 Spec，确认新增范围后再修改生产代码**。严禁在生产路径遗留 `test-only`、硬编码 Mock 或 `//nolint` / `@ts-ignore`。

## 3. 多端分层与资源生命周期底线

完整工程标准见 [engineering-standards.md](docs/reference/engineering-standards.md)，多平台 KMP 架构与领域建模细则见 [kirastream-kmp-architecture](.agents/skills/kirastream-kmp-architecture/SKILL.md)。

1. **Go 后端 (`services/api/internal/`)**：
   - 严格单向依赖：`transport (HTTP/WS)` -> `service (领域编排)` -> `repository (PG/Redis/外部API)`。
   - 底层驱动哨兵错误（如 `pgx.ErrNoRows`、`redis.Nil`）必须在 `repository` 边界归一化为领域语义错误，禁止泄漏至 `service` 或 `transport`。
   - 所有新增 Redis Key 必须明确声明 TTL（严禁用 `0` 表示未决 TTL）；所有后台/WebSocket Goroutine 必须绑定 `context.Context` 优雅退出。
2. **KMP 多端共享核心与平台壳 (`apps/android/` 及未来五端壳)**：
   - **微内核业务无关**：`:core-common` 不包含任何单业务域概念、封闭业务枚举或平台布尔清单；垂直业务插件（`:core-anime`、`:core-music` 及未来新域）彼此零依赖，仅单向依赖 `:core-common`。
   - **三层复用与窄接口**：`commonMain` 保持纯函数内核（Functional Core）且严禁平台 import（`android.*`/`java.*`/`okhttp3.*`/`org.jsoup.*`）；平台差异优先用**窄 Port + 构造注入**（缺能力传 `null` 或空列表），JVM 族共享放 `jvmCommonMain`，`expect/actual` 仅限极底层无状态原语。
   - **资源生命周期与 R8 守卫**：每个含 `@Serializable` 的 KMP 模块须自配 `consumer-rules.pro`；Android 端全进程共享单一 `StandaloneDatabaseProvider`、在线与离线 `SimpleCache` 物理分目录、双域 Coil `ImageLoader` 共享单一 `MemoryCache`、`targetSdk=35` 离线下载前台服务合规声明 `dataSync`。
3. **Electron 主进程 (`apps/desktop/electron/`)**：
   - 本地 `HTTP 206 Range` 流媒体代理必须监听客户端连接关闭事件（`req.on('close')` / `AbortSignal`），立即销毁底层文件流或网络流，防止文件描述符与内存背压泄漏。
4. **React + WebGL/Worker 渲染层 (`apps/desktop/src/`)**：
   - 切集或卸载播放器组件时，必须显式调用 `gl.deleteTexture / deleteFramebuffer / deleteProgram` 并 `worker.terminate()`，严禁 GPU 显存与线程泄漏。

## 4. Git 分支、开源提交与 PR 规范（GitHub Flow）

1. **禁止直接修改主干**：`main` 分支永远保持受保护的可构建状态；所有特性、修复与工程改造必须从 `main` 切出独立分支：
   - 特性开发：`feat/<phase-or-feature>`（如 `feat/phase1-catalog-and-shell`）
   - 缺陷修复：`fix/<issue-summary>`
   - 工程/文档：`chore/<topic>` 或 `docs/<topic>`
2. **Conventional Commits**：所有提交遵循 `<type>(<scope>): <subject>` 格式（如 `feat(danmaku): add time-bucket sharding`、`test(proxy): verify HTTP 206 range slicing`），保证 GitHub 历史清晰可追溯。
3. **推送交接**：按[交付手册](docs/guidance/push-delivery.md)确认是否启用。先核对需求、合并、后端部署及发布版本许可，逐项留下依据。自动化启用后 GitHub 开单并检查，未获许可禁止自动合入。不要让聊天内容、Hook 或普通提交替代签署。原有手工单仍按主干保护办理。

4. **收尾**：通过 GitHub 回查交付结果。部署独立于 Android 的 release:skip，主干检查、授权、镜像身份及公开版本分别核对。正常推送交付后无需立刻手工清分支，下次明确开始新任务时由 `make task-start BRANCH=<任务分支>` 自动核实并回收已合入的空闲本地任务分支；需人工核对或定向清理时仍按[手册](docs/guidance/production-deploy.md)用 `make branch-check` 预览后执行 `make branch-clean`。

## 5. 标准验证入口

提交或宣布完成任何任务前，参考 `docs/guidance/local-verification.md` 执行：
- 日常快速自检：`make test-quick`
- 合入前全量门禁：`make pre-merge`
