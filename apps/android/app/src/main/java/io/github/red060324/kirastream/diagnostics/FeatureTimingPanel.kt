package io.github.red060324.kirastream.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.red060324.kirastream.core.metrics.OperationResult
import io.github.red060324.kirastream.core.metrics.OperationSummary
import io.github.red060324.kirastream.core.metrics.summaries

@Composable
internal fun FeatureTimingPanel(timings: FeatureTimings) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("功能耗时与起播") }
    if (!open) return
    Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var samples by remember(timings) { mutableStateOf(timings.snapshot()) }
        val summaries = remember(samples) { samples.summaries() }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { open = false }) { Text("返回") }
                    TextButton(
                        onClick = {
                            timings.clear()
                            samples = emptyList()
                        },
                    ) { Text("清空本次统计") }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("功能耗时与起播", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "本次运行 · 最近 ${samples.size} 项（最多 ${FeatureTimings.CAPACITY} 项）\n" +
                                "仅存本机内存，重新打开可更新。切页看首绘，详情与搜索等内容绘制。首次从主界面创建开始计时。",
                            modifier = Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (samples.isEmpty()) {
                        item { Text("还没有记录。试试切换页面、搜索或播放，再来查看。") }
                    } else {
                        item {
                            Text(
                                "耗时分布只计成功。起播只看目标画面或音频首次推进，分母只含成功和明确失败。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        items(summaries) { SummaryRow(it) }
                        item { Text("最近操作", style = MaterialTheme.typography.titleLarge) }
                        items(samples) { sample ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(sample.kind.label, Modifier.weight(1f))
                                Text(sample.kind.resultLabel(sample.result), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${sample.elapsedMs} ms")
                            }
                            HorizontalDivider()
                        }
                    }
                    item { Text("仅记录已结束的操作", Modifier.padding(bottom = 24.dp), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(summary: OperationSummary<Feature>) {
    val kind = summary.kind
    val successes = summary[OperationResult.SUCCESS]
    val counts = OperationResult.entries.filter { summary[it] != 0 }.joinToString("  ·  ") {
        "${kind.resultLabel(it)} ${summary[it]}"
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(kind.label, style = MaterialTheme.typography.titleMedium)
            Text(counts, style = MaterialTheme.typography.bodyMedium)
            if (kind.playback) {
                Text(
                    if (summary.decided == 0) "尚无可判定起播" else "可判定起播  $successes/${summary.decided}",
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (successes > 0) {
                Text("中位 ${summary.medianMs} ms  ·  P95 ${summary.p95Ms} ms", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
