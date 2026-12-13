package io.github.red060324.kirastream.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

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
    @POST("api/v1/ai/recommend")
    suspend fun recommend(@Body body: AiRecommendRequestDto): AiRecommendResponseDto

    companion object {
        fun create(baseUrl: String): AiApi {
            val json = Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
            val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            return Retrofit.Builder()
                .baseUrl(normalizedBase)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(AiApi::class.java)
        }
    }
}
