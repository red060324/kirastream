package io.github.red060324.kirastream.ui.anime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.local.LocalWatchRecord
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.ui.calendar.CalendarScreen
import io.github.red060324.kirastream.ui.calendar.CalendarViewModel
import io.github.red060324.kirastream.ui.designsystem.LocalPosterScope
import io.github.red060324.kirastream.ui.popular.PopularScreen
import io.github.red060324.kirastream.ui.popular.PopularViewModel

enum class AnimeSubTab(val label: String, val posterScope: String) {
    RECOMMEND("推荐", "anime_rec"),
    DAILY_SCHEDULE("每日放送", "anime_cal"),
}

/**
 * Unified Anime top-level tab hosting 「推荐 | 每日放送」+ search icon (opens KEYWORD search by default).
 * Isolates poster transition keys across sub-tabs via [LocalPosterScope] + `key(subTab)` so
 * switching between Recommend and Daily Schedule never triggers cross-page shared-element flying.
 */
@Composable
fun AnimeHubScreen(
    popularViewModel: PopularViewModel,
    calendarViewModel: CalendarViewModel,
    installedRulesCount: Int,
    recentHistory: List<LocalWatchRecord>,
    joinRoomError: String?,
    onDismissJoinRoomError: () -> Unit,
    onJoinWatchParty: (String) -> Unit,
    onOpenOnboarding: () -> Unit,
    onOpenKeywordSearch: () -> Unit,
    onOpenAiSearch: () -> Unit,
    onAnimeClick: (Long) -> Unit,
    modifier: Modifier = Modifier,
    startup: Measurement? = null,
) {
    var activeSubTab by rememberSaveable { mutableStateOf(AnimeSubTab.RECOMMEND) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimeSubTab.entries.forEach { tab ->
                    val selected = activeSubTab == tab
                    TextButton(
                        onClick = { activeSubTab = tab },
                        modifier = Modifier.testTag("anime_subtab_${tab.name.lowercase()}"),
                    ) {
                        Text(
                            text = tab.label,
                            style = if (selected) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            IconButton(
                onClick = onOpenKeywordSearch,
                modifier = Modifier.testTag("anime_search_btn"),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = "搜索番剧")
            }
        }

        key(activeSubTab) {
            CompositionLocalProvider(LocalPosterScope provides activeSubTab.posterScope) {
                when (activeSubTab) {
                    AnimeSubTab.RECOMMEND -> {
                        PopularScreen(
                            viewModel = popularViewModel,
                            startup = startup,
                            installedRulesCount = installedRulesCount,
                            recentHistory = recentHistory,
                            onOpenOnboarding = onOpenOnboarding,
                            onOpenKeywordSearch = onOpenKeywordSearch,
                            onOpenAiSearch = onOpenAiSearch,
                            onAnimeClick = onAnimeClick,
                            showTopSearchRow = false,
                        )
                    }
                    AnimeSubTab.DAILY_SCHEDULE -> {
                        CalendarScreen(
                            viewModel = calendarViewModel,
                            onJoinWatchParty = onJoinWatchParty,
                            joinRoomError = joinRoomError,
                            onDismissJoinRoomError = onDismissJoinRoomError,
                            onAnimeClick = onAnimeClick,
                        )
                    }
                }
            }
        }
    }
}
