# 验证计划

- **环境**：macOS 本地（Node 22、Python 3.9+、Go 1.22+、JDK 17 + Android SDK），不触及远端环境或生产凭据。
- **清理约定**：不产生残留临时目录；确认 `git status` 仅包含预期清理与文档变更。

|测试 ID|场景 ID|方法|输入|可观察断言|级别|
|---|---|---|---|---|---|
|V-1.a|S-1|全仓门禁命令|在删除 `apps/desktop/` 并更新 `package-lock.json` 后运行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle`|`test ! -e apps/desktop` 为真；`make pre-merge`（Compliance 0 违规 + Go `vet`/`test -race` + `@kirastream/shared-types` 与 `@kirastream/admin` `tsc` + `vitest`）、`make test-agent-check` 与 `make test-lifecycle` 全部退出码 `0`|必测|
|V-2.a|S-2|脚本实跑断言|运行 `python3 packages/brand/sync_brand_icons.py`（`make sync-brand-icons`）|`packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 全部生成且非空；`apps/desktop` 目录未被创建|必测|
|V-3.a|S-3|构建与回归核验|运行 `npm run build --workspace=@kirastream/admin`、检查 `apps/admin/Dockerfile` 引用与 `.github/workflows/ci.yml` `android-gate` 配置，并核验 `apps/android` `:app:assembleRelease` 产物路径|`@kirastream/admin` 打包退出码 `0`；`packages/shared-types` 完整留存；`ci.yml` `android-gate` 与 `apps/android/app/build/outputs/apk/release/app-release.apk` 零退化|必测|

## 实测结果

Digest: 6d09f67fa61345921e509c79b58ad0afc26b1ab9849e7a67c8e1e4cdd6e26816

|测试 ID|环境|输入|实际输出|证据|结果|
|---|---|---|---|---|---|
|V-1.a|macOS 本地（Node 22 + Go 1.22 + Python 3.9）|删除 `apps/desktop/` 并更新 `package-lock.json` 后执行 `make pre-merge`、`make test-agent-check`、`make test-lifecycle`|`test ! -e apps/desktop` 为真；`make pre-merge` 全绿（Compliance 0 违规、Go `vet`/`test -race`、`@kirastream/shared-types` 与 `@kirastream/admin` `tsc` + `vitest` 2/2）；`test-agent-check` 47/47、`test-lifecycle` 92/92 全部退出码 `0`|本次本地终端实测输出（`make pre-merge`、`make test-agent-check`、`make test-lifecycle`）|PASS|
|V-2.a|macOS 本地（Python 3.9）|执行 `make sync-icons`（`packages/brand/sync_brand_icons.py`）|`packages/brand/exports/desktop/icon.png`（366K）、`icon.icns`（614K）、`icon.ico`（61K）均生成且非空；`apps/desktop` 未被创建|`packages/brand/exports/desktop/` 目录与 `make sync-icons` 实测输出|PASS|
|V-3.a|macOS 本地（Node 22 + JDK 17 + Android SDK + Gradle）|执行 `npm ci`、`npm run build --workspace=@kirastream/admin` 与 `apps/android` `gradle :app:testDebugUnitTest :app:assembleRelease --no-daemon`|`npm ci`（110 包 2s）与 `@kirastream/admin` 生产打包（`dist/assets/index-PJETrRs1.js` 277.10 kB，801ms）成功；`packages/shared-types` 完整留存；Android 单测与 R8 Release APK（`app-release.apk` 7.1 MB）构建成功且 `.github/workflows/ci.yml` 零改动|本地终端实测输出与 `apps/android/app/build/outputs/apk/release/app-release.apk`|PASS|
