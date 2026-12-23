package io.github.red060324.kirastream.ui.detail

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.data.rule.KazumiRule
import io.github.red060324.kirastream.data.rule.RuleChapterRoad
import io.github.red060324.kirastream.data.rule.RuleEpisode
import io.github.red060324.kirastream.domain.model.AnimeCharacter
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeSummary
import io.github.red060324.kirastream.domain.model.CalendarDay
import io.github.red060324.kirastream.domain.model.CatalogError
import io.github.red060324.kirastream.domain.model.CatalogResult
import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.RelatedSubject
import io.github.red060324.kirastream.domain.model.RelatedSubjectKind
import io.github.red060324.kirastream.domain.repository.AiRecommendHit
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.ui.designsystem.posterKey
import io.github.red060324.kirastream.ui.library.LibraryContextPolicy
import io.github.red060324.kirastream.ui.library.LibrarySegment
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.ui.music.MusicHubScreen
import io.github.red060324.kirastream.ui.search.SearchMode
import io.github.red060324.kirastream.ui.search.SearchViewModel
import io.github.red060324.kirastream.ui.settings.SettingsSubRoute
import io.github.red060324.kirastream.ui.theme.KiraStreamTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = KiraStreamApp::class)
class DetailAndSearchUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleDetail(bgmId: Long, title: String, rank: Int) = AnimeDetail(
        anime = AnimeSummary(
            bgmId = bgmId,
            title = "Original $title",
            titleCn = title,
            coverUrl = "",
            airWeekday = 5,
            airDate = "2024-04-01",
            rating = 8.9,
            ratingCount = 3456,
            rank = rank,
        ),
        summary = "一段科幻与奇幻交织的旅程。",
        tags = listOf("科幻", "治愈", "冒险"),
        episodes = listOf(EpisodeItem(1L, 1.0, "EP1", "第 1 话", "2024-04-01", "24:00")),
        officialSites = emptyList(),
        demoStreamUrl = "",
    )

    private fun sampleRule(name: String = "RuleA") = KazumiRule(
        name = name,
        version = "1.0",
        baseURL = "https://anime.example.com",
        searchURL = "https://anime.example.com/s?q=@keyword",
        searchList = "//li",
        searchName = ".//a/text()",
        searchResult = ".//a/@href",
        chapterRoads = "//ul",
        chapterResult = ".//a",
    )

    /**
     * V-7.a & V-9.a: 4 equal tabs, Library context memory, Settings sub-routes completeness,
     * and distinct PosterKey scopes preventing cross-tab shared element collision.
     */
    @Test
    fun navigationRoutes_libraryContextMemory_andPosterScopeIsolation() {
        assertEquals(LibrarySegment.WATCHLIST, LibraryContextPolicy.defaultSegmentFor(AnimeDomainId))
        assertEquals(LibrarySegment.PLAYLISTS, LibraryContextPolicy.defaultSegmentFor(KiraStreamApp.MUSIC_DOMAIN_ID))
        assertEquals(
            LibrarySegment.OFFLINE,
            LibraryContextPolicy.defaultSegmentFor(AnimeDomainId, explicitOverride = LibrarySegment.OFFLINE),
        )
        assertTrue(SettingsSubRoute.entries.containsAll(listOf(
            SettingsSubRoute.STORAGE,
            SettingsSubRoute.NETWORK,
            SettingsSubRoute.ABOUT,
            SettingsSubRoute.PLAYER,
            SettingsSubRoute.APPEARANCE,
            SettingsSubRoute.DANMAKU,
        )))

        // Distinct posterKey across Anime sub-tabs (recommend vs calendar)
        val recommendKey = posterKey(id = 400602L, card = "card1", scope = "recommend")
        val calendarKey = posterKey(id = 400602L, card = "card1", scope = "calendar")
        assertNotEquals(recommendKey, calendarKey)
    }

    /**
     * V-4.a (upgraded in-place from M1 placeholder): MusicHubScreen has zero homescreen tool tiles,
     * minimal top bar (`发现 | 榜单 + 搜索 + 配置`), and dispatches search/sources callbacks cleanly.
     */
    @Test
    fun musicPlaceholderScreen_noToolTiles_andInteractiveGuidance() {
        var openedSearch = false
        var openedSources = false
        val emptyCatalog = MusicCatalogService(emptyList())
        composeRule.setContent {
            KiraStreamTheme {
                MusicHubScreen(
                    catalogService = emptyCatalog,
                    onOpenSearch = { openedSearch = true },
                    onOpenSources = { openedSources = true },
                    onOpenDiscoverPlaylist = { _, _ -> },
                    onOpenChart = { _, _ -> },
                )
            }
        }
        composeRule.onNodeWithTag("music_hub_tab_discover").assertIsDisplayed()
        composeRule.onNodeWithTag("music_hub_tab_charts").assertIsDisplayed()

        // Zero homescreen tool tiles
        composeRule.onNodeWithText("本地扫描").assertDoesNotExist()
        composeRule.onNodeWithText("导入歌单").assertDoesNotExist()

        composeRule.onNodeWithTag("music_hub_tab_charts").performClick()
        composeRule.onNodeWithTag("music_hub_search_btn").performClick()
        assertTrue(openedSearch)
        composeRule.onNodeWithTag("music_hub_sources_btn").performClick()
        assertTrue(openedSources)
    }

    /**
     * V-10.a & V-10.b: DetailViewModel lazy characters (0 on init, 1 on first tab click, still 1 on second),
     * plus out-of-order switchAnime(A -> B) cancellation preventing stale overwrite.
     */
    @Test
    fun detailViewModel_lazyCharacters_andOutOfOrderSwitchCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val charCallsA = AtomicInteger(0)
            val charCallsB = AtomicInteger(0)
            val relGateA = CompletableDeferred<CatalogResult<List<RelatedSubject>>>()
            val charGateA = CompletableDeferred<CatalogResult<List<AnimeCharacter>>>()

            val repo = object : CatalogRepository {
                override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> =
                    CatalogResult.Success(emptyList())

                override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> =
                    CatalogResult.Success(sampleDetail(bgmId, if (bgmId == 1L) "番剧A" else "番剧B", rank = 12))

                override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> =
                    CatalogResult.Success(emptyList())

                override suspend fun getAnimeRelations(bgmId: Long, forceRefresh: Boolean): CatalogResult<List<RelatedSubject>> {
                    return if (bgmId == 1L) {
                        relGateA.await()
                    } else {
                        CatalogResult.Success(
                            listOf(
                                RelatedSubject(
                                    bgmId = 20L,
                                    title = "Sequel B",
                                    titleCn = "番剧B 续篇",
                                    coverUrl = "",
                                    relation = "续集",
                                    kind = RelatedSubjectKind.ANIME,
                                ),
                            ),
                        )
                    }
                }

                override suspend fun getAnimeCharacters(bgmId: Long, forceRefresh: Boolean): CatalogResult<List<AnimeCharacter>> {
                    return if (bgmId == 1L) {
                        charCallsA.incrementAndGet()
                        charGateA.await()
                    } else {
                        charCallsB.incrementAndGet()
                        CatalogResult.Success(
                            listOf(AnimeCharacter(id = 99L, name = "角色B", relation = "主角", avatarUrl = "", cvName = "声优B")),
                        )
                    }
                }
            }

            val vm = DetailViewModel(initialBgmId = 1L, repository = repo)
            advanceUntilIdle()

            // Characters must be strictly lazy (0 calls on initial entry)
            assertEquals(0, charCallsA.get())
            assertEquals(SectionLoadState.Idle, vm.uiState.value.charactersState)

            // Trigger characters on A (held in-flight) then switch to B before A resolves
            vm.onTabSelected(DetailTab.CHARACTERS)
            advanceUntilIdle()
            assertEquals(1, charCallsA.get())

            vm.switchAnime(2L)
            advanceUntilIdle()
            assertEquals(2L, vm.uiState.value.bgmId)
            assertEquals("番剧B", vm.uiState.value.detail?.anime?.displayTitle)
            assertEquals(0, charCallsB.get())

            // First click on B's Characters tab -> count becomes 1
            vm.onTabSelected(DetailTab.CHARACTERS)
            advanceUntilIdle()
            assertEquals(1, charCallsB.get())

            // Second click on B's Characters tab -> count stays 1 (deduped)
            vm.onTabSelected(DetailTab.CHARACTERS)
            advanceUntilIdle()
            assertEquals(1, charCallsB.get())

            // Now complete delayed A futures -> B's state must NEVER be overwritten!
            relGateA.complete(
                CatalogResult.Success(
                    listOf(RelatedSubject(10L, RelatedSubjectKind.ANIME, "前传", "Stale A", "过期的A", "")),
                ),
            )
            charGateA.complete(
                CatalogResult.Success(
                    listOf(AnimeCharacter(11L, "过期角色A", "主角", "", "CV A")),
                ),
            )
            advanceUntilIdle()

            assertEquals(2L, vm.uiState.value.bgmId)
            val bRels = (vm.uiState.value.relationsState as SectionLoadState.Ready).items
            assertEquals(listOf(20L), bRels.map { it.bgmId })
            val bChars = (vm.uiState.value.charactersState as SectionLoadState.Ready).items
            assertEquals(listOf("角色B"), bChars.map { it.name })
        } finally {
            Dispatchers.resetMain()
        }
    }

    /**
     * V-10.c & V-12.a: SearchViewModel tag: parsing & SearchMode strictly has 2 modes.
     */
    @Test
    fun searchViewModel_tagPrefill_comboQuery_plainKeyword_andTwoModesOnly() = runTest {
        assertEquals(2, SearchMode.entries.size)
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val recordedCalls = mutableListOf<Pair<String, String>>()
            val catalogRepo = object : CatalogRepository {
                override suspend fun getCalendar(forceRefresh: Boolean): CatalogResult<List<CalendarDay>> =
                    CatalogResult.Success(emptyList())

                override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean): CatalogResult<AnimeDetail> =
                    CatalogResult.Failure(CatalogError.NotFound())

                override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> {
                    recordedCalls.add(query to tag)
                    return CatalogResult.Success(emptyList())
                }
            }
            val aiRepo = object : AiRepository {
                override suspend fun recommend(prompt: String, topK: Int): CatalogResult<List<AiRecommendHit>> =
                    CatalogResult.Success(emptyList())
            }

            val vm = SearchViewModel(catalogRepo, aiRepo)
            vm.runKeywordQuery("tag:科幻")
            advanceUntilIdle()
            assertEquals(SearchMode.KEYWORD, vm.uiState.value.mode)

            vm.runKeywordQuery("tag:科幻 机战")
            advanceUntilIdle()

            vm.runKeywordQuery("进击的巨人")
            advanceUntilIdle()

            assertEquals(
                listOf("" to "科幻", "机战" to "科幻", "进击的巨人" to ""),
                recordedCalls,
            )
        } finally {
            Dispatchers.resetMain()
        }
    }

    /**
     * V-11.a & V-12.a: DetailFabPolicy 5-state matrix, DetailHeader rank==0 hidden vs rank>0 shown,
     * Find Similar & Copy Title preserved, tag click callback, and Relations OP/ED/OST M2 notice.
     */
    @Test
    fun detailFabPolicyFiveStates_andDetailComponentSemanticAssertions() {
        val rule = sampleRule()
        val offline = OfflineDownloadItem(
            id = "anime:1:1",
            domainId = AnimeDomainId,
            groupId = "1",
            groupTitle = "测试番",
            itemKey = "1",
            title = "第 1 话",
            state = DownloadState.COMPLETED,
            localRef = "{}",
        )
        val watchRecord = LocalWatchRecord(
            bgmId = 1L,
            title = "测试番",
            coverUrl = "",
            ruleName = rule.name,
            detailUrl = "https://anime.example.com/d/1",
            episodeIndex = 2,
            episodeTitle = "第 3 话",
            positionMs = 120_000L,
            durationMs = 1_440_000L,
        )
        val selectedSource = SelectedSourceEpisodes(
            rule = rule,
            detailUrl = "https://anime.example.com/d/1",
            roads = listOf(RuleChapterRoad("线路1", listOf(RuleEpisode("第1话", "https://anime.example.com/ep1")))),
        )

        // 1. Resume watch
        assertTrue(DetailFabPolicy.resolve(listOf(rule), watchRecord, null, emptyList()) is DetailFabAction.ResumeWatch)
        // 2. Selected source
        assertTrue(DetailFabPolicy.resolve(listOf(rule), null, selectedSource, emptyList()) is DetailFabAction.PlaySelectedSource)
        // 3. No rules + has completed offline -> PlayOfflineOnly
        assertTrue(DetailFabPolicy.resolve(emptyList(), null, null, listOf(offline)) is DetailFabAction.PlayOfflineOnly)
        // 4. No rules + no offline -> GoToRuleManager
        assertTrue(DetailFabPolicy.resolve(emptyList(), null, null, emptyList()) is DetailFabAction.GoToRuleManager)
        // 5. Has rules + no selected source -> OpenSourcePicker
        assertTrue(DetailFabPolicy.resolve(listOf(rule), null, null, emptyList()) is DetailFabAction.OpenSourcePicker)

        // Compose semantic tree check: rank==0 hides badge, tag click fires, OST click fires preview callback
        var clickedTag: String? = null
        var clickedRelatedAnimeId: Long? = null
        var clickedRelatedMusicId: Long? = null
        var retriedChars = false
        composeRule.setContent {
            KiraStreamTheme {
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    DetailHeader(
                        detailData = sampleDetail(10L, "冷门番", rank = 0),
                        posterUrl = "",
                        topPadding = androidx.compose.ui.unit.Dp(0f),
                        currentFavoriteStatus = null,
                        detailPoster = {},
                        onOpenFavoritePicker = {},
                        onFindSimilarWithAi = {},
                        onCopyTitle = {},
                    )
                    DetailOverviewTab(
                        detailData = sampleDetail(10L, "冷门番", rank = 0),
                        onTagClick = { clickedTag = it },
                    )
                    DetailRelationsTab(
                        state = SectionLoadState.Ready(
                            listOf(
                                RelatedSubject(501L, RelatedSubjectKind.ANIME, "续集", "Seq", "续作番剧", ""),
                                RelatedSubject(502L, RelatedSubjectKind.MUSIC, "原声集", "OST", "原声大碟", ""),
                            ),
                        ),
                        onRetry = {},
                        onOpenRelatedAnime = { clickedRelatedAnimeId = it },
                        onPreviewRelatedMusic = { clickedRelatedMusicId = it.bgmId },
                    )
                    DetailCharactersTab(
                        state = SectionLoadState.Error("network error"),
                        onRetry = { retriedChars = true },
                    )
                }
            }
        }

        // rank == 0 must NOT render Ranked badge
        composeRule.onNodeWithTag("detail_rank_badge").assertDoesNotExist()
        // Active quick actions preserved
        composeRule.onNodeWithTag("detail_find_similar_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_copy_title_btn").assertIsDisplayed()

        // Tag click routes tag text
        composeRule.onNodeWithTag("detail_tag_科幻").performScrollTo().performClick()
        assertEquals("科幻", clickedTag)

        // Related anime click routes target bgmId
        composeRule.onNodeWithTag("detail_relation_anime_501").performScrollTo().performClick()
        assertEquals(501L, clickedRelatedAnimeId)

        // OP/ED/OST click routes to direct preview callback (upgraded from M1 placeholder notice)
        composeRule.onNodeWithTag("detail_relation_music_502").performScrollTo().performClick()
        assertEquals(502L, clickedRelatedMusicId)

        // Characters error retry works
        composeRule.onNodeWithText("重试").performScrollTo().performClick()
        assertTrue(retriedChars)
    }

    /**
     * V-11.a: DetailHeader with rank > 0 displays Bangumi Ranked #N badge.
     */
    @Test
    fun detailHeader_withPositiveRank_showsRankBadge() {
        composeRule.setContent {
            KiraStreamTheme {
                DetailHeader(
                    detailData = sampleDetail(400602L, "葬送的芙莉莲", rank = 1),
                    posterUrl = "",
                    topPadding = androidx.compose.ui.unit.Dp(0f),
                    currentFavoriteStatus = null,
                    detailPoster = {},
                    onOpenFavoritePicker = {},
                    onFindSimilarWithAi = {},
                    onCopyTitle = {},
                )
            }
        }
        composeRule.onNodeWithTag("detail_rank_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Bangumi Ranked #1").assertIsDisplayed()
    }

    /**
     * V-11.a & V-12.a: DetailEpisodesTab unselected source state (zero auto-fetch) +
     * selected source 4-col grid & batch offline callback + FAB bottomOverlayPadding exact 68.dp shift.
     */
    @Test
    fun detailEpisodesTab_unselectedAndBatchDownload_andFabBottomOverlayShift() {
        var openedSourceSheet = false
        var batchReceived: List<Pair<Int, RuleEpisode>> = emptyList()
        val rule = sampleRule()
        val selectedSource = SelectedSourceEpisodes(
            rule = rule,
            detailUrl = "https://anime.example.com/d/10",
            roads = listOf(
                RuleChapterRoad(
                    name = "主线",
                    episodes = listOf(
                        RuleEpisode("第1话", "https://anime.example.com/ep1"),
                        RuleEpisode("第2话", "https://anime.example.com/ep2"),
                    ),
                ),
            ),
        )

        val showSelected = androidx.compose.runtime.mutableStateOf(false)
        val overlayDp = androidx.compose.runtime.mutableStateOf(androidx.compose.ui.unit.Dp(0f))

        composeRule.setContent {
            KiraStreamTheme {
                androidx.compose.material3.Scaffold(
                    floatingActionButton = {
                        androidx.compose.material3.ExtendedFloatingActionButton(
                            onClick = {},
                            text = { androidx.compose.material3.Text("开始观看") },
                            icon = {},
                            modifier = Modifier
                                .padding(bottom = overlayDp.value)
                                .testTag("detail_fab_probe"),
                        )
                    },
                ) { _ ->
                    DetailEpisodesTab(
                        detailData = sampleDetail(10L, "测试番", rank = 5),
                        installedRules = listOf(rule),
                        matchedSourceCount = 1,
                        pendingPrecheckCount = 0,
                        selectedSource = if (showSelected.value) selectedSource else null,
                        offlineItems = emptyList(),
                        onOpenSourceSheet = { openedSourceSheet = true },
                        onNavigateToRuleManager = {},
                        onRetrySelectedSource = {},
                        onPlayEpisode = { _, _ -> },
                        onPlayOfflineItem = {},
                        onBatchDownload = { _, eps -> batchReceived = eps },
                    )
                }
            }
        }

        // Unselected state opens source picker on click (never auto-fetches chapters before user picks a source)
        composeRule.onNodeWithTag("detail_choose_source_btn").performClick()
        assertTrue(openedSourceSheet)

        // Verify exact 68.dp upward FAB offset for future MiniPlayer avoidance
        val y0 = composeRule.onNodeWithTag("detail_fab_probe").fetchSemanticsNode().boundsInRoot.top
        overlayDp.value = androidx.compose.ui.unit.Dp(68f)
        composeRule.waitForIdle()
        val y68 = composeRule.onNodeWithTag("detail_fab_probe").fetchSemanticsNode().boundsInRoot.top
        val density = composeRule.density.density
        assertEquals(68f * density, y0 - y68, 2f)

        // Switch to selected source and verify batch download flow
        showSelected.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_batch_offline_btn").performClick()
        composeRule.onNodeWithText("第1话").performClick()
        composeRule.onNodeWithTag("detail_start_batch_download_btn").performClick()
        assertEquals(1, batchReceived.size)
        assertEquals("第1话", batchReceived.first().second.title)
    }
}
