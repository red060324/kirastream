package io.github.red060324.kirastream.diagnostics

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.core.metrics.OperationSample
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.PopularPage
import io.github.red060324.kirastream.ui.designsystem.PosterSeed
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.popular.PopularScreen
import io.github.red060324.kirastream.ui.popular.PopularViewModel
import io.github.red060324.kirastream.ui.search.SearchMode
import io.github.red060324.kirastream.ui.search.SearchScreen
import io.github.red060324.kirastream.ui.search.SearchViewModel
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = KiraStreamApp::class)
class FeatureTimingDrawingTest {
    @get:Rule val compose = createComposeRule()
    private var now = 100L
    private val timings = FeatureTimings { now }
    private val visible = mutableStateOf(false)
    private lateinit var host: View

    // Hold back drawContent itself, leaving state collection, composition and layout running.
    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            host = LocalView.current
            KiraStreamTheme {
                Box(Modifier.fillMaxSize().drawWithContent { if (visible.value) drawContent() }) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun draw(after: Long = 37L) {
        compose.runOnIdle {
            now += after
            visible.value = true
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try { host.draw(Canvas(bitmap)) } finally { bitmap.recycle() }
        }
    }

    private val row = AnimeSummary(9, "Local", "本地样本", "", 1, "", 8.0, 1)
    private val home = CompletableDeferred<CatalogResult<PopularPage>>()
    private val detail = CompletableDeferred<CatalogResult<AnimeDetail>>()
    private val requests = mutableListOf<CompletableDeferred<List<AnimeSummary>>>()

    private val catalog = object : CatalogRepository {
        override suspend fun getCalendar(forceRefresh: Boolean) = CatalogResult.Success(emptyList<CalendarDay>())
        override suspend fun getPopular(sort: String, tag: String, limit: Int, offset: Int, forceRefresh: Boolean) = home.await()
        override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean) = detail.await()
        override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> {
            val response = CompletableDeferred<List<AnimeSummary>>()
            requests.add(response)
            return CatalogResult.Success(response.await())
        }
    }
    private val ai = object : AiRepository {
        override suspend fun recommend(query: String, topK: Int): CatalogResult<List<AiRecommendHit>> =
            CatalogResult.Success(
                if (query == "empty") emptyList() else listOf(AiRecommendHit(row, emptyList(), "reason", 0.8, emptyList())),
            )
    }

    private fun popular() {
        val startup = timings.firstOpen(now, true, false, false)
        val model = PopularViewModel(catalog)
        show {
            PopularScreen(
                viewModel = model, installedRulesCount = 0, onOpenOnboarding = {}, onOpenKeywordSearch = {},
                onOpenAiSearch = {}, onAnimeClick = {}, startup = startup,
            )
        }
    }

    @Test
    fun recommendationDoesNotCompleteAtDataArrivalOrOnSkeleton() {
        popular()
        draw(0)
        assertTrue(timings.snapshot().isEmpty())
        compose.runOnIdle {
            visible.value = false
            now += 63
            home.complete(CatalogResult.Success(PopularPage(listOf(row), false)))
        }
        compose.waitForIdle()
        assertTrue(timings.snapshot().isEmpty())
        draw()
        draw()
        assertEquals(OperationSample(Feature.HOME, OperationResult.SUCCESS, 100L), timings.snapshot().single())
    }

    @Test
    fun recommendationEmptyIsDifferentFromLoading() {
        popular()
        home.complete(CatalogResult.Success(PopularPage(emptyList(), false)))
        draw()
        assertEquals(OperationResult.EMPTY, timings.snapshot().single().result)
    }

    @Test
    fun recommendationErrorStaysFailure() {
        popular()
        home.complete(CatalogResult.Failure(CatalogError.NotFound()))
        draw()
        assertEquals(OperationResult.FAILURE, timings.snapshot().single().result)
    }

    @Test
    fun targetTabMustDrawAndProgrammaticDownloadsNavigationHasNoTicket() {
        val pages = PageTimings(timings, null)
        val target = Any()
        pages.navigate(Feature.TAB_MUSIC) { pages.changed(target) }
        show { Text("音乐", Modifier.afterContentDraw(pages.forEntry(target, Feature.TAB_MUSIC))) }
        assertTrue(timings.snapshot().isEmpty())
        draw()
        val download = Any()
        pages.changed(download)
        assertNull(pages.forEntry(download, Feature.TAB_LIBRARY))
        draw()
        assertEquals(OperationSample(Feature.TAB_MUSIC, OperationResult.SUCCESS, 37L), timings.snapshot().single())
    }

    @Test
    fun detailSeedResponseAndActualContentAreThreeDifferentMoments() {
        val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
        val model = DetailViewModel(9, catalog)
        val start = timings.begin(Feature.DETAIL)
        show {
            DetailScreen(
                seed = PosterSeed(9, "Seed", "", 8.0, "local"), viewModel = model, ruleStore = app.ruleStore,
                ruleEngine = app.ruleEngine, libraryStore = app.libraryStore, onBack = {}, onLaunchPlayback = {},
                onNavigateToRuleManager = {}, onFindSimilarWithAi = {}, measurement = start,
            )
        }
        draw(0)
        assertTrue(timings.snapshot().isEmpty())
        compose.runOnIdle {
            visible.value = false
            now += 800
            detail.complete(CatalogResult.Success(AnimeDetail(row, emptyList(), "body", emptyList(), emptyList(), emptyList(), "")))
        }
        compose.waitForIdle()
        assertEquals(row, model.uiState.value.detail?.anime)
        assertTrue(timings.snapshot().isEmpty())
        draw()
        model.load()
        draw()
        assertEquals(OperationSample(Feature.DETAIL, OperationResult.SUCCESS, 837L), timings.snapshot().single())
    }

    @Test
    fun keywordAndEmptyAiUseTheirOwnVisibleResultsWithoutQueryLeakage() {
        val model = SearchViewModel(catalog, ai, timings)
        show { SearchScreen(viewModel = model, prefillKeywordQuery = "SECRET-query", onAnimeClick = {}) }
        requests.single().complete(listOf(row))
        compose.waitForIdle()
        assertEquals(listOf(row), model.uiState.value.items)
        assertTrue(timings.snapshot().isEmpty())
        draw()
        compose.runOnIdle {
            visible.value = false
            model.runAiPrompt("empty")
        }
        compose.waitForIdle()
        assertEquals(1, timings.snapshot().size)
        draw(73)
        assertEquals(
            listOf(
                OperationSample(Feature.AI, OperationResult.EMPTY, 73L),
                OperationSample(Feature.KEYWORD, OperationResult.SUCCESS, 37L),
            ),
            timings.snapshot(),
        )
        assertFalse(timings.snapshot().toString().contains("SECRET"))
    }

    @Test
    fun aiPrefillDrawsOnceInvalidSearchesDoNotStart() {
        val model = SearchViewModel(catalog, ai, timings)
        show { SearchScreen(viewModel = model, prefillAiPrompt = "suggest", onAnimeClick = {}) }
        assertEquals(row, model.uiState.value.aiHits.single().anime)
        assertTrue(timings.snapshot().isEmpty())
        draw()
        compose.runOnIdle {
            model.runAiPrompt("  ")
            model.runKeywordQuery("tag:")
            model.runKeywordQuery("  ")
        }
        draw()
        assertEquals(OperationSample(Feature.AI, OperationResult.SUCCESS, 37L), timings.snapshot().single())
    }

    @Test
    fun staleSameKeywordCannotSupplyANewerResultsFirstDraw() {
        val model = SearchViewModel(catalog, ai, timings)
        show { SearchScreen(viewModel = model, onAnimeClick = {}) }
        compose.runOnIdle {
            model.runKeywordQuery("same")
            model.submitSearch()
            // Old request #0 finishes while newer request #1 is still in flight -> must NOT settle #1 or clear loading.
            requests[0].complete(listOf(row))
        }
        compose.waitForIdle()
        assertTrue(model.uiState.value.isLoading)
        assertTrue(model.uiState.value.items.isEmpty())
        draw()
        assertEquals(listOf(OperationResult.INTERRUPTED), timings.snapshot().map { it.result })

        compose.runOnIdle {
            requests[1].complete(listOf(row.copy(bgmId = 11)))
        }
        compose.waitForIdle()
        assertEquals(11L, model.uiState.value.items.single().bgmId)
        draw()
        assertEquals(
            listOf(OperationResult.SUCCESS, OperationResult.INTERRUPTED),
            timings.snapshot().map { it.result },
        )

        compose.runOnIdle {
            model.setMode(SearchMode.AI_SEMANTIC)
            model.runKeywordQuery("other")
            model.leaveSearch()
            requests.last().complete(listOf(row))
        }
        draw()
        assertEquals(
            listOf(OperationResult.INTERRUPTED, OperationResult.SUCCESS, OperationResult.INTERRUPTED),
            timings.snapshot().map { it.result },
        )
    }

    @Test
    fun panelWithNoDecidableStartsDoesNotInventAZeroRateOrDuration() {
        timings.begin(Feature.AUDIO)!!.interrupt()
        compose.setContent { KiraStreamTheme { FeatureTimingPanel(timings) } }
        compose.onNodeWithText("功能耗时与起播").performClick()
        compose.onNodeWithText("尚无可判定起播").assertIsDisplayed()
        compose.onNodeWithText("中位", substring = true).assertDoesNotExist()
        compose.onNodeWithText("0%", substring = true).assertDoesNotExist()
        compose.onNodeWithText("清空本次统计").performClick()
        compose.onNodeWithText("还没有记录", substring = true).assertIsDisplayed()
        assertTrue(timings.snapshot().isEmpty())
    }
}
