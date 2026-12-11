package io.github.red060324.kirastream.domain.model

enum class DanmakuMode(val raw: Int) {
    SCROLL(1),
    TOP(2),
    BOTTOM(3);

    companion object {
        fun fromRaw(raw: Int): DanmakuMode = entries.firstOrNull { it.raw == raw } ?: SCROLL
    }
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
    val isSpoiler: Boolean = false,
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
