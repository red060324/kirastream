# API 单服务恢复

- [x] [PRE_MERGE] T-1 AC-1 核准本稿后复查主干、实际主机配置与部署、OTA、队列写者，明确独立许可、互斥和可接受的数据范围。
- [x] [PRE_MERGE] T-2 AC-1 补单服务恢复指引及拒绝用例，核两版镜像与配置、启动和退出副作用、客户端兼容性及两阶段中断处置。
- [x] [PRE_MERGE] T-3 AC-1 在获准隔离副本演练定向切换、常规配置重建、旧客户端和存储回读，审计其他服务及卷，排除仅健康成功的假阳性。
- [x] [PRE_MERGE] T-4 AC-1 演练配置中断、部署与 OTA 并发、权限撤销、失联、外改与条件复原，核实清理和晚到结果的归属。
- [x] [PRE_MERGE] T-5 AC-1 运行 make test-agent-check test-lifecycle、make test-delivery、make test-quick、make pre-merge 及相关工作流 actionlint，核实 Go 竞态与真实 PG、Redis 演练结果。
- [x] [PRE_MERGE] T-6 AC-1 复核 make spec-check、make spec-diff 与 make spec-review-check，按本版摘要写 report.md 逐项实测和五项门禁。缺必测证据保持 BLOCKED，通过后独立预览归档。
