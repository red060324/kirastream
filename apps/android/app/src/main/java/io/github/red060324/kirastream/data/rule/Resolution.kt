package io.github.red060324.kirastream.data.rule

import kotlinx.coroutines.CancellationException

internal data class SearchResult(
    val keyword: String,
    val hits: List<RuleSearchHit>,
    val failure: Throwable?,
    val elapsedMs: Long? = null,
)

// A later empty result cannot erase an earlier error. Keep attempting
// existing aliases in order until one matches or this search is replaced.
internal suspend fun searchAliases(
    keywords: List<String>,
    isCurrent: () -> Boolean,
    clock: () -> Long = { System.nanoTime() / 1_000_000L },
    search: suspend (String) -> Result<List<RuleSearchHit>>,
): SearchResult? {
    val start = clock()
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
        if (hits.isNotEmpty()) return SearchResult(word, hits, failure, clock() - start)
    }
    return SearchResult(failedWord ?: keywords.first(), emptyList(), failure)
}
