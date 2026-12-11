package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.toDomain
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import retrofit2.HttpException
import java.io.IOException

class CatalogRepositoryImpl(
    private val api: CatalogApi,
) : CatalogRepository {

    override suspend fun getCalendar(): CatalogResult<List<CalendarDay>> =
        runNormalized {
            api.getCalendar().days.map { it.toDomain() }
        }

    override suspend fun getAnimeDetail(bgmId: Long): CatalogResult<AnimeDetail> {
        if (bgmId <= 0L) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("无效的番剧 ID"))
        }
        return runNormalized {
            api.getAnimeDetail(bgmId).toDomain()
        }
    }

    override suspend fun searchAnimes(query: String, limit: Int): CatalogResult<List<AnimeSummary>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return CatalogResult.Failure(CatalogError.InvalidQuery())
        }
        return runNormalized {
            api.searchAnimes(trimmed, limit.coerceIn(1, 50)).items.map { it.toDomain() }
        }
    }

    private suspend inline fun <T> runNormalized(block: () -> T): CatalogResult<T> {
        return try {
            CatalogResult.Success(block())
        } catch (e: HttpException) {
            val err = when (e.code()) {
                400 -> CatalogError.InvalidQuery("请求参数不合法 (${e.code()})")
                404 -> CatalogError.NotFound()
                else -> CatalogError.NetworkUnavailable("后端服务暂时不可用 (${e.code()})")
            }
            CatalogResult.Failure(err)
        } catch (e: IOException) {
            CatalogResult.Failure(
                CatalogError.NetworkUnavailable("网络连接失败：${e.localizedMessage ?: "请检查 Go 后端是否已启动"}"),
            )
        } catch (e: Exception) {
            CatalogResult.Failure(
                CatalogError.NetworkUnavailable("数据解析异常：${e.localizedMessage ?: "未知错误"}"),
            )
        }
    }
}
