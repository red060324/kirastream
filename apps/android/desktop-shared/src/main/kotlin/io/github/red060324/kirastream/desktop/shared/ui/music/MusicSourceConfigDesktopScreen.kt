package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.*
import io.github.red060324.kirastream.music.port.LxUrlNormalizer
import io.github.red060324.kirastream.music.provider.MusicSourceCatalogParser
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal const val MAX_SCRIPT_BYTES = 2 * 1024 * 1024

internal suspend fun readScriptFile(file: Path): String = withContext(Dispatchers.IO) {
    require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
    require(Files.size(file) in 1..MAX_SCRIPT_BYTES.toLong())
    val bytes = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(MAX_SCRIPT_BYTES + 1) }
    require(bytes.isNotEmpty() && bytes.size <= MAX_SCRIPT_BYTES)
    bytes.decodeToString(throwOnInvalidSequence = true)
}

@Composable
internal fun MusicSourceConfigDesktopScreen(app: DesktopAppContainer) {
    val prefs = app.musicPreferences
    val scripts by remember(app) { app.database.lxScriptStore.observeScripts() }.collectAsState(initial = null)
    val actions = LocalMusicActions.current
    val order = remember(scripts, actions.sourceRevision) { prefs.getScriptPriorityOrder() }
    val sorted = remember(scripts, order) {
        scripts.orEmpty().sortedBy { order.indexOf(it.id).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageHeader("音源配置", back = true)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SourcePreferences(app)
            if (scripts?.isEmpty() == true) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Muted("还没有安装音源，Bilibili 可直接使用", Modifier.weight(1f))
                    EnableRecommendedButton()
                }
            }
            ImportSourcePanel(app)
            if (sorted.isNotEmpty()) {
                SectionTitle("已安装音源")
                Muted("先尝试主音源，再按下列顺序尝试备选音源。")
                sorted.forEachIndexed { index, script ->
                    key(script.id) {
                        ScriptCard(app, script, index, sorted.size) { offset ->
                            val target = index + offset
                            if (target in sorted.indices) {
                                val moved = sorted.map { it.id }.toMutableList().apply { add(target, removeAt(index)) }
                                prefs.setScriptPriorityOrder(moved)
                                actions.sourcesChanged()
                            }
                        }
                    }
                }
            }
            RepositoryPanel(app, sorted)
        }
    }
}

@Composable
private fun SourcePreferences(app: DesktopAppContainer) {
    val prefs = app.musicPreferences
    var quality by remember { mutableStateOf(prefs.getPreferredQuality()) }
    var automatic by remember { mutableStateOf(prefs.isAutoFallbackEnabled()) }
    Panel {
        SectionTitle("默认音质")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            AudioQuality.entries.forEach { option ->
                Choice(option.label, quality == option, Modifier.testTag("default_quality_${option.code}")) {
                    quality = option
                    prefs.setPreferredQuality(option)
                    app.audioResolutionPipeline.notifyConfigChanged()
                }
            }
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("自动顺延", fontWeight = FontWeight.SemiBold)
                Muted("主音源失效时尝试其他可用音源")
            }
            Switch(automatic, {
                automatic = it
                prefs.setAutoFallbackEnabled(it)
                app.audioResolutionPipeline.notifyConfigChanged()
            }, Modifier.hand().testTag("auto_fallback"))
        }
    }
}

@Composable
private fun ImportSourcePanel(app: DesktopAppContainer) {
    val actions = LocalMusicActions.current
    val scope = rememberCoroutineScope()
    val picker = app.ports.filePicker
    var mode by remember { mutableStateOf(LxScriptImportKind.HTTPS_URL) }
    var url by remember { mutableStateOf("") }
    var script by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val paste = mode == LxScriptImportKind.TEXT_PASTE
    val file = mode == LxScriptImportKind.LOCAL_FILE
    Panel {
        SectionTitle("导入音源")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (choice in LxScriptImportKind.entries) {
                if (choice == LxScriptImportKind.LOCAL_FILE && picker == null) continue
                val name = when (choice) {
                    LxScriptImportKind.HTTPS_URL -> "HTTPS 链接"
                    LxScriptImportKind.TEXT_PASTE -> "粘贴脚本"
                    LxScriptImportKind.LOCAL_FILE -> "本地文件"
                }
                Choice(name, mode == choice, Modifier.testTag("import_${choice.name}")) { mode = choice; feedback = null }
            }
        }
        if (!file) {
            DesktopInput(if (paste) script else url, if (paste) "粘贴脚本内容" else "HTTPS 脚本地址",
                Modifier.fillMaxWidth().testTag("music_script_input"), singleLine = !paste) {
                if (paste) script = it else url = it
            }
        }
        Muted("仅导入你信任的脚本。文件大小不超过 2 MB。")
        KiraAction(if (file) "选择文件并导入" else "导入并激活", Icons.Rounded.FileOpen,
            Modifier.testTag("music_script_import_button"), primary = true,
            enabled = !importing && (file || (if (paste) script else url).isNotBlank())) {
            val kind = mode
            val raw = if (paste) script else url
            importing = true
            feedback = null
            scope.launch {
                try {
                    val provider = app.lxScriptProvider
                    val record = when (kind) {
                        LxScriptImportKind.LOCAL_FILE -> {
                            val chosen = picker?.pickFile("选择音源文件", listOf("js")) ?: return@launch
                            provider.importFromText(readScriptFile(chosen), importKind = kind)
                        }
                        LxScriptImportKind.HTTPS_URL -> provider.importFromHttpsUrl(LxUrlNormalizer.normalizeScriptHttpsUrl(raw))
                        LxScriptImportKind.TEXT_PASTE -> {
                            require(raw.encodeToByteArray().size <= MAX_SCRIPT_BYTES)
                            provider.importFromText(raw)
                        }
                    }
                    actions.sourcesChanged()
                    feedback = "已导入并激活：${record.metadata.name}"
                    if (kind == LxScriptImportKind.TEXT_PASTE) script = "" else if (kind == LxScriptImportKind.HTTPS_URL) url = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    feedback = "脚本无效，请检查来源、格式或文件大小"
                } finally {
                    importing = false
                }
            }
        }
        feedback?.let { Muted(it, Modifier.testTag("music_script_feedback")) }
    }
}

@Composable
private fun ScriptCard(app: DesktopAppContainer, script: LxScriptRecord, index: Int, size: Int, move: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val provider = app.lxScriptProvider
    val actions = LocalMusicActions.current
    val meta = remember(script, actions.sourceRevision) { app.musicPreferences.getScriptMeta(script.id) }
    val origin = meta?.sourceUrl
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val probes = remember(script) { mutableStateMapOf<String, LxPlatformProbeResult>() }
    fun runAction(change: Boolean = true, action: suspend () -> String) {
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                feedback = action()
                if (change) actions.sourcesChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                feedback = "操作失败，请检查音源或网络"
            } finally {
                busy = false
            }
        }
    }
    if (deleting) ConfirmRemoval("删除音源？", script.metadata.name, { deleting = false }) {
        deleting = false
        runAction(change = false) { app.deleteMusicSource(script.id); "已删除" }
    }
    Panel(Modifier.testTag("script_${script.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(script.metadata.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Muted(listOf(script.metadata.version, script.metadata.author, script.supportedPlatformCodes.joinToString(" / "))
                    .filter(String::isNotBlank).joinToString(" · "))
                if (meta != null) {
                    val label = when (meta.importKind) {
                        LxScriptImportKind.TEXT_PASTE -> "粘贴导入"
                        LxScriptImportKind.LOCAL_FILE -> "文件导入"
                        LxScriptImportKind.HTTPS_URL -> "HTTPS 导入"
                    }
                    Muted(label, Modifier.testTag("script_origin_${script.id}"))
                }
            }
            KiraIconButton(Icons.Rounded.ArrowUpward, "提高优先级", Modifier.testTag("script_up_${script.id}"), index > 0) { move(-1) }
            KiraIconButton(Icons.Rounded.ArrowDownward, "降低优先级", Modifier.testTag("script_down_${script.id}"),
                index < size - 1) { move(1) }
            KiraIconButton(Icons.Rounded.DeleteOutline, "删除音源", Modifier.testTag("script_delete_${script.id}"), !busy) {
                deleting = true
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (script.isActive) Text("主音源", color = colors.primary, fontWeight = FontWeight.SemiBold)
            else KiraAction("设为主音源", modifier = Modifier.testTag("script_activate_${script.id}"), enabled = !busy) {
                runAction { provider.activateScript(script.id); "已激活" }
            }
            if (!origin.isNullOrBlank()) {
                KiraAction("更新", modifier = Modifier.testTag("script_update_${script.id}"), enabled = !busy) {
                    runAction {
                        if (MusicSourceCatalogParser.isDefaultRepo(origin) || MusicSourceCatalogParser.isMirrorProxyUrl(origin)) {
                            val url = RecommendedMusicSources.DEFAULT_REPO_URL
                            val mirror = app.musicPreferences.isSourceRepoMirrorEnabled()
                            val match = provider.fetchSourceCatalog(url, mirror).first { item ->
                                MusicSourceCatalogParser.findMatchedInstalledScript(
                                    item, listOf(script), app.musicPreferences.getAllScriptMeta(),
                                ) != null
                            }
                            provider.installFromCatalogItem(match, url, mirror, activateForNew = false)
                        } else {
                            checkNotNull(provider.updateScriptInPlace(script.id))
                        }
                        "已更新"
                    }
                }
            }
            KiraAction("测活", Icons.Rounded.NetworkCheck, Modifier.testTag("script_probe_${script.id}"), enabled = !busy) {
                runAction(change = false) {
                    probes.clear()
                    provider.probeScript(script.id, app.musicCatalogService) { probes[it.sourceCode] = it }
                    "测活已完成"
                }
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        for (result in probes.values) {
            val name = MusicPlatform.fromCode(result.sourceCode)?.displayName ?: result.sourceCode
            Muted(if (result.reachable) "$name 可用 · ${result.latencyMs} ms" else "$name 暂不可用",
                Modifier.testTag("probe_${result.sourceCode}"))
        }
        feedback?.let { Muted(it) }
    }
}
