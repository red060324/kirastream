package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.core.RemoteHttpException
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
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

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
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteHttpException) {
            val err = if (e.statusCode == 400) {
                CatalogError.InvalidQuery("弹幕参数不合法 (${e.statusCode})")
            } else {
                CatalogError.NetworkUnavailable("弹幕服务暂不可用 (${e.statusCode})")
            }
            CatalogResult.Failure(err)
        } catch (_: IOException) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("弹幕网络连接失败"))
        } catch (_: Exception) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("弹幕数据解析异常"))
        }
    }
}
