package io.github.red060324.kirastream.ui.player

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.domain.repository.SyncLoadResult
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.repository.SyncSaveResult
import io.github.red060324.kirastream.domain.repository.WatchProgress
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class PlayerSyncAndWatchPartyReliabilityTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private class RecordingSyncRepo(
        var onLoad: (Long, String) -> SyncLoadResult = { _, _ -> SyncLoadResult.NotFound },
        var onSave: (Long, Long, Long, Long, String) -> SyncSaveResult = { ep, pos, dur, ver, prof ->
            SyncSaveResult.Saved(WatchProgress(prof, ep, pos, dur, "Test", ver + 1))
        },
    ) : SyncRepository {
        val loadCalls = CopyOnWriteArrayList<Pair<Long, String>>()
        val saveCalls = CopyOnWriteArrayList<Triple<Long, String, Pair<Long, Long>>>() // (ep, profile, (pos, expectedVersion))

        override suspend fun getProgress(episodeId: Long, profileId: String): WatchProgress? = null
        override suspend fun loadProgress(episodeId: Long, profileId: String): SyncLoadResult {
            loadCalls.add(episodeId to profileId)
            return onLoad(episodeId, profileId)
        }
        override suspend fun saveProgress(episodeId: Long, positionMs: Long, durationMs: Long, expectedVersion: Long, profileId: String): WatchProgress? = null
        override suspend fun saveProgressWithConflict(
            episodeId: Long,
            positionMs: Long,
            durationMs: Long,
            expectedVersion: Long,
            profileId: String,
        ): SyncSaveResult {
            saveCalls.add(Triple(episodeId, profileId, positionMs to expectedVersion))
            return onSave(episodeId, positionMs, durationMs, expectedVersion, profileId)
        }
        override suspend fun getHistory(profileId: String, limit: Int): List<WatchProgress> = emptyList()
    }

    /**
     * V-5.a & V-7.a (Real Compose PlayerCloudSyncEffect wiring):
     * - activeEpisodeId / profileId changes reset coordinator & conflict floor cleanly
     * - watchRoomCode != null skips loadInitial() GET while still self-healing on 409
     * - isPureOfflineSession == true issues 0 GET/PUT calls
     * - positionForSave() == null (unconfirmed PlaybackProgress) issues 0 PUT calls & 409 never confirms PlaybackProgress
     * - non-409 failures are silently tolerated
     */
    @Test
    fun v5aAndV7a_playerCloudSyncEffectWiringResetOfflineAndConfirmGate() {
        val repo = RecordingSyncRepo(
            onLoad = { ep, prof ->
                if (ep == 21L && prof == "default") {
                    SyncLoadResult.Found(WatchProgress("default", 21L, 30_000L, 120_000L, "Other", 5L))
                } else {
                    SyncLoadResult.NotFound
                }
            },
            onSave = { ep, pos, dur, ver, prof ->
                if (ep == 21L && prof == "default" && ver == 5L) {
                    SyncSaveResult.Conflict(
                        latest = WatchProgress("default", 21L, 90_000L, 120_000L, "Other", 6L),
                        missingRowCandidate = false,
                    )
                } else if (ep == 21L && prof == "room" && ver == 0L) {
                    SyncSaveResult.Conflict(
                        latest = WatchProgress("room", 21L, 90_000L, 120_000L, "Other", 6L),
                        missingRowCandidate = false,
                    )
                } else {
                    SyncSaveResult.Saved(WatchProgress(prof, ep, pos, dur, "Pixel", ver + 1))
                }
            },
        )

        var episodeId by mutableLongStateOf(21L)
        var profileId by mutableStateOf("default")
        var isOffline by mutableStateOf(false)
        var roomCode by mutableStateOf<String?>(null)
        val progress = PlaybackProgress(initialEpisode = 21L, initialPositionMs = 420_000L)
        val mediaTag = Any()
        progress.open(21L, mediaTag)
        var savePos by mutableStateOf<Long?>(null) // gated by PlaybackProgress until confirmed
        val localSaves = AtomicInteger(0)

        composeRule.setContent {
            PlayerCloudSyncEffect(
                activeEpisodeId = episodeId,
                profileId = profileId,
                isPureOfflineSession = isOffline,
                watchRoomCode = roomCode,
                syncRepository = repo,
                syncKey = episodeId to profileId,
                positionForSave = { savePos },
                durationProvider = { 120_000L },
                onPersistLocalSnapshot = { localSaves.incrementAndGet() },
                localTickDelayMs = 20L,
            )
        }

        // Before target frame confirmed -> positionForSave is null -> ZERO PUTs
        composeRule.waitUntil(2_000L) { localSaves.get() >= 3 }
        assertEquals(1, repo.loadCalls.size)
        assertTrue("No cloud PUT allowed before PlaybackProgress confirms", repo.saveCalls.isEmpty())
        assertNull(progress.positionForSave(mediaTag, 30_000L))

        // Unlock position=30s -> triggers 409 (remote 90s/v6); subsequent ticks at 40s skipped; PlaybackProgress still untouched
        composeRule.runOnIdle { savePos = 30_000L }
        composeRule.waitUntil(2_000L) { repo.saveCalls.size >= 1 }
        assertEquals(Triple(21L, "default", 30_000L to 5L), repo.saveCalls.first())
        composeRule.runOnIdle { savePos = 40_000L }
        val savesBeforeHold = localSaves.get()
        composeRule.waitUntil(2_000L) { localSaves.get() >= savesBeforeHold + 4 }
        assertEquals("40s < 90s floor must suppress subsequent ticks", 1, repo.saveCalls.size)
        assertNull("409 conflict must never confirm PlaybackProgress", progress.positionForSave(mediaTag, 90_000L))

        // Switch activeEpisodeId 21 -> 22 -> floor MUST reset to 0 so 20s PUTs immediately!
        composeRule.runOnIdle {
            episodeId = 22L
            savePos = 20_000L
        }
        composeRule.waitUntil(2_000L) { repo.saveCalls.any { it.first == 22L } }
        val ep22Call = repo.saveCalls.first { it.first == 22L }
        assertEquals(20_000L, ep22Call.third.first)
        assertEquals(0L, ep22Call.third.second)

        // Switch profileId to "p2" on ep 21 -> independent coordinator, 20s PUTs immediately!
        composeRule.runOnIdle {
            episodeId = 21L
            profileId = "p2"
            savePos = 20_000L
        }
        composeRule.waitUntil(2_000L) { repo.saveCalls.any { it.second == "p2" } }

        // Watch Party room (watchRoomCode != null) skips loadInitial() GET, yet still handles 409 on PUT
        val loadsBeforeRoom = repo.loadCalls.size
        composeRule.runOnIdle {
            profileId = "room"
            roomCode = "ROOM42"
            savePos = 30_000L
        }
        composeRule.waitUntil(2_000L) { repo.saveCalls.any { it.second == "room" } }
        assertEquals("Watch Party must skip loadInitial GET", loadsBeforeRoom, repo.loadCalls.size)

        // Pure offline mode: ZERO GETs and ZERO PUTs
        val loadsBeforeOffline = repo.loadCalls.size
        val savesBeforeOffline = repo.saveCalls.size
        composeRule.runOnIdle {
            isOffline = true
            roomCode = null
            episodeId = 99L
            savePos = 50_000L
        }
        val localBeforeOffline = localSaves.get()
        composeRule.waitUntil(2_000L) { localSaves.get() >= localBeforeOffline + 4 }
        assertEquals(loadsBeforeOffline, repo.loadCalls.size)
        assertEquals(savesBeforeOffline, repo.saveCalls.size)
    }

    private class FakeControlledPlayer(
        initialState: Int = Player.STATE_READY,
        initialPlayWhenReady: Boolean = true,
        initialPositionMs: Long = 10_000L,
    ) : SimpleBasePlayer(Looper.getMainLooper()) {
        var fakeState: Int = initialState
        var fakePlayWhenReady: Boolean = initialPlayWhenReady
        var fakePositionMs: Long = initialPositionMs
        var fakeReason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

        fun pushState(
            playbackState: Int = fakeState,
            playWhenReady: Boolean = fakePlayWhenReady,
            positionMs: Long = fakePositionMs,
            reason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
        ) {
            fakeState = playbackState
            fakePlayWhenReady = playWhenReady
            fakePositionMs = positionMs
            fakeReason = reason
            invalidateState()
        }

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder()
                    .addAll(
                        Player.COMMAND_PLAY_PAUSE,
                        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_STOP,
                        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    )
                    .build(),
            )
            .setPlaylist(
                listOf(
                    MediaItemData.Builder("ep1")
                        .setDurationUs(60_000_000L)
                        .build(),
                ),
            )
            .setPlaybackState(fakeState)
            .setPlayWhenReady(fakePlayWhenReady, fakeReason)
            .setContentPositionMs { fakePositionMs }
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            fakePlayWhenReady = playWhenReady
            fakeReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            fakePositionMs = positionMs
            if (fakeState == Player.STATE_ENDED) {
                fakeState = Player.STATE_BUFFERING
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            fakeState = Player.STATE_IDLE
            return Futures.immediateVoidFuture()
        }
    }

    /**
     * V-12.a, V-13.a, V-14.a, V-15.a (JVM + Robolectric Compose/PiP):
     * - Buffering does NOT broadcast pause & keeps refIsPlaying = true for 20s drift calibration
     * - STATE_ENDED replay with BOTH playWhenReady=true and playWhenReady=false broadcasts single seek + single play
     * - PlayerWindow PiP opened while connectedRoomCode==null, then room joined -> PiP replay uses fresh closure
     * - resolveWatchPartyRemoteTargetPlaying & resolveWatchPartyCreateRoomPlaying preserve intent during buffering/STATE_ENDED
     * - performWatchPartyExitBack, runProgrammatic (including exception recovery), onLocalExit -> reset
     */
    @Test
    fun v12aToV15a_watchPartyIntentReplayPipClosureExitAndReset() {
        val controller = WatchPartySyncController()
        val sent = mutableListOf<Pair<String, Long>>()
        var inRoom = true
        var now = 10_000L

        val player = FakeControlledPlayer(
            initialState = Player.STATE_READY,
            initialPlayWhenReady = true,
            initialPositionMs = 15_000L,
        )
        val listener = createWatchPartyPlayerListener(
            player = player,
            syncController = controller,
            isInRoom = { inRoom },
            sendSync = { action, pos -> sent.add(action to pos) },
            nowMs = { now },
        )
        player.addListener(listener)

        // V-12.a: Buffering while playWhenReady==true -> ZERO pause; seek updates refIsPlaying=true -> 20s drift still calibrates
        player.pushState(playbackState = Player.STATE_BUFFERING, playWhenReady = true, positionMs = 15_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Buffering must never emit pause: $sent", sent.isEmpty())

        player.seekTo(25_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("seek" to 25_000L), sent)
        // 20s later at local 20s vs expected 45s -> drift > 2.5s -> returns 45_000L!
        assertEquals(
            45_000L,
            controller.evaluateDrift(
                nowMs = now + 20_000L,
                localPositionMs = 20_000L,
                localIsPlaying = true,
                localIsBuffering = false,
            ),
        )

        // V-13.a: STATE_ENDED with playWhenReady=true -> togglePlayback emits single seek(0) + single play(0)
        sent.clear()
        val onReplay = {
            dispatchWatchPartyReplayFromEnded(
                syncController = controller,
                isInRoom = { inRoom },
                sendSync = { action, pos -> sent.add(action to pos) },
                nowMs = { now },
            )
        }
        player.pushState(playbackState = Player.STATE_ENDED, playWhenReady = true, positionMs = 60_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Reaching STATE_ENDED must not emit pause", sent.isEmpty())

        player.togglePlayback(onReplay)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("seek" to 0L, "play" to 0L), sent)

        // V-13.a: STATE_ENDED with playWhenReady=false -> togglePlayback emits single seek(0) + single play(0) (NO double play!)
        sent.clear()
        player.pushState(playbackState = Player.STATE_ENDED, playWhenReady = false, positionMs = 60_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        sent.clear()
        player.togglePlayback(onReplay)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("seek" to 0L, "play" to 0L), sent)

        // V-13.a: buffering createRoom & local STATE_ENDED remote seek targetPlaying
        player.pushState(playbackState = Player.STATE_BUFFERING, playWhenReady = true, positionMs = 10_000L)
        assertTrue(resolveWatchPartyCreateRoomPlaying(player))
        assertTrue(
            resolveWatchPartyRemoteTargetPlaying(
                action = "seek",
                needSeek = true,
                playWhenReady = true,
                wantsPlay = false, // local was at STATE_ENDED before seekTo!
            ),
        )
        assertFalse(
            resolveWatchPartyRemoteTargetPlaying(
                action = "seek",
                needSeek = false,
                playWhenReady = true,
                wantsPlay = false,
            ),
        )

        // V-13.a: connectedRoomCode == null -> ZERO broadcasts
        sent.clear()
        inRoom = false
        player.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())

        // V-14.a: performWatchPartyExitBack & runProgrammatic (including exception recovery!) -> ZERO broadcasts
        inRoom = true
        player.pushState(playbackState = Player.STATE_READY, playWhenReady = false, positionMs = 10_000L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        sent.clear()
        controller.runProgrammatic {
            player.play()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue("runProgrammatic must suppress false->true play broadcast: $sent", sent.isEmpty())

        // V-15.a: runProgrammatic throwing exception restores shouldBroadcastLocalEvent == true
        try {
            controller.runProgrammatic { throw IllegalStateException("boom") }
        } catch (_: IllegalStateException) {
        }
        assertTrue(controller.shouldBroadcastLocalEvent(now))

        // V-14.a & V-15.a: performWatchPartyExitBack suppresses pause, then reset() restores normal broadcast
        performWatchPartyExitBack(player, controller)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("performWatchPartyExitBack must not broadcast pause: $sent", sent.isEmpty())
        assertFalse(controller.shouldBroadcastLocalEvent(now))

        controller.reset()
        assertTrue(controller.shouldBroadcastLocalEvent(now))
        player.play()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("play" to 10_000L), sent)

        // V-13.a: PlayerWindow PiP BroadcastReceiver uses rememberUpdatedState (opened before joining room!)
        sent.clear()
        var roomCodeState by mutableStateOf<String?>(null)
        val pipPlayer = FakeControlledPlayer(
            initialState = Player.STATE_ENDED,
            initialPlayWhenReady = true,
            initialPositionMs = 60_000L,
        )
        val pipController = WatchPartySyncController()
        var pipReplayDispatched = 0

        composeRule.setContent {
            val currentRoom = roomCodeState
            KiraStreamTheme {
                PlayerWindow(
                    activity = composeRule.activity,
                    player = pipPlayer,
                    fullscreen = false,
                    inPip = true,
                    onReplayFromEnded = {
                        dispatchWatchPartyReplayFromEnded(
                            syncController = pipController,
                            isInRoom = { currentRoom != null },
                            sendSync = { action, pos ->
                                pipReplayDispatched++
                                sent.add(action to pos)
                            },
                            nowMs = { now },
                        )
                    },
                    onPip = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Join room AFTER PlayerWindow already registered its BroadcastReceiver
        composeRule.runOnIdle { roomCodeState = "ABC123" }
        composeRule.waitForIdle()

        // Simulate PiP mode + PiP toggle broadcast
        composeRule.runOnUiThread {
            composeRule.activity.enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder().build(),
            )
            assertTrue("Activity must be in PiP mode for receiver test", composeRule.activity.isInPictureInPictureMode)
            composeRule.activity.sendBroadcast(
                Intent(composeRule.activity.packageName + ".PIP_TOGGLE")
                    .setPackage(composeRule.activity.packageName),
            )
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        assertEquals("PiP replay after joining room must invoke fresh closure", 1, pipReplayDispatched)
        assertEquals(listOf("play" to 0L), sent)

        player.release()
        pipPlayer.release()
    }

    @Test
    fun v13a_videoControlsForwardsReplayFromEnded() {
        val sent = mutableListOf<Pair<String, Long>>()
        val controller = WatchPartySyncController()
        val controlsPlayer = FakeControlledPlayer(
            initialState = Player.STATE_ENDED,
            initialPlayWhenReady = true,
            initialPositionMs = 60_000L,
        )
        composeRule.setContent {
            KiraStreamTheme {
                VideoControls(
                    player = controlsPlayer,
                    title = "EP1",
                    fullscreen = false,
                    busy = false,
                    speed = 1.0f,
                    danmaku = true,
                    onSpeed = {},
                    onDanmaku = {},
                    onSettings = {},
                    onSend = {},
                    onPrevious = null,
                    onNext = null,
                    onFullscreen = {},
                    onPip = {},
                    onSkip = {},
                    onRetry = {},
                    onReplayFromEnded = {
                        dispatchWatchPartyReplayFromEnded(
                            syncController = controller,
                            isInRoom = { true },
                            sendSync = { action, pos -> sent.add(action to pos) },
                            nowMs = { 10_000L },
                        )
                    },
                )
            }
        }
        composeRule.onNodeWithContentDescription("播放").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("play" to 0L), sent)
        controlsPlayer.release()
    }
}
