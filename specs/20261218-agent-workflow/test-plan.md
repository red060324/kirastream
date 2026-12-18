# 验证计划

|编号|操作与预期|
|---|---|
|AC-1|空 HOME 的临时克隆按 README 导航到 Skill，核对讨论、Fast、Lite、Full 和批准后的行为，无需本地个人 Skill。|
|AC-2|临时 Git 库模拟 main、仅 origin/main、基线缺失、分离 HEAD、未跟踪及提交的草稿、旧完成记录叠加新草稿、错误分支、未知状态、缺文件和完整批准记录。检查输出逐项指出下一步且 git status 不变。|
|AC-3|传入首轮、重复回调、坏 JSON、Fast Path 和下一项请求。检查 JSON 可解析、无拦截、草稿不静默，命令与 Hook 的判断一致。|
|AC-4|逐项比对 .github/workflows 下 CI、后端部署和 Android 发布触发条件。执行专项回归、make pre-merge 和差异检查。只改工具，免跑本地业务端媒体和设备测试，保留远端原有 CI。|

## 本地执行记录

- AC-1 在空白 HOME 下克隆 main 并应用本分支差异，检查 README、AGENTS.md 和流程 Skill 的相对链接，运行 make agent-check 识别当前批准记录及旧历史。
- AC-2、AC-3 执行 make test-agent-check，13 项通过。直接向 Hook 传入 JSON 验证输出，未验证特定客户端自动注入。
- AC-4 核对 ci.yml、deploy-backend.yml 和 release-android.yml。make test-quick、make pre-merge 和 git diff --cached --check 通过。远端门禁结果以 PR 最新提交为准。
