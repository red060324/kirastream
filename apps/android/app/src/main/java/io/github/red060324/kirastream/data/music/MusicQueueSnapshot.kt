package io.github.red060324.kirastream.data.music

import android.util.AtomicFile
import android.util.Log
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.PlayMode
import io.github.red060324.kirastream.music.domain.SourceProviderId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
internal data class MusicQueueSnapshot(
    val version: Int,
    val queue: List<AudioTrack>,
    val index: Int,
    val trackKey: String,
    val position: Long,
    val mode: PlayMode,
    val quality: AudioQuality,
    val scriptId: String?,
    val scriptVersion: String?,
) {
    fun restore(): MusicPlaybackUiState? {
        val track = queue.getOrNull(index) ?: return null
        if (version != 1 || track.key.serialized != trackKey || position < 0 ||
            queue.any { it.platform == null || it.key.providerId != SourceProviderId.LX_SCRIPT || it != safe(it) }
        ) return null
        return MusicPlaybackUiState(
            queue = queue, currentIndex = index, playMode = mode, activeQuality = quality,
            positionMs = position.coerceAtMost(track.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE),
            durationMs = track.durationMs.coerceAtLeast(0), activeOverrideScriptId = scriptId,
            scriptVersion = scriptVersion,
        )
    }

    companion object {
        private val ids = setOf("songmid", "hash", "copyrightId", "strMediaMid", "albumMid", "albumId", "hqHash", "sqHash", "resHash")
        private val safeId = Regex("[A-Za-z0-9_.-]{1,256}")

        private fun safe(track: AudioTrack) = track.copy(
            coverUrl = track.coverUrl.takeIf { it.startsWith("https://") && it.none { c -> c in "?@#" } }.orEmpty(),
            extra = track.extra.filter { (name, value) -> name in ids && safeId.matches(value) },
        )

        fun from(s: MusicPlaybackUiState) = MusicQueueSnapshot(
            1, s.queue.map(::safe), s.currentIndex, s.currentTrack?.key?.serialized.orEmpty(),
            s.positionMs, s.playMode, s.activeQuality, s.activeOverrideScriptId, s.scriptVersion,
        )
    }
}

/** A single ordered writer. A cleared queue replaces the previous snapshot with a tombstone. */
class MusicQueueStore(directory: File, scope: CoroutineScope) {
    private val file = AtomicFile(File(directory, "music-queue-v1.json"))
    private val writes = Channel<MusicPlaybackUiState>(Channel.CONFLATED)
    private val lock = Any()

    init {
        scope.launch(Dispatchers.IO) {
            for (state in writes) {
                try {
                    val bytes = Json.encodeToString(MusicQueueSnapshot.from(state)).encodeToByteArray()
                    synchronized(lock) {
                        val out = file.startWrite()
                        try {
                            out.write(bytes)
                            file.finishWrite(out)
                        } catch (e: Exception) {
                            file.failWrite(out)
                            throw e
                        }
                    }
                } catch (_: Exception) {
                    Log.w("MusicQueue", "Unable to persist queue")
                }
            }
        }
    }

    fun save(state: MusicPlaybackUiState) { writes.trySend(state) }

    suspend fun restore(): MusicPlaybackUiState? = withContext(Dispatchers.IO) {
        try {
            val bytes = synchronized(lock) { file.readFully() }
            Json.decodeFromString<MusicQueueSnapshot>(bytes.decodeToString()).restore()
        } catch (_: Exception) {
            null
        }
    }
}
