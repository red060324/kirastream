package io.github.red060324.kirastream.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class AiRecommendRequestDto(
    val query: String,
    val topK: Int = 6,
)

@Serializable
data class AiRecommendHitDto(
    val anime: AnimeSummaryDto,
    val tags: List<String> = emptyList(),
    val summary: String = "",
    val score: Double = 0.0,
    val matchedReasons: List<String> = emptyList(),
)

@Serializable
data class AiRecommendResponseDto(
    val query: String = "",
    val mode: String = "local-hybrid",
    val items: List<AiRecommendHitDto> = emptyList(),
)

interface AiApi {
    suspend fun recommend(body: AiRecommendRequestDto): AiRecommendResponseDto

    companion object {
        fun create(baseUrl: String, client: HttpClient = createSharedApiHttpClient()): AiApi {
            val normalizedBase = baseUrl.trimEnd('/')
            return KtorAiApi(normalizedBase, client)
        }
    }
}

internal class KtorAiApi(
    private val baseUrl: String,
    private val client: HttpClient,
) : AiApi {
    override suspend fun recommend(body: AiRecommendRequestDto): AiRecommendResponseDto =
        client.post("$baseUrl/api/v1/ai/recommend") {
            timeout {
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 15_000L
                requestTimeoutMillis = 15_000L
            }
            contentType(ContentType.Application.Json)
            setBody(KtorApiJson.encodeToString(body))
        }.decodeBodyOrThrow()
}
