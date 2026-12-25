package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.domain.TrackSourceBinding
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.AudioResponseGuard
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.music.provider.Sha256
import io.github.red060324.kirastream.music.provider.scriptVersionHash
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class M25PipelineAndGuardTest {

    private class MemoryKv : KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        override fun getString(key: String, default: String?): String? = map[key] as? String ?: default
        override fun putString(key: String, value: String) { map[key] = value }
        override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
        override fun putFloat(key: String, value: Float) { map[key] = value }
        override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
        override fun putBoolean(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private class MemoryScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull { r -> r.isActive } }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull { it.isActive }
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val current = flow.value.toMutableList()
            val idx = current.indexOfFirst { it.id == record.id }
            val updated = if (activate) {
                current.map { it.copy(isActive = false) }.toMutableList()
            } else {
                current
            }
            val saved = record.copy(isActive = activate)
            if (idx >= 0) updated[idx] = saved else updated += saved
            flow.value = updated
        }

        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }

        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class MemoryOfflineStore : OfflineDownloadStore {
        private val items = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
            items.map { m -> m.values.filter { domainId == null || it.domainId == domainId } }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
            items.map { m -> m.values.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String): OfflineDownloadItem? = items.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            items.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { items.value = items.value + (item.id to item) }
        override suspend fun deleteById(id: String) { items.value = items.value - id }
    }

    private class MemoryFilePort : MusicOfflineFilePort {
        val parts = mutableMapOf<String, ByteArray>()
        val finals = mutableMapOf<String, ByteArray>()
        var truncateCount = 0

        override fun ensureTracksDir() = Unit
        override fun partLength(partFileName: String): Long = parts[partFileName]?.size?.toLong() ?: 0L
        override fun truncatePart(partFileName: String) {
            truncateCount++
            parts[partFileName] = ByteArray(0)
        }
        override fun appendPart(partFileName: String, bytes: ByteArray, length: Int) {
            val prev = parts[partFileName] ?: ByteArray(0)
            val next = ByteArray(prev.size + length)
            prev.copyInto(next)
            bytes.copyInto(next, destinationOffset = prev.size, startIndex = 0, endIndex = length)
            parts[partFileName] = next
        }
        override fun deletePart(partFileName: String) { parts.remove(partFileName) }
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean {
            val data = parts.remove(partFileName) ?: return false
            finals[finalFileName] = data
            return true
        }
        override fun finalExists(finalFileName: String): Boolean = finalFileName in finals
        override fun finalLength(finalFileName: String): Long = finals[finalFileName]?.size?.toLong() ?: 0L
        override fun deleteFinal(finalFileName: String) { finals.remove(finalFileName) }
        override fun absoluteFinalPath(finalFileName: String): String = "/offline/music/tracks/$finalFileName"
        override fun listPartFileNames(): List<String> = parts.keys.toList()
    }

    private fun sampleTrack(source: String = "wy", id: String = "22790187") = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = "Track $id",
        artist = "Artist",
    )

    private fun sampleScript(
        id: String,
        name: String,
        platforms: List<String> = listOf("wy"),
        raw: String = "/* $id */",
        active: Boolean = false,
        updatedAt: Long = 1_000L,
    ) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name, version = "1.0.0"),
        rawScript = raw,
        supportedSources = platforms.map { LxPlatformCapability(it, listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC)) },
        isActive = active,
        updatedAtEpochMs = updatedAt,
    )

    @Test
    fun audioResponseGuard_rejectsNonAudioHeadersAndBomSignatures_allowsValidBinary() {
        assertTrue(AudioResponseGuard.isRejectedContentType("text/html"))
        assertTrue(AudioResponseGuard.isRejectedContentType("TEXT/HTML; charset=utf-8"))
        assertTrue(AudioResponseGuard.isRejectedContentType("application/json;charset=UTF-8"))
        assertTrue(AudioResponseGuard.isRejectedContentType("application/xml"))
        assertTrue(AudioResponseGuard.isRejectedContentType("application/xhtml+xml"))
        assertFalse(AudioResponseGuard.isRejectedContentType("audio/mpeg"))
        assertFalse(AudioResponseGuard.isRejectedContentType("video/mp4"))
        assertFalse(AudioResponseGuard.isRejectedContentType("application/octet-stream"))
        assertFalse(AudioResponseGuard.isRejectedContentType(""))
        assertFalse(AudioResponseGuard.isRejectedContentType(null))

        assertTrue(AudioResponseGuard.requiresMagicSniff(null))
        assertTrue(AudioResponseGuard.requiresMagicSniff("  "))
        assertTrue(AudioResponseGuard.requiresMagicSniff("application/octet-stream"))
        assertFalse(AudioResponseGuard.requiresMagicSniff("audio/mpeg"))

        val bomHtml = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  \r\n<!DOCTYPE html>".encodeToByteArray()
        assertTrue(AudioResponseGuard.isTextPayloadSignature(bomHtml))
        assertTrue(AudioResponseGuard.isTextPayloadSignature("{\"code\":404,\"msg\":\"vip\"}".encodeToByteArray()))
        assertTrue(AudioResponseGuard.isTextPayloadSignature("<?xml version=\"1.0\"?>".encodeToByteArray()))
        assertFalse(AudioResponseGuard.isTextPayloadSignature(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x10)))
    }

    @Test
    fun offlineManager_interceptsFake200_handlesChunkedBom_offset206_andCrossScriptFallback() = runBlocking {
        val kv = MemoryKv()
        val prefs = MusicPreferences(kv)
        val store = MemoryScriptStore()
        val scriptA = sampleScript("sA", "源A", listOf("wy"), raw = "//A", active = true)
        val scriptB = sampleScript("sB", "源B", listOf("wy"), raw = "//B", active = false)
        store.saveScript(scriptA, activate = true)
        store.saveScript(scriptB, activate = false)

        val resolveCalls = mutableListOf<String>()
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = error("unused")
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                resolveCalls += script.id
                return ResolvedAudioStream("https://cdn.example.com/${script.id}/${track.key.trackId}.mp3", quality)
            }
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val provider = LxScriptProvider(store, { sandbox }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(store, provider, prefs)
        val offlineStore = MemoryOfflineStore()
        val files = MemoryFilePort()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val validAudioB = ByteArray(128) { idx -> if (idx < 3) "ID3"[idx].code.toByte() else (idx and 0x7F).toByte() }
        val offset206Chunk = "<!DOCTYPE html>not-at-zero-offset-binary".encodeToByteArray()

        val httpClient = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                when {
                    // 1) Cross-script fallback: sA returns fake-200 JSON, sB returns real MP3
                    url.contains("/sA/t_fallback") -> respond(
                        content = """{"code":-1,"msg":"vip"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json;charset=UTF-8"),
                    )
                    url.contains("/sB/t_fallback") -> respond(
                        content = validAudioB,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "audio/mpeg"),
                    )
                    // 2) Chunked 1-3 byte BOM + <!doctype html> disguised as application/octet-stream
                    url.contains("/t_chunked_bom") -> {
                        val channel = ByteChannel(autoFlush = true)
                        scope.launch {
                            channel.writeFully(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                            delay(5)
                            channel.writeFully("  <!doc".encodeToByteArray())
                            delay(5)
                            channel.writeFully("type html><html>404</html>".encodeToByteArray())
                            channel.close()
                        }
                        respond(
                            content = channel,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                        )
                    }
                    // 3) 206 resume offset > 0 with <!DOCTYPE bytes must be ALLOWED (magic sniff only at offset 0)
                    url.contains("/t_offset206") -> {
                        val range = request.headers[HttpHeaders.Range].orEmpty()
                        assertTrue(range.startsWith("bytes=16-"), "Expected resume at 16, got $range")
                        val total = 16 + offset206Chunk.size
                        respond(
                            content = offset206Chunk,
                            status = HttpStatusCode.PartialContent,
                            headers = headersOf(
                                HttpHeaders.ContentType to listOf("application/octet-stream"),
                                HttpHeaders.ContentRange to listOf("bytes 16-${total - 1}/$total"),
                            ),
                        )
                    }
                    else -> respond(ByteArray(0), HttpStatusCode.NotFound)
                }
            },
        )

        try {
            val mgr = MusicOfflineManager(
                store = offlineStore,
                filePort = files,
                sourceProvider = provider,
                httpClient = httpClient,
                scope = scope,
                resolutionPipeline = pipeline,
            )

            // Case 1: Pre-existing .part from A is cleared on fallback to B (zero splicing), B completes cleanly!
            val trackFallback = sampleTrack("wy", "t_fallback")
            val itemFallback = mgr.buildDownloadItem(trackFallback, AudioQuality.Q320K)
            val partNameFallback = "${itemFallback.localRef.substringAfter("tracks/").substringBefore("\"")}.part"
            files.parts[partNameFallback] = "STALE_A_BYTES".encodeToByteArray()

            assertTrue(mgr.enqueueTrack(trackFallback, AudioQuality.Q320K))
            withTimeout(5_000L) {
                while (offlineStore.findById(itemFallback.id)?.state != DownloadState.COMPLETED) delay(10)
            }
            val finalName = itemFallback.localRef.substringAfter("tracks/").substringBefore("\"")
            assertContentEquals(validAudioB, files.finals[finalName])
            assertEquals(listOf("sA", "sB"), resolveCalls)
            assertEquals("sB", prefs.getTrackSourceBinding(trackFallback.key.serialized)?.scriptId)

            // Case 2: Both A and B return chunked BOM fake-200 -> bounded termination (1 try each), .part deleted, downloadedBytes == 0, truncatePart NOT called before sniff
            resolveCalls.clear()
            files.truncateCount = 0
            val trackBom = sampleTrack("wy", "t_chunked_bom")
            val itemBom = mgr.buildDownloadItem(trackBom, AudioQuality.Q320K)
            val partNameBom = "${itemBom.localRef.substringAfter("tracks/").substringBefore("\"")}.part"
            files.parts[partNameBom] = "EXISTING_PARTIAL".encodeToByteArray()
            assertTrue(mgr.enqueueTrack(trackBom, AudioQuality.Q320K))
            withTimeout(5_000L) {
                while (offlineStore.findById(itemBom.id)?.state != DownloadState.FAILED) delay(10)
            }
            assertEquals(0, files.truncateCount, "Must sniff before truncatePart on HTTP 200")
            assertEquals(listOf("sA", "sB"), resolveCalls)
            assertTrue(files.listPartFileNames().isEmpty(), "Terminal non-audio failure must clean .part")
            assertEquals(0L, offlineStore.findById(itemBom.id)?.downloadedBytes)

            // Case 3: 206 resume offset > 0 with <!DOCTYPE bytes must pass without magic-sniff false positive
            val track206 = sampleTrack("wy", "t_offset206")
            val item206 = mgr.buildDownloadItem(track206, AudioQuality.Q320K)
            val partName206 = "${item206.localRef.substringAfter("tracks/").substringBefore("\"")}.part"
            val prefix16 = ByteArray(16) { 0x49 }
            files.parts[partName206] = prefix16
            assertTrue(mgr.enqueueTrack(track206, AudioQuality.Q320K))
            withTimeout(5_000L) {
                while (offlineStore.findById(item206.id)?.state != DownloadState.COMPLETED) delay(10)
            }
            val final206Name = item206.localRef.substringAfter("tracks/").substringBefore("\"")
            assertContentEquals(prefix16 + offset206Chunk, files.finals[final206Name])
        } finally {
            scope.cancel()
            httpClient.close()
        }
    }

    @Test
    fun pipeline_failureCacheTtl_allCachedReset_cancellationIsolation_preResolveReadOnly_andDeletePromotion() = runBlocking {
        val kv = MemoryKv()
        val prefs = MusicPreferences(kv)
        val store = MemoryScriptStore()
        val sA = sampleScript("sA", "源A", listOf("wy"), raw = "//A-v1", active = true)
        val sB = sampleScript("sB", "源B", listOf("wy", "tx"), raw = "//B-v1", active = false)
        val sC = sampleScript("sC", "源C", listOf("wy"), raw = "//C-v1", active = false)
        store.saveScript(sA, activate = true)
        store.saveScript(sB, activate = false)
        store.saveScript(sC, activate = false)
        prefs.setScriptPriorityOrder(listOf("sA", "sC", "sB"))

        var nowMs = 10_000L
        val preResolveScripts = mutableListOf<String>()
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = error("unused")
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                if (track.key.trackId == "cancel_me") throw CancellationException("user cancelled")
                return ResolvedAudioStream("https://cdn.example.com/${script.id}.mp3", quality)
            }
            override suspend fun preResolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream? {
                preResolveScripts += script.id
                return null
            }
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val provider = LxScriptProvider(store, { sandbox }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(
            scriptStore = store,
            scriptProvider = provider,
            preferences = prefs,
            failureCacheTtlMs = 300_000L,
            now = { nowMs },
        )

        val wyTrack = sampleTrack("wy", "100")
        val txTrack = sampleTrack("tx", "200")

        // Custom priority order respected: primary sA -> sC -> sB
        assertEquals(listOf("sA", "sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })

        // Report sA failure -> skipped within 5-min TTL
        pipeline.reportStreamFailure(wyTrack.key, "sA", scriptVersionHash(sA.rawScript), nonAudio = true)
        assertEquals(listOf("sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })

        // Updating sA script body changes scriptVersionHash -> immediately invalidates old failure entry!
        store.saveScript(sA.copy(rawScript = "//A-v2"), activate = true)
        assertEquals(listOf("sA", "sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })

        // Report ALL candidates failed -> planCandidates clears track cache and guarantees a fresh fallback pass
        pipeline.reportStreamFailure(wyTrack.key, "sA", scriptVersionHash("//A-v2"))
        pipeline.reportStreamFailure(wyTrack.key, "sC", scriptVersionHash(sC.rawScript))
        pipeline.reportStreamFailure(wyTrack.key, "sB", scriptVersionHash(sB.rawScript))
        assertEquals(listOf("sA", "sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })

        // TTL expiry recovers failed script automatically
        pipeline.reportStreamFailure(wyTrack.key, "sA", scriptVersionHash("//A-v2"))
        assertEquals(listOf("sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })
        nowMs += 300_001L
        assertEquals(listOf("sA", "sC", "sB"), pipeline.planCandidates(wyTrack, AudioQuality.Q320K).map { it.scriptId })

        // CancellationException rethrows and NEVER pollutes failure cache
        val cancelTrack = sampleTrack("wy", "cancel_me")
        val candA = pipeline.planCandidates(cancelTrack, AudioQuality.Q320K).first()
        var cancelled = false
        try {
            pipeline.resolveCandidate(cancelTrack, candA)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals("sA", pipeline.planCandidates(cancelTrack, AudioQuality.Q320K).first().scriptId)

        // preResolveForNext is strictly read-only: tries ONLY first candidate (sA), never cascades to sC/sB
        assertNull(pipeline.preResolveForNext(wyTrack, AudioQuality.Q320K))
        assertEquals(listOf("sA"), preResolveScripts)
        assertNull(prefs.getTrackSourceBinding(wyTrack.key.serialized))

        // Platform gating: fallback ON = union {wy, tx}; fallback OFF = primary {wy} + valid track binding for txTrack
        assertEquals(setOf("wy", "tx"), pipeline.effectiveSupportedPlatforms())
        assertTrue(pipeline.canPlayTrack(txTrack))
        prefs.setAutoFallbackEnabled(false)
        assertEquals(setOf("wy"), pipeline.effectiveSupportedPlatforms())
        assertFalse(pipeline.canPlayTrack(txTrack))
        pipeline.recordTrackBinding(txTrack.key, "sB", scriptVersionHash(sB.rawScript))
        assertTrue(pipeline.canPlayTrack(txTrack), "Single-track bound tx track must remain playable when fallback is OFF")

        // Deleting primary script sA removes it from order/bindings and promotes next in priority order (sC!)
        pipeline.recordTrackBinding(wyTrack.key, "sA", scriptVersionHash("//A-v2"))
        provider.deleteScript("sA")
        assertEquals("sC", store.getActiveScript()?.id)
        assertEquals("sC", prefs.getActiveScriptId())
        assertFalse("sA" in prefs.getScriptPriorityOrder())
        assertNull(prefs.getTrackSourceBinding(wyTrack.key.serialized))
    }

    @Test
    fun oneClickRecommendedSource_validatesSha256_promotesPrimary_andHandlesTamperOrPartialFailure() = runBlocking {
        val script1 = "/*! @name AlphaRec\n * @version 1.0.0 */"
        val script2 = "/*! @name BetaRec\n * @version 1.0.0 */"
        val sha1 = Sha256.hex(script1)
        val sha2 = Sha256.hex(script2)

        val repoUrl = "https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json"
        var tamperSecond = false
        var failSecondNetwork = false

        fun makeClient() = HttpClient(
            MockEngine { req ->
                val url = req.url.toString()
                when {
                    url.endsWith("index.json") -> respond(
                        content = """[
                            {"id":"r1","name":"AlphaRec","version":"1.0.0","url":"alpha.js","sha256":"$sha1"},
                            {"id":"r2","name":"BetaRec","version":"1.0.0","url":"beta.js","sha256":"$sha2"}
                        ]""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    url.endsWith("alpha.js") -> respond(script1, HttpStatusCode.OK)
                    url.endsWith("beta.js") -> when {
                        failSecondNetwork -> respond("err", HttpStatusCode.InternalServerError)
                        tamperSecond -> respond("/* TAMPERED */", HttpStatusCode.OK)
                        else -> respond(script2, HttpStatusCode.OK)
                    }
                    else -> respond("not found", HttpStatusCode.NotFound)
                }
            },
        )

        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(
                metadata = LxScriptMetadata(
                    name = if ("AlphaRec" in rawScript) "AlphaRec" else "BetaRec",
                    version = "1.0.0",
                ),
                supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q320K))),
            )
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) = error("unused")
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }

        // 1) Happy path: installs 2 scripts, 1st primary, 2nd backup in order
        val store1 = MemoryScriptStore()
        val prefs1 = MusicPreferences(MemoryKv())
        val provider1 = LxScriptProvider(store1, { sandbox }, prefs1, ::makeClient)
        val useCase1 = OneClickRecommendedSourceUseCase(store1, provider1, prefs1)
        val outcome1 = useCase1.execute(explicitRepoUrl = repoUrl, explicitUseMirror = false)
        assertEquals(2, outcome1.installedCount)
        assertFalse(outcome1.hasFailures)
        assertEquals("AlphaRec", store1.getActiveScript()?.metadata?.name)
        assertEquals(outcome1.installed.map { it.id }, prefs1.getScriptPriorityOrder())

        // 2) Partial failure: 1st succeeds, 2nd fails (SHA-256 tamper) -> preserves 1st, rejects tampered 2nd
        tamperSecond = true
        val store2 = MemoryScriptStore()
        val prefs2 = MusicPreferences(MemoryKv())
        val provider2 = LxScriptProvider(store2, { sandbox }, prefs2, ::makeClient)
        val outcome2 = OneClickRecommendedSourceUseCase(store2, provider2, prefs2)
            .execute(explicitRepoUrl = repoUrl, explicitUseMirror = false)
        assertEquals(1, outcome2.installedCount)
        assertEquals(1, outcome2.failures.size)
        assertTrue(outcome2.failures.first().second.contains("sha256", ignoreCase = true))
        assertEquals(1, store2.getScripts().size)

        // 3) Single tampered item throws SecurityViolation with zero writes
        val singleClient = {
            HttpClient(
                MockEngine { req ->
                    if (req.url.toString().endsWith("index.json")) {
                        respond("""[{"id":"r2","name":"BetaRec","version":"1.0.0","url":"beta.js","sha256":"$sha2"}]""", HttpStatusCode.OK)
                    } else {
                        respond("/* TAMPERED */", HttpStatusCode.OK)
                    }
                },
            )
        }
        val store3 = MemoryScriptStore()
        val prefs3 = MusicPreferences(MemoryKv())
        val provider3 = LxScriptProvider(store3, { sandbox }, prefs3, singleClient)
        val err = runCatching {
            OneClickRecommendedSourceUseCase(store3, provider3, prefs3).execute(repoUrl, false)
        }.exceptionOrNull()
        assertTrue(err is MusicDomainException && err.error is MusicError.SecurityViolation)
        assertTrue(store3.getScripts().isEmpty())
    }

    @Test
    fun musicPreferences_lru200Eviction_corruptJsonDegradation_andConcurrent9KeyWrites() = runBlocking {
        val kv = MemoryKv()
        val prefs = MusicPreferences(kv)

        // Corrupt JSON degrades safely to empty collections
        kv.putString(MusicPreferences.KEY_SCRIPT_ORDER_JSON, "{not-an-array")
        kv.putString(MusicPreferences.KEY_TRACK_SOURCE_OVERRIDES_JSON, "not-valid-json")
        assertTrue(prefs.getScriptPriorityOrder().isEmpty())
        assertTrue(prefs.getAllTrackSourceBindings().isEmpty())

        // 201 entries trim to 200; refreshing entry #0 keeps it and evicts entry #1 (oldest)
        for (i in 0 until 200) {
            prefs.putTrackSourceBinding("lx_script:wy:$i", TrackSourceBinding("s1", "v1", 1000L + i))
        }
        // Refresh entry 0 to newest timestamp
        prefs.putTrackSourceBinding("lx_script:wy:0", TrackSourceBinding("s1", "v1", 9999L))
        // Insert 201st entry
        prefs.putTrackSourceBinding("lx_script:wy:200", TrackSourceBinding("s1", "v1", 5000L))
        val allBindings = prefs.getAllTrackSourceBindings()
        assertEquals(MusicPreferences.MAX_TRACK_SOURCE_OVERRIDES, allBindings.size)
        assertNotNull(allBindings["lx_script:wy:0"], "Refreshed entry must NOT be evicted")
        assertNull(allBindings["lx_script:wy:1"], "Oldest unrefreshed entry must be evicted")
        assertNotNull(allBindings["lx_script:wy:200"])

        // Multi-threaded concurrent writes across structured keys preserve consistency (zero exceptions / corruption)
        val jobs = (0 until 16).map { worker ->
            async(Dispatchers.Default) {
                repeat(20) { step ->
                    prefs.setAutoFallbackEnabled(step % 2 == 0)
                    prefs.setScriptPriorityOrder(listOf("s_$worker", "s_common"))
                    prefs.putTrackSourceBinding(
                        "lx_script:wy:conc_${worker}_$step",
                        TrackSourceBinding("s_$worker", "v1", 20_000L + worker * 100L + step),
                    )
                }
            }
        }
        jobs.awaitAll()
        assertTrue(prefs.getAllTrackSourceBindings().size <= MusicPreferences.MAX_TRACK_SOURCE_OVERRIDES)
        assertTrue(prefs.getScriptPriorityOrder().isNotEmpty())
    }
}
