# 全屏选集与换线的实施顺序

DRAFT，批准后按 [测试计划](test-plan.md) 独立实施和验收。

- [x] [PRE_MERGE] T-1 AC-1 用现有播放页固定基线对照和可失败的测试。只检查侧栏文字会漏掉一个反例。标题已换，底层仍按旧下标请求。用 B 在前面插入 SP，同时检查真实请求行、高亮和下一项。
- [x] [PRE_MERGE] T-2 AC-1 在横屏控栏接入右侧抽屉，复用已批准的换线判定和竖屏选集，保护层级返回与过期操作。
- [x] [PRE_MERGE] T-3 AC-1 逐项执行测试计划，交付横竖屏和受控中断证据，核实旧入口和回退。运行 Android 单测（含 FeatureTimingsTest）、设备测试、Debug 与 Release 构建和 make pre-merge。
