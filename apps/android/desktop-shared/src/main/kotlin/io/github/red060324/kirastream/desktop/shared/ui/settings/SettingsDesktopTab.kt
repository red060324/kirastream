package io.github.red060324.kirastream.desktop.shared.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.core.domain.model.*
import io.github.red060324.kirastream.core.domain.port.ClearCacheResult
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsDesktopTab(app: DesktopAppContainer) {
    val registrations = remember(app) { app.storageManager.registrations() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader("设置")
        AppearancePanel(app.settingsStore)
        ApiPanel(app)
        SectionTitle("存储空间")
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 830.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    registrations.forEach { reg -> StoragePanel(app, reg, Modifier.weight(1f)) }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    registrations.forEach { reg -> StoragePanel(app, reg, Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

@Composable
private fun AppearancePanel(store: DeviceSettingsStore) {
    val settings by store.settingsFlow.collectAsState()
    val palette = DesktopThemePalette.fromKey(settings.themeSeed)
    Panel(Modifier.testTag("settings_appearance")) {
        SectionTitle("外观")
        Row(verticalAlignment = Alignment.CenterVertically) {
            DesktopThemeMode.entries.forEach {
                Choice(it.label, it.key == settings.themeMode, Modifier.testTag("theme_mode_${it.key}")) {
                    store.setThemeMode(it.key)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("深色纯黑", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(10.dp))
            Switch(checked = settings.pureBlackDarkTheme, onCheckedChange = store::setPureBlackDarkTheme,
                modifier = Modifier.testTag("theme_black").hand())
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopThemePalette.entries.forEach { seed ->
                val active = seed == palette
                val border = if (active) Modifier.border(2.dp, colors.onSurface, CircleShape) else Modifier
                Box(Modifier.size(44.dp).testTag("theme_seed_${seed.key}").clip(CircleShape)
                    .semantics { selected = active; contentDescription = seed.label }
                    .action { store.setThemeSeed(seed.key) }.then(border).padding(5.dp).background(seed.swatch, CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (active) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp),
                        if (seed.swatch.luminance() > .179f) Color.Black else Color.White)
                }
            }
            Muted(palette.label, Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ApiPanel(app: DesktopAppContainer) {
    val settings by app.settingsStore.settingsFlow.collectAsState()
    val scope = rememberCoroutineScope()
    var input by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    fun save(reset: Boolean) {
        saving = true
        val value = input
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                if (reset) app.resetApiBaseUrl() else app.reloadContainer(value)
            }
            result.onSuccess {
                input = it
                feedback = if (reset) "已恢复默认地址" else "已保存并热重载 API 地址：$it"
            }.onFailure { feedback = "请输入合法的 HTTP(S) 后端地址" }
            saving = false
        }
    }
    Panel(Modifier.testTag("settings_api_card")) {
        SectionTitle("番剧服务")
        Muted("默认地址  ${app.ports.defaultApiBaseUrl}", Modifier.testTag("settings_api_default"), lines = 4)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DesktopInput(input, "后端 API 地址", Modifier.weight(1f).testTag("settings_api_input")) {
                input = it
                feedback = null
            }
            KiraAction("保存", modifier = Modifier.testTag("settings_api_save_button"), primary = true, enabled = !saving) {
                save(false)
            }
            TextButton(onClick = { save(true) }, enabled = !saving, modifier = Modifier.testTag("settings_api_reset").hand()) {
                Text("恢复默认")
            }
        }
        feedback?.let { Text(it, Modifier.testTag("settings_api_feedback"), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun StoragePanel(app: DesktopAppContainer, registration: StorageDomainRegistration, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val nav = LocalNavigation.current
    val manager = app.storageManager
    val domain = registration.domainId
    val id = domain.value
    var usage by remember(domain) { mutableStateOf(DomainStorageUsage(domain)) }
    var quota by remember(domain) { mutableLongStateOf(registration.defaultStreamLimitBytes) }
    var feedback by remember(domain) { mutableStateOf<String?>(null) }
    var updating by remember(domain) { mutableStateOf(false) }
    suspend fun refresh() {
        quota = manager.getStreamQuotaBytes(domain)
        usage = manager.inspectUsage(domain)
    }
    LaunchedEffect(domain) { refresh() }
    Panel(modifier.testTag("settings_storage_card_$id")) {
        SectionTitle(registration.displayName)
        Muted("受保护的离线文件  ${formatBytes(usage.offlineBytes)} · ${usage.offlineItemCount} 项")
        Muted("封面与目录  ${formatBytes(usage.metaCoverBytes)}")
        Text("在线缓存  ${formatBytes(usage.streamCacheBytes)}", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth()) {
            for (bytes in StreamCacheQuotaPresets.ALL_BYTES) {
                val mb = bytes / (1024 * 1024)
                Choice(if (mb < 1024L) "$mb MB" else "1 GB", bytes == quota,
                    Modifier.testTag("settings_quota_${id}_$mb")) {
                    if (!updating) {
                        updating = true
                        scope.launch {
                            try {
                                manager.updateStreamQuotaBytes(domain, bytes)
                                refresh()
                            } finally {
                                updating = false
                            }
                        }
                    }
                }
            }
        }
        if (!manager.hasOfflineEngine(domain)) {
            Muted("此设备仅支持在线播放与临时缓存管理", Modifier.testTag("settings_storage_no_offline_$id"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            KiraAction("清理临时缓存", modifier = Modifier.testTag("settings_clear_cache_$id"), enabled = !updating) {
                updating = true
                scope.launch {
                    try {
                        feedback = when (val result = manager.clearAllTemporaryCaches(domain)) {
                            is ClearCacheResult.Cleared -> "已释放 ${formatBytes(result.freedBytes)}"
                            is ClearCacheResult.PartialFailure ->
                                "已释放 ${formatBytes(result.freedBytes)}，剩余 ${formatBytes(result.remainingBytes)}"
                        }
                        refresh()
                    } finally {
                        updating = false
                    }
                }
            }
            if (manager.hasOfflineEngine(domain)) {
                TextButton(onClick = nav::openOffline, modifier = Modifier.testTag("settings_manage_offline_$id").hand()) {
                    Text("管理离线")
                }
            }
        }
        feedback?.let { Muted(it, Modifier.testTag("settings_storage_feedback_$id")) }
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    return if (mb < 1024.0) "%.1f MB".format(mb) else "%.2f GB".format(mb / 1024.0)
}
