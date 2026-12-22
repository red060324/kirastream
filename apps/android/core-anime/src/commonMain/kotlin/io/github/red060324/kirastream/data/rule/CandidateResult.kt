package io.github.red060324.kirastream.data.rule

sealed class CandidateResult(val message: String) {
    data class Found(val media: SniffedMediaStream) : CandidateResult("已取得候选地址，等待媒体加载")
    data object Missing : CandidateResult("未取得视频地址")
    data object TimedOut : CandidateResult("等待视频地址超时")
    data object PageFailure : CandidateResult("视频页面加载失败")
}
