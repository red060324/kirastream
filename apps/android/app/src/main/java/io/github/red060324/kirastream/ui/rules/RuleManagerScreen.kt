package io.github.red060324.kirastream.ui.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.rule.KazumiRuleCatalogParser
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
import io.github.red060324.kirastream.data.rule.RuleCatalogItem
import io.github.red060324.kirastream.data.rule.RuleInstallStatus
import kotlinx.coroutines.launch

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
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()

    var repoUrlInput by remember {
        mutableStateOf(
            settingsStore.getRuleRepoUrl().ifBlank { RecommendedKazumiRules.DEFAULT_REPO_URL },
        )
    }
    var filterQuery by remember { mutableStateOf("") }
    var catalogItems by remember { mutableStateOf<List<RuleCatalogItem>>(emptyList()) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    val filteredCatalog = remember(catalogItems, filterQuery) {
        val q = filterQuery.trim().lowercase()
        if (q.isEmpty()) catalogItems else catalogItems.filter { it.name.lowercase().contains(q) }
    }

    val updatableItems = remember(catalogItems, installedRules) {
        catalogItems.filter { KazumiRuleCatalogParser.computeStatus(it, installedRules) == RuleInstallStatus.UPDATE }
    }

    val recommendedMissingItems = remember(catalogItems, installedRules) {
        val recommendedNames = RecommendedKazumiRules.defaultSelectedNames(catalogItems)
        catalogItems.filter {
            it.name in recommendedNames &&
                KazumiRuleCatalogParser.computeStatus(it, installedRules) == RuleInstallStatus.INSTALL
        }
    }

    fun loadCatalog(url: String, mirror: Boolean, saveUrl: Boolean) {
        val validationErr = KazumiRuleCatalogParser.validateRepoUrl(url)
        if (validationErr != null) {
            statusMsg = validationErr
            return
        }
        val indexCandidates = KazumiRuleCatalogParser.resolveIndexCandidateUrls(url, useMirror = mirror)
        if (saveUrl) settingsStore.setRuleRepoUrl(url)
        statusMsg = if (mirror) "正在通过多镜像容灾拉取规则仓库目录..." else "正在拉取规则仓库目录..."
        scope.launch {
            ruleEngine.fetchRawTextWithFallback(indexCandidates)
                .onSuccess { raw ->
                    val parsedIndex = KazumiRuleCatalogParser.parseIndex(raw)
                    if (parsedIndex.isNotEmpty()) {
                        catalogItems = RecommendedKazumiRules.sortCatalogWithRecommendedFirst(parsedIndex)
                        statusMsg = "已加载 ${parsedIndex.size} 条可选规则，推荐主力源已置顶"
                    } else {
                        val directCount = ruleStore.importFromRaw(raw)
                        statusMsg = if (directCount > 0) {
                            "检测到完整规则 JSON，已直接导入 $directCount 条规则"
                        } else {
                            "未识别到有效的 index.json 目录或 Kazumi 规则"
                        }
                    }
                }
                .onFailure { err ->
                    statusMsg = "拉取失败：${err.message}"
                }
        }
    }

    // Auto-load rule repository catalog on screen open (Kazumi-style)
    LaunchedEffect(Unit) {
        val initialUrl = settingsStore.getRuleRepoUrl().ifBlank { RecommendedKazumiRules.DEFAULT_REPO_URL }
        if (KazumiRuleCatalogParser.validateRepoUrl(initialUrl) == null) {
            loadCatalog(initialUrl, mirror = settingsStore.isRuleRepoMirrorEnabled(), saveUrl = false)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("规则管理 (Kazumi 兼容)") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Kazumi-style Remote Rule Repository Browser (index.json + mirror toggle)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                            text = "规则仓库商店 (index.json)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "填入任意 Kazumi 格式规则仓库地址（默认指向你的 kirastream-rules 自有仓库），开启镜像后自动多线路容灾拉取。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = repoUrlInput,
                        onValueChange = { repoUrlInput = it; statusMsg = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("规则仓库 URL (https://.../index.json)") },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "规则仓库镜像加速",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "自动为 GitHub Raw 地址启用镜像代理",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.ruleRepoMirrorEnabled,
                            onCheckedChange = { enabled ->
                                settingsStore.setRuleRepoMirrorEnabled(enabled)
                                loadCatalog(repoUrlInput, mirror = enabled, saveUrl = true)
                            },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = repoUrlInput.trim() == RecommendedKazumiRules.DEFAULT_REPO_URL,
                            onClick = {
                                repoUrlInput = RecommendedKazumiRules.DEFAULT_REPO_URL
                                loadCatalog(
                                    RecommendedKazumiRules.DEFAULT_REPO_URL,
                                    mirror = settings.ruleRepoMirrorEnabled,
                                    saveUrl = true,
                                )
                            },
                            label = { Text("KiraStream 自有仓库") },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                loadCatalog(
                                    repoUrlInput,
                                    mirror = settings.ruleRepoMirrorEnabled,
                                    saveUrl = true,
                                )
                            },
                        ) {
                            Text("加载目录")
                        }
                        if (recommendedMissingItems.isNotEmpty()) {
                            Button(
                                onClick = {
                                    statusMsg = "正在下载并安装 ${recommendedMissingItems.size} 条推荐主力规则..."
                                    scope.launch {
                                        var okCount = 0
                                        recommendedMissingItems.forEach { item ->
                                            val fileCandidates = KazumiRuleCatalogParser.resolveRuleFileCandidateUrls(
                                                repoUrl = repoUrlInput,
                                                ruleName = item.name,
                                                useMirror = settings.ruleRepoMirrorEnabled,
                                            )
                                            ruleEngine.fetchRawTextWithFallback(fileCandidates).onSuccess { raw ->
                                                if (ruleStore.importFromRaw(raw) > 0) okCount++
                                            }
                                        }
                                        statusMsg = "推荐安装完成：成功导入 $okCount / ${recommendedMissingItems.size} 条规则"
                                    }
                                },
                            ) {
                                Text("装推荐 (${recommendedMissingItems.size})")
                            }
                        } else if (updatableItems.isNotEmpty()) {
                            Button(
                                onClick = {
                                    statusMsg = "正在批量更新 ${updatableItems.size} 条规则..."
                                    scope.launch {
                                        var okCount = 0
                                        updatableItems.forEach { item ->
                                            val fileCandidates = KazumiRuleCatalogParser.resolveRuleFileCandidateUrls(
                                                repoUrl = repoUrlInput,
                                                ruleName = item.name,
                                                useMirror = settings.ruleRepoMirrorEnabled,
                                            )
                                            ruleEngine.fetchRawTextWithFallback(fileCandidates).onSuccess { raw ->
                                                if (ruleStore.importFromRaw(raw) > 0) okCount++
                                            }
                                        }
                                        statusMsg = "批量更新完成：成功更新 $okCount / ${updatableItems.size} 条规则"
                                    }
                                },
                            ) {
                                Text("全部更新 (${updatableItems.size})")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val clipText = clipboard.getText()?.text.orEmpty()
                                val count = ruleStore.importFromRaw(clipText)
                                statusMsg = if (count > 0) {
                                    "已从剪贴板成功导入 $count 条规则"
                                } else {
                                    "剪贴板未识别到有效 Kazumi JSON / Base64 规则"
                                }
                            },
                        ) {
                            Text("剪贴板导入")
                        }
                    }

                    statusMsg?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    if (catalogItems.isNotEmpty()) {
                        OutlinedTextField(
                            value = filterQuery,
                            onValueChange = { filterQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("筛选仓库规则名称...") },
                        )
                        HorizontalDivider()
                        filteredCatalog.take(40).forEach { item ->
                            val installStatus = KazumiRuleCatalogParser.computeStatus(item, installedRules)
                            val meta = RecommendedKazumiRules.findMeta(item.name)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = buildString {
                                            append("v${item.version}")
                                            if (meta != null) {
                                                append(" · ${meta.badge}")
                                            } else if (item.author.isNotBlank()) {
                                                append(" · ${item.author}")
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (meta != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (meta != null) {
                                        Text(
                                            text = meta.summary,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                when (installStatus) {
                                    RuleInstallStatus.INSTALLED -> {
                                        OutlinedButton(onClick = {}, enabled = false) {
                                            Text("已安装")
                                        }
                                    }
                                    RuleInstallStatus.INSTALL, RuleInstallStatus.UPDATE -> {
                                        Button(
                                            onClick = {
                                                val fileCandidates = KazumiRuleCatalogParser.resolveRuleFileCandidateUrls(
                                                    repoUrl = repoUrlInput,
                                                    ruleName = item.name,
                                                    useMirror = settings.ruleRepoMirrorEnabled,
                                                )
                                                statusMsg = "正在下载规则「${item.name}」..."
                                                scope.launch {
                                                    ruleEngine.fetchRawTextWithFallback(fileCandidates)
                                                        .onSuccess { ruleRaw ->
                                                            val added = ruleStore.importFromRaw(ruleRaw)
                                                            statusMsg = if (added > 0) {
                                                                "已安装规则「${item.name}」v${item.version}"
                                                            } else {
                                                                "规则「${item.name}」JSON 解析失败"
                                                            }
                                                        }
                                                        .onFailure { err ->
                                                            statusMsg = "下载「${item.name}」失败：${err.message}"
                                                        }
                                                }
                                            },
                                        ) {
                                            Text(if (installStatus == RuleInstallStatus.UPDATE) "更新" else "安装")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Installed Local Rules Management
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "已安装规则 (${installedRules.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (installedRules.isNotEmpty()) {
                            OutlinedButton(
                                onClick = {
                                    ruleStore.clearAll()
                                    statusMsg = "已清空全部本地规则"
                                },
                            ) {
                                Text("全部清空")
                            }
                        }
                    }

                    if (installedRules.isEmpty()) {
                        Text(
                            text = "暂无已安装规则。建议精选 4~6 条活跃规则，避免聚合检索变慢。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        installedRules.forEach { rule ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${rule.name} (v${rule.version})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${rule.baseURL} · ${if (rule.useWebview) "WebView 嗅探" else "直链"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        }
    }
}
