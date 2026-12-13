package io.github.red060324.kirastream.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.BuildConfig
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.data.local.SettingsValidator
import io.github.red060324.kirastream.ui.theme.KiraTextMuted

private const val RELEASES_URL = "https://github.com/red060324/kirastream/releases"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settingsStore: DeviceSettingsStore,
    onApiBaseUrlChanged: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var profileInput by remember { mutableStateOf(settingsStore.getProfileId()) }
    var profileStatus by remember { mutableStateOf<String?>(null) }

    var apiUrlInput by remember { mutableStateOf(settingsStore.getApiBaseUrl()) }
    var apiUrlStatus by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置与多端同步") },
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "多设备进度同步码",
                        style = MaterialTheme.typography.titleMedium,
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

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "云端后端地址",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "默认连接公网或局域网部署的 KiraStream Go 后端，支持随时切换自建服务器。",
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

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "关于 KiraStream",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "当前版本：v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "合规声明：本应用仅提供公开番剧元数据检索、自研实时弹幕与跨端进度同步，不存储、不代理任何第三方受版权保护的影视资源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = KiraTextMuted,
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
