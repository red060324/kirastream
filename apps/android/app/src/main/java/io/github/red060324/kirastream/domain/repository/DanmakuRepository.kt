package io.github.red060324.kirastream.domain.repository

import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.ExternalDanmakuAnime

interface DanmakuRepository {
    suspend fun getBucket(episodeId: Long, bucket: Int, dandanEpisodeId: Long? = null): CatalogResult<List<DanmakuItem>>
    suspend fun getAllEpisodeDanmakus(episodeId: Long, dandanEpisodeId: Long? = null): CatalogResult<List<DanmakuItem>> =
        getBucket(episodeId, 0, dandanEpisodeId)
    suspend fun searchExternalAnimes(query: String): CatalogResult<List<ExternalDanmakuAnime>> =
        CatalogResult.Success(emptyList())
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
