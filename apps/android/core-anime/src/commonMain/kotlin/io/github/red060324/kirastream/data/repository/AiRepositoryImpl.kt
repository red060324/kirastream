package io.github.red060324.kirastream.data.repository

import io.github.red060324.kirastream.data.local.CoverUrlNormalizer
import io.github.red060324.kirastream.data.remote.AiApi
import io.github.red060324.kirastream.data.remote.AiRecommendRequestDto
import io.github.red060324.kirastream.data.remote.toDomain
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

class AiRepositoryImpl(
    private val api: AiApi,
) : AiRepository {
    override suspend fun recommend(query: String, topK: Int): CatalogResult<List<AiRecommendHit>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return CatalogResult.Failure(CatalogError.InvalidQuery("请输入想看的番剧氛围或剧情描述"))
        }
        return try {
            val resp = api.recommend(AiRecommendRequestDto(query = trimmed, topK = topK))
            CatalogResult.Success(
                resp.items.map {
                    val domainAnime = it.anime.toDomain()
                    AiRecommendHit(
                        anime = domainAnime.copy(coverUrl = CoverUrlNormalizer.normalize(domainAnime.coverUrl)),
                        tags = it.tags,
                        summary = it.summary,
                        score = it.score,
                        matchedReasons = it.matchedReasons,
                    )
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("AI 语义搜索服务连接失败"))
        } catch (_: Exception) {
            CatalogResult.Failure(CatalogError.NetworkUnavailable("AI 推荐结果解析失败"))
        }
    }
}
