# 2026-12-21 本地日期，red060324/kirastream，只读采样

以下是字段摘录，可在有仓库读取权限的 gh 环境重放。配置会变，应用前重新读取。

- gh api repos/red060324/kirastream 得 public、个人名下，当前调用者 admin，allow_merge_commit 与 delete_branch_on_merge 为 true，allow_auto_merge 为 false。
- branches/main 返回 protected=false，提交 f56375bccd10380cb41c6591fe2a1e1f8797d87f。rulesets 及 rules/branches/main 查询未列出规则。actions/permissions/workflow 返回 default_workflow_permissions=read、can_approve_pull_request_reviews=false。
- pulls/42 已合并，release:patch，合并 SHA 同上。actions/runs?head_sha=71ce640a10a0d18c980434e135f98f21f2ee4a7d 返回 50662246096 和 50662260111，均为 pull_request、success。一项在加标签前产生，后一项日志含 patch 1.5.13 / 163。两次绿灯不能任选一次。
- 主干 [50662797882](https://github.com/red060324/kirastream/actions/runs/50662797882) 为 push，公开包验证、OTA、健康通过。上轮 gh release view 返回 v1.5.13、三附件 uploaded，生产版本接口同版。本轮没有重新发布。
- 在上面主干运行 make test-lifecycle，15 tests OK。检查 test_lifecycle.py 的标签、跳过、过时主干、签名、发布恢复和 OTA 还原用例，均未从新分支 push 开始。
