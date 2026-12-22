package io.github.red060324.kirastream.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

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
    suspend fun getProgress(
        episodeId: Long,
        profileId: String = "default",
    ): WatchProgressDto

    suspend fun upsertProgress(
        episodeId: Long,
        body: UpsertProgressRequestDto,
    ): WatchProgressDto

    suspend fun getHistory(
        profileId: String = "default",
        limit: Int = 30,
    ): WatchHistoryResponseDto

    companion object {
        fun create(baseUrl: String, client: HttpClient = createSharedApiHttpClient()): SyncApi {
            val normalizedBase = baseUrl.trimEnd('/')
            return KtorSyncApi(normalizedBase, client)
        }
    }
}

internal class KtorSyncApi(
    private val baseUrl: String,
    private val client: HttpClient,
) : SyncApi {
    override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgressDto =
        client.get("$baseUrl/api/v1/sync/progress/$episodeId") {
            timeout {
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 8_000L
                requestTimeoutMillis = 8_000L
            }
            parameter("profileId", profileId)
        }.decodeBodyOrThrow()

    override suspend fun upsertProgress(episodeId: Long, body: UpsertProgressRequestDto): WatchProgressDto =
        client.put("$baseUrl/api/v1/sync/progress/$episodeId") {
            timeout {
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 8_000L
                requestTimeoutMillis = 8_000L
            }
            contentType(ContentType.Application.Json)
            setBody(KtorApiJson.encodeToString(body))
        }.decodeBodyOrThrow()

    override suspend fun getHistory(profileId: String, limit: Int): WatchHistoryResponseDto =
        client.get("$baseUrl/api/v1/sync/history") {
            timeout {
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 8_000L
                requestTimeoutMillis = 8_000L
            }
            parameter("profileId", profileId)
            parameter("limit", limit)
        }.decodeBodyOrThrow()
}
