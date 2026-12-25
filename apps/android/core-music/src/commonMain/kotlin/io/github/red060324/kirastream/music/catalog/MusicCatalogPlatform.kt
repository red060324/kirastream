package io.github.red060324.kirastream.music.catalog

import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.LyricsDocument
import io.github.red060324.kirastream.music.domain.MusicChartSummary
import io.github.red060324.kirastream.music.domain.MusicDiscoverPlaylist
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSearchResult
import io.github.red060324.kirastream.music.domain.MusicSourceSearchResult
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.github.red060324.kirastream.music.port.MusicSearchSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class ParsedExternalPlaylistRef(
    val platform: MusicPlatform,
    val playlistId: String,
    val canonicalUrl: String,
)

enum class PlaylistCompleteness(val warning: String?) {
    COMPLETE(null),
    RESTRICTED("部分歌曲访问受限，未同步"),
    INCOMPLETE("歌单未加载完整，请重试"),
}

data class ExternalPlaylistDetail(
    val sourceCode: String,
    val playlistId: String,
    val name: String,
    val coverUrl: String,
    val tracks: List<AudioTrack>,
    val completeness: PlaylistCompleteness = PlaylistCompleteness.COMPLETE,
) {
    fun requireComplete(): ExternalPlaylistDetail {
        check(completeness == PlaylistCompleteness.COMPLETE) { completeness.warning.orEmpty() }
        return this
    }
}

interface MusicCatalogPlatform {
    val platform: MusicPlatform

    suspend fun searchTracks(query: String, limit: Int = 25): List<AudioTrack>
    suspend fun searchTracks(query: String, limit: Int = 25, page: Int): List<AudioTrack> =
        if (page <= 1) searchTracks(query, limit) else emptyList()

    suspend fun fetchDiscoverPlaylists(limit: Int = 18): List<MusicDiscoverPlaylist>
    suspend fun fetchDiscoverPlaylists(limit: Int = 18, page: Int): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(limit)

    suspend fun fetchCharts(): List<MusicChartSummary>
    suspend fun fetchChartTracks(chartId: String, limit: Int = 50): List<AudioTrack>
    suspend fun fetchPlaylistDetail(playlistId: String): ExternalPlaylistDetail
    suspend fun fetchPlaylistSample(playlistId: String, limit: Int): List<AudioTrack> =
        fetchPlaylistDetail(playlistId).tracks.take(limit)
    suspend fun fetchLyrics(track: AudioTrack): LyricsDocument?
}

object ExternalPlaylistLinkParser {
    private val WY_REGEX = Regex("""(?:music\.163\.com/(?:#/)?(?:playlist|m/playlist)\?[^#\s]*\bid=|wy:)(\d+)""", RegexOption.IGNORE_CASE)
    private val TX_REGEX = Regex("""(?:y\.qq\.com/n/ryqq/playlist/|i\.y\.qq\.com/n2/m/share/details/taoge\.html\?[^#\s]*\bid=|tx:)(\d+)""", RegexOption.IGNORE_CASE)
    private val KW_REGEX = Regex("""(?:kuwo\.cn/playlist_detail/|kw:)(\d+)""", RegexOption.IGNORE_CASE)
    private val KG_REGEX = Regex("""(?:kugou\.com/yy/special/single/|kg:)([A-Za-z0-9_]+)""", RegexOption.IGNORE_CASE)
    private val MG_REGEX = Regex("""(?:music\.migu\.cn/v3/music/playlist/|mg:)(\d+)""", RegexOption.IGNORE_CASE)
    private val DIGITS_ONLY = Regex("""^\d{5,20}$""")

    fun parse(rawInput: String, fallbackPlatform: MusicPlatform? = null): ParsedExternalPlaylistRef? {
        val text = rawInput.trim()
        if (text.isEmpty()) return null

        WY_REGEX.find(text)?.let {
            val id = it.groupValues[1]
            return ParsedExternalPlaylistRef(MusicPlatform.WY, id, "https://music.163.com/#/playlist?id=$id")
        }
        TX_REGEX.find(text)?.let {
            val id = it.groupValues[1]
            return ParsedExternalPlaylistRef(MusicPlatform.TX, id, "https://y.qq.com/n/ryqq/playlist/$id")
        }
        KW_REGEX.find(text)?.let {
            val id = it.groupValues[1]
            return ParsedExternalPlaylistRef(MusicPlatform.KW, id, "https://www.kuwo.cn/playlist_detail/$id")
        }
        KG_REGEX.find(text)?.let {
            val id = it.groupValues[1]
            return ParsedExternalPlaylistRef(MusicPlatform.KG, id, "https://www.kugou.com/yy/special/single/$id.html")
        }
        MG_REGEX.find(text)?.let {
            val id = it.groupValues[1]
            return ParsedExternalPlaylistRef(MusicPlatform.MG, id, "https://music.migu.cn/v3/music/playlist/$id")
        }
        if (fallbackPlatform != null && DIGITS_ONLY.matches(text)) {
            return ParsedExternalPlaylistRef(fallbackPlatform, text, "${fallbackPlatform.code}:$text")
        }
        return null
    }
}

class MusicCatalogService(
    platforms: List<MusicCatalogPlatform>,
    private val extraSearchSources: List<MusicSearchSource> = emptyList(),
) {
    private val platformMap: Map<MusicPlatform, MusicCatalogPlatform> =
        platforms.associateBy { it.platform }

    private val searchSources: List<MusicSearchSource>

    init {
        val seenExtra = hashSetOf<String>()
        for (source in extraSearchSources) {
            val normalized = source.sourceCode.trim().lowercase()
            require(normalized.isNotEmpty()) { "extraSearchSources sourceCode must not be blank" }
            require(normalized !in MusicPlatform.ALL_CODES) {
                "extraSearchSources sourceCode '$normalized' conflicts with MusicPlatform"
            }
            require(seenExtra.add(normalized)) {
                "Duplicate extraSearchSources sourceCode '$normalized'"
            }
        }
        val platformSearchSources = platformMap.values.map { adapter ->
            object : MusicSearchSource {
                override val providerId: SourceProviderId = SourceProviderId.LX_SCRIPT
                override val sourceCode: String = adapter.platform.code
                override val displayName: String = adapter.platform.displayName
                override suspend fun searchTracks(query: String, limit: Int): List<AudioTrack> =
                    adapter.searchTracks(query, limit)
                override suspend fun searchTracks(query: String, limit: Int, page: Int): List<AudioTrack> =
                    adapter.searchTracks(query, limit, page)
            }
        }
        searchSources = platformSearchSources + extraSearchSources
    }

    fun availablePlatforms(): List<MusicPlatform> = platformMap.keys.toList()

    fun availableSearchSources(): List<MusicSearchSource> = searchSources

    suspend fun searchAllSources(
        query: String,
        limitPerSource: Int = 20,
    ): List<MusicSourceSearchResult> = coroutineScope {
        val clean = query.trim()
        if (clean.isEmpty()) return@coroutineScope emptyList()
        searchSources.map { source ->
            async {
                searchSourcePage(source.sourceCode, clean, page = 1, limit = limitPerSource)
            }
        }.awaitAll()
    }

    suspend fun searchSourcePage(
        sourceCode: String,
        query: String,
        page: Int = 1,
        limit: Int = 20,
    ): MusicSourceSearchResult {
        val clean = query.trim()
        val normalized = sourceCode.trim().lowercase()
        val source = searchSources.firstOrNull { it.sourceCode.equals(normalized, ignoreCase = true) }
            ?: return MusicSourceSearchResult(
                providerId = SourceProviderId.LX_SCRIPT,
                sourceCode = normalized,
                displayName = normalized,
                error = MusicError.UnsupportedPlatform(normalized),
            )
        if (clean.isEmpty()) {
            return MusicSourceSearchResult(
                providerId = source.providerId,
                sourceCode = source.sourceCode,
                displayName = source.displayName,
            )
        }
        val safePage = page.coerceAtLeast(1)
        return try {
            MusicSourceSearchResult(
                providerId = source.providerId,
                sourceCode = source.sourceCode,
                displayName = source.displayName,
                tracks = source.searchTracks(clean, limit, safePage).distinctBy { it.key.serialized },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            MusicSourceSearchResult(
                providerId = source.providerId,
                sourceCode = source.sourceCode,
                displayName = source.displayName,
                error = e.error,
            )
        } catch (_: Throwable) {
            MusicSourceSearchResult(
                providerId = source.providerId,
                sourceCode = source.sourceCode,
                displayName = source.displayName,
                error = MusicError.NetworkFailure(userMessage = "${source.displayName}加载失败"),
            )
        }
    }

    suspend fun searchAcrossPlatforms(
        query: String,
        targetPlatforms: List<MusicPlatform> = MusicPlatform.entries,
        limitPerPlatform: Int = 20,
    ): List<MusicSearchResult> = coroutineScope {
        val clean = query.trim()
        if (clean.isEmpty()) return@coroutineScope emptyList()
        targetPlatforms.mapNotNull { platformMap[it] }.map { adapter ->
            async {
                searchPlatformPage(adapter.platform, clean, page = 1, limit = limitPerPlatform)
            }
        }.awaitAll()
    }

    suspend fun searchPlatformPage(
        platform: MusicPlatform,
        query: String,
        page: Int = 1,
        limit: Int = 20,
    ): MusicSearchResult {
        val clean = query.trim()
        if (clean.isEmpty()) return MusicSearchResult(platform = platform)
        val adapter = platformMap[platform]
            ?: return MusicSearchResult(platform = platform, error = MusicError.UnsupportedPlatform(platform.code))
        val safePage = page.coerceAtLeast(1)
        return try {
            MusicSearchResult(
                platform = adapter.platform,
                tracks = adapter.searchTracks(clean, limit, safePage).distinctBy { it.key.serialized },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            MusicSearchResult(platform = adapter.platform, error = e.error)
        } catch (_: Throwable) {
            MusicSearchResult(
                platform = adapter.platform,
                error = MusicError.NetworkFailure(userMessage = "${adapter.platform.displayName}加载失败"),
            )
        }
    }

    suspend fun fetchDiscoverPlaylists(platform: MusicPlatform, limit: Int = 18): List<MusicDiscoverPlaylist> =
        fetchDiscoverPlaylists(platform, limit, page = 1)

    suspend fun fetchDiscoverPlaylists(
        platform: MusicPlatform,
        limit: Int = 18,
        page: Int,
    ): List<MusicDiscoverPlaylist> {
        val adapter = platformMap[platform]
            ?: throw MusicDomainException(MusicError.UnsupportedPlatform(platform.code))
        val safePage = page.coerceAtLeast(1)
        return try {
            adapter.fetchDiscoverPlaylists(limit, safePage).onEach {
                require(it.sourceCode == platform.code && it.id.isNotBlank() && it.name.isNotBlank())
            }.distinctBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${platform.displayName}推荐加载失败"), e)
        }
    }

    suspend fun fetchCharts(platform: MusicPlatform): List<MusicChartSummary> {
        val adapter = platformMap[platform]
            ?: throw MusicDomainException(MusicError.UnsupportedPlatform(platform.code))
        return try {
            adapter.fetchCharts()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${platform.displayName}榜单加载失败"), e)
        }
    }

    suspend fun fetchChartTracks(platform: MusicPlatform, chartId: String, limit: Int = 50): List<AudioTrack> {
        val adapter = platformMap[platform]
            ?: throw MusicDomainException(MusicError.UnsupportedPlatform(platform.code))
        return try {
            adapter.fetchChartTracks(chartId, limit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${platform.displayName}榜单详情加载失败"), e)
        }
    }

    suspend fun fetchPlaylistSample(platform: MusicPlatform, playlistId: String, limit: Int): List<AudioTrack> =
        withPlaylistAdapter(platform) { fetchPlaylistSample(playlistId, limit.coerceIn(1, 100)) }

    suspend fun fetchExternalPlaylist(platform: MusicPlatform, playlistId: String): ExternalPlaylistDetail =
        withPlaylistAdapter(platform) { fetchPlaylistDetail(playlistId) }

    private suspend fun <T> withPlaylistAdapter(platform: MusicPlatform, load: suspend MusicCatalogPlatform.() -> T): T {
        val adapter = platformMap[platform]
            ?: throw MusicDomainException(MusicError.UnsupportedPlatform(platform.code))
        return try {
            adapter.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MusicDomainException) {
            throw e
        } catch (e: Throwable) {
            throw MusicDomainException(MusicError.NetworkFailure(userMessage = "${platform.displayName}歌单解析失败"), e)
        }
    }

    suspend fun fetchPlatformLyrics(track: AudioTrack): LyricsDocument? {
        val platform = MusicPlatform.fromCode(track.key.sourceCode) ?: return null
        val adapter = platformMap[platform] ?: return null
        return try {
            adapter.fetchLyrics(track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
}
