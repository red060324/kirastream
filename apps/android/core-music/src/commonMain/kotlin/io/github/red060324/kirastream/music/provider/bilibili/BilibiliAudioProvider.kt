package io.github.red060324.kirastream.music.provider.bilibili

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.ResolvedAudioStream
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.AudioSourceProvider
import io.github.red060324.kirastream.music.port.MusicSearchSource
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.ktor.client.HttpClient
import io.ktor.http.Url
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class BiliSearchResponse(
    val code: Int = -1,
    val message: String = "",
    val data: BiliSearchData? = null,
)

@Serializable
internal data class BiliSearchData(
    val result: List<BiliSearchVideoItem> = emptyList(),
)

@Serializable
internal data class BiliSearchVideoItem(
    val bvid: String = "",
    val title: String = "",
    val author: String = "",
    val pic: String = "",
    val duration: String = "",
)

@Serializable
internal data class BiliViewResponse(
    val code: Int = -1,
    val message: String = "",
    val data: BiliViewData? = null,
)

@Serializable
internal data class BiliViewData(
    val cid: Long = 0L,
    val pages: List<BiliViewPage> = emptyList(),
)

@Serializable
internal data class BiliViewPage(
    val cid: Long = 0L,
    val page: Int = 0,
)

@Serializable
internal data class BiliPlayUrlResponse(
    val code: Int = -1,
    val message: String = "",
    val data: BiliPlayUrlData? = null,
)

@Serializable
internal data class BiliPlayUrlData(
    val dash: BiliDashData? = null,
)

@Serializable
internal data class BiliDashData(
    val audio: List<BiliDashAudioStream> = emptyList(),
)

@Serializable
internal data class BiliDashAudioStream(
    val id: Int = 0,
    val bandwidth: Long = 0L,
    val codecs: String = "",
    val mimeType: String = "",
    @SerialName("mime_type")
    val mimeTypeSnake: String = "",
    val baseUrl: String = "",
    @SerialName("base_url")
    val baseUrlSnake: String = "",
    val backupUrl: List<String>? = null,
    @SerialName("backup_url")
    val backupUrlSnake: List<String>? = null,
) {
    val effectiveMimeType: String
        get() = mimeType.ifBlank { mimeTypeSnake }

    val effectiveBaseUrl: String
        get() = baseUrl.ifBlank { baseUrlSnake }

    val effectiveBackupUrls: List<String>
        get() = backupUrl?.takeIf { it.isNotEmpty() } ?: backupUrlSnake.orEmpty()
}

/**
 * Clean-room pure-KMP MIT built-in Bilibili audio provider in `:core-music` `commonMain`.
 * - Anonymous WBI video search + P1 DASH AAC-LC (`audio/mp4`, `mp4a.*`) stream resolution.
 * - Exposes `[Q128K, Q320K]` anonymously; rejects `FLAC`/`FLAC_24BIT` in exact quality mode.
 * - Emits only `Referer` and `User-Agent` in [ResolvedAudioStream.headers] (never `Cookie`).
 * - Strictly validates HTTPS stream URLs and rejects embedded userinfo.
 */
class BilibiliAudioProvider(
    httpClient: HttpClient,
    private val now: () -> Long = ::currentTimeMillis,
    sessionTtlMs: Long = BilibiliSessionManager.DEFAULT_SESSION_TTL_MS,
    private val sessionManager: BilibiliSessionManager = BilibiliSessionManager(
        httpClient = httpClient,
        now = now,
        sessionTtlMs = sessionTtlMs,
    ),
) : AudioSourceProvider, MusicSearchSource {

    override val providerId: SourceProviderId = SourceProviderId.BILIBILI
    override val sourceCode: String = SOURCE_CODE
    override val displayName: String = DISPLAY_NAME

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cidCacheLock = PlatformLock()
    private val cidCache = LinkedHashMap<String, Long>()

    override fun sourceDisplayName(sourceCode: String): String =
        if (sourceCode.equals(SOURCE_CODE, ignoreCase = true)) DISPLAY_NAME
        else super.sourceDisplayName(sourceCode)

    override fun preferredFileExtension(quality: AudioQuality): String = "m4a"

    override fun preferredMimeType(quality: AudioQuality): String = "audio/mp4"

    override fun normalizeOfflineQuality(sourceCode: String, preferred: AudioQuality): AudioQuality {
        if (!sourceCode.equals(SOURCE_CODE, ignoreCase = true)) return super.normalizeOfflineQuality(sourceCode, preferred)
        return chooseSupportedQuality(preferred)
    }

    override suspend fun supportedPlatforms(): Set<String> = setOf(SOURCE_CODE)

    override suspend fun supportedQualities(sourceCode: String): List<AudioQuality> =
        if (sourceCode.equals(SOURCE_CODE, ignoreCase = true)) SUPPORTED_QUALITIES else emptyList()

    override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
        searchTracks(query = query, limit = limit, page = 1)

    override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val pageSize = limit.coerceIn(1, 50)
        val safePage = page.coerceAtLeast(1)

        var staleMixinKey: String? = null
        for (attempt in 0..1) {
            val session = sessionManager.getSession(staleMixinKey)
            val signedQuery = BilibiliWbiSigner.signQuery(
                params = mapOf(
                    "search_type" to "video",
                    "keyword" to clean,
                    "page" to safePage.toString(),
                    "page_size" to pageSize.toString(),
                ),
                mixinKey = session.mixinKey,
                wtsSeconds = now() / 1_000L,
            )
            val body = sessionManager.executeApiGet(
                url = "$SEARCH_URL?$signedQuery",
                cookieHeader = session.cookieHeader,
            )
            val parsed = runCatching { json.decodeFromString<BiliSearchResponse>(body) }.getOrNull()
                ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 搜索结果解析失败"))

            if ((parsed.code == -403 || parsed.code == -352) && attempt == 0) {
                staleMixinKey = session.mixinKey
                continue
            }
            if (parsed.code == -352 || parsed.code == -412 || parsed.code == -403) {
                throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 搜索暂时受限，请稍后重试"))
            }
            if (parsed.code != 0) {
                throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 搜索失败"))
            }

            val seen = hashSetOf<String>()
            val tracks = mutableListOf<AudioTrack>()
            for (item in parsed.data?.result.orEmpty()) {
                val bvid = item.bvid.trim()
                if (bvid.isEmpty() || !seen.add(bvid)) continue
                val title = BilibiliWbiSigner.cleanTitle(item.title).ifBlank { bvid }
                val artist = item.author.trim().ifBlank { DISPLAY_NAME }
                val cover = BilibiliWbiSigner.normalizeCoverUrl(item.pic)
                val durationMs = BilibiliWbiSigner.parseDurationMs(item.duration)
                tracks += AudioTrack(
                    key = AudioTrackKey(
                        providerId = SourceProviderId.BILIBILI,
                        sourceCode = SOURCE_CODE,
                        trackId = bvid,
                    ),
                    title = title,
                    artist = artist,
                    album = "",
                    coverUrl = cover,
                    durationMs = durationMs,
                    extra = mapOf("bvid" to bvid),
                )
                if (tracks.size >= pageSize) break
            }
            return tracks
        }
        throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 搜索暂时受限，请稍后重试"))
    }

    override suspend fun resolveStream(
        track: AudioTrack,
        preferredQuality: AudioQuality,
        overrideScriptId: String?,
    ): ResolvedAudioStream {
        if (track.key.providerId != SourceProviderId.BILIBILI ||
            !track.key.sourceCode.equals(SOURCE_CODE, ignoreCase = true)
        ) {
            throw MusicDomainException(
                MusicError.UnsupportedPlatform(track.key.sourceCode, "当前音源不支持该平台"),
            )
        }
        val chosenQuality = chooseSupportedQuality(preferredQuality)
        val bvid = track.extra["bvid"]?.trim()?.takeIf { it.isNotEmpty() } ?: track.key.trackId.trim()
        if (bvid.isEmpty()) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "无效的 Bilibili 曲目标识"))
        }

        val cid = resolvePrimaryCid(track, bvid)

        var staleMixinKey: String? = null
        for (attempt in 0..1) {
            val session = sessionManager.getSession(staleMixinKey)
            val signedQuery = BilibiliWbiSigner.signQuery(
                params = mapOf(
                    "bvid" to bvid,
                    "cid" to cid.toString(),
                    "fnval" to "16",
                    "fnver" to "0",
                    "fourk" to "0",
                ),
                mixinKey = session.mixinKey,
                wtsSeconds = now() / 1_000L,
            )
            val body = sessionManager.executeApiGet(
                url = "$PLAYURL_URL?$signedQuery",
                cookieHeader = session.cookieHeader,
            )
            val parsed = runCatching { json.decodeFromString<BiliPlayUrlResponse>(body) }.getOrNull()
                ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 音频流响应解析失败"))

            if ((parsed.code == -403 || parsed.code == -352) && attempt == 0) {
                staleMixinKey = session.mixinKey
                continue
            }
            if (parsed.code == -352 || parsed.code == -412 || parsed.code == -403) {
                throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 音频暂时受限，请稍后重试"))
            }
            if (parsed.code != 0) {
                throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 音频解析失败"))
            }

            val aacStreams = parsed.data?.dash?.audio.orEmpty().filter { stream ->
                stream.effectiveMimeType.equals("audio/mp4", ignoreCase = true) &&
                    stream.codecs.trim().lowercase().startsWith("mp4a.")
            }
            if (aacStreams.isEmpty()) {
                throw MusicDomainException(MusicError.NetworkFailure(userMessage = "未找到可用的 Bilibili AAC 音频流"))
            }

            val orderedStreams = prioritizeStreams(aacStreams, chosenQuality)
            val validUrl = pickFirstValidHttpsStreamUrl(orderedStreams)
                ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 未返回合法的加密音频地址"))

            return ResolvedAudioStream(
                url = validUrl,
                quality = chosenQuality,
                headers = mapOf(
                    "Referer" to BilibiliSessionManager.BILIBILI_REFERER,
                    "User-Agent" to BilibiliSessionManager.BILIBILI_USER_AGENT,
                ),
                expiresAtEpochMs = BilibiliWbiSigner.computeExpiresAtEpochMs(validUrl, now()),
            )
        }
        throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 音频暂时受限，请稍后重试"))
    }

    private suspend fun resolvePrimaryCid(track: AudioTrack, bvid: String): Long {
        val fromExtra = track.extra["cid"]?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        if (fromExtra != null) {
            putCidCache(bvid, fromExtra)
            return fromExtra
        }
        val cachedCid = getCidCache(bvid)
        if (cachedCid != null) return cachedCid

        val session = sessionManager.getSession()
        val body = sessionManager.executeApiGet(
            url = "$VIEW_URL?bvid=${BilibiliWbiSigner.encodeRfc3986(bvid)}",
            cookieHeader = session.cookieHeader,
        )
        val parsed = runCatching { json.decodeFromString<BiliViewResponse>(body) }.getOrNull()
            ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 视频信息解析失败"))
        if (parsed.code != 0) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "Bilibili 视频信息获取失败"))
        }
        val cid = parsed.data?.pages?.firstOrNull { it.cid > 0L }?.cid
            ?: parsed.data?.cid?.takeIf { it > 0L }
            ?: throw MusicDomainException(MusicError.NetworkFailure(userMessage = "未找到可播放的 Bilibili 音频分集"))
        putCidCache(bvid, cid)
        return cid
    }

    private fun getCidCache(bvid: String): Long? = cidCacheLock.withLock {
        val existing = cidCache.remove(bvid) ?: return@withLock null
        cidCache[bvid] = existing
        existing
    }

    private fun putCidCache(bvid: String, cid: Long) = cidCacheLock.withLock {
        cidCache.remove(bvid)
        cidCache[bvid] = cid
        while (cidCache.size > MAX_CID_CACHE_SIZE) {
            val oldest = cidCache.keys.firstOrNull() ?: break
            cidCache.remove(oldest)
        }
    }

    private fun chooseSupportedQuality(preferred: AudioQuality): AudioQuality =
        if (preferred in SUPPORTED_QUALITIES) {
            preferred
        } else {
            AudioQuality.fallbackOrderFrom(preferred).firstOrNull { it in SUPPORTED_QUALITIES }
                ?: AudioQuality.Q320K
        }

    private fun prioritizeStreams(
        streams: List<BiliDashAudioStream>,
        target: AudioQuality,
    ): List<BiliDashAudioStream> = when (target) {
        AudioQuality.Q320K -> streams.sortedWith(
            compareByDescending<BiliDashAudioStream> { it.id == STREAM_ID_192K }
                .thenByDescending { it.bandwidth }
                .thenByDescending { it.id },
        )
        else -> streams.sortedWith(
            compareByDescending<BiliDashAudioStream> { it.id == STREAM_ID_132K }
                .thenByDescending { it.id == STREAM_ID_64K }
                .thenBy { it.bandwidth }
                .thenBy { it.id },
        )
    }

    private fun pickFirstValidHttpsStreamUrl(streams: List<BiliDashAudioStream>): String? {
        for (stream in streams) {
            val candidates = buildList {
                if (stream.effectiveBaseUrl.isNotBlank()) add(stream.effectiveBaseUrl)
                addAll(stream.effectiveBackupUrls)
            }
            for (rawUrl in candidates) {
                val valid = validateStrictBilibiliStreamUrl(rawUrl)
                if (valid != null) return valid
            }
        }
        return null
    }

    companion object {
        const val SOURCE_CODE: String = "bili"
        const val DISPLAY_NAME: String = "Bilibili"
        const val SEARCH_URL: String = "https://api.bilibili.com/x/web-interface/wbi/search/type"
        const val VIEW_URL: String = "https://api.bilibili.com/x/web-interface/view"
        const val PLAYURL_URL: String = "https://api.bilibili.com/x/player/wbi/playurl"
        const val MAX_CID_CACHE_SIZE: Int = 64

        private const val STREAM_ID_64K: Int = 30216
        private const val STREAM_ID_132K: Int = 30232
        private const val STREAM_ID_192K: Int = 30280

        val SUPPORTED_QUALITIES: List<AudioQuality> = listOf(AudioQuality.Q128K, AudioQuality.Q320K)

        internal fun validateStrictBilibiliStreamUrl(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val validated = runCatching {
                MusicHttpGuard.validateHttpUrl(trimmed, requireHttps = true)
            }.getOrNull() ?: return null
            val parsed = runCatching { Url(validated) }.getOrNull() ?: return null
            if (parsed.host.isBlank()) return null
            if (parsed.user != null || parsed.password != null) return null
            val authority = validated
                .substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            if ('@' in authority) return null
            return validated
        }
    }
}
