package io.github.red060324.kirastream.ui.player

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.ListenerSet
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.DefaultAnalyticsCollector
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class PlayerRoadRoomTest : PlayerRoadHarness() {
    private fun withRoom(roads: List<List<String>>, test: (ExoPlayer) -> Unit) {
        show(fixture.launch(roads))
        ready("0/4")
        // Do not present an external share sheet or send an invitation from a test.
        val monitor = instrumentation.addMonitor(
            IntentFilter(Intent.ACTION_CHOOSER), Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true,
        )
        try {
            tap("一起看")
            tap("创建房间并分享邀请链接")
            await("host") { fixture.room.size == 1 }
            tap("选集")
            joinPeer()
            await("two active playback screens") {
                fixture.room.size == 2 && main { players.size == 2 && players.all { it.isPlaying } }
            }
            val remote = main { players.last() }
            assertTrue(main { remote.currentMediaItem?.localConfiguration?.uri?.path == "/peer/5.mp4" })
            assertTrue(fixture.commands.isEmpty())
            test(remote)
            unmount()
            await("both pages closed") { fixture.room.isEmpty() && fixture.connections.isEmpty() }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun peerCanPauseAndSeekWhileHostIsChoosing() {
        withRoom(listOf(fixture.a, fixture.a.take(3))) { remote ->
            switchTo(size = 3)
            await("picker") { hasText("切换到线路 2") }
            main { remote.pause() }
            await("remote pause") { main { !player.playWhenReady && !remote.playWhenReady } }
            main { remote.seekTo(61_000) }
            await("remote seek") { main { player.currentPosition == 61_000L } }
            tap("取消")
            assertTrue(main { !player.playWhenReady && player.currentPosition == 61_000L })
            SystemClock.sleep(350)
            assertEquals(listOf("pause", "seek"), fixture.commands)
            assertEquals(listOf("0/4"), fixture.resolves)
        }
    }

    private fun afterRoundTrip(test: (ExoPlayer) -> Unit) {
        withRoom(listOf(fixture.a, fixture.b)) { remote ->
            val old = main { player.currentTimeline }
            switchTo()
            ready("1/5")
            switchTo(0, 7)
            ready("0/4")
            SystemClock.sleep(1600)
            assertTrue(fixture.commands.isEmpty())
            val before = main { remote.currentPosition }
            val now = SystemClock.elapsedRealtime()
            main { player.deliverOldEvents(old) }
            ui.waitForIdle()
            SystemClock.sleep(300)
            assertTrue(fixture.commands.isEmpty())
            val elapsed = SystemClock.elapsedRealtime() - now
            assertTrue(main { remote.currentPosition - before in 1..(elapsed + 1000L) })
            assertEquals(listOf("0/4", "1/5", "0/4"), fixture.resolves)
            assertFalse(hasText("重试"))
            assertTrue(main { player.isPlaying && remote.isPlaying })
            test(remote)
        }
    }

    @Test fun stalePlaybackEventsAreIgnoredButLatestPauseIsRelayedOnce() {
        afterRoundTrip { remote ->
            main { player.pause() }
            await("pause relayed") { main { !remote.playWhenReady && !player.playWhenReady } }
            SystemClock.sleep(350)
            assertEquals(listOf("pause"), fixture.commands)
            // Let the Android clipboard preview from the local invitation expire.
            if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("roadCapture") == "true") {
                SystemClock.sleep(3500)
                capture("room-pause")
            }
        }
    }

    @Test fun stalePlaybackEventsAreIgnoredButLatestSeekIsRelayedOnce() {
        afterRoundTrip { remote ->
            main { player.seekTo(63_000) }
            await("seek relayed") { main { remote.currentPosition in 63_000L..65_000L && remote.isPlaying } }
            SystemClock.sleep(350)
            assertTrue(main { player.isPlaying && kotlin.math.abs(player.currentPosition - remote.currentPosition) < 1500 })
            assertEquals(listOf("seek"), fixture.commands)
        }
    }

    @Test fun preparingAnotherRoadMustNotBroadcastAPlayCommandToAPausedPeer() {
        withRoom(listOf(fixture.a, fixture.b)) { remote ->
            main { remote.pause() }
            await("remote pause") { main { !player.playWhenReady } }
            SystemClock.sleep(1600)
            assertEquals(listOf("pause"), fixture.commands)
            switchTo()
            ready("1/5")
            SystemClock.sleep(350)
            assertEquals(listOf("pause"), fixture.commands)
            assertTrue(main { !remote.playWhenReady })
            main { player.seekTo(52_000) }
            await("new seek") { main { remote.currentPosition == 52_000L } }
            SystemClock.sleep(350)
            assertTrue(main { !remote.playWhenReady })
            assertEquals(listOf("pause", "seek"), fixture.commands)
        }
    }

    /** Replay old EventTime values through the actual registered listeners in pinned Media3 1.5.1. */
    private fun ExoPlayer.deliverOldEvents(old: Timeline) {
        val event = AnalyticsListener.EventTime(
            SystemClock.elapsedRealtime(), old, 0, null, 420_000,
            currentTimeline, 0, null, currentPosition, totalBufferedDuration,
        )
        val previous = old.getWindow(0, Timeline.Window()).mediaItem
        assertNotSame(currentMediaItem?.localConfiguration?.tag, previous.localConfiguration?.tag)
        val position = Player.PositionInfo(null, 0, previous, null, 0, 420_000L, 420_000L, -1, -1)
        val send = DefaultAnalyticsCollector::class.java.getDeclaredMethod(
            "sendEvent", AnalyticsListener.EventTime::class.java, Int::class.javaPrimitiveType,
            ListenerSet.Event::class.java,
        ).apply { isAccessible = true }
        fun dispatch(kind: Int, callback: ListenerSet.Event<AnalyticsListener>) {
            send.invoke(analyticsCollector, event, kind, callback)
        }
        dispatch(AnalyticsListener.EVENT_RENDERED_FIRST_FRAME) {
            it.onRenderedFirstFrame(event, this, SystemClock.elapsedRealtime())
        }
        for (playing in listOf(false, true)) {
            dispatch(AnalyticsListener.EVENT_PLAY_WHEN_READY_CHANGED) {
                it.onPlayWhenReadyChanged(event, playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            }
        }
        dispatch(AnalyticsListener.EVENT_POSITION_DISCONTINUITY) {
            it.onPositionDiscontinuity(event, position, position, Player.DISCONTINUITY_REASON_SEEK)
        }
        dispatch(AnalyticsListener.EVENT_PLAYER_ERROR) {
            it.onPlayerError(event, PlaybackException("late", java.io.IOException("stale"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        }
        dispatch(AnalyticsListener.EVENT_PLAYBACK_STATE_CHANGED) {
            it.onPlaybackStateChanged(event, Player.STATE_ENDED)
        }
    }
}
