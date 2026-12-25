package io.github.red060324.kirastream.data.local

import io.github.red060324.kirastream.core.PlatformLock
import io.github.red060324.kirastream.core.UrlUtils
import io.github.red060324.kirastream.core.currentTimeMillis
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.OfficialSiteLink
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.model.RelatedSubjectKind
import io.github.red060324.kirastream.domain.repository.PopularPage
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path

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
                val decoded = UrlUtils.percentDecodeComponent(u.removePrefix("https://wsrv.nl/?url="), plusAsSpace = true)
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
    val rank: Int = 0,
)

@Serializable
private data class CachedRelatedSubject(
    val bgmId: Long,
    val kind: String,
    val relation: String = "",
    val title: String = "",
    val titleCn: String = "",
    val coverUrl: String = "",
)

@Serializable
private data class CachedRelationsPayload(
    val savedAtMs: Long,
    val items: List<CachedRelatedSubject>,
)

@Serializable
private data class CachedCharacter(
    val id: Long,
    val name: String = "",
    val relation: String = "",
    val avatarUrl: String = "",
    val cvName: String = "",
)

@Serializable
private data class CachedCharactersPayload(
    val savedAtMs: Long,
    val items: List<CachedCharacter>,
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
 * Disk-backed TTL cache in the cache directory (`kirastream_catalog_ttl`) for public Bangumi catalog metadata.
 * Safe to clear anytime without affecting user watch history or favorites in [LocalLibraryStore].
 */
class CatalogTtlCache(
    private val cacheRoot: Path,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = PlatformLock()

    fun getCalendar(maxAgeMs: Long = CALENDAR_TTL_MS, allowStale: Boolean = false): List<CalendarDay>? = lock.withLock {
        val f = cacheRoot / "calendar.json"
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val payload = json.decodeFromString<CachedCalendarPayload>(fileSystem.read(f) { readUtf8() })
            val age = currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            payload.days.map { d ->
                CalendarDay(
                    weekday = d.weekday,
                    weekdayCn = d.weekdayCn,
                    items = d.items.map { it.toDomain() },
                )
            }
        }.getOrNull()
    }

    fun putCalendar(days: List<CalendarDay>) = lock.withLock {
        if (days.isEmpty()) return@withLock
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val payload = CachedCalendarPayload(
                savedAtMs = currentTimeMillis(),
                days = days.map { d ->
                    CachedDay(
                        weekday = d.weekday,
                        weekdayCn = d.weekdayCn,
                        items = d.items.map { it.toCached() },
                    )
                },
            )
            fileSystem.write(cacheRoot / "calendar.json") { writeUtf8(json.encodeToString(payload)) }
            pruneLocked()
        }
    }

    fun getDetail(bgmId: Long, maxAgeMs: Long = DETAIL_TTL_MS, allowStale: Boolean = false): AnimeDetail? = lock.withLock {
        val f = cacheRoot / "detail_$bgmId.json"
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val p = json.decodeFromString<CachedDetailPayload>(fileSystem.read(f) { readUtf8() })
            val age = currentTimeMillis() - p.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            AnimeDetail(
                anime = p.anime.toDomain(),
                aliases = p.aliases,
                summary = p.summary,
                tags = p.tags,
                episodes = p.episodes.map {
                    EpisodeItem(
                        bgmEpId = it.bgmEpId,
                        epNumber = it.epNumber,
                        sortNumber = it.sortNumber,
                        episodeType = it.episodeType,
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

    fun putDetail(detail: AnimeDetail) = lock.withLock {
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val p = CachedDetailPayload(
                savedAtMs = currentTimeMillis(),
                anime = detail.anime.toCached(),
                aliases = detail.aliases,
                summary = detail.summary,
                tags = detail.tags,
                episodes = detail.episodes.map {
                    CachedEpisode(
                        bgmEpId = it.bgmEpId,
                        epNumber = it.epNumber,
                        sortNumber = it.sortNumber,
                        episodeType = it.episodeType,
                        title = it.title,
                        titleCn = it.titleCn,
                        airDate = it.airDate,
                        duration = it.duration,
                    )
                },
            )
            fileSystem.write(cacheRoot / "detail_${detail.anime.bgmId}.json") { writeUtf8(json.encodeToString(p)) }
            pruneLocked()
        }
    }

    fun getRelations(
        bgmId: Long,
        maxAgeMs: Long = RELATIONS_TTL_MS,
        allowStale: Boolean = false,
        nowMs: Long = currentTimeMillis(),
    ): List<RelatedSubject>? = lock.withLock {
        val f = cacheRoot / "relations_$bgmId.json"
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val payload = json.decodeFromString<CachedRelationsPayload>(fileSystem.read(f) { readUtf8() })
            val age = nowMs - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            payload.items.mapNotNull { item ->
                val kind = when (item.kind.lowercase()) {
                    "anime" -> RelatedSubjectKind.ANIME
                    "music" -> RelatedSubjectKind.MUSIC
                    else -> return@mapNotNull null
                }
                RelatedSubject(
                    bgmId = item.bgmId,
                    kind = kind,
                    relation = item.relation,
                    title = item.title,
                    titleCn = item.titleCn,
                    coverUrl = CoverUrlNormalizer.normalize(item.coverUrl),
                )
            }
        }.getOrNull()
    }

    fun putRelations(
        bgmId: Long,
        items: List<RelatedSubject>,
        nowMs: Long = currentTimeMillis(),
    ) = lock.withLock {
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val payload = CachedRelationsPayload(
                savedAtMs = nowMs,
                items = items.map { item ->
                    CachedRelatedSubject(
                        bgmId = item.bgmId,
                        kind = if (item.kind == RelatedSubjectKind.MUSIC) "music" else "anime",
                        relation = item.relation,
                        title = item.title,
                        titleCn = item.titleCn,
                        coverUrl = CoverUrlNormalizer.normalize(item.coverUrl),
                    )
                },
            )
            fileSystem.write(cacheRoot / "relations_$bgmId.json") { writeUtf8(json.encodeToString(payload)) }
            pruneLocked(nowMs)
        }
    }

    fun getCharacters(
        bgmId: Long,
        maxAgeMs: Long = CHARACTERS_TTL_MS,
        allowStale: Boolean = false,
        nowMs: Long = currentTimeMillis(),
    ): List<AnimeCharacter>? = lock.withLock {
        val f = cacheRoot / "characters_$bgmId.json"
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val payload = json.decodeFromString<CachedCharactersPayload>(fileSystem.read(f) { readUtf8() })
            val age = nowMs - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            payload.items.map { item ->
                AnimeCharacter(
                    id = item.id,
                    name = item.name,
                    relation = item.relation,
                    avatarUrl = CoverUrlNormalizer.normalize(item.avatarUrl),
                    cvName = item.cvName,
                )
            }
        }.getOrNull()
    }

    fun putCharacters(
        bgmId: Long,
        items: List<AnimeCharacter>,
        nowMs: Long = currentTimeMillis(),
    ) = lock.withLock {
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val payload = CachedCharactersPayload(
                savedAtMs = nowMs,
                items = items.map { item ->
                    CachedCharacter(
                        id = item.id,
                        name = item.name,
                        relation = item.relation,
                        avatarUrl = CoverUrlNormalizer.normalize(item.avatarUrl),
                        cvName = item.cvName,
                    )
                },
            )
            fileSystem.write(cacheRoot / "characters_$bgmId.json") { writeUtf8(json.encodeToString(payload)) }
            pruneLocked(nowMs)
        }
    }

    fun getSeasonCalendar(
        year: Int,
        season: Int,
        maxAgeMs: Long = SEASON_CALENDAR_TTL_MS,
        allowStale: Boolean = false,
    ): List<CalendarDay>? = lock.withLock {
        val f = cacheRoot / "season_${year}_${season}.json"
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val payload = json.decodeFromString<CachedCalendarPayload>(fileSystem.read(f) { readUtf8() })
            val age = currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            payload.days.map { d ->
                CalendarDay(
                    weekday = d.weekday,
                    weekdayCn = d.weekdayCn,
                    items = d.items.map { it.toDomain() },
                )
            }
        }.getOrNull()
    }

    fun putSeasonCalendar(year: Int, season: Int, days: List<CalendarDay>) = lock.withLock {
        if (days.isEmpty()) return@withLock
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val payload = CachedCalendarPayload(
                savedAtMs = currentTimeMillis(),
                days = days.map { d ->
                    CachedDay(
                        weekday = d.weekday,
                        weekdayCn = d.weekdayCn,
                        items = d.items.map { it.toCached() },
                    )
                },
            )
            fileSystem.write(cacheRoot / "season_${year}_${season}.json") { writeUtf8(json.encodeToString(payload)) }
            pruneLocked()
        }
    }

    fun getPopularPage(
        sort: String,
        tag: String,
        maxAgeMs: Long = POPULAR_TTL_MS,
        allowStale: Boolean = false,
    ): PopularPage? = lock.withLock {
        val f = cacheRoot / popularCacheFileName(sort, tag)
        if (!fileSystem.exists(f)) return@withLock null
        runCatching {
            val payload = json.decodeFromString<CachedPopularPayload>(fileSystem.read(f) { readUtf8() })
            val age = currentTimeMillis() - payload.savedAtMs
            if (age > retention(f.name) || (!allowStale && age > maxAgeMs)) return@withLock null
            PopularPage(
                items = payload.items.map { it.toDomain() },
                hasMore = payload.hasMore,
            )
        }.getOrNull()
    }

    fun putPopularPage(sort: String, tag: String, page: PopularPage) = lock.withLock {
        if (page.items.isEmpty()) return@withLock
        runCatching {
            fileSystem.createDirectories(cacheRoot)
            val payload = CachedPopularPayload(
                savedAtMs = currentTimeMillis(),
                items = page.items.map { it.toCached() },
                hasMore = page.hasMore,
            )
            fileSystem.write(cacheRoot / popularCacheFileName(sort, tag)) { writeUtf8(json.encodeToString(payload)) }
            pruneLocked()
        }
    }

    fun popularCacheFileName(sort: String, tag: String): String {
        val raw = "${sort.trim().lowercase()}_${tag.trim()}"
        val hex = raw.encodeUtf8().hex()
        return "popular_$hex.json"
    }

    private fun retention(name: String) = when {
        name.startsWith("season_") -> 30L
        name.startsWith("detail_") -> 7L
        name.startsWith("relations_") -> 7L
        name.startsWith("characters_") -> 7L
        name == "calendar.json" -> 3L
        else -> 1L
    } * 86_400_000L

    fun prune(now: Long = currentTimeMillis()) = lock.withLock {
        pruneLocked(now)
    }

    private fun pruneLocked(now: Long = currentTimeMillis()) {
        val entries = fileSystem.listOrNull(cacheRoot).orEmpty()
            .mapNotNull { path ->
                val meta = fileSystem.metadataOrNull(path)
                if (meta?.isRegularFile == true) path to meta else null
            }
            .sortedByDescending { (_, meta) -> meta.lastModifiedAtMillis ?: now }

        var used = 0L
        for ((path, meta) in entries) {
            val lastMod = meta.lastModifiedAtMillis
            val size = meta.size ?: 0L
            val retentionMs = retention(path.name)
            var effectiveTime = lastMod
            if (effectiveTime != null && now - effectiveTime <= retentionMs && now - effectiveTime >= retentionMs - 10_000L) {
                extractSavedAtMs(path)?.let { saved ->
                    if (saved < effectiveTime!!) effectiveTime = saved
                }
            }
            val expired = effectiveTime != null && (now - effectiveTime!! > retentionMs)
            if (expired || used + size > 16L * 1024L * 1024L) {
                runCatching { fileSystem.delete(path, mustExist = false) }
            } else {
                used += size
            }
        }
    }

    private fun extractSavedAtMs(path: Path): Long? = runCatching {
        val raw = fileSystem.read(path) { readUtf8() }
        SAVED_AT_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }.getOrNull()

    fun cacheSizeBytes(): Long = lock.withLock {
        if (!fileSystem.exists(cacheRoot)) return@withLock 0L
        fun sumDir(dir: Path): Long {
            var total = 0L
            for (child in fileSystem.listOrNull(dir).orEmpty()) {
                val meta = fileSystem.metadataOrNull(child) ?: continue
                total += when {
                    meta.isRegularFile -> meta.size ?: 0L
                    meta.isDirectory -> sumDir(child)
                    else -> 0L
                }
            }
            return total
        }
        sumDir(cacheRoot)
    }

    fun clear() = lock.withLock {
        runCatching { fileSystem.deleteRecursively(cacheRoot, mustExist = false) }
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
        rank = rank,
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
        rank = rank,
    )

    companion object {
        private val SAVED_AT_REGEX = Regex(""""savedAtMs"\s*:\s*(\d+)""")
        const val DIR_NAME = "kirastream_catalog_ttl"
        const val CALENDAR_TTL_MS = 6L * 3600L * 1000L // 6 hours
        const val SEASON_CALENDAR_TTL_MS = 6L * 3600L * 1000L // 6 hours
        const val POPULAR_TTL_MS = 2L * 3600L * 1000L // 2 hours
        const val DETAIL_TTL_MS = 24L * 3600L * 1000L // 24 hours
        const val RELATIONS_TTL_MS = 7L * 24L * 3600L * 1000L // 7 days
        const val CHARACTERS_TTL_MS = 7L * 24L * 3600L * 1000L // 7 days
    }
}
