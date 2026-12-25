package io.github.red060324.kirastream.music.domain

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class SourceProviderId(val value: String) {
    init {
        require(value.isNotBlank()) { "SourceProviderId must not be blank" }
    }

    companion object {
        val LX_SCRIPT: SourceProviderId = SourceProviderId("lx_script")
        val BILIBILI: SourceProviderId = SourceProviderId("bilibili")
    }
}

@Serializable
enum class MusicPlatform(
    val code: String,
    val displayName: String,
) {
    WY("wy", "网易云"),
    TX("tx", "QQ音乐"),
    KW("kw", "酷我"),
    KG("kg", "酷狗"),
    MG("mg", "咪咕"),
    ;

    companion object {
        val ALL_CODES: Set<String> = entries.mapTo(linkedSetOf()) { it.code }

        fun fromCode(raw: String?): MusicPlatform? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.code == normalized }
        }
    }
}

@Serializable
enum class AudioQuality(
    val code: String,
    val label: String,
    val shortBadge: String,
    val preferredExtension: String,
) {
    Q128K("128k", "标准 128k", "128k", "mp3"),
    Q320K("320k", "高品 320k", "320k", "mp3"),
    FLAC("flac", "无损 FLAC", "FLAC", "flac"),
    FLAC_24BIT("flac24bit", "Hi-Res 24bit", "Hi-Res", "flac"),
    ;

    companion object {
        fun fromCode(raw: String?): AudioQuality? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.code == normalized }
        }

        fun fallbackOrderFrom(preferred: AudioQuality): List<AudioQuality> {
            val idx = entries.indexOf(preferred)
            if (idx < 0) return listOf(Q320K, Q128K)
            val down = entries.subList(0, idx + 1).reversed()
            val up = entries.subList(idx + 1, entries.size)
            return down + up
        }
    }
}

@Serializable
data class AudioTrackKey(
    val providerId: SourceProviderId,
    val sourceCode: String,
    val trackId: String,
) {
    init {
        require(sourceCode.isNotBlank()) { "sourceCode must not be blank" }
        require(trackId.isNotBlank()) { "trackId must not be blank" }
    }

    val serialized: String
        get() = "${providerId.value}:$sourceCode:$trackId"

    fun stableCacheKey(quality: AudioQuality): String =
        "music:${providerId.value}:$sourceCode:$trackId:${quality.code}"

    companion object {
        fun parse(raw: String): AudioTrackKey? {
            val first = raw.indexOf(':')
            if (first <= 0) return null
            val second = raw.indexOf(':', startIndex = first + 1)
            if (second <= first + 1 || second >= raw.lastIndex) return null
            return AudioTrackKey(
                providerId = SourceProviderId(raw.substring(0, first)),
                sourceCode = raw.substring(first + 1, second),
                trackId = raw.substring(second + 1),
            )
        }
    }
}

@Serializable
data class AudioTrack(
    val key: AudioTrackKey,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0L,
    val extra: Map<String, String> = emptyMap(),
) {
    val platform: MusicPlatform?
        get() = MusicPlatform.fromCode(key.sourceCode)

    val displaySubtitle: String
        get() = buildString {
            val cleanArtist = artist.trim()
            val cleanAlbum = album.trim()
            if (cleanArtist.isNotEmpty()) append(cleanArtist)
            if (cleanAlbum.isNotEmpty() && cleanAlbum != cleanArtist) {
                if (isNotEmpty()) append(" · ")
                append(cleanAlbum)
            }
        }
}

@Serializable
data class ResolvedAudioStream(
    val url: String,
    val quality: AudioQuality,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtEpochMs: Long? = null,
)

@Serializable
data class MusicOfflinePayload(
    val track: AudioTrack,
    val quality: AudioQuality,
    val localFilePath: String,
    val mimeType: String = "audio/mpeg",
)

@Serializable
data class LxScriptMetadata(
    val name: String,
    val description: String = "",
    val version: String = "",
    val author: String = "",
    val homepage: String = "",
)

@Serializable
data class LxPlatformCapability(
    val sourceCode: String,
    val qualities: List<AudioQuality>,
)

@Serializable
data class LxScriptRecord(
    val id: String,
    val metadata: LxScriptMetadata,
    val rawScript: String,
    val supportedSources: List<LxPlatformCapability> = emptyList(),
    val isActive: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
) {
    val supportedPlatformCodes: Set<String>
        get() = supportedSources.mapTo(linkedSetOf()) { it.sourceCode.lowercase() }

    fun supportsPlatform(sourceCode: String): Boolean =
        supportedSources.any { it.sourceCode.equals(sourceCode, ignoreCase = true) }

    fun qualitiesFor(sourceCode: String): List<AudioQuality> =
        supportedSources.firstOrNull { it.sourceCode.equals(sourceCode, ignoreCase = true) }?.qualities.orEmpty()
}

@Serializable
enum class LxScriptImportKind {
    HTTPS_URL,
    TEXT_PASTE,
    LOCAL_FILE,
}

@Serializable
data class LxScriptOriginMeta(
    val scriptId: String,
    val importKind: LxScriptImportKind,
    val sourceUrl: String? = null,
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
data class TrackSourceBinding(
    val scriptId: String,
    val scriptVersion: String,
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
data class MusicSourceCatalogItem(
    val id: String,
    val name: String,
    val version: String,
    val url: String,
    val author: String = "",
    val description: String = "",
    val sha256: String? = null,
    val platforms: List<String> = emptyList(),
)

@Serializable
data class LxPlatformProbeResult(
    val sourceCode: String,
    val reachable: Boolean,
    val latencyMs: Long = 0L,
    val errorSummary: String = "",
)

@Serializable
data class MusicDiscoverPlaylist(
    val id: String,
    val sourceCode: String,
    val name: String,
    val coverUrl: String = "",
    val author: String = "",
    val playCountLabel: String = "",
    val trackCount: Int = 0,
    val description: String = "",
)

@Serializable
data class MusicChartSummary(
    val id: String,
    val sourceCode: String,
    val name: String,
    val coverUrl: String = "",
    val updateFrequency: String = "",
)

@Serializable
data class MusicSearchResult(
    val platform: MusicPlatform,
    val tracks: List<AudioTrack> = emptyList(),
    val error: MusicError? = null,
)

@Serializable
data class MusicSourceSearchResult(
    val providerId: SourceProviderId,
    val sourceCode: String,
    val displayName: String,
    val tracks: List<AudioTrack> = emptyList(),
    val error: MusicError? = null,
)

@Serializable
enum class PlayMode(val label: String) {
    SEQUENTIAL("顺序播放"),
    SHUFFLE("随机播放"),
    REPEAT_ONE("单曲循环"),
    ;

    fun next(): PlayMode = when (this) {
        SEQUENTIAL -> SHUFFLE
        SHUFFLE -> REPEAT_ONE
        REPEAT_ONE -> SEQUENTIAL
    }
}

@Serializable
sealed class MusicError {
    abstract val userMessage: String

    @Serializable
    data class NoActiveScript(
        override val userMessage: String = "尚未配置音源脚本",
    ) : MusicError()

    @Serializable
    data class UnsupportedPlatform(
        val sourceCode: String,
        override val userMessage: String = "当前音源不支持该平台",
    ) : MusicError()

    @Serializable
    data class UnsupportedQuality(
        val quality: AudioQuality,
        override val userMessage: String = "当前音源不支持所选音质",
    ) : MusicError()

    @Serializable
    data class ScriptInvalid(
        override val userMessage: String = "音源脚本校验失败",
    ) : MusicError()

    @Serializable
    data class ScriptTimeout(
        override val userMessage: String = "音源解析超时",
    ) : MusicError()

    @Serializable
    data class ScriptCircuitOpen(
        override val userMessage: String = "音源脚本异常已暂停",
    ) : MusicError()

    @Serializable
    data class SecurityViolation(
        override val userMessage: String = "已拦截不安全的音源请求",
    ) : MusicError()

    @Serializable
    data class NetworkFailure(
        val httpStatus: Int? = null,
        override val userMessage: String = "网络请求失败",
    ) : MusicError()

    @Serializable
    data class OfflineFileMissing(
        override val userMessage: String = "本地离线文件缺失或已损坏",
    ) : MusicError()

    @Serializable
    data class Unexpected(
        override val userMessage: String = "音乐服务暂时不可用",
    ) : MusicError()
}

class MusicDomainException(
    val error: MusicError,
    cause: Throwable? = null,
) : Exception(error.userMessage, cause)
