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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.MainActivity
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.ui.player.KiraMediaCache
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

    fun setPlayWhenReady(play: Boolean)
    fun seekTo(positionMs: Long)
    fun stopAndClear()
    fun currentPositionMs(): Long
    fun currentDurationMs(): Long
}

@OptIn(UnstableApi::class)
class KiraMusicService : MediaSessionService() {

    private var exoPlayer: ExoPlayer? = null
    private var forwardingPlayer: QueueForwardingPlayer? = null
    private var mediaSession: MediaSession? = null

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

        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    app?.musicPlaybackController?.onBackendIsPlayingChanged(isPlaying)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    app?.musicPlaybackController?.onBackendPlaybackStateChanged(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        ended = playbackState == Player.STATE_ENDED,
                        durationMs = player.duration.takeIf { it > 0L } ?: 0L,
                    )
                }

                override fun onPlayerError(error: PlaybackException) {
                    app?.musicPlaybackController?.onBackendError(error.localizedMessage ?: "音频播放失败")
                }
            },
        )

        val wrapped = QueueForwardingPlayer(
            delegate = player,
            hasMultipleItems = { (app?.musicPlaybackController?.state?.value?.queue?.size ?: 0) > 1 },
            isExclusiveForegroundActive = { app?.mediaFocusCoordinator?.isExclusiveForegroundActive?.value == true },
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
    ) {
        val player = exoPlayer ?: return
        val app = application as? KiraStreamApp
        val cache = app?.onlineMusicCache
        val source = buildMediaSource(
            context = this,
            track = track,
            uri = uri,
            headers = headers,
            customCacheKey = customCacheKey,
            isOfflineLocalFile = isOfflineLocalFile,
            onlineMusicCache = cache,
        )
        player.setMediaSource(source, startPositionMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = true
    }

    override fun onDestroy() {
        activeServiceRef.compareAndSet(this, null)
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
            super.play()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady && isExclusiveForegroundActive()) return
            super.setPlayWhenReady(playWhenReady)
        }
    }

    companion object {
        const val ACTION_RESTORE_MUSIC_PLAYER: String = "io.github.red060324.kirastream.ACTION_RESTORE_MUSIC_PLAYER"
        const val EXTRA_RESTORE_MUSIC_PLAYER: String = "extra_restore_music_player"
        private const val REQUEST_CODE_SESSION_ACTIVITY: Int = 20262

        private val activeServiceRef = AtomicReference<KiraMusicService?>(null)

        fun currentInstance(): KiraMusicService? = activeServiceRef.get()

        /**
         * Builds a per-track [MediaSource]:
         * - Offline files (`isOfflineLocalFile = true`) use [DefaultDataSource.Factory] directly,
         *   physically bypassing [CacheDataSource] so `onlineMusicCache` receives 0 writes.
         * - Online streams use an isolated per-track [OkHttpDataSource.Factory] carrying that track's
         *   custom headers and a stable [customCacheKey] into [onlineMusicCache].
         */
        fun buildMediaSource(
            context: Context,
            track: AudioTrack,
            uri: String,
            headers: Map<String, String>,
            customCacheKey: String?,
            isOfflineLocalFile: Boolean,
            onlineMusicCache: Cache?,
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

            val resolvedUri = if (isOfflineLocalFile && !uri.startsWith("file://")) {
                Uri.fromFile(File(uri))
            } else {
                Uri.parse(uri)
            }

            val mediaItemBuilder = MediaItem.Builder()
                .setMediaId(track.key.serialized)
                .setUri(resolvedUri)
                .setMediaMetadata(metadata)

            if (!isOfflineLocalFile && !customCacheKey.isNullOrBlank()) {
                mediaItemBuilder.setCustomCacheKey(customCacheKey)
            }

            val dataSourceFactory = if (isOfflineLocalFile) {
                DefaultDataSource.Factory(context.applicationContext)
            } else {
                val httpFactory = OkHttpDataSource.Factory(KiraMediaCache.mediaOkHttpClient).apply {
                    if (headers.isNotEmpty()) {
                        setDefaultRequestProperties(headers)
                    }
                }
                if (onlineMusicCache != null) {
                    CacheDataSource.Factory()
                        .setCache(onlineMusicCache)
                        .setUpstreamDataSourceFactory(httpFactory)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                } else {
                    httpFactory
                }
            }

            return ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(mediaItemBuilder.build())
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
                controllerFuture = MediaController.Builder(context.applicationContext, token).buildAsync()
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
        ensureServiceAndRun { service ->
            service.playResolvedSource(
                track = track,
                uri = uri,
                headers = headers,
                customCacheKey = customCacheKey,
                isOfflineLocalFile = isOfflineLocalFile,
                startPositionMs = startPositionMs,
            )
        }
    }

    override fun setPlayWhenReady(play: Boolean) {
        val service = KiraMusicService.currentInstance() ?: return
        runOnMain {
            service.playerOrNull?.playWhenReady = play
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
            service.playerOrNull?.stop()
            service.playerOrNull?.clearMediaItems()
        }
    }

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
