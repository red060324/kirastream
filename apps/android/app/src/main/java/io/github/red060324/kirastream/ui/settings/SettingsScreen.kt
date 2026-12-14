package io.github.red060324.kirastream.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.BuildConfig
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.SettingsValidator
import io.github.red060324.kirastream.data.rule.KazumiRuleStore
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted

private const val RELEASES_URL = "https://github.com/red060324/kirastream/releases"
private val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settingsStore: DeviceSettingsStore,
    ruleStore: KazumiRuleStore,
    onOpenRuleManager: () -> Unit,
    onApiBaseUrlChanged: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val installedRules by ruleStore.rulesFlow.collectAsStateWithLifecycle()

    var profileInput by remember { mutableStateOf(settings.profileId) }
    var profileStatus by remember { mutableStateOf<String?>(null) }

    var apiUrlInput by remember { mutableStateOf(settings.apiBaseUrl) }
    var apiUrlStatus by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("我的与设置") },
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
            // 1. Kazumi Rule Manager Entry Card (prominently at top, Kazumi-style)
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Extension, contentDescription = null)
                        Text(
                            text = "规则管理 (已安装 ${installedRules.size} 条)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "浏览 Kazumi 规则仓库 (index.json) 点击安装，或从剪贴板导入 JSON / Base64 规则。",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("规则仓库镜像加速", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "国内网络建议开启，自动代理拉取 GitHub Raw 规则索引",
                                style = MaterialTheme.typography.labelSmall,
                                color = KiraTextMuted,
                            )
                        }
                        Switch(
                            checked = settings.ruleRepoMirrorEnabled,
                            onCheckedChange = { settingsStore.setRuleRepoMirrorEnabled(it) },
                        )
                    }
                    Button(
                        onClick = onOpenRuleManager,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("进入规则管理中心")
                    }
                }
            }

            // 2. Playback & Danmaku Preferences (Kazumi-style unified settings)
            Card(
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "播放与弹幕偏好",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "默认播放倍速",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SPEED_OPTIONS.forEach { spd ->
                            FilterChip(
                                selected = settings.defaultPlaybackSpeed == spd,
                                onClick = { settingsStore.setDefaultPlaybackSpeed(spd) },
                                label = { Text("${spd}x") },
                            )
                        }
                    }

                    Text(
                        text = "弹幕透明度：${(settings.danmakuOpacity * 100).toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    Slider(
                        value = settings.danmakuOpacity,
                        onValueChange = { settingsStore.setDanmakuOpacity(it) },
                        valueRange = 0.3f..1.0f,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("嗅探器广告与静态资源拦截", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "拦截图片、字体与广告脚本，大幅加快视频流嗅探速度",
                                style = MaterialTheme.typography.labelSmall,
                                color = KiraTextMuted,
                            )
                        }
                        Switch(
                            checked = settings.adBlockerEnabled,
                            onCheckedChange = { settingsStore.setAdBlockerEnabled(it) },
                        )
                    }
                }
            }

            // 3. Multi-device Sync Code
            Card(
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "多设备进度同步码",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "在多台设备上输入相同的同步码，即可自动同步各番剧播放进度（免注册登录）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    OutlinedTextField(
                        value = profileInput,
                        onValueChange = { profileInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("同步码 (3-64 位字母/数字/_/-)") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val saved = settingsStore.setProfileId(profileInput)
                                if (saved != null) {
                                    profileInput = saved
                                    profileStatus = "已保存同步码：$saved"
                                } else {
                                    profileStatus = "同步码格式无效，需为 3-64 位字母、数字、下划线或短横线。"
                                }
                            },
                        ) {
                            Text("保存")
                        }
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(profileInput.trim()))
                                profileStatus = "已复制同步码到剪贴板"
                            },
                        ) {
                            Text("复制")
                        }
                        OutlinedButton(
                            onClick = {
                                val fresh = SettingsValidator.generateProfileId()
                                settingsStore.setProfileId(fresh)
                                profileInput = fresh
                                profileStatus = "已生成并保存新同步码：$fresh"
                            },
                        ) {
                            Text("重置")
                        }
                    }
                    profileStatus?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // 4. Backend API URL
            Card(
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "云端后端地址",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "连接 KiraStream Go 后端（PostgreSQL 弹幕/进度 + Redis 番剧缓存）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
                    )
                    OutlinedTextField(
                        value = apiUrlInput,
                        onValueChange = { apiUrlInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API Base URL (http/https)") },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val saved = settingsStore.setApiBaseUrl(apiUrlInput)
                                if (saved != null) {
                                    apiUrlInput = saved
                                    onApiBaseUrlChanged()
                                    apiUrlStatus = "已切换并生效：$saved"
                                } else {
                                    apiUrlStatus = "地址格式无效，请以 http:// 或 https:// 开头。"
                                }
                            },
                        ) {
                            Text("保存并生效")
                        }
                        OutlinedButton(
                            onClick = {
                                val defaultUrl = settingsStore.resetApiBaseUrl()
                                apiUrlInput = defaultUrl
                                onApiBaseUrlChanged()
                                apiUrlStatus = "已恢复默认地址：$defaultUrl"
                            },
                        ) {
                            Text("恢复默认")
                        }
                    }
                    apiUrlStatus?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // 5. About & Releases
            Card(
                colors = CardDefaults.cardColors(containerColor = KiraSurface),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "关于 KiraStream",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "当前版本：v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))
                            context.startActivity(intent)
                        },
                    ) {
                        Text("前往 GitHub Releases 检查更新")
                    }
                }
            }
        }
    }
}
