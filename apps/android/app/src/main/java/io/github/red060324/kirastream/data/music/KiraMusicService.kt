package io.github.red060324.kirastream.data.music

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.MainActivity
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.provider.TrialClipPolicy
import java.io.File
import java.util.concurrent.atomic.AtomicReference

interface MusicPlayerBackend {
    fun playMedia(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long = 0L,
    )

    fun playMedia(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long,
        expectedDurationMs: Long,
    ) = playMedia(
        track = track,
        uri = uri,
        headers = headers,
        customCacheKey = customCacheKey,
        isOfflineLocalFile = isOfflineLocalFile,
        startPositionMs = startPositionMs,
    )

    fun setPlayWhenReady(play: Boolean)
    fun seekTo(positionMs: Long)
    fun stopAndClear()
    fun currentPositionMs(): Long
    fun currentDurationMs(): Long
    fun bufferedPositionMs(): Long = currentPositionMs()
    fun hasMedia(): Boolean
    fun isRunning(): Boolean
}

/** Media3 may fill an unattributed event with the current window but no matching period. */
@OptIn(UnstableApi::class)
internal fun AnalyticsListener.EventTime.belongsToAudioItem(id: String): Boolean {
    val period = mediaPeriodId ?: return false
    if (windowIndex !in 0 until timeline.windowCount) return false
    return try {
        val index = timeline.getIndexOfPeriod(period.periodUid)
        index in 0 until timeline.periodCount &&
            timeline.getPeriod(index, Timeline.Period()).windowIndex == windowIndex &&
            timeline.getWindow(windowIndex, Timeline.Window()).mediaItem.mediaId == id
    } catch (_: RuntimeException) {
        // A stale or incompatible timeline must never stop the playback callback thread.
        false
    }
}

@OptIn(UnstableApi::class)
class KiraMusicService : MediaSessionService() {

    private interface PlaybackEvents : Player.Listener, AnalyticsListener
    private var listener: PlaybackEvents? = null
    private var exoPlayer: ExoPlayer? = null
    private var forwardingPlayer: QueueForwardingPlayer? = null
    private var mediaSession: MediaSession? = null
    @Volatile private var trialGatePending: Boolean = false
    @Volatile private var audioConfirmed: Boolean = false
    private var activeExpectedDurationMs: Long = 0L
    private var activeIsOffline: Boolean = false
    private var activeCustomCacheKey: String? = null
    private var activeStreamCache: MusicStreamCache? = null
    private var activePlaybackInstance: Long = -1L

    val playerOrNull: ExoPlayer?
        get() = exoPlayer

    val sessionOrNull: MediaSession?
        get() = mediaSession

    override fun onCreate() {
        super.onCreate()
        val app = application as? KiraStreamApp

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        val wrapped = QueueForwardingPlayer(
            delegate = player,
            hasMultipleItems = { (app?.musicPlaybackController?.state?.value?.queue?.size ?: 0) > 1 },
            isExclusiveForegroundActive = { app?.mediaFocusCoordinator?.isExclusiveForegroundActive?.value == true },
            onPlayIntent = { play ->
                if (play) app?.musicPlaybackController?.resumeFromSystem() else app?.musicPlaybackController?.pause()
            },
            onSkipNext = { app?.musicPlaybackController?.skipNext(manual = true) },
            onSkipPrevious = { app?.musicPlaybackController?.skipPrevious() },
        )

        val restoreIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_RESTORE_MUSIC_PLAYER
            putExtra(EXTRA_RESTORE_MUSIC_PLAYER, true)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            REQUEST_CODE_SESSION_ACTIVITY,
            restoreIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val session = MediaSession.Builder(this, wrapped)
            .setSessionActivity(sessionActivity)
            .build()

        exoPlayer = player
        forwardingPlayer = wrapped
        mediaSession = session
        activeServiceRef.set(this)
        app?.musicPlaybackController?.onServiceAttached(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    fun playResolvedSource(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long = 0L,
        expectedDurationMs: Long = track.durationMs,
    ) {
        val player = exoPlayer ?: return
        val app = application as? KiraStreamApp
        val controller = app?.musicPlaybackController ?: return
        if (app.mediaFocusCoordinator.isExclusiveForegroundActive.value) {
            controller.pause()
            return
        }
        val instance = controller.state.value.instance
        val id = "${track.key.serialized}:$instance"
        val cache = if (isOfflineLocalFile) null else app.musicStreamCache
        val source = buildMediaSource(
            context = this,
            track = track,
            uri = uri,
            headers = headers,
            customCacheKey = customCacheKey,
            isOfflineLocalFile = isOfflineLocalFile,
            streams = cache,
            mediaId = id,
            expires = controller.expires,
            onHole = if (uri.isEmpty()) controller.resolveMissingBytes() else null,
        )
        val needsGate = !isOfflineLocalFile && expectedDurationMs >= TrialClipPolicy.MIN_EXPECTED_DURATION_MS
        removePlaybackEvents()
        trialGatePending = needsGate
        audioConfirmed = false
        activeExpectedDurationMs = expectedDurationMs
        activeIsOffline = isOfflineLocalFile
        activeCustomCacheKey = customCacheKey
        activeStreamCache = cache
        activePlaybackInstance = instance
        // Explicitly set playWhenReady BEFORE setMediaSource/prepare to clear stale true from prior track/quality switch.
        player.playWhenReady = !needsGate
        player.setMediaSource(source, startPositionMs.coerceAtLeast(0L))
        val events = object : PlaybackEvents {
            private fun current() = listener === this && currentInstance() === this@KiraMusicService &&
                controller.state.value.instance == instance && player.currentMediaItem?.mediaId == id

            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                if (current() && !trialGatePending && player.playWhenReady && eventTime.belongsToAudioItem(id)) {
                    controller.onAudioAdvancing(instance)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (current()) controller.onBackendIsPlayingChanged(isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!current()) return
                evaluateMediaReadiness(
                    controller = controller,
                    playbackState = playbackState,
                    actualDurationMs = player.duration,
                    audioTrackSelected = player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO),
                    fromTimeline = false,
                )
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!current()) return
                val state = player.playbackState
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) {
                    evaluateMediaReadiness(
                        controller = controller,
                        playbackState = state,
                        actualDurationMs = player.duration,
                        audioTrackSelected = player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO),
                        fromTimeline = true,
                    )
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) {
                if (current()) controller.savePosition()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!current()) return
                val causes = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
                controller.onBackendError(
                    httpCode = causes.filterIsInstance<MusicStreamHttpException>().firstOrNull()?.statusCode,
                    versionChanged = causes.any { it is MusicStreamVersionException },
                    nonAudio = causes.any { it is MusicStreamNonAudioException },
                    sourceError = isSourcePlaybackError(error),
                )
            }
        }
        listener = events
        player.addListener(events)
        player.addAnalyticsListener(events)
        player.prepare()
    }

    internal fun evaluateMediaReadiness(
        controller: MusicPlaybackController,
        playbackState: Int,
        actualDurationMs: Long,
        audioTrackSelected: Boolean,
        fromTimeline: Boolean,
    ) {
        val player = exoPlayer ?: return
        val instance = activePlaybackInstance
        val cache = activeStreamCache
        val cacheKey = activeCustomCacheKey
        val normalizedDuration = actualDurationMs.coerceAtLeast(0L)

        if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) {
            if (normalizedDuration > 0L) {
                if (TrialClipPolicy.isSuspectedTrialClip(activeExpectedDurationMs, normalizedDuration, activeIsOffline)) {
                    if (cacheKey != null) {
                        cache?.invalidate(cacheKey)
                    }
                    stopMedia()
                    controller.onBackendTrialClipDetected(instance, normalizedDuration)
                    return
                }
                if (!audioConfirmed && cacheKey != null && audioTrackSelected) {
                    cache?.confirmAudio(cacheKey)
                    audioConfirmed = true
                }
                if (trialGatePending) {
                    trialGatePending = false
                    if (controller.acceptsStart(instance)) {
                        player.playWhenReady = true
                    }
                }
            } else if (playbackState == Player.STATE_READY && trialGatePending) {
                // C.TIME_UNSET headless/chunked stream: release gate to prevent deadlock,
                // but defer confirmAudio until onTimelineChanged provides a positive duration.
                trialGatePending = false
                if (controller.acceptsStart(instance)) {
                    player.playWhenReady = true
                }
            }
        }

        if (!fromTimeline) {
            controller.onBackendPlaybackStateChanged(
                playbackState == Player.STATE_BUFFERING,
                playbackState == Player.STATE_ENDED,
                normalizedDuration,
            )
        }
    }

    fun setPlayWhenReady(play: Boolean) {
        if (play && trialGatePending) return
        exoPlayer?.playWhenReady = play
    }

    private fun removePlaybackEvents() {
        val previous = listener ?: return
        listener = null
        exoPlayer?.removeAnalyticsListener(previous)
        exoPlayer?.removeListener(previous)
    }

    fun stopMedia() {
        removePlaybackEvents()
        trialGatePending = false
        audioConfirmed = false
        activeExpectedDurationMs = 0L
        activeIsOffline = false
        activeCustomCacheKey = null
        activeStreamCache = null
        activePlaybackInstance = -1L
        exoPlayer?.playWhenReady = false
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
    }

    override fun onDestroy() {
        if (currentInstance() === this) {
            val controller = (application as KiraStreamApp).musicPlaybackController
            controller.savePosition()
            activeServiceRef.compareAndSet(this, null)
            controller.onServiceDetached()
        }
        stopMedia()
        // CRITICAL: Never release process-scoped app.onlineMusicCache here!
        runCatching { mediaSession?.release() }
        mediaSession = null
        forwardingPlayer = null
        runCatching { exoPlayer?.release() }
        exoPlayer = null
        super.onDestroy()
    }

    internal class QueueForwardingPlayer(
        delegate: Player,
        private val hasMultipleItems: () -> Boolean,
        private val isExclusiveForegroundActive: () -> Boolean,
        private val onSkipNext: () -> Unit,
        private val onSkipPrevious: () -> Unit,
        private val onPlayIntent: ((Boolean) -> Unit)? = null,
    ) : ForwardingPlayer(delegate) {

        override fun getAvailableCommands(): Player.Commands {
            val base = super.getAvailableCommands()
            return if (hasMultipleItems()) {
                base.buildUpon()
                    .add(COMMAND_SEEK_TO_NEXT)
                    .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(COMMAND_SEEK_TO_PREVIOUS)
                    .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            } else {
                base
            }
        }

        override fun isCommandAvailable(command: Int): Boolean {
            if (hasMultipleItems() && (
                    command == COMMAND_SEEK_TO_NEXT ||
                        command == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ||
                        command == COMMAND_SEEK_TO_PREVIOUS ||
                        command == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                    )
            ) {
                return true
            }
            return super.isCommandAvailable(command)
        }

        override fun hasNextMediaItem(): Boolean = hasMultipleItems()

        override fun hasPreviousMediaItem(): Boolean = hasMultipleItems()

        override fun seekToNext() {
            onSkipNext()
        }

        override fun seekToNextMediaItem() {
            onSkipNext()
        }

        override fun seekToPrevious() {
            onSkipPrevious()
        }

        override fun seekToPreviousMediaItem() {
            onSkipPrevious()
        }

        override fun play() {
            if (isExclusiveForegroundActive()) return
            onPlayIntent?.invoke(true) ?: super.play()
        }

        override fun pause() {
            onPlayIntent?.invoke(false) ?: super.pause()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady && isExclusiveForegroundActive()) return
            onPlayIntent?.invoke(playWhenReady) ?: super.setPlayWhenReady(playWhenReady)
        }
    }

    companion object {
        const val ACTION_RESTORE_MUSIC_PLAYER: String = "io.github.red060324.kirastream.ACTION_RESTORE_MUSIC_PLAYER"
        const val EXTRA_RESTORE_MUSIC_PLAYER: String = "extra_restore_music_player"
        private const val REQUEST_CODE_SESSION_ACTIVITY: Int = 20262

        private val activeServiceRef = AtomicReference<KiraMusicService?>(null)

        fun currentInstance(): KiraMusicService? = activeServiceRef.get()

        /** Offline reads bypass the online cache. Online addresses stay out of session metadata. */
        fun buildMediaSource(
            context: Context,
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            streams: MusicStreamCache? = null,
            mediaId: String = track.key.serialized,
            expires: Long? = null,
            onHole: (suspend () -> ResolvedAudioStream)? = null,
        ): MediaSource {
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album)
                .apply {
                    if (track.coverUrl.isNotBlank()) {
                        setArtworkUri(Uri.parse(track.coverUrl))
                    }
                }
                .build()

            val resolvedUri = if (isOfflineLocalFile) {
                if (uri.startsWith("file://")) Uri.parse(uri) else Uri.fromFile(File(uri))
            } else {
                Uri.parse("music://stream")
            }

            val mediaItemBuilder = MediaItem.Builder()
                .setMediaId(mediaId)
                .setUri(resolvedUri)
                .setMediaMetadata(metadata)

            if (!isOfflineLocalFile && !customCacheKey.isNullOrBlank()) {
                mediaItemBuilder.setCustomCacheKey(customCacheKey)
            }

            val dataSourceFactory = if (isOfflineLocalFile) {
                DefaultDataSource.Factory(context.applicationContext)
            } else {
                requireNotNull(streams).factory(requireNotNull(customCacheKey), uri, headers, expires, onHole)
            }

            return ProgressiveMediaSource.Factory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy())
                .createMediaSource(mediaItemBuilder.build())
        }

        /**
         * Explicit whitelist for upstream/stream/media-format errors eligible for auto-fallback.
         * Local audio output (`5000..5999`, incl. offload `5003`/`5004`), decoder resource
         * reclamation (`4006`), DRM (`6000..6999`), and runtime/remote errors (`1000..1999`)
         * are strictly classified as `false` so they never poison healthy scripts or trigger fallback.
         */
        internal fun isSourcePlaybackError(error: PlaybackException): Boolean {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
            if (causes.any {
                    it is MusicStreamHttpException ||
                        it is MusicStreamNonAudioException ||
                        it is MusicStreamVersionException ||
                        it is MusicHoleException ||
                        it is java.io.IOException
                }
            ) {
                return true
            }
            val code = error.errorCode
            return code in 2000..2999 || code in 3000..3999 || code in 4001..4005
        }

        internal fun loadErrorHandlingPolicy(): LoadErrorHandlingPolicy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                // Expiry, representation changes, HTTP 4xx/5xx, and non-audio payloads belong to controller recovery.
                val noRetry = generateSequence<Throwable>(info.exception) { it.cause }
                    .take(8)
                    .any { cause ->
                        cause is MusicStreamNonAudioException ||
                            cause is MusicStreamVersionException ||
                            cause is MusicHoleException ||
                            (cause is MusicStreamHttpException && cause.statusCode in 400..599)
                    }
                if (noRetry) return C.TIME_UNSET
                if (info.errorCount >= 2) return C.TIME_UNSET
                return super.getRetryDelayMsFor(info)
            }
        }
    }
}

@OptIn(UnstableApi::class)
class ServiceBackedMusicPlayerBackend(
    private val context: Context,
) : MusicPlayerBackend {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var pendingAction: ((KiraMusicService) -> Unit)? = null

    fun detach() {
        pendingAction = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    fun onServiceAttached(service: KiraMusicService) {
        val action = pendingAction
        pendingAction = null
        if (action != null) {
            runOnMain { action(service) }
        }
    }

    private fun ensureServiceAndRun(block: (KiraMusicService) -> Unit) {
        val existing = KiraMusicService.currentInstance()
        if (existing != null) {
            runOnMain { block(existing) }
            return
        }
        pendingAction = block
        runOnMain {
            if (controllerFuture == null || controllerFuture?.isDone == true && KiraMusicService.currentInstance() == null) {
                val token = SessionToken(
                    context.applicationContext,
                    ComponentName(context.applicationContext, KiraMusicService::class.java),
                )
                val future = MediaController.Builder(context.applicationContext, token).buildAsync()
                controllerFuture = future
                future.addListener({
                    if (controllerFuture === future && runCatching { future.get() }.isFailure) {
                        controllerFuture = null
                        if (pendingAction != null) {
                            pendingAction = null
                            (context.applicationContext as KiraStreamApp).musicPlaybackController.onBackendError(sourceError = false)
                        }
                    }
                }, androidx.core.content.ContextCompat.getMainExecutor(context))
            }
        }
    }

    override fun playMedia(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long,
    ) {
        playMedia(
            track = track,
            uri = uri,
            headers = headers,
            customCacheKey = customCacheKey,
            isOfflineLocalFile = isOfflineLocalFile,
            startPositionMs = startPositionMs,
            expectedDurationMs = track.durationMs,
        )
    }

    override fun playMedia(
        track: AudioTrack,
        uri: String,
        headers: Map<String, String>,
        customCacheKey: String?,
        isOfflineLocalFile: Boolean,
        startPositionMs: Long,
        expectedDurationMs: Long,
    ) {
        val controller = (context.applicationContext as KiraStreamApp).musicPlaybackController
        val instance = controller.state.value.instance
        ensureServiceAndRun { service ->
            if (!controller.acceptsStart(instance) || KiraMusicService.currentInstance() !== service) return@ensureServiceAndRun
            service.playResolvedSource(
                track = track,
                uri = uri,
                headers = headers,
                customCacheKey = customCacheKey,
                isOfflineLocalFile = isOfflineLocalFile,
                startPositionMs = startPositionMs,
                expectedDurationMs = expectedDurationMs,
            )
        }
    }

    override fun setPlayWhenReady(play: Boolean) {
        val service = KiraMusicService.currentInstance() ?: return
        runOnMain {
            service.setPlayWhenReady(play)
        }
    }

    override fun seekTo(positionMs: Long) {
        val service = KiraMusicService.currentInstance() ?: return
        runOnMain {
            service.playerOrNull?.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    override fun stopAndClear() {
        pendingAction = null
        val service = KiraMusicService.currentInstance() ?: return
        runOnMain {
            service.stopMedia()
        }
    }

    override fun hasMedia() = KiraMusicService.currentInstance()?.playerOrNull?.currentMediaItem != null
    override fun isRunning() = KiraMusicService.currentInstance()?.playerOrNull?.isPlaying == true
    override fun bufferedPositionMs() = KiraMusicService.currentInstance()?.playerOrNull?.bufferedPosition ?: 0L

    override fun currentPositionMs(): Long {
        val service = KiraMusicService.currentInstance() ?: return 0L
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            service.playerOrNull?.currentPosition?.coerceAtLeast(0L) ?: 0L
        } else {
            0L
        }
    }

    override fun currentDurationMs(): Long {
        val service = KiraMusicService.currentInstance() ?: return 0L
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            service.playerOrNull?.duration?.takeIf { it > 0L } ?: 0L
        } else {
            0L
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
