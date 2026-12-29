package io.github.red060324.kirastream.ui.player

import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.ui.navigation.PlaybackLaunchPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoadResumeTest {
    private val roadA = (1..7).map { "第${it}集" }
    private val roadB = listOf("SP1", "EP1", "EP2", "EP3", "EP4", "EP5", "EP7", "EP6")

    private fun launch(vararg roads: List<String>, initialPos: Long = 0L, room: String? = null) =
        PlaybackLaunchPayload(
            bgmId = 42,
            episodeId = 4205,
            initialEpisodeIndex = 4,
            initialRoadIndex = 0,
            initialPositionMs = initialPos,
            watchRoomCode = room,
            rule = KazumiRule(name = "local", baseURL = "https://example.invalid/"),
            roads = roads.mapIndexed { r, titles ->
                RuleChapterRoad("R$r", titles.mapIndexed { i, t -> RuleEpisode(t, "$r/$i") })
            },
            catalogEpisodes = (1..10).map { EpisodeItem(it.toLong(), it.toDouble(), "Story $it", "", "", "") },
        )

    @Test
    fun v1a_commitTimeSnapshotCarriesLivePositionAndPausedIntentWithZeroTransientPlay() = runTest {
        for (wasPlaying in listOf(true, false)) {
            val coordinator = RoadPlaybackCoordinator()
            var livePos = 418_000L
            var currentTag: Any? = Any()
            var progressRef: PlaybackProgress? = null

            val selection = PlayerSelection(
                payload = launch(roadA, roadB),
                scope = this,
                dispatcher = StandardTestDispatcher(testScheduler),
                captureSameEpisodeCarryOver = {
                    val p = requireNotNull(progressRef)
                    RoadPlaybackCoordinator.SoloCarryOverSnapshot(
                        targetPositionMs = p.captureCarryOver(currentTag, livePos, mediaActive = true),
                        playIntent = coordinator.captureSoloPlayIntent(mediaActive = true, playerPlayWhenReady = wasPlaying),
                    )
                },
                onCommit = { next, carryOver, isRetry ->
                    coordinator.onSelectionCommitted(next.serial, carryOver, isRetry)
                },
            )
            val progress = selection.progress.also { progressRef = it }
            val opening = progress.open(4205L, currentTag!!)
            opening.onFrameMetadata(0, 1)
            progress.onRenderedFrame(currentTag, 2, 0)
            progress.confirm(0, ready = true)
            assertEquals(415_000L, progress.positionForSave(currentTag, 415_000L))

            // Start matching at 418s; advance live clock to 420s before match commits.
            selection.switch(selection.request, 1)
            livePos = 420_000L
            advanceUntilIdle()

            assertEquals("1/5", selection.request.episode?.url)
            val newTag = Any()
            progress.open(selection.request.key, newTag)
            // Prepare always starts paused when non-zero resume target awaits timeline validation.
            val prepPlay = coordinator.resolvePreparePlayWhenReady(selection.request.serial, deferPlayUntilReady = true)
            assertFalse(prepPlay)

            val decision = progress.evaluateReadyForResume(durationMs = 600_000L, isSeekable = true)
            assertEquals(PlaybackProgress.ResumeReadyDecision.Seek(420_000L), decision)
            assertEquals(wasPlaying, coordinator.desiredPlayIntentForCurrentRequest())

            val seekOp = progress.onSeek(0L, 420_000L)
            seekOp.onFrameMetadata(420_000L, 10)
            progress.onRenderedFrame(newTag, 11, 420_000L)
            assertTrue(progress.confirm(420_000L, ready = true))
            assertEquals(420_000L, progress.positionForSave(newTag, 420_000L))
        }
    }

    @Test
    fun v1b_v1d_shortTwoSecondAndZeroSecondTargetsAreValidWithoutRedundantZeroSeek() {
        // 2-second target is NOT dropped by the 3-second startup filter.
        val shortProgress = PlaybackProgress(4205L, 0L)
        val firstTag = Any()
        val open1 = shortProgress.open(4205L, firstTag)
        open1.onFrameMetadata(0, 1)
        shortProgress.onRenderedFrame(firstTag, 2, 0)
        shortProgress.confirm(0, ready = true)

        val captured2s = shortProgress.captureCarryOver(firstTag, 2_000L, mediaActive = true)
        assertEquals(2_000L, captured2s)
        shortProgress.carryOver(4205L, captured2s)
        val secondTag = Any()
        shortProgress.open(4205L, secondTag)
        assertEquals(
            PlaybackProgress.ResumeReadyDecision.Seek(2_000L),
            shortProgress.evaluateReadyForResume(durationMs = 300_000L, isSeekable = true),
        )

        // 0-second target: no redundant seek, rejects READY-only, old media 0ms frame, and current 30s frame.
        val zeroProgress = PlaybackProgress(4205L, 0L)
        val oldTag = Any()
        val oldOpen = zeroProgress.open(4205L, oldTag)
        oldOpen.onFrameMetadata(0, 1)
        zeroProgress.onRenderedFrame(oldTag, 2, 0)
        zeroProgress.confirm(0, ready = true)

        val captured0s = zeroProgress.captureCarryOver(oldTag, 0L, mediaActive = true)
        assertEquals(0L, captured0s)
        zeroProgress.carryOver(4205L, captured0s)
        val newTag = Any()
        val zeroOp = zeroProgress.open(4205L, newTag)
        assertEquals(0L, zeroOp.targetMs)
        assertNull(zeroProgress.requestResume())
        assertEquals(
            PlaybackProgress.ResumeReadyDecision.None,
            zeroProgress.evaluateReadyForResume(durationMs = 300_000L, isSeekable = true),
        )

        // 1. READY alone cannot confirm.
        assertFalse(zeroProgress.confirm(0L, ready = true))
        assertNull(zeroProgress.positionForSave(newTag, 0L))

        // 2. Old media 0ms frame cannot confirm.
        oldOpen.onFrameMetadata(0L, 5)
        zeroProgress.onRenderedFrame(oldTag, 6, 0L)
        assertFalse(zeroProgress.confirm(0L, ready = true))
        assertNull(zeroProgress.positionForSave(newTag, 0L))

        // 3. Current media 30s frame (out of 1s tolerance from 0ms) cannot confirm.
        zeroOp.onFrameMetadata(30_000L, 7)
        zeroProgress.onRenderedFrame(newTag, 8, 30_000L)
        assertFalse(zeroProgress.confirm(30_000L, ready = true))
        assertNull(zeroProgress.positionForSave(newTag, 30_000L))

        // 4. Current media origin frame + READY unlocks saving.
        zeroOp.onFrameMetadata(0L, 9)
        zeroProgress.onRenderedFrame(newTag, 10, 0L)
        assertFalse(zeroProgress.confirm(0L, ready = true)) // 0s does not show fake resume toast
        assertEquals(0L, zeroProgress.positionForSave(newTag, 0L))
    }

    @Test
    fun v2b_v2c_v2d_priorityManualSeekOverPendingResumeAndLostPositionPreservesPauseIntent() {
        // Priority 1: Pending unconfirmed manual seek (60s) beats pending resume (420s).
        val p1 = PlaybackProgress(4205L, 420_000L)
        val tag1 = Any()
        p1.open(4205L, tag1)
        p1.onSeek(0L, 60_000L, roomSync = false)
        assertEquals(60_000L, p1.captureCarryOver(tag1, 0L, mediaActive = true))

        // Priority 2: Unconfirmed resume (420s) survives opening frame + error before switching.
        val p2 = PlaybackProgress(4205L, 420_000L)
        val tag2 = Any()
        val op2 = p2.open(4205L, tag2)
        op2.onFrameMetadata(0L, 1)
        p2.onRenderedFrame(tag2, 2, 0L)
        p2.failCurrentAttempt()
        assertEquals(420_000L, p2.captureCarryOver(tag2, 0L, mediaActive = false))

        // Priority 3: Errored media with no pending target yields null position (never guesses from history)
        // while RoadPlaybackCoordinator preserves explicit pause intent with zero transient autoplay.
        val p3 = PlaybackProgress(4205L, 0L)
        val tag3 = Any()
        p3.open(4205L, tag3)
        p3.failCurrentAttempt()
        assertNull(p3.captureCarryOver(tag3, 123_000L, mediaActive = false))

        val coord = RoadPlaybackCoordinator()
        coord.onUserPlayIntent(false) // Explicitly paused before error
        val playIntent = coord.captureSoloPlayIntent(mediaActive = false, playerPlayWhenReady = true)
        assertEquals(false, playIntent)
        coord.onSelectionCommitted(
            requestSerial = 1L,
            soloCarryOver = RoadPlaybackCoordinator.SoloCarryOverSnapshot(null, playIntent),
            isRetry = false,
        )
        assertFalse(coord.resolvePreparePlayWhenReady(1L, deferPlayUntilReady = false))

        // Pause injected while waiting overrides earlier play carry-over.
        val coord2 = RoadPlaybackCoordinator()
        coord2.onSelectionCommitted(
            requestSerial = 1L,
            soloCarryOver = RoadPlaybackCoordinator.SoloCarryOverSnapshot(420_000L, true),
            isRetry = false,
        )
        coord2.onUserPlayIntent(false)
        assertFalse(coord2.resolvePreparePlayWhenReady(1L, deferPlayUntilReady = false))
        assertFalse(coord2.desiredPlayIntentForCurrentRequest())
    }

    @Test
    fun v3a_unrecoverableDurationsSeekabilityEndAndErrorRejectLateEventsAndAllowRetry() {
        val cases = listOf(
            Triple(419_000L, true, "shorter 419s"),
            Triple(420_000L, true, "equal 420s"),
            Triple(0L, true, "unknown/zero duration"),
            Triple(-9223372036854775807L, true, "TIME_UNSET"),
            Triple(600_000L, false, "unseekable"),
        )
        for ((dur, seekable, label) in cases) {
            val progress = PlaybackProgress(4205L, 420_000L)
            val failedTag = Any()
            val openOp = progress.open(4205L, failedTag)
            val decision = progress.evaluateReadyForResume(durationMs = dur, isSeekable = seekable)
            assertTrue(label, decision is PlaybackProgress.ResumeReadyDecision.Unrecoverable)
            assertFalse(label, progress.isCurrent(failedTag))

            // Late READY, target frame, and ENDED from failedTag must all be ignored.
            assertEquals(PlaybackProgress.ResumeReadyDecision.None, progress.evaluateReadyForResume(600_000L, true))
            openOp.onFrameMetadata(420_000L, 5)
            progress.onRenderedFrame(failedTag, 6, 420_000L)
            assertFalse(progress.confirm(420_000L, ready = true))
            assertNull(progress.positionForSave(failedTag, 420_000L))

            // Retry keeps original 420_000L target and confirms cleanly once.
            val retryTag = Any()
            progress.open(4205L, retryTag)
            assertEquals(
                PlaybackProgress.ResumeReadyDecision.Seek(420_000L),
                progress.evaluateReadyForResume(durationMs = 600_000L, isSeekable = true),
            )
            val retrySeek = progress.onSeek(0L, 420_000L)
            retrySeek.onFrameMetadata(420_000L, 10)
            progress.onRenderedFrame(retryTag, 11, 420_000L)
            assertTrue(progress.confirm(420_000L, ready = true))
            assertEquals(425_000L, progress.positionForSave(retryTag, 425_000L))
        }
    }

    @Test
    fun v3d_nonStartupEpisodeSameRoadSameKeyStaleEventsCannotConfirmOrWrite() = runTest {
        val progress = PlaybackProgress(initialEpisode = 4205L, initialPositionMs = 0L)
        // User switches to Episode 6 (4206), confirms playback, pauses at 420s.
        val ep6A1 = Any()
        val openA1 = progress.open(4206L, ep6A1)
        openA1.onFrameMetadata(0, 1)
        progress.onRenderedFrame(ep6A1, 2, 0)
        progress.confirm(0, ready = true)
        assertEquals(420_000L, progress.captureCarryOver(ep6A1, 420_000L, mediaActive = true))

        // A1 -> B -> A2 (same episode 4206, same road A).
        progress.carryOver(4206L, 420_000L)
        val ep6B = Any()
        progress.open(4206L, ep6B)
        progress.carryOver(4206L, 420_000L)
        val ep6A2 = Any()
        val openA2 = progress.open(4206L, ep6A2)

        // A2 only has opening frame; stale A1 delivers READY/frame -> must NOT confirm or save.
        openA2.onFrameMetadata(0, 10)
        progress.onRenderedFrame(ep6A2, 11, 0)
        assertFalse(progress.isCurrent(ep6A1))
        progress.onRenderedFrame(ep6A1, 12, 420_000L)
        assertFalse(progress.confirm(420_000L, ready = true))
        assertNull(progress.positionForSave(ep6A2, 420_000L))
        assertNull(progress.positionForSave(ep6A1, 420_000L))

        // A2 validates timeline, seeks to 420s, renders target frame, confirms once, then saves 435s.
        assertEquals(
            PlaybackProgress.ResumeReadyDecision.Seek(420_000L),
            progress.evaluateReadyForResume(600_000L, true),
        )
        val seekA2 = progress.onSeek(0L, 420_000L)
        seekA2.onFrameMetadata(420_000L, 20)
        progress.onRenderedFrame(ep6A2, 21, 420_000L)
        assertTrue(progress.confirm(420_000L, ready = true))
        assertEquals(435_000L, progress.positionForSave(ep6A2, 435_000L))
    }

    @Test
    fun v4a_v4b_v4c_backgroundPauseAndRoomDeferredCommandsBeyondEightSecondWindow() {
        val progress = PlaybackProgress(4205L, 420_000L)
        val coord = RoadPlaybackCoordinator()
        val sync = WatchPartySyncController()

        // Joining Room A clears pending solo carry-over so leaving later never resurrects 420s.
        coord.onRoomSessionStarted(progress)
        assertNull(progress.pendingResumeTargetMs)
        val roomASession = coord.roomSessionId

        // Remote pause + seek 61s arrive while media loading is blocked for 9 seconds (> 8s window).
        assertNull(
            coord.onRemoteCommandReceived(
                sessionId = roomASession,
                positionMs = 61_000L,
                playIntent = false,
                isInitialState = false,
                isSeekAction = true,
                senderLabel = "peer 跳转了进度",
                mediaReady = false,
                currentLocalPositionMs = 0L,
            ),
        )
        // Preparing media respects the queued pause intent (zero transient play).
        assertFalse(coord.resolvePreparePlayWhenReady(0L, deferPlayUntilReady = false))

        // 9 seconds later (t = 10_000ms), media finally becomes READY -> apply at NOW with fresh suppression.
        val action = coord.consumePendingRemoteOnReady(requestSerial = 0L, currentLocalPositionMs = 0L)
        assertNotNull(action)
        assertEquals(61_000L, action!!.positionMs)
        assertEquals(false, action.playIntent)
        assertTrue(action.didSeek)
        sync.onRemoteSyncApplied(
            nowMs = 10_000L,
            isPlaying = false,
            positionMs = 61_000L,
            didSeek = true,
            suppressWindowMs = action.suppressWindowMs,
        )
        // Echo is suppressed at apply time, then released after READY + settle window.
        assertFalse(sync.shouldBroadcastLocalEvent(10_100L))
        sync.onPlaybackReady(10_500L)
        assertFalse(sync.shouldBroadcastLocalEvent(10_700L))
        assertTrue(sync.shouldBroadcastLocalEvent(11_000L))

        // Switching to Room B or leaving Room A discards Room A's queued action.
        assertNull(
            coord.onRemoteCommandReceived(
                sessionId = roomASession,
                positionMs = 99_000L,
                playIntent = true,
                isInitialState = false,
                isSeekAction = true,
                senderLabel = "peer",
                mediaReady = false,
                currentLocalPositionMs = 0L,
            ),
        )
        coord.onRoomSessionStarted(progress) // Switched to Room B
        assertNull(coord.consumePendingRemoteOnReady(0L, 0L))

        // Non-PiP background pause after queued remote play overrides autoplay.
        val roomBSession = coord.roomSessionId
        assertNull(
            coord.onRemoteCommandReceived(
                sessionId = roomBSession,
                positionMs = 75_000L,
                playIntent = true,
                isInitialState = false,
                isSeekAction = true,
                senderLabel = "peer",
                mediaReady = false,
                currentLocalPositionMs = 0L,
            ),
        )
        coord.onNonPipBackgroundPause()
        val afterBg = coord.consumePendingRemoteOnReady(0L, 0L)
        assertNotNull(afterBg)
        assertEquals(false, afterBg!!.playIntent)

        // Leaving room does NOT resurrect old 420s solo target.
        coord.onRoomSessionEnded(currentPlayerPlayWhenReady = false)
        assertNull(progress.pendingResumeTargetMs)
    }
}
