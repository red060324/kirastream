package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.monotonicTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VerificationRequired : Exception("需要网站验证")

data class SearchResult(
    val keyword: String,
    val hits: List<RuleSearchHit>,
    val failure: Throwable?,
    val elapsedMs: Long? = null,
    val matched: Boolean = false,
    val evidence: List<RuleSearchHit> = hits,
)

// Keep response order for ties. Contradictory titles at a single address
// must never turn that address into an automatic work match.
fun rankedSearch(
    target: TitleTarget?,
    keyword: String,
    hits: List<RuleSearchHit>,
    failure: Throwable? = null,
): SearchResult {
    val ranked = hits.groupBy { it.detailUrl }.values.map { group ->
        val scores = group.map { (target?.rank(it.title) ?: 0) to it }
        val best = scores.minBy { it.first }
        if (best.first < 2 && scores.any { it.first == 3 }) 2 to best.second else best
    }.sortedBy { it.first }
    return SearchResult(
        keyword = keyword,
        hits = ranked.map { it.second },
        failure = failure,
        matched = ranked.firstOrNull()?.first?.let { it < 2 } == true,
        evidence = hits.toList(),
    )
}

suspend fun searchAliases(
    keywords: List<String>,
    isCurrent: () -> Boolean,
    clock: () -> Long = { monotonicTimeMillis() },
    target: TitleTarget? = null,
    previous: List<RuleSearchHit> = emptyList(),
    search: suspend (String) -> Result<List<RuleSearchHit>>,
): SearchResult? {
    val start = clock()
    val collected = previous.toMutableList()
    val candidates = keywords.distinct().take(3)
    val primaryKeyword = candidates.firstOrNull().orEmpty()
    var result: SearchResult? = null
    for (word in candidates) {
        if (!isCurrent()) return null
        val response = search(word)
        if (!isCurrent()) return null
        val failure = response.exceptionOrNull()
        if (failure is CancellationException) throw failure
        response.getOrNull()?.let { collected.addAll(it) }
        val next = if (target == null) rankedSearch(null, word, collected, failure)
        else withContext(Dispatchers.Default) { rankedSearch(target, word, collected, failure) }
        if (!isCurrent()) return null
        result = next
        if (failure != null || next.matched) break
    }
    val finalResult = result ?: return null
    val displayKeyword = if (finalResult.hits.isEmpty() && finalResult.failure == null && primaryKeyword.isNotBlank()) {
        primaryKeyword
    } else {
        finalResult.keyword
    }
    return finalResult.copy(
        keyword = displayKeyword,
        elapsedMs = if (finalResult.hits.isEmpty() || finalResult.failure != null) null else clock() - start,
    )
}
