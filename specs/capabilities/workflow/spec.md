# 需求调查与审批

基线 96e0a7f。依据 kirastream-spec-flow 和 test_spec_flow.py。原检查只核对 Full 的摘要与关键词，无法判断证据有效性。

### workflow.review
Full 需独立审阅，草稿交给用户后停止。仅自审时只能讨论。普通 Lite 允许作者复核。
- 保留 | 只读咨询或追问 | 收到问题 | 只解释，不更改文件或审批状态
- 保留 | 普通 Lite | 交稿 | 作者自审反例后用普通消息提交草稿并停下
