package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.OfficialSiteLink
import kotlinx.serialization.Serializable

@Serializable
data class AnimeSummaryDto(
    val bgmId: Long,
    val title: String = "",
    val titleCn: String = "",
    val coverUrl: String = "",
    val airWeekday: Int = 0,
    val airDate: String = "",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
)

@Serializable
data class CalendarDayDto(
    val weekday: Int,
    val weekdayCn: String = "",
    val items: List<AnimeSummaryDto> = emptyList(),
)

@Serializable
data class CalendarResponseDto(
    val days: List<CalendarDayDto> = emptyList(),
    val source: String = "bangumi",
    val cached: Boolean = false,
)

@Serializable
data class EpisodeItemDto(
    val bgmEpId: Long,
    val epNumber: Double,
    val sortNumber: Double = 0.0,
    val episodeType: Int = 0,
    val title: String = "",
    val titleCn: String = "",
    val airDate: String = "",
    val duration: String = "",
)

@Serializable
data class OfficialSiteLinkDto(
    val site: String,
    val url: String,
)

@Serializable
data class AnimeDetailResponseDto(
    val anime: AnimeSummaryDto,
    val aliases: List<String> = emptyList(),
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val episodes: List<EpisodeItemDto> = emptyList(),
    val officialSites: List<OfficialSiteLinkDto> = emptyList(),
    val demoStreamUrl: String = "",
)

@Serializable
data class SearchResponseDto(
    val query: String = "",
    val items: List<AnimeSummaryDto> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class PopularResponseDto(
    val sort: String = "heat",
    val tag: String = "",
    val items: List<AnimeSummaryDto> = emptyList(),
    val limit: Int = 24,
    val offset: Int = 0,
    val hasMore: Boolean = false,
)

fun AnimeSummaryDto.toDomain(): AnimeSummary = AnimeSummary(
    bgmId = bgmId,
    title = title,
    titleCn = titleCn,
    coverUrl = coverUrl,
    airWeekday = airWeekday,
    airDate = airDate,
    rating = rating,
    ratingCount = ratingCount,
)

fun CalendarDayDto.toDomain(): CalendarDay = CalendarDay(
    weekday = weekday,
    weekdayCn = weekdayCn,
    items = items.map { it.toDomain() },
)

fun AnimeDetailResponseDto.toDomain(): AnimeDetail = AnimeDetail(
    anime = anime.toDomain(),
    aliases = aliases,
    summary = summary,
    tags = tags,
    episodes = episodes.map {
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
    officialSites = officialSites.map { OfficialSiteLink(site = it.site, url = it.url) },
    demoStreamUrl = demoStreamUrl,
)
