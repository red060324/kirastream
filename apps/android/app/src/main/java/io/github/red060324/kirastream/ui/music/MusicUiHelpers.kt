package io.github.red060324.kirastream.ui.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Delays showing a loading spinner by [delayMs] (default 300 ms) so cache/preload/offline
 * switches never flash a spinner, while slow loads show feedback after 300 ms.
 * Immediately cancels and resets whenever [isBusy] becomes false or [key] (e.g. track instance) changes.
 */
@Composable
fun rememberDebouncedLoading(
    isBusy: Boolean,
    key: Any?,
    delayMs: Long = 300L,
): Boolean {
    var showSpinner by remember(isBusy, key) { mutableStateOf(false) }
    LaunchedEffect(isBusy, key) {
        if (isBusy) {
            delay(delayMs)
            showSpinner = true
        }
    }
    return isBusy && showSpinner
}

/**
 * Compact 0-source empty-state action strip for MusicHub, MusicSearch, and RelatedOstPreviewSheet.
 * Strictly NEVER triggers automatic network requests on open; only fires [onOneClickEnable]
 * on explicit user click, with re-entry lock and failure recovery ("重试 / 前往音源配置").
 */
@Composable
internal fun EmptySourceQuickEnableBar(
    tagPrefix: String,
    isEnabling: Boolean,
    errorMessage: String?,
    onOneClickEnable: () -> Unit,
    onOpenSources: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_empty_source_bar"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "尚未配置音源",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = "点击一键启用默认推荐音源，或前往音源配置自定义",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                    )
                }
                IconButton(
                    enabled = !isEnabling,
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("${tagPrefix}_dismiss_empty_source_btn"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭提示",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("${tagPrefix}_empty_source_error"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = !isEnabling,
                    onClick = onOneClickEnable,
                    modifier = Modifier.testTag("${tagPrefix}_one_click_enable_btn"),
                ) {
                    if (isEnabling) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("启用中…")
                    } else {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (errorMessage != null) "重试启用" else "一键启用推荐音源")
                    }
                }
                if (errorMessage != null) {
                    OutlinedButton(
                        enabled = !isEnabling,
                        onClick = onOpenSources,
                        modifier = Modifier.testTag("${tagPrefix}_error_go_sources_btn"),
                    ) {
                        Text("前往音源配置")
                    }
                } else {
                    TextButton(
                        enabled = !isEnabling,
                        onClick = onOpenSources,
                        modifier = Modifier.testTag("${tagPrefix}_go_sources_btn"),
                    ) {
                        Text("音源配置")
                    }
                }
            }
        }
    }
}
