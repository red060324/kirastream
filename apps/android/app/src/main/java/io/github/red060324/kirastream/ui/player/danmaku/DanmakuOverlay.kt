package io.github.red060324.kirastream.ui.player.danmaku

import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import io.github.red060324.kirastream.domain.model.DanmakuMode

@Composable
fun DanmakuOverlay(
    scheduled: List<ScheduledDanmaku>,
    positionMs: Long,
    visible: Boolean,
    hideSpoilers: Boolean,
    opacity: Float,
    enabledSources: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
) {
    if (!visible) return

    val fillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 40f
            typeface = Typeface.DEFAULT_BOLD
            style = Paint.Style.FILL
        }
    }
    val strokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 40f
            typeface = Typeface.DEFAULT_BOLD
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = AndroidColor.BLACK
        }
    }

    Canvas(modifier = modifier) {
        val width = size.width
        val height = size.height
        val trackHeight = 50f
        val alphaInt = (opacity.coerceIn(0.1f, 1f) * 255).toInt()
        strokePaint.alpha = alphaInt

        for (entry in scheduled) {
            if (hideSpoilers && entry.item.isSpoiler) continue
            if (enabledSources.isNotEmpty() && entry.item.source !in enabledSources) continue
            val elapsed = positionMs - entry.item.timeMs
            if (elapsed < 0L || elapsed > entry.durationMs) continue

            val progress = elapsed.toFloat() / entry.durationMs.toFloat()
            val text = entry.item.content
            val textWidth = fillPaint.measureText(text)
            val colorInt = runCatching { AndroidColor.parseColor(entry.item.colorHex) }
                .getOrDefault(AndroidColor.WHITE)

            fillPaint.color = colorInt
            fillPaint.alpha = alphaInt

            val (x, y) = when (entry.item.mode) {
                DanmakuMode.SCROLL -> {
                    val curX = width - (width + textWidth) * progress
                    val curY = 46f + entry.trackIndex * trackHeight
                    curX to curY
                }
                DanmakuMode.TOP -> {
                    val curX = (width - textWidth) / 2f
                    val curY = 46f + entry.trackIndex * trackHeight
                    curX to curY
                }
                DanmakuMode.BOTTOM -> {
                    val curX = (width - textWidth) / 2f
                    val curY = height - 24f - entry.trackIndex * trackHeight
                    curX to curY
                }
            }

            drawContext.canvas.nativeCanvas.drawText(text, x, y, strokePaint)
            drawContext.canvas.nativeCanvas.drawText(text, x, y, fillPaint)
        }
    }
}
