package io.github.red060324.kirastream.desktop.shared.ui.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.red060324.kirastream.desktop.shared.ui.DesktopTab
import io.github.red060324.kirastream.desktop.shared.ui.LocalNavigation
import io.github.red060324.kirastream.desktop.shared.ui.theme.colors
import io.github.red060324.kirastream.desktop.shared.ui.theme.hand

@Composable
internal fun DesktopSidebar(compact: Boolean) {
    val nav = LocalNavigation.current
    Column(
        Modifier.testTag("desktop_navigation_rail").width(if (compact) 76.dp else 194.dp).fillMaxHeight()
            .background(colors.surfaceContainerLow).padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 22.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val ink = colors.onPrimary
            Canvas(Modifier.size(36.dp).background(
                Brush.linearGradient(listOf(colors.primary, colors.primary.copy(alpha = .78f))), RoundedCornerShape(12.dp),
            )) {
                val step = size.width / 8
                listOf(.19f, .37f, .60f, .32f, .16f).forEachIndexed { i, height ->
                    val x = step * (i + 2)
                    val extent = size.height * height / 2
                    drawLine(ink, Offset(x, center.y - extent), Offset(x, center.y + extent),
                        size.width * .068f, StrokeCap.Round)
                }
            }
            if (!compact) Text("KiraStream", Modifier.testTag("sidebar_brand"), fontSize = 19.sp,
                letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold)
        }
        for (tab in DesktopTab.entries) {
            if (tab == DesktopTab.SETTINGS) Spacer(Modifier.weight(1f))
            val active = tab == nav.selectedTab
            Surface(
                onClick = { nav.selectedTab = tab },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag(tab.tag).hand().semantics { selected = active },
                shape = RoundedCornerShape(14.dp),
                color = if (active) colors.primaryContainer else colors.surfaceContainerLow,
                contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ) {
                Row(Modifier.fillMaxSize().padding(horizontal = if (compact) 0.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(14.dp)) {
                    Icon(tab.icon, if (compact) tab.label else null, Modifier.size(22.dp))
                    if (!compact) Text(tab.label, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}
