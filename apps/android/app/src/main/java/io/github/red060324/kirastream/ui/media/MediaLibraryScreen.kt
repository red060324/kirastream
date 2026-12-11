package io.github.red060324.kirastream.ui.media

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.data.media.MediaSourceResolver
import io.github.red060324.kirastream.ui.theme.KiraSurface
import io.github.red060324.kirastream.ui.theme.KiraTextMuted

@Composable
fun MediaLibraryScreen(
    onPlayCustomSource: (uri: String, title: String, authHeader: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webDavUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            onPlayCustomSource(uri.toString(), "本地视频播放", null)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(
                text = "私有片库与直连",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "纯端侧直连 Alist/NAS WebDAV 或手机本地高清视频（零云端中转）",
                style = MaterialTheme.typography.bodySmall,
                color = KiraTextMuted,
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("WebDAV / 直链流播放", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = webDavUrl,
                    onValueChange = { webDavUrl = it; errorMsg = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("视频直链 / WebDAV URL (https:// 或 http://)") },
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("WebDAV 用户名（可选）") },
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("WebDAV 密码（可选）") },
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        val resolved = MediaSourceResolver.resolve(webDavUrl, username, password)
                        if (resolved == null) {
                            errorMsg = "请输入合法的 http://、https:// 或本地文件路径"
                        } else {
                            onPlayCustomSource(
                                resolved.uri,
                                "WebDAV 私有高清流",
                                resolved.headers["Authorization"],
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.CloudQueue, contentDescription = null)
                    Spacer(modifier = Modifier.height(0.dp))
                    Text("  开始 Media3 硬解播放")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = KiraSurface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("手机本地视频", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "通过 Android SAF 系统文件选择器直接播放本地 MP4 / MKV 视频，无需申请全局存储权限。",
                    style = MaterialTheme.typography.bodySmall,
                    color = KiraTextMuted,
                )
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("video/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text("  选择本地视频文件")
                }
            }
        }
    }
}
