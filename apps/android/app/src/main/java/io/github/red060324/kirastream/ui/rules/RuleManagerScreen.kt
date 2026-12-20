package io.github.red060324.kirastream.ui.rules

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
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.platform.LocalClipboardManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuleManagerScreen(
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val snapshot by ruleStore.snapshots.collectAsStateWithLifecycle()
    var address by remember { mutableStateOf(settingsStore.getRuleRepoUrl().ifBlank { RecommendedKazumiRules.DEFAULT_REPO_URL }) }
    var mirror by remember { mutableStateOf(settingsStore.isRuleRepoMirrorEnabled()) }
    var repo by remember { mutableStateOf<RuleDirectory?>(null) }
    var direct by remember { mutableStateOf<List<KazumiRule>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun invalidate() {
        generation++
        repo = null
        direct = emptyList()
        busy = false
        status = "请重新检查当前仓库"
    }
    fun checkRepo() {
        invalidate()
        val epoch = generation
        val url = address.trim()
        val useMirror = mirror
        KazumiRuleCatalogParser.validateRepoUrl(url)?.let { status = it; return }
        settingsStore.setRuleRepoUrl(url)
        settingsStore.setRuleRepoMirrorEnabled(useMirror)
        status = "正在检查…"
        busy = true
        scope.launch {
            val raw = ruleEngine.fetchRawTextWithFallback(KazumiRuleCatalogParser.resolveIndexCandidateUrls(url, useMirror)).getOrNull()
            if (generation != epoch) return@launch
            busy = false
            val checked = raw?.let { runCatching { directory(it, url, useMirror) }.getOrNull() }
            repo = checked
            if (checked == null && raw != null && raw.trimStart().startsWith("{") &&
                sourceId(url) != sourceId(RecommendedKazumiRules.DEFAULT_REPO_URL)) {
                direct = runCatching { KazumiRuleParser.parseMany(raw) }.getOrDefault(emptyList())
            }
            status = when {
                checked != null && checked.items.isEmpty() -> "仓库暂无规则"
                checked != null -> "已检查 ${checked.items.size} 条规则"
                direct.isNotEmpty() -> "这是单份规则，请手动导入"
                raw == null -> "未能检查，仍可使用本地规则"
                else -> "目录不完整或校验失败，请刷新或更换镜像"
            }
        }
    }
    fun manual(incoming: List<KazumiRule>) {
        if (incoming.isEmpty()) { status = "未识别到规则"; return }
        val revision = snapshot.serial
        val changes = incoming.joinToString("\n") { rule ->
            val old = snapshot.row(rule.name)
            "${rule.name}  ${old?.rule?.version ?: "新增"} → ${rule.version}"
        }
        prompt = "手动导入将替换同名配置，可能降版，之后不再批量更新。\n$changes" to {
            status = runCatching { ruleStore.saveManual(incoming, revision, true); "已导入 ${incoming.size} 条" }
                .getOrDefault("导入失败，请检查重名或重试")
        }
    }
    fun applyItems(items: List<RuleCatalogItem>, confirmed: Boolean = false) {
        val source = repo ?: return
        val epoch = generation
        val before = snapshot
        busy = true
        scope.launch {
            val failed = mutableListOf<String>()
            for ((i, item) in items.withIndex()) {
                if (epoch != generation) return@launch
                status = "正在处理 ${item.name}  ${i+1}/${items.size}"
                try {
                    val fresh = source.download(ruleEngine, item)
                    if (epoch != generation) return@launch
                    ruleStore.saveDownloaded(fresh, source.origin, before, confirmed)
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { failed.add(item.name) }
            }
            if (epoch == generation) {
                busy = false
                status = "成功 ${items.size-failed.size} 项" + if (failed.isEmpty()) "" else " · 下载、校验或保存失败，可重试 " + failed.joinToString()
            }
        }
    }
    LaunchedEffect(Unit) { checkRepo() }
    prompt?.let { (message, action) ->
        AlertDialog(onDismissRequest = { prompt = null }, title = { Text("确认操作") },
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { prompt = null; action() }) { Text("确认") } },
            dismissButton = { TextButton(onClick = { prompt = null }) { Text("取消") } })
    }
    val writable = !busy && !ruleStore.readOnly
    val catalog = repo?.items.orEmpty()
    val updates = catalog.filter { item ->
        val old = snapshot.row(item.name)
        old != null && old.origin == repo?.origin && (versionOrder(item.version, old.rule.version) ?: 0) > 0
    }
    val missing = catalog.take(6).filter { snapshot.row(it.name) == null }
    Scaffold(topBar = {
        TopAppBar(title = { Text("规则管理") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        })
    }) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("已安装 · ${snapshot.rows.size}", style = MaterialTheme.typography.titleLarge)
            Text(if (ruleStore.readOnly) "存储异常，仅可读取本地规则" else status, color = MaterialTheme.colorScheme.primary)
            if (updates.isNotEmpty()) Button(enabled = writable, onClick = { applyItems(updates) }) { Text("全部更新 (${updates.size})") }
            if (missing.isNotEmpty()) OutlinedButton(enabled = writable, onClick = { applyItems(missing) }) { Text("补装默认项 (${missing.size})") }
            snapshot.rows.forEach { old ->
                val local = old.rule
                val item = catalog.find { it.name == local.name }
                val order = item?.let { versionOrder(it.version, local.version) }
                val origin = when (old.origin) {
                    "manual" -> "手动导入"
                    "unknown" -> "来源待确认"
                    repo?.origin -> "当前仓库"
                    else -> if (repo == null) "仓库安装" else "其他仓库"
                }
                val info = when {
                    item == null -> if (repo == null) "" else " · 目录未找到"
                    order == null -> " · 无法比较"
                    order < 0 -> " · 目录版本较旧"
                    order == 0 -> " · 版本相同"
                    else -> " → ${item.version}"
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("${local.name}  ${local.version}$info", style = MaterialTheme.typography.titleMedium)
                        Text(origin, style = MaterialTheme.typography.bodySmall)
                        Row {
                            if (item != null && order != null && order > 0) {
                                TextButton(enabled = writable, onClick = {
                                    if (item in updates) applyItems(listOf(item))
                                    else prompt = "用 $address 的 ${item.name} ${item.version} 替换$origin ${local.version}？此后跟随此仓库更新。" to {
                                        applyItems(listOf(item), true)
                                    }
                                }) { Text(if (item in updates) "更新" else "确认来源并更新") }
                            }
                            TextButton(enabled = writable, onClick = {
                                prompt = "移除 ${local.name}？" to {
                                    if (runCatching { ruleStore.removeRule(local.name) }.isFailure) status = "移除失败"
                                }
                            }) { Text("移除") }
                        }
                    }
                }
            }
            if (snapshot.rows.isNotEmpty()) TextButton(enabled = writable, onClick = {
                prompt = "清空全部已安装规则？" to {
                    if (runCatching { ruleStore.clearAll() }.isFailure) status = "清空失败"
                }
            }) { Text("全部清空") }
            HorizontalDivider()
            Text("添加来源", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(address, { address = it; invalidate() }, Modifier.fillMaxWidth(), label = { Text("仓库地址") })
            TextButton(onClick = { address = RecommendedKazumiRules.DEFAULT_REPO_URL; invalidate() }) { Text("使用默认仓库") }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("镜像加速", Modifier.weight(1f))
                Switch(mirror, { mirror = it; invalidate() })
            }
            Button(enabled = !busy, onClick = { checkRepo() }) { Text("检查更新") }
            OutlinedButton(enabled = writable, onClick = {
                manual(runCatching { KazumiRuleParser.parseMany(clipboard.getText()?.text.orEmpty()) }.getOrDefault(emptyList()))
            }) { Text("剪贴板导入") }
            if (direct.isNotEmpty()) Button(enabled = writable, onClick = { manual(direct) }) { Text("导入 ${direct.first().name}") }
            Text(status)
            if (catalog.isNotEmpty()) OutlinedTextField(query, { query = it }, label = { Text("筛选未安装来源") })
            catalog.filter { snapshot.row(it.name) == null && it.name.contains(query.trim(), true) }.forEach { item ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("${item.name}  ${item.version}", Modifier.weight(1f))
                    TextButton(enabled = writable, onClick = { applyItems(listOf(item)) }) { Text("添加") }
                }
            }
        }
    }
}
