# 实施顺序

- [x] [PRE_MERGE] T-1 AC-1 在临时仓固定主干、真实普通与压缩合并、空闲与被占用分支，复现祖先误判。
- [x] [PRE_MERGE] T-2 AC-1 实现统一入口、证明核验、切换和并发保护，验证错误降级和重复执行。
- [x] [PRE_MERGE] T-3 AC-2 同步开发规范、Skill、Make 入口和 Hook 消息，核查问答和无 Hook 路径。
- [x] [PRE_MERGE] T-4 AC-1 AC-2 回放所有场景，运行 test-agent-check、test-lifecycle、test-quick、pre-merge，记录前后引用、退出码和异常路径。
