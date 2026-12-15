package io.github.red060324.kirastream.ui.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.rule.KazumiRuleCatalogParser
import io.github.red060324.kirastream.data.rule.KazumiRuleEngine
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.data.rule.RecommendedKazumiRules
import io.github.red060324.kirastream.data.rule.RuleCatalogItem
import kotlinx.coroutines.launch

/**
 * Kazumi-aligned 2-step onboarding wizard (without disclaimer):
 * Step 1: Rule repository & mirror acceleration setup (modeled after Kazumi's mirror_settings_step)
 * Step 2: Live remote `index.json` catalog fetch with curated recommended picks & batch install
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuleOnboardingScreen(
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    ruleEngine: KazumiRuleEngine,
    onCompleted: () -> Unit,
    onOpenRuleManager: () -> Unit,
) {
    val scope = rememberCoroutineScope()

    var currentStep by remember { mutableIntStateOf(1) }
    var repoUrlInput by remember {
        mutableStateOf(
            settingsStore.getRuleRepoUrl().ifBlank { RecommendedKazumiRules.DEFAULT_REPO_URL },
        )
    }
    var useMirror by remember { mutableStateOf(settingsStore.isRuleRepoMirrorEnabled()) }
    var validationError by remember { mutableStateOf<String?>(null) }

    var isLoadingCatalog by remember { mutableStateOf(false) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var catalogItems by remember { mutableStateOf<List<RuleCatalogItem>>(emptyList()) }
    var selectedNames by remember { mutableStateOf<Set<String>>(emptySet()) }

    var isInstalling by remember { mutableStateOf(false) }
    var installStatus by remember { mutableStateOf<String?>(null) }

    fun fetchRemoteCatalog(targetRepo: String, mirror: Boolean) {
        val indexCandidates = KazumiRuleCatalogParser.resolveIndexCandidateUrls(targetRepo, useMirror = mirror)
        isLoadingCatalog = true
        catalogError = null
        installStatus = null
        scope.launch {
            ruleEngine.fetchRawTextWithFallback(indexCandidates)
                .onSuccess { raw ->
                    val parsed = KazumiRuleCatalogParser.parseIndex(raw)
                    if (parsed.isEmpty()) {
                        catalogError = "仓库返回内容中未识别到有效的 index.json 规则列表"
                        catalogItems = emptyList()
                    } else {
                        val sorted = RecommendedKazumiRules.sortCatalogWithRecommendedFirst(parsed)
                        catalogItems = sorted
                        selectedNames = RecommendedKazumiRules.defaultSelectedNames(sorted)
                    }
                    isLoadingCatalog = false
                }
                .onFailure { err ->
                    catalogError = "拉取规则目录失败：${err.message}"
                    isLoadingCatalog = false
                }
        }
    }

    LaunchedEffect(currentStep) {
        if (currentStep == 2 && catalogItems.isEmpty() && !isLoadingCatalog) {
            fetchRemoteCatalog(repoUrlInput, useMirror)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("初始化配置 ($currentStep/2)") },
                actions = {
                    TextButton(
                        enabled = !isInstalling,
                        onClick = {
                            settingsStore.setOnboardingCompleted(true)
                            onCompleted()
                        },
                    ) {
                        Text("跳过")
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LinearProgressIndicator(
                progress = { if (currentStep == 1) 0.5f else 1.0f },
                modifier = Modifier.fillMaxWidth(),
            )

            if (currentStep == 1) {
                // Step 1: Mirror & Rule Repository Configuration (Kazumi mirror_settings_step)
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudDownload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "网络镜像与规则仓库",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = "KiraStream 客户端保持纯净，不内置第三方片源。配置兼容 Kazumi 的远程规则仓库（index.json）后，即可按需拉取最新活跃规则。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = repoUrlInput,
                            onValueChange = {
                                repoUrlInput = it
                                validationError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("规则仓库地址 (index.json)") },
                        )
                        validationError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = repoUrlInput.trim() == RecommendedKazumiRules.DEFAULT_REPO_URL,
                                onClick = {
                                    repoUrlInput = RecommendedKazumiRules.DEFAULT_REPO_URL
                                    validationError = null
                                },
                                label = { Text("KiraStream 自有仓库") },
                            )
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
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
                                text = "国内网络建议开启，自动通过镜像代理拉取 GitHub Raw 规则索引与 JSON 文件",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = useMirror,
                            onCheckedChange = { useMirror = it },
                        )
                    }
                }

                Button(
                    onClick = {
                        val err = KazumiRuleCatalogParser.validateRepoUrl(repoUrlInput)
                        if (err != null) {
                            validationError = err
                        } else {
                            settingsStore.setRuleRepoUrl(repoUrlInput)
                            settingsStore.setRuleRepoMirrorEnabled(useMirror)
                            catalogItems = emptyList()
                            currentStep = 2
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("下一步：拉取规则目录")
                }

                OutlinedButton(
                    onClick = {
                        settingsStore.setOnboardingCompleted(true)
                        onOpenRuleManager()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("前往规则管理手动导入")
                }
            } else {
                // Step 2: Live Remote Catalog Selection & Batch Install
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "选择并安装播放规则",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = "已从远程仓库实时拉取目录，推荐主力源已置顶并默认勾选（建议精选 4~6 条，避免聚合检索变慢）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (catalogItems.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = selectedNames == RecommendedKazumiRules.defaultSelectedNames(catalogItems),
                                    onClick = {
                                        selectedNames = RecommendedKazumiRules.defaultSelectedNames(catalogItems)
                                    },
                                    label = { Text("仅选推荐主力") },
                                )
                                FilterChip(
                                    selected = selectedNames.size == catalogItems.size,
                                    onClick = {
                                        selectedNames = catalogItems.map { it.name }.toSet()
                                    },
                                    label = { Text("全选 (${catalogItems.size})") },
                                )
                            }
                        }
                    }
                }

                when {
                    isLoadingCatalog -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator()
                                Text(
                                    text = if (useMirror) "正在通过镜像拉取规则目录..." else "正在拉取规则目录...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    catalogError != null -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = catalogError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { fetchRemoteCatalog(repoUrlInput, useMirror) }) {
                                        Text("重试")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            useMirror = !useMirror
                                            settingsStore.setRuleRepoMirrorEnabled(useMirror)
                                            fetchRemoteCatalog(repoUrlInput, useMirror)
                                        },
                                    ) {
                                        Text(if (useMirror) "关闭镜像重试" else "开启镜像重试")
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        catalogItems.forEach { item ->
                            val checked = item.name in selectedNames
                            val meta = RecommendedKazumiRules.findMeta(item.name)
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isInstalling) {
                                        selectedNames = if (checked) {
                                            selectedNames - item.name
                                        } else {
                                            selectedNames + item.name
                                        }
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Checkbox(
                                        checked = checked,
                                        enabled = !isInstalling,
                                        onCheckedChange = { isChecked ->
                                            selectedNames = if (isChecked) {
                                                selectedNames + item.name
                                            } else {
                                                selectedNames - item.name
                                            }
                                        },
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = item.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = "v${item.version}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (meta != null) {
                                            Text(
                                                text = "${meta.badge} · ${meta.summary}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        } else if (item.author.isNotBlank()) {
                                            Text(
                                                text = "作者：${item.author}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                installStatus?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Button(
                    enabled = !isLoadingCatalog && !isInstalling && selectedNames.isNotEmpty(),
                    onClick = {
                        val targets = catalogItems.filter { it.name in selectedNames }
                        isInstalling = true
                        scope.launch {
                            var okCount = 0
                            targets.forEachIndexed { idx, item ->
                                installStatus = "正在下载并安装 (${idx + 1}/${targets.size})：${item.name}..."
                                val fileCandidates = KazumiRuleCatalogParser.resolveRuleFileCandidateUrls(
                                    repoUrl = repoUrlInput,
                                    ruleName = item.name,
                                    useMirror = useMirror,
                                )
                                ruleEngine.fetchRawTextWithFallback(fileCandidates).onSuccess { raw ->
                                    if (ruleStore.importFromRaw(raw) > 0) okCount++
                                }
                            }
                            isInstalling = false
                            if (okCount > 0) {
                                settingsStore.setOnboardingCompleted(true)
                                onCompleted()
                            } else {
                                installStatus = "安装失败：未能下载有效规则，请尝试切换镜像开关后重试"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (isInstalling) {
                            "正在安装..."
                        } else {
                            "下载并安装所选规则 (${selectedNames.size})"
                        },
                    )
                }

                OutlinedButton(
                    enabled = !isInstalling,
                    onClick = { currentStep = 1 },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("上一步：修改仓库或镜像设置")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
