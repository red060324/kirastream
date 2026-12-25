# 实施选择

## 现状和证据

- 对应调研结论 `R-1`–`R-8` 与独立范围复核基线：
  - **可复用底座**：`deploy-backend.yml`、`delivery.yml`、`release-android.yml` 的无密钥 `preflight` + 受保护环境具名密钥传参模式、`android-preview.yml` 的冻结预览机制、以及 `ci.yml` 的 `android-gate`/`ios-gate` 分离结构全部复用不推倒。
  - **必须隔离与修复的旧耦合**：
    1. `.agents/scripts/release.py`（`L28-L96`/`L190`/`L223`/`L236`/`L246`/`L261`/`L289`/`L300-L303`）、`.agents/scripts/delivery_controller.py`（`L41`/`L167`/`L170`/`L174`）与 `.agents/scripts/android_preview.py`（`L65`）存在裸 `v*` 与未分页 `releases/latest` 强绑定；
    2. `.agents/scripts/ota.py`（`L1`/`L13`/`L29`/`L88`）运行于 ECS Python 3.6，当前以 `URL + new` 拼接发布页 URL，无法直接适配双版本出现的 `.apk` 直链；
    3. `apps/android/app/src/main/java/io/github/red060324/kirastream/data/update/AppUpdater.kt`（`L75`/`L81`/`L127-L128`/`L145`）在新版本中需修复 `releasePage`、非直链兜底、`"android-v"` 前缀归一化与 `currentVersion` 构造注入（避免发版注入 `-PKIRASTREAM_VERSION_NAME=1.8.1` 时单测依赖 `BuildConfig.VERSION_NAME` 失败）；
    4. `.agents/scripts/android_notes.py`（`L7-L33`）将 `apps/android/shared-ios/` 误判为 `client`，对 `desktop-macos/native/` 抛 `ValueError`；
    5. `apps/ios/project.yml`（`L31-L32`）字面量硬编码 `1.7.0` / `1`（另两处 Swift 运行时字符串 `SharedMemoryImageCache.swift#L93` 与 `KiraIOSContainer.swift#L129` 维持现状，留待后续 iOS 业务迭代改为读取 `Bundle.main`）。

## 最小替代与推荐

### 1. Android 统一前缀 `android-vX.Y.Z` 与过渡期双态校验
- **Tag 工具函数（集中在 `.agents/scripts/release.py`）**：
  - `ANDROID_PREFIX = "android-v"`；
  - `android_tag(version) -> "android-v" + version`；
  - `parse_android_tag(tag) -> Optional[Tuple[str, bool]]`：仅接受严格匹配 `android-v<X.Y.Z>`（`is_prefixed=True`）或历史 `v<X.Y.Z>`（`is_prefixed=False`）的字符串；对 `None`、空串、预发布后缀（`-rc1`）及其他端前缀（`ios-v*`、`macos-v*`、`windows-v*`、`web-v*`、`admin-v*`）一律返回 `None` 不抛异常；
  - `asset_name(tag) -> f"KiraStream-{tag}.apk"`：历史 `v1.8.0` 自动映射 `KiraStream-v1.8.0.apk`，新 `android-v1.8.1` 自动映射 `KiraStream-android-v1.8.1.apk`；
  - `api_pages(path)`：使用 `gh api --paginate --slurp repos/{REPO}/{path}` 获取全部分页 JSON 并扁平合并二维数组；`latest()` 与 `publish()`（`L236` 草稿/冲突查询，安全使用 `r.get("tag_name") == tag` 防缺失键 `KeyError`）统一改调 `api_pages("releases?per_page=100")`，彻底消除 100 条截断；
  - `latest()`：过滤 `not r.get("draft") and not r.get("prerelease")` 且 `parse_android_tag(r.get("tag_name"))` 有效的条目，候选集为空时显式抛 `ValueError("no Android release found")`，非空时按 `(ota.version(ver), is_prefixed)` 数值元组严格比较取最大值（确保 `1.10.0 > 1.9.0`、同版本号 `android-v* > v*`），彻底移除 `api("releases/latest")` 调用；
  - `metadata(tag, *, published_sha=None)`：调用 `parse_android_tag(tag)` 校验合法性（拒绝 `ios-v*` 等非 Android Tag）；`tag == "v" + BASELINE` 返回 `dict(version=BASELINE, code=161, tag=tag)`；对下载的 `release.json` 强校验 `ver == data["version"]` 且 `if "tag" in data and data["tag"] != tag: raise ValueError("release metadata mismatch")` 后再赋 `data["tag"] = tag`（禁止 `setdefault` 放过被篡改的 `"tag"`）；
  - `resolve_release_tag(data)`：供 `verify()`/`verify_ota()` 统一复用——提取 `tag = data.get("tag") or android_tag(data["version"])`，强校验 `parse_android_tag(tag)` 非空且 `ver == data["version"]`；
  - `publish()`：创建 `tag = android_tag(data["version"])`，在 `release.json` 写入 `"tag": tag`，草稿查询用 `api_pages("releases?per_page=100")` + `r.get("tag_name") == tag`，核验后执行 `gh release edit --draft=false`（保持 Android 现有展示行为直至未决提案获确认）；
  - `verify(data, sdk, url)` / `verify_ota(data, url)` / `check` / `health`：统一经 `resolve_release_tag(data)` 执行双态分流——历史 `v<semver>` 校验 `KiraStream-v<ver>.apk` 与 `ota.legacy_url(ver)`；新 `android-v<semver>` 校验 `KiraStream-android-v<ver>.apk` 与 `ota.download_url(ver)`。
- **`ota.py`（严格 Python 3.6 兼容，零外部依赖）**：
  - 保留 `LEGACY_URL = "https://github.com/red060324/kirastream/releases/tag/v"` 与 `legacy_url(ver)`（校验 `version(ver)` 后拼接）供过渡期只读核验；
  - 新增 `download_url(ver)`：先调 `version(ver)` 校验合法 SemVer（拒绝注入字符与非法版本），返回 `"https://github.com/red060324/kirastream/releases/download/android-v{0}/KiraStream-android-v{0}.apk".format(ver)`；
  - `render()` 与 ECS 端健康自检（`L88`）统一调用 `download_url(new)`，保留原文件锁 `/var/lock/kirastream-ota.lock`、原子替换与失败回滚机制；严禁使用任何 Python 3.7+ 语法或库参数（`from __future__ import annotations`、`text=`、`capture_output=`、`.removeprefix`/`.removesuffix`、海象符等）。
- **`delivery_controller.py` & `android_preview.py`**：
  - `delivery_controller.py#L41,L167,L170,L174`、`android_preview.py#L65` 与 `release.py#L190` 统一改调 `release.android_tag(...)`。
- **`AppUpdater.kt`（构造函数 + L81 + L127 + L145）**：
  - 构造函数新增带默认值的 `private val currentVersion: String = BuildConfig.VERSION_NAME`（生产无参调用零变更，单测固定传入 `"1.5.11"` 彻底杜绝 `release-android.yml` 注入 `-PKIRASTREAM_VERSION_NAME=1.8.1` 时单测失败）；
  - 新增统一纯函数 `normalizeVersion(raw: String): String = raw.trim().removePrefix("android-v").removePrefix("v").trim()`，在 `checkForUpdates()`、`isNewerVersion()`、`deriveDirectApkUrl()`、`deriveReleasePageUrl()` 四处统一调用（彻底消除 `isNewerVersion("2.0.0", "android-v1.8.1")` 丢弃 `"v1"` 误判为 `true` 的缺陷）；
  - 新增纯函数 `deriveReleasePageUrl(latestVersion: String, releaseUrl: String): String`：锚定正则 `https://github\.com/red060324/kirastream/releases/(?:download|tag)/([^/?#]+)` 提取 Tag（自动截断 `?query`/`#fragment`）拼 `https://github.com/red060324/kirastream/releases/tag/$tag`，否则回退 `https://github.com/red060324/kirastream/releases/tag/android-v${normalizeVersion(latestVersion)}`；
  - 第 81 行改为 `val releasePage = deriveReleasePageUrl(latest, rawUrl)`；第 145 行兜底切为 `https://github.com/red060324/kirastream/releases/download/android-v$cleanVer/KiraStream-android-v$cleanVer.apk`。
- **`android_notes.py`**：
  - 在 `apps/android/` 分支最前面显式放行非 Android APK 子模块前缀 `("shared-ios/", "desktop-macos/", "desktop-windows/", "desktop-shared/")` -> `other = True`；
  - 在 `source` 非 Android 源集前缀追加 `"macos"`, `"apple"`, `"wasmJs"`, `"native"` -> `other = True`；
  - 保持根配置 `settings.gradle.kts`、`build.gradle.kts`、`gradle/`、`buildSrc/`、`gradle.properties` 等继续命中 `client = True`，未知子模块/源集继续抛 `ValueError`。

### 2. 公共离线预检模块 `.agents/scripts/platform_release.py` 与四条新端工作流
- **公共辅助脚本 `.agents/scripts/platform_release.py`**（纯标准库，全本地离线单测，经 `Makefile` 纳入 `make test-lifecycle`）：
  - `validate_semver(version)`：复用 `ota.version` 严格校验 `X.Y.Z`；`validate_build_number(value)` 校验严格正整数（`>= 1`，拒绝 `0`/负数/非数字）；
  - `format_tag(platform, version)`：仅允许白名单平台 `{"ios", "macos", "windows", "web"}`，生成 `<platform>-v<version>`；
  - `check_main_head(ref, sha, repo)`：校验 `ref == "refs/heads/main"` 且 `sha == 远端 commits/main`（拒绝非 `main` 及过期主干）；
  - `check_tag_available(repo, tag)`：直接通过 `gh api repos/{repo}/git/ref/tags/{tag}` 核验远端 Tag 精确唯一性（HTTP 404 且响应含 `Not Found` 视为可用；HTTP 200 视为已存在冲突拒绝；403/500/网络异常一律 fail-closed 报错；不依赖本地 `.git` 目录，可在无 checkout 的 `publish-release` 作业中安全执行，且 `ios-v1.0.0-rc1` 绝不误杀 `ios-v1.0.0`）；
  - `check_protected_environment(repo, env_name)`：对齐 `delivery_check.py#L43-L48` 安全底线，fail-closed——① 调 `gh api repos/{repo}/environments/{env_name}`，要求退出码 0 且 `deployment_branch_policy.custom_branch_policies is True`；② 继调 `gh api repos/{repo}/environments/{env_name}/deployment-branch-policies`，严格断言 `[(p["name"], p.get("type")) for p in policies] == [("main", "branch")]`（404/403/500/`null`/空策略/非 `main` 分支或 tag 策略一律拒绝，彻底防止裸环境创建或弱保护绕过）；
  - `check_target_readiness(platform, repo_root)`：
    - `ios`：校验 `apps/ios/project.yml` 与 `apps/android/shared-ios/build.gradle.kts` 均存在；
    - `macos`：校验 `apps/android/desktop-macos/build.gradle.kts` 存在，缺失时明确提示等待 macOS Compose Desktop 模块（如 PR #69）合入 `main`；
    - `windows`：按已确认 KMP/CMP 路线（`I-13`/`U-7`），校验 `apps/android/desktop-windows/build.gradle.kts` 存在，缺失时明确提示等待 Windows Compose Desktop 模块（`desktop-windows`）合入 `main`；
    - `web`：校验 `apps/web/package.json` 存在且解析 JSON 后含非空 `scripts.build`，缺失时明确提示 `apps/web` 尚处于占位阶段；
  - `write_sha256(artifact_path)` / `verify_sha256(artifact_path, expected_digest=None)`：跨平台读写 `<sha256>  <os.path.basename(artifact_path)>\n`（纯 basename 兼容用户端 `sha256sum -c`）并在 `publish-release` 同时核对 `.sha256` 文件与 `build-*` job output `sha256`；
  - `verify_ipa_plist(ipa_path, expected_version, expected_build_number)`：使用纯标准库 `zipfile` + `plistlib.loads()`（兼容 Binary Plist `bplist00` 与 XML Plist）校验 `.ipa` 内 `Payload/KiraStreamIOS.app/Info.plist` 的 `CFBundleShortVersionString` 与 `CFBundleVersion`；
  - `publish_github_release(tag, sha, title, notes_file, *assets)`：统一以 `gh release create <tag> --target <sha> --latest=false --title <title> --notes-file <notes_file> <assets...>` 发布。
- **四条独立解耦工作流（全部顶层 `permissions: { contents: read }`、零 `secrets: inherit`、`workflow_dispatch` 输入严格类型 `mode: choice` / `publish_release: boolean` / `version: string` / `build_number: string`、所有用户输入经 `env:` 传递绝不直接插值进 `run:`、合理 `timeout-minutes`（`preflight`: 10、`build-*`: 45、`publish-release`: 15、受保护占位: 15）、统一三段作业分离）**：
  1. `.github/workflows/release-ios.yml`（`concurrency: kirastream-ios-release`）：
     - `preflight`（`ubuntu-latest`，无 `environment`，`permissions: { contents: read, actions: read }`，`timeout-minutes: 10`）：校验 `version`/`build_number`/`mode`（`unsigned-ipa` / `testflight`）/target readiness；`publish_release=true` 或 `mode=testflight` 时强校验 `check_main_head` 与 `check_tag_available`；`mode=testflight` 时额外执行 `check_protected_environment(repo, "ios-production")`；
     - `build-unsigned-ipa`（`needs: preflight`，`if: needs.preflight.outputs.mode == 'unsigned-ipa'`，`macos-15`，无 `environment`，继承 `contents: read`，`timeout-minutes: 45`）：固定 `actions/setup-java@v4`（JDK 17）+ `gradle/actions/setup-gradle@v4`（`gradle-version: "8.10.2"`）+ `brew install xcodegen`，编译 `:shared-ios:assembleKiraStreamKitXCFramework`、`xcodegen generate`、`xcodebuild archive -project KiraStreamIOS.xcodeproj -scheme KiraStreamIOS -destination 'generic/platform=iOS' -archivePath "$RUNNER_TEMP/KiraStreamIOS.xcarchive" CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" MARKETING_VERSION="$VERSION" CURRENT_PROJECT_VERSION="$BUILD_NUMBER"`，在 `$RUNNER_TEMP/ipa-stage` 以相对路径 `Payload/KiraStreamIOS.app` 执行 `zip -ry` 生成 `KiraStream-ios-v${VERSION}-unsigned.ipa`、调 `platform_release.py` 生成 `.sha256` 与 `verify_ipa_plist`，通过 `GITHUB_OUTPUT` 导出 `artifact_name` 与 `sha256` 并上传 Actions Artifact；
     - `publish-release`（`needs: [preflight, build-unsigned-ipa]`，`if: needs.preflight.outputs.publish_release == 'true' && github.ref == 'refs/heads/main'`，`ubuntu-latest`，`permissions: { contents: write }`，`timeout-minutes: 15`）：先二次复检 `check_main_head` 与 `check_tag_available`（防构建期间 TOCTOU 竞态），下载 Artifact 经 `verify_sha256` 同时核对 `.sha256` 文件与 `needs.build-unsigned-ipa.outputs.sha256`，再调用 `publish_github_release(..., --latest=false)`；
     - `publish-testflight`（`needs: preflight`，`if: needs.preflight.outputs.allow_protected == 'true' && needs.preflight.outputs.mode == 'testflight' && github.ref == 'refs/heads/main'`，`environment: ios-production`，`macos-15`，`timeout-minutes: 15`）：核查 Apple 凭据存在性后，以**非零退出码**明确提示“受保护环境与凭据预检占位；真实签名上传 TestFlight 需后续专项实测接入，禁止假绿灯退出”。
  2. `.github/workflows/release-macos.yml`（`concurrency: kirastream-macos-release`）：
     - 同三段结构：`preflight`（`permissions: { contents: read, actions: read }`）-> `build-unsigned-dmg`（`macos-15`，固定 JDK 17 + Gradle `8.10.2`，运行 `gradle :desktop-macos:packageDmg "-PKIRASTREAM_VERSION_NAME=$VERSION" --no-daemon`，断言恰好产出 1 个非空 `.dmg` 重命名为 `KiraStream-macos-v${VERSION}-arm64.dmg` + `.sha256`，输出 `artifact_name`/`sha256` 并上传 Artifact）-> `publish-release`（双重 `refs/heads/main` 守卫 + TOCTOU 二次复检 + 摘要交叉核验 + `--latest=false`）；`publish-notarized-dmg`（`environment: macos-production` + 双重 `refs/heads/main` 守卫）同为 fail-closed 非零预检占位。
  3. `.github/workflows/release-windows.yml`（`concurrency: kirastream-windows-release`）：
     - 同三段结构，与 `release-macos.yml` 彻底物理独立；`windows-latest` 作业显式声明 `defaults.run.shell: bash` 与 `actions/setup-python@v5`（跨平台统一走 `platform_release.py`）；`preflight`（`permissions: { contents: read, actions: read }`）校验 `apps/android/desktop-windows/build.gradle.kts` 就绪度；`build-unsigned-msi`（`windows-latest`，固定 JDK 17 + Gradle `8.10.2`，运行 `gradle :desktop-windows:packageMsi "-PKIRASTREAM_VERSION_NAME=$VERSION" --no-daemon`，断言恰好产出 1 个非空 `.msi` 重命名为 `KiraStream-windows-v${VERSION}-x64.msi` + `.sha256`，输出 `artifact_name`/`sha256` 上传 Artifact）-> `publish-release`（双重 `refs/heads/main` 守卫 + TOCTOU 二次复检 + 摘要交叉核验 + `--latest=false`）；`publish-signed`（`environment: windows-production` + 双重 `refs/heads/main` 守卫）同为 fail-closed 非零预检占位。
  4. `.github/workflows/release-web.yml`（`concurrency: kirastream-web-release`）：
     - 同三段结构：`preflight`（`permissions: { contents: read, actions: read }`）校验 `apps/web/package.json`（含 `scripts.build`）；就绪后 `build-web-package`（`ubuntu-latest`，固定 `actions/setup-node@v4` Node 22，执行构建并断言 `apps/web/dist` 存在且非空，打 `KiraStream-web-v${VERSION}.tar.gz` + `.sha256`、输出 `artifact_name`/`sha256` 上传 Artifact）-> `publish-release`（双重 `refs/heads/main` 守卫 + TOCTOU 二次复检 + 摘要交叉核验 + `--latest=false`）；`deploy-web`（`environment: web-production` + 双重 `refs/heads/main` 守卫）同为 fail-closed 非零预检占位。
- **`apps/ios/project.yml`（4 行参数化）**：
  - 在 `settings.base` 新增 `MARKETING_VERSION: "1.7.0"`、`CURRENT_PROJECT_VERSION: "1"`；
  - 将 `targets.KiraStreamIOS.info.properties`（`#L31-L32`）中 `CFBundleShortVersionString` 与 `CFBundleVersion` 改为 `"$(MARKETING_VERSION)"` 与 `"$(CURRENT_PROJECT_VERSION)"`。

### 3. 实施顺序（Contract -> Core/Script -> Workflow -> Client/Docs -> Regression）
1. 离线契约与红灯测试前置：先在旧实现复现 `android_notes`/`release`/`ota`/`AppUpdater` 原缺陷，编写 `.agents/scripts/test_platform_release.py`（纳入 `Makefile` `test-lifecycle`）并扩充 `test_delivery*.py`/`test_lifecycle.py`；
2. 改造 `.agents/scripts/{ota.py,release.py,delivery_controller.py,android_preview.py,android_notes.py}` 并新增 `.agents/scripts/platform_release.py`；
3. 更新 `apps/android/app/.../AppUpdater.kt` + `AppUpdaterTest.kt` 与 `apps/ios/project.yml`；
4. 新增 `.github/workflows/release-{ios,macos,windows,web}.yml`；
5. 编写 `docs/guidance/multi-platform-release.md` 并更新 `docs/guidance/production-deploy.md`、`docs/guidance/push-delivery.md` 索引；
6. 合入前完成全量本地与 PR 云端 `ci.yml`（含 `ios-gate` 与带 `-PKIRASTREAM_VERSION_NAME=1.8.1` 的 `:app:testDebugUnitTest`）验证并写 `report.md`；合入 `main` 后立即执行 `[FOLLOW_UP]` `release-ios.yml` 首次 `macos-15` 真机归档实跑验证。

## 约束与清理

- **跨端契约与零副作用**：本次**零改动** `services/api/`、`docs/api/openapi.yaml`、`packages/shared-types/`、`deploy/docker-compose.ecs.yml`、`.github/workflows/deploy-backend.yml`、SQL/Room Schema、Redis Key 与 Electron IPC。
- **权限最小化、防注入、防 TOCTOU 与防裸环境**：所有新工作流顶层 `permissions: { contents: read }`；`preflight` 仅额外授予 `actions: read` 且无 `environment:`；`build-*` 仅继承 `contents: read`；`publish-release` 仅在 `publish_release=true` 且双重守卫 `refs/heads/main` 时获取 `contents: write`，并二次复检主干与 Tag 唯一性及交叉核验 `sha256`；零 `secrets: inherit`；用户输入统一经 `env:` 传入，严禁 `${{ inputs.* }}` 出现在 `run:` 内；受保护占位作业始终非零退出绝不假绿灯；每段作业配置明确 `timeout-minutes`。
- **临时文件与秘密清理**：`ota.py` 沿用 `tempfile` 原子替换 + `/var/lock/kirastream-ota.lock`；`release-ios.yml` 临时归档与 `Payload/` 留在 `$RUNNER_TEMP` 随 Runner 销毁。
- **合规红线**：无 `test-only` 分支、无硬编码秘密或源站、不改写任何历史 Tag。

## 风险与回退

1. **故障可观测性**：
   - Android 迁移：离线 `make test-lifecycle`（覆盖过渡态 `v1.8.0` 与新态 `android-v1.8.1` 双态 + 两轮连续发版）+ 带 `-PKIRASTREAM_VERSION_NAME=1.8.1` 的 `:app:testDebugUnitTest` + 合入后立即运行 `make release-check`（针对线上 `v1.8.0`）验证；
   - iOS 未签名 `.ipa`（`R-4` 剩余实测项）：合入前通过 PR `ios-gate` 验证 `project.yml` 参数化零回归；合入 `main` 后立即执行 `[FOLLOW_UP] T-8`（`V-8.b`）触发 `release-ios.yml`（`publish_release=false`）在 `macos-15` 实测真机 `generic/platform=iOS` 归档与 `.ipa` `Info.plist` 内容。
2. **停止与回退**：
   - 若过渡期或首个 `android-v*` 发版出现异常，历史 `v1.5.11`–`v1.8.0` Tag 与线上 `/etc/kirastream.env` 均未篡改，且 `ota.py` 具备自动原子回滚，直接 `git revert` 本次合并 PR 即可完整恢复原 `v*` 流程，零数据损失；
   - 新端工作流均为 `workflow_dispatch` 手动触发且独立 `concurrency`，发现问题停止触发或 revert 单文件即可，对 Android 发版与 Go 后端零影响。
3. **跨 PR 衔接说明**：
   - 本 PR 改动 `AppUpdater.kt` 与控制面脚本，按 `android_notes.py` 属于 `mixed`，下次正式发 Android 版本时需在更新说明中按规范附带一条 `[Android <合并SHA>] 更新客户端更新检查对新版发布标签的跳转支持`；
   - PR #69 合入后，须在 `apps/android/desktop-macos/build.gradle.kts#L206` 补一行读取 `-PKIRASTREAM_VERSION_NAME` 方可让 `release-macos.yml` 注入的版本号生效；
   - iOS 两处 Swift 运行时字面量（`SharedMemoryImageCache.swift#L93` 与 `KiraIOSContainer.swift#L129`）保持 `"1.7.0"`，留待后续 iOS 业务迭代改为读取 `Bundle.main`。
