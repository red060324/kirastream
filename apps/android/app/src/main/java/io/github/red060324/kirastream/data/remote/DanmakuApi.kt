package io.github.red060324.kirastream.data.remote

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

interface DanmakuApi {
    @GET("api/v1/danmaku/{episodeId}")
    suspend fun getBucket(
        @Path("episodeId") episodeId: Long,
        @Query("bucket") bucket: Int,
        @Query("dandanEpisodeId") dandanEpisodeId: Long? = null,
    ): DanmakuBucketResponseDto

    @GET("api/v1/danmaku/{episodeId}")
    suspend fun getAllEpisodeDanmakus(
        @Path("episodeId") episodeId: Long,
        @Query("all") all: Boolean = true,
        @Query("dandanEpisodeId") dandanEpisodeId: Long? = null,
    ): DanmakuBucketResponseDto

    @GET("api/v1/danmaku-sources/search")
    suspend fun searchExternalDanmakuAnimes(
        @Query("q") query: String,
    ): ExternalDanmakuSearchResponseDto

    @POST("api/v1/danmaku/{episodeId}")
    suspend fun sendDanmaku(
        @Path("episodeId") episodeId: Long,
        @Body body: SendDanmakuRequestDto,
    ): DanmakuItemDto

    @GET("api/v1/danmaku/{episodeId}/heatmap")
    suspend fun getHeatmap(
        @Path("episodeId") episodeId: Long,
        @Query("durationSec") durationSec: Int = 1440,
    ): DanmakuHeatmapResponseDto

    companion object {
        fun create(baseUrl: String): DanmakuApi {
            val json = Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            return Retrofit.Builder()
                .baseUrl(normalizedBase)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(DanmakuApi::class.java)
        }
    }
}
