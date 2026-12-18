# 分支收尾、Android 版本与发布自动化

- **Tier**: Full
- **Branch**: chore/release-lifecycle
- **Status**: IMPLEMENTED
- **Supersedes**: None

把现有 CI、ECS 健康检查和 Release 串联起来。保留 PR 评审。当前 PR 使用 release:skip，不发布新 APK。合并带明确发布标签的 PR 表示接受对应的发版计划，Agent 在合并前需核对用户授权的版本。

- AC-1 分支检查区分祖先、Squash、开放 PR、未合入和工作树占用。默认预览，清理仅处理明确指定且已证实合入的分支。拒绝主干、脏工作树、变动的分支或无法确认的候选，刷新失效引用。
- AC-2 PR 支持 release:patch、release:minor、release:major、release:skip。没有标签默认跳过，冲突报错。基于最近正式版推导版本号，versionCode 单调递增，PR 展示预期版本。后端独立版本。
- AC-3 仅授权的发布在主干 CI 和适用的 ECS 部署通过后运行。锁定提交，序列化发版，先验证正式签名、包名、版本、生产地址及 SHA-256，再创建标签并发布。禁止未签名兜底或旧任务回滚版本。支持同一提交重试。
- AC-4 从 PR 用户更新说明生成 GitHub Release 和应用内文案，覆盖合并后等待发布的改动。校验公开附件、线上健康和 OTA 的版本与链接。失败须可见，禁止报告虚假成功。
- AC-5 更新 AGENTS、Skill、非阻塞 Hook、Make 入口和 PR 模板。明确远端任务与本地收尾边界，Hook 不删除分支、不发版。

不改用户业务功能、全局 Hook、分支保护或密钥。无真实版本授权时只演练，不创建试验性公开标签。
