package io.github.red060324.kirastream.data.remote

import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.DanmakuSourceOption
import io.github.red060324.kirastream.domain.model.ExternalDanmakuAnime
import io.github.red060324.kirastream.domain.model.ExternalDanmakuEpisode
import kotlinx.serialization.Serializable

@Serializable
data class DanmakuItemDto(
    val id: Long,
    val episodeId: Long,
    val timeMs: Long,
    val timeBucket: Int = 0,
    val mode: Int = 1,
    val color: String = "#FFFFFF",
    val content: String = "",
    val senderName: String = "",
    val source: String = "",
    val isSpoiler: Boolean = false,
)

@Serializable
data class ExternalDanmakuEpisodeDto(
    val episodeId: Long,
    val episodeTitle: String = "",
)

@Serializable
data class ExternalDanmakuAnimeDto(
    val animeId: Long,
    val animeTitle: String = "",
    val typeDescription: String = "",
    val episodes: List<ExternalDanmakuEpisodeDto> = emptyList(),
)

@Serializable
data class ExternalDanmakuSearchResponseDto(
    val items: List<ExternalDanmakuAnimeDto> = emptyList(),
    val warning: String? = null,
)

@Serializable
data class DanmakuBucketResponseDto(
    val episodeId: Long,
    val bucket: Int = 0,
    val bucketSizeMs: Long = 180_000L,
    val items: List<DanmakuItemDto> = emptyList(),
)

@Serializable
data class SendDanmakuRequestDto(
    val timeMs: Long,
    val mode: Int = 1,
    val color: String = "#FFFFFF",
    val content: String,
    val senderName: String = "Android漫迷",
)

@Serializable
data class DanmakuHeatmapResponseDto(
    val episodeId: Long,
    val windowSec: Int = 5,
    val maxCount: Int = 0,
    val buckets: List<Int> = emptyList(),
)

@Serializable
data class WsSyncControlDto(
    val action: String = "",
    val positionMs: Long = 0L,
    val sender: String = "",
)

@Serializable
data class WsDanmakuFrameDto(
    val type: String = "",
    val payload: DanmakuItemDto? = null,
    val onlineCount: Int? = null,
    val sync: WsSyncControlDto? = null,
)

fun DanmakuItemDto.toDomain(): DanmakuItem = DanmakuItem(
    id = id,
    episodeId = episodeId,
    timeMs = timeMs,
    timeBucket = timeBucket,
    mode = DanmakuMode.fromRaw(mode),
    colorHex = color,
    content = content,
    senderName = senderName,
    source = source.ifBlank { DanmakuSourceOption.KIRASTREAM.key },
    isSpoiler = isSpoiler,
)

fun ExternalDanmakuAnimeDto.toDomain(): ExternalDanmakuAnime = ExternalDanmakuAnime(
    animeId = animeId,
    animeTitle = animeTitle,
    typeDescription = typeDescription,
    episodes = episodes.map { ExternalDanmakuEpisode(it.episodeId, it.episodeTitle) },
)

fun DanmakuHeatmapResponseDto.toDomain(): DanmakuHeatmap = DanmakuHeatmap(
    episodeId = episodeId,
    windowSec = windowSec,
    maxCount = maxCount,
    buckets = buckets,
)
