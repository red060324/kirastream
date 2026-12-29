package io.github.red060324.kirastream.ui.player

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real Media3 1.5.1 ExoPlayer instrumentation regression (V-12.a, V-13.a, V-14.a) invoking
 * the exact production bridges in [PlayerSyncBridges] and [PlayerControls.togglePlayback].
 */
@OptIn(UnstableApi::class)
class M41WatchPartyExoPlayerTest {

    private fun copySampleAsset(name: String): File {
        val inst = InstrumentationRegistry.getInstrumentation()
        val out = File(inst.targetContext.cacheDir, name)
        inst.context.assets.open("sample_bili_offline.m4a").use { input ->
            out.outputStream().use { input.copyTo(it) }
        }
        return out
    }

    @Test
    fun v12a_seekBufferingEmitsExactSeekWithoutPauseOrSpuriousPlayAndPreservesDriftRef() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val mediaFile = copySampleAsset("m41_v12a.m4a")
        val syncController = WatchPartySyncController()
        val sent = CopyOnWriteArrayList<String>()
        val observedBufferingWithPlayIntent = AtomicBoolean(false)
        val firstReady = CountDownLatch(1)
        val readyAfterSeek = CountDownLatch(1)
        val seeking = AtomicBoolean(false)
        lateinit var exoPlayer: ExoPlayer

        try {
            inst.runOnMainSync {
                exoPlayer = ExoPlayer.Builder(inst.targetContext).build()
                val productionListener = createWatchPartyPlayerListener(
                    player = exoPlayer,
                    syncController = syncController,
                    isInRoom = { true },
                    sendSync = { action, _ -> sent.add(action) },
                    onPlaybackStateReady = {
                        firstReady.countDown()
                        if (seeking.get()) readyAfterSeek.countDown()
                    },
                )
                exoPlayer.addListener(productionListener)
                exoPlayer.addListener(
                    object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (seeking.get() && playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady) {
                                observedBufferingWithPlayIntent.set(true)
                            }
                        }

                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (seeking.get() && !isPlaying && exoPlayer.playWhenReady) {
                                observedBufferingWithPlayIntent.set(true)
                            }
                        }
                    },
                )
                val source = DefaultMediaSourceFactory(DefaultDataSource.Factory(inst.targetContext))
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(mediaFile)))
                applyProgrammaticMediaLoad(
                    player = exoPlayer,
                    mediaSource = source,
                    playbackSpeed = 1.0f,
                    syncController = syncController,
                    targetPlayWhenReady = true,
                )
            }

            assertTrue("Initial media must reach STATE_READY", firstReady.await(5, TimeUnit.SECONDS))
            assertTrue("Programmatic initial load must not broadcast: $sent", sent.isEmpty())

            inst.runOnMainSync {
                seeking.set(true)
                exoPlayer.seekTo(2_300L)
            }
            assertTrue("Seek must reach STATE_READY", readyAfterSeek.await(5, TimeUnit.SECONDS))
            inst.waitForIdleSync()

            assertTrue(
                "Seek must witness real STATE_BUFFERING or onIsPlayingChanged(false) while playWhenReady==true",
                observedBufferingWithPlayIntent.get(),
            )
            assertEquals("Seek through ready must broadcast exact [seek]", listOf("seek"), sent.toList())

            val now = System.currentTimeMillis()
            val driftTarget = syncController.evaluateDrift(
                nowMs = now + 20_000L,
                localPositionMs = 2_300L,
                localIsPlaying = true,
                localIsBuffering = false,
            )
            assertTrue("refIsPlaying must remain true so 20s drift calibrates", driftTarget != null && driftTarget > 20_000L)
        } finally {
            inst.runOnMainSync { exoPlayer.release() }
            mediaFile.delete()
        }
    }

    @Test
    fun v13a_explicitPauseResumeAndBothStateEndedReplayModesEmitExactSignals() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val mediaFile = copySampleAsset("m41_v13a.m4a")
        val syncController = WatchPartySyncController()
        val sent = CopyOnWriteArrayList<String>()
        val ready = CountDownLatch(1)
        val ended1 = CountDownLatch(1)
        val ended2 = CountDownLatch(1)
        val endedStage = AtomicBoolean(false)
        lateinit var exoPlayer: ExoPlayer

        val onReplay: () -> Unit = {
            dispatchWatchPartyReplayFromEnded(
                syncController = syncController,
                isInRoom = { true },
                sendSync = { action, _ -> sent.add(action) },
            )
        }

        try {
            inst.runOnMainSync {
                exoPlayer = ExoPlayer.Builder(inst.targetContext).build()
                exoPlayer.addListener(
                    createWatchPartyPlayerListener(
                        player = exoPlayer,
                        syncController = syncController,
                        isInRoom = { true },
                        sendSync = { action, _ -> sent.add(action) },
                        onPlaybackStateReady = { ready.countDown() },
                    ),
                )
                exoPlayer.addListener(
                    object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_ENDED) {
                                if (!endedStage.get()) ended1.countDown() else ended2.countDown()
                            }
                        }
                    },
                )
                val source = DefaultMediaSourceFactory(DefaultDataSource.Factory(inst.targetContext))
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(mediaFile)))
                applyProgrammaticMediaLoad(exoPlayer, source, 1.0f, syncController, targetPlayWhenReady = true)
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS))

            // Explicit pause & resume
            inst.runOnMainSync {
                exoPlayer.togglePlayback(onReplay)
                exoPlayer.togglePlayback(onReplay)
            }
            inst.waitForIdleSync()
            assertEquals(listOf("pause", "play"), sent.toList())

            // Reach STATE_ENDED with playWhenReady == true -> togglePlayback emits exact [seek, play]
            inst.runOnMainSync {
                val dur = exoPlayer.duration.coerceAtLeast(1_000L)
                exoPlayer.seekTo((dur - 150L).coerceAtLeast(0L))
            }
            assertTrue("Must reach STATE_ENDED #1", ended1.await(6, TimeUnit.SECONDS))
            sent.clear()
            inst.runOnMainSync { exoPlayer.togglePlayback(onReplay) }
            inst.waitForIdleSync()
            assertEquals("STATE_ENDED (playWhenReady=true) replay must emit exact [seek, play]", listOf("seek", "play"), sent.toList())

            // Reach STATE_ENDED #2, then pause to put STATE_ENDED into playWhenReady == false -> togglePlayback emits exact [seek, play]
            endedStage.set(true)
            inst.runOnMainSync {
                val dur = exoPlayer.duration.coerceAtLeast(1_000L)
                exoPlayer.seekTo((dur - 150L).coerceAtLeast(0L))
            }
            assertTrue("Must reach STATE_ENDED #2", ended2.await(6, TimeUnit.SECONDS))
            inst.runOnMainSync { exoPlayer.pause() }
            inst.waitForIdleSync()
            sent.clear()
            inst.runOnMainSync { exoPlayer.togglePlayback(onReplay) }
            inst.waitForIdleSync()
            assertEquals("STATE_ENDED (playWhenReady=false) replay must emit exact [seek, play] without duplicates", listOf("seek", "play"), sent.toList())
        } finally {
            inst.runOnMainSync { exoPlayer.release() }
            mediaFile.delete()
        }
    }

    @Test
    fun v14a_exitBackBackgroundProgrammaticTransitionsAndAsyncOnPlayerErrorEmitZeroSyncs() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val mediaFile = copySampleAsset("m41_v14a.m4a")
        val missingFile = File(inst.targetContext.cacheDir, "m41_missing_trigger_error.mp4").apply { delete() }
        val syncController = WatchPartySyncController()
        val sent = CopyOnWriteArrayList<String>()
        val errorFallbackReady = CountDownLatch(1)
        val fallbackTriggered = AtomicBoolean(false)
        lateinit var exoPlayer: ExoPlayer

        try {
            val mainHandler = Handler(Looper.getMainLooper())
            inst.runOnMainSync {
                exoPlayer = ExoPlayer.Builder(inst.targetContext).build()
                val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(inst.targetContext))
                val validSource = factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(mediaFile)))
                val brokenSource = factory.createMediaSource(MediaItem.fromUri(Uri.fromFile(missingFile)))

                exoPlayer.addListener(
                    createWatchPartyPlayerListener(
                        player = exoPlayer,
                        syncController = syncController,
                        isInRoom = { true },
                        sendSync = { action, _ -> sent.add(action) },
                        onPlaybackStateReady = {
                            if (fallbackTriggered.get()) errorFallbackReady.countDown()
                        },
                    ),
                )
                exoPlayer.addListener(
                    object : Player.Listener {
                        override fun onPlayerError(error: PlaybackException) {
                            if (fallbackTriggered.compareAndSet(false, true)) {
                                // Mirrors PlayerScreen's async dispatch outside ListenerSet.flushEvents()
                                val preserveIntent = exoPlayer.playWhenReady
                                mainHandler.post {
                                    applyProgrammaticMediaLoad(
                                        player = exoPlayer,
                                        mediaSource = validSource,
                                        playbackSpeed = 1.0f,
                                        syncController = syncController,
                                        targetPlayWhenReady = preserveIntent,
                                    )
                                }
                            }
                        }
                    },
                )

                // 1) Paused room triggers real onPlayerError -> async fallback preserves paused state with 0 broadcasts
                applyProgrammaticMediaLoad(exoPlayer, brokenSource, 1.0f, syncController, targetPlayWhenReady = false)
            }

            assertTrue("Async fallback after onPlayerError must reach STATE_READY", errorFallbackReady.await(6, TimeUnit.SECONDS))
            inst.waitForIdleSync()
            assertTrue("Paused room onPlayerError fallback must emit 0 syncs: $sent", sent.isEmpty())

            // 2) Explicit false -> true programmatic media load (tests runProgrammatic intercepts real playWhenReady transition)
            inst.runOnMainSync {
                assertFalse("Precondition: ExoPlayer must start paused before false->true load", exoPlayer.playWhenReady)
                val validSource = DefaultMediaSourceFactory(DefaultDataSource.Factory(inst.targetContext))
                    .createMediaSource(MediaItem.fromUri(Uri.fromFile(mediaFile)))
                applyProgrammaticMediaLoad(exoPlayer, validSource, 1.0f, syncController, targetPlayWhenReady = true)
                assertTrue("Postcondition: ExoPlayer must transition to playWhenReady=true", exoPlayer.playWhenReady)
            }
            inst.waitForIdleSync()
            assertTrue("Programmatic false->true load must emit 0 syncs: $sent", sent.isEmpty())

            // 3) Background pause while playing -> 0 broadcasts
            inst.runOnMainSync {
                syncController.onLocalPauseForBackground(System.currentTimeMillis(), 1_500L)
                exoPlayer.pause()
            }
            inst.waitForIdleSync()
            assertTrue("Background pause must emit 0 syncs: $sent", sent.isEmpty())

            // 4) Reset suppression, enter playing state programmatically, then performWatchPartyExitBack -> 0 broadcasts
            inst.runOnMainSync {
                syncController.reset()
                syncController.runProgrammatic { exoPlayer.play() }
                performWatchPartyExitBack(exoPlayer, syncController)
            }
            inst.waitForIdleSync()
            assertTrue("performWatchPartyExitBack must emit 0 syncs: $sent", sent.isEmpty())
        } finally {
            inst.runOnMainSync { exoPlayer.release() }
            mediaFile.delete()
        }
    }
}
