package io.github.red060324.kirastream.music

import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.offline.createPlatformMusicOfflineFilePort
import io.github.red060324.kirastream.music.playback.MusicPlaybackController
import io.github.red060324.kirastream.music.playback.MusicPlayerBackend
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.port.createPlatformMusicCrypto
import io.github.red060324.kirastream.music.port.needsJniReanchorWorkaround
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.QuickJsSandboxAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.runBlocking
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUUID
import platform.Security.SecKeyCreateDecryptedData
import platform.Security.SecKeyCreateWithData
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPrivate
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeRSA
import platform.Security.kSecKeyAlgorithmRSAEncryptionPKCS1
import platform.posix.memcpy

/**
 * V-4.a, V-5.a, V-13.a (KMP iOS native simulator test suite):
 * - Cross-platform MD5 / AES-128/192/256 ECB/CBC / RSA (SPKI & PKCS#1) / zlib vectors
 * - Empty inputs, invalid AES key length, invalid PEM, corrupt/truncated zlib & >16MB bomb
 * - Real QuickJS CInterop active slot surviving validateScript + probeScript close
 * - MusicOfflineFilePort path traversal guards, empty write safety, atomic move, NSURLIsExcludedFromBackupKey
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalEncodingApi::class, BetaInteropApi::class)
class MusicCryptoAndOfflineIosTest {

    @Test
    fun musicCrypto_matchesCrossPlatformVectors_andHandlesBoundaryFailures() {
        val crypto = createPlatformMusicCrypto()

        // 1. MD5 (empty + sample)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", crypto.md5Hex(ByteArray(0)))
        assertEquals("72401747136827bced92f24479a089b9", crypto.md5Hex("kirastream-ios".encodeToByteArray()))

        // 2. AES ECB/CBC with 16/24/32-byte keys, empty/8/16/24-byte IVs, and empty plaintext
        val k16 = "0123456789abcdef".encodeToByteArray()
        val k24 = "0123456789abcdef01234567".encodeToByteArray()
        val k32 = "0123456789abcdef0123456789abcdef".encodeToByteArray()
        val iv8 = "12345678".encodeToByteArray()
        val iv16 = "abcdef0123456789".encodeToByteArray()
        val iv24 = "0123456789abcdef99999999".encodeToByteArray()
        val msg = "hello kirastream!".encodeToByteArray()

        assertEquals(
            "377222e061a924c591cd9c27ea163ed4",
            crypto.aesEncrypt(ByteArray(0), "aes-128-ecb", k16, ByteArray(0)).toHex(),
        )
        assertEquals(
            "48c40a5fd0dba59d7a04111752a42c087878eb080714a197cc1a305b0b3629c0",
            crypto.aesEncrypt(msg, "aes-128-ecb", k16, ByteArray(0)).toHex(),
        )
        assertEquals(
            "e83f52ea14466052b58230a1fccb4120cbfb034535db4ca6381825cdf45bbc16",
            crypto.aesEncrypt(msg, "aes-192-cbc", k24, iv8).toHex(),
        )
        assertEquals(
            "88b4cc6d51c9a632d6f493bd984456092f6235e689c196c853effc10565dfa1f",
            crypto.aesEncrypt(msg, "aes-256-cbc", k32, iv24).toHex(),
        )
        assertEquals(
            "6196d2f2d69adbd918908e4dea50c394",
            crypto.aesEncrypt(ByteArray(0), "aes-128-cbc", k16, iv16).toHex(),
        )
        assertFailsWith<IllegalArgumentException> {
            crypto.aesEncrypt(msg, "aes-128-cbc", ByteArray(10), iv16)
        }

        // 3. RSA PKCS#1 encryption for both SPKI (BEGIN PUBLIC KEY) & PKCS#1 (BEGIN RSA PUBLIC KEY), verified via SecKeyCreateDecryptedData
        val plainRsa = "kirastream-rsa-pkcs1-vector".encodeToByteArray()
        val cipherSpki = crypto.rsaEncrypt(plainRsa, TEST_RSA_SPKI_PEM)
        assertContentEquals(plainRsa, decryptWithTestPrivateKey(cipherSpki))

        val cipherPkcs1 = crypto.rsaEncrypt(plainRsa, TEST_RSA_PKCS1_PEM)
        assertContentEquals(plainRsa, decryptWithTestPrivateKey(cipherPkcs1))

        // Empty plaintext RSA must also succeed without pinned.addressOf(0) crash
        val cipherEmpty = crypto.rsaEncrypt(ByteArray(0), TEST_RSA_SPKI_PEM)
        assertContentEquals(ByteArray(0), decryptWithTestPrivateKey(cipherEmpty))

        // Invalid PEM must throw deterministically
        assertFailsWith<IllegalArgumentException> {
            crypto.rsaEncrypt(plainRsa, "-----BEGIN PUBLIC KEY-----\nNOT_VALID_ASN1\n-----END PUBLIC KEY-----")
        }

        // 4. Zlib empty, roundtrip, cross-platform vector, corrupt/truncated, and >16MB bomb
        assertContentEquals(ByteArray(0), crypto.zlibInflate(ByteArray(0)))
        val emptyDeflated = crypto.zlibDeflate(ByteArray(0))
        assertEquals("789c030000000001", emptyDeflated.toHex())
        assertContentEquals(ByteArray(0), crypto.zlibInflate(emptyDeflated))

        val sampleBytes = ("KiraStream iOS Native Zlib Vector 1234567890 ".repeat(8)).encodeToByteArray()
        val expectedZlib = Base64.decode("eJzzzixKDC4pSk3MVcj0D1bwSyzJLEtViMrJTFIIS00uyS9SMDQyNjE1M7ewNFDwHlVMrmIAMo9xsQ==")
        assertContentEquals(sampleBytes, crypto.zlibInflate(expectedZlib))
        assertContentEquals(sampleBytes, crypto.zlibInflate(crypto.zlibDeflate(sampleBytes)))

        // Corrupt / truncated streams throw deterministically without spinning
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(byteArrayOf(0x78, 0x9C.toByte(), 0x01, 0x02))
        }
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(byteArrayOf(0x00, 0x01, 0x02, 0x03))
        }

        // >16MB decompression bomb throws deterministically
        val bombCompressed = crypto.zlibDeflate(ByteArray(17 * 1024 * 1024))
        assertFailsWith<IllegalArgumentException> {
            crypto.zlibInflate(bombCompressed)
        }
    }

    @Test
    fun quickJsCInterop_activeSlotSurvivesValidateAndProbeClose(): Unit = runBlocking {
        assertFalse(needsJniReanchorWorkaround, "iOS must not use JVM JNI re-anchor workaround")

        val mockEngine = MockEngine {
            respond(
                """{"url":"https://cdn.example.com/ios-quickjs-ok.mp3"}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val sandbox = QuickJsSandboxAdapter(httpClient = HttpClient(mockEngine))
        try {
            val script = """
                /*!
                 * @name IosQuickJsCheck
                 * @version 1.0.0
                 */
                const { EVENT_NAMES, on, send, request, utils } = globalThis.lx;
                on(EVENT_NAMES.request, ({ source, info }) => {
                    const hash = utils.crypto.md5(source + ":" + info.musicInfo.songmid);
                    return utils.zlib.deflate(utils.buffer.from(hash, "utf8"))
                        .then((zipped) => utils.zlib.inflate(zipped))
                        .then((unzippedBuf) => {
                            const unzipped = utils.buffer.bufToString(unzippedBuf, "utf8");
                            if (unzipped !== hash) {
                                throw new Error("zlib mismatch: " + unzipped + " != " + hash);
                            }
                            return new Promise((resolve, reject) => {
                                request("https://api.example.com/ios?h=" + hash, {}, (err, resp, body) => {
                                    if (err) reject(err);
                                    else resolve(body.url);
                                });
                            });
                        });
                });
                send(EVENT_NAMES.inited, {
                    sources: {
                        wy: { type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"] }
                    }
                });
            """.trimIndent()

            val validation = sandbox.validateScript(script)
            val record = LxScriptRecord(
                id = "ios_qjs_1",
                metadata = validation.metadata,
                rawScript = script,
                supportedSources = validation.supportedSources,
                isActive = true,
            )
            val track = AudioTrack(
                key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ios_song_1"),
                title = "iOS Song",
                artist = "Artist",
                extra = mapOf("songmid" to "ios_song_1"),
            )

            // 1. Prime active slot
            val first = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/ios-quickjs-ok.mp3", first.url)

            // 2. Run ephemeral validateScript & probeScript (both close temporary QuickJs runtimes)
            sandbox.validateScript(script)
            val probeResults = sandbox.probeScript(record, listOf(track to AudioQuality.Q320K))
            assertEquals(1, probeResults.size)
            assertTrue(probeResults.first().reachable, "Probe result should be reachable: $probeResults")

            // 3. Active slot MUST still resolve cleanly without JNI re-anchor
            val second = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/ios-quickjs-ok.mp3", second.url)

            // 4. V-15.a: Corrupt .js syntax rejected cleanly without polluting active slot
            assertFailsWith<Throwable> {
                sandbox.validateScript("const broken = {{{ syntax error ;;;")
            }
            val afterCorrupt = sandbox.resolveMusicUrl(record, track, AudioQuality.Q320K)
            assertEquals("https://cdn.example.com/ios-quickjs-ok.mp3", afterCorrupt.url)
        } finally {
            sandbox.close()
        }
    }

    @Test
    fun musicPlaybackController_iosRegression_qualitySwitch_repeatOneEndOfTrack_dismissPause_andOfflineQuality(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val focus = InMemoryMediaFocusCoordinator()
            val lock = PlatformLock()
            var lastStartPos = 0L
            var lastUri = ""
            var lastOfflineFlag = false
            var currentPos = 45_000L
            var resolveInvocations = 0

            val backend = object : MusicPlayerBackend {
                override fun playMedia(
                    track: AudioTrack,
                    uri: String,
                    headers: Map<String, String>,
                    customCacheKey: String?,
                    isOfflineLocalFile: Boolean,
                    startPositionMs: Long,
                ) {
                    lock.withLock {
                        lastStartPos = startPositionMs
                        lastUri = uri
                        lastOfflineFlag = isOfflineLocalFile
                        currentPos = startPositionMs
                    }
                }
                override fun setPlayWhenReady(play: Boolean) = Unit
                override fun seekTo(positionMs: Long) { lock.withLock { currentPos = positionMs } }
                override fun stopAndClear() = Unit
                override fun currentPositionMs(): Long = lock.withLock { currentPos }
                override fun currentDurationMs(): Long = 180_000L
            }

            val scriptFlow = MutableStateFlow(
                listOf(
                    LxScriptRecord(
                        id = "s_ios",
                        metadata = LxScriptMetadata("IosRegSource"),
                        rawScript = "/* @name IosRegSource */",
                        supportedSources = listOf(
                            LxPlatformCapability(
                                "wy",
                                listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC),
                            ),
                        ),
                        isActive = true,
                    ),
                ),
            )
            val scriptStore = object : LxScriptStore {
                override fun observeScripts(): Flow<List<LxScriptRecord>> = scriptFlow
                override fun observeActiveScript(): Flow<LxScriptRecord?> = scriptFlow.map { it.firstOrNull(LxScriptRecord::isActive) }
                override suspend fun getScripts(): List<LxScriptRecord> = scriptFlow.value
                override suspend fun getActiveScript(): LxScriptRecord? = scriptFlow.value.firstOrNull(LxScriptRecord::isActive)
                override suspend fun getScriptById(id: String): LxScriptRecord? = scriptFlow.value.firstOrNull { it.id == id }
                override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) = Unit
                override suspend fun setActiveScript(scriptId: String?) = Unit
                override suspend fun deleteScript(scriptId: String) = Unit
            }

            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) =
                    LxScriptValidationResult(LxScriptMetadata("IosRegSource"), emptyList())
                override suspend fun resolveMusicUrl(
                    script: LxScriptRecord,
                    track: AudioTrack,
                    quality: AudioQuality,
                ): ResolvedAudioStream {
                    lock.withLock { resolveInvocations += 1 }
                    if (quality == AudioQuality.FLAC) {
                        throw IllegalStateException("FLAC unavailable for test")
                    }
                    return ResolvedAudioStream(
                        url = "https://cdn.example.com/${track.key.trackId}/${quality.code}.mp3",
                        quality = quality,
                    )
                }
                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }

            val kv = object : KeyValueStore {
                private val map = mutableMapOf<String, Any>()
                override fun getString(key: String, default: String?): String? = lock.withLock { map[key] as? String ?: default }
                override fun putString(key: String, value: String) { lock.withLock { map[key] = value } }
                override fun getInt(key: String, default: Int): Int = lock.withLock { map[key] as? Int ?: default }
                override fun putInt(key: String, value: Int) { lock.withLock { map[key] = value } }
                override fun getFloat(key: String, default: Float): Float = lock.withLock { map[key] as? Float ?: default }
                override fun putFloat(key: String, value: Float) { lock.withLock { map[key] = value } }
                override fun getBoolean(key: String, default: Boolean): Boolean = lock.withLock { map[key] as? Boolean ?: default }
                override fun putBoolean(key: String, value: Boolean) { lock.withLock { map[key] = value } }
                override fun remove(key: String) { lock.withLock { map.remove(key) } }
            }

            val offlineMap = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
            val offlineStore = object : OfflineDownloadStore {
                override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
                    offlineMap.map { m -> m.values.filter { domainId == null || it.domainId == domainId } }
                override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
                    offlineMap.map { m -> m.values.filter { it.domainId == domainId && it.groupId == groupId } }
                override suspend fun findById(id: String): OfflineDownloadItem? = offlineMap.value[id]
                override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
                    offlineMap.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
                override suspend fun upsert(item: OfflineDownloadItem) { offlineMap.value = offlineMap.value + (item.id to item) }
                override suspend fun deleteById(id: String) { offlineMap.value = offlineMap.value - id }
            }

            val tempRoot = "${NSTemporaryDirectory()}kira_ios_ctrl_${NSUUID().UUIDString}"
            val filePort = createPlatformMusicOfflineFilePort(tempRoot)
            try {
                val prefs = MusicPreferences(kv)
                prefs.setPreferredQuality(AudioQuality.Q128K)
                val provider = LxScriptProvider(scriptStore, { sandbox }, prefs)
                val offlineMgr = MusicOfflineManager(
                    store = offlineStore,
                    filePort = filePort,
                    sourceProvider = provider,
                    httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                    scope = scope,
                )
                val lyricsRepo = MusicLyricsRepository(
                    lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                    platformLyricsLookup = { null },
                )
                val controller = MusicPlaybackController(
                    sourceProvider = provider,
                    lyricsRepository = lyricsRepo,
                    offlineManager = offlineMgr,
                    preferences = prefs,
                    mediaFocusCoordinator = focus,
                    backend = backend,
                    scope = scope,
                    pollIntervalMs = 50L,
                )

                val track = AudioTrack(
                    key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ios_reg_1"),
                    title = "Reg Track",
                    artist = "Artist",
                    durationMs = 180_000L,
                )

                // 1. Play online at 128k, advance to 45s, switch to 320k preserving progress (V-13.a)
                controller.playTrack(track, listOf(track))
                repeat(50) { if (controller.state.value.isPlaying) return@repeat; delay(20L) }
                assertTrue(controller.state.value.isPlaying)
                lock.withLock { currentPos = 45_000L }

                controller.switchQuality(AudioQuality.Q320K)
                repeat(50) { if (controller.state.value.activeQuality == AudioQuality.Q320K && !controller.state.value.isResolving) return@repeat; delay(20L) }
                assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
                assertEquals(45_000L, lock.withLock { lastStartPos })

                // 2. V-15.a: Online quality switch failure (FLAC) preserves original playing stream!
                val uriBeforeFail = lock.withLock { lastUri }
                controller.switchQuality(AudioQuality.FLAC)
                repeat(50) { if (!controller.state.value.isResolving && (controller.state.value.error != null || controller.state.value.statusNotice != null)) return@repeat; delay(20L) }
                assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)
                assertEquals(uriBeforeFail, lock.withLock { lastUri })
                assertTrue(controller.state.value.isPlaying)

                // 3. V-13.a: Dismiss mini player while playing -> pause clears dismissedWhilePlaying
                controller.dismissMiniPlayer()
                assertTrue(controller.state.value.dismissedWhilePlaying)
                controller.pause()
                assertFalse(controller.state.value.dismissedWhilePlaying)
                controller.resume()

                // 4. V-13.a: REPEAT_ONE + END_OF_TRACK stops cleanly on track completion
                controller.setPlayMode(PlayMode.REPEAT_ONE)
                controller.setSleepTimer(SleepTimerPreset.END_OF_TRACK)
                controller.onBackendPlaybackStateChanged(isBuffering = false, ended = true, durationMs = 180_000L)
                delay(40L)
                assertFalse(controller.state.value.isPlaying)
                assertEquals(SleepTimerPreset.OFF, controller.state.value.sleepTimer.preset)

                // 5. V-15.a: Offline track quality tap performs ZERO network resolve calls
                filePort.ensureTracksDir()
                val offBytes = "fake-mp3-data".encodeToByteArray()
                filePort.truncatePart("off_reg.part")
                filePort.appendPart("off_reg.part", offBytes, offBytes.size)
                assertTrue(filePort.atomicMovePartToFinal("off_reg.part", "off_reg.mp3"))
                val offTrack = AudioTrack(
                    key = AudioTrackKey(SourceProviderId.LX_SCRIPT, "wy", "ios_off_1"),
                    title = "Offline Song",
                    artist = "Artist",
                    durationMs = 120_000L,
                )
                val offPayload = MusicOfflinePayload(
                    track = offTrack,
                    quality = AudioQuality.Q320K,
                    localFilePath = filePort.absoluteFinalPath("off_reg.mp3"),
                    mimeType = "audio/mpeg",
                )
                offlineStore.upsert(
                    OfflineDownloadItem(
                        id = MusicOfflineManager.itemIdFor(offTrack.key),
                        domainId = MusicDomainId,
                        groupId = "wy",
                        groupTitle = "WY",
                        itemKey = offTrack.key.serialized,
                        title = offTrack.title,
                        state = DownloadState.COMPLETED,
                        downloadedBytes = offBytes.size.toLong(),
                        totalBytes = offBytes.size.toLong(),
                        localRef = Json.encodeToString(offPayload),
                    ),
                )

                val resolvesBeforeOffline = lock.withLock { resolveInvocations }
                controller.playTrack(offTrack, listOf(offTrack))
                repeat(50) { if (controller.state.value.currentTrack?.key == offTrack.key && controller.state.value.isOfflinePlayback) return@repeat; delay(20L) }
                assertTrue(controller.state.value.isOfflinePlayback)
                assertTrue(lock.withLock { lastOfflineFlag })

                controller.switchQuality(AudioQuality.FLAC)
                delay(60L)
                assertEquals(
                    resolvesBeforeOffline,
                    lock.withLock { resolveInvocations },
                    "Offline quality tap must perform ZERO network resolves",
                )
            } finally {
                NSFileManager.defaultManager.removeItemAtPath(tempRoot, error = null)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun musicOfflineFilePort_enforcesPathGuards_atomicMove_andExcludeFromBackup() {
        val tempRoot = "${NSTemporaryDirectory()}kira_ios_offline_${NSUUID().UUIDString}"
        val port = createPlatformMusicOfflineFilePort(tempRoot)
        try {
            // 1. Path traversal / separator guards
            assertFailsWith<IllegalArgumentException> { port.partLength("../evil.part") }
            assertFailsWith<IllegalArgumentException> { port.finalExists("a/b.mp3") }
            assertFailsWith<IllegalArgumentException> { port.absoluteFinalPath("a\\b.mp3") }
            assertFailsWith<IllegalArgumentException> { port.appendPart("../escape.part", byteArrayOf(1), 1) }

            // 2. Empty write safety + chunked append + atomic move
            port.ensureTracksDir()
            port.appendPart("track1.part", ByteArray(0), 0)
            assertEquals(0L, port.partLength("track1.part"))

            port.truncatePart("track1.part")
            val chunk1 = "hello-".encodeToByteArray()
            val chunk2 = "offline-ios".encodeToByteArray()
            port.appendPart("track1.part", chunk1, chunk1.size)
            port.appendPart("track1.part", chunk2, chunk2.size)
            assertEquals((chunk1.size + chunk2.size).toLong(), port.partLength("track1.part"))
            assertTrue(port.listPartFileNames().contains("track1.part"))

            assertTrue(port.atomicMovePartToFinal("track1.part", "track1.mp3"))
            assertFalse(port.listPartFileNames().contains("track1.part"))
            assertTrue(port.finalExists("track1.mp3"))
            assertEquals((chunk1.size + chunk2.size).toLong(), port.finalLength("track1.mp3"))

            // 3. Verify NSURLIsExcludedFromBackupKey == true on root and tracks directories
            assertTrue(isExcludedFromBackup(tempRoot), "Offline root dir must set NSURLIsExcludedFromBackupKey=true")
            assertTrue(isExcludedFromBackup("$tempRoot/tracks"), "Offline tracks dir must set NSURLIsExcludedFromBackupKey=true")

            port.deleteFinal("track1.mp3")
            assertFalse(port.finalExists("track1.mp3"))
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(tempRoot, error = null)
        }
    }

    private fun isExcludedFromBackup(path: String): Boolean = memScoped {
        val url = NSURL.fileURLWithPath(path)
        val outVal = alloc<ObjCObjectVar<Any?>>()
        val ok = url.getResourceValue(outVal.ptr, forKey = NSURLIsExcludedFromBackupKey, error = null)
        if (!ok) return false
        (outVal.value as? NSNumber)?.boolValue == true
    }

    private fun decryptWithTestPrivateKey(cipherBytes: ByteArray): ByteArray {
        val privDer = Base64.decode(TEST_RSA_PRIV_PKCS1_DER_B64)
        return memScoped {
            val keyData = privDer.usePinned { pinned ->
                CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), privDer.size.convert())
            } ?: error("Failed to create private key CFData")
            val attrs = CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                2,
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            ) ?: run {
                CFRelease(keyData)
                error("Failed to create key attributes")
            }
            var secKey: platform.Security.SecKeyRef? = null
            var cipherRef: CFDataRef? = null
            var plainRef: CFDataRef? = null
            val keyErr = alloc<CFErrorRefVar>()
            val decErr = alloc<CFErrorRefVar>()
            try {
                CFDictionarySetValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
                CFDictionarySetValue(attrs, kSecAttrKeyClass, kSecAttrKeyClassPrivate)
                secKey = SecKeyCreateWithData(keyData, attrs, keyErr.ptr)
                    ?: error("Failed to import test private key")
                cipherRef = cipherBytes.usePinned { pinned ->
                    CFDataCreate(kCFAllocatorDefault, pinned.addressOf(0).reinterpret(), cipherBytes.size.convert())
                } ?: error("Failed to create cipher CFData")
                plainRef = SecKeyCreateDecryptedData(
                    secKey,
                    kSecKeyAlgorithmRSAEncryptionPKCS1,
                    cipherRef,
                    decErr.ptr,
                ) ?: error("RSA decryption failed")
                val len = CFDataGetLength(plainRef).toInt()
                if (len <= 0) return@memScoped ByteArray(0)
                val ptr: CPointer<UByteVar> = CFDataGetBytePtr(plainRef) ?: return@memScoped ByteArray(0)
                val out = ByteArray(len)
                out.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, len.convert()) }
                out
            } finally {
                if (keyErr.value != null) CFRelease(keyErr.value)
                if (decErr.value != null) CFRelease(decErr.value)
                if (plainRef != null) CFRelease(plainRef)
                if (cipherRef != null) CFRelease(cipherRef)
                if (secKey != null) CFRelease(secKey)
                CFRelease(attrs)
                CFRelease(keyData)
            }
        }
    }

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        val chars = "0123456789abcdef"
        for (b in this@toHex) {
            val v = b.toInt() and 0xFF
            append(chars[v ushr 4])
            append(chars[v and 0x0F])
        }
    }

    private companion object {
        // Test-only ephemeral 2048-bit RSA keypair generated solely for unit-test encryption roundtrip verification.
        private const val TEST_RSA_SPKI_PEM = """
-----BEGIN PUBLIC KEY-----
MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEArWQC4T/BC5Fy/7CucMdD
jypDJZpCstZs5PRCm0igMfkWLijPrknPeNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlk
Erlgq9Q6ZNGCiHYdzAa21BopZeLSdZBvjDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pY
r+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQAUxINrTcS4LmBuDS0VgZz2Av8MjPjBCy
k7ACPRMvHxFVblBsq9lBpA2r0AjeIAxhfp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1
SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjD
YwIDAQAB
-----END PUBLIC KEY-----
"""
        private const val TEST_RSA_PKCS1_PEM = """
-----BEGIN RSA PUBLIC KEY-----
MIIBCgKCAQEArWQC4T/BC5Fy/7CucMdDjypDJZpCstZs5PRCm0igMfkWLijPrknP
eNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlkErlgq9Q6ZNGCiHYdzAa21BopZeLSdZBv
jDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pYr+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQ
AUxINrTcS4LmBuDS0VgZz2Av8MjPjBCyk7ACPRMvHxFVblBsq9lBpA2r0AjeIAxh
fp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz
3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjDYwIDAQAB
-----END RSA PUBLIC KEY-----
"""
        private const val TEST_RSA_PRIV_PKCS1_DER_B64 =
            "MIIEogIBAAKCAQEArWQC4T/BC5Fy/7CucMdDjypDJZpCstZs5PRCm0igMfkWLijPrknPeNg5OQEnbLwwhP8tK/ulq4cbMmE0RQlkErlgq9Q6ZNGCiHYdzAa21BopZeLSdZBvjDCk7Y8AK0k7CDndVyb6/6f/KQWEP3pYr+HeSxMZ1y7y8SbsM27pg1qimLHyMQCQAUxINrTcS4LmBuDS0VgZz2Av8MjPjBCyk7ACPRMvHxFVblBsq9lBpA2r0AjeIAxhfp9k4B0UjCBmnbORkXj6lNweTz/r0Wv1SiGup/Zf6cZqEZ+8sHUoZMq3gS7q9Gjz3cKtirqk8B/JtbzgeQSZ7Cb8IBW6tpjDYwIDAQABAoIBAE+RB2lKElI2qqj+8O274xq9cBa/VUAv+cSO+km76BdGkJEaFUOLh3OS9Z9dEjRpn3JIjvgSAJJX63kQ9iWAC7Yz71KqjylYoyfv2/iWVCu83aZtkdp1L1sLr4N8Db3PWxGJTDMEJkZPV14BtBBVGoGLirC00TTXzJAxJk7r5Khrm2XHd/I9snz4PwPTqXTdfJUOOuSak2ZH4XJ7o4+QAJWJtNKiiLc7qp/IfUSEtNRi/lxqlgkQrrj5J141tinl6JLD+BswUt1yLhbmwoqfKG6Tl+l+IMGnqKOPr6ZlYVDwVYfKu9g6aKXvd/ADHGX0bXiJ9YFHcXTRyND6vte2C2ECgYEA3zvkJ7PfX5lXZu1RnwHLKc0rokzNSQHOPiKkM5PpvS3Y8JmA6IlhCicLNNyK8rmacV5vBaJrywNWKwxfVbOUGVEK+zow5ifv11FbHoKkkpVTjMnLLF5/ktBgUvtdO2gxYcTDIBjN3Yq/qKovvpBgGcTLZxRrEP13GyZRvISLyZkCgYEAxtc86dEQdvNdh+O15nmD1OxxYXTiUopuUHE66USl00APVRZ58/dJsASgV5YWEHXDtu7k/R0gFl+1BfD6+uUuA+rY4Pv5flImuhp4kFj/B77mjvybyIu7nE4ZO7kaPlhL/OIYK5nSAFes8YHpGAr+MJJGHthgYHZlq96DSJ+dKlsCgYBbwchkMWEtcGAmpIGaNCiIBBddXOg8jAt0KtUHhlLbOc8kBlSgQGesvqOylLxgTL4Yv1IvJLXd+n8errU5CtljFpbG8QJMeDnzbTNg9R4kSlDPW9qxYB5cAF63fS6zTn6Ny0zREqD74R4qe9moILv/m45nzlK75xNgC34pWOoEcQKBgCv5ojEb2YZVIFRTWgFU0oEeoZyqGvuiPe9we1Tnp7zmp/1rcSExiYxyGXwFZ2/Qe65TezU3YcdQ91oPB5LBaMHZCIoJcA4t4P67p/pUlGKEJ71rxJA/xwg0hYQd1d3/7R5KaooKBNWqjkcDMiftFnZrgzKDLB1pUecG2QYQttONAoGAOtMRsi0G4AXDY5FvwP2XZ+SKbjbktJAjeuXcCx9YJf3YwIwxduU9ovHipxi1I+QeYC9Ihm1YlqWsx8SkeHnXGy5pTbVXK+UtZ/CEr69Q4bJdc+cbjotghE8Tme/GVndfOqZ66pCqKqHUOzEoLJcVlKMV8JU30i6JpRX5hnbFulo="
    }
}
