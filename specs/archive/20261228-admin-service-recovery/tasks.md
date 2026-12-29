# Admin 恢复单元

- [x] [PRE_MERGE] T-1 AC-1 按独立核准版复查主干、真实 Compose 项目、API 与鉴权边界、共享写者及冲突任务，准备原件、镜像和可信资源清单。
- [x] [PRE_MERGE] T-2 AC-1 补人工单点恢复步骤和拒绝清单，明确构建时地址、临时覆盖的有效范围、无构建与无依赖重建、条件复原及停用。
- [x] [PRE_MERGE] T-3 AC-1 在获准隔离主机演练锁内比对、单服务切换和复原，从外部入口核验资源，按实际鉴权分别验证浏览器及受限端只读访问。
- [x] [PRE_MERGE] T-4 AC-1 重放错误目标、依赖变化、旧缓存、断线、重复通知、撤权与并发接管，核对其他服务、业务数据和资源清理。
- [x] [PRE_MERGE] T-5 AC-1 运行 make test-agent-check test-lifecycle、make test-delivery、make test-quick、make pre-merge、相关工作流 actionlint 和 npm --workspace=@kirastream/admin run build，核对后台类型与测试结果。
- [x] [PRE_MERGE] T-6 AC-1 复查 make spec-check、make spec-diff、make spec-review-check，按同版摘要在 report.md 逐项记录实测及五项门禁。缺必测项保持 BLOCKED，单独验收后预览归档。
