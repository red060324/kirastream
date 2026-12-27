package io.github.red060324.kirastream.ui.player

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.domain.sync.CloudProgressSyncCoordinator
import kotlinx.coroutines.delay

/**
 * Production Compose wiring for periodic local persistence + cloud progress sync.
 * Extracted so Robolectric Compose tests can directly verify per-(episodeId, profileId) reset,
 * pure-offline isolation, PlaybackProgress.canSave gating, and Watch Party initial-read skipping.
 */
@Composable
internal fun PlayerCloudSyncEffect(
    activeEpisodeId: Long,
    profileId: String,
    isPureOfflineSession: Boolean,
    watchRoomCode: String?,
    syncRepository: SyncRepository,
    syncKey: Any?,
    positionForSave: () -> Long?,
    durationProvider: () -> Long,
    onPersistLocalSnapshot: () -> Unit,
    localTickDelayMs: Long = 5_000L,
) {
    val coordinator = remember(activeEpisodeId, profileId, syncRepository) {
        CloudProgressSyncCoordinator(
            episodeId = activeEpisodeId,
            profileId = profileId,
            repository = syncRepository,
        )
    }

    LaunchedEffect(coordinator, isPureOfflineSession, watchRoomCode) {
        if (!isPureOfflineSession && watchRoomCode.isNullOrBlank()) {
            coordinator.loadInitial()
        }
    }

    LaunchedEffect(coordinator, syncKey, isPureOfflineSession) {
        var tick = 0
        while (true) {
            delay(localTickDelayMs)
            tick++
            onPersistLocalSnapshot()
            if (!isPureOfflineSession && tick % 2 == 0) {
                val pos = positionForSave() ?: continue
                val dur = durationProvider().coerceAtLeast(0L)
                if (pos > 0L) {
                    coordinator.syncProgress(positionMs = pos, durationMs = dur)
                }
            }
        }
    }
}

/**
 * Production bridge for Watch Party local play/pause/seek broadcast decisions.
 * Used directly by [PlayerScreen] and invoked directly by emulator instrumentation tests.
 */
internal fun createWatchPartyPlayerListener(
    player: Player,
    syncController: WatchPartySyncController,
    isInRoom: () -> Boolean,
    sendSync: (action: String, positionMs: Long) -> Unit,
    nowMs: () -> Long = { System.currentTimeMillis() },
    shouldProcessSeek: (Player.PositionInfo) -> Boolean = { true },
    onBeforeLocalSeekBroadcast: () -> Unit = {},
    onPlaybackStateReady: () -> Unit = {},
): Player.Listener = object : Player.Listener {
    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) {
            syncController.onPlaybackReady(nowMs())
            onPlaybackStateReady()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!isInRoom()) return
        val pos = player.currentPosition.coerceAtLeast(0L)
        val action = syncController.onLocalPlayWhenReadyChanged(
            nowMs = nowMs(),
            playWhenReady = playWhenReady,
            reasonIsUserRequest = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            positionMs = pos,
        ) ?: return
        sendSync(action, pos)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        if (!shouldProcessSeek(newPosition)) return
        if (!isInRoom()) return
        val targetMs = newPosition.positionMs.coerceAtLeast(0L)
        val action = syncController.onLocalSeek(
            nowMs = nowMs(),
            wantsPlay = player.wantsPlay(),
            targetMs = targetMs,
        ) ?: return
        onBeforeLocalSeekBroadcast()
        sendSync(action, targetMs)
    }
}

internal fun dispatchWatchPartyReplayFromEnded(
    syncController: WatchPartySyncController,
    isInRoom: () -> Boolean,
    sendSync: (action: String, positionMs: Long) -> Unit,
    nowMs: () -> Long = { System.currentTimeMillis() },
) {
    if (!isInRoom()) return
    val action = syncController.onLocalReplayFromEnded(nowMs = nowMs(), positionMs = 0L) ?: return
    sendSync(action, 0L)
}

internal fun performWatchPartyExitBack(
    player: Player,
    syncController: WatchPartySyncController,
) {
    syncController.onLocalExit()
    runCatching {
        player.pause()
        player.clearVideoSurface()
    }
}

@OptIn(UnstableApi::class)
internal fun applyProgrammaticMediaLoad(
    player: ExoPlayer,
    mediaSource: MediaSource,
    playbackSpeed: Float,
    syncController: WatchPartySyncController,
    targetPlayWhenReady: Boolean = true,
    afterStopBeforeSetSource: () -> Unit = {},
) {
    syncController.runProgrammatic {
        player.stop()
        afterStopBeforeSetSource()
        player.setMediaSource(mediaSource)
        player.setPlaybackSpeed(playbackSpeed)
        player.prepare()
        player.playWhenReady = targetPlayWhenReady
    }
}

internal fun resolveWatchPartyRemoteTargetPlaying(
    action: String,
    needSeek: Boolean,
    playWhenReady: Boolean,
    wantsPlay: Boolean,
): Boolean = when (action) {
    "play" -> true
    "pause" -> false
    else -> if (needSeek) playWhenReady else wantsPlay
}

internal fun resolveWatchPartyCreateRoomPlaying(player: Player): Boolean = player.wantsPlay()
