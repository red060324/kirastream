package io.github.red060324.kirastream.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

@Serializable
data class WatchProgressDto(
    val profileId: String = "default",
    val episodeId: Long = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val deviceName: String = "",
    val version: Long = 0,
)

@Serializable
data class WatchHistoryResponseDto(
    val profileId: String = "default",
    val items: List<WatchProgressDto> = emptyList(),
)

@Serializable
data class UpsertProgressRequestDto(
    val profileId: String = "default",
    val positionMs: Long,
    val durationMs: Long,
    val deviceName: String,
    val expectedVersion: Long,
)

interface SyncApi {
    @GET("api/v1/sync/progress/{episodeId}")
    suspend fun getProgress(
        @Path("episodeId") episodeId: Long,
        @Query("profileId") profileId: String = "default",
    ): WatchProgressDto

    @PUT("api/v1/sync/progress/{episodeId}")
    suspend fun upsertProgress(
        @Path("episodeId") episodeId: Long,
        @Body body: UpsertProgressRequestDto,
    ): WatchProgressDto

    @GET("api/v1/sync/history")
    suspend fun getHistory(
        @Query("profileId") profileId: String = "default",
        @Query("limit") limit: Int = 30,
    ): WatchHistoryResponseDto

    companion object {
        fun create(baseUrl: String): SyncApi {
            val json = Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
            val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            return Retrofit.Builder()
                .baseUrl(normalizedBase)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(SyncApi::class.java)
        }
    }
}
