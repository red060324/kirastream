package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.core.RemoteHttpException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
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
data class WatchProgressSnapshotDto(
    val profileId: String? = null,
    val episodeId: Long? = null,
    val positionMs: Long? = null,
    val durationMs: Long? = null,
    val deviceName: String? = null,
    val version: Long? = null,
)

@Serializable
data class ProgressConflictResponseDto(
    val code: String? = null,
    val message: String? = null,
    val latest: WatchProgressSnapshotDto? = null,
)

sealed interface SyncProgressFetchResult {
    data class Found(val progress: WatchProgressSnapshotDto) : SyncProgressFetchResult
    data object NotFound : SyncProgressFetchResult
    data object Failure : SyncProgressFetchResult
}

sealed interface SyncUpsertRawResult {
    data class Saved(val progress: WatchProgressSnapshotDto) : SyncUpsertRawResult
    data class Conflict(val code: String?, val latest: WatchProgressSnapshotDto?) : SyncUpsertRawResult
    data object Failure : SyncUpsertRawResult
}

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

    suspend fun getProgressResult(
        episodeId: Long,
        profileId: String = "default",
    ): SyncProgressFetchResult = try {
        val dto = getProgress(episodeId, profileId)
        SyncProgressFetchResult.Found(
            WatchProgressSnapshotDto(
                profileId = dto.profileId,
                episodeId = dto.episodeId,
                positionMs = dto.positionMs,
                durationMs = dto.durationMs,
                deviceName = dto.deviceName,
                version = dto.version,
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: RemoteHttpException) {
        if (e.statusCode == 404) SyncProgressFetchResult.NotFound else SyncProgressFetchResult.Failure
    } catch (_: Throwable) {
        SyncProgressFetchResult.Failure
    }

    suspend fun upsertProgress(
        episodeId: Long,
        body: UpsertProgressRequestDto,
    ): WatchProgressDto

    suspend fun upsertProgressResult(
        episodeId: Long,
        body: UpsertProgressRequestDto,
    ): SyncUpsertRawResult = try {
        val dto = upsertProgress(episodeId, body)
        SyncUpsertRawResult.Saved(
            WatchProgressSnapshotDto(
                profileId = dto.profileId,
                episodeId = dto.episodeId,
                positionMs = dto.positionMs,
                durationMs = dto.durationMs,
                deviceName = dto.deviceName,
                version = dto.version,
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: RemoteHttpException) {
        if (e.statusCode == 409) SyncUpsertRawResult.Conflict(code = null, latest = null)
        else SyncUpsertRawResult.Failure
    } catch (_: Throwable) {
        SyncUpsertRawResult.Failure
    }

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

    override suspend fun getProgressResult(episodeId: Long, profileId: String): SyncProgressFetchResult {
        val response = client.get("$baseUrl/api/v1/sync/progress/$episodeId") {
            timeout {
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 8_000L
                requestTimeoutMillis = 8_000L
            }
            parameter("profileId", profileId)
        }
        return when (response.status.value) {
            in 200..299 -> try {
                SyncProgressFetchResult.Found(KtorApiJson.decodeFromString<WatchProgressSnapshotDto>(response.bodyAsText()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                SyncProgressFetchResult.Failure
            }
            404 -> SyncProgressFetchResult.NotFound
            else -> SyncProgressFetchResult.Failure
        }
    }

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

    override suspend fun upsertProgressResult(episodeId: Long, body: UpsertProgressRequestDto): SyncUpsertRawResult {
        val response = client.put("$baseUrl/api/v1/sync/progress/$episodeId") {
            timeout {
                connectTimeoutMillis = 8_000L
                socketTimeoutMillis = 8_000L
                requestTimeoutMillis = 8_000L
            }
            contentType(ContentType.Application.Json)
            setBody(KtorApiJson.encodeToString(body))
        }
        return when (response.status.value) {
            in 200..299 -> try {
                SyncUpsertRawResult.Saved(KtorApiJson.decodeFromString<WatchProgressSnapshotDto>(response.bodyAsText()))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                SyncUpsertRawResult.Failure
            }
            409 -> try {
                val parsed = KtorApiJson.decodeFromString<ProgressConflictResponseDto>(response.bodyAsText())
                SyncUpsertRawResult.Conflict(code = parsed.code, latest = parsed.latest)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                SyncUpsertRawResult.Conflict(code = null, latest = null)
            }
            else -> SyncUpsertRawResult.Failure
        }
    }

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
