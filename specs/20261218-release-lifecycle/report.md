# 工程自动化验收

|检查|本地证据|状态|
|---|---|---|
|范围|本目录 Full Spec，自动化 PR 选择 release:skip|PASS|
|任务|AC-1 至 AC-5 开发和本地验证完成|PASS|
|追踪|分支、版本、签名、重试及回滚见下|PASS|
|资源与合规|make compliance-scan；临时目录隔离，签名文件随构建步骤清理，Hook 只读|PASS|
|验证|make test-quick、make pre-merge、actionlint、Android JVM 和双构建|PASS|

- AC-1 在隔离仓库验证祖先、Squash、开放 PR、移动引用、干净与脏工作树。已核对历史分支，清理前另存可恢复备份。
- AC-2 用模拟 PR 和真实基线预览 v1.5.12 / 162；本地 APK 的 aapt 信息与预览一致。无公开标签写入。
- AC-3 开发证书被拒绝，v1.5.11 正式证书通过。验证旧任务保护、同提交恢复和跳过策略。
- AC-4 从公开地址下载 v1.5.11，make release-check 校验签名、SHA-256、版本、生产地址和 OTA 均通过。模拟重启失败恢复原配置。
- AC-5 make test-agent-check 14 项、make test-lifecycle 14 项通过。检查了 Hook 的发版提示和无弹窗行为。

本次不触发新正式发布。真实新版本的签名构建、草稿转公开、ECS 写入和回滚待下次明确授权的发布验证。GitHub CI 与合入后结果以对应运行记录为准。
