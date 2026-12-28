# 防误触锁屏的实施顺序

DRAFT，批准后按 [测试计划](test-plan.md) 独立实施和验收。

- [x] [PRE_MERGE] T-1 AC-1 用现有播放页固定基线对照和可失败的测试。反例是控栏虽已隐藏，左半屏仍能改变亮度，读屏仍能点击中央播放。直接核对亮度值与可访问节点，不能只看截图。
- [x] [PRE_MERGE] T-2 AC-1 在全屏控栏、外层手势和返回处理之间共享一个临时锁定状态，覆盖中断与可访问解锁。
- [ ] [PRE_MERGE] T-3 AC-1 逐项执行测试计划，交付横竖屏和受控中断证据，核实旧入口和回退。运行 Android 单测（含 FeatureTimingsTest）、设备测试、Debug 与 Release 构建和 make pre-merge。
