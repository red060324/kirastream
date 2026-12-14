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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import io.github.red060324.kirastream.data.rule.RuleCatalogItem
import io.github.red060324.kirastream.data.rule.RuleInstallStatus
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted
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

    var repoUrlInput by remember { mutableStateOf(settingsStore.getRuleRepoUrl()) }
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

    fun loadCatalog(url: String, saveUrl: Boolean) {
        val validationErr = KazumiRuleCatalogParser.validateRepoUrl(url)
        if (validationErr != null) {
            statusMsg = validationErr
            return
        }
        val indexUrl = KazumiRuleCatalogParser.resolveIndexUrl(url)
        if (saveUrl) settingsStore.setRuleRepoUrl(url)
        statusMsg = "正在拉取规则仓库目录..."
        scope.launch {
            ruleEngine.fetchRawText(indexUrl)
                .onSuccess { raw ->
                    val parsedIndex = KazumiRuleCatalogParser.parseIndex(raw)
                    if (parsedIndex.isNotEmpty()) {
                        catalogItems = parsedIndex
                        statusMsg = "已加载 ${parsedIndex.size} 条可选规则，按需点击「安装」即可"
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

    // Auto-load persisted rule repository catalog on screen open (Kazumi-style)
    LaunchedEffect(Unit) {
        val saved = settingsStore.getRuleRepoUrl()
        if (saved.isNotBlank() && KazumiRuleCatalogParser.validateRepoUrl(saved) == null) {
            loadCatalog(saved, saveUrl = false)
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
            // 1. Kazumi-style Remote Rule Repository Browser (index.json)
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
                            text = "规则仓库浏览 (index.json)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "填入任意 Kazumi 格式规则仓库地址（支持目录 URL 或 index.json 直链），加载后可直接点选安装或更新。",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    OutlinedTextField(
                        value = repoUrlInput,
                        onValueChange = { repoUrlInput = it; statusMsg = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("规则仓库 URL (https://.../index.json)") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { loadCatalog(repoUrlInput, saveUrl = true) }) {
                            Text("加载仓库目录")
                        }
                        if (updatableItems.isNotEmpty()) {
                            Button(
                                onClick = {
                                    statusMsg = "正在批量更新 ${updatableItems.size} 条规则..."
                                    scope.launch {
                                        var okCount = 0
                                        updatableItems.forEach { item ->
                                            val fileUrl = KazumiRuleCatalogParser.resolveRuleFileUrl(repoUrlInput, item.name)
                                            ruleEngine.fetchRawText(fileUrl).onSuccess { raw ->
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
                                        text = "v${item.version}" +
                                            if (item.author.isNotBlank()) " · ${item.author}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = KiraTextMuted,
                                    )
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
                                                val fileUrl = KazumiRuleCatalogParser.resolveRuleFileUrl(
                                                    repoUrlInput,
                                                    item.name,
                                                )
                                                statusMsg = "正在下载规则「${item.name}」..."
                                                scope.launch {
                                                    ruleEngine.fetchRawText(fileUrl)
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
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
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
                            color = KiraTextMuted,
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
        }
    }
}
