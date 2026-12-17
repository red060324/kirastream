package io.github.red060324.kirastream.domain.model

enum class DanmakuMode(val raw: Int) {
    SCROLL(1),
    TOP(2),
    BOTTOM(3);

    companion object {
        fun fromRaw(raw: Int): DanmakuMode = entries.firstOrNull { it.raw == raw } ?: SCROLL
    }
}

enum class DanmakuSourceOption(val key: String, val label: String) {
    BILIBILI("bilibili", "BiliBili"),
    GAMER("gamer", "巴哈姆特"),
    DANDANPLAY("dandanplay", "弹弹play"),
    KIRASTREAM("kirastream", "KiraStream"),
}

data class DanmakuItem(
    val id: Long,
    val episodeId: Long,
    val timeMs: Long,
    val timeBucket: Int,
    val mode: DanmakuMode,
    val colorHex: String,
    val content: String,
    val senderName: String,
    val source: String = DanmakuSourceOption.KIRASTREAM.key,
    val isSpoiler: Boolean = false,
)

data class ExternalDanmakuEpisode(
    val episodeId: Long,
    val episodeTitle: String,
)

data class ExternalDanmakuAnime(
    val animeId: Long,
    val animeTitle: String,
    val typeDescription: String = "",
    val episodes: List<ExternalDanmakuEpisode> = emptyList(),
)

data class DanmakuHeatmap(
    val episodeId: Long,
    val windowSec: Int,
    val maxCount: Int,
    val buckets: List<Int>,
)

object DanmakuConstants {
    const val BUCKET_SIZE_MS: Long = 180_000L

    fun bucketForPosition(positionMs: Long): Int {
        if (positionMs <= 0L) return 0
        return (positionMs / BUCKET_SIZE_MS).toInt()
    }
}
