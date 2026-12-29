package io.github.red060324.kirastream.ui.onboarding

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.rule.*
import io.github.red060324.kirastream.diagnostics.Measurement
import io.github.red060324.kirastream.diagnostics.afterContentDraw
import kotlinx.coroutines.launch


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuleOnboardingScreen(
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    startup: Measurement? = null,
    onCompleted: () -> Unit,
    onOpenRuleManager: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val local by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf(settingsStore.getRuleRepoUrl().ifBlank { RecommendedKazumiRules.DEFAULT_REPO_URL }) }
    var mirror by remember { mutableStateOf(settingsStore.isRuleRepoMirrorEnabled()) }
    var advanced by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<RuleDirectory?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var message by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    val items = source?.items.orEmpty()
    val installed = local.map { it.name }.toSet()
    val available = items.map { it.name }.toSet() - installed
    val chosen = selected.intersect(available)
    fun leave(manual: Boolean = false) {
        generation++
        settingsStore.setOnboardingCompleted(true)
        if (manual) onOpenRuleManager() else onCompleted()
    }
    fun back() {
        generation++
        choosing = false
        busy = false
        source = null
        message = ""
        selected = emptySet()
    }
    androidx.activity.compose.BackHandler(enabled = choosing) { back() }
    fun load() {
        val url = address.trim()
        KazumiRuleCatalogParser.validateRepoUrl(url)?.let { message = it; return }
        val epoch = ++generation
        val useMirror = mirror
        settingsStore.setRuleRepoUrl(url)
        settingsStore.setRuleRepoMirrorEnabled(useMirror)
        choosing = true
        busy = true
        message = "正在读取来源…"
        scope.launch {
            val input = ruleEngine.fetchRawTextWithFallback(KazumiRuleCatalogParser.resolveIndexCandidateUrls(url, useMirror))
            if (epoch != generation) return@launch
            val result = input.mapCatching { directory(it, url, useMirror) }
            val catalog = result.getOrNull()
            source = catalog
            selected = RecommendedKazumiRules.defaultSelectedNames(catalog?.items.orEmpty())
            message = when {
                input.isFailure -> "无法连接仓库，请重试或调整镜像"
                catalog == null -> "目录无效或缺少校验信息，请刷新或更换仓库"
                catalog.items.isEmpty() -> "这个仓库还没有来源"
                else -> ""
            }
            busy = false
        }
    }
    fun install() {
        val catalog = source ?: return
        val before = ruleStore.snapshots.value
        val batch = items.filter { it.name in chosen }
        if (busy || batch.isEmpty()) return
        val epoch = ++generation
        busy = true
        scope.launch {
            val failed = linkedMapOf<String, String>()
            for ((i, item) in batch.withIndex()) {
                if (generation != epoch) return@launch
                message = "正在添加 ${item.name}  ${i + 1}/${batch.size}"
                try {
                    val fresh = catalog.download(ruleEngine, item)
                    if (generation != epoch) return@launch
                    ruleStore.saveDownloaded(fresh, catalog.origin, before, addOnly = true)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (e: Exception) {
                    failed[item.name] = when {
                        io.github.red060324.kirastream.core.isNetworkTimeoutException(e) -> "下载超时，请重试"
                        e is java.io.IOException || e is kotlinx.io.IOException -> "下载失败，请重试"
                        e is android.database.SQLException || e is io.github.red060324.kirastream.core.RuleStorageException -> "保存失败"
                        else -> "内容校验失败或已有同名来源"
                    }
                }
            }
            if (generation != epoch) return@launch
            busy = false
            if (failed.isEmpty()) leave() else {
                selected = failed.keys.toSet()
                message = "已添加 ${batch.size - failed.size} 个，以下来源未添加\n" +
                    failed.entries.joinToString("\n") { "${it.key} · ${it.value}" }
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        key(choosing) {
            val scroll = rememberScrollState()
            LaunchedEffect(busy, message) {
                if (!busy && message.isNotEmpty()) scroll.scrollTo(0)
            }
            Column(Modifier.afterContentDraw(startup).safeDrawingPadding().verticalScroll(scroll).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(if (choosing) "2 / 2" else "1 / 2", color = MaterialTheme.colorScheme.primary)
                Text(if (choosing) "选择来源" else "添加播放来源", style = MaterialTheme.typography.headlineMedium)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.primary)
                if (!choosing) {
                    Text("添加后就能在番剧详情中搜索播放线路。也可以先浏览，稍后在设置中添加。")
                    Button(onClick = { load() }, modifier = Modifier.fillMaxWidth()) { Text("选择来源") }
                    OutlinedButton(onClick = { leave(true) }, modifier = Modifier.fillMaxWidth()) { Text("手动导入") }
                    TextButton(onClick = { advanced = !advanced }) {
                        Text("仓库和镜像 · " + if (address == RecommendedKazumiRules.DEFAULT_REPO_URL) "默认仓库" else "自定义")
                    }
                    if (advanced) {
                        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("仓库地址") })
                        TextButton(onClick = { address = RecommendedKazumiRules.DEFAULT_REPO_URL }) { Text("恢复默认仓库") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("镜像加速", Modifier.weight(1f))
                            Switch(mirror, { mirror = it })
                        }
                    }
                } else {
                    TextButton(onClick = { back() }) { Text("返回调整仓库") }
                    if (!busy && items.isEmpty()) Button(onClick = { load() }) { Text("重新读取") }
                    if (items.isNotEmpty()) {
                        Text("共 ${items.size} 个，已选 ${chosen.size} 个", style = MaterialTheme.typography.titleMedium)
                        Text("按目录顺序预选前 ${minOf(6,items.size)} 个，跳过已安装项，可自行调整。")
                        Row {
                            TextButton(enabled = !busy, onClick = { selected = if (chosen == available) emptySet() else available }) {
                                Text(if (chosen == available) "取消全选" else "全选")
                            }
                            TextButton(enabled = !busy, onClick = { selected = RecommendedKazumiRules.defaultSelectedNames(items) }) { Text("重置预选") }
                        }
                        items.forEach { item ->
                            val name = item.name
                            val enabled = !busy && name in available
                            Row(Modifier.fillMaxWidth().clickable(enabled) {
                                selected = if (name in selected) selected - name else selected + name
                            }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f))
                                if (name in installed) Text("已安装")
                                else Checkbox(name in chosen, null, enabled = enabled)
                            }
                        }
                        Button(enabled = !busy && chosen.isNotEmpty(), onClick = { install() }, modifier = Modifier.fillMaxWidth()) {
                            Text("添加所选 (${chosen.size})")
                        }
                    }
                }
                TextButton(onClick = { leave() }) { Text(if (local.isEmpty()) "先跳过" else "继续浏览") }
            }
        }
    }
}
