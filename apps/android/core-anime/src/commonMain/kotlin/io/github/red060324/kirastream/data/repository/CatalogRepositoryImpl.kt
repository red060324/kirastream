package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.core.RemoteHttpException
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.CoverUrlNormalizer
import io.github.red060324.kirastream.data.remote.CatalogApi
import io.github.red060324.kirastream.data.remote.toDomain
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.PopularPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.IOException

class CatalogRepositoryImpl(
    private val api: CatalogApi,
    private val ttlCache: CatalogTtlCache? = null,
) : CatalogRepository {

    override suspend fun previewPopular(sort: String, tag: String) = withContext(Dispatchers.IO) {
        ttlCache?.getPopularPage(sort, tag, allowStale = true)
    }

    override suspend fun previewCalendar(year: Int?, season: Int?) = withContext(Dispatchers.IO) {
        if (year == null || season == null) ttlCache?.getCalendar(allowStale = true)
        else ttlCache?.getSeasonCalendar(year, season, allowStale = true)
    }

    override suspend fun previewDetail(id: Long) = withContext(Dispatchers.IO) {
        ttlCache?.getDetail(id, allowStale = true)
    }

    override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> {
        if (!forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getCalendar(allowStale = false) }
                ?.takeIf { it.isNotEmpty() }
                ?.let { cached -> return CatalogResult.Success(cached) }
        }
        val remote = runNormalized {
            api.getCalendar().days.map { dayDto ->
                val d = dayDto.toDomain()
                d.copy(items = d.items.map { it.withAcceleratedCover() })
            }
        }
        return when (remote) {
            is CatalogResult.Success -> {
                withContext(Dispatchers.IO) { ttlCache?.putCalendar(remote.data) }
                remote
            }
            is CatalogResult.Failure -> {
                val stale = withContext(Dispatchers.IO) { ttlCache?.getCalendar(allowStale = true) }
                    ?.takeIf { it.isNotEmpty() }
                if (stale != null) CatalogResult.Success(stale) else remote
            }
        }
    }

    override suspend fun getSeasonCalendar(
        year: Int,
        season: Int,
        forceRefresh: Boolean,
    ): CatalogResult<List<CalendarDay>> {
        if (!forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getSeasonCalendar(year, season, allowStale = false) }
                ?.takeIf { it.isNotEmpty() }
                ?.let { cached -> return CatalogResult.Success(cached) }
        }
        val remote = runNormalized {
            api.getCalendar(year = year, season = season).days.map { dayDto ->
                val d = dayDto.toDomain()
                d.copy(items = d.items.map { it.withAcceleratedCover() })
            }
        }
        return when (remote) {
            is CatalogResult.Success -> {
                withContext(Dispatchers.IO) { ttlCache?.putSeasonCalendar(year, season, remote.data) }
                remote
            }
            is CatalogResult.Failure -> {
                val stale = withContext(Dispatchers.IO) { ttlCache?.getSeasonCalendar(year, season, allowStale = true) }
                    ?.takeIf { it.isNotEmpty() }
                if (stale != null) CatalogResult.Success(stale) else remote
            }
        }
    }

    override suspend fun getPopular(
        sort: String,
        tag: String,
        limit: Int,
        offset: Int,
        forceRefresh: Boolean,
    ): CatalogResult<PopularPage> {
        if (offset == 0 && !forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getPopularPage(sort, tag, allowStale = false) }
                ?.takeIf { it.items.isNotEmpty() }
                ?.let { cached -> return CatalogResult.Success(cached) }
        }
        val remote = runNormalized {
            val dto = api.getPopular(sort = sort, tag = tag, limit = limit, offset = offset)
            PopularPage(
                items = dto.items.map { it.toDomain().withAcceleratedCover() },
                hasMore = dto.hasMore,
            )
        }
        return when (remote) {
            is CatalogResult.Success -> {
                if (offset == 0 && remote.data.items.isNotEmpty()) {
                    withContext(Dispatchers.IO) { ttlCache?.putPopularPage(sort, tag, remote.data) }
                }
                remote
            }
            is CatalogResult.Failure -> {
                if (offset == 0) {
                    val stale = withContext(Dispatchers.IO) { ttlCache?.getPopularPage(sort, tag, allowStale = true) }
                        ?.takeIf { it.items.isNotEmpty() }
                    if (stale != null) return CatalogResult.Success(stale)
                }
                remote
            }
        }
    }

    override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> {
        if (bgmId <= 0L) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("无效的番剧 ID"))
        }
        if (!forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getDetail(bgmId, allowStale = false) }?.let { cached ->
                return CatalogResult.Success(cached)
            }
        }
        val remote = runNormalized {
            val detail = api.getAnimeDetail(bgmId).toDomain()
            detail.copy(anime = detail.anime.withAcceleratedCover())
        }
        return when (remote) {
            is CatalogResult.Success -> {
                withContext(Dispatchers.IO) { ttlCache?.putDetail(remote.data) }
                remote
            }
            is CatalogResult.Failure -> {
                val stale = withContext(Dispatchers.IO) { ttlCache?.getDetail(bgmId, allowStale = true) }
                if (stale != null) CatalogResult.Success(stale) else remote
            }
        }
    }

    override suspend fun getAnimeRelations(
        bgmId: Long,
        forceRefresh: Boolean,
    ): CatalogResult<List<RelatedSubject>> {
        if (bgmId <= 0L) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("无效的番剧 ID"))
        }
        if (!forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getRelations(bgmId, allowStale = false) }?.let { cached ->
                return CatalogResult.Success(cached)
            }
        }
        val remote = runNormalized {
            api.getAnimeRelations(bgmId).items.mapNotNull { dto ->
                dto.toDomain()?.copy(coverUrl = CoverUrlNormalizer.normalize(dto.coverUrl))
            }
        }
        return when (remote) {
            is CatalogResult.Success -> {
                withContext(Dispatchers.IO) { ttlCache?.putRelations(bgmId, remote.data) }
                remote
            }
            is CatalogResult.Failure -> {
                val stale = withContext(Dispatchers.IO) { ttlCache?.getRelations(bgmId, allowStale = true) }
                if (stale != null) CatalogResult.Success(stale) else remote
            }
        }
    }

    override suspend fun getAnimeCharacters(
        bgmId: Long,
        forceRefresh: Boolean,
    ): CatalogResult<List<AnimeCharacter>> {
        if (bgmId <= 0L) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("无效的番剧 ID"))
        }
        if (!forceRefresh) {
            withContext(Dispatchers.IO) { ttlCache?.getCharacters(bgmId, allowStale = false) }?.let { cached ->
                return CatalogResult.Success(cached)
            }
        }
        val remote = runNormalized {
            api.getAnimeCharacters(bgmId).items.map { dto ->
                dto.toDomain().copy(avatarUrl = CoverUrlNormalizer.normalize(dto.avatarUrl))
            }
        }
        return when (remote) {
            is CatalogResult.Success -> {
                withContext(Dispatchers.IO) { ttlCache?.putCharacters(bgmId, remote.data) }
                remote
            }
            is CatalogResult.Failure -> {
                val stale = withContext(Dispatchers.IO) { ttlCache?.getCharacters(bgmId, allowStale = true) }
                if (stale != null) CatalogResult.Success(stale) else remote
            }
        }
    }

    override suspend fun searchAnimes(
        query: String,
        limit: Int,
        tag: String,
    ): CatalogResult<List<AnimeSummary>> {
        val trimmedQuery = query.trim()
        val trimmedTag = tag.trim()
        if (trimmedQuery.isEmpty() && trimmedTag.isEmpty()) {
            return CatalogResult.Failure(CatalogError.InvalidQuery())
        }
        return runNormalized {
            api.searchAnimes(trimmedQuery, limit.coerceIn(1, 50), trimmedTag).items.map {
                it.toDomain().withAcceleratedCover()
            }
        }
    }

    private fun AnimeSummary.withAcceleratedCover(): AnimeSummary =
        copy(coverUrl = CoverUrlNormalizer.normalize(coverUrl))

    private suspend inline fun <T> runNormalized(block: () -> T): CatalogResult<T> {
        return try {
            CatalogResult.Success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteHttpException) {
            val err = when (e.statusCode) {
                400 -> CatalogError.InvalidQuery("请求参数不合法 (${e.statusCode})")
                404 -> CatalogError.NotFound()
                else -> CatalogError.NetworkUnavailable("后端服务暂时不可用 (${e.statusCode})")
            }
            CatalogResult.Failure(err)
        } catch (e: IOException) {
            CatalogResult.Failure(
                CatalogError.NetworkUnavailable("网络连接失败：${e.message ?: "请检查网络"}"),
            )
        } catch (e: Exception) {
            CatalogResult.Failure(
                CatalogError.NetworkUnavailable("数据解析异常：${e.message ?: "未知错误"}"),
            )
        }
    }
}
