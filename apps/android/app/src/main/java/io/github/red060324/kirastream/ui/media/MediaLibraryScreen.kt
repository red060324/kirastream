package io.github.red060324.kirastream.ui.media

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.media.M3uParser
import io.github.red060324.kirastream.data.media.MediaPlaylistItem
import io.github.red060324.kirastream.data.media.MediaSourceResolver
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted
import kotlinx.coroutines.launch

@Composable
fun MediaLibraryScreen(
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    onPlayCustomSource: (uri: String, title: String, authHeader: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()

    var ruleUrlInput by remember { mutableStateOf("") }
    var ruleStatus by remember { mutableStateOf<String?>(null) }

    var webDavUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var subscriptionUrl by remember { mutableStateOf("") }
    var subscriptionStatus by remember { mutableStateOf<String?>(null) }
    var playlistItems by remember {
        mutableStateOf<List<MediaPlaylistItem>>(M3uParser.parse(M3uParser.DEFAULT_CC_PLAYLIST))
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onPlayCustomSource(uri.toString(), "本地视频播放", null)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(
                text = "规则引擎与私有片库",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "兼容 Kazumi 标准 JSON/XPath 规则 + WebView 媒体流嗅探 + M3U / WebDAV / 本地视频",
                style = MaterialTheme.typography.bodySmall,
                color = KiraTextMuted,
            )
        }

        // Kazumi-compatible Rule Engine Management Card
        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.Extension, contentDescription = null)
                    Text(
                        text = "Kazumi 规则引擎 (${installedRules.size} 条已启用)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = "导入规则后，点开「每日放送」或「搜索」里的任意番剧，即可自动按规则搜源、切换多线路并嗅探 .m3u8/.mp4 硬解播放。",
                    style = MaterialTheme.typography.bodySmall,
                    color = KiraTextMuted,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val clipText = clipboard.getText()?.text.orEmpty()
                            val count = ruleStore.importFromRaw(clipText)
                            ruleStatus = if (count > 0) {
                                "已从剪贴板成功导入 $count 条规则！"
                            } else {
                                "剪贴板中未识别到有效的 Kazumi JSON / Base64 规则"
                            }
                        },
                    ) {
                        Text("从剪贴板导入规则")
                    }
                    if (installedRules.isNotEmpty()) {
                        OutlinedButton(
                            onClick = {
                                ruleStore.clearAll()
                                ruleStatus = "已清空全部本地规则"
                            },
                        ) {
                            Text("清空")
                        }
                    }
                }

                OutlinedTextField(
                    value = ruleUrlInput,
                    onValueChange = { ruleUrlInput = it; ruleStatus = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("或输入规则 JSON 直链 URL 同步 (http/https)") },
                )
                OutlinedButton(
                    onClick = {
                        val url = ruleUrlInput.trim()
                        if (!url.startsWith("http://") && !url.startsWith("https://")) {
                            ruleStatus = "请输入以 http:// 或 https:// 开头的规则 JSON URL"
                            return@OutlinedButton
                        }
                        ruleStatus = "正在拉取远端规则..."
                        scope.launch {
                            ruleEngine.fetchRawText(url)
                                .onSuccess { raw ->
                                    val count = ruleStore.importFromRaw(raw)
                                    ruleStatus = if (count > 0) {
                                        "成功同步 $count 条规则！"
                                    } else {
                                        "拉取成功，但 JSON 格式不符合 Kazumi 规则字段要求"
                                    }
                                }
                                .onFailure { err ->
                                    ruleStatus = "同步失败：${err.message}"
                                }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("从 URL 拉取并导入规则")
                }

                ruleStatus?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                if (installedRules.isNotEmpty()) {
                    HorizontalDivider()
                    installedRules.forEach { rule ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(rule.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    text = "${rule.baseURL} · ${if (rule.useWebview) "WebView 嗅探" else "直链提取"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = KiraTextMuted,
                                )
                            }
                            IconButton(onClick = { ruleStore.removeRule(rule.name) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除规则")
                            }
                        }
                    }
                }
            }
        }

        // Standard M3U Subscription Media Source Card
        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.PlaylistPlay, contentDescription = null)
                    Text("通用 M3U 订阅源（点选即播）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                OutlinedTextField(
                    value = subscriptionUrl,
                    onValueChange = { subscriptionUrl = it; subscriptionStatus = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("输入个人 M3U 订阅链接 (http/https)") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val url = subscriptionUrl.trim()
                            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                                subscriptionStatus = "请输入合法的 http:// 或 https:// M3U 链接"
                                return@Button
                            }
                            subscriptionStatus = "正在拉取并解析 M3U..."
                            scope.launch {
                                ruleEngine.fetchRawText(url)
                                    .onSuccess { raw ->
                                        val items = M3uParser.parse(raw)
                                        if (items.isEmpty()) {
                                            subscriptionStatus = "未解析到有效视频条目"
                                        } else {
                                            playlistItems = items
                                            subscriptionStatus = "已导入 ${items.size} 个播放条目"
                                        }
                                    }.onFailure { err ->
                                        subscriptionStatus = "拉取失败：${err.message}"
                                    }
                            }
                        },
                    ) {
                        Text("导入订阅")
                    }
                    OutlinedButton(
                        onClick = {
                            playlistItems = M3uParser.parse(M3uParser.DEFAULT_CC_PLAYLIST)
                            subscriptionStatus = "已恢复默认 CC 开源演示列表"
                        },
                    ) {
                        Text("重置演示源")
                    }
                }
                subscriptionStatus?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                HorizontalDivider()
                playlistItems.take(20).forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPlayCustomSource(item.url, item.title, null) }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(item.group, style = MaterialTheme.typography.labelSmall, color = KiraTextMuted)
                        }
                        Icon(Icons.Default.PlayArrow, contentDescription = "播放")
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("WebDAV / 直链流播放", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = webDavUrl,
                    onValueChange = { webDavUrl = it; errorMsg = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("视频直链 / WebDAV URL (https:// 或 http://)") },
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("WebDAV 用户名（可选）") },
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("WebDAV 密码（可选）") },
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        val resolved = MediaSourceResolver.resolve(webDavUrl, username, password)
                        if (resolved == null) {
                            errorMsg = "请输入合法的 http://、https:// 或本地文件路径"
                        } else {
                            onPlayCustomSource(
                                resolved.uri,
                                "WebDAV 私有高清流",
                                resolved.headers["Authorization"],
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.CloudQueue, contentDescription = null)
                    Spacer(modifier = Modifier.height(0.dp))
                    Text("  开始 Media3 硬解播放")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("手机本地视频", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "通过 Android SAF 系统文件选择器直接播放本地 MP4 / MKV 视频，无需申请全局存储权限。",
                    style = MaterialTheme.typography.bodySmall,
                    color = KiraTextMuted,
                )
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("video/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text("  选择本地视频文件")
                }
            }
        }
    }
}
