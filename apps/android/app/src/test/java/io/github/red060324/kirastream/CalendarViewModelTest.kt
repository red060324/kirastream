package io.github.red060324.kirastream

import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun refresh_transitionsFromErrorToSuccessOnRetry() = runTest {
        var shouldFail = true
        val repo = object : CatalogRepository {
            override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> {
                if (shouldFail) {
                    return CatalogResult.Failure(CatalogError.NetworkUnavailable("offline"))
                }
                return CatalogResult.Success(
                    listOf(
                        CalendarDay(
                            weekday = 3,
                            weekdayCn = "星期三",
                            items = listOf(AnimeSummary(7L, "Frieren", "芙莉莲", "", 3, "", 9.1, 1000)),
                        ),
                    ),
                )
            }

            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> =
                CatalogResult.Failure(CatalogError.NotFound())

            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> =
                CatalogResult.Success(emptyList())
        }

        val vm = CalendarViewModel(repository = repo, initialWeekday = 3)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isLoading)
        assertNotNull(vm.uiState.value.errorMessage)

        shouldFail = false
        vm.refresh()
        advanceUntilIdle()
        assertNull(vm.uiState.value.errorMessage)
        assertEquals(1, vm.uiState.value.activeItems.size)
        assertEquals("芙莉莲", vm.uiState.value.activeItems[0].displayTitle)
    }
}
