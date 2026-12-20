@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package io.github.red060324.kirastream.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import io.github.red060324.kirastream.ui.designsystem.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.remote.WatchPartyClient
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.calendar.CalendarScreen
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
import io.github.red060324.kirastream.ui.calendar.TimelineSortMode
import io.github.red060324.kirastream.ui.designsystem.KiraOtaUpdateDialog
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.favorites.FavoritesScreen
import io.github.red060324.kirastream.ui.history.HistoryScreen
import io.github.red060324.kirastream.ui.onboarding.RuleOnboardingScreen
import io.github.red060324.kirastream.ui.player.PlayerScreen
import io.github.red060324.kirastream.ui.popular.PopularScreen
import io.github.red060324.kirastream.ui.popular.PopularViewModel
import io.github.red060324.kirastream.ui.rules.RuleManagerScreen
import io.github.red060324.kirastream.ui.search.SearchMode
import io.github.red060324.kirastream.ui.search.SearchScreen
import io.github.red060324.kirastream.ui.search.SearchViewModel
import io.github.red060324.kirastream.ui.settings.SettingsDetailSubScreen
import io.github.red060324.kirastream.ui.settings.SettingsScreen
import io.github.red060324.kirastream.ui.settings.SettingsSubRoute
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
    val scope = rememberCoroutineScope()

    var joinRoomError by remember { mutableStateOf<String?>(null) }
    var pendingAiSearchPrompt by remember { mutableStateOf<String?>(null) }

    val startDestination = remember {
        if (!settingsStore.isOnboardingCompleted() && ruleStore.getRules().isEmpty()) {
            "onboarding"
        } else {
            "popular"
        }
    }

    // Silent OTA update check on startup so users get a 1-tap upgrade prompt whenever a new release ships
    LaunchedEffect(apiBaseUrl) {
        appUpdater.checkForUpdates(apiBaseUrl, silentIfUpToDate = true)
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

    val showBottomBar = currentRoute == "popular" ||
        currentRoute == "calendar" ||
        currentRoute == "favorites" ||
        currentRoute == "settings"

    val launchPlayback: (PlaybackLaunchPayload) -> Unit = { payload ->
        val sessionId = PlaybackSessionStore.put(payload)
        navController.navigate("player/$sessionId")
    }

    fun selectTopLevelTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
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

    // Keep the host stationary. An outgoing tab must keep its own insets
    // until disposal, even after the destination has hidden the bottom bar.
    val density = LocalDensity.current
    var barHeight by remember(density) { mutableStateOf(0.dp) }
    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(modifier = Modifier.onSizeChanged {
                    barHeight = with(density) { it.height.toDp() }
                }) {
                    NavigationBarItem(
                        selected = currentRoute == "popular",
                        onClick = { selectTopLevelTab("popular") },
                        icon = {
                            Icon(
                                if (currentRoute == "popular") Icons.Filled.Home else Icons.Outlined.Home,
                                contentDescription = "推荐",
                            )
                        },
                        label = { Text("推荐") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "calendar",
                        onClick = { selectTopLevelTab("calendar") },
                        icon = {
                            Icon(
                                if (currentRoute == "calendar") Icons.Filled.CalendarMonth else Icons.Outlined.CalendarMonth,
                                contentDescription = "时间表",
                            )
                        },
                        label = { Text("时间表") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "favorites",
                        onClick = { selectTopLevelTab("favorites") },
                        icon = {
                            Icon(
                                if (currentRoute == "favorites") Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = "追番",
                            )
                        },
                        label = { Text("追番") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "settings",
                        onClick = { selectTopLevelTab("settings") },
                        icon = {
                            Icon(
                                if (currentRoute == "settings") Icons.Filled.Person else Icons.Outlined.Person,
                                contentDescription = "我的",
                            )
                        },
                        label = { Text("我的") },
                    )
                }
            }
        },
    ) { innerPadding ->
        val tabModifier = Modifier
            .windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(bottom = maxOf(barHeight, innerPadding.calculateBottomPadding()))
        val posters = remember { PosterSession() }
        fun openDetail(id: Long) {
            val source = posters.take(id)
            navController.navigate("detail/$id")
            // Bind before composition: two taps may enqueue two distinct entries.
            navController.currentBackStackEntry?.savedStateHandle?.set("posterSource", source)
        }
        androidx.compose.animation.SharedTransitionLayout {
        val motion = this
        CompositionLocalProvider(LocalPosters provides posters) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
        ) {
            composable("onboarding") {
                RuleOnboardingScreen(
                    settingsStore = settingsStore,
                    ruleStore = ruleStore,
                    ruleEngine = ruleEngine,
                    onCompleted = {
                        navController.navigate("popular") {
                            popUpTo("onboarding") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onOpenRuleManager = {
                        navController.navigate("popular") {
                            popUpTo("onboarding") { inclusive = true }
                            launchSingleTop = true
                        }
                        navController.navigate("rules") { launchSingleTop = true }
                    },
                )
            }
            composable("popular") {
                val vm: PopularViewModel = viewModel(factory = PopularViewModel.factory(catalogRepository))
                CompositionLocalProvider(LocalMotion provides (motion to this)) {
                Box(tabModifier) {
                    PopularScreen(
                        viewModel = vm,
                        installedRulesCount = installedRules.size,
                        recentHistory = historyRecords,
                        onOpenOnboarding = { navController.navigate("onboarding") { launchSingleTop = true } },
                        onOpenKeywordSearch = { navController.navigate("search/keyword") { launchSingleTop = true } },
                        onOpenAiSearch = { navController.navigate("search/ai") { launchSingleTop = true } },
                        onAnimeClick = { bgmId -> openDetail(bgmId) },
                    )
                }
                }
            }
            composable("calendar") {
                val vm: CalendarViewModel = viewModel(
                    factory = CalendarViewModel.factory(
                        repository = catalogRepository,
                        initialSortMode = TimelineSortMode.fromKey(settings.timelineSortMode),
                        onPersistSortMode = { mode -> settingsStore.setTimelineSortMode(mode.key) },
                    ),
                )
                CompositionLocalProvider(LocalMotion provides (motion to this)) {
                Box(tabModifier) {
                    CalendarScreen(
                        viewModel = vm,
                        onJoinWatchParty = { code -> joinWatchPartyByCode(code) },
                        joinRoomError = joinRoomError,
                        onDismissJoinRoomError = { joinRoomError = null },
                        onAnimeClick = { bgmId -> openDetail(bgmId) },
                    )
                }
                }
            }
            composable(
                route = "search/{mode}",
                arguments = listOf(navArgument("mode") { type = NavType.StringType }),
            ) { entry ->
                val rawMode = entry.arguments?.getString("mode").orEmpty()
                val startMode = if (rawMode == "keyword") SearchMode.KEYWORD else SearchMode.AI_SEMANTIC
                val vm: SearchViewModel = viewModel(
                    factory = SearchViewModel.factory(catalogRepository, aiRepository),
                )
                CompositionLocalProvider(LocalMotion provides (motion to this)) {
                SearchScreen(
                    viewModel = vm,
                    initialMode = startMode,
                    prefillAiPrompt = pendingAiSearchPrompt,
                    onConsumePrefillPrompt = { pendingAiSearchPrompt = null },
                    onBack = { navController.popBackStack() },
                    onAnimeClick = { bgmId -> openDetail(bgmId) },
                )
                }
            }
            composable("favorites") {
                CompositionLocalProvider(LocalMotion provides (motion to this)) {
                Box(tabModifier) {
                    FavoritesScreen(
                        libraryStore = libraryStore,
                        onOpenAnime = { bgmId -> openDetail(bgmId) },
                    )
                }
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
            composable("settings") {
                Box(tabModifier) {
                    SettingsScreen(
                        settingsStore = settingsStore,
                        ruleStore = ruleStore,
                        libraryStore = libraryStore,
                        appUpdater = appUpdater,
                        onOpenRuleManager = { navController.navigate("rules") { launchSingleTop = true } },
                        onOpenHistory = { navController.navigate("history") { launchSingleTop = true } },
                        onOpenSubSettings = { sub ->
                            navController.navigate("settings_sub/${sub.routeKey}") { launchSingleTop = true }
                        },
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
                    subRoute = sub,
                    settingsStore = settingsStore,
                    catalogTtlCache = catalogTtlCache,
                    ruleEngine = ruleEngine,
                    appUpdater = appUpdater,
                    onApiBaseUrlChanged = onApiBaseUrlChanged,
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
                    seed = entry.savedStateHandle.get<PosterSeed>("posterSource")?.takeIf { it.id == bgmId },
                    viewModel = vm,
                    ruleStore = ruleStore,
                    ruleEngine = ruleEngine,
                    libraryStore = libraryStore,
                    onBack = { navController.popBackStack() },
                    onLaunchPlayback = { payload -> launchPlayback(payload) },
                    onNavigateToRuleManager = {
                        navController.navigate("rules") { launchSingleTop = true }
                    },
                    onFindSimilarWithAi = { aiPrompt ->
                        pendingAiSearchPrompt = aiPrompt
                        navController.navigate("search/ai") { launchSingleTop = true }
                    },
                )
                }
            }
            composable(
                route = "player/{sessionId}",
                arguments = listOf(
                    navArgument("sessionId") { type = NavType.StringType },
                ),
            ) { entry ->
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                val payload = remember(sessionId) { PlaybackSessionStore.get(sessionId) ?: PlaybackLaunchPayload() }
                PlayerScreen(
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
    }
}
