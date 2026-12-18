package io.github.red060324.kirastream.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.imageLoader
import io.github.red060324.kirastream.BuildConfig
import io.github.red060324.kirastream.data.local.CatalogTtlCache
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.LocalLibraryStore
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.update.AppUpdater
import io.github.red060324.kirastream.data.update.OtaUpdateState
import io.github.red060324.kirastream.ui.designsystem.KiraPreferenceGroupHeader
import io.github.red060324.kirastream.ui.designsystem.KiraPreferenceRow
import io.github.red060324.kirastream.ui.designsystem.KiraSliderPreferenceRow
import io.github.red060324.kirastream.ui.designsystem.KiraSwitchPreferenceRow
import io.github.red060324.kirastream.ui.theme.KiraThemeMode
import io.github.red060324.kirastream.ui.theme.KiraThemePalette
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val RELEASES_URL = "https://github.com/red060324/kirastream/releases"
private val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

enum class SettingsSubRoute(val routeKey: String, val title: String) {
    PLAYER("player", "播放设置"),
    DANMAKU("danmaku", "弹幕设置"),
    APPEARANCE("appearance", "外观设置"),
    STORAGE("storage", "存储管理"),
    NETWORK("network", "高级网络与诊断"),
    ABOUT("about", "关于 KiraStream"),
}

/**
 * Kazumi & Mihon inspired two-tier "我的" personal space hub:
 * 1. Expressive Watch Footprint panel at top (watched anime, watched episodes, favorites)
 * 2. Quick-action pair: Watch History & In-App OTA Update check
 * 3. Clean single-surface Material 3 grouped navigation rows (zero nested outlined card clutter)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    libraryStore: LocalLibraryStore,
    appUpdater: AppUpdater,
    onOpenRuleManager: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSubSettings: (SettingsSubRoute) -> Unit,
) {
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val stats by libraryStore.statsFlow.collectAsStateWithLifecycle()
    val updateState by appUpdater.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = "我的",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        // 1. Expressive Watch Footprint Card (Kazumi _WatchStatsPanel style)
        Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 22.dp, vertical = 18.dp)) {
                    Text(
                        text = "观看足迹",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FootprintStatColumn(
                            value = stats.watchedBangumiCount,
                            label = "看过番剧",
                            modifier = Modifier.weight(1f),
                        )
                        VerticalDivider(
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f),
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(vertical = 4.dp),
                        )
                        FootprintStatColumn(
                            value = stats.watchedEpisodeCount,
                            label = "观看集数",
                            modifier = Modifier.weight(1f),
                        )
                        VerticalDivider(
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f),
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(vertical = 4.dp),
                        )
                        FootprintStatColumn(
                            value = stats.favoriteCount,
                            label = "追番收藏",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 2. Dual Quick Tool Tiles (Kazumi _ToolTile pair: 观看历史 + 检查更新)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QuickToolTile(
                    icon = Icons.Rounded.History,
                    title = "历史记录",
                    caption = if (stats.watchedBangumiCount == 0) "暂无本地记录" else "${stats.watchedBangumiCount} 部观看足迹",
                    onClick = onOpenHistory,
                    modifier = Modifier.weight(1f),
                )
                val updateCaption = when (val st = updateState) {
                    is OtaUpdateState.UpdateAvailable -> "发现新版本 v${st.latestVersion}"
                    is OtaUpdateState.Checking -> "正在检查更新..."
                    else -> "当前 v${BuildConfig.VERSION_NAME}"
                }
                QuickToolTile(
                    icon = Icons.Rounded.SystemUpdate,
                    title = "应用更新",
                    caption = updateCaption,
                    onClick = {
                        scope.launch {
                            appUpdater.checkForUpdates(settings.apiBaseUrl, silentIfUpToDate = false)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            // 3. Single-surface Material 3 grouped settings (no nested outlined cards!)
            KiraPreferenceGroupHeader(title = "内容与偏好")
            KiraPreferenceRow(
                icon = Icons.Rounded.Extension,
                title = "规则设置",
                subtitle = if (installedRules.isEmpty()) "管理番剧来源（尚未安装规则）" else "已安装 ${installedRules.size} 条番剧来源规则",
                onClick = onOpenRuleManager,
            )
            KiraPreferenceRow(
                icon = Icons.Rounded.PlayCircle,
                title = "播放设置",
                subtitle = "默认 ${settings.defaultPlaybackSpeed}x 倍速 · " +
                    (if (settings.autoPlayNext) "自动连播" else "单集停播") +
                    (if (settings.adBlockerEnabled) " · 嗅探加速开启" else ""),
                onClick = { onOpenSubSettings(SettingsSubRoute.PLAYER) },
            )
            KiraPreferenceRow(
                icon = Icons.Rounded.Subtitles,
                title = "弹幕设置",
                subtitle = (if (settings.danmakuEnabled) "默认开启" else "默认关闭") +
                    " · 不透明度 ${(settings.danmakuOpacity * 100).toInt()}%" +
                    (if (settings.spoilerShieldEnabled) " · 防剧透护盾" else ""),
                onClick = { onOpenSubSettings(SettingsSubRoute.DANMAKU) },
            )
            val themeModeLabel = KiraThemeMode.fromKey(settings.themeMode).label
            val themeColorLabel = if (settings.useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "壁纸动态取色"
            } else {
                KiraThemePalette.fromKey(settings.themeSeed).label
            }
            KiraPreferenceRow(
                icon = Icons.Rounded.Palette,
                title = "外观设置",
                subtitle = "$themeModeLabel · $themeColorLabel" +
                    if (settings.pureBlackDarkTheme) " · OLED 纯黑" else "",
                onClick = { onOpenSubSettings(SettingsSubRoute.APPEARANCE) },
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )

            KiraPreferenceGroupHeader(title = "数据与应用")
            KiraPreferenceRow(
                icon = Icons.Rounded.CleaningServices,
                title = "存储管理",
                subtitle = "清理图片与番剧临时缓存（保留本地历史与追番）",
                onClick = { onOpenSubSettings(SettingsSubRoute.STORAGE) },
            )
            KiraPreferenceRow(
                icon = Icons.Rounded.Language,
                title = "高级网络与诊断",
                subtitle = "镜像加速开关、规则请求诊断日志与服务端地址",
                onClick = { onOpenSubSettings(SettingsSubRoute.NETWORK) },
            )
            KiraPreferenceRow(
                icon = Icons.Rounded.Info,
                title = "关于 KiraStream",
                subtitle = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) · 在线检查更新",
                onClick = { onOpenSubSettings(SettingsSubRoute.ABOUT) },
            )

            Spacer(modifier = Modifier.height(28.dp))
        }
}

@Composable
private fun FootprintStatColumn(
    value: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun QuickToolTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    caption: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(22.dp),
        modifier = modifier
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(24.dp),
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsDetailSubScreen(
    subRoute: SettingsSubRoute,
    settingsStore: DeviceSettingsStore,
    catalogTtlCache: CatalogTtlCache,
    ruleEngine: KazumiRuleEngine,
    appUpdater: AppUpdater,
    onApiBaseUrlChanged: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val diagnostics by ruleEngine.diagnosticsFlow.collectAsStateWithLifecycle()
    val updateState by appUpdater.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var apiUrlInput by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    var apiUrlStatus by remember { mutableStateOf<String?>(null) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(catalogTtlCache) {
        cacheBytes = withContext(Dispatchers.IO) {
            catalogTtlCache.prune()
            catalogTtlCache.cacheSizeBytes() + (context.imageLoader.diskCache?.size ?: 0L)
        }
    }
    var cacheClearedHint by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(subRoute.title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        when (subRoute) {
            SettingsSubRoute.PLAYER -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                ) {
                    KiraPreferenceGroupHeader("基础播放")
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text("默认播放倍速", style = MaterialTheme.typography.bodyLarge)
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SPEED_OPTIONS.forEach { spd ->
                                FilterChip(
                                    selected = settings.defaultPlaybackSpeed == spd,
                                    onClick = { settingsStore.setDefaultPlaybackSpeed(spd) },
                                    label = { Text("${spd}x") },
                                )
                            }
                        }
                    }
                    KiraSwitchPreferenceRow(
                        title = "自动连播下一集",
                        subtitle = "当前分集播放结束后自动解析并切换至下一话",
                        checked = settings.autoPlayNext,
                        onCheckedChange = { settingsStore.setAutoPlayNextEnabled(it) },
                    )
                    KiraSwitchPreferenceRow(
                        title = "移动数据省流预取",
                        subtitle = "使用 4G/5G 流量时仅向前预取 25 秒（2 路并发）；关闭后与 Wi-Fi 一致（45 秒 / 3 路并发）",
                        checked = settings.meteredPrefetchSaverEnabled,
                        onCheckedChange = { settingsStore.setMeteredPrefetchSaverEnabled(it) },
                    )
                    KiraPreferenceGroupHeader("流媒体嗅探")
                    KiraSwitchPreferenceRow(
                        title = "嗅探器静态资源与广告拦截",
                        subtitle = "拦截无关图片、字体与追踪脚本，大幅提升 WebView 嗅探 m3u8 速度",
                        checked = settings.adBlockerEnabled,
                        onCheckedChange = { settingsStore.setAdBlockerEnabled(it) },
                    )
                }
            }

            SettingsSubRoute.DANMAKU -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                ) {
                    KiraPreferenceGroupHeader("显示与屏蔽")
                    KiraSwitchPreferenceRow(
                        title = "默认开启弹幕",
                        subtitle = "进入播放器时自动加载并展示实时滚动弹幕",
                        checked = settings.danmakuEnabled,
                        onCheckedChange = { settingsStore.setDanmakuEnabled(it) },
                    )
                    KiraSwitchPreferenceRow(
                        title = "智能防剧透护盾",
                        subtitle = "自动隐藏已被服务端标记为剧透的高危弹幕",
                        checked = settings.spoilerShieldEnabled,
                        onCheckedChange = { settingsStore.setSpoilerShieldEnabled(it) },
                    )
                    KiraPreferenceGroupHeader("可见弹幕来源")
                    KiraSwitchPreferenceRow(
                        title = "BiliBili",
                        subtitle = "显示通过弹弹play 聚合的 B 站弹幕",
                        checked = settings.danmakuSourceBilibili,
                        onCheckedChange = { settingsStore.setDanmakuSourceBilibili(it) },
                    )
                    KiraSwitchPreferenceRow(
                        title = "巴哈姆特 (Gamer)",
                        subtitle = "显示通过弹弹play 聚合的巴哈姆特动画疯弹幕",
                        checked = settings.danmakuSourceGamer,
                        onCheckedChange = { settingsStore.setDanmakuSourceGamer(it) },
                    )
                    KiraSwitchPreferenceRow(
                        title = "弹弹play",
                        subtitle = "显示弹弹play 官方社区弹幕池",
                        checked = settings.danmakuSourceDandan,
                        onCheckedChange = { settingsStore.setDanmakuSourceDandan(it) },
                    )
                    KiraSwitchPreferenceRow(
                        title = "KiraStream 社区",
                        subtitle = "显示 KiraStream 自有实时弹幕",
                        checked = settings.danmakuSourceKirastream,
                        onCheckedChange = { settingsStore.setDanmakuSourceKirastream(it) },
                    )
                    KiraSliderPreferenceRow(
                        title = "弹幕不透明度",
                        valueLabel = "${(settings.danmakuOpacity * 100).toInt()}%",
                        value = settings.danmakuOpacity,
                        valueRange = 0.3f..1.0f,
                        onValueChange = { settingsStore.setDanmakuOpacity(it) },
                    )
                }
            }

            SettingsSubRoute.APPEARANCE -> {
                val activeMode = KiraThemeMode.fromKey(settings.themeMode)
                val activePalette = KiraThemePalette.fromKey(settings.themeSeed)
                val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                ) {
                    // Live mini theme preview card
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "实时预览",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(999.dp),
                                ) {
                                    Text(
                                        text = "${activeMode.label} · ${if (settings.useDynamicColor && supportsDynamic) "动态配色" else activePalette.label}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Palette,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "孤独摇滚！",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = "1080P 高清 · 实时弹幕 · 晴空清爽体验",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = RoundedCornerShape(999.dp),
                                    ) {
                                        Text(
                                            text = "追番",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    KiraPreferenceGroupHeader("主题模式")
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        KiraThemeMode.entries.forEachIndexed { idx, mode ->
                            SegmentedButton(
                                selected = activeMode == mode,
                                onClick = { settingsStore.setThemeMode(mode.key) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = idx,
                                    count = KiraThemeMode.entries.size,
                                ),
                            ) {
                                Text(mode.label)
                            }
                        }
                    }

                    KiraPreferenceGroupHeader("配色方案")
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                            .alpha(if (settings.useDynamicColor && supportsDynamic) 0.45f else 1f),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        KiraThemePalette.entries.forEach { palette ->
                            val selected = !settings.useDynamicColor && activePalette == palette
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(64.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        if (settings.useDynamicColor) {
                                            settingsStore.setDynamicColorEnabled(false)
                                        }
                                        settingsStore.setThemeSeed(palette.key)
                                    }
                                    .padding(vertical = 4.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(palette.swatch)
                                        .then(
                                            if (selected) {
                                                Modifier.border(
                                                    width = 3.dp,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    shape = CircleShape,
                                                )
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = "已选中",
                                            tint = Color.White,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = palette.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    KiraSwitchPreferenceRow(
                        title = "壁纸动态配色 (Material You)",
                        subtitle = if (supportsDynamic) {
                            "开启后自动提取系统壁纸色调生成全局浅色/深色主题"
                        } else {
                            "需要 Android 12 及以上系统支持"
                        },
                        checked = settings.useDynamicColor && supportsDynamic,
                        onCheckedChange = {
                            if (supportsDynamic) {
                                settingsStore.setDynamicColorEnabled(it)
                            }
                        },
                    )

                    KiraPreferenceGroupHeader("深色显示增强")
                    KiraSwitchPreferenceRow(
                        title = "OLED 纯黑背景",
                        subtitle = "仅在深色模式下生效，将深色背景进一步压至 #000000 纯黑更省电",
                        checked = settings.pureBlackDarkTheme,
                        onCheckedChange = { settingsStore.setPureBlackDarkTheme(it) },
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }

            SettingsSubRoute.STORAGE -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                ) {
                    KiraPreferenceGroupHeader("临时缓存")
                    val kb = cacheBytes / 1024
                    KiraPreferenceRow(
                        title = "清理番剧目录与图片缓存",
                        subtitle = "目录及图片磁盘缓存约 ${kb} KB · 清理不会影响本地观看历史、追番收藏和已安装规则",
                        showChevron = false,
                        trailing = {
                            OutlinedButton(
                                onClick = {
                                    context.imageLoader.memoryCache?.clear()
                                    scope.launch {
                                        cacheBytes = withContext(Dispatchers.IO) {
                                            catalogTtlCache.clear()
                                            context.imageLoader.diskCache?.clear()
                                            catalogTtlCache.cacheSizeBytes() + (context.imageLoader.diskCache?.size ?: 0L)
                                        }
                                    }
                                    cacheClearedHint = "已清理临时缓存，本地观看记录与追番完好保留"
                                },
                            ) {
                                Text("立即清理")
                            }
                        },
                    )
                    cacheClearedHint?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            SettingsSubRoute.NETWORK -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    item {
                        KiraPreferenceGroupHeader("本次运行的性能记录")
                        val timings by io.github.red060324.kirastream.data.remote.LoadTimings.lines.collectAsStateWithLifecycle()
                        var expandedTiming by remember { mutableStateOf(false) }
                        TextButton(onClick = { expandedTiming = !expandedTiming }) {
                            Text(if (expandedTiming) "收起" else "查看最近请求")
                        }
                        if (expandedTiming) Text(timings.joinToString("\n"), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        val seeks by io.github.red060324.kirastream.ui.player.PlaybackTrace.records.collectAsStateWithLifecycle()
                        if (seeks.isNotEmpty()) {
                            KiraPreferenceGroupHeader("本次跳播记录")
                            Text(seeks.joinToString("\n"), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                        KiraPreferenceGroupHeader("访问加速")
                        KiraSwitchPreferenceRow(
                            title = "规则仓库与安装包镜像加速",
                            subtitle = "国内网络建议保持开启，自动通过多镜像拉取规则索引与应用更新包",
                            checked = settings.ruleRepoMirrorEnabled,
                            onCheckedChange = { settingsStore.setRuleRepoMirrorEnabled(it) },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                        KiraPreferenceGroupHeader("高级服务端配置（非调试无需修改）")
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = apiUrlInput,
                                onValueChange = { apiUrlInput = it },
                                singleLine = true,
                                label = { Text("云端服务地址 (实时弹幕 / 一起看 / 百炼 AI)") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val saved = settingsStore.setApiBaseUrl(apiUrlInput)
                                        if (saved != null) {
                                            apiUrlInput = saved
                                            onApiBaseUrlChanged()
                                            apiUrlStatus = "已保存并生效：$saved"
                                        } else {
                                            apiUrlStatus = "地址格式无效，需以 http:// 或 https:// 开头"
                                        }
                                    },
                                ) {
                                    Text("保存")
                                }
                                OutlinedButton(
                                    onClick = {
                                        val reset = settingsStore.resetApiBaseUrl()
                                        apiUrlInput = reset
                                        onApiBaseUrlChanged()
                                        apiUrlStatus = "已恢复默认地址：$reset"
                                    },
                                ) {
                                    Text("恢复默认")
                                }
                            }
                            apiUrlStatus?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "最近规则请求诊断日志 (${diagnostics.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Row {
                                if (diagnostics.isNotEmpty()) {
                                    TextButton(
                                        onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            val txt = diagnostics.joinToString("\n\n") {
                                                "[${it.time}] ${it.ruleName} ${it.stage} -> HTTP ${it.statusCode} (${it.durationMs}ms)\n${it.url}\n${it.outcome}"
                                            }
                                            cm?.setPrimaryClip(ClipData.newPlainText("KiraStream 诊断", txt))
                                        },
                                    ) { Text("复制") }
                                    TextButton(onClick = { ruleEngine.clearDiagnostics() }) { Text("清空") }
                                }
                            }
                        }
                    }

                    if (diagnostics.isEmpty()) {
                        item {
                            Text(
                                text = "暂无规则请求记录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        items(diagnostics) { log ->
                            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                                Text(
                                    text = "[${log.time}] ${log.ruleName} · ${log.stage} (${log.durationMs}ms)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "HTTP ${log.statusCode} · ${log.outcome}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (log.statusCode in 200..299 && !log.outcome.startsWith("0 条")) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                                Text(
                                    text = "${log.method} ${log.url}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }
                }
            }

            SettingsSubRoute.ABOUT -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState()),
                ) {
                    KiraPreferenceGroupHeader("版本与更新")
                    KiraPreferenceRow(
                        icon = Icons.Rounded.Info,
                        title = "当前版本",
                        subtitle = "KiraStream v${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})",
                        showChevron = false,
                    )
                    KiraPreferenceRow(
                        icon = Icons.Rounded.SystemUpdate,
                        title = "应用内检查并下载更新",
                        subtitle = when (updateState) {
                            is OtaUpdateState.Checking -> "正在连接服务器检查最新版本..."
                            is OtaUpdateState.UpdateAvailable -> "发现新版本 v${(updateState as OtaUpdateState.UpdateAvailable).latestVersion}，点击立即更新"
                            else -> "支持国内镜像加速下载并在应用内直接覆盖安装"
                        },
                        onClick = {
                            scope.launch {
                                appUpdater.checkForUpdates(settings.apiBaseUrl, silentIfUpToDate = false)
                            }
                        },
                    )
                    KiraPreferenceRow(
                        icon = Icons.Rounded.BugReport,
                        title = "GitHub 开源主页与历史发行版",
                        subtitle = RELEASES_URL,
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)))
                            }
                        },
                    )
                    KiraPreferenceRow(
                        icon = Icons.Rounded.Subtitles,
                        title = "弹幕数据支持：弹弹play 开放弹幕网络",
                        subtitle = "https://www.dandanplay.com/",
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.dandanplay.com/")))
                            }
                        },
                    )
                }
            }
        }
    }
}
