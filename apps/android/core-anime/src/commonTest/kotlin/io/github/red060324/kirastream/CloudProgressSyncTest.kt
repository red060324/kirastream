package io.github.red060324.kirastream

import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.remote.UpsertProgressRequestDto
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.domain.repository.SyncLoadResult
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.SyncSaveResult
import io.github.red060324.kirastream.domain.repository.WatchProgress
import io.github.red060324.kirastream.domain.sync.CloudProgressSyncCoordinator
import io.github.red060324.kirastream.domain.sync.CloudSyncTurnResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CloudProgressSyncTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun decodePutRequest(body: OutgoingContent): UpsertProgressRequestDto {
        val raw = (body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
        return KtorApiJson.decodeFromString(raw)
    }

    @Test
    fun v4a_conflictWhenLocalAheadOrEqualRetriesOnceAndCapsContinuousConflicts() = runBlocking {
        // 1) Local 100s vs remote 90s/v6 -> retries once with expectedVersion=6 -> 200 v7
        val putVersions1 = mutableListOf<Long>()
        val client1 = HttpClient(
            MockEngine { req ->
                val dto = decodePutRequest(req.body)
                putVersions1.add(dto.expectedVersion)
                if (dto.expectedVersion == 5L) {
                    respond(
                        """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":90000,"durationMs":120000,"deviceName":"Other","version":6}}""",
                        HttpStatusCode.Conflict,
                        jsonHeaders,
                    )
                } else {
                    respond(
                        """{"profileId":"default","episodeId":21,"positionMs":${dto.positionMs},"durationMs":${dto.durationMs},"deviceName":"Pixel","version":7}""",
                        HttpStatusCode.OK,
                        jsonHeaders,
                    )
                }
            },
        )
        try {
            val repo = SyncRepositoryImpl(SyncApi.create("https://api.example.com", client1))
            val coord = CloudProgressSyncCoordinator(21L, "default", repo, initialVersion = 5L)
            val result = coord.syncProgress(100_000L, 120_000L)
            assertIs<CloudSyncTurnResult.Saved>(result)
            assertEquals(7L, result.progress.version)
            assertEquals(7L, coord.currentVersion)
            assertEquals(0L, coord.currentConflictRemoteFloorMs)
            assertEquals(listOf(5L, 6L), putVersions1)
        } finally {
            client1.close()
        }

        // 2) Exact equality boundary: local 100s == remote 100s/v6 -> retries once -> 200 v7
        val putVersions2 = mutableListOf<Long>()
        val client2 = HttpClient(
            MockEngine { req ->
                val dto = decodePutRequest(req.body)
                putVersions2.add(dto.expectedVersion)
                if (dto.expectedVersion == 5L) {
                    respond(
                        """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":100000,"durationMs":120000,"deviceName":"Other","version":6}}""",
                        HttpStatusCode.Conflict,
                        jsonHeaders,
                    )
                } else {
                    respond(
                        """{"profileId":"default","episodeId":21,"positionMs":100000,"durationMs":120000,"deviceName":"Pixel","version":7}""",
                        HttpStatusCode.OK,
                        jsonHeaders,
                    )
                }
            },
        )
        try {
            val repo = SyncRepositoryImpl(SyncApi.create("https://api.example.com", client2))
            val coord = CloudProgressSyncCoordinator(21L, "default", repo, initialVersion = 5L)
            val result = coord.syncProgress(100_000L, 120_000L)
            assertIs<CloudSyncTurnResult.Saved>(result)
            assertEquals(7L, coord.currentVersion)
            assertEquals(listOf(5L, 6L), putVersions2)
        } finally {
            client2.close()
        }

        // 3) Continuous 409 capped at 2 PUTs per turn and updates version + floor from 2nd 409
        val putVersions3 = mutableListOf<Long>()
        val client3 = HttpClient(
            MockEngine { req ->
                val dto = decodePutRequest(req.body)
                putVersions3.add(dto.expectedVersion)
                if (dto.expectedVersion == 5L) {
                    respond(
                        """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":90000,"durationMs":120000,"deviceName":"Other","version":6}}""",
                        HttpStatusCode.Conflict,
                        jsonHeaders,
                    )
                } else {
                    respond(
                        """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":150000,"durationMs":120000,"deviceName":"Other","version":7}}""",
                        HttpStatusCode.Conflict,
                        jsonHeaders,
                    )
                }
            },
        )
        try {
            val repo = SyncRepositoryImpl(SyncApi.create("https://api.example.com", client3))
            val coord = CloudProgressSyncCoordinator(21L, "default", repo, initialVersion = 5L)
            val result = coord.syncProgress(100_000L, 120_000L)
            assertIs<CloudSyncTurnResult.ConflictDeferred>(result)
            assertEquals(listOf(5L, 6L), putVersions3)
            assertEquals(7L, coord.currentVersion)
            assertEquals(150_000L, coord.currentConflictRemoteFloorMs)
        } finally {
            client3.close()
        }
    }

    @Test
    fun v5a_remoteAheadProtectsSubsequentTicksAndCatchupClearsFloorForSingleDeviceRewind() = runBlocking {
        for (startVersion in listOf(5L, 0L)) { // normal (5) and Watch Party skipped loadInitial (0)
            val puts = mutableListOf<Pair<Long, Long>>() // expectedVersion to positionMs
            val client = HttpClient(
                MockEngine { req ->
                    val dto = decodePutRequest(req.body)
                    puts.add(dto.expectedVersion to dto.positionMs)
                    if (dto.expectedVersion == startVersion) {
                        respond(
                            """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":90000,"durationMs":120000,"deviceName":"Other","version":6}}""",
                            HttpStatusCode.Conflict,
                            jsonHeaders,
                        )
                    } else {
                        respond(
                            """{"profileId":"default","episodeId":21,"positionMs":${dto.positionMs},"durationMs":120000,"deviceName":"Pixel","version":${dto.expectedVersion + 1}}""",
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                    }
                },
            )
            try {
                val repo = SyncRepositoryImpl(SyncApi.create("https://api.example.com", client))
                val coord = CloudProgressSyncCoordinator(21L, "default", repo, initialVersion = startVersion)

                // Turn 1: 30s hits 409 -> adopts v6 & floor 90s, does NOT retry
                val r1 = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.ConflictRemoteAhead>(r1)
                assertEquals(6L, coord.currentVersion)
                assertEquals(90_000L, coord.currentConflictRemoteFloorMs)
                assertEquals(1, puts.size)

                // Turn 2: 40s < 90s -> skipped, ZERO PUTs sent
                val r2 = coord.syncProgress(40_000L, 120_000L)
                assertIs<CloudSyncTurnResult.SkippedBehindRemote>(r2)
                assertEquals(1, puts.size)

                // Turn 3: 95s >= 90s -> PUT with v6 succeeds v7 and clears floor to 0
                val r3 = coord.syncProgress(95_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Saved>(r3)
                assertEquals(7L, coord.currentVersion)
                assertEquals(0L, coord.currentConflictRemoteFloorMs)
                assertEquals(6L to 95_000L, puts[1])

                // Turn 4: after catch-up, single-device rewind to 70s uploads normally with v7 -> v8
                val r4 = coord.syncProgress(70_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Saved>(r4)
                assertEquals(8L, coord.currentVersion)
                assertEquals(7L to 70_000L, puts[2])
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun v6a_goExactZero409VerificationLowerVersionRebuildNegativeControlsAndSlowLoadInitial() = runBlocking {
        val exactGoZero409 =
            """{"code":"VERSION_CONFLICT","message":"optimistic lock conflict; refresh with latest server version","latest":{"profileId":"","episodeId":0,"positionMs":0,"durationMs":0,"deviceName":"","version":0,"updatedAt":"0001-01-01T00:00:00Z"}}"""

        // 1a) Exact Go zero 409 + GET 404 -> resets version to 0 and retries expectedVersion=0 -> v1
        run {
            val putVersions = mutableListOf<Long>()
            var getCalls = 0
            val client = HttpClient(
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) {
                        getCalls++
                        respond("""{"code":"NOT_FOUND","message":"not found"}""", HttpStatusCode.NotFound, jsonHeaders)
                    } else {
                        val dto = decodePutRequest(req.body)
                        putVersions.add(dto.expectedVersion)
                        if (dto.expectedVersion == 5L) {
                            respond(exactGoZero409, HttpStatusCode.Conflict, jsonHeaders)
                        } else {
                            respond(
                                """{"profileId":"default","episodeId":21,"positionMs":${dto.positionMs},"durationMs":120000,"deviceName":"Pixel","version":1}""",
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }
                    }
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Saved>(res)
                assertEquals(1, getCalls)
                assertEquals(listOf(5L, 0L), putVersions)
                assertEquals(1L, coord.currentVersion)
            } finally {
                client.close()
            }
        }

        // 1b) Exact Go zero 409 + GET 200(v=7, pos=80s) & GET 200(v=1, pos=80s lower rebuilt version)
        for (rebuiltVersion in listOf(7L, 1L)) {
            val putVersions = mutableListOf<Long>()
            val client = HttpClient(
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) {
                        respond(
                            """{"profileId":"default","episodeId":21,"positionMs":80000,"durationMs":120000,"deviceName":"Other","version":$rebuiltVersion}""",
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                    } else {
                        val dto = decodePutRequest(req.body)
                        putVersions.add(dto.expectedVersion)
                        if (dto.expectedVersion == 5L) {
                            respond(exactGoZero409, HttpStatusCode.Conflict, jsonHeaders)
                        } else {
                            respond(
                                """{"profileId":"default","episodeId":21,"positionMs":${dto.positionMs},"durationMs":120000,"deviceName":"Pixel","version":${dto.expectedVersion + 1}}""",
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }
                    }
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(100_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Saved>(res)
                assertEquals(listOf(5L, rebuiltVersion), putVersions)
                assertEquals(rebuiltVersion + 1L, coord.currentVersion)
            } finally {
                client.close()
            }
        }

        // 1c) Exact Go zero 409 + GET 500 -> NEVER resets version
        run {
            var getCalls = 0
            val client = HttpClient(
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) {
                        getCalls++
                        respond("""{"code":"INTERNAL"}""", HttpStatusCode.InternalServerError, jsonHeaders)
                    } else {
                        respond(exactGoZero409, HttpStatusCode.Conflict, jsonHeaders)
                    }
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Failed>(res)
                assertEquals(1, getCalls)
                assertEquals(5L, coord.currentVersion)
            } finally {
                client.close()
            }
        }

        // 2) Direct v5 encountering valid 409(v=1, pos=80s) after server row recreation -> adopts v1 (no deadlock!)
        run {
            val putVersions = mutableListOf<Long>()
            val client = HttpClient(
                MockEngine { req ->
                    val dto = decodePutRequest(req.body)
                    putVersions.add(dto.expectedVersion)
                    if (dto.expectedVersion == 5L) {
                        respond(
                            """{"code":"VERSION_CONFLICT","message":"conflict","latest":{"profileId":"default","episodeId":21,"positionMs":80000,"durationMs":120000,"deviceName":"B","version":1}}""",
                            HttpStatusCode.Conflict,
                            jsonHeaders,
                        )
                    } else {
                        respond(
                            """{"profileId":"default","episodeId":21,"positionMs":${dto.positionMs},"durationMs":120000,"deviceName":"A","version":2}""",
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                    }
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(100_000L, 120_000L)
                assertIs<CloudSyncTurnResult.Saved>(res)
                assertEquals(listOf(5L, 1L), putVersions)
                assertEquals(2L, coord.currentVersion)
            } finally {
                client.close()
            }
        }

        // 3) Negative controls: ZERO GET calls and ZERO state mutation
        val badPayloads = listOf(
            // missing profileId
            """{"code":"VERSION_CONFLICT","latest":{"episodeId":21,"positionMs":0,"durationMs":120000,"version":6}}""",
            // null profileId
            """{"code":"VERSION_CONFLICT","latest":{"profileId":null,"episodeId":21,"positionMs":0,"durationMs":120000,"version":6}}""",
            // empty profileId with positive version
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"","episodeId":21,"positionMs":90000,"durationMs":120000,"version":6}}""",
            // missing positionMs
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"default","episodeId":21,"durationMs":120000,"version":6}}""",
            // empty latest object
            """{"code":"VERSION_CONFLICT","latest":{}}""",
            // partial zero snapshot (episodeId != 0)
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"","episodeId":21,"positionMs":0,"durationMs":0,"deviceName":"","version":0}}""",
            // non-VERSION_CONFLICT code
            """{"code":"OTHER","message":"proxy conflict"}""",
            // wrong episodeId
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"default","episodeId":99,"positionMs":90000,"durationMs":120000,"version":6}}""",
            // wrong profileId
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"other","episodeId":21,"positionMs":90000,"durationMs":120000,"version":6}}""",
            // corrupt non-JSON
            "<html>409 conflict</html>",
            // negative version
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"default","episodeId":21,"positionMs":90000,"durationMs":120000,"version":-1}}""",
            // stale replay with same version
            """{"code":"VERSION_CONFLICT","latest":{"profileId":"default","episodeId":21,"positionMs":90000,"durationMs":120000,"version":5}}""",
        )
        for (payload in badPayloads) {
            var getCalls = 0
            val client = HttpClient(
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) getCalls++
                    respond(payload, HttpStatusCode.Conflict, jsonHeaders)
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.IgnoredUntrustedConflict>(res, "Expected ignored for $payload")
                assertEquals(0, getCalls, "No GET allowed for $payload")
                assertEquals(5L, coord.currentVersion, "Version unchanged for $payload")
                assertEquals(0L, coord.currentConflictRemoteFloorMs, "Floor unchanged for $payload")
            } finally {
                client.close()
            }
        }

        // expectedVersion == 0 receiving exact Go zero 409 -> ZERO GET calls, ignored
        run {
            var getCalls = 0
            val client = HttpClient(
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) getCalls++
                    respond(exactGoZero409, HttpStatusCode.Conflict, jsonHeaders)
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, "default", SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 0L)
                val res = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.IgnoredUntrustedConflict>(res)
                assertEquals(0, getCalls)
                assertEquals(0L, coord.currentVersion)
            } finally {
                client.close()
            }
        }

        // Request-side whitespace profile normalization: " p1 " -> "p1", "   " -> "default"
        for ((reqProfile, respProfile) in listOf(" p1 " to "p1", "   " to "default")) {
            val client = HttpClient(
                MockEngine {
                    respond(
                        """{"code":"VERSION_CONFLICT","latest":{"profileId":"$respProfile","episodeId":21,"positionMs":90000,"durationMs":120000,"deviceName":"B","version":6}}""",
                        HttpStatusCode.Conflict,
                        jsonHeaders,
                    )
                },
            )
            try {
                val coord = CloudProgressSyncCoordinator(21L, reqProfile, SyncRepositoryImpl(SyncApi.create("https://api.example.com", client)), initialVersion = 5L)
                val res = coord.syncProgress(30_000L, 120_000L)
                assertIs<CloudSyncTurnResult.ConflictRemoteAhead>(res)
                assertEquals(6L, coord.currentVersion)
                assertEquals(90_000L, coord.currentConflictRemoteFloorMs)
            } finally {
                client.close()
            }
        }

        // 4) Slow loadInitial() racing with syncProgress() (both save -> v6 and 404 reset -> v1) never rolls back or revives v5
        run {
            val loadEntered = CompletableDeferred<Unit>()
            val releaseLoad = CompletableDeferred<SyncLoadResult>()
            var saveCall = 0
            val fakeRepo = object : SyncRepository {
                override suspend fun getProgress(episodeId: Long, profileId: String) = null
                override suspend fun loadProgress(episodeId: Long, profileId: String): SyncLoadResult {
                    return if (!loadEntered.isCompleted) {
                        loadEntered.complete(Unit)
                        releaseLoad.await()
                    } else {
                        SyncLoadResult.NotFound
                    }
                }
                override suspend fun saveProgress(episodeId: Long, positionMs: Long, durationMs: Long, expectedVersion: Long, profileId: String) = null
                override suspend fun saveProgressWithConflict(
                    episodeId: Long,
                    positionMs: Long,
                    durationMs: Long,
                    expectedVersion: Long,
                    profileId: String,
                ): SyncSaveResult {
                    saveCall++
                    return if (saveCall == 1) {
                        SyncSaveResult.Conflict(latest = null, missingRowCandidate = true)
                    } else {
                        SyncSaveResult.Saved(WatchProgress(profileId, episodeId, positionMs, durationMs, "A", 1L))
                    }
                }
                override suspend fun getHistory(profileId: String, limit: Int) = emptyList<WatchProgress>()
            }
            val coord = CloudProgressSyncCoordinator(21L, "default", fakeRepo, initialVersion = 5L)
            val initJob = launch { coord.loadInitial() }
            loadEntered.await()

            // While slow loadInitial is in flight, syncProgress executes 404 reset -> v1
            val synced = coord.syncProgress(30_000L, 120_000L)
            assertIs<CloudSyncTurnResult.Saved>(synced)
            assertEquals(1L, coord.currentVersion)

            // Now slow loadInitial returns stale v5 -> MUST NOT revive v5 over v1!
            releaseLoad.complete(SyncLoadResult.Found(WatchProgress("default", 21L, 50_000L, 120_000L, "Old", 5L)))
            initJob.join()
            assertEquals(1L, coord.currentVersion)
        }

        // 5) CancellationException rethrown by both loadProgress and saveProgressWithConflict
        run {
            val cancellingApi = object : SyncApi {
                override suspend fun getProgress(episodeId: Long, profileId: String) = throw CancellationException("cancelled")
                override suspend fun getProgressResult(episodeId: Long, profileId: String) = throw CancellationException("cancelled")
                override suspend fun upsertProgress(episodeId: Long, body: UpsertProgressRequestDto) = throw CancellationException("cancelled")
                override suspend fun upsertProgressResult(episodeId: Long, body: UpsertProgressRequestDto) = throw CancellationException("cancelled")
                override suspend fun getHistory(profileId: String, limit: Int) = throw CancellationException("cancelled")
            }
            val repo = SyncRepositoryImpl(cancellingApi)
            assertFailsWith<CancellationException> { repo.loadProgress(21L, "default") }
            assertFailsWith<CancellationException> { repo.saveProgressWithConflict(21L, 30_000L, 120_000L, 1L, "default") }
        }

        // 6) Legacy SyncRepository default loadProgress maps null -> Failed (NEVER NotFound)
        run {
            val legacyRepo = object : SyncRepository {
                override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgress? = null
                override suspend fun saveProgress(episodeId: Long, positionMs: Long, durationMs: Long, expectedVersion: Long, profileId: String): WatchProgress? = null
                override suspend fun getHistory(profileId: String, limit: Int): List<WatchProgress> = emptyList()
            }
            assertEquals(SyncLoadResult.Failed, legacyRepo.loadProgress(21L, "default"))
            assertTrue(legacyRepo.saveProgressWithConflict(21L, 1000L, 2000L, 1L) is SyncSaveResult.Failed)
        }
    }
}
