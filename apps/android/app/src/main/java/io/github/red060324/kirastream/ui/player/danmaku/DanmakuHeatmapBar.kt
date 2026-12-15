package io.github.red060324.kirastream.ui.player.danmaku

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.red060324.kirastream.domain.model.DanmakuHeatmap
import androidx.compose.material3.MaterialTheme

@Composable
fun DanmakuHeatmapBar(
    heatmap: DanmakuHeatmap?,
    modifier: Modifier = Modifier,
) {
    val buckets = heatmap?.buckets.orEmpty()
    val maxCount = (heatmap?.maxCount ?: 0).coerceAtLeast(1)
    val accentColor = MaterialTheme.colorScheme.primary

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp),
    ) {
        if (buckets.size < 2) return@Canvas
        val stepX = size.width / (buckets.size - 1).toFloat()
        val linePath = Path()
        val fillPath = Path()

        fillPath.moveTo(0f, size.height)
        buckets.forEachIndexed { idx, count ->
            val x = idx * stepX
            val ratio = (count.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f)
            val y = size.height - (ratio * (size.height - 4f)) - 2f
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.lineTo(x, y)
            } else {
                val prevX = (idx - 1) * stepX
                val midX = (prevX + x) / 2f
                linePath.cubicTo(midX, y, midX, y, x, y)
                fillPath.cubicTo(midX, y, midX, y, x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(accentColor.copy(alpha = 0.45f), Color.Transparent),
            ),
        )
        drawPath(
            path = linePath,
            color = accentColor,
            style = Stroke(width = 2.5f),
        )
    }
}
