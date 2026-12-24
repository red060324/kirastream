package io.github.red060324.kirastream.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.local.FavoriteStatus
import io.github.red060324.kirastream.domain.model.AnimeDetail
import io.github.red060324.kirastream.domain.model.CatalogFormatters
import io.github.red060324.kirastream.ui.designsystem.KiraBackdropHeader
import io.github.red060324.kirastream.ui.theme.KiraAmber
import kotlin.math.roundToInt

/**
 * Kazumi-inspired lightweight anime detail header:
 * Large title + large poster (preserving PosterSession shared transition & zoom)
 * + right metadata column (air date / 5-star rating & votes / Bangumi Ranked hidden when rank <= 0)
 * + capsule Follow button + active quick actions (Find Similar with AI / Copy Title).
 */
@Composable
fun DetailHeader(
    detailData: AnimeDetail,
    posterUrl: String,
    topPadding: Dp,
    currentFavoriteStatus: FavoriteStatus?,
    detailPoster: @Composable (String) -> Unit,
    onOpenFavoritePicker: () -> Unit,
    onFindSimilarWithAi: () -> Unit,
    onCopyTitle: () -> Unit,
    onTitleBlockHeightChanged: (Int) -> Unit = {},
) {
    KiraBackdropHeader(coverUrl = posterUrl) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = topPadding + 8.dp,
                    start = 16.dp,
                    end = 16.dp,
                    bottom = 12.dp,
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { onTitleBlockHeightChanged(it.height) },
            ) {
                Text(
                    text = detailData.anime.displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detailData.anime.title.isNotBlank() &&
                    detailData.anime.title != detailData.anime.displayTitle
                ) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = detailData.anime.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                detailPoster(detailData.anime.displayTitle)
                Spacer(modifier = Modifier.width(16.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (detailData.anime.airDate.isNotBlank()) {
                        val epSuffix = if (detailData.episodes.isNotEmpty()) " · 共 ${detailData.episodes.size} 话" else ""
                        Text(
                            text = "放送开始：${detailData.anime.airDate}$epSuffix",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // 5-star visual rating + score + vote count
                    val score = detailData.anime.rating
                    val filledStars = ((score / 2.0).roundToInt()).coerceIn(0, 5)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (i in 1..5) {
                            Icon(
                                imageVector = if (i <= filledStars) Icons.Default.Star else Icons.Outlined.StarOutline,
                                contentDescription = null,
                                tint = KiraAmber,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = CatalogFormatters.formatRating(score),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = KiraAmber,
                        )
                        if (detailData.anime.ratingCount > 0) {
                            Text(
                                text = "(${detailData.anime.ratingCount}人)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // Bangumi Ranked badge — hidden when rank <= 0
                    if (detailData.anime.rank > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.testTag("detail_rank_badge"),
                        ) {
                            Text(
                                text = "Bangumi Ranked #${detailData.anime.rank}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Capsule Follow button + compact Find Similar / Copy actions
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (currentFavoriteStatus != null) {
                            FilledTonalButton(
                                onClick = onOpenFavoritePicker,
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(currentFavoriteStatus.label, style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            Button(
                                onClick = onOpenFavoritePicker,
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.FavoriteBorder, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("追番", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onFindSimilarWithAi,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("detail_find_similar_btn"),
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("找相似番", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = onCopyTitle,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("detail_copy_title_btn"),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("复制番名", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
