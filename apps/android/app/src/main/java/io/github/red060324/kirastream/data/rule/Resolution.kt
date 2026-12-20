package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.CancellationException

sealed class CandidateResult(val message: String) {
    data class Found(val media: SniffedMediaStream) : CandidateResult("已取得候选地址，等待媒体加载")
    data object Missing : CandidateResult("未取得视频地址")
    data object TimedOut : CandidateResult("等待视频地址超时")
    data object PageFailure : CandidateResult("视频页面加载失败")
}

internal data class SearchResult(
    val keyword: String,
    val hits: List<RuleSearchHit>,
    val failure: Throwable?,
)

// A later empty result cannot erase an earlier error. Keep attempting
// existing aliases in order until one matches or this search is replaced.
internal suspend fun searchAliases(
    keywords: List<String>,
    isCurrent: () -> Boolean,
    search: suspend (String) -> Result<List<RuleSearchHit>>,
): SearchResult? {
    var failure: Throwable? = null
    var failedWord: String? = null
    for (word in keywords) {
        if (!isCurrent()) return null
        val response = search(word)
        if (!isCurrent()) return null
        val hits = response.getOrElse {
            if (it is CancellationException) throw it
            if (failure == null) {
                failure = it
                failedWord = word
            }
            emptyList()
        }
        if (hits.isNotEmpty()) return SearchResult(word, hits, failure)
    }
    return SearchResult(failedWord ?: keywords.first(), emptyList(), failure)
}
