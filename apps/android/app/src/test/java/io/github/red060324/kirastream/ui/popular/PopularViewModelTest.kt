package io.github.red060324.kirastream.ui.popular

import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.PopularPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PopularViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun anime(id: Long, title: String) = AnimeSummary(
        bgmId = id,
        title = title,
        titleCn = title,
        coverUrl = "",
        airWeekday = 1,
        airDate = "2026-01-01",
        rating = 8.5,
        ratingCount = 100,
    )

    @Test
    fun switchingTabsClearsUnloadedTabAndReusesBucketWithoutRefetch() = runTest {
        val rankGate = CompletableDeferred<PopularPage>()
        var recentCalls = 0
        var rankCalls = 0
        var lastForceRefresh = false

        val repo = object : CatalogRepository {
            override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> =
                CatalogResult.Success(emptyList())

            override suspend fun getPopular(
                sort: String,
                tag: String,
                limit: Int,
                offset: Int,
                forceRefresh: Boolean,
            ): CatalogResult<PopularPage> {
                lastForceRefresh = forceRefresh
                return when (sort) {
                    "recent" -> {
                        recentCalls++
                        CatalogResult.Success(PopularPage(listOf(anime(1, "近期番A")), hasMore = false))
                    }
                    "rank" -> {
                        rankCalls++
                        CatalogResult.Success(rankGate.await())
                    }
                    else -> CatalogResult.Failure(CatalogError.NetworkUnavailable("err"))
                }
            }

            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> =
                CatalogResult.Failure(CatalogError.NotFound())

            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> =
                CatalogResult.Success(emptyList())
        }

        val vm = PopularViewModel(repo)
        advanceUntilIdle()
        assertEquals(1, recentCalls)
        assertEquals(listOf(1L), vm.uiState.value.items.map { it.bgmId })

        // Switch to unloaded RANK tab: must immediately clear old RECENT items & show loading
        vm.selectSort(PopularSortOption.RANK)
        assertTrue(vm.uiState.value.items.isEmpty())
        assertTrue(vm.uiState.value.isLoading)

        rankGate.complete(PopularPage(listOf(anime(2, "高分番B")), hasMore = false))
        advanceUntilIdle()
        assertEquals(1, rankCalls)
        assertEquals(listOf(2L), vm.uiState.value.items.map { it.bgmId })
        assertFalse(vm.uiState.value.isLoading)

        // Switch back to RECENT: must restore from in-memory bucket with 0 extra network calls
        vm.selectSort(PopularSortOption.RECENT)
        advanceUntilIdle()
        assertEquals(1, recentCalls)
        assertEquals(listOf(1L), vm.uiState.value.items.map { it.bgmId })

        // Explicit refresh must pass forceRefresh = true
        vm.refresh()
        advanceUntilIdle()
        assertEquals(2, recentCalls)
        assertTrue(lastForceRefresh)
    }

    @Test
    fun coldStartPreviewShowsStaleItemsSilentlyWithoutPullToRefreshSpinner() = runTest {
        val initialNetworkGate = CompletableDeferred<PopularPage>()
        val manualRefreshGate = CompletableDeferred<PopularPage>()
        var callCount = 0

        val repo = object : CatalogRepository {
            override suspend fun previewPopular(sort: String, tag: String): PopularPage =
                PopularPage(listOf(anime(10, "旧缓存番")), hasMore = true)

            override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> =
                CatalogResult.Success(emptyList())

            override suspend fun getPopular(
                sort: String,
                tag: String,
                limit: Int,
                offset: Int,
                forceRefresh: Boolean,
            ): CatalogResult<PopularPage> {
                callCount++
                return if (!forceRefresh) {
                    CatalogResult.Success(initialNetworkGate.await())
                } else {
                    CatalogResult.Success(manualRefreshGate.await())
                }
            }

            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> =
                CatalogResult.Failure(CatalogError.NotFound())

            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> =
                CatalogResult.Success(emptyList())
        }

        val vm = PopularViewModel(repo)
        // Let previewPopular run while getPopular stays suspended
        testScheduler.runCurrent()
        assertEquals(listOf(10L), vm.uiState.value.items.map { it.bgmId })
        assertFalse(vm.uiState.value.isLoading)
        assertFalse("cold-start background revalidation must NOT show pull-to-refresh spinner", vm.uiState.value.isRefreshing)

        initialNetworkGate.complete(PopularPage(listOf(anime(11, "最新番")), hasMore = false))
        advanceUntilIdle()
        assertEquals(listOf(11L), vm.uiState.value.items.map { it.bgmId })
        assertFalse(vm.uiState.value.isRefreshing)

        // Manual pull-to-refresh MUST show spinner while in-flight and dismiss on completion
        vm.refresh()
        assertTrue(vm.uiState.value.isRefreshing)
        assertEquals(listOf(11L), vm.uiState.value.items.map { it.bgmId })

        manualRefreshGate.complete(PopularPage(listOf(anime(12, "手刷最新番")), hasMore = false))
        advanceUntilIdle()
        assertEquals(2, callCount)
        assertEquals(listOf(12L), vm.uiState.value.items.map { it.bgmId })
        assertFalse(vm.uiState.value.isRefreshing)
    }
}
