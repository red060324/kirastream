package io.github.red060324.kirastream.desktop.shared.storage

import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.PlayMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** Only catalog metadata crosses restarts. Playback URLs, stream headers and substitutes never do. */
@Serializable
data class DesktopQueueSnapshot(
    val queue: List<AudioTrack>,
    val index: Int,
    val position: Long,
    val mode: PlayMode,
    val quality: AudioQuality,
    val version: Int = 1,
    val trackKey: String = queue.getOrNull(index)?.key?.serialized.orEmpty(),
) {
    internal fun safe(): DesktopQueueSnapshot? {
        val current = queue.getOrNull(index) ?: return null
        if (version != 1 || position < 0 || trackKey != current.key.serialized) return null
        val tracks = queue.map { track ->
            if (!provider.matches(track.key.providerId.value) || !provider.matches(track.key.sourceCode) ||
                !id.matches(track.key.trackId)
            ) return null
            track.copy(
                coverUrl = track.coverUrl.takeIf { url ->
                    url.startsWith("https://") && url.none { it in "?@#" || it.isWhitespace() }
                }.orEmpty(),
                extra = track.extra.filter { (name, value) -> name in metadata && id.matches(value) },
            )
        }
        return copy(queue = tracks, position = position.coerceAtMost(current.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
    }

    companion object {
        private val provider = Regex("[a-z0-9_]{1,32}")
        private val id = Regex("[A-Za-z0-9_.-]{1,256}")
        private val metadata = setOf(
            "songmid", "hash", "copyrightId", "strMediaMid", "albumMid", "albumId",
            "hqHash", "sqHash", "resHash", "bvid", "cid",
        )
    }
}

class DesktopMusicQueueStore(
    private val file: Path,
    writer: (Path, String) -> Unit = ::writeAtomicText,
) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val persistence = AtomicSnapshotWriter<DesktopQueueSnapshot>(file, writer) {
        json.encodeToString(it.safe())
    }

    fun save(snapshot: DesktopQueueSnapshot) = persistence.submit(snapshot)

    suspend fun restore(): DesktopQueueSnapshot? = withContext(Dispatchers.IO) {
        runCatching {
            if (!Files.isRegularFile(file)) return@runCatching null
            val snapshot = json.decodeFromString<DesktopQueueSnapshot>(Files.readString(file))
            snapshot.safe()?.takeIf { it.queue == snapshot.queue }
        }.getOrNull()
    }

    fun flush() = persistence.close()
    override fun close() = flush()
}
