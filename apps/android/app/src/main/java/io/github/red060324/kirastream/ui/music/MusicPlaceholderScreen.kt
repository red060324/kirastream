package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.ui.designsystem.KiraStateView

enum class MusicSubTab(val label: String) {
    DISCOVER("发现"),
    CHARTS("榜单"),
}

/**
 * M1 lightweight entry shell for the Music tab:
 * - Top bar: 「发现 | 榜单」+ search icon + low-key config gear (zero homescreen tool tiles).
 * - Every interactive control displays clear, non-destructive M2 guidance without dead buttons or fake playback.
 */
@Composable
fun MusicPlaceholderScreen(
    modifier: Modifier = Modifier,
) {
    var activeSubTab by rememberSaveable { mutableStateOf(MusicSubTab.DISCOVER) }
    var guidanceBanner by rememberSaveable { mutableStateOf<String?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MusicSubTab.entries.forEach { tab ->
                    val selected = activeSubTab == tab
                    TextButton(
                        onClick = { activeSubTab = tab },
                        modifier = Modifier.testTag("music_subtab_${tab.name.lowercase()}"),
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        guidanceBanner = "音乐多源搜索将于下一阶段（M2，接入洛雪音源脚本协议）上线，敬请期待。"
                    },
                    modifier = Modifier.testTag("music_search_btn"),
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = "搜索音乐")
                }
                IconButton(
                    onClick = {
                        guidanceBanner = "洛雪自定义音源导入与音质管理将于下一阶段（M2）开放，目前可在「我的 → 存储与离线管理」预设音乐流缓存上限。"
                    },
                    modifier = Modifier.testTag("music_config_gear"),
                ) {
                    Icon(
                        Icons.Rounded.Settings,
                        contentDescription = "音源配置",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Lightweight guidance banner when no music source is configured yet (no homescreen tool tiles)
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("music_guidance_bar"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = guidanceBanner ?: "音乐核心与洛雪音源将在 M2 阶段上线，当前已就绪独立音乐存储与歌单入口。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
                if (guidanceBanner != null) {
                    TextButton(onClick = { guidanceBanner = null }) {
                        Text("收起")
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val title = if (activeSubTab == MusicSubTab.DISCOVER) {
                "音乐发现 · M2 即将上线"
            } else {
                "音乐榜单 · M2 即将上线"
            }
            val subtitle = if (activeSubTab == MusicSubTab.DISCOVER) {
                "后续将支持洛雪五平台曲库发现、外部歌单导入、番剧原声直连试听与全屏沉浸双语歌词。"
            } else {
                "后续将呈现多平台热歌/新歌/动漫原声榜单，并与当前分域离线存储无缝衔接。"
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                KiraStateView(
                    icon = Icons.Rounded.LibraryMusic,
                    title = title,
                    subtitle = subtitle,
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
