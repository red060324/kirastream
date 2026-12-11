package io.github.red060324.kirastream.ui.navigation

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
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
import io.github.red060324.kirastream.domain.repository.CatalogRepository
import io.github.red060324.kirastream.ui.calendar.CalendarScreen
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
import io.github.red060324.kirastream.ui.detail.DetailScreen
import io.github.red060324.kirastream.ui.detail.DetailViewModel
import io.github.red060324.kirastream.ui.player.PlayerScreen
import io.github.red060324.kirastream.ui.search.SearchScreen
import io.github.red060324.kirastream.ui.search.SearchViewModel

private const val DEMO_STREAM_URL =
    "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"

@Composable
fun KiraNavGraph(repository: CatalogRepository) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute == "calendar" || currentRoute == "search"

    val navigateToPlayer: (String, String) -> Unit = { url, title ->
        val encodedUrl = Uri.encode(url.ifBlank { DEMO_STREAM_URL })
        val encodedTitle = Uri.encode(title)
        navController.navigate("player?url=$encodedUrl&title=$encodedTitle")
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
                            navController.navigate("search") {
                                launchSingleTop = true
                            }
                        },
                        icon = { Icon(Icons.Default.Search, contentDescription = "搜索") },
                        label = { Text("搜索发现") },
                    )
                    NavigationBarItem(
                        selected = false,
                        onClick = { navigateToPlayer(DEMO_STREAM_URL, "Big Buck Bunny (CC 演示流)") },
                        icon = { Icon(Icons.Default.PlayCircle, contentDescription = "演示放映") },
                        label = { Text("演示放映") },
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
                val vm: CalendarViewModel = viewModel(factory = CalendarViewModel.factory(repository))
                CalendarScreen(
                    viewModel = vm,
                    onAnimeClick = { bgmId -> navController.navigate("detail/$bgmId") },
                )
            }
            composable("search") {
                val vm: SearchViewModel = viewModel(factory = SearchViewModel.factory(repository))
                SearchScreen(
                    viewModel = vm,
                    onAnimeClick = { bgmId -> navController.navigate("detail/$bgmId") },
                )
            }
            composable(
                route = "detail/{bgmId}",
                arguments = listOf(navArgument("bgmId") { type = NavType.LongType }),
            ) { entry ->
                val bgmId = entry.arguments?.getLong("bgmId") ?: 0L
                val vm: DetailViewModel = viewModel(
                    key = "detail-$bgmId",
                    factory = DetailViewModel.factory(bgmId, repository),
                )
                DetailScreen(
                    viewModel = vm,
                    onBack = { navController.popBackStack() },
                    onPlayStream = navigateToPlayer,
                )
            }
            composable(
                route = "player?url={url}&title={title}",
                arguments = listOf(
                    navArgument("url") { type = NavType.StringType; defaultValue = DEMO_STREAM_URL },
                    navArgument("title") { type = NavType.StringType; defaultValue = "KiraStream 演示放映" },
                ),
            ) { entry ->
                val url = entry.arguments?.getString("url") ?: DEMO_STREAM_URL
                val title = entry.arguments?.getString("title") ?: "KiraStream 演示放映"
                PlayerScreen(
                    streamUrl = url,
                    title = title,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}
