package io.github.red060324.kirastream.ui.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener

@OptIn(UnstableApi::class)
internal fun ExoPlayer.observeFrames(operation: PlaybackProgress.Operation) {
    setVideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
        operation.onFrameMetadata(presentationTimeUs / 1_000L, SystemClock.elapsedRealtime())
    }
}

@OptIn(UnstableApi::class)
internal fun AnalyticsListener.EventTime.mediaTag(): Any? {
    if (windowIndex !in 0 until timeline.windowCount) return null
    return timeline.getWindow(windowIndex, Timeline.Window()).mediaItem.localConfiguration?.tag
}
