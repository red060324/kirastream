package io.github.red060324.kirastream.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.domain.repository.AiRepository
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.domain.repository.DanmakuRepository
import io.github.red060324.kirastream.domain.repository.SyncRepository
import io.github.red060324.kirastream.ui.calendar.CalendarScreen
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.history.HistoryScreen
import io.github.red060324.kirastream.ui.onboarding.RuleOnboardingScreen
import io.github.red060324.kirastream.ui.player.PlayerScreen
import io.github.red060324.kirastream.ui.rules.RuleManagerScreen
import io.github.red060324.kirastream.ui.search.SearchScreen
import io.github.red060324.kirastream.ui.search.SearchViewModel
import io.github.red060324.kirastream.ui.settings.SettingsScreen

private const val DEMO_STREAM_URL =
    "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"

@Composable
fun KiraNavGraph(
    apiBaseUrl: String,
    catalogRepository: CatalogRepository,
    danmakuRepository: DanmakuRepository,
    syncRepository: SyncRepository,
    aiRepository: AiRepository,
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    onApiBaseUrlChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()

    val startDestination = remember {
        if (!settingsStore.isOnboardingCompleted() && ruleStore.getRules().isEmpty()) {
            "onboarding"
        } else {
            "calendar"
        }
    }

    val showBottomBar = currentRoute == "calendar" ||
        currentRoute == "search" ||
        currentRoute == "history" ||
        currentRoute == "settings"

    val navigateToPlayer: (Long, String, String, String?, String?) -> Unit =
        { epId, url, title, referer, ua ->
            val encodedUrl = Uri.encode(url.ifBlank { DEMO_STREAM_URL })
            val encodedTitle = Uri.encode(title)
            val encodedReferer = Uri.encode(referer.orEmpty())
            val encodedUa = Uri.encode(ua.orEmpty())
            navController.navigate(
                "player?epId=$epId&url=$encodedUrl&title=$encodedTitle&referer=$encodedReferer&ua=$encodedUa",
            )
        }

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == "calendar",
                        onClick = {
                            navController.navigate("calendar") {
                                popUpTo("calendar") { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        icon = { Icon(Icons.Default.CalendarMonth, contentDescription = "每日放送") },
                        label = { Text("每日放送") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "search",
                        onClick = {
                            navController.navigate("search") { launchSingleTop = true }
                        },
                        icon = { Icon(Icons.Default.Search, contentDescription = "搜索") },
                        label = { Text("搜索") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "history",
                        onClick = {
                            navController.navigate("history") { launchSingleTop = true }
                        },
                        icon = { Icon(Icons.Default.History, contentDescription = "历史") },
                        label = { Text("历史") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "settings",
                        onClick = {
                            navController.navigate("settings") { launchSingleTop = true }
                        },
                        icon = { Icon(Icons.Default.Person, contentDescription = "我的") },
                        label = { Text("我的") },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable("onboarding") {
                RuleOnboardingScreen(
                    settingsStore = settingsStore,
                    ruleStore = ruleStore,
                    ruleEngine = ruleEngine,
                    onCompleted = {
                        navController.navigate("calendar") {
                            popUpTo("onboarding") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onOpenRuleManager = {
                        navController.navigate("calendar") {
                            popUpTo("onboarding") { inclusive = true }
                            launchSingleTop = true
                        }
                        navController.navigate("rules") { launchSingleTop = true }
                    },
                )
            }
            composable("calendar") {
                val vm: CalendarViewModel = viewModel(factory = CalendarViewModel.factory(catalogRepository))
                CalendarScreen(
                    viewModel = vm,
                    installedRulesCount = installedRules.size,
                    onOpenOnboarding = { navController.navigate("onboarding") { launchSingleTop = true } },
                    onAnimeClick = { bgmId -> navController.navigate("detail/$bgmId") },
                )
            }
            composable("search") {
                val vm: SearchViewModel = viewModel(
                    factory = SearchViewModel.factory(catalogRepository, aiRepository),
                )
                SearchScreen(
                    viewModel = vm,
                    onAnimeClick = { bgmId -> navController.navigate("detail/$bgmId") },
                )
            }
            composable("history") {
                HistoryScreen(
                    profileId = settings.profileId,
                    syncRepository = syncRepository,
                    onOpenAnime = { bgmId -> navController.navigate("detail/$bgmId") },
                )
            }
            composable("settings") {
                SettingsScreen(
                    settingsStore = settingsStore,
                    ruleStore = ruleStore,
                    onOpenRuleManager = { navController.navigate("rules") { launchSingleTop = true } },
                    onApiBaseUrlChanged = onApiBaseUrlChanged,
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
                DetailScreen(
                    viewModel = vm,
                    ruleStore = ruleStore,
                    ruleEngine = ruleEngine,
                    adBlockerEnabled = settings.adBlockerEnabled,
                    onBack = { navController.popBackStack() },
                    onPlayStream = { epId, url, title, referer, ua ->
                        navigateToPlayer(epId, url, title, referer, ua)
                    },
                    onNavigateToRuleManager = {
                        navController.navigate("rules") { launchSingleTop = true }
                    },
                )
            }
            composable(
                route = "player?epId={epId}&url={url}&title={title}&referer={referer}&ua={ua}",
                arguments = listOf(
                    navArgument("epId") { type = NavType.LongType; defaultValue = 1L },
                    navArgument("url") { type = NavType.StringType; defaultValue = DEMO_STREAM_URL },
                    navArgument("title") { type = NavType.StringType; defaultValue = "KiraStream 播放" },
                    navArgument("referer") { type = NavType.StringType; defaultValue = "" },
                    navArgument("ua") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val epId = entry.arguments?.getLong("epId") ?: 1L
                val url = entry.arguments?.getString("url") ?: DEMO_STREAM_URL
                val title = entry.arguments?.getString("title") ?: "KiraStream 播放"
                val referer = entry.arguments?.getString("referer")?.ifBlank { null }
                val ua = entry.arguments?.getString("ua")?.ifBlank { null }
                PlayerScreen(
                    episodeId = epId,
                    streamUrl = url,
                    title = title,
                    refererHeader = referer,
                    userAgentHeader = ua,
                    defaultPlaybackSpeed = settings.defaultPlaybackSpeed,
                    danmakuOpacity = settings.danmakuOpacity,
                    apiBaseUrl = apiBaseUrl,
                    profileId = settings.profileId,
                    danmakuRepository = danmakuRepository,
                    syncRepository = syncRepository,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
