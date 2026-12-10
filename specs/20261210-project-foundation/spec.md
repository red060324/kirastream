# Spec: Phase 0 — Monorepo 工程底座与项目原生 SDD Skills 初始化

- **Spec ID**: `20261210-project-foundation`
- **Tier**: `Lite`
- **Status**: `IMPLEMENTED`
- **Supersedes**: `None`

## 1. 背景与目标 (Goals)

- 建立 100% 独立自包含、无任何企业内部依赖的 `kirastream` Polyglot Monorepo 骨架（Go 1.22 + Electron/React 工作区 + Docker PG16 `pgvector` / Redis 7）。
- 落地项目宪法 `AGENTS.md`、架构索引 `ARCHITECTURE.md`、跨端工程规范与 SDD 五套标准模板。
- 构建并内置 4 个针对跨端音视频客户端定制的项目原生 Skills（`kirastream-spec-flow`、`kirastream-contract-bridge`、`kirastream-test-guard`、`kirastream-media-bench`）及可执行门禁脚本。

## 2. 非目标 (Non-Goals)

- 本阶段不编写 Phase 1 的 Bangumi 业务同步逻辑或 Electron 业务 UI（留待 Phase 1 Full Spec 评审批准后实施）。

## 3. 验收标准 (Acceptance Criteria)

- **AC-1**: 仓库根目录具备完整的 `AGENTS.md`、`ARCHITECTURE.md`、`docs/guidance/`、`docs/reference/templates/` 与 `.agents/skills/` 四大专属 Skill。
- **AC-2**: `make pre-merge` 在本地可零报错跑通（包含合规红线扫描、Go 静态检查与 `-race` 单元测试）。
