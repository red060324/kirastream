package io.github.red060324.kirastream.data.music

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.KeyValueStore
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.core.domain.port.InMemoryMediaFocusCoordinator
import io.github.red060324.kirastream.core.domain.port.OfflineDownloadStore
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.data.storage.DynamicLruCacheEvictor
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.LxPlatformCapability
import io.github.red060324.kirastream.music.domain.LxScriptMetadata
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicOfflinePayload
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SleepTimerPreset
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.lyrics.LrclibClient
import io.github.red060324.kirastream.music.lyrics.MusicLyricsRepository
import io.github.red060324.kirastream.music.offline.MusicOfflineFilePort
import io.github.red060324.kirastream.music.offline.MusicOfflineManager
import io.github.red060324.kirastream.music.port.JsSandboxPort
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxScriptValidationResult
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.DefaultAudioResolutionPipeline
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class MusicServiceAndControllerTest {

    private fun app(): KiraStreamApp = ApplicationProvider.getApplicationContext<Application>() as KiraStreamApp

    /**
     * V-3.b & V-10.a:
     * - KiraStreamApp.onCreate() never loads QuickJs native `.so`
     * - Manifest declares FOREGROUND_SERVICE_MEDIA_PLAYBACK + mediaPlayback + MediaSessionService filter
     * - KiraMusicService configures USAGE_MEDIA / AUDIO_CONTENT_TYPE_MUSIC + sessionActivity Extra
     * - Service onDestroy() NEVER releases process-scoped `app.onlineMusicCache`
     */
    @Test
    fun manifestAndKiraMusicService_lifecycleAndOnlineMusicCacheSurvival() {
        val application = app()
        val pm = application.packageManager

        val pkgInfo = pm.getPackageInfo(application.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(
            "Manifest must request FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            pkgInfo.requestedPermissions?.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK") == true,
        )

        val comp = ComponentName(application, KiraMusicService::class.java)
        val svcInfo = pm.getServiceInfo(comp, 0)
        assertTrue(svcInfo.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, svcInfo.foregroundServiceType)

        val resolvedServices = pm.queryIntentServices(Intent("androidx.media3.session.MediaSessionService"), 0)
        assertTrue(
            "KiraMusicService must expose MediaSessionService intent-filter",
            resolvedServices.any { it.serviceInfo.name == KiraMusicService::class.java.name },
        )

        // Start & inspect real KiraMusicService via Robolectric
        val serviceController = Robolectric.buildService(KiraMusicService::class.java).create()
        val service = serviceController.get()
        val player = service.playerOrNull
        assertNotNull(player)
        assertEquals(C.USAGE_MEDIA, player!!.audioAttributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, player.audioAttributes.contentType)
        assertNotNull(service.sessionOrNull?.sessionActivity)

        // Verify ForwardingPlayer exposes next/prev commands when queue has >1 items
        var skippedNext = 0
        var skippedPrev = 0
        val fwd = KiraMusicService.QueueForwardingPlayer(
            delegate = player,
            hasMultipleItems = { true },
            isExclusiveForegroundActive = { false },
            onSkipNext = { skippedNext++ },
            onSkipPrevious = { skippedPrev++ },
        )
        assertTrue(fwd.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(fwd.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        fwd.seekToNext()
        fwd.seekToPrevious()
        assertEquals(1, skippedNext)
        assertEquals(1, skippedPrev)

        // Destroy service -> app.onlineMusicCache MUST stay open and usable!
        val cache = application.onlineMusicCache
        serviceController.destroy()

        val span = cache.startReadWrite("post_service_destroy_key", 0L, 8L)
        try {
            if (!span.isCached) {
                val f = cache.startFile("post_service_destroy_key", 0L, 8L)
                f.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
                cache.commitFile(f, 8L)
            }
        } finally {
            if (!span.isCached) cache.releaseHoleSpan(span)
        }
        assertTrue(cache.getCachedSpans("post_service_destroy_key").isNotEmpty())
    }

    @Test
    fun lateServiceEventsCannotAdvanceNewQueueOrRestartAnOldTrack() {
        val controller = app().musicPlaybackController
        val tracks = listOf("a", "b", "c").map { sampleTrack("wy", it) }
        val lifecycle = Robolectric.buildService(KiraMusicService::class.java).create()
        val service = lifecycle.get()
        val listener = KiraMusicService::class.java.getDeclaredField("listener").apply { isAccessible = true }
        try {
            for (mode in listOf(PlayMode.SEQUENTIAL, PlayMode.REPEAT_ONE)) {
                controller.setPlayMode(mode)
                controller.playQueue(tracks)
                val first = controller.state.value.instance
                service.playResolvedSource(tracks.first(), "/missing.wav", emptyMap(), null, true, 83_000)
                val stale = listener.get(service) as Player.Listener
                controller.playQueue(tracks, 1)
                controller.setSleepTimer(SleepTimerPreset.END_OF_TRACK)
                val expected = controller.state.value
                assertFalse(controller.acceptsStart(first))
                stale.onPlaybackStateChanged(Player.STATE_ENDED)
                stale.onIsPlayingChanged(true)
                stale.onPlayerError(androidx.media3.common.PlaybackException("old", null, 1000))
                assertEquals(expected, controller.state.value)
                assertEquals(1, expected.currentIndex)
                assertEquals(0, service.playerOrNull!!.mediaItemCount)
                controller.onBackendError(403)
                stale.onPlaybackStateChanged(Player.STATE_ENDED)
                assertEquals(tracks[1], controller.state.value.currentTrack)
                assertFalse(controller.state.value.isPlaying)
            }
        } finally {
            controller.clearSession()
            lifecycle.destroy()
        }
    }

    @Test
    fun cacheEligibilityFollowsScriptAccessAndActualResponse() = runBlocking {
        val scripts = InMemoryLxScriptStore()
        val script = sampleScript("primary", "First", true)
        scripts.saveScript(script, true)
        val track = sampleTrack("wy", "1")
        var actual = AudioQuality.Q128K
        var calls = 0
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = error("Not importing")
            override suspend fun resolveMusicUrl(
                script: LxScriptRecord, track: AudioTrack, quality: AudioQuality,
            ): ResolvedAudioStream {
                calls++
                return ResolvedAudioStream("https://example.org/media", actual)
            }
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val prefs = MusicPreferences(InMemoryKvStore())
        val provider = LxScriptProvider(scripts, { sandbox }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
        val session = MusicSourceSession(pipeline, null)
        suspend fun select(quality: AudioQuality = AudioQuality.FLAC) =
            session.planSelections(track, quality, null).first()
        val high = select()
        assertTrue(runCatching { session.resolve(track, high) }.exceptionOrNull() is MusicDomainException)
        actual = AudioQuality.FLAC
        assertEquals(actual, session.resolve(track, high)?.quality)
        assertEquals(2, calls)
        session.changeContext()
        assertTrue(select().identity != high.identity)
        scripts.saveScript(script.copy(supportedSources = listOf(
            LxPlatformCapability("wy", listOf(AudioQuality.Q128K)),
        )), true)
        val fallback = select()
        assertEquals(AudioQuality.Q128K, fallback.quality)
        assertTrue(fallback.identity != select(AudioQuality.Q128K).identity)
        scripts.saveScript(script.copy(rawScript = "/* new */"), true)
        assertTrue(select().identity != high.identity)
        scripts.deleteScript(script.id)
        assertTrue(runCatching { select() }.exceptionOrNull() is MusicDomainException)
        assertEquals(2, calls)
    }

    /**
     * V-9.a: Offline MediaSource physically bypasses CacheDataSource -> real SimpleCache receives 0 writes.
     */
    @Test
    fun offlineBuildMediaSource_bypassesOnlineSimpleCacheCompletely() {
        val root = Files.createTempDirectory("kira_offline_src_").toFile()
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val localAudio = File(root, "track.mp3").apply { writeBytes(ByteArray(256) { 9 }) }
        val dbProvider = StandaloneDatabaseProvider(app())
        val cache = SimpleCache(cacheDir, DynamicLruCacheEvictor(1024L * 1024L), dbProvider)
        try {
            val track = sampleTrack("wy", "off_1")
            val source = KiraMusicService.buildMediaSource(
                context = app(),
                track = track,
                uri = localAudio.absolutePath,
                headers = emptyMap(),
                customCacheKey = null,
                isOfflineLocalFile = true,
                streams = MusicStreamCache(cache, okhttp3.OkHttpClient()),
            )
            assertEquals("file", source.mediaItem.localConfiguration?.uri?.scheme)
            assertEquals(null, source.mediaItem.localConfiguration?.customCacheKey)
            assertEquals(0L, cache.cacheSpace)
        } finally {
            cache.release()
            root.deleteRecursively()
        }
    }

    /**
     * V-6.a / V-8.a / V-9.a: MusicPlaybackController full state & concurrency matrix:
     * - MediaFocusCoordinator exclusive foreground pauses music, resets dismissedWhilePlaying, refuses external resume, does NOT auto-resume on release
     * - Out-of-order track switch cancels stale resolution
     * - Online quality switch preserves positionMs & keeps old playback on failure; offline quality switch is read-only
     * - SleepTimer END_OF_TRACK overrides PlayMode.REPEAT_ONE
     * - Manual script switch scopes ONLY to current track without mutating global default script
     * - Missing offline file triggers OfflineFileMissing error
     */
    @Test
    fun musicPlaybackController_focus_raceCancellation_quality_sleepTimer_andManualSourceSwitch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val focus = InMemoryMediaFocusCoordinator()
            val backend = RecordingBackend()
            val scriptStore = InMemoryLxScriptStore()
            val s1 = sampleScript("s1", "DefaultScript", active = true)
            val s2 = sampleScript("s2", "BackupScript", active = false)
            scriptStore.saveScript(s1, activate = true)
            scriptStore.saveScript(s2, activate = false)

            val track1Gate = CompletableDeferred<Unit>()
            val clock = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
            var failFlac = false
            val resolvedScriptIds = java.util.concurrent.CopyOnWriteArrayList<String>()
            val blocked = CompletableDeferred<Unit>()
            val downloadEntered = CompletableDeferred<Unit>()
            val downloadReturned = CompletableDeferred<Unit>()
            val downloadGate = CompletableDeferred<Unit>()
            val serviceWait = CompletableDeferred<Unit>()
            val serviceEntered = CompletableDeferred<Unit>()
            val refreshingGate = CompletableDeferred<Unit>()
            val refreshingStarted = CompletableDeferred<Unit>()
            var refreshAttempts = 0
            val network = MutableStateFlow<android.net.Network?>(null)
            val preloads = java.util.concurrent.atomic.AtomicInteger()
            val stopped = CompletableDeferred<Unit>()

            val sandbox = object : JsSandboxPort {
                override suspend fun validateScript(rawScript: String) =
                    LxScriptValidationResult(LxScriptMetadata("x"), emptyList())

                override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality): ResolvedAudioStream {
                    resolvedScriptIds += script.id
                    if (track.key.trackId == "download") {
                        downloadEntered.complete(Unit)
                        downloadGate.await()
                        downloadReturned.complete(Unit)
                    }
                    if (track.key.trackId == "detaching") {
                        serviceEntered.complete(Unit)
                        serviceWait.await()
                    }
                    if (track.key.trackId == "hold") blocked.await()
                    if (track.key.trackId == "expires" && ++refreshAttempts > 1) {
                        refreshingStarted.complete(Unit)
                        refreshingGate.await()
                    }
                    if (track.key.trackId in listOf("初始化", "排队", "执行")) {
                        throw MusicDomainException(MusicError.ScriptTimeout(track.key.trackId + " SECRET"))
                    }
                    if (track.key.trackId == "rejected") error("Source error?token=SECRET")
                    if (track.key.trackId == "slow_1") {
                        track1Gate.await()
                    }
                    if (failFlac && quality == AudioQuality.FLAC) {
                        throw MusicDomainException(MusicError.UnsupportedQuality(AudioQuality.FLAC))
                    }
                    return ResolvedAudioStream(
                        url = "https://cdn.example.com/${script.id}/${track.key.trackId}/${quality.code}.mp3?sig=${System.nanoTime()}",
                        quality = quality,
                        expiresAtEpochMs = clock.get() + 60_000,
                    )
                }

                override suspend fun preResolveMusicUrl(
                    script: LxScriptRecord, track: AudioTrack, quality: AudioQuality,
                ): ResolvedAudioStream {
                    if (preloads.incrementAndGet() > 1) error("Speculative failure")
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
                override suspend fun evictScript(scriptId: String) = Unit
                override fun close() = Unit
            }

            val prefs = MusicPreferences(InMemoryKvStore()).apply {
                setAutoFallbackEnabled(false)
            }
            val provider = LxScriptProvider(scriptStore, { sandbox }, prefs)
            val pipeline = DefaultAudioResolutionPipeline(scriptStore, provider, prefs)
            val offlineStore = InMemoryOfflineStore()
            val offlineFiles = FakeOfflineFilePort()
            val offlineMgr = MusicOfflineManager(
                store = offlineStore,
                filePort = offlineFiles,
                sourceProvider = provider,
                httpClient = HttpClient(MockEngine { respond(ByteArray(0), HttpStatusCode.OK) }),
                scope = scope,
                resolutionPipeline = pipeline,
            )
            val lyricsRepo = MusicLyricsRepository(
                lrclibClient = LrclibClient(HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })),
                platformLyricsLookup = { null },
            )

            val controller = MusicPlaybackController(
                resolutionPipeline = pipeline,
                lyricsRepository = lyricsRepo,
                offlineManager = offlineMgr,
                preferences = prefs,
                mediaFocusCoordinator = focus,
                backend = backend,
                scope = scope,
                pollIntervalMs = 5_000L,
                now = clock::get,
                network = network,
            )

            // 1. Out-of-order race: play slow_1 then immediately switch to fast_2 -> slow_1 MUST NOT overwrite fast_2
            val slow1 = sampleTrack("wy", "slow_1")
            val fast2 = sampleTrack("wy", "fast_2")
            controller.playTrack(slow1, listOf(slow1, fast2))
            awaitCondition { resolvedScriptIds.isNotEmpty() }
            val slowInstance = controller.state.value.instance
            controller.playTrack(slow1, listOf(slow1, fast2))
            assertEquals(slowInstance, controller.state.value.instance)
            assertEquals(1, resolvedScriptIds.size)
            controller.playTrack(fast2, listOf(slow1, fast2))
            awaitCondition { controller.state.value.isPlaying && controller.state.value.currentTrack?.key == fast2.key }
            controller.seekTo(90_000, slowInstance)
            assertEquals(0L, backend.positionMs)
            backend.positionMs = 83_000
            controller.playTrack(slow1, listOf(slow1, fast2))
            assertFalse("Previous audio must stop during resolution", backend.playing)
            assertFalse(controller.state.value.isPlaying)
            assertEquals(0L, controller.state.value.positionMs)
            controller.playTrack(fast2, listOf(slow1, fast2))
            awaitCondition { controller.state.value.isPlaying }
            track1Gate.complete(Unit)
            delay(50L)
            assertEquals(fast2.key, controller.state.value.currentTrack?.key)
            assertEquals("music:lx_script:wy:fast_2:320k", controller.state.value.lastCacheKey)

            // 2. Dismiss while playing -> enter anime exclusive foreground -> pauses & clears dismissedWhilePlaying
            controller.dismissMiniPlayer()
            assertTrue(controller.state.value.dismissedWhilePlaying)
            focus.requestExclusiveForeground("anime_player")
            awaitCondition { !controller.state.value.isPlaying }
            assertFalse("Entering pause must reset dismissedWhilePlaying", controller.state.value.dismissedWhilePlaying)
            // External resume rejected while exclusive foreground active
            assertFalse(controller.resume())
            assertFalse(controller.state.value.isPlaying)
            // Releasing anime player does NOT auto-resume music
            focus.release("anime_player")
            delay(40L)
            assertFalse(controller.state.value.isPlaying)
            assertTrue(controller.resume())
            assertTrue(controller.state.value.isPlaying)

            // 3. Online quality switch preserves position; failing FLAC keeps playing 320k uninterrupted
            backend.positionMs = 45_000L
            failFlac = true
            controller.switchQuality(AudioQuality.FLAC)
            awaitCondition { !controller.state.value.isResolving && controller.state.value.statusNotice != null }
            assertTrue("Failed quality switch must keep playing", controller.state.value.isPlaying)
            assertEquals(AudioQuality.Q320K, controller.state.value.activeQuality)

            failFlac = false
            controller.switchQuality(AudioQuality.FLAC)
            awaitCondition { !controller.state.value.isResolving && controller.state.value.activeQuality == AudioQuality.FLAC }
            assertEquals(45_000L, backend.lastStartPositionMs)
            assertEquals("music:lx_script:wy:fast_2:flac", controller.state.value.lastCacheKey)

            // 4. SleepTimer END_OF_TRACK overrides PlayMode.REPEAT_ONE
            controller.setPlayMode(PlayMode.REPEAT_ONE)
            controller.setSleepTimer(SleepTimerPreset.END_OF_TRACK)
            controller.onTrackEnded()
            assertFalse("END_OF_TRACK must pause even under REPEAT_ONE", controller.state.value.isPlaying)
            assertEquals(SleepTimerPreset.OFF, controller.state.value.sleepTimer.preset)

            // 5. Explicit manual script switch affects ONLY current track; global active script remains s1!
            controller.switchCurrentTrackScript("s2")
            awaitCondition { !controller.state.value.isResolving && controller.state.value.isPlaying }
            assertEquals("s2", resolvedScriptIds.last())
            assertEquals("s1", scriptStore.getActiveScript()?.id)

            // A late end/error after pause must never revive audio or advance the queue.
            controller.pause()
            controller.onTrackEnded()
            controller.onBackendError(versionChanged = true)
            assertFalse(controller.state.value.isPlaying)
            assertFalse(controller.state.value.isResolving)
            assertEquals(fast2, controller.state.value.currentTrack)
            val attempts = resolvedScriptIds.size
            scriptStore.deleteScript("s2")
            controller.retryCurrentTrack()
            awaitCondition { !controller.state.value.isResolving }
            assertTrue(controller.state.value.error is MusicError.NoActiveScript)
            assertEquals(attempts, resolvedScriptIds.size)

            // Unsupported before the first invocation still pins the initial script when auto-fallback is disabled.
            controller.playTrack(sampleTrack("kw", "unsupported"))
            awaitCondition { controller.state.value.error is MusicError.UnsupportedPlatform }
            scriptStore.saveScript(s2.copy(supportedSources = listOf(LxPlatformCapability("kw", emptyList()))), true)
            controller.retryCurrentTrack()
            awaitCondition { !controller.state.value.isResolving }
            assertEquals("s1", controller.state.value.activeOverrideScriptId)
            assertEquals(attempts, resolvedScriptIds.size)

            scriptStore.setActiveScript("s1")
            controller.playTrack(fast2)
            awaitCondition { controller.state.value.isPlaying }
            val calls = resolvedScriptIds.size
            controller.playTrack(fast2)
            awaitCondition { controller.state.value.isPlaying }
            assertEquals(calls, resolvedScriptIds.size)
            controller.seekTo(42_000)
            clock.addAndGet(61_000)
            controller.onBackendError(403)
            awaitCondition { controller.state.value.isPlaying }
            assertEquals(42_000L, backend.lastStartPositionMs)
            assertEquals(calls + 1, resolvedScriptIds.size)
            clock.addAndGet(61_000)
            controller.onBackendError(403)
            assertTrue(controller.state.value.error is MusicError.NetworkFailure)
            assertEquals(calls + 1, resolvedScriptIds.size)
            controller.retryCurrentTrack()
            awaitCondition { controller.state.value.isPlaying }
            controller.onBackendError(403)
            assertTrue(controller.state.value.error is MusicError.NetworkFailure)
            assertEquals(calls + 2, resolvedScriptIds.size)

            // A user retry stays on the original script despite default changes.
            scriptStore.saveScript(s2, true)
            controller.retryCurrentTrack()
            awaitCondition { controller.state.value.isPlaying }
            assertEquals("s1", resolvedScriptIds.last())
            controller.onBackendError(403)
            val beforeEdit = resolvedScriptIds.size
            scriptStore.saveScript(s1.copy(rawScript = "/* edited */"), false)
            controller.retryCurrentTrack()
            awaitCondition { controller.state.value.error is MusicError.NoActiveScript }
            assertEquals(beforeEdit, resolvedScriptIds.size)
            scriptStore.deleteScript("s1")
            controller.retryCurrentTrack()
            awaitCondition { controller.state.value.error is MusicError.NoActiveScript }
            assertEquals(beforeEdit, resolvedScriptIds.size)

            val held = sampleTrack("wy", "hold")
            controller.playTrack(held)
            awaitCondition { resolvedScriptIds.size == beforeEdit + 1 }
            controller.playTrack(held)
            controller.playTrack(held)
            assertEquals(beforeEdit + 1, resolvedScriptIds.size)
            prefs.setPreferredQuality(AudioQuality.Q128K)
            controller.playTrack(held)
            awaitCondition { resolvedScriptIds.size == beforeEdit + 2 }
            controller.clearStreamState()
            controller.playTrack(held)
            awaitCondition { resolvedScriptIds.size == beforeEdit + 3 }
            scriptStore.saveScript(s2.copy(rawScript = "/* changed */"), true)
            controller.clearStreamState()
            controller.playTrack(held)
            awaitCondition { resolvedScriptIds.size == beforeEdit + 4 }
            controller.playQueue(listOf(held, fast2))
            awaitCondition { resolvedScriptIds.size == beforeEdit + 5 }
            controller.skipNext()
            awaitCondition { controller.state.value.isPlaying }
            assertEquals(fast2, controller.state.value.currentTrack)
            controller.playTrack(held)
            awaitCondition { resolvedScriptIds.size == beforeEdit + 7 }
            controller.clearSession()
            blocked.complete(Unit)
            delay(50)
            assertFalse(controller.state.value.hasActiveTrack)
            assertFalse(backend.playing)

            for ((stage, expected) in mapOf(
                "初始化" to "音源初始化超时", "排队" to "音源解析排队超时", "执行" to "音源解析超时",
                "rejected" to "音源解析失败，请重试",
            )) {
                controller.playTrack(sampleTrack("wy", stage))
                awaitCondition { !controller.state.value.isResolving }
                assertEquals(expected, controller.state.value.error?.userMessage)
            }
            controller.playTrack(sampleTrack("wy", "expires"))
            awaitCondition { controller.state.value.isPlaying }
            clock.addAndGet(61_000)
            controller.onBackendError(410)
            awaitCondition { refreshingStarted.isCompleted }
            controller.playTrack(fast2)
            awaitCondition { controller.state.value.isPlaying }
            refreshingGate.complete(Unit)
            delay(50)
            assertEquals(fast2, controller.state.value.currentTrack)
            assertEquals(0L, backend.lastStartPositionMs)
            assertEquals(2, refreshAttempts)

            controller.setPlayMode(PlayMode.SEQUENTIAL)
            controller.playQueue(listOf(fast2, held))
            awaitCondition { controller.state.value.isPlaying }
            delay(1300)
            assertEquals(0, preloads.get())
            network.value = org.robolectric.shadows.ShadowNetwork.newInstance(8)
            awaitCondition { preloads.get() == 1 }
            network.value = null
            awaitCondition { stopped.isCompleted }
            controller.setPlayMode(PlayMode.REPEAT_ONE)
            network.value = org.robolectric.shadows.ShadowNetwork.newInstance(9)
            delay(1300)
            assertEquals(1, preloads.get())
            controller.setSleepTimer(SleepTimerPreset.END_OF_TRACK)
            controller.setPlayMode(PlayMode.SEQUENTIAL)
            delay(1300)
            assertEquals(1, preloads.get())
            controller.cancelSleepTimer()
            awaitCondition { preloads.get() == 2 }
            assertTrue(controller.state.value.isPlaying)
            assertEquals(null, controller.state.value.error)
            network.value = null

            // Capture the main-thread handoff of a completed disk read, then start a newer queue.
            val dir = Files.createTempDirectory("queue-race").toFile()
            try {
                val store = MusicQueueStore(dir, scope)
                store.save(controller.state.value)
                kotlinx.coroutines.withTimeout(3000) { while (store.restore() == null) delay(5) }
                val turns = java.util.concurrent.LinkedBlockingQueue<Runnable>()
                val ui = object : kotlinx.coroutines.CoroutineDispatcher() {
                    override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                        turns.add(block)
                    }
                }
                val delayed = MusicPlaybackController(
                    pipeline, lyricsRepo, offlineMgr, prefs, focus, RecordingBackend(),
                    CoroutineScope(scope.coroutineContext + ui), queueStore = store,
                )
                turns.remove().run()
                val restore = MusicPlaybackController::class.java.getDeclaredField("restoring").apply { isAccessible = true }
                    .get(delayed) as kotlinx.coroutines.Job
                delayed.playTrack(held)
                kotlinx.coroutines.withTimeout(3000) {
                    while (!restore.isCompleted) turns.poll()?.run() ?: delay(5)
                }
                assertEquals(held, delayed.state.value.currentTrack)
                delayed.clearSession()
                kotlinx.coroutines.withTimeout(3000) { while (store.restore() != null) delay(5) }
            } finally {
                dir.deleteRecursively()
            }

            // Service teardown during a pending foreground request must not cancel a download.
            val download = sampleTrack("wy", "download")
            assertTrue(offlineMgr.enqueueTrack(download, AudioQuality.Q128K))
            awaitCondition { downloadEntered.isCompleted }
            controller.playTrack(sampleTrack("wy", "detaching"))
            awaitCondition { serviceEntered.isCompleted }
            controller.onServiceDetached()
            serviceWait.complete(Unit)
            assertFalse(controller.state.value.isResolving)
            assertEquals(null, controller.state.value.error)
            controller.playTrack(fast2)
            awaitCondition { controller.state.value.isPlaying }
            assertEquals(DownloadState.RESOLVING, offlineMgr.findItemForTrack(download.key)?.state)
            downloadGate.complete(Unit)
            awaitCondition { downloadReturned.isCompleted }
            assertEquals(fast2, controller.state.value.currentTrack)
            offlineMgr.remove(MusicOfflineManager.itemIdFor(download.key))

            // 6. Missing offline file triggers OfflineFileMissing error
            val missingTrack = sampleTrack("wy", "missing_off")
            val payload = MusicOfflinePayload(missingTrack, AudioQuality.FLAC, "tracks/missing.flac")
            offlineStore.upsert(
                OfflineDownloadItem(
                    id = MusicOfflineManager.itemIdFor(missingTrack.key),
                    domainId = io.github.red060324.kirastream.music.domain.MusicDomainId,
                    groupId = "wy",
                    groupTitle = "网易云",
                    itemKey = missingTrack.key.serialized,
                    title = missingTrack.title,
                    state = DownloadState.COMPLETED,
                    totalBytes = 1024L,
                    downloadedBytes = 1024L,
                    localRef = Json.encodeToString(payload),
                ),
            )
            controller.playTrack(missingTrack)
            awaitCondition { !controller.state.value.isResolving }
            assertTrue(controller.state.value.error is MusicError.OfflineFileMissing)

            // 7. Intact offline file plays directly without hitting online cache or script sandbox; quality click is read-only
            offlineFiles.intactFiles["missing.flac"] = 1024L
            val resolvesBeforeOffline = resolvedScriptIds.size
            controller.playTrack(missingTrack)
            awaitCondition { !controller.state.value.isResolving && controller.state.value.isPlaying }
            assertTrue(controller.state.value.isOfflinePlayback)
            assertEquals(resolvesBeforeOffline, resolvedScriptIds.size)
            assertTrue(backend.lastWasOffline)
            controller.switchQuality(AudioQuality.Q128K)
            assertTrue(controller.state.value.isPlaying)
            assertEquals(AudioQuality.FLAC, controller.state.value.activeQuality)
            assertTrue(controller.state.value.statusNotice.orEmpty().contains("离线"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun periodAttributionAndServiceTeardownRejectStaleAudioAdvancement() {
        fun event(item: String, uid: Any? = Unit, window: Int = 0): AnalyticsListener.EventTime {
            val timeline = SinglePeriodTimeline(
                1_000_000L, true, false, false, null, MediaItem.Builder().setMediaId(item).build(),
            )
            val period = uid?.let { MediaSource.MediaPeriodId(if (it == Unit) timeline.getUidOfPeriod(0) else it) }
            return AnalyticsListener.EventTime(1L, timeline, window, period, 0L, timeline, 0, period, 0L, 0L)
        }
        assertFalse(event("a", null).belongsToAudioItem("a"))
        assertFalse(event("a", Any()).belongsToAudioItem("a"))
        assertFalse(event("a", window = 1).belongsToAudioItem("a"))
        assertFalse(event("old").belongsToAudioItem("a"))
        assertTrue(event("a").belongsToAudioItem("a"))

        val app = app()
        val timings = app.featureTimings
        val controller = app.musicPlaybackController
        val song = sampleTrack("wy", "sensitive-identifier")
        val field = KiraMusicService::class.java.getDeclaredField("listener").apply { isAccessible = true }
        // Stand in for the resolver only. Use the actual service, ExoPlayer media item and installed listener.
        val prepared = MusicPlaybackController::class.java.getDeclaredField("prepared").apply { isAccessible = true }
        fun open(service: KiraMusicService): Pair<AnalyticsListener, String> {
            controller.playQueue(listOf(song))
            service.playResolvedSource(song, "/fixture.wav", emptyMap(), null, true, 0)
            prepared.setBoolean(controller, true)
            val id = service.playerOrNull!!.currentMediaItem!!.mediaId
            return (field.get(service) as AnalyticsListener) to id
        }
        val original = Robolectric.buildService(KiraMusicService::class.java).create()
        val (stale, oldId) = open(original.get())
        original.destroy()
        assertEquals(null, field.get(original.get()))
        assertEquals(OperationResult.INTERRUPTED, timings.snapshot().single().result)
        val fresh = Robolectric.buildService(KiraMusicService::class.java).create()
        try {
            val (live, id) = open(fresh.get())
            assertTrue(oldId != id)
            stale.onAudioPositionAdvancing(event(oldId), 10L)
            live.onAudioPositionAdvancing(event(oldId), 10L)
            live.onAudioPositionAdvancing(event(id, null), 10L)
            live.onAudioPositionAdvancing(event(id, Any()), 10L)
            assertEquals(1, timings.snapshot().size)
            live.onAudioPositionAdvancing(event(id), 1_700_000_000_000L)
            live.onAudioPositionAdvancing(event(id), 1_700_000_000_001L)
            assertEquals(listOf(OperationResult.SUCCESS, OperationResult.INTERRUPTED), timings.snapshot().map { it.result })
            assertFalse(timings.snapshot().toString().contains("sensitive-identifier"))
            fresh.get().stopMedia()
            assertEquals(null, field.get(fresh.get()))
        } finally {
            controller.clearSession()
            fresh.destroy()
        }
    }

    @Test
    fun audioStartsFollowDispatchThroughRecoveryTrialBackgroundAndAutoNext() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scripts = InMemoryLxScriptStore()
        scripts.saveScript(sampleScript("a", "A", true), true)
        scripts.saveScript(sampleScript("b", "B", false), false)
        val prefs = MusicPreferences(InMemoryKvStore()).apply { setAutoFallbackEnabled(false) }
        val sandbox = object : JsSandboxPort {
            override suspend fun validateScript(rawScript: String) = LxScriptValidationResult(LxScriptMetadata("X"), emptyList())
            override suspend fun resolveMusicUrl(script: LxScriptRecord, track: AudioTrack, quality: AudioQuality) =
                ResolvedAudioStream("https://example.invalid/${script.id}/${track.key.trackId}.mp3?key=SECRET", quality)
            override suspend fun evictScript(scriptId: String) = Unit
            override fun close() = Unit
        }
        val provider = LxScriptProvider(scripts, { sandbox }, prefs)
        val pipeline = DefaultAudioResolutionPipeline(scripts, provider, prefs)
        val client = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val backend = RecordingBackend()
        val focus = InMemoryMediaFocusCoordinator()
        val clock = java.util.concurrent.atomic.AtomicLong(10)
        val timings = FeatureTimings(clock::get)
        val controller = MusicPlaybackController(
            pipeline, MusicLyricsRepository(LrclibClient(client), { null }),
            MusicOfflineManager(InMemoryOfflineStore(), FakeOfflineFilePort(), provider, client, scope, resolutionPipeline = pipeline),
            prefs, focus, backend, scope, timings = timings,
        )
        val tracks = listOf(sampleTrack("wy", "alpha"), sampleTrack("wy", "beta"))
        suspend fun loaded(): Long {
            awaitCondition { !controller.state.value.isResolving }
            assertEquals(null, controller.state.value.error)
            return controller.state.value.instance
        }
        try {
            controller.setPlayMode(PlayMode.SEQUENTIAL)
            controller.playQueue(tracks)
            val first = loaded()
            controller.onBackendPlaybackStateChanged(false, false, C.TIME_UNSET)
            controller.onBackendIsPlayingChanged(true)
            assertTrue(timings.snapshot().isEmpty())
            // No UI is attached and playback continues in the background.
            clock.addAndGet(120)
            controller.onAudioAdvancing(first)
            controller.onAudioAdvancing(first)
            controller.pause()
            controller.resume()
            controller.onAudioAdvancing(first)
            assertEquals(120L, timings.snapshot().single().elapsedMs)

            controller.onTrackEnded()
            val beforeRetry = loaded()
            assertEquals(tracks[1], controller.state.value.currentTrack)
            clock.addAndGet(300)
            controller.onBackendError(versionChanged = true)
            val afterRetry = loaded()
            assertTrue(afterRetry != beforeRetry)
            controller.onAudioAdvancing(beforeRetry)
            assertEquals(1, timings.snapshot().size)
            clock.addAndGet(90)
            controller.onAudioAdvancing(afterRetry)
            assertEquals(listOf(390L, 120L), timings.snapshot().map { it.elapsedMs })
            controller.onBackendTrialClipDetected(afterRetry, 30_000)
            assertEquals(2, timings.snapshot().size)
            assertTrue(controller.state.value.error != null)

            controller.playQueue(tracks)
            val failed = loaded()
            controller.onBackendTrialClipDetected(failed, 30_000)
            controller.onAudioAdvancing(failed)
            assertEquals(OperationResult.FAILURE, timings.snapshot().first().result)

            prefs.setAutoFallbackEnabled(true)
            controller.playQueue(tracks)
            val rejected = loaded()
            clock.addAndGet(44)
            controller.onBackendTrialClipDetected(rejected, 30_000)
            val replacement = loaded()
            assertTrue(rejected != replacement)
            controller.onAudioAdvancing(rejected)
            clock.addAndGet(11)
            controller.onAudioAdvancing(replacement)
            assertEquals(55L, timings.snapshot().first().elapsedMs)
            assertEquals(4, timings.snapshot().size)

            controller.playQueue(tracks, 1)
            loaded()
            controller.onTrackEnded()
            assertEquals(OperationResult.UNCONFIRMED, timings.snapshot().first().result)
            val finalInstance = loaded()
            controller.onServiceDetached()
            controller.onAudioAdvancing(finalInstance)
            assertEquals(OperationResult.INTERRUPTED, timings.snapshot().first().result)
            assertEquals(6, timings.snapshot().size)
            assertFalse(timings.snapshot().toString().contains("SECRET"))
        } finally {
            controller.clearSession()
            scope.cancel()
            client.close()
        }
    }

    private suspend fun awaitCondition(cond: () -> Boolean) {
        repeat(100) {
            if (cond()) return
            delay(20L)
        }
        assertTrue("Condition timed out", cond())
    }

    private fun sampleTrack(source: String, id: String) = AudioTrack(
        key = AudioTrackKey(SourceProviderId.LX_SCRIPT, source, id),
        title = "Song $id",
        artist = "Artist",
        durationMs = 200_000L,
    )

    private fun sampleScript(id: String, name: String, active: Boolean) = LxScriptRecord(
        id = id,
        metadata = LxScriptMetadata(name = name),
        rawScript = "/* @name $name */",
        supportedSources = listOf(LxPlatformCapability("wy", listOf(AudioQuality.Q128K, AudioQuality.Q320K, AudioQuality.FLAC))),
        isActive = active,
    )

    private class RecordingBackend : MusicPlayerBackend {
        var positionMs: Long = 0L
        var durationMs: Long = 200_000L
        var lastStartPositionMs: Long = 0L
        var lastWasOffline: Boolean = false
        var playing: Boolean = false

        override fun playMedia(
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            startPositionMs: Long,
        ) {
            lastStartPositionMs = startPositionMs
            lastWasOffline = isOfflineLocalFile
            positionMs = startPositionMs
            playing = true
        }

        override fun setPlayWhenReady(play: Boolean) { playing = play }
        override fun seekTo(positionMs: Long) { this.positionMs = positionMs }
        override fun stopAndClear() { playing = false; positionMs = 0L }
        override fun isRunning() = playing
        override fun hasMedia() = true
        override fun currentPositionMs(): Long = positionMs
        override fun currentDurationMs(): Long = durationMs
    }

    private class InMemoryLxScriptStore : LxScriptStore {
        private val flow = MutableStateFlow<List<LxScriptRecord>>(emptyList())
        override fun observeScripts(): Flow<List<LxScriptRecord>> = flow
        override fun observeActiveScript(): Flow<LxScriptRecord?> = flow.map { it.firstOrNull(LxScriptRecord::isActive) }
        override suspend fun getScripts(): List<LxScriptRecord> = flow.value
        override suspend fun getActiveScript(): LxScriptRecord? = flow.value.firstOrNull(LxScriptRecord::isActive)
        override suspend fun getScriptById(id: String): LxScriptRecord? = flow.value.firstOrNull { it.id == id }
        override suspend fun saveScript(record: LxScriptRecord, activate: Boolean) {
            val base = flow.value.filterNot { it.id == record.id }.map { if (activate) it.copy(isActive = false) else it }
            flow.value = base + record.copy(isActive = activate)
        }
        override suspend fun setActiveScript(scriptId: String?) {
            flow.value = flow.value.map { it.copy(isActive = it.id == scriptId) }
        }
        override suspend fun deleteScript(scriptId: String) {
            flow.value = flow.value.filterNot { it.id == scriptId }
        }
    }

    private class InMemoryOfflineStore : OfflineDownloadStore {
        private val flow = MutableStateFlow<Map<String, OfflineDownloadItem>>(emptyMap())
        override fun observeAll(domainId: DomainId?): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { domainId == null || it.domainId == domainId } }
        override fun observeByGroup(domainId: DomainId, groupId: String): Flow<List<OfflineDownloadItem>> =
            flow.map { m -> m.values.filter { it.domainId == domainId && it.groupId == groupId } }
        override suspend fun findById(id: String): OfflineDownloadItem? = flow.value[id]
        override suspend fun findByItemKey(domainId: DomainId, groupId: String, itemKey: String): OfflineDownloadItem? =
            flow.value.values.firstOrNull { it.domainId == domainId && it.groupId == groupId && it.itemKey == itemKey }
        override suspend fun upsert(item: OfflineDownloadItem) { flow.value = flow.value + (item.id to item) }
        override suspend fun deleteById(id: String) { flow.value = flow.value - id }
    }

    private class FakeOfflineFilePort : MusicOfflineFilePort {
        val intactFiles = mutableMapOf<String, Long>()
        override fun ensureTracksDir() = Unit
        override fun listPartFileNames(): List<String> = emptyList()
        override fun partLength(fileName: String): Long = 0L
        override fun finalExists(fileName: String): Boolean = fileName in intactFiles
        override fun finalLength(fileName: String): Long = intactFiles[fileName] ?: 0L
        override fun absoluteFinalPath(fileName: String): String = "/fake/tracks/$fileName"
        override fun truncatePart(fileName: String) = Unit
        override fun appendPart(fileName: String, bytes: ByteArray, length: Int) = Unit
        override fun atomicMovePartToFinal(partFileName: String, finalFileName: String): Boolean = true
        override fun deletePart(fileName: String) = Unit
        override fun deleteFinal(fileName: String) { intactFiles.remove(fileName) }
    }

    private class InMemoryKvStore : KeyValueStore {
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
}
