package io.github.red060324.kirastream.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val KiraObsidian = Color(0xFF0B0E14)
val KiraSurface = Color(0xFF131722)
val KiraSurfaceHigh = Color(0xFF1B2130)
val KiraSurfaceVariant = Color(0xFF22293C)
val KiraIndigo = Color(0xFF7C83FD)
val KiraIndigoLight = Color(0xFFD5DAFF)
val KiraAmber = Color(0xFFFBBF24)
val KiraTextPrimary = Color(0xFFF3F5F9)
val KiraTextMuted = Color(0xFF94A3B8)

private val KiraDarkColorScheme = darkColorScheme(
    primary = KiraIndigo,
    onPrimary = Color(0xFF0A0D1E),
    primaryContainer = Color(0xFF282F5A),
    onPrimaryContainer = KiraIndigoLight,
    secondary = Color(0xFF8ECAE6),
    onSecondary = Color(0xFF08202C),
    secondaryContainer = Color(0xFF1E2D3D),
    onSecondaryContainer = Color(0xFFD2ECF9),
    tertiary = KiraAmber,
    tertiaryContainer = Color(0xFF3A2E14),
    onTertiaryContainer = Color(0xFFFFE59E),
    background = KiraObsidian,
    onBackground = KiraTextPrimary,
    surface = KiraObsidian,
    onSurface = KiraTextPrimary,
    surfaceContainerLow = KiraSurface,
    surfaceContainer = Color(0xFF171C29),
    surfaceContainerHigh = KiraSurfaceHigh,
    surfaceVariant = KiraSurfaceVariant,
    onSurfaceVariant = KiraTextMuted,
    outline = Color(0xFF333D54),
    outlineVariant = Color(0xFF212838),
)

@Composable
fun KiraStreamTheme(
    pureBlack: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val baseScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        KiraDarkColorScheme
    }
    val finalScheme = if (pureBlack) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLow = Color(0xFF0D1017),
        )
    } else {
        baseScheme
    }
    MaterialTheme(
        colorScheme = finalScheme,
        content = content,
    )
}
