package io.github.red060324.kirastream.ui.favorites

import io.github.red060324.kirastream.ui.designsystem.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.local.FavoriteStatus
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.ui.designsystem.KiraAnimeGridCard
import io.github.red060324.kirastream.ui.designsystem.KiraStateView

@Composable
fun FavoritesScreen(
    libraryStore: LocalLibraryStore,
    onOpenAnime: (Long) -> Unit,
    showHeader: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val allFavorites by libraryStore.favoritesFlow.collectAsStateWithLifecycle()
    val history by libraryStore.historyFlow.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableStateOf(FavoriteStatus.WATCHING) }

    val historyByBgm = history.associateBy { it.bgmId }
    val filtered = allFavorites.filter { it.status == selectedTab }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        if (showHeader) {
            Text(
                text = "我的追番",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FavoriteStatus.entries.forEach { status ->
                val count = allFavorites.count { it.status == status }
                FilterChip(
                    selected = selectedTab == status,
                    onClick = { selectedTab = status },
                    label = { Text("${status.label} ($count)") },
                )
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                KiraStateView(
                    icon = Icons.Rounded.FavoriteBorder,
                    title = "暂无「${selectedTab.label}」番剧",
                    subtitle = "在任意番剧详情页点击「追番」按钮即可将喜欢的番剧加入本地追番架",
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(filtered, key = { it.bgmId }) { fav ->
                    val rec = historyByBgm[fav.bgmId]
                    KiraAnimeGridCard(
                            posterId = fav.bgmId,
                        title = fav.title,
                        subtitle = rec?.let { "看到 ${it.episodeTitle}" } ?: fav.originalTitle,
                        coverUrl = fav.coverUrl,
                        rating = fav.rating,
                        badgeText = rec?.episodeTitle,
                        progressFraction = rec?.progressFraction,
                        onClick = { onOpenAnime(fav.bgmId) },
                    )
                }
            }
        }
    }
}
