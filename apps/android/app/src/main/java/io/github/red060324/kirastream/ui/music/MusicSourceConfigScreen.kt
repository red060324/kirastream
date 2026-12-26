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
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.music.catalog.MusicCatalogService
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.LxPlatformProbeResult
import io.github.red060324.kirastream.music.domain.LxScriptImportKind
import io.github.red060324.kirastream.music.domain.LxScriptRecord
import io.github.red060324.kirastream.music.domain.MusicDomainException
import io.github.red060324.kirastream.music.domain.MusicError
import io.github.red060324.kirastream.music.domain.MusicPlatform
import io.github.red060324.kirastream.music.domain.MusicSourceCatalogItem
import io.github.red060324.kirastream.music.port.LxScriptStore
import io.github.red060324.kirastream.music.port.LxUrlNormalizer
import io.github.red060324.kirastream.music.port.MusicPreferences
import io.github.red060324.kirastream.music.provider.LxScriptProvider
import io.github.red060324.kirastream.music.provider.MusicHttpGuard
import io.github.red060324.kirastream.music.provider.MusicSourceCatalogParser
import io.github.red060324.kirastream.music.provider.MusicSourceInstallStatus
import io.github.red060324.kirastream.music.provider.OneClickRecommendedSourceUseCase
import io.github.red060324.kirastream.music.provider.RecommendedMusicSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MusicSourceConfigScreen(
    scriptStore: LxScriptStore,
    scriptProvider: LxScriptProvider,
    catalogService: MusicCatalogService,
    preferences: MusicPreferences,
    onBack: () -> Unit,
    oneClickUseCase: OneClickRecommendedSourceUseCase? = null,
    onConfigChanged: () -> Unit = {},
) {
    val scripts by scriptStore.observeScripts().collectAsStateWithLifecycle(initialValue = emptyList())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val miniPlayerPadding = LocalMiniPlayerBottomPadding.current
    val snackbarHostState = remember { SnackbarHostState() }
    val resolvedOneClickUseCase = remember(oneClickUseCase, scriptStore, scriptProvider, preferences) {
        oneClickUseCase ?: OneClickRecommendedSourceUseCase(
            scriptStore = scriptStore,
            scriptProvider = scriptProvider,
            preferences = preferences,
            onConfigChanged = onConfigChanged,
        )
    }

    var preferredQuality by remember { mutableStateOf(preferences.getPreferredQuality()) }
    var autoFallbackEnabled by remember { mutableStateOf(preferences.isAutoFallbackEnabled()) }
    var scriptOrder by remember { mutableStateOf(preferences.getScriptPriorityOrder()) }
    var scriptMetaMap by remember { mutableStateOf(preferences.getAllScriptMeta()) }
    var isImporting by remember { mutableStateOf(false) }
    var isOneClickEnabling by remember { mutableStateOf(false) }
    var snackbarIsError by remember { mutableStateOf(false) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var urlText by remember { mutableStateOf("") }
    var pendingDeleteScript by remember { mutableStateOf<LxScriptRecord?>(null) }

    var updatingScriptIds by remember { mutableStateOf(emptySet<String>()) }
    var probingScript by remember(scripts) { mutableStateOf<LxScriptRecord?>(null) }
    var probeResults by remember(scripts) { mutableStateOf<Map<String, List<LxPlatformProbeResult>>>(emptyMap()) }

    // Recommended source repository state (manual check only; never auto-fetches on open)
    var repoAddress by remember {
        mutableStateOf(preferences.getSourceRepoUrl().ifBlank { RecommendedMusicSources.DEFAULT_REPO_URL })
    }
    var repoMirror by remember { mutableStateOf(preferences.isSourceRepoMirrorEnabled()) }
    var repoGeneration by remember { mutableIntStateOf(0) }
    var isCheckingRepo by remember { mutableStateOf(false) }
    var repoStatusText by remember { mutableStateOf("点击「检查仓库」加载推荐音源列表") }
    var repoStatusIsError by remember { mutableStateOf(false) }
    var catalogItems by remember { mutableStateOf<List<MusicSourceCatalogItem>>(emptyList()) }
    var installingCatalogIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(scripts) {
        scriptMetaMap = preferences.getAllScriptMeta()
        scriptOrder = preferences.getScriptPriorityOrder()
    }

    val orderedScripts = remember(scripts, scriptOrder) {
        if (scriptOrder.isEmpty()) return@remember scripts
        val byId = scripts.associateBy { it.id }
        val result = mutableListOf<LxScriptRecord>()
        val seen = hashSetOf<String>()
        for (id in scriptOrder) {
            val rec = byId[id]
            if (rec != null && seen.add(rec.id)) result += rec
        }
        for (rec in scripts) {
            if (seen.add(rec.id)) result += rec
        }
        result
    }

    fun moveScript(scriptId: String, delta: Int) {
        val ids = orderedScripts.map { it.id }.toMutableList()
        val idx = ids.indexOf(scriptId)
        val target = idx + delta
        if (idx < 0 || target !in ids.indices) return
        val item = ids.removeAt(idx)
        ids.add(target, item)
        preferences.setScriptPriorityOrder(ids)
        scriptOrder = ids
        onConfigChanged()
    }

    fun showNotice(message: String, isError: Boolean = false) {
        val safeMessage = MusicHttpGuard.redactSecrets(message).ifBlank { if (isError) "操作失败" else "操作完成" }
        scope.launch {
            snackbarIsError = isError
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = safeMessage,
                duration = SnackbarDuration.Short,
            )
        }
    }

    LaunchedEffect(scripts, probingScript) {
        val script = probingScript ?: return@LaunchedEffect
        val unsupported = MusicPlatform.entries.filterNot { script.supportsPlatform(it.code) }
            .map { LxPlatformProbeResult(it.code, false, errorSummary = "未支持") }
        probeResults = probeResults + (script.id to unsupported)
        try {
            scriptProvider.probeScript(script.id, catalogService) { item ->
                if (probingScript == script) {
                    probeResults = probeResults + (script.id to (probeResults[script.id].orEmpty() + item))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            showNotice("测活失败", isError = true)
        } finally {
            if (probingScript == script) probingScript = null
        }
    }

    fun invalidateRepo() {
        repoGeneration += 1
        catalogItems = emptyList()
        isCheckingRepo = false
        repoStatusIsError = false
        repoStatusText = "请点击「检查仓库」刷新列表"
    }

    fun checkRepo() {
        val rawUrl = repoAddress.trim()
        val validatedUrl = try {
            MusicSourceCatalogParser.validateAndNormalizeRepoUrl(rawUrl)
        } catch (e: Throwable) {
            repoStatusIsError = true
            repoStatusText = MusicHttpGuard.redactSecrets(e.message).ifBlank { "音源仓库地址无效" }
            showNotice(repoStatusText, isError = true)
            return
        }
        val useMirror = repoMirror
        preferences.setSourceRepoUrl(validatedUrl)
        preferences.setSourceRepoMirrorEnabled(useMirror)

        val epoch = ++repoGeneration
        catalogItems = emptyList()
        isCheckingRepo = true
        repoStatusIsError = false
        repoStatusText = "正在检查仓库…"

        scope.launch {
            try {
                val items = scriptProvider.fetchSourceCatalog(validatedUrl, useMirror)
                if (repoGeneration != epoch) return@launch
                catalogItems = items
                repoStatusIsError = false
                repoStatusText = if (items.isEmpty()) {
                    "该仓库暂无推荐音源"
                } else {
                    "已发现 ${items.size} 个推荐音源"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MusicDomainException) {
                if (repoGeneration != epoch) return@launch
                val err = e.error
                val isNotFound = err is MusicError.NetworkFailure && err.httpStatus == 404
                repoStatusIsError = !isNotFound
                repoStatusText = when {
                    isNotFound && MusicSourceCatalogParser.isDefaultRepo(validatedUrl) ->
                        "默认仓库暂未发布音源清单，可填入自定义仓库地址或使用上方手动导入"
                    isNotFound ->
                        "未找到音源清单 (HTTP 404)，请确认仓库地址或使用上方手动导入"
                    err is MusicError.SecurityViolation || err is MusicError.ScriptInvalid ->
                        MusicHttpGuard.redactSecrets(err.userMessage)
                    else ->
                        "检查仓库失败，可重试或开启镜像加速"
                }
            } catch (_: Throwable) {
                if (repoGeneration != epoch) return@launch
                repoStatusIsError = true
                repoStatusText = "检查仓库失败，可重试或开启镜像加速"
            } finally {
                if (repoGeneration == epoch) {
                    isCheckingRepo = false
                }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            try {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                }
                val rec = scriptProvider.importFromText(
                    rawScript = raw,
                    activate = true,
                    importKind = LxScriptImportKind.LOCAL_FILE,
                )
                scriptMetaMap = preferences.getAllScriptMeta()
                showNotice("已导入并启用「${rec.metadata.name}」")
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                showNotice(err.message ?: "脚本校验失败", isError = true)
            } finally {
                isImporting = false
            }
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
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = miniPlayerPadding),
            ) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.inverseSurface
                    },
                    contentColor = if (snackbarIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.inverseOnSurface
                    },
                )
            }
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
            item(key = "quality_section") {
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

            item(key = "manual_import_section") {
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
                        Text("正在沙盒校验脚本…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            item(key = "installed_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已安装音源 (${scripts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "自动顺延（含跨平台）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.testTag("music_auto_fallback_desc"),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(
                        checked = autoFallbackEnabled,
                        onCheckedChange = { enabled ->
                            autoFallbackEnabled = enabled
                            preferences.setAutoFallbackEnabled(enabled)
                            onConfigChanged()
                        },
                        modifier = Modifier.testTag("music_auto_fallback_switch"),
                    )
                }
            }

            if (orderedScripts.isEmpty()) {
                item(key = "installed_empty") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "尚未导入音源脚本",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                enabled = !isOneClickEnabling && !isImporting,
                                onClick = {
                                    scope.launch {
                                        isOneClickEnabling = true
                                        try {
                                            val outcome = resolvedOneClickUseCase.execute(
                                                explicitRepoUrl = repoAddress,
                                                explicitUseMirror = repoMirror,
                                            )
                                            scriptMetaMap = preferences.getAllScriptMeta()
                                            scriptOrder = preferences.getScriptPriorityOrder()
                                            if (outcome.hasFailures) {
                                                showNotice(
                                                    "已安装 ${outcome.installedCount} 个音源，${outcome.failures.size} 个失败",
                                                    isError = true,
                                                )
                                            } else {
                                                showNotice("已一键启用 ${outcome.installedCount} 个推荐音源")
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (err: Throwable) {
                                            showNotice(
                                                MusicHttpGuard.redactSecrets(err.message).ifBlank { "一键启用失败，可开启镜像或手动导入" },
                                                isError = true,
                                            )
                                        } finally {
                                            isOneClickEnabling = false
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("music_sources_one_click_enable_btn"),
                            ) {
                                if (isOneClickEnabling) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("正在安装推荐音源…")
                                } else {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("一键启用推荐音源")
                                }
                            }
                        }
                    }
                }
            } else {
                items(orderedScripts.size, key = { orderedScripts[it].id }) { orderIdx ->
                    val script = orderedScripts[orderIdx]
                    val meta = scriptMetaMap[script.id]
                    val isUpdating = script.id in updatingScriptIds
                    val isProbing = script == probingScript
                    val cardBusy = isUpdating || isProbing
                    val canOnlineUpdate = meta?.importKind == LxScriptImportKind.HTTPS_URL && !meta.sourceUrl.isNullOrBlank()
                    val cardProbeResults = probeResults[script.id]

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = if (script.isActive) 3.dp else 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isUpdating) {
                                scope.launch {
                                    scriptProvider.activateScript(script.id)
                                    onConfigChanged()
                                }
                            }
                            .testTag("music_script_card_${script.id}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Row 1: Name + Version + Active badge
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = script.metadata.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (script.metadata.version.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        val cleanVer = script.metadata.version.removePrefix("v").removePrefix("V")
                                        Text(
                                            text = "v$cleanVer",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (orderedScripts.size > 1) {
                                    IconButton(
                                        enabled = !cardBusy && orderIdx > 0,
                                        onClick = { moveScript(script.id, -1) },
                                        modifier = Modifier
                                            .size(28.dp)
                                            .testTag("music_script_move_up_${script.id}"),
                                    ) {
                                        Icon(
                                            Icons.Rounded.ArrowUpward,
                                            contentDescription = "上移优先级",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    IconButton(
                                        enabled = !cardBusy && orderIdx < orderedScripts.lastIndex,
                                        onClick = { moveScript(script.id, 1) },
                                        modifier = Modifier
                                            .size(28.dp)
                                            .testTag("music_script_move_down_${script.id}"),
                                    ) {
                                        Icon(
                                            Icons.Rounded.ArrowDownward,
                                            contentDescription = "下移优先级",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (script.isActive) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "已启用",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }

                            // Middle: Author/Description + Compact Platforms & Qualities + Source Tag
                            val authorDesc = buildString {
                                if (script.metadata.author.isNotBlank()) append(script.metadata.author.trim())
                                if (script.metadata.description.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(script.metadata.description.trim())
                                }
                            }
                            if (authorDesc.isNotEmpty()) {
                                Text(
                                    text = authorDesc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            val platformsText = script.supportedSources
                                .mapNotNull { MusicPlatform.fromCode(it.sourceCode)?.displayName }
                                .distinct()
                                .joinToString(" · ")
                            val qualitiesText = script.supportedSources
                                .flatMap { it.qualities }
                                .distinct()
                                .joinToString("/") { it.shortBadge }
                            val capabilityLine = buildString {
                                if (platformsText.isNotEmpty()) append(platformsText)
                                if (qualitiesText.isNotEmpty()) {
                                    if (isNotEmpty()) append("  |  ")
                                    append(qualitiesText)
                                }
                            }
                            if (capabilityLine.isNotEmpty()) {
                                Text(
                                    text = capabilityLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            if (meta != null) {
                                val sourceLabel = when (meta.importKind) {
                                    LxScriptImportKind.HTTPS_URL -> {
                                        val display = meta.sourceUrl
                                            ?.takeIf { it.isNotBlank() }
                                            ?.let { LxUrlNormalizer.formatDisplaySource(it) }
                                            .orEmpty()
                                        if (display.isNotEmpty()) "链接导入 · $display" else "链接导入"
                                    }
                                    LxScriptImportKind.TEXT_PASTE -> "粘贴导入"
                                    LxScriptImportKind.LOCAL_FILE -> "文件导入"
                                }
                                Text(
                                    text = sourceLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("music_script_source_${script.id}"),
                                )
                            }

                            // Bottom Action Row (layered for 360dp small-screen clarity)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    enabled = !cardBusy,
                                    onClick = {
                                        val declared = script.supportedSources
                                            .mapNotNull { MusicPlatform.fromCode(it.sourceCode) }
                                        if (declared.isEmpty()) {
                                            showNotice("该脚本未声明可检测平台", isError = true)
                                            return@TextButton
                                        }
                                        probingScript = script
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("music_script_probe_${script.id}"),
                                ) {
                                    if (isProbing) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("测活中…", style = MaterialTheme.typography.labelMedium)
                                    } else {
                                        Icon(Icons.Rounded.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("测活", style = MaterialTheme.typography.labelMedium)
                                    }
                                }

                                if (canOnlineUpdate) {
                                    TextButton(
                                        enabled = !cardBusy,
                                        onClick = {
                                            scope.launch {
                                                updatingScriptIds = updatingScriptIds + script.id
                                                try {
                                                    val updated = scriptProvider.updateScriptInPlace(script.id)
                                                    scriptMetaMap = preferences.getAllScriptMeta()
                                                    if (updated != null) {
                                                        probeResults = probeResults - script.id
                                                        showNotice("已更新「${updated.metadata.name}」")
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (err: Throwable) {
                                                    showNotice(err.message ?: "更新失败", isError = true)
                                                } finally {
                                                    updatingScriptIds = updatingScriptIds - script.id
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("music_script_update_${script.id}"),
                                    ) {
                                        if (isUpdating) {
                                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("更新中…", style = MaterialTheme.typography.labelMedium)
                                        } else {
                                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("更新", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.weight(1f))

                                TextButton(
                                    enabled = !cardBusy,
                                    onClick = { pendingDeleteScript = script },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("music_script_delete_${script.id}"),
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "删除脚本",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        "删除",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }

                            // Probe Results FlowRow
                            if (!cardProbeResults.isNullOrEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 2.dp)
                                        .testTag("music_script_probe_results_${script.id}"),
                                ) {
                                    cardProbeResults.forEach { res ->
                                        val pName = MusicPlatform.fromCode(res.sourceCode)?.displayName ?: res.sourceCode
                                        val unsupported = res.errorSummary == "未支持"
                                        val status = when {
                                            res.reachable -> "解析可用 ${res.latencyMs}ms"
                                            res.errorSummary == "目录取样失败" -> "无样本"
                                            else -> res.errorSummary.ifBlank { "失败" }.take(12)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = when {
                                                res.reachable -> MaterialTheme.colorScheme.primaryContainer
                                                unsupported -> MaterialTheme.colorScheme.surfaceVariant
                                                else -> MaterialTheme.colorScheme.errorContainer
                                            },
                                        ) {
                                            Text(
                                                text = "$pName $status",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = when {
                                                    res.reachable -> MaterialTheme.colorScheme.onPrimaryContainer
                                                    unsupported -> MaterialTheme.colorScheme.onSurfaceVariant
                                                    else -> MaterialTheme.colorScheme.onErrorContainer
                                                },
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Recommended Music Source Repository Section (symmetric with RuleManagerScreen)
            item(key = "repo_divider") {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }

            item(key = "repo_controls") {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().testTag("music_repo_section"),
                ) {
                    Text("推荐音源仓库", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = repoAddress,
                        onValueChange = {
                            repoAddress = it
                            invalidateRepo()
                        },
                        singleLine = true,
                        label = { Text("仓库索引地址") },
                        modifier = Modifier.fillMaxWidth().testTag("music_repo_url_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                repoAddress = RecommendedMusicSources.DEFAULT_REPO_URL
                                preferences.setSourceRepoUrl(RecommendedMusicSources.DEFAULT_REPO_URL)
                                invalidateRepo()
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("music_repo_default_btn"),
                        ) {
                            Text("使用默认仓库")
                        }
                        if (orderedScripts.isNotEmpty()) {
                            TextButton(
                                enabled = !isOneClickEnabling && !isImporting,
                                onClick = {
                                    scope.launch {
                                        isOneClickEnabling = true
                                        try {
                                            val outcome = resolvedOneClickUseCase.execute(
                                                explicitRepoUrl = repoAddress,
                                                explicitUseMirror = repoMirror,
                                            )
                                            scriptMetaMap = preferences.getAllScriptMeta()
                                            scriptOrder = preferences.getScriptPriorityOrder()
                                            if (outcome.hasFailures) {
                                                showNotice(
                                                    "已安装 ${outcome.installedCount} 个音源，${outcome.failures.size} 个失败",
                                                    isError = true,
                                                )
                                            } else {
                                                showNotice("已一键启用 ${outcome.installedCount} 个推荐音源")
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (err: Throwable) {
                                            showNotice(
                                                MusicHttpGuard.redactSecrets(err.message).ifBlank { "一键启用失败，可开启镜像或手动导入" },
                                                isError = true,
                                            )
                                        } finally {
                                            isOneClickEnabling = false
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("music_sources_one_click_enable_btn"),
                            ) {
                                Text(if (isOneClickEnabling) "启用中…" else "一键启用推荐")
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            enabled = !isCheckingRepo,
                            onClick = { checkRepo() },
                            modifier = Modifier.testTag("music_repo_check_btn"),
                        ) {
                            if (isCheckingRepo) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text("检查仓库")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("镜像加速", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "默认关闭；开启后下载脚本强制校验 sha256",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = repoMirror,
                            onCheckedChange = {
                                repoMirror = it
                                preferences.setSourceRepoMirrorEnabled(it)
                                invalidateRepo()
                            },
                            modifier = Modifier.testTag("music_repo_mirror_switch"),
                        )
                    }
                    Text(
                        text = repoStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (repoStatusIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.testTag("music_repo_status"),
                    )
                }
            }

            if (catalogItems.isNotEmpty()) {
                items(catalogItems, key = { "repo_${it.id}" }) { item ->
                    val installStatus = MusicSourceCatalogParser.computeStatus(item, scripts, scriptMetaMap)
                    val isBusyItem = item.id in installingCatalogIds
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("music_repo_item_${item.id}"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    val cleanVer = item.version.removePrefix("v").removePrefix("V")
                                    Text(
                                        text = "v$cleanVer",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val sub = buildString {
                                    if (item.author.isNotBlank()) append(item.author)
                                    if (item.description.isNotBlank()) {
                                        if (isNotEmpty()) append(" · ")
                                        append(item.description)
                                    }
                                }
                                if (sub.isNotEmpty()) {
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val pText = item.platforms
                                    .mapNotNull { MusicPlatform.fromCode(it)?.displayName }
                                    .joinToString(" · ")
                                if (pText.isNotEmpty()) {
                                    Text(
                                        text = pText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            val buttonLabel = when (installStatus) {
                                MusicSourceInstallStatus.ADD -> "添加"
                                MusicSourceInstallStatus.UPDATE -> "更新"
                                MusicSourceInstallStatus.INSTALLED -> "已安装"
                            }
                            TextButton(
                                enabled = !isBusyItem && installStatus != MusicSourceInstallStatus.INSTALLED,
                                onClick = {
                                    val wasUpdate = installStatus == MusicSourceInstallStatus.UPDATE
                                    val currentRepo = repoAddress.trim()
                                    val useMirror = repoMirror
                                    scope.launch {
                                        installingCatalogIds = installingCatalogIds + item.id
                                        try {
                                            val installed = scriptProvider.installFromCatalogItem(
                                                item = item,
                                                repoUrl = currentRepo,
                                                useMirror = useMirror,
                                                activateForNew = true,
                                            )
                                            scriptMetaMap = preferences.getAllScriptMeta()
                                            probeResults = probeResults - installed.id
                                            val msg = if (wasUpdate) {
                                                "已更新「${installed.metadata.name}」"
                                            } else if (installed.isActive) {
                                                "已添加并启用「${installed.metadata.name}」"
                                            } else {
                                                "已添加「${installed.metadata.name}」"
                                            }
                                            showNotice(msg)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (err: Throwable) {
                                            showNotice(err.message ?: "安装失败", isError = true)
                                        } finally {
                                            installingCatalogIds = installingCatalogIds - item.id
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("music_repo_action_${item.id}"),
                            ) {
                                if (isBusyItem) {
                                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                                } else {
                                    Text(buttonLabel)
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
                        scope.launch {
                            isImporting = true
                            try {
                                val rec = scriptProvider.importFromText(
                                    rawScript = raw,
                                    activate = true,
                                    importKind = LxScriptImportKind.TEXT_PASTE,
                                )
                                pasteText = ""
                                scriptMetaMap = preferences.getAllScriptMeta()
                                showNotice("已导入并启用「${rec.metadata.name}」")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (err: Throwable) {
                                // Keep pasteText on failure so user can edit and retry
                                showNotice(err.message ?: "脚本校验失败", isError = true)
                            } finally {
                                isImporting = false
                            }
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
                    placeholder = { Text("https://raw.githubusercontent.com/.../source.js") },
                    modifier = Modifier.fillMaxWidth().testTag("music_url_script_input"),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = urlText.isNotBlank() && !isImporting,
                    onClick = {
                        val link = urlText.trim()
                        showUrlDialog = false
                        scope.launch {
                            isImporting = true
                            try {
                                val normalized = runCatching { LxUrlNormalizer.normalizeScriptHttpsUrl(link) }.getOrNull()
                                val existedBefore = normalized != null && preferences.findScriptIdBySourceUrl(normalized) != null
                                val rec = scriptProvider.importFromHttpsUrl(link, activate = true)
                                urlText = ""
                                scriptMetaMap = preferences.getAllScriptMeta()
                                if (existedBefore) {
                                    probeResults = probeResults - rec.id
                                }
                                val msg = when {
                                    existedBefore && rec.isActive -> "已更新并启用「${rec.metadata.name}」"
                                    existedBefore -> "已更新「${rec.metadata.name}」"
                                    rec.isActive -> "已导入并启用「${rec.metadata.name}」"
                                    else -> "已导入「${rec.metadata.name}」"
                                }
                                showNotice(msg)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (err: Throwable) {
                                // Keep urlText on failure so user can fix non-HTTPS or typo and retry
                                showNotice(err.message ?: "链接导入失败", isError = true)
                            } finally {
                                isImporting = false
                            }
                        }
                    },
                ) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("取消") }
            },
        )
    }

    pendingDeleteScript?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteScript = null },
            title = { Text("移除音源") },
            text = {
                val body = if (target.isActive) {
                    "确定移除「${target.metadata.name}」？\n该音源当前已启用，移除后将暂停直链解析，可随时启用其他音源。"
                } else {
                    "确定移除「${target.metadata.name}」？"
                }
                Text(body)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val toDelete = target
                        pendingDeleteScript = null
                        scope.launch {
                            scriptProvider.deleteScript(toDelete.id)
                            scriptMetaMap = preferences.getAllScriptMeta()
                            probeResults = probeResults - toDelete.id
                            showNotice("已移除「${toDelete.metadata.name}」")
                        }
                    },
                    modifier = Modifier.testTag("music_delete_confirm_btn"),
                ) {
                    Text("确认", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteScript = null },
                    modifier = Modifier.testTag("music_delete_cancel_btn"),
                ) { Text("取消") }
            },
            modifier = Modifier.testTag("music_delete_confirm_dialog"),
        )
    }
}
