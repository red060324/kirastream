package io.github.red060324.kirastream.desktop.shared.ui.music

import androidx.compose.foundation.layout.*
import java.net.URI
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.desktop.shared.container.DesktopAppContainer
import io.github.red060324.kirastream.desktop.shared.ui.theme.*
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.provider.MusicSourceCatalogParser
import io.github.red060324.kirastream.music.provider.MusicSourceInstallStatus
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Validate the raw address before URL normalization can collapse directory traversal.
internal fun desktopRepositoryUrl(address: String): String {
    val raw = MusicSourceCatalogParser.stripMirrorPrefix(address.trim())
    val uri = URI(raw)
    require(uri.rawFragment == null && uri.rawPath.orEmpty().split('/').none { part ->
        part == "." || part == ".." || part.contains("%2e", true) ||
            part.contains("%2f", true) || part.contains("%5c", true)
    }) { "仓库路径无效" }
    return MusicSourceCatalogParser.validateAndNormalizeRepoUrl(address)
}

@Composable
internal fun RepositoryPanel(app: DesktopAppContainer, scripts: List<LxScriptRecord>) {
    val prefs = app.musicPreferences
    val scope = rememberCoroutineScope()
    val actions = LocalMusicActions.current
    val defaultUrl = RecommendedMusicSources.DEFAULT_REPO_URL
    var address by remember { mutableStateOf(prefs.getSourceRepoUrl().ifBlank { defaultUrl }) }
    var useMirror by remember { mutableStateOf(prefs.isSourceRepoMirrorEnabled()) }
    var items by remember { mutableStateOf(emptyList<MusicSourceCatalogItem>()) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableLongStateOf(0L) }
    val busy = pending?.isActive == true
    val meta = remember(scripts, actions.sourceRevision) { prefs.getAllScriptMeta() }

    fun invalidate() {
        generation++
        pending?.cancel()
        pending = null
        items = emptyList()
        feedback = null
    }
    fun request(entry: MusicSourceCatalogItem?) {
        if (busy) return
        val url = runCatching { desktopRepositoryUrl(address) }.getOrNull()
        if (url == null) {
            feedback = "请输入有效的 HTTPS 仓库地址"
            return
        }
        address = url
        val mirror = useMirror
        val ticket = ++generation
        prefs.setSourceRepoUrl(url)
        prefs.setSourceRepoMirrorEnabled(mirror)
        feedback = null
        pending = scope.launch {
            try {
                if (entry == null) {
                    val result = app.lxScriptProvider.fetchSourceCatalog(url, mirror)
                    if (generation != ticket) return@launch
                    items = result
                    feedback = "发现 ${result.size} 个音源"
                } else {
                    val record = app.lxScriptProvider.installFromCatalogItem(entry, url, mirror,
                        activateForNew = scripts.isEmpty())
                    if (generation != ticket) return@launch
                    actions.sourcesChanged()
                    feedback = "已安装 ${record.metadata.name}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == ticket) {
                    feedback = if (entry == null) "仓库检查失败，请检查地址或网络" else "安装失败，请检查来源及 SHA-256 校验值"
                }
            } finally {
                if (generation == ticket) pending = null
            }
        }
    }
    Panel(Modifier.testTag("music_repository")) {
        SectionTitle("推荐仓库")
        Muted("仅在你检查仓库或启用音源时访问。默认仓库和镜像中的脚本必须通过 SHA-256 校验。", lines = 3)
        DesktopInput(address, "HTTPS 仓库地址", Modifier.fillMaxWidth().testTag("repo_input")) {
            invalidate()
            address = it
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KiraAction("检查仓库", Icons.Rounded.Refresh, Modifier.testTag("repo_check"), enabled = !busy) { request(null) }
            TextButton(onClick = {
                invalidate()
                address = defaultUrl
                prefs.setSourceRepoUrl(defaultUrl)
            }, modifier = Modifier.testTag("repo_default").hand()) { Text("恢复默认") }
            Spacer(Modifier.weight(1f))
            Text("使用镜像")
            Switch(useMirror, {
                invalidate()
                useMirror = it
                prefs.setSourceRepoMirrorEnabled(it)
            }, Modifier.hand().testTag("repo_mirror"))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        feedback?.let { Muted(it, Modifier.testTag("repo_feedback")) }
        for (entry in items) {
            val status = MusicSourceCatalogParser.computeStatus(entry, scripts, meta)
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(entry.name, fontWeight = FontWeight.SemiBold)
                    Muted(listOf(entry.version, entry.author, entry.description).filter(String::isNotBlank).joinToString(" · "))
                }
                val label = when (status) {
                    MusicSourceInstallStatus.ADD -> "安装"
                    MusicSourceInstallStatus.UPDATE -> "更新"
                    MusicSourceInstallStatus.INSTALLED -> "已安装"
                }
                KiraAction(label, modifier = Modifier.testTag("repo_entry_${entry.id}"),
                    enabled = !busy && status != MusicSourceInstallStatus.INSTALLED) { request(entry) }
            }
        }
    }
}
