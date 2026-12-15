package io.github.red060324.kirastream.domain.repository

import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode

interface DanmakuRepository {
    suspend fun getBucket(episodeId: Long, bucket: Int): CatalogResult<List<DanmakuItem>>
    suspend fun getAllEpisodeDanmakus(episodeId: Long): CatalogResult<List<DanmakuItem>> = getBucket(episodeId, 0)
    suspend fun getHeatmap(episodeId: Long, durationSec: Int = 1440): CatalogResult<DanmakuHeatmap>
    suspend fun sendDanmaku(
        episodeId: Long,
        timeMs: Long,
        content: String,
        mode: DanmakuMode = DanmakuMode.SCROLL,
        colorHex: String = "#FFFFFF",
        senderName: String = "Android漫迷",
    ): CatalogResult<DanmakuItem>
}
