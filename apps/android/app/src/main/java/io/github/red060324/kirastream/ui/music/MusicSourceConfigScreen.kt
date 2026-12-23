package io.github.red060324.kirastream.ui.music

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MusicSourceConfigScreen(
    scriptStore: LxScriptStore,
    scriptProvider: LxScriptProvider,
    preferences: MusicPreferences,
    onBack: () -> Unit,
) {
    val scripts by scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current

    var preferredQuality by remember { mutableStateOf(preferences.getPreferredQuality()) }
    var isImporting by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var urlText by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            feedback = null
            runCatching {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                }
                scriptProvider.importFromText(raw, activate = true)
            }.onSuccess { rec ->
                feedback = "已导入并启用「${rec.metadata.name}」"
            }.onFailure { err ->
                feedback = err.message ?: "脚本校验失败"
            }
            isImporting = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("音乐音源与音质") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp + miniPlayerPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("music_sources_screen"),
        ) {
            item {
                Text("默认播放音质", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AudioQuality.entries.forEach { quality ->
                        FilterChip(
                            selected = preferredQuality == quality,
                            onClick = {
                                preferredQuality = quality
                                preferences.setPreferredQuality(quality)
                            },
                            label = { Text(quality.label) },
                            modifier = Modifier.testTag("music_pref_quality_${quality.code}"),
                        )
                    }
                }
            }

            item {
                Text("导入洛雪 .js 音源", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !isImporting,
                        onClick = { showUrlDialog = true },
                        modifier = Modifier.weight(1f).testTag("music_import_url_btn"),
                    ) {
                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("HTTPS", maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = !isImporting,
                        onClick = { showPasteDialog = true },
                        modifier = Modifier.weight(1f).testTag("music_import_text_btn"),
                    ) {
                        Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("粘贴", maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = !isImporting,
                        onClick = { filePickerLauncher.launch(arrayOf("text/*", "application/javascript", "*/*")) },
                        modifier = Modifier.weight(1f).testTag("music_import_file_btn"),
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("文件", maxLines = 1)
                    }
                }
                if (isImporting) {
                    Row(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在沙盒校验脚本...", style = MaterialTheme.typography.bodySmall)
                    }
                }
                feedback?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp).testTag("music_import_feedback"),
                    )
                }
            }

            item {
                Text("已安装音源 (${scripts.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }

            if (scripts.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "尚未导入音源脚本",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(scripts, key = { it.id }) { script ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = if (script.isActive) 3.dp else 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch { scriptProvider.activateScript(script.id) }
                            }
                            .testTag("music_script_card_${script.id}"),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = script.metadata.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (script.metadata.version.isNotBlank()) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "v${script.metadata.version}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    val platformsText = script.supportedSources
                                        .mapNotNull { MusicPlatform.fromCode(it.sourceCode)?.displayName }
                                        .joinToString(" · ")
                                    if (platformsText.isNotEmpty()) {
                                        Text(
                                            text = platformsText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (script.isActive) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "已启用",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { scope.launch { scriptProvider.deleteScript(script.id) } },
                                    modifier = Modifier.testTag("music_script_delete_${script.id}"),
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "删除脚本", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("粘贴洛雪 .js 脚本") },
            text = {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it },
                    minLines = 5,
                    maxLines = 8,
                    placeholder = { Text("粘贴完整脚本内容") },
                    modifier = Modifier.fillMaxWidth().testTag("music_paste_script_input"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = pasteText.isNotBlank() && !isImporting,
                    onClick = {
                        val raw = pasteText
                        showPasteDialog = false
                        pasteText = ""
                        scope.launch {
                            isImporting = true
                            feedback = null
                            runCatching { scriptProvider.importFromText(raw, activate = true) }
                                .onSuccess { feedback = "已导入并启用「${it.metadata.name}」" }
                                .onFailure { feedback = it.message ?: "脚本校验失败" }
                            isImporting = false
                        }
                    },
                ) { Text("校验并导入") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteDialog = false }) { Text("取消") }
            },
        )
    }

    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("HTTPS 链接导入") },
            text = {
                OutlinedTextField(
                    value = urlText,
                    onValueChange = { urlText = it },
                    singleLine = true,
                    placeholder = { Text("https://example.com/source.js") },
                    modifier = Modifier.fillMaxWidth().testTag("music_url_script_input"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = urlText.isNotBlank() && !isImporting,
                    onClick = {
                        val link = urlText.trim()
                        showUrlDialog = false
                        urlText = ""
                        scope.launch {
                            isImporting = true
                            feedback = null
                            runCatching { scriptProvider.importFromHttpsUrl(link, activate = true) }
                                .onSuccess { feedback = "已导入并启用「${it.metadata.name}」" }
                                .onFailure { feedback = it.message ?: "链接导入失败" }
                            isImporting = false
                        }
                    },
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("取消") }
            },
        )
    }
}
