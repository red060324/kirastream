package io.github.red060324.kirastream.data.remote

import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

interface CatalogApi {
    @GET("api/v1/catalog/calendar")
    suspend fun getCalendar(
        @Query("year") year: Int? = null,
        @Query("season") season: Int? = null,
    ): CalendarResponseDto

    @GET("api/v1/catalog/popular")
    suspend fun getPopular(
        @Query("sort") sort: String = "heat",
        @Query("tag") tag: String = "",
        @Query("limit") limit: Int = 24,
        @Query("offset") offset: Int = 0,
    ): PopularResponseDto

    @GET("api/v1/catalog/animes/{bgmId}")
    suspend fun getAnimeDetail(@Path("bgmId") bgmId: Long): AnimeDetailResponseDto

    @GET("api/v1/catalog/search")
    suspend fun searchAnimes(
        @Query("q") query: String,
        @Query("limit") limit: Int = 20,
    ): SearchResponseDto

    companion object {
        fun create(baseUrl: String): CatalogApi {
            val json = Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
            }
            val okHttpClient = OkHttpClient.Builder()
                .eventListenerFactory { HttpTiming("目录") }
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build()

            val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
            return Retrofit.Builder()
                .baseUrl(normalizedBase)
                .client(okHttpClient)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(CatalogApi::class.java)
        }
    }
}
