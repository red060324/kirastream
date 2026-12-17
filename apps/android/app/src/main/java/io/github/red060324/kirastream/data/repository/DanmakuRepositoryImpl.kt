package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.data.remote.DanmakuApi
import io.github.red060324.kirastream.data.remote.SendDanmakuRequestDto
import io.github.red060324.kirastream.data.remote.toDomain
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import io.github.red060324.kirastream.domain.model.DanmakuItem
import io.github.red060324.kirastream.domain.model.DanmakuMode
import io.github.red060324.kirastream.domain.model.ExternalDanmakuAnime
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import retrofit2.HttpException
import java.io.IOException

class DanmakuRepositoryImpl(
    private val api: DanmakuApi,
) : DanmakuRepository {

    override suspend fun getBucket(episodeId: Long, bucket: Int, dandanEpisodeId: Long?): CatalogResult<List<DanmakuItem>> =
        runSafe { api.getBucket(episodeId, bucket, dandanEpisodeId).items.map { it.toDomain() } }

    override suspend fun getAllEpisodeDanmakus(episodeId: Long, dandanEpisodeId: Long?): CatalogResult<List<DanmakuItem>> =
        runSafe { api.getAllEpisodeDanmakus(episodeId, true, dandanEpisodeId).items.map { it.toDomain() } }

    override suspend fun searchExternalAnimes(query: String): CatalogResult<List<ExternalDanmakuAnime>> =
        runSafe { api.searchExternalDanmakuAnimes(query.trim()).items.map { it.toDomain() } }

    override suspend fun getHeatmap(episodeId: Long, durationSec: Int): CatalogResult<DanmakuHeatmap> =
        runSafe { api.getHeatmap(episodeId, durationSec).toDomain() }

    override suspend fun sendDanmaku(
        episodeId: Long,
        timeMs: Long,
        content: String,
        mode: DanmakuMode,
        colorHex: String,
        senderName: String,
    ): CatalogResult<DanmakuItem> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("弹幕内容不能为空"))
        }
        return runSafe {
            api.sendDanmaku(
                episodeId = episodeId,
                body = SendDanmakuRequestDto(
                    timeMs = timeMs.coerceAtLeast(0L),
                    mode = mode.raw,
                    color = colorHex,
                    content = trimmed,
                    senderName = senderName,
                ),
            ).toDomain()
        }
    }

    private suspend inline fun <T> runSafe(block: () -> T): CatalogResult<T> {
        return try {
            CatalogResult.Success(block())
        } catch (e: HttpException) {
            val err = if (e.code() == 400) {
                CatalogError.InvalidQuery("弹幕参数不合法 (${e.code()})")
            } else {
                CatalogError.NetworkUnavailable("弹幕服务暂不可用 (${e.code()})")
            }
            CatalogResult.Failure(err)
        } catch (e: IOException) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("弹幕网络连接失败"))
        } catch (e: Exception) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("弹幕数据解析异常"))
        }
    }
}
