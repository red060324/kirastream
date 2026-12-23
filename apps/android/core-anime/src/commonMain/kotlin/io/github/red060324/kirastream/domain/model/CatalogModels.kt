package io.github.red060324.kirastream.domain.model

import kotlin.math.floor

data class AnimeSummary(
    val bgmId: Long,
    val title: String,
    val titleCn: String,
    val coverUrl: String,
    val airWeekday: Int,
    val airDate: String,
    val rating: Double,
    val ratingCount: Int,
    val rank: Int = 0,
) {
    val displayTitle: String
        get() = titleCn.ifBlank { title }
}

enum class RelatedSubjectKind {
    ANIME,
    MUSIC,
}

data class RelatedSubject(
    val bgmId: Long,
    val kind: RelatedSubjectKind,
    val relation: String,
    val title: String,
    val titleCn: String,
    val coverUrl: String,
) {
    val displayTitle: String
        get() = titleCn.ifBlank { title }
}

data class AnimeCharacter(
    val id: Long,
    val name: String,
    val relation: String,
    val avatarUrl: String,
    val cvName: String,
)

data class CalendarDay(
    val weekday: Int,
    val weekdayCn: String,
    val items: List<AnimeSummary>,
)

data class EpisodeItem(
    val bgmEpId: Long,
    val epNumber: Double,
    val title: String,
    val titleCn: String,
    val airDate: String,
    val duration: String,
    val sortNumber: Double = 0.0,
    val episodeType: Int = 0,
)

data class OfficialSiteLink(
    val site: String,
    val url: String,
)

data class AnimeDetail(
    val anime: AnimeSummary,
    val aliases: List<String> = emptyList(),
    val summary: String,
    val tags: List<String>,
    val episodes: List<EpisodeItem>,
    val officialSites: List<OfficialSiteLink>,
    val demoStreamUrl: String,
)

sealed interface CatalogError {
    val message: String

    data class NotFound(override val message: String = "未找到该番剧信息") : CatalogError
    data class InvalidQuery(override val message: String = "请输入有效的搜索关键词") : CatalogError
    data class NetworkUnavailable(override val message: String = "无法连接 KiraStream 后端服务，请检查网络或服务地址") : CatalogError
}

sealed interface CatalogResult<out T> {
    data class Success<T>(val data: T) : CatalogResult<T>
    data class Failure(val error: CatalogError) : CatalogResult<Nothing>
}

object CatalogFormatters {
    fun pickDayItems(days: List<CalendarDay>, weekday: Int): List<AnimeSummary> {
        val target = days.firstOrNull { it.weekday == weekday } ?: return emptyList()
        return target.items.sortedByDescending { it.rating }
    }

    fun formatRating(score: Double): String {
        if (!score.isFinite() || score <= 0.0) return "N/A"
        val tenths = floor(score * 10.0 + 0.5 + 1e-9).toLong()
        return "${tenths / 10}.${tenths % 10}"
    }

    fun formatEpisodeNumber(epNumber: Double): String {
        return if (epNumber % 1.0 == 0.0) epNumber.toInt().toString() else epNumber.toString()
    }
}
