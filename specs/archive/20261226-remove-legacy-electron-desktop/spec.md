# 移除旧 Electron 桌面端雏形 `apps/desktop`（保留 `@kirastream/shared-types` 与 `apps/admin`）

Format: 2
Spec ID: 20261226-remove-legacy-electron-desktop
Tier: Lite
Status: IMPLEMENTED
Branch: chore/remove-legacy-electron-desktop
Base: 4cbce51d502cdbcf79ac647daa2cc705d1326ddc

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|你把旧的那个雏形代码删掉，我们走 KMP/CMP（并按前序约定另开独立清理单，保留 `apps/admin` 依赖的 `packages/shared-types`）|本会话用户指令（`U-7` 与后续确认）|
|F-1|现状|保持 `packages/shared-types`、`apps/admin`（含 `apps/admin/Dockerfile`）、`services/api`、`apps/android`、`apps/ios`、`make pre-merge`、`make test-agent-check`、`make test-lifecycle`、`make sync-brand-icons` 与既有工作流零退化|AGENTS.md、specs/capabilities/workflow/spec.md|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|删除旧 Electron + React 雏形目录 `apps/desktop/` 并同步清理根 `package.json` 描述与 `package-lock.json` 工作区依赖，彻底消除与 KMP/CMP 桌面端（`desktop-macos` / `desktop-windows`）并存的废弃雏形|U-1|仓库继续保留不再演进的旧 Electron 雏形，误导桌面端开发者并在每次 `make pre-merge` 持续编译测试废弃代码|仅标注废弃 README 仍保留 24 个废弃源码与 Electron 锁依赖，违背 U-1 删除要求|无|
|I-2|REQUIRED|将 `packages/brand/sync_brand_icons.py` 原写入 `apps/desktop/public/favicon.svg` 与 `apps/desktop/resources/{icon.png,icon.icns,icon.ico}` 的桌面端品牌图标同步目标迁移至 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}`（对齐既有 `exports/ios/`、`exports/web/`）并更新 `packages/brand/README.md`，避免执行 `make sync-brand-icons` 时重新生成已删除的 `apps/desktop/` 目录，同时保留跨端桌面图标产出|I-1 I-4|若不修改 `sync_brand_icons.py`，下次运行 `make sync-brand-icons` 会重新创建残缺的 `apps/desktop/resources/` 目录污染仓库；若直接删掉图标生成逻辑则会丢失未来 KMP/CMP 桌面端所需 `.icns`/`.ico` 导出物|改为仅跳过不存在目录会导致后续无法生成桌面 `.icns`/`.ico` 图标，迁入 `packages/brand/exports/desktop/` 更小且对称|无|
|I-3|REQUIRED|同步清理文档与能力基线中将 `apps/desktop` 描述为当前桌面端的过期表述（`README.md`、`ARCHITECTURE.md`、`specs/capabilities/workflow/spec.md` 中 `workflow.ci-release-and-r8-gates` 移除“含现有 `apps/desktop` Electron”限定）|I-1 I-4|文档与能力基线继续指向已删除目录，导致开发者与 `spec-diff` 产生矛盾|仅删代码不改文档会使 `README.md` / `ARCHITECTURE.md` 与现状失真|无|
|I-4|EXISTING|完整保留 `packages/shared-types`（`@kirastream/shared-types`）、`apps/admin`（含 `typecheck`/`vitest`/`Dockerfile`）、`services/api`、`apps/android`、`apps/ios`、`compliance_scan.sh`、Android Release R8/APK 产物路径与 `make pre-merge` / `make test-agent-check` / `make test-lifecycle` 全绿零退化|F-1|误删 `packages/shared-types` 会导致 `apps/admin` 构建与 Docker 镜像立即失败|不可削减既有共享契约或门禁|无|

## 现场与判断

- **实证现状（基于 `main` `4cbce51d502cdbcf79ac647daa2cc705d1326ddc`）**：
  - `apps/desktop/` 为早期 Phase 1 的 Electron + React 19 种子目录（共 22 个源码/资源文件，含 `electron/main.ts`、`preload.ts`、`src/App.tsx` 等），无打包配置且项目已正式确立 macOS/Windows 走 KMP/CMP Desktop（`apps/android/desktop-macos`、`apps/android/desktop-windows`）。
  - 检查 `apps/admin/package.json#L13`、`apps/admin/Dockerfile#L5-L8` 与 `apps/admin/src/api/adminApi.ts#L7` 确认：`apps/admin` 仅依赖 `@kirastream/shared-types`（`packages/shared-types/`），完全不依赖 `apps/desktop`。
  - 检查 `.agents/skills/kirastream-test-guard/scripts/compliance_scan.sh#L15-L24` 确认：其 `check_pattern` 在路径不存在时自动跳过，不会因删除 `apps/desktop` 报错。
  - 检查 `packages/brand/sync_brand_icons.py#L31,L643-L656` 确认：该脚本当前硬编码向 `apps/desktop/public/favicon.svg` 与 `apps/desktop/resources/{icon.png,icon.icns,icon.ico}` 写入文件；若不迁移到 `packages/brand/exports/desktop/`，运行 `make sync-brand-icons` 将重新创建 `apps/desktop/`。
  - 根 `package.json` 使用 `"workspaces": ["packages/*", "apps/*"]`，移除 `apps/desktop` 后仅保留 `packages/shared-types` 与 `apps/admin` 两个 npm workspace。

## 产品结果

1. 仓库根目录不再存在已废弃的 `apps/desktop/` Electron 雏形目录，`package-lock.json` 移除旧 Electron 及其仅被 `apps/desktop` 使用的依赖树；
2. `packages/shared-types` 与 `apps/admin` 完好保留，执行 `make pre-merge`（含 `compliance-scan`、`go vet`/`go test -race`、`npm run typecheck`、`npm run test`）全绿通过；
3. 运行 `make sync-brand-icons`（或 `python3 packages/brand/sync_brand_icons.py`）不再重新创建 `apps/desktop/`，而是把桌面端 `.png`/`.icns`/`.ico` 品牌图标导出至 `packages/brand/exports/desktop/`；
4. `README.md`、`ARCHITECTURE.md` 与 `specs/capabilities/workflow/spec.md` 与“桌面端全面走 KMP/CMP、不再保留旧 Electron 雏形”一致。

## 改动边界与选择

- **目标**：仅移除旧 `apps/desktop/`、同步 `package.json`/`package-lock.json`、迁移 `packages/brand/sync_brand_icons.py` 桌面图标输出路径并更新直接引用文档与能力基线。
- **非目标**：不删除或修改 `packages/shared-types`、`apps/admin`、`services/api`、`apps/android`、`apps/ios`、`.github/workflows/` 或 `.agents/scripts/android_notes.py`（保留 `"apps/desktop/"` 历史兼容白名单以防解析历史提交时报错）；不重命名 `apps/android/` 目录（避免与在途 PR #69 冲突）；不改 `AGENTS.md`（保留历史 Electron 安全基线条款或后续统一整理）。
- **回退**：单一独立 PR，若需恢复历史种子代码直接 `git revert` 即可完整还原。
- **待决产品项**：无（`I-1` 已由用户原话明确确认）。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|MODIFIED|workflow.ci-release-and-r8-gates|移除已废弃的 `apps/desktop` Electron 雏形目录并同步精简根 `package.json` / `package-lock.json` 工作区依赖；将 `packages/brand/sync_brand_icons.py` 桌面图标同步目标迁至 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 避免回写复活 `apps/desktop/`；同步更新 `README.md` 与 `ARCHITECTURE.md` 消除旧 Electron 桌面端描述；同时完整保留 `packages/shared-types`、`apps/admin`、Android 自动发版与 OTA 产物路径（`apps/android/app/build/outputs/apk/release/app-release.apk`）、R8 混淆规则与 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 全绿零退化|I-1 I-2 I-3 I-4|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|已删除 `apps/desktop/` 并更新 `package.json`、`package-lock.json`、`README.md` 与 `ARCHITECTURE.md`|在仓库根目录运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle` 并检查目录与 workspace 列表|`apps/desktop` 不存在；`packages/shared-types` 与 `apps/admin` 正常完成 `tsc --noEmit` 与 `vitest run`；`compliance_scan.sh`、Go `vet`/`test -race` 与全部交付脚本单测全绿|
|S-2|AC-1|边界|已将 `packages/brand/sync_brand_icons.py` 桌面图标输出迁移至 `packages/brand/exports/desktop/`|执行 `python3 packages/brand/sync_brand_icons.py`（或 `make sync-brand-icons`）并检查工作区目录|`packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 均生成且非空；`apps/desktop/` 不会被重新创建|
|S-3|AC-1|保留|仓库同时存在 `apps/admin/Dockerfile`、`apps/android` KMP 工程与 `.github/workflows/ci.yml` `android-gate`|核查 `apps/admin` 构建（`npm run build --workspace=@kirastream/admin`）、`apps/android` JVM 单测与 `assembleDebug`/`assembleRelease` 及 `ci.yml` 任务配置|`@kirastream/admin` 构建成功且正常引用 `@kirastream/shared-types`；Android R8 Release APK 路径与 `ci.yml` `android-gate` 零变更零退化|

处置 workflow.ci-release-and-r8-gates#1 S-1 保留 `make pre-merge` 与 Android R8 Release APK 构建零退化，并正式移除已废弃的 `apps/desktop` Electron 雏形要求
处置 workflow.ci-release-and-r8-gates#2 S-3 完整保留 `.github/workflows/ci.yml` `android-gate` Gradle 任务集合与产物路径零退化

## 自审反例

1. **反例 1（`sync_brand_icons.py` 复活空壳目录）**：若只执行 `git rm -r apps/desktop` 而漏改 `packages/brand/sync_brand_icons.py`，则 `make pre-merge` 虽能全绿，但下次运行 `make sync-brand-icons` 会重新生成残缺的 `apps/desktop/resources/`。`S-2` / `V-2.a` 实跑 `sync_brand_icons.py` 并断言 `apps/desktop` 不存在且 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 非空来排除该漏洞。
2. **反例 2（误伤 `@kirastream/shared-types` 或 `apps/admin`）**：若清理 `package-lock.json` 时误删共享类型或仅测 `typecheck` 忽略打包，`apps/admin` 生产构建会断链。`S-1` / `S-3` 与 `V-1.a` / `V-3.a` 同时验证 `make pre-merge` 与 `npm run build --workspace=@kirastream/admin`。
