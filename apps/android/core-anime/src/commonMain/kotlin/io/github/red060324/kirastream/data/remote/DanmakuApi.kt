package io.github.red060324.kirastream.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.encodeToString

interface DanmakuApi {
    suspend fun getBucket(
        episodeId: Long,
        bucket: Int,
        dandanEpisodeId: Long? = null,
    ): DanmakuBucketResponseDto

    suspend fun getAllEpisodeDanmakus(
        episodeId: Long,
        all: Boolean = true,
        dandanEpisodeId: Long? = null,
    ): DanmakuBucketResponseDto

    suspend fun searchExternalDanmakuAnimes(
        query: String,
    ): ExternalDanmakuSearchResponseDto

    suspend fun sendDanmaku(
        episodeId: Long,
        body: SendDanmakuRequestDto,
    ): DanmakuItemDto

    suspend fun getHeatmap(
        episodeId: Long,
        durationSec: Int = 1440,
    ): DanmakuHeatmapResponseDto

    companion object {
        fun create(baseUrl: String, client: HttpClient = createSharedApiHttpClient()): DanmakuApi {
            val normalizedBase = baseUrl.trimEnd('/')
            return KtorDanmakuApi(normalizedBase, client)
        }
    }
}

internal class KtorDanmakuApi(
    private val baseUrl: String,
    private val client: HttpClient,
) : DanmakuApi {
    override suspend fun getBucket(
        episodeId: Long,
        bucket: Int,
        dandanEpisodeId: Long?,
    ): DanmakuBucketResponseDto = client.get("$baseUrl/api/v1/danmaku/$episodeId") {
        timeout {
            connectTimeoutMillis = 10_000L
            socketTimeoutMillis = 10_000L
            requestTimeoutMillis = 10_000L
        }
        parameter("bucket", bucket)
        if (dandanEpisodeId != null) parameter("dandanEpisodeId", dandanEpisodeId)
    }.decodeBodyOrThrow()

    override suspend fun getAllEpisodeDanmakus(
        episodeId: Long,
        all: Boolean,
        dandanEpisodeId: Long?,
    ): DanmakuBucketResponseDto = client.get("$baseUrl/api/v1/danmaku/$episodeId") {
        timeout {
            connectTimeoutMillis = 10_000L
            socketTimeoutMillis = 10_000L
            requestTimeoutMillis = 10_000L
        }
        parameter("all", all)
        if (dandanEpisodeId != null) parameter("dandanEpisodeId", dandanEpisodeId)
    }.decodeBodyOrThrow()

    override suspend fun searchExternalDanmakuAnimes(query: String): ExternalDanmakuSearchResponseDto =
        client.get("$baseUrl/api/v1/danmaku-sources/search") {
            timeout {
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 10_000L
                requestTimeoutMillis = 10_000L
            }
            parameter("q", query)
        }.decodeBodyOrThrow()

    override suspend fun sendDanmaku(episodeId: Long, body: SendDanmakuRequestDto): DanmakuItemDto =
        client.post("$baseUrl/api/v1/danmaku/$episodeId") {
            timeout {
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 10_000L
                requestTimeoutMillis = 10_000L
            }
            contentType(ContentType.Application.Json)
            setBody(KtorApiJson.encodeToString(body))
        }.decodeBodyOrThrow()

    override suspend fun getHeatmap(episodeId: Long, durationSec: Int): DanmakuHeatmapResponseDto =
        client.get("$baseUrl/api/v1/danmaku/$episodeId/heatmap") {
            timeout {
                connectTimeoutMillis = 10_000L
                socketTimeoutMillis = 10_000L
                requestTimeoutMillis = 10_000L
            }
            parameter("durationSec", durationSec)
        }.decodeBodyOrThrow()
}
