# GitHub Actions CI 实测数据与主干保护现场（2026-12-26 脱敏采样）

采集日期：`2026-12-26`（UTC `07:26`–`08:16`）  
仓库：`red060324/kirastream`  
基线提交：`a27cdd141e7dedab740d2ecb7d7e5d5db604d93a`（PR #77 `chore/remove-legacy-electron-desktop` 合入提交）  
采集命令：只读 `gh api` 与本地只读 `git diff --name-only`（无任何凭据或私钥字段）

---

## 1. 主干 `main` 现行 Branch Protection 配置

查询命令：`gh api repos/red060324/kirastream/branches/main/protection --jq '{strict: .required_status_checks.strict, checks: .required_status_checks.checks, enforce_admins: .enforce_admins.enabled}'`

```json
{
  "checks": [
    { "app_id": 15368, "context": "Validate release policy and workflow tools" },
    { "app_id": 15368, "context": "PRE_MERGE Gate (Compliance + Go + TypeScript)" },
    { "app_id": 15368, "context": "Android Native Gate (JVM Unit Tests + Debug/Release APK)" },
    { "app_id": 6320623, "context": "KiraStream delivery authorization" }
  ],
  "enforce_admins": true,
  "strict": true
}
```

观察：`iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)` **并未**列为 `main` 分支必需检查，但因位于 `.github/workflows/ci.yml` 内而对所有 PR 和 `push: main` 无条件运行并拖长整个 `ci.yml` 运行的完成时间。

---

## 2. 代表性 `ci.yml` 运行耗时与排队拆解

### 2.1 纯 Android + `:core-music` PR（PR #75，Run `51915450050`）

- 触发事件：`pull_request`（`PR 75 2c6c741a360472b466fb04d3187ca6094ddffb25 75c9264341296d70927157d2ff4b779a44203aa0 release:patch`）
- 变更路径范围（28 个文件，0 个 `apps/ios/` 或 `shared-ios/` 文件）：`apps/android/app/**`、`apps/android/core-music/src/{commonMain,commonTest}/**`、`specs/archive/20261226-music-player-ux-and-source-switch/**`、`specs/capabilities/{playback,resolution}/spec.md`
- 整单墙钟耗时：**1869s（31 分 09 秒）**，结论 `success`

| Job 名称 | Runner | 排队耗时 | 执行耗时 | 关键步骤耗时 | 结论 |
|---|---|---:|---:|---|---|
| `Validate release policy and workflow tools` | `ubuntu-latest` | 6s | 34s | `make test-agent-check test-lifecycle`: 29s | `success` |
| `PRE_MERGE Gate (Compliance + Go + TypeScript)` | `ubuntu-latest` | 21s | 55s | `setup-go`: 7s, `setup-node`: 5s, `npm ci`: 7s, `make pre-merge`: 27s | `success` |
| `Android Native Gate (JVM Unit Tests + Debug/Release APK)` | `ubuntu-latest` | 10s | 506s (8m26s) | `setup-gradle`: 23s, Gradle tests + Debug/Release APK: 476s | `success` |
| `iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)` | `macos-15` | **752s (12m32s)** | **1115s (18m35s)** | Step 4 Gradle: 40s, Step 5 Konan cache: 21s, Step 8 KMP iOS tests + XCFramework: **726s (12m06s)**, Step 9 `swift test`: 17s, Step 10 `xcodegen` + `xcodebuild test`: **287s (4m47s)** | `success` |
| `publish` | - | 0s | 0s | PR 跳过 | `skipped` |

### 2.2 非 Android/iOS 主干推送（PR #77 合入 `Main a27cdd14`，Run `51917645659`）

- 触发事件：`push` 到 `main`（`Main a27cdd141e7dedab740d2ecb7d7e5d5db604d93a`）
- 变更路径范围（32 个文件，0 个 `apps/android/` 或 `apps/ios/` 文件）：删除旧 `apps/desktop/**`、`package.json`、`package-lock.json`、`packages/brand/**`、`README.md`、`ARCHITECTURE.md`、`specs/**`
- 整单墙钟耗时：**1593s（26 分 33 秒）**，结论 `success`

| Job 名称 | Runner | 排队耗时 | 执行耗时 | 关键步骤耗时 | 结论 |
|---|---|---:|---:|---|---|
| `Validate release policy and workflow tools` | `ubuntu-latest` | 7s | 37s | `make test-agent-check test-lifecycle`: 33s | `success` |
| `PRE_MERGE Gate (Compliance + Go + TypeScript)` | `ubuntu-latest` | 6s | 44s | `setup-go`: 9s, `make pre-merge`: 24s | `success` |
| `Android Native Gate (JVM Unit Tests + Debug/Release APK)` | `ubuntu-latest` | 6s | **431s (7m11s)** | 0 个 Android 文件变动仍执行全套 Gradle 测试 + Debug/Release APK (370s) | `success` |
| `publish / preflight` | `ubuntu-latest` | 6s | 7s | 校验签名与 `release:skip` | `success` |
| `publish / release` | - | 0s | 0s | `release:skip` 跳过 | `skipped` |
| `iOS Native Gate (KMP XCFramework + Simulator Tests + SwiftUI)` | `macos-15` | **590s (9m50s)** | **1002s (16m42s)** | Step 8 KMP iOS + XCFramework: **579s**, Step 9 `swift test`: 17s, Step 10 `xcodebuild test`: **315s** | `success` |

观察：`publish / preflight` 在推送后约 7 分半即已完成，但因 `iOS Native Gate` 仍在同一 `ci.yml` 运行中耗时 26m32s，整单 `ci.yml` 状态保持 `in_progress` 额外约 **19 分钟**，导致 `delivery_controller.py:settled()` 持续返回 `False` 阻塞下一 PR 合并。

---

## 3. PR 重复触发风暴与 `macos-15` Runner 池饥饿实测

### 3.1 PR #75 同一提交 `2c6c741a`（策略由 `release:skip` 切为 `release:patch`）触发 **4 次完整 `ci.yml`**

| Run ID | 创建时间 (UTC) | 墙钟耗时 | 结论 | `display_title` 末尾标签 | 对应事件推断 |
|---|---|---:|---|---|---|
| `51915403628` | `07:26:41Z` | 1531s | `success` | `release:skip` | `synchronize` |
| `51915448889` | `07:27:09Z` | 1446s | `success` | *(空)* | `DELETE` 旧标签触发 `unlabeled` |
| `51915449671` | `07:27:09Z` | 1518s | `failure` | `release:patch` | `PATCH` body 或 `POST` 标签并发 |
| `51915450050` | `07:27:09Z` | 1869s | `success` | `release:patch` | 最终 `labeled` / `edited` |

结果：单次提交在 28 秒内启动 **4 套完整流水线**（含 4 次 `macos-15` `iOS Native Gate`，合计消耗 >70 分钟 macOS runner 时长）。

### 3.2 PR #75 提交 `4a1a0bae` 与 PR #76（`feat/windows-client-shell`）连续 5 次推送各触发 **2 次完整 `ci.yml`**

- PR #75 `4a1a0bae`（策略未变，仍为 `release:patch`）：`51919768544`（`08:08:55Z`）与 `51919817156`（`08:09:22Z`，因 runner 排队保持 `queued`）同时触发（`synchronize` + 机器人 `PATCH` PR body 更新 `提交 <sha>` 触发 `edited`）。
- PR #76（`feat/windows-client-shell`，38 个文件，0 个 `apps/ios/` 文件，自身已在分支中新增 `.github/workflows/ci-windows.yml`）：
  - `2057942e`：`51915530993` (`07:27:59Z`) + `51915583638` (`07:28:31Z`)
  - `d7583d52`：`51916761001` (`07:39:56Z`) + `51916779011` (`07:40:06Z`)
  - `bca3fd1f`：`51917930124` (`07:51:13Z`) + `51917980088` (`07:51:41Z`)
  - `f77ca2f9`：`51919026389` (`08:01:55Z`) + `51919094215` (`08:02:34Z`)
  - `316097d6`：`51920085662` (`08:11:53Z`) + `51920174742` (`08:12:44Z`, `queued`)
- 结果：因 `ci.yml` 无 `concurrency` 取消机制，45 分钟内仅 PR #76 就产生 **10 次完整 `ci.yml`（10 个 `macos-15` 作业）**，叠加 PR #75 与 `Main a27cdd14` 迅速打满 GitHub 公共仓 `macos-15` 并发槽，造成后续任务排队 10–13 分钟。

---

## 4. 并行在途 PR 协调观测（防文件冲突）

查询命令：`gh pr list --state open --json number,title,headRefName,headRefOid,baseRefName`

- PR #75（`feat/music-player-ux-and-source-switch`，`4a1a0bae`）：纯 Android + `:core-music` 改动，不涉及 `.github/workflows/`。
- PR #76（`feat/windows-client-shell`，`316097d6`）：已在分支内新增 `.github/workflows/ci-windows.yml`（`KiraStream Windows CI`，`windows-latest`，当前无路径过滤且 `cancel-in-progress: true` 作用于全部事件含 `push: main`）。因此在 PR #76 合入前，本次多端 CI 拆分不应提前创建冲突的 `.github/workflows/ci-windows.yml`。
