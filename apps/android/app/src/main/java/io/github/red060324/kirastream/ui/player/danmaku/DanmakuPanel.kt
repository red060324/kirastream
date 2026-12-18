package io.github.red060324.kirastream.ui.player.danmaku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.red060324.kirastream.data.local.DeviceSettingsStore
import io.github.red060324.kirastream.domain.model.*

@Composable
private fun Choices(labels: List<String>, selected: (Int) -> Boolean, multi: Boolean = false, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { i, text ->
            val active = selected(i)
            val colors = MaterialTheme.colorScheme
            Surface(
                selected = active, onClick = { choose(i) },
                modifier = Modifier.weight(1f).padding(vertical = 3.dp),
                shape = MaterialTheme.shapes.small,
                color = if (active) colors.primaryContainer else colors.surfaceVariant,
                contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ) {
                Row(
                    Modifier.heightIn(min = 36.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (multi && active) Icon(Icons.Default.Check, null, Modifier.size(14.dp))
                    Text(text, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
fun DanmakuPanel(
    store: DeviceSettingsStore, visible: Boolean, toggle: (Boolean) -> Unit,
    close: (() -> Unit)? = null, heatmap: DanmakuHeatmap? = null,
) {
    val s by store.settingsFlow.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }
    val scales = listOf(.8f,1f,1.25f)
    val speeds = listOf(.75f,1f,1.5f)
    val areas = listOf(.25f,.5f,.75f,1f)
    val sources = listOf(s.danmakuSourceBilibili,s.danmakuSourceGamer,s.danmakuSourceDandan,s.danmakuSourceKirastream)
    val setSource = listOf(store::setDanmakuSourceBilibili, store::setDanmakuSourceGamer,
        store::setDanmakuSourceDandan, store::setDanmakuSourceKirastream)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("弹幕设置",Modifier.weight(1f),style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = {
                store.setAppearance(1f,1f,7)
                store.setDanmakuOpacity(.9f)
                store.setDanmakuAreaFraction(.5f)
                store.setSpoilerShieldEnabled(true)
                setSource.forEach { it(true) }
                toggle(true)
            }) { Text("恢复默认") }
            if (close != null) IconButton(onClick = close) { Icon(Icons.Default.Close,"关闭") }
        }
        TabRow(tab) {
            listOf("显示","过滤").forEachIndexed { i,label ->
                Tab(tab==i, { tab=i },text={ Text(label) })
            }
        }
        key(tab) {
            Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(bottom=16.dp)) {
                if (tab==0) {
                    Toggle(if (close == null) "默认开启弹幕" else "显示弹幕",visible,toggle)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("不透明度")
                        Slider(s.danmakuOpacity, store::setDanmakuOpacity, Modifier.weight(1f), valueRange=.3f..1f)
                        Text("${(s.danmakuOpacity*100).toInt()}%")
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("字号",Modifier.width(66.dp))
                        Choices(listOf("小","标准","大"), {s.textScale==scales[it]}) {store.setAppearance(scale=scales[it])}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("滚动区域",Modifier.width(66.dp))
                        Choices(listOf("¼","½","¾","全"), {s.danmakuAreaFraction==areas[it]}) {store.setDanmakuAreaFraction(areas[it])}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("速度",Modifier.width(66.dp))
                        Choices(listOf("慢","标准","快"), {s.scrollSpeed==speeds[it]}) {store.setAppearance(speed=speeds[it])}
                    }
                    if (heatmap != null) DanmakuHeatmapBar(heatmap = heatmap)
                } else {
                    Toggle("防剧透",s.spoilerShieldEnabled,store::setSpoilerShieldEnabled)
                    Text("显示方式",style=MaterialTheme.typography.labelMedium)
                    Choices(listOf("滚动","顶部固定","底部固定"), {s.visibleModes and (1 shl it) != 0}, multi = true) {
                        store.setAppearance(modes=s.visibleModes xor (1 shl it))
                    }
                    Text("弹幕来源",style=MaterialTheme.typography.labelMedium)
                    DanmakuSourceOption.entries.chunked(2).forEachIndexed { row,pair ->
                        Choices(pair.map { it.label },{sources[row*2+it]}, multi = true) {
                            val idx=row*2+it
                            setSource[idx](!sources[idx])
                        }
                    }
                }
            }
        }
    }
}
