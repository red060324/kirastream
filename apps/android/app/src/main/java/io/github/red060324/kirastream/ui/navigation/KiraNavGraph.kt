package io.github.red060324.kirastream.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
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
import io.github.red060324.kirastream.ui.media.MediaLibraryScreen
import io.github.red060324.kirastream.ui.player.PlayerScreen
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
    val showBottomBar = currentRoute == "calendar" ||
        currentRoute == "search" ||
        currentRoute == "library" ||
        currentRoute == "settings"

    val navigateToPlayer: (Long, String, String, String?, String?, String?) -> Unit =
        { epId, url, title, auth, referer, ua ->
            val encodedUrl = Uri.encode(url.ifBlank { DEMO_STREAM_URL })
            val encodedTitle = Uri.encode(title)
            val encodedAuth = Uri.encode(auth.orEmpty())
            val encodedReferer = Uri.encode(referer.orEmpty())
            val encodedUa = Uri.encode(ua.orEmpty())
            navController.navigate(
                "player?epId=$epId&url=$encodedUrl&title=$encodedTitle&auth=$encodedAuth&referer=$encodedReferer&ua=$encodedUa",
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
                        selected = currentRoute == "library",
                        onClick = {
                            navController.navigate("library") { launchSingleTop = true }
                        },
                        icon = { Icon(Icons.Default.FolderOpen, contentDescription = "片库与规则") },
                        label = { Text("片库") },
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = {
                            navigateToPlayer(1L, DEMO_STREAM_URL, "Big Buck Bunny (CC 演示流)", null, null, null)
                        },
                        icon = { Icon(Icons.Default.PlayCircle, contentDescription = "演示放映") },
                        label = { Text("放映") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "settings",
                        onClick = {
                            navController.navigate("settings") { launchSingleTop = true }
                        },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "设置") },
                        label = { Text("设置") },
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "calendar",
            modifier = Modifier.padding(innerPadding),
        ) {
            composable("calendar") {
                val vm: CalendarViewModel = viewModel(factory = CalendarViewModel.factory(catalogRepository))
                CalendarScreen(
                    viewModel = vm,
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
            composable("library") {
                MediaLibraryScreen(
                    ruleStore = ruleStore,
                    ruleEngine = ruleEngine,
                    onPlayCustomSource = { uri, title, auth ->
                        navigateToPlayer(1L, uri, title, auth, null, null)
                    },
                )
            }
            composable("settings") {
                SettingsScreen(
                    settingsStore = settingsStore,
                    onApiBaseUrlChanged = onApiBaseUrlChanged,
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
                    onBack = { navController.popBackStack() },
                    onPlayStream = { epId, url, title, referer, ua ->
                        navigateToPlayer(epId, url, title, null, referer, ua)
                    },
                    onNavigateToRuleManager = {
                        navController.navigate("library") { launchSingleTop = true }
                    },
                )
            }
            composable(
                route = "player?epId={epId}&url={url}&title={title}&auth={auth}&referer={referer}&ua={ua}",
                arguments = listOf(
                    navArgument("epId") { type = NavType.LongType; defaultValue = 1L },
                    navArgument("url") { type = NavType.StringType; defaultValue = DEMO_STREAM_URL },
                    navArgument("title") { type = NavType.StringType; defaultValue = "KiraStream 演示放映" },
                    navArgument("auth") { type = NavType.StringType; defaultValue = "" },
                    navArgument("referer") { type = NavType.StringType; defaultValue = "" },
                    navArgument("ua") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val epId = entry.arguments?.getLong("epId") ?: 1L
                val url = entry.arguments?.getString("url") ?: DEMO_STREAM_URL
                val title = entry.arguments?.getString("title") ?: "KiraStream 演示放映"
                val auth = entry.arguments?.getString("auth")?.ifBlank { null }
                val referer = entry.arguments?.getString("referer")?.ifBlank { null }
                val ua = entry.arguments?.getString("ua")?.ifBlank { null }
                PlayerScreen(
                    episodeId = epId,
                    streamUrl = url,
                    title = title,
                    authHeader = auth,
                    refererHeader = referer,
                    userAgentHeader = ua,
                    apiBaseUrl = apiBaseUrl,
                    profileId = settingsStore.getProfileId(),
                    danmakuRepository = danmakuRepository,
                    syncRepository = syncRepository,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
