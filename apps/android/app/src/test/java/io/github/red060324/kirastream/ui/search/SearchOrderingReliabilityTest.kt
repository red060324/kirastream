package io.github.red060324.kirastream.ui.search

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = KiraStreamApp::class)
class SearchOrderingReliabilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun anime(id: Long, title: String = "番剧$id") =
        AnimeSummary(id, title, title, "", 1, "2026-01-01", 8.5, 100)

    private fun aiHit(id: Long) =
        AiRecommendHit(anime(id, "AI$id"), listOf("治愈"), "推荐$id", 0.95, listOf("匹配"))

    private class NonCooperativeRepositories {
        val keywordContinuations = mutableListOf<Continuation<CatalogResult<List<AnimeSummary>>>>()
        val aiContinuations = mutableListOf<Continuation<CatalogResult<List<AiRecommendHit>>>>()
        val keywordQueries = mutableListOf<Pair<String, String>>()

        val catalog = object : CatalogRepository {
            override suspend fun getCalendar(forceRefresh: Boolean) = error("unused")
            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean) = error("unused")
            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> {
                keywordQueries.add(query to tag)
                return suspendCoroutine { keywordContinuations.add(it) }
            }
        }

        val ai = object : AiRepository {
            override suspend fun recommend(query: String, topK: Int): CatalogResult<List<AiRecommendHit>> =
                suspendCoroutine { aiContinuations.add(it) }
        }
    }

    @Test
    fun v1a_inFlightPreemptedReturnReverseOrderAndBothNonCooperativeBranches() {
        val repos = NonCooperativeRepositories()
        var now = 0L
        val timings = FeatureTimings { now }
        val vm = SearchViewModel(repos.catalog, repos.ai, timings)

        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            KiraStreamTheme {
                SearchScreen(viewModel = vm, onAnimeClick = {})
            }
        }
        fun renderFrame() {
            composeRule.waitForIdle()
            val v = hostView!!
            val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            composeRule.runOnUiThread { v.draw(Canvas(bmp)) }
        }

        // 1) Old A returns (Success & Failure) while new B is STILL loading (isLoading == true)
        composeRule.runOnIdle {
            vm.runKeywordQuery("slowA")
            vm.runKeywordQuery("stillLoadingB")
            repos.keywordContinuations[0].resume(CatalogResult.Success(listOf(anime(1))))
        }
        renderFrame()
        assertTrue("B must stay loading when stale A returns early", vm.uiState.value.isLoading)
        assertTrue(vm.uiState.value.items.isEmpty())
        assertNull(vm.uiState.value.errorMessage)

        composeRule.runOnIdle {
            vm.runKeywordQuery("stillLoadingC")
            repos.keywordContinuations[1].resume(CatalogResult.Failure(CatalogError.NetworkUnavailable("stale fail")))
        }
        renderFrame()
        assertTrue("C must stay loading when stale B fails early", vm.uiState.value.isLoading)
        assertNull(vm.uiState.value.errorMessage)

        composeRule.runOnIdle {
            now = 50L
            repos.keywordContinuations[2].resume(CatalogResult.Success(listOf(anime(3))))
        }
        renderFrame()
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(listOf(3L), vm.uiState.value.items.map { it.bgmId })
        assertEquals(OperationResult.SUCCESS, timings.snapshot().first().result)
        assertEquals(Feature.KEYWORD, timings.snapshot().first().kind)

        // 2) Reverse order different keywords + same keyword + Failure-then-Success
        composeRule.runOnIdle {
            vm.runKeywordQuery("alpha")
            vm.runKeywordQuery("beta")
            repos.keywordContinuations[4].resume(CatalogResult.Success(listOf(anime(20))))
            repos.keywordContinuations[3].resume(CatalogResult.Success(listOf(anime(10))))
        }
        composeRule.waitForIdle()
        assertEquals(listOf(20L), vm.uiState.value.items.map { it.bgmId })

        composeRule.runOnIdle {
            vm.runKeywordQuery("same")
            vm.submitSearch()
            repos.keywordContinuations[6].resume(CatalogResult.Success(listOf(anime(22))))
            repos.keywordContinuations[5].resume(CatalogResult.Failure(CatalogError.NetworkUnavailable("late error")))
        }
        composeRule.waitForIdle()
        assertEquals(listOf(22L), vm.uiState.value.items.map { it.bgmId })
        assertNull(vm.uiState.value.errorMessage)

        // 3) Cross-mode Keyword -> AI AND AI -> Keyword AND AI -> AI reverse order (both Success & Failure)
        composeRule.runOnIdle {
            vm.runKeywordQuery("kwSlow")
            vm.runAiPrompt("aiFast")
            repos.aiContinuations[0].resume(CatalogResult.Success(listOf(aiHit(30))))
            repos.keywordContinuations[7].resume(CatalogResult.Success(listOf(anime(99))))
        }
        composeRule.waitForIdle()
        assertEquals(SearchMode.AI_SEMANTIC, vm.uiState.value.mode)
        assertEquals(listOf(30L), vm.uiState.value.aiHits.map { it.anime.bgmId })
        assertTrue(vm.uiState.value.items.isEmpty())

        composeRule.runOnIdle {
            vm.runAiPrompt("aiSlow")
            vm.runKeywordQuery("kwFast")
            repos.keywordContinuations[8].resume(CatalogResult.Success(listOf(anime(40))))
            repos.aiContinuations[1].resume(CatalogResult.Success(listOf(aiHit(88))))
        }
        composeRule.waitForIdle()
        assertEquals(SearchMode.KEYWORD, vm.uiState.value.mode)
        assertEquals(listOf(40L), vm.uiState.value.items.map { it.bgmId })
        assertTrue(vm.uiState.value.aiHits.isEmpty())

        composeRule.runOnIdle {
            vm.runAiPrompt("ai1")
            vm.runAiPrompt("ai2")
            repos.aiContinuations[3].resume(CatalogResult.Success(listOf(aiHit(52))))
            repos.aiContinuations[2].resume(CatalogResult.Failure(CatalogError.NetworkUnavailable("old ai fail")))
        }
        composeRule.waitForIdle()
        assertEquals(listOf(52L), vm.uiState.value.aiHits.map { it.anime.bgmId })
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun v2a_modeSwitchAndInvalidSubmitsResetLoadingImmediatelyAndDropLateResponses() {
        val repos = NonCooperativeRepositories()
        val vm = SearchViewModel(repos.catalog, repos.ai)

        // Fresh VM: invalid "tag:" must not flash isLoading or set hasSearched=true
        vm.runKeywordQuery("tag:")
        assertFalse(vm.uiState.value.isLoading)
        assertFalse(vm.uiState.value.hasSearched)
        assertEquals("请输入有效的番名或 tag:<标签>", vm.uiState.value.errorMessage)

        composeRule.setContent {
            KiraStreamTheme {
                SearchScreen(viewModel = vm, onAnimeClick = {})
            }
        }

        // Loading -> setMode resets isLoading=false; late success & failure dropped
        composeRule.runOnIdle {
            vm.runKeywordQuery("pending1")
            assertTrue(vm.uiState.value.isLoading)
            vm.setMode(SearchMode.AI_SEMANTIC)
        }
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.isLoading)
        assertEquals(SearchMode.AI_SEMANTIC, vm.uiState.value.mode)

        composeRule.runOnIdle {
            repos.keywordContinuations[0].resume(CatalogResult.Success(listOf(anime(1))))
        }
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.isLoading)
        assertTrue(vm.uiState.value.items.isEmpty())

        // Loading -> empty submit resets isLoading=false & displays validation error; late response cannot overwrite
        composeRule.runOnIdle {
            vm.runAiPrompt("pendingAi")
            assertTrue(vm.uiState.value.isLoading)
            vm.onQueryChange("   ")
            vm.submitSearch()
        }
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.isLoading)
        composeRule.onNodeWithText("请输入搜索关键词或自然语言找番描述").assertIsDisplayed()

        composeRule.runOnIdle {
            repos.aiContinuations[0].resume(CatalogResult.Failure(CatalogError.NetworkUnavailable("late err")))
        }
        composeRule.waitForIdle()
        assertEquals("请输入搜索关键词或自然语言找番描述", vm.uiState.value.errorMessage)

        // Loading -> "tag:" submit resets isLoading=false & displays validation error; late success cannot overwrite
        composeRule.runOnIdle {
            vm.runKeywordQuery("pending2")
            assertTrue(vm.uiState.value.isLoading)
            vm.runKeywordQuery("tag:")
        }
        composeRule.waitForIdle()
        assertFalse(vm.uiState.value.isLoading)
        composeRule.onNodeWithText("请输入有效的番名或 tag:<标签>").assertIsDisplayed()

        composeRule.runOnIdle {
            repos.keywordContinuations[1].resume(CatalogResult.Success(listOf(anime(77))))
        }
        composeRule.waitForIdle()
        assertEquals("请输入有效的番名或 tag:<标签>", vm.uiState.value.errorMessage)
        assertTrue(vm.uiState.value.items.isEmpty())
    }

    @Test
    fun v3a_lifecyclePauseDoesNotCancelSearchWhileViewModelStoreClearCancelsAndBlocksLateWrites() {
        val repos = NonCooperativeRepositories()
        var now = 10L
        val timings = FeatureTimings { now }
        val vm = SearchViewModel(repos.catalog, repos.ai, timings)

        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                KiraStreamTheme {
                    SearchScreen(
                        viewModel = vm,
                        prefillKeywordQuery = "tag:科幻",
                        onAnimeClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf("" to "科幻"), repos.keywordQueries)
        assertTrue(vm.uiState.value.isLoading)

        // ON_PAUSE / ON_STOP interrupts timing only; must NOT cancel user search!
        composeRule.runOnIdle {
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            repos.keywordContinuations[0].resume(CatalogResult.Success(listOf(anime(501, "命运石之门"))))
        }
        composeRule.waitForIdle()
        assertEquals(listOf(501L), vm.uiState.value.items.map { it.bgmId })
        composeRule.onNodeWithText("命运石之门").assertIsDisplayed()
        assertEquals(listOf(OperationResult.INTERRUPTED), timings.snapshot().map { it.result })

        // ViewModelStore.clear() triggers onCleared(): cancels cooperative coroutine AND blocks non-cooperative write
        var cooperativeCancelled = false
        val coopHold = CompletableDeferred<Unit>()
        val coopCatalog = object : CatalogRepository {
            override suspend fun getCalendar(forceRefresh: Boolean) = error("unused")
            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean) = error("unused")
            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> {
                return try {
                    coopHold.await()
                    CatalogResult.Success(listOf(anime(999)))
                } catch (e: CancellationException) {
                    cooperativeCancelled = true
                    throw e
                }
            }
        }

        val store1 = ViewModelStore()
        val coopVm = ViewModelProvider(store1, SearchViewModel.factory(coopCatalog, repos.ai))[SearchViewModel::class.java]
        composeRule.runOnIdle {
            coopVm.runKeywordQuery("coop")
            store1.clear()
        }
        composeRule.waitForIdle()
        assertTrue("Cooperative search coroutine must be cancelled on ViewModelStore.clear()", cooperativeCancelled)

        val store2 = ViewModelStore()
        val nonCoopVm = ViewModelProvider(store2, SearchViewModel.factory(repos.catalog, repos.ai))[SearchViewModel::class.java]
        composeRule.runOnIdle {
            nonCoopVm.runKeywordQuery("nonCoop")
            store2.clear()
            repos.keywordContinuations.last().resume(CatalogResult.Success(listOf(anime(888))))
        }
        composeRule.waitForIdle()
        assertTrue("Non-cooperative late return after clear must not write items", nonCoopVm.uiState.value.items.isEmpty())
    }
}
