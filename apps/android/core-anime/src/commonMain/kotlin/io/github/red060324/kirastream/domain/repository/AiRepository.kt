package io.github.red060324.kirastream.domain.repository

import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogResult

data class AiRecommendHit(
    val anime: AnimeSummary,
    val tags: List<String>,
    val summary: String,
    val score: Double,
    val matchedReasons: List<String>,
)

interface AiRepository {
    suspend fun recommend(query: String, topK: Int = 6): CatalogResult<List<AiRecommendHit>>
}
