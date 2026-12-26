@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package io.github.red060324.kirastream.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.red060324.kirastream.KiraStreamApp
import io.github.red060324.kirastream.core.domain.model.DomainId
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.music.MusicPlaybackUiState
import io.github.red060324.kirastream.data.remote.WatchPartyClient
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.diagnostics.ActivityStart
import io.github.red060324.kirastream.diagnostics.Feature
import io.github.red060324.kirastream.diagnostics.FeatureTimings
import io.github.red060324.kirastream.diagnostics.afterContentDraw
import io.github.red060324.kirastream.diagnostics.rememberPageTimings
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityPolicy
import io.github.red060324.kirastream.music.domain.MiniPlayerVisibilityState
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.ui.anime.AnimeHubScreen
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
import io.github.red060324.kirastream.ui.calendar.TimelineSortMode
import io.github.red060324.kirastream.ui.designsystem.KiraOtaUpdateDialog
import io.github.red060324.kirastream.ui.designsystem.LocalDomainImageLoader
import io.github.red060324.kirastream.ui.designsystem.LocalMotion
import io.github.red060324.kirastream.ui.designsystem.LocalPosters
import io.github.red060324.kirastream.ui.designsystem.PosterSeed
import io.github.red060324.kirastream.ui.designsystem.PosterSession
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.history.HistoryScreen
import io.github.red060324.kirastream.ui.library.LibraryContextPolicy
import io.github.red060324.kirastream.ui.library.LibraryHubScreen
import io.github.red060324.kirastream.ui.library.LibrarySegment
import io.github.red060324.kirastream.ui.music.LocalMiniPlayerBottomPadding
import io.github.red060324.kirastream.ui.music.MiniPlayerHostOverlay
import io.github.red060324.kirastream.ui.music.MusicCollectionPreviewScreen
import io.github.red060324.kirastream.ui.music.MusicHubScreen
import io.github.red060324.kirastream.ui.music.MusicPlayerScreen
import io.github.red060324.kirastream.ui.music.MusicPlaylistDetailScreen
import io.github.red060324.kirastream.ui.music.MusicSearchScreen
import io.github.red060324.kirastream.ui.music.MusicSearchViewModel
import io.github.red060324.kirastream.ui.music.MusicSourceConfigScreen
import io.github.red060324.kirastream.ui.music.RelatedOstPreviewSheet
import io.github.red060324.kirastream.ui.onboarding.RuleOnboardingScreen
import io.github.red060324.kirastream.ui.player.PlayerScreen
import io.github.red060324.kirastream.ui.popular.PopularViewModel
import io.github.red060324.kirastream.ui.rules.RuleManagerScreen
import io.github.red060324.kirastream.ui.search.SearchMode
import io.github.red060324.kirastream.ui.search.SearchScreen
import io.github.red060324.kirastream.ui.search.SearchViewModel
import io.github.red060324.kirastream.ui.settings.SettingsDetailSubScreen
import io.github.red060324.kirastream.ui.settings.SettingsScreen
import io.github.red060324.kirastream.ui.settings.SettingsSubRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable
fun KiraNavGraph(
    apiBaseUrl: String,
    catalogRepository: CatalogRepository,
    danmakuRepository: DanmakuRepository,
    syncRepository: SyncRepository,
    aiRepository: AiRepository,
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    libraryStore: LocalLibraryStore,
    catalogTtlCache: CatalogTtlCache,
    ruleEngine: KazumiRuleEngine,
    appUpdater: AppUpdater,
    pendingWatchRoomCode: String? = null,
    onConsumeWatchRoomCode: () -> Unit = {},
    pendingMusicRestoreSeq: Long = 0L,
    onConsumeMusicRestore: () -> Unit = {},
    activityStart: ActivityStart? = null,
    onApiBaseUrlChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val historyRecords by libraryStore.historyFlow.collectAsStateWithLifecycle()
    val updateState by appUpdater.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as? KiraStreamApp
    val scope = rememberCoroutineScope()

    val musicStateFlow = remember(app) {
        app?.musicPlaybackController?.state ?: MutableStateFlow(MusicPlaybackUiState())
    }
    val musicState by musicStateFlow.collectAsStateWithLifecycle()
    val exclusiveFocusFlow = remember(app) {
        app?.mediaFocusCoordinator?.isExclusiveForegroundActive ?: MutableStateFlow(false)
    }
    val isExclusiveForegroundActive by exclusiveFocusFlow.collectAsStateWithLifecycle()

    var joinRoomError by remember { mutableStateOf<String?>(null) }
    var pendingAiSearchPrompt by remember { mutableStateOf<String?>(null) }
    var pendingKeywordSearchQuery by remember { mutableStateOf<String?>(null) }
    var pendingMusicSearchQuery by remember { mutableStateOf<String?>(null) }
    var activeOstPreview by remember { mutableStateOf<Pair<String, String>?>(null) }

    // Context memory for 「收藏」tab: tracks whether user came from Anime or Music
    var lastMediaDomain by remember { mutableStateOf<DomainId>(AnimeDomainId) }
    var libraryInitialSegment by remember { mutableStateOf(LibrarySegment.WATCHLIST) }
    var libraryInitialOfflineDomain by remember { mutableStateOf<DomainId>(AnimeDomainId) }
    var librarySegmentSyncNonce by remember { mutableIntStateOf(0) }

    val startDestination = remember {
        if (!settingsStore.isOnboardingCompleted() && ruleStore.getRules().isEmpty()) {
            "onboarding"
        } else {
            "anime"
        }
    }

    LaunchedEffect(apiBaseUrl) {
        appUpdater.checkForUpdates(apiBaseUrl, silentIfUpToDate = true)
    }

    // System notification tap restores MiniPlayer without interrupting active anime playback (`player/*`)
    LaunchedEffect(pendingMusicRestoreSeq) {
        if (pendingMusicRestoreSeq > 0L) {
            onConsumeMusicRestore()
            app?.musicPlaybackController?.restoreFromDismissed()
        }
    }

    KiraOtaUpdateDialog(
        state = updateState,
        onDownloadInBrowser = { apkUrl ->
            appUpdater.openDownloadInBrowser(
                context = context,
                rawApkUrl = apkUrl,
                useMirror = settings.ruleRepoMirrorEnabled,
            )
        },
        onOpenReleasePage = { releasePageUrl ->
            appUpdater.openReleasePageInBrowser(context, releasePageUrl)
        },
        onDismiss = { appUpdater.dismiss() },
    )

    val showBottomBar = currentRoute == "anime" ||
        currentRoute == "music" ||
        currentRoute == "library" ||
        currentRoute == "profile"

    val miniVisibility = MiniPlayerVisibilityPolicy.evaluate(
        route = currentRoute,
        hasActiveTrack = musicState.hasActiveTrack,
        isPlaying = musicState.isPlaybackActiveOrLoading,
        dismissedWhilePlaying = musicState.dismissedWhilePlaying,
        isExclusiveForegroundActive = isExclusiveForegroundActive,
    )
    var measuredMiniPlayerHeight by remember { mutableStateOf(0.dp) }
    val effectiveMiniPlayerHeight = if (miniVisibility == MiniPlayerVisibilityState.Hidden) {
        0.dp
    } else {
        measuredMiniPlayerHeight
    }

    val firstOpen = remember(activityStart) {
        activityStart?.let {
            app?.featureTimings?.firstOpen(it.startedMs, it.launcher, it.restored, startDestination == "onboarding")
        }
    }
    val pages = rememberPageTimings(navController, app?.featureTimings, firstOpen)

    val launchPlayback: (PlaybackLaunchPayload) -> Unit = { payload ->
        pages.navigate(Feature.VIDEO) {
            val sessionId = PlaybackSessionStore.put(payload)
            navController.navigate("player/$sessionId")
        }
    }

    fun selectTopLevelTab(
        route: String,
        explicitLibrarySegment: LibrarySegment? = null,
        explicitOfflineDomain: DomainId? = null,
    ) {
        when (route) {
            "anime" -> lastMediaDomain = AnimeDomainId
            "music" -> lastMediaDomain = MusicDomainId
            "library" -> {
                libraryInitialSegment = LibraryContextPolicy.defaultSegmentFor(
                    lastMediaDomain = lastMediaDomain,
                    explicitOverride = explicitLibrarySegment,
                )
                libraryInitialOfflineDomain = explicitOfflineDomain ?: lastMediaDomain
                librarySegmentSyncNonce++
            }
        }
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun onTabClick(route: String, feature: Feature) {
        if (navController.currentDestination?.route == route) {
            selectTopLevelTab(route)
        } else {
            pages.navigate(feature) { selectTopLevelTab(route) }
        }
    }

    fun joinWatchPartyByCode(rawCode: String) {
        val code = rawCode.trim().uppercase()
        if (code.isEmpty()) return
        scope.launch {
            WatchPartyClient.fetchRoom(apiBaseUrl, code)
                .onSuccess { room ->
                    launchPlayback(
                        PlaybackLaunchPayload(
                            episodeId = room.episodeId.takeIf { it > 0L } ?: 1L,
                            title = room.title.ifBlank { "一起看 · $code" },
                            streamUrl = room.streamUrl,
                            referer = room.referer.ifBlank { null },
                            userAgent = room.userAgent.ifBlank { null },
                            watchRoomCode = room.roomCode,
                        ),
                    )
                }
                .onFailure { err ->
                    joinRoomError = err.message ?: "加入房间失败"
                }
        }
    }

    LaunchedEffect(pendingWatchRoomCode) {
        val code = pendingWatchRoomCode?.trim()?.uppercase()
        if (!code.isNullOrEmpty()) {
            onConsumeWatchRoomCode()
            joinWatchPartyByCode(code)
        }
    }

    val density = LocalDensity.current
    var barHeight by remember(density) { mutableStateOf(0.dp) }
    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    modifier = Modifier.onSizeChanged {
                        barHeight = with(density) { it.height.toDp() }
                    },
                ) {
                    NavigationBarItem(
                        selected = currentRoute == "anime",
                        onClick = { onTabClick("anime", Feature.TAB_ANIME) },
                        icon = {
                            Icon(
                                if (currentRoute == "anime") Icons.Filled.Movie else Icons.Outlined.Movie,
                                contentDescription = "番剧",
                            )
                        },
                        label = { Text("番剧") },
                        modifier = Modifier.testTag("nav_tab_anime"),
                    )
                    NavigationBarItem(
                        selected = currentRoute == "music",
                        onClick = { onTabClick("music", Feature.TAB_MUSIC) },
                        icon = {
                            Icon(
                                if (currentRoute == "music") Icons.Filled.LibraryMusic else Icons.Outlined.LibraryMusic,
                                contentDescription = "音乐",
                            )
                        },
                        label = { Text("音乐") },
                        modifier = Modifier.testTag("nav_tab_music"),
                    )
                    NavigationBarItem(
                        selected = currentRoute == "library",
                        onClick = { onTabClick("library", Feature.TAB_LIBRARY) },
                        icon = {
                            Icon(
                                if (currentRoute == "library") Icons.Filled.CollectionsBookmark else Icons.Outlined.CollectionsBookmark,
                                contentDescription = "收藏",
                            )
                        },
                        label = { Text("收藏") },
                        modifier = Modifier.testTag("nav_tab_library"),
                    )
                    NavigationBarItem(
                        selected = currentRoute == "profile",
                        onClick = { onTabClick("profile", Feature.TAB_PROFILE) },
                        icon = {
                            Icon(
                                if (currentRoute == "profile") Icons.Filled.Person else Icons.Outlined.Person,
                                contentDescription = "我的",
                            )
                        },
                        label = { Text("我的") },
                        modifier = Modifier.testTag("nav_tab_profile"),
                    )
                }
            }
        },
    ) { innerPadding ->
        val effectiveBarHeight = maxOf(barHeight, innerPadding.calculateBottomPadding())
        val tabModifier = Modifier
            .windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(bottom = effectiveBarHeight)
        val posters = remember { PosterSession() }
        fun openDetail(id: Long) = pages.navigate(Feature.DETAIL) {
            val source = posters.take(id)
            navController.navigate("detail/$id")
            navController.currentBackStackEntry?.savedStateHandle?.set("posterSource", source)
        }

        Box(modifier = Modifier.fillMaxSize()) {
            androidx.compose.animation.SharedTransitionLayout {
                val motion = this
                CompositionLocalProvider(
                    LocalPosters provides posters,
                    LocalMiniPlayerBottomPadding provides effectiveMiniPlayerHeight,
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = startDestination,
                    ) {
                        composable("onboarding") { entry ->
                            RuleOnboardingScreen(
                                startup = pages.forEntry(entry, Feature.INTRO),
                                settingsStore = settingsStore,
                                ruleStore = ruleStore,
                                ruleEngine = ruleEngine,
                                onCompleted = {
                                    navController.navigate("anime") {
                                        popUpTo("onboarding") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                                onOpenRuleManager = {
                                    navController.navigate("anime") {
                                        popUpTo("onboarding") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                    navController.navigate("rules") { launchSingleTop = true }
                                },
                            )
                        }
                        composable("anime") { entry ->
                            val popVm: PopularViewModel = viewModel(factory = PopularViewModel.factory(catalogRepository))
                            val calVm: CalendarViewModel = viewModel(
                                factory = CalendarViewModel.factory(
                                    repository = catalogRepository,
                                    initialSortMode = TimelineSortMode.fromKey(settings.timelineSortMode),
                                    onPersistSortMode = { mode -> settingsStore.setTimelineSortMode(mode.key) },
                                ),
                            )
                            CompositionLocalProvider(
                                LocalMotion provides (motion to this),
                                LocalDomainImageLoader provides app?.animeImageLoader,
                            ) {
                                Box(tabModifier.afterContentDraw(pages.forEntry(entry, Feature.TAB_ANIME))) {
                                    AnimeHubScreen(
                                        startup = pages.forEntry(entry, Feature.HOME),
                                        popularViewModel = popVm,
                                        calendarViewModel = calVm,
                                        installedRulesCount = installedRules.size,
                                        recentHistory = historyRecords,
                                        joinRoomError = joinRoomError,
                                        onDismissJoinRoomError = { joinRoomError = null },
                                        onJoinWatchParty = { code -> joinWatchPartyByCode(code) },
                                        onOpenOnboarding = { navController.navigate("onboarding") { launchSingleTop = true } },
                                        onOpenKeywordSearch = { navController.navigate("search/keyword") { launchSingleTop = true } },
                                        onOpenAiSearch = { navController.navigate("search/ai") { launchSingleTop = true } },
                                        onAnimeClick = { bgmId -> openDetail(bgmId) },
                                    )
                                }
                            }
                        }
                        composable("music") { entry ->
                            CompositionLocalProvider(LocalDomainImageLoader provides app?.musicImageLoader) {
                                Box(tabModifier.afterContentDraw(pages.forEntry(entry, Feature.TAB_MUSIC))) {
                                    if (app != null) {
                                        MusicHubScreen(
                                            catalogService = app.musicCatalogService,
                                            scriptStore = app.lxScriptStore,
                                            oneClickUseCase = app.oneClickRecommendedSourceUseCase,
                                            onOpenSearch = { navController.navigate("music_search") { launchSingleTop = true } },
                                            onOpenSources = { navController.navigate("music_sources") { launchSingleTop = true } },
                                            onOpenDiscoverPlaylist = { sourceCode, listId ->
                                                navController.navigate("music_discover_list/$sourceCode/$listId") {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onOpenChart = { sourceCode, chartId ->
                                                navController.navigate("music_chart/$sourceCode/$chartId") {
                                                    launchSingleTop = true
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        musicSearchRoute(
                            timings = app?.featureTimings,
                            catalogService = app?.musicCatalogService,
                            scriptStore = app?.lxScriptStore,
                            playlistStore = app?.musicPlaylistStore,
                            offlineManager = app?.musicOfflineManager,
                            controller = app?.musicPlaybackController,
                            imageLoader = app?.musicImageLoader,
                            prefillQuery = { pendingMusicSearchQuery },
                            onConsumePrefillQuery = { pendingMusicSearchQuery = null },
                            onOpenSources = { navController.navigate("music_sources") { launchSingleTop = true } },
                            onBack = { navController.popBackStack() },
                            resolutionPipeline = app?.audioResolutionPipeline,
                            oneClickUseCase = app?.oneClickRecommendedSourceUseCase,
                        )
                        composable("music_sources") {
                            if (app != null) {
                                MusicSourceConfigScreen(
                                    scriptStore = app.lxScriptStore,
                                    scriptProvider = app.lxScriptProvider,
                                    catalogService = app.musicCatalogService,
                                    preferences = app.musicPreferences,
                                    onBack = { navController.popBackStack() },
                                    oneClickUseCase = app.oneClickRecommendedSourceUseCase,
                                    onConfigChanged = { app.audioResolutionPipeline.notifyConfigChanged() },
                                )
                            }
                        }
                        composable(
                            route = "music_playlist/{playlistId}",
                            arguments = listOf(navArgument("playlistId") { type = NavType.StringType }),
                        ) { entry ->
                            val playlistId = entry.arguments?.getString("playlistId").orEmpty()
                            if (app != null) {
                                CompositionLocalProvider(LocalDomainImageLoader provides app.musicImageLoader) {
                                    MusicPlaylistDetailScreen(
                                        playlistId = playlistId,
                                        playlistStore = app.musicPlaylistStore,
                                        catalogService = app.musicCatalogService,
                                        offlineManager = app.musicOfflineManager,
                                        controller = app.musicPlaybackController,
                                        onOpenPlaylist = { targetId ->
                                            navController.navigate("music_playlist/$targetId") { launchSingleTop = true }
                                        },
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }
                        }
                        composable(
                            route = "music_discover_list/{sourceCode}/{listId}",
                            arguments = listOf(
                                navArgument("sourceCode") { type = NavType.StringType },
                                navArgument("listId") { type = NavType.StringType },
                            ),
                        ) { entry ->
                            val sourceCode = entry.arguments?.getString("sourceCode").orEmpty()
                            val listId = entry.arguments?.getString("listId").orEmpty()
                            if (app != null) {
                                CompositionLocalProvider(LocalDomainImageLoader provides app.musicImageLoader) {
                                    MusicCollectionPreviewScreen(
                                        sourceCode = sourceCode,
                                        collectionId = listId,
                                        isChart = false,
                                        catalogService = app.musicCatalogService,
                                        playlistStore = app.musicPlaylistStore,
                                        offlineManager = app.musicOfflineManager,
                                        controller = app.musicPlaybackController,
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }
                        }
                        composable(
                            route = "music_chart/{sourceCode}/{chartId}",
                            arguments = listOf(
                                navArgument("sourceCode") { type = NavType.StringType },
                                navArgument("chartId") { type = NavType.StringType },
                            ),
                        ) { entry ->
                            val sourceCode = entry.arguments?.getString("sourceCode").orEmpty()
                            val chartId = entry.arguments?.getString("chartId").orEmpty()
                            if (app != null) {
                                CompositionLocalProvider(LocalDomainImageLoader provides app.musicImageLoader) {
                                    MusicCollectionPreviewScreen(
                                        sourceCode = sourceCode,
                                        collectionId = chartId,
                                        isChart = true,
                                        catalogService = app.musicCatalogService,
                                        playlistStore = app.musicPlaylistStore,
                                        offlineManager = app.musicOfflineManager,
                                        controller = app.musicPlaybackController,
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }
                        }
                        composable("music_player") {
                            if (app != null) {
                                CompositionLocalProvider(LocalDomainImageLoader provides app.musicImageLoader) {
                                    MusicPlayerScreen(
                                        controller = app.musicPlaybackController,
                                        playlistStore = app.musicPlaylistStore,
                                        scriptStore = app.lxScriptStore,
                                        offlineManager = app.musicOfflineManager,
                                        catalogService = app.musicCatalogService,
                                        onBack = { navController.popBackStack() },
                                        onOpenSources = {
                                            navController.navigate("music_sources") { launchSingleTop = true }
                                        },
                                    )
                                }
                            }
                        }
                        composable("library") { entry ->
                            CompositionLocalProvider(
                                LocalMotion provides (motion to this),
                                LocalDomainImageLoader provides app?.animeImageLoader,
                            ) {
                                Box(tabModifier.afterContentDraw(pages.forEntry(entry, Feature.TAB_LIBRARY))) {
                                    LibraryHubScreen(
                                        libraryStore = libraryStore,
                                        offlineManager = app?.animeOfflineManager,
                                        initialSegment = libraryInitialSegment,
                                        segmentSyncNonce = librarySegmentSyncNonce,
                                        onOpenAnime = { bgmId -> openDetail(bgmId) },
                                        onLaunchOfflinePlayback = { payload -> launchPlayback(payload) },
                                        offlineStore = app?.offlineDownloadStore,
                                        musicOfflineManager = app?.musicOfflineManager,
                                        musicPlaylistStore = app?.musicPlaylistStore,
                                        musicCatalogService = app?.musicCatalogService,
                                        musicPlaybackController = app?.musicPlaybackController,
                                        initialOfflineDomain = libraryInitialOfflineDomain,
                                        onOpenMusicPlaylist = { plId ->
                                            navController.navigate("music_playlist/$plId") { launchSingleTop = true }
                                        },
                                    )
                                }
                            }
                        }
                        composable("profile") { entry ->
                            Box(tabModifier.afterContentDraw(pages.forEntry(entry, Feature.TAB_PROFILE))) {
                                SettingsScreen(
                                    settingsStore = settingsStore,
                                    ruleStore = ruleStore,
                                    libraryStore = libraryStore,
                                    appUpdater = appUpdater,
                                    onOpenRuleManager = { navController.navigate("rules") { launchSingleTop = true } },
                                    onOpenMusicSources = { navController.navigate("music_sources") { launchSingleTop = true } },
                                    onOpenHistory = { navController.navigate("history") { launchSingleTop = true } },
                                    onOpenSubSettings = { sub ->
                                        navController.navigate("settings_sub/${sub.routeKey}") { launchSingleTop = true }
                                    },
                                )
                            }
                        }
                        composable(
                            route = "search/{mode}",
                            arguments = listOf(navArgument("mode") { type = NavType.StringType }),
                        ) { entry ->
                            val rawMode = entry.arguments?.getString("mode").orEmpty()
                            val startMode = if (rawMode == "keyword") SearchMode.KEYWORD else SearchMode.AI_SEMANTIC
                            val vm: SearchViewModel = viewModel(
                                factory = SearchViewModel.factory(catalogRepository, aiRepository, app?.featureTimings),
                            )
                            CompositionLocalProvider(LocalMotion provides (motion to this)) {
                                SearchScreen(
                                    viewModel = vm,
                                    initialMode = startMode,
                                    prefillAiPrompt = pendingAiSearchPrompt,
                                    onConsumePrefillPrompt = { pendingAiSearchPrompt = null },
                                    prefillKeywordQuery = pendingKeywordSearchQuery,
                                    onConsumePrefillKeywordQuery = { pendingKeywordSearchQuery = null },
                                    onBack = { navController.popBackStack() },
                                    onAnimeClick = { bgmId -> openDetail(bgmId) },
                                )
                            }
                        }
                        composable("history") {
                            CompositionLocalProvider(LocalMotion provides (motion to this)) {
                                HistoryScreen(
                                    libraryStore = libraryStore,
                                    onOpenAnime = { bgmId -> openDetail(bgmId) },
                                    onBack = { navController.popBackStack() },
                                )
                            }
                        }
                        composable(
                            route = "settings_sub/{section}",
                            arguments = listOf(navArgument("section") { type = NavType.StringType }),
                        ) { entry ->
                            val key = entry.arguments?.getString("section").orEmpty()
                            val sub = SettingsSubRoute.entries.firstOrNull { it.routeKey == key } ?: SettingsSubRoute.PLAYER
                            SettingsDetailSubScreen(
                                timings = app?.featureTimings,
                                subRoute = sub,
                                settingsStore = settingsStore,
                                catalogTtlCache = catalogTtlCache,
                                ruleEngine = ruleEngine,
                                appUpdater = appUpdater,
                                onApiBaseUrlChanged = onApiBaseUrlChanged,
                                onOpenOfflineDownloads = { targetDomain ->
                                    navController.popBackStack()
                                    selectTopLevelTab(
                                        route = "library",
                                        explicitLibrarySegment = LibrarySegment.OFFLINE,
                                        explicitOfflineDomain = targetDomain,
                                    )
                                },
                                onBack = { navController.popBackStack() },
                            )
                        }
                        composable("rules") {
                            RuleManagerScreen(
                                settingsStore = settingsStore,
                                ruleStore = ruleStore,
                                ruleEngine = ruleEngine,
                                onBack = { navController.popBackStack() },
                            )
                        }
                        composable(
                            route = "detail/{bgmId}",
                            arguments = listOf(navArgument("bgmId") { type = NavType.LongType }),
                        ) { entry ->
                            val bgmId = entry.arguments?.getLong("bgmId") ?: 0L
                            val vm: DetailViewModel = viewModel(
                                key = "detail-$bgmId",
                                factory = DetailViewModel.factory(bgmId, catalogRepository),
                            )
                            CompositionLocalProvider(LocalMotion provides (motion to this)) {
                                DetailScreen(
                                    measurement = pages.forEntry(entry, Feature.DETAIL),
                                    seed = entry.savedStateHandle.get<PosterSeed>("posterSource")?.takeIf { it.id == bgmId },
                                    viewModel = vm,
                                    ruleStore = ruleStore,
                                    ruleEngine = ruleEngine,
                                    libraryStore = libraryStore,
                                    offlineManager = app?.animeOfflineManager,
                                    bottomOverlayPadding = effectiveMiniPlayerHeight,
                                    onBack = { navController.popBackStack() },
                                    onLaunchPlayback = { payload -> launchPlayback(payload) },
                                    onNavigateToRuleManager = {
                                        navController.navigate("rules") { launchSingleTop = true }
                                    },
                                    onFindSimilarWithAi = { aiPrompt ->
                                        pendingAiSearchPrompt = aiPrompt
                                        navController.navigate("search/ai") { launchSingleTop = true }
                                    },
                                    onSearchByTag = { tag ->
                                        pendingKeywordSearchQuery = io.github.red060324.kirastream.domain.policy.AnimeSearchQuery.formatTagQuery(tag)
                                        navController.navigate("search/keyword") { launchSingleTop = true }
                                    },
                                    onOpenRelatedAnime = { targetBgmId ->
                                        openDetail(targetBgmId)
                                    },
                                    onPreviewRelatedMusic = { related, animeTitle ->
                                        activeOstPreview = related.displayTitle to animeTitle
                                    },
                                )
                            }
                        }
                        composable(
                            route = "player/{sessionId}",
                            arguments = listOf(
                                navArgument("sessionId") { type = NavType.StringType },
                            ),
                            exitTransition = { androidx.compose.animation.ExitTransition.None },
                            popExitTransition = { androidx.compose.animation.ExitTransition.None },
                        ) { entry ->
                            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                            val payload = remember(sessionId) { PlaybackSessionStore.get(sessionId) ?: PlaybackLaunchPayload() }
                            PlayerScreen(
                                startMeasurement = pages.forEntry(entry, Feature.VIDEO),
                                payload = payload,
                                adBlockerEnabled = settings.adBlockerEnabled,
                                meteredPrefetchSaverEnabled = settings.meteredPrefetchSaverEnabled,
                                defaultPlaybackSpeed = settings.defaultPlaybackSpeed,
                                autoPlayNext = settings.autoPlayNext,
                                initialDanmakuEnabled = settings.danmakuEnabled,
                                apiBaseUrl = apiBaseUrl,
                                profileId = settings.profileId,
                                danmakuRepository = danmakuRepository,
                                syncRepository = syncRepository,
                                libraryStore = libraryStore,
                                ruleEngine = ruleEngine,
                                onJoinAnotherRoom = { newCode -> joinWatchPartyByCode(newCode) },
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }

            // Global floating music notice host (exclusive with MusicPlayerScreen)
            if (app != null && currentRoute != "music_player") {
                val activeNotice = musicState.statusNoticeEvent
                LaunchedEffect(activeNotice?.id) {
                    if (activeNotice != null) {
                        kotlinx.coroutines.delay(2_600L)
                        app.musicPlaybackController.clearStatusNotice(activeNotice.id)
                    }
                }
                if (activeNotice != null && activeNotice.message.isNotBlank()) {
                    val noticeBottomPad = effectiveBarHeight + effectiveMiniPlayerHeight + 12.dp
                    androidx.compose.material3.Surface(
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
                        tonalElevation = 4.dp,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 20.dp)
                            .padding(bottom = noticeBottomPad)
                            .testTag("music_global_notice_pill"),
                    ) {
                        Text(
                            text = activeNotice.message,
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface,
                            maxLines = 2,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            // Global floating MiniPlayer overlay (Expanded or minimal text-free CollapsedHandle)
            if (app != null) {
                MiniPlayerHostOverlay(
                    visibilityState = miniVisibility,
                    playbackState = musicState,
                    showBottomBar = showBottomBar,
                    bottomBarHeight = effectiveBarHeight,
                    onMeasuredHeightChanged = { measuredMiniPlayerHeight = it },
                    onOpenFullPlayer = {
                        navController.navigate("music_player") { launchSingleTop = true }
                    },
                    onTogglePlayPause = { app.musicPlaybackController.togglePlayPause() },
                    onDismissWhilePlaying = { app.musicPlaybackController.dismissMiniPlayer() },
                    onRestoreFromDismissed = { app.musicPlaybackController.restoreFromDismissed() },
                    onCloseSession = { app.musicPlaybackController.clearSession() },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            // Anime Detail OP/ED/OST candidate preview bottom sheet (shell bridge)
            val ostRequest = activeOstPreview
            if (ostRequest != null && app != null) {
                RelatedOstPreviewSheet(
                    rawTitle = ostRequest.first,
                    fallbackAnimeTitle = ostRequest.second,
                    catalogService = app.musicCatalogService,
                    scriptStore = app.lxScriptStore,
                    resolutionPipeline = app.audioResolutionPipeline,
                    oneClickUseCase = app.oneClickRecommendedSourceUseCase,
                    onPlayCandidate = { selected, _ ->
                        app.musicPlaybackController.playSingleInsert(selected)
                    },
                    onPlayNextCandidate = { selected ->
                        app.musicPlaybackController.playNext(selected)
                    },
                    onOpenSources = {
                        navController.navigate("music_sources") { launchSingleTop = true }
                    },
                    onOpenSearchWithQuery = { q ->
                        pendingMusicSearchQuery = q
                        navController.navigate("music_search") { launchSingleTop = true }
                    },
                    onDismiss = { activeOstPreview = null },
                )
            }
        }
    }
}

/**
 * Production route definition for `music_search`, scoping [MusicSearchViewModel] strictly to the
 * `music_search` `NavBackStackEntry` so navigating to `music_player` and popping back retains
 * search query, selected platform, multi-platform results, pagination state, and scroll positions,
 * while popping `music_search` itself clears the ViewModel cleanly.
 */
internal fun NavGraphBuilder.musicSearchRoute(
    catalogService: io.github.red060324.kirastream.music.catalog.MusicCatalogService?,
    scriptStore: io.github.red060324.kirastream.music.port.LxScriptStore?,
    playlistStore: io.github.red060324.kirastream.music.port.MusicPlaylistStore?,
    offlineManager: io.github.red060324.kirastream.music.offline.MusicOfflineManager?,
    controller: io.github.red060324.kirastream.data.music.MusicPlaybackController?,
    imageLoader: coil3.ImageLoader? = null,
    prefillQuery: () -> String? = { null },
    onConsumePrefillQuery: () -> Unit = {},
    onOpenSources: () -> Unit,
    onBack: () -> Unit,
    resolutionPipeline: io.github.red060324.kirastream.music.provider.AudioResolutionPipeline? = null,
    oneClickUseCase: io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase? = null,
    timings: FeatureTimings? = null,
) {
    composable("music_search") {
        if (catalogService != null && scriptStore != null && playlistStore != null &&
            offlineManager != null && controller != null
        ) {
            val vm: MusicSearchViewModel = viewModel(
                factory = MusicSearchViewModel.factory(catalogService, timings),
            )
            val content: @Composable () -> Unit = {
                MusicSearchScreen(
                    catalogService = catalogService,
                    scriptStore = scriptStore,
                    playlistStore = playlistStore,
                    offlineManager = offlineManager,
                    controller = controller,
                    prefillQuery = prefillQuery(),
                    onConsumePrefillQuery = onConsumePrefillQuery,
                    onOpenSources = onOpenSources,
                    onBack = onBack,
                    resolutionPipeline = resolutionPipeline,
                    oneClickUseCase = oneClickUseCase,
                    viewModel = vm,
                )
            }
            if (imageLoader != null) {
                CompositionLocalProvider(LocalDomainImageLoader provides imageLoader) {
                    content()
                }
            } else {
                content()
            }
        }
    }
}
