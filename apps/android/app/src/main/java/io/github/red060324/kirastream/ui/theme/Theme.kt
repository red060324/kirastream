package io.github.red060324.kirastream.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val KiraObsidian = Color(0xFF090B10)
val KiraSurface = Color(0xFF141824)
val KiraSurfaceVariant = Color(0xFF1D2335)
val KiraIndigo = Color(0xFF6366F1)
val KiraIndigoLight = Color(0xFFC7D2FE)
val KiraAmber = Color(0xFFFBBF24)
val KiraTextPrimary = Color(0xFFF3F5F9)
val KiraTextMuted = Color(0xFF94A3B8)

private val KiraDarkColorScheme = darkColorScheme(
    primary = KiraIndigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF282D54),
    onPrimaryContainer = KiraIndigoLight,
    background = KiraObsidian,
    onBackground = KiraTextPrimary,
    surface = KiraSurface,
    onSurface = KiraTextPrimary,
    surfaceVariant = KiraSurfaceVariant,
    onSurfaceVariant = KiraTextMuted,
)

@Composable
fun KiraStreamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = KiraDarkColorScheme,
        content = content,
    )
}
