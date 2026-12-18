package io.github.red060324.kirastream.data.local

import android.content.Context
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.OfficialSiteLink
import io.github.red060324.kirastream.domain.repository.PopularPage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLDecoder

object CoverUrlNormalizer {
    private const val REDVERSE_IMG_PROXY = "https://proxy.redverse.top/img/"
    private const val BGM_IMG_HTTPS = "https://lain.bgm.tv/"

    fun normalize(raw: String): String {
        var u = raw.trim()
        if (u.isEmpty()) return ""
        if (u.startsWith("//")) {
            u = "https:$u"
        } else if (u.startsWith("http://")) {
            u = "https://${u.removePrefix("http://")}"
        }
        if (u.startsWith("https://wsrv.nl/?url=")) {
            runCatching {
                val decoded = URLDecoder.decode(u.removePrefix("https://wsrv.nl/?url="), "UTF-8")
                if (decoded.isNotBlank()) u = decoded
            }
        }
        if (u.startsWith(BGM_IMG_HTTPS)) {
            return REDVERSE_IMG_PROXY + u.removePrefix(BGM_IMG_HTTPS)
        }
        return u
    }
}

@Serializable
private data class CachedCalendarPayload(
    val savedAtMs: Long,
    val days: List<CachedDay>,
)

@Serializable
private data class CachedDay(
    val weekday: Int,
    val weekdayCn: String,
    val items: List<CachedAnime>,
)

@Serializable
private data class CachedAnime(
    val bgmId: Long,
    val title: String,
    val titleCn: String,
    val coverUrl: String,
    val airWeekday: Int = 0,
    val airDate: String = "",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
)

@Serializable
private data class CachedDetailPayload(
    val savedAtMs: Long,
    val anime: CachedAnime,
    val aliases: List<String> = emptyList(),
    val summary: String,
    val tags: List<String>,
    val episodes: List<CachedEpisode>,
)

@Serializable
private data class CachedEpisode(
    val bgmEpId: Long,
    val epNumber: Double,
    val sortNumber: Double = 0.0,
    val episodeType: Int = 0,
    val title: String,
    val titleCn: String,
    val airDate: String = "",
    val duration: String = "",
)

@Serializable
private data class CachedPopularPayload(
    val savedAtMs: Long,
    val items: List<CachedAnime>,
    val hasMore: Boolean,
)

/**
 * Disk-backed TTL cache in [Context.getCacheDir] for public Bangumi catalog metadata.
 * Safe to clear anytime without affecting user watch history or favorites in [LocalLibraryStore].
 */
class CatalogTtlCache(private val cacheRoot: File) {

    constructor(context: Context) : this(File(context.cacheDir, "kirastream_catalog_ttl"))

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun getCalendar(maxAgeMs: Long = CALENDAR_TTL_MS, allowStale: Boolean = false): List<CalendarDay>? {
        val f = File(cacheRoot, "calendar.json")
        if (!f.exists()) return null
        return runCatching {
            val payload = json.decodeFromString<CachedCalendarPayload>(f.readText())
            val age = System.currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return null
            payload.days.map { d ->
                CalendarDay(
                    weekday = d.weekday,
                    weekdayCn = d.weekdayCn,
                    items = d.items.map { it.toDomain() },
                )
            }
        }.getOrNull()
    }

    @Synchronized
    fun putCalendar(days: List<CalendarDay>) {
        if (days.isEmpty()) return
        runCatching {
            cacheRoot.mkdirs()
            val payload = CachedCalendarPayload(
                savedAtMs = System.currentTimeMillis(),
                days = days.map { d ->
                    CachedDay(
                        weekday = d.weekday,
                        weekdayCn = d.weekdayCn,
                        items = d.items.map { it.toCached() },
                    )
                },
            )
            File(cacheRoot, "calendar.json").writeText(json.encodeToString(payload))
            prune()
        }
    }

    @Synchronized
    fun getDetail(bgmId: Long, maxAgeMs: Long = DETAIL_TTL_MS, allowStale: Boolean = false): AnimeDetail? {
        val f = File(cacheRoot, "detail_$bgmId.json")
        if (!f.exists()) return null
        return runCatching {
            val p = json.decodeFromString<CachedDetailPayload>(f.readText())
            val age = System.currentTimeMillis() - p.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return null
            AnimeDetail(
                anime = p.anime.toDomain(),
                aliases = p.aliases,
                summary = p.summary,
                tags = p.tags,
                episodes = p.episodes.map {
                    EpisodeItem(
                        bgmEpId = it.bgmEpId,
                        epNumber = it.epNumber, sortNumber = it.sortNumber, episodeType = it.episodeType,
                        title = it.title,
                        titleCn = it.titleCn,
                        airDate = it.airDate,
                        duration = it.duration,
                    )
                },
                officialSites = listOf(OfficialSiteLink("Bangumi", "https://bgm.tv/subject/$bgmId")),
                demoStreamUrl = "",
            )
        }.getOrNull()
    }

    @Synchronized
    fun putDetail(detail: AnimeDetail) {
        runCatching {
            cacheRoot.mkdirs()
            val p = CachedDetailPayload(
                savedAtMs = System.currentTimeMillis(),
                anime = detail.anime.toCached(),
                aliases = detail.aliases,
                summary = detail.summary,
                tags = detail.tags,
                episodes = detail.episodes.map {
                    CachedEpisode(
                        bgmEpId = it.bgmEpId,
                        epNumber = it.epNumber, sortNumber = it.sortNumber, episodeType = it.episodeType,
                        title = it.title,
                        titleCn = it.titleCn,
                        airDate = it.airDate,
                        duration = it.duration,
                    )
                },
            )
            File(cacheRoot, "detail_${detail.anime.bgmId}.json").writeText(json.encodeToString(p))
        }
    }

    @Synchronized
    fun getSeasonCalendar(
        year: Int,
        season: Int,
        maxAgeMs: Long = SEASON_CALENDAR_TTL_MS,
        allowStale: Boolean = false,
    ): List<CalendarDay>? {
        val f = File(cacheRoot, "season_${year}_${season}.json")
        if (!f.exists()) return null
        return runCatching {
            val payload = json.decodeFromString<CachedCalendarPayload>(f.readText())
            val age = System.currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return null
            payload.days.map { d ->
                CalendarDay(
                    weekday = d.weekday,
                    weekdayCn = d.weekdayCn,
                    items = d.items.map { it.toDomain() },
                )
            }
        }.getOrNull()
    }

    @Synchronized
    fun putSeasonCalendar(year: Int, season: Int, days: List<CalendarDay>) {
        if (days.isEmpty()) return
        runCatching {
            cacheRoot.mkdirs()
            val payload = CachedCalendarPayload(
                savedAtMs = System.currentTimeMillis(),
                days = days.map { d ->
                    CachedDay(
                        weekday = d.weekday,
                        weekdayCn = d.weekdayCn,
                        items = d.items.map { it.toCached() },
                    )
                },
            )
            File(cacheRoot, "season_${year}_${season}.json").writeText(json.encodeToString(payload))
            prune()
        }
    }

    @Synchronized
    fun getPopularPage(
        sort: String,
        tag: String,
        maxAgeMs: Long = POPULAR_TTL_MS,
        allowStale: Boolean = false,
    ): PopularPage? {
        val f = File(cacheRoot, popularCacheFileName(sort, tag))
        if (!f.exists()) return null
        return runCatching {
            val payload = json.decodeFromString<CachedPopularPayload>(f.readText())
            val age = System.currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return null
            PopularPage(
                items = payload.items.map { it.toDomain() },
                hasMore = payload.hasMore,
            )
        }.getOrNull()
    }

    @Synchronized
    fun putPopularPage(sort: String, tag: String, page: PopularPage) {
        if (page.items.isEmpty()) return
        runCatching {
            cacheRoot.mkdirs()
            val payload = CachedPopularPayload(
                savedAtMs = System.currentTimeMillis(),
                items = page.items.map { it.toCached() },
                hasMore = page.hasMore,
            )
            File(cacheRoot, popularCacheFileName(sort, tag)).writeText(json.encodeToString(payload))
            prune()
        }
    }

    private fun popularCacheFileName(sort: String, tag: String): String {
        val raw = "${sort.trim().lowercase()}_${tag.trim()}"
        val hex = raw.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        return "popular_$hex.json"
    }

    private fun retention(name: String) = when {
        name.startsWith("season_") -> 30L
        name.startsWith("detail_") -> 7L
        name == "calendar.json" -> 3L
        else -> 1L
    } * 86_400_000L

    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()) {
        var used = 0L
        cacheRoot.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }?.forEach {
            if (now - it.lastModified() > retention(it.name) || used + it.length() > 16L * 1024 * 1024) {
                it.delete()
            } else used += it.length()
        }
    }

    fun cacheSizeBytes(): Long =
        cacheRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Synchronized
    fun clear() {
        runCatching { cacheRoot.deleteRecursively() }
    }

    private fun AnimeSummary.toCached() = CachedAnime(
        bgmId = bgmId,
        title = title,
        titleCn = titleCn,
        coverUrl = CoverUrlNormalizer.normalize(coverUrl),
        airWeekday = airWeekday,
        airDate = airDate,
        rating = rating,
        ratingCount = ratingCount,
    )

    private fun CachedAnime.toDomain() = AnimeSummary(
        bgmId = bgmId,
        title = title,
        titleCn = titleCn,
        coverUrl = CoverUrlNormalizer.normalize(coverUrl),
        airWeekday = airWeekday,
        airDate = airDate,
        rating = rating,
        ratingCount = ratingCount,
    )

    companion object {
        const val CALENDAR_TTL_MS = 6L * 3600L * 1000L // 6 hours
        const val SEASON_CALENDAR_TTL_MS = 6L * 3600L * 1000L // 6 hours
        const val POPULAR_TTL_MS = 15L * 60L * 1000L // 15 minutes
        const val DETAIL_TTL_MS = 24L * 3600L * 1000L // 24 hours
    }
}
