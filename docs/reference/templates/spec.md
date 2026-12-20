# 用户遇到的问题

Format: 2
Spec ID: TODO
Tier: TODO
Status: DRAFT
Branch: TODO
Base: TODO

<!-- 复杂 Lite 在头部加 Risk: elevated。Full 先完成 research.md。 -->

<!-- Lite 保留下方来源表，Full 只在 research.md 写来源。 -->
|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|TODO|TODO|

|范围 ID|类型|行为|依据|删除后果|更小替代|用户确认|
|---|---|---|---|---|---|---|
|I-1|USER|TODO|U-1|TODO|TODO|无|

<!-- 先检查 STAGE=scope，再补以下内容。 -->

## 现场与判断

TODO 描述谁在什么条件下看到了什么。给出版本、源码与失败输入，区分确认事实和假设，列出能推翻假设的实验。

## 产品结果

TODO 用户从哪里进入、执行什么、看到什么、怎样恢复，哪些旧行为保持。涉及交互时附关键状态示意或对照图。技术论证留在计划中。

## 改动边界与选择

TODO 目标、非目标、依赖。说明最小方案与舍弃的方案、异常和回退，列出待决产品项及影响。

|AC|操作|能力 ID|行为全文|范围 ID|
|---|---|---|---|---|
|AC-1|ADDED|domain.rule|TODO 完整行为|I-1|

|场景 ID|AC|类型|前提|触发|预期|
|---|---|---|---|---|---|
|S-1|AC-1|正常|TODO|TODO|TODO|
|S-2|AC-1|边界|TODO|TODO|TODO|
|S-3|AC-1|保留|TODO|TODO|TODO|

## 自审反例

TODO 什么错误实现能通过之前的测试，哪条新断言排除它。Full 另附独立复核。
