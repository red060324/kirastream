# 长按临时倍速的实施顺序

DRAFT，批准后按 [测试计划](test-plan.md) 独立实施和验收。

- [x] [PRE_MERGE] T-1 AC-1 用现有播放页固定基线对照和可失败的测试。总是恢复 1× 在默认速度测试中也会通过。用 1.25× 起播，取消后主动选 1.5×，再送旧抬手，检查实际引擎、菜单与下一次装载。
- [x] [PRE_MERGE] T-2 AC-1 接入空白区域长按，隔离临时和用户速率，覆盖手势竞争、媒体请求及生命周期中断。
- [x] [PRE_MERGE] T-3 AC-1 逐项执行测试计划，交付横竖屏和受控中断证据，核实旧入口和回退。运行 Android 单测（含 FeatureTimingsTest）、设备测试、Debug 与 Release 构建和 make pre-merge。在 report.md 保留各项结果与五项门禁。
