package io.github.red060324.kirastream.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val KiraAmber = Color(0xFFF59E0B)

enum class KiraThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromKey(key: String?): KiraThemeMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SYSTEM
    }
}

enum class KiraThemePalette(
    val key: String,
    val label: String,
    val swatch: Color,
    val lightScheme: ColorScheme,
    val darkScheme: ColorScheme,
) {
    SKY(
        key = "sky",
        label = "晴空蓝",
        swatch = Color(0xFF1D6FE2),
        lightScheme = lightColorScheme(
            primary = Color(0xFF1A65D6),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFD9E7FF),
            onPrimaryContainer = Color(0xFF001C42),
            secondary = Color(0xFF4F607A),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFD6E4FA),
            onSecondaryContainer = Color(0xFF0C1D35),
            tertiary = Color(0xFF0E7490),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFCFF3FA),
            onTertiaryContainer = Color(0xFF002029),
            background = Color(0xFFF7F9FC),
            onBackground = Color(0xFF181C22),
            surface = Color(0xFFF7F9FC),
            onSurface = Color(0xFF181C22),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFFFFFFF),
            surfaceContainer = Color(0xFFEEF3FA),
            surfaceContainerHigh = Color(0xFFE5ECF6),
            surfaceVariant = Color(0xFFE1E8F2),
            onSurfaceVariant = Color(0xFF4B5565),
            outline = Color(0xFF7B8698),
            outlineVariant = Color(0xFFD4DCE8),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFF8AB8FF),
            onPrimary = Color(0xFF002E69),
            primaryContainer = Color(0xFF173D78),
            onPrimaryContainer = Color(0xFFD9E7FF),
            secondary = Color(0xFFB7C8E2),
            onSecondary = Color(0xFF213148),
            secondaryContainer = Color(0xFF25354B),
            onSecondaryContainer = Color(0xFFD6E4FA),
            tertiary = Color(0xFF7DD3FC),
            onTertiary = Color(0xFF003547),
            tertiaryContainer = Color(0xFF0C4A6E),
            onTertiaryContainer = Color(0xFFE0F2FE),
            background = Color(0xFF0E121A),
            onBackground = Color(0xFFE8EDF5),
            surface = Color(0xFF0E121A),
            onSurface = Color(0xFFE8EDF5),
            surfaceContainerLow = Color(0xFF151B26),
            surfaceContainer = Color(0xFF1A2230),
            surfaceContainerHigh = Color(0xFF222B3B),
            surfaceVariant = Color(0xFF273144),
            onSurfaceVariant = Color(0xFF9AA7BC),
            outline = Color(0xFF3E4A60),
            outlineVariant = Color(0xFF263042),
        ),
    ),
    SAKURA(
        key = "sakura",
        label = "樱花粉",
        swatch = Color(0xFFEC4899),
        lightScheme = lightColorScheme(
            primary = Color(0xFFC83278),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFFFD8E8),
            onPrimaryContainer = Color(0xFF3E0021),
            secondary = Color(0xFF745663),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFFCD9E7),
            onSecondaryContainer = Color(0xFF2B151F),
            background = Color(0xFFFEF8FA),
            onBackground = Color(0xFF201A1C),
            surface = Color(0xFFFEF8FA),
            onSurface = Color(0xFF201A1C),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFF8ECF1),
            surfaceContainerHigh = Color(0xFFF2E2E9),
            surfaceVariant = Color(0xFFEFDFE6),
            onSurfaceVariant = Color(0xFF56434B),
            outlineVariant = Color(0xFFE4CFD8),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFFFFA8CE),
            onPrimary = Color(0xFF5D0A33),
            primaryContainer = Color(0xFF811C4C),
            onPrimaryContainer = Color(0xFFFFD8E8),
            secondary = Color(0xFFE2BDCB),
            onSecondary = Color(0xFF422934),
            secondaryContainer = Color(0xFF492F3B),
            onSecondaryContainer = Color(0xFFFCD9E7),
            background = Color(0xFF141013),
            onBackground = Color(0xFFF2E8EC),
            surface = Color(0xFF141013),
            onSurface = Color(0xFFF2E8EC),
            surfaceContainerLow = Color(0xFF1D171B),
            surfaceContainer = Color(0xFF241D22),
            surfaceContainerHigh = Color(0xFF2E252B),
            surfaceVariant = Color(0xFF352A31),
            onSurfaceVariant = Color(0xFFBBA4AE),
            outlineVariant = Color(0xFF3B2E36),
        ),
    ),
    MATCHA(
        key = "matcha",
        label = "若竹绿",
        swatch = Color(0xFF1E8E4E),
        lightScheme = lightColorScheme(
            primary = Color(0xFF1E7E46),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFCCF2D8),
            onPrimaryContainer = Color(0xFF00210E),
            secondary = Color(0xFF4F6354),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFD2E8D6),
            onSecondaryContainer = Color(0xFF0D1F13),
            background = Color(0xFFF6FAF7),
            onBackground = Color(0xFF181D19),
            surface = Color(0xFFF6FAF7),
            onSurface = Color(0xFF181D19),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFECF4EE),
            surfaceContainerHigh = Color(0xFFE2ECE4),
            surfaceVariant = Color(0xFFDDE7DF),
            onSurfaceVariant = Color(0xFF445248),
            outlineVariant = Color(0xFFCCD8CF),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFF8AD8A5),
            onPrimary = Color(0xFF00391A),
            primaryContainer = Color(0xFF0E542C),
            onPrimaryContainer = Color(0xFFCCF2D8),
            secondary = Color(0xFFB6CCB9),
            onSecondary = Color(0xFF223527),
            secondaryContainer = Color(0xFF283C2E),
            onSecondaryContainer = Color(0xFFD2E8D6),
            background = Color(0xFF0F1411),
            onBackground = Color(0xFFE6EEE8),
            surface = Color(0xFF0F1411),
            onSurface = Color(0xFFE6EEE8),
            surfaceContainerLow = Color(0xFF161D18),
            surfaceContainer = Color(0xFF1C251F),
            surfaceContainerHigh = Color(0xFF232E27),
            surfaceVariant = Color(0xFF2A362E),
            onSurfaceVariant = Color(0xFF9EB0A2),
            outlineVariant = Color(0xFF2B372F),
        ),
    ),
    VIOLET(
        key = "violet",
        label = "紫罗兰",
        swatch = Color(0xFF6750A4),
        lightScheme = lightColorScheme(
            primary = Color(0xFF6750A4),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFEADDFF),
            onPrimaryContainer = Color(0xFF21005D),
            secondary = Color(0xFF625B71),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFE8DEF8),
            onSecondaryContainer = Color(0xFF1D192B),
            background = Color(0xFFFAF8FD),
            onBackground = Color(0xFF1C1B1F),
            surface = Color(0xFFFAF8FD),
            onSurface = Color(0xFF1C1B1F),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFF1ECF8),
            surfaceContainerHigh = Color(0xFFE8E2F2),
            surfaceVariant = Color(0xFFE5DFEE),
            onSurfaceVariant = Color(0xFF49454F),
            outlineVariant = Color(0xFFD6CEE2),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFFD0BCFF),
            onPrimary = Color(0xFF381E72),
            primaryContainer = Color(0xFF4F378B),
            onPrimaryContainer = Color(0xFFEADDFF),
            secondary = Color(0xFFCCC2DC),
            onSecondary = Color(0xFF332D41),
            secondaryContainer = Color(0xFF3C354C),
            onSecondaryContainer = Color(0xFFE8DEF8),
            background = Color(0xFF121017),
            onBackground = Color(0xFFEBE6F2),
            surface = Color(0xFF121017),
            onSurface = Color(0xFFEBE6F2),
            surfaceContainerLow = Color(0xFF1A1721),
            surfaceContainer = Color(0xFF211E2A),
            surfaceContainerHigh = Color(0xFF2A2635),
            surfaceVariant = Color(0xFF312C3D),
            onSurfaceVariant = Color(0xFFAFA7BE),
            outlineVariant = Color(0xFF342F42),
        ),
    ),
    TEAL(
        key = "teal",
        label = "薄荷青",
        swatch = Color(0xFF0D9488),
        lightScheme = lightColorScheme(
            primary = Color(0xFF0D8378),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFC5F3EC),
            onPrimaryContainer = Color(0xFF00201D),
            secondary = Color(0xFF4A6360),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFCCE8E4),
            onSecondaryContainer = Color(0xFF05201D),
            background = Color(0xFFF5FAF9),
            onBackground = Color(0xFF161D1C),
            surface = Color(0xFFF5FAF9),
            onSurface = Color(0xFF161D1C),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFEAF3F2),
            surfaceContainerHigh = Color(0xFFE0ECEA),
            surfaceVariant = Color(0xFFDAE6E4),
            onSurfaceVariant = Color(0xFF40504E),
            outlineVariant = Color(0xFFC9D9D6),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFF7ADAD0),
            onPrimary = Color(0xFF003732),
            primaryContainer = Color(0xFF005049),
            onPrimaryContainer = Color(0xFFC5F3EC),
            secondary = Color(0xFFB0CCC8),
            onSecondary = Color(0xFF1C3532),
            secondaryContainer = Color(0xFF233E3B),
            onSecondaryContainer = Color(0xFFCCE8E4),
            background = Color(0xFF0D1413),
            onBackground = Color(0xFFE4EEEC),
            surface = Color(0xFF0D1413),
            onSurface = Color(0xFFE4EEEC),
            surfaceContainerLow = Color(0xFF141D1C),
            surfaceContainer = Color(0xFF1A2524),
            surfaceContainerHigh = Color(0xFF212E2D),
            surfaceVariant = Color(0xFF283635),
            onSurfaceVariant = Color(0xFF99AEAB),
            outlineVariant = Color(0xFF283836),
        ),
    ),
    CRIMSON(
        key = "crimson",
        label = "绯红",
        swatch = Color(0xFFDC2646),
        lightScheme = lightColorScheme(
            primary = Color(0xFFC4203F),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFFFD9DE),
            onPrimaryContainer = Color(0xFF40000D),
            secondary = Color(0xFF76565A),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFFFD9DD),
            onSecondaryContainer = Color(0xFF2C1518),
            background = Color(0xFFFEF8F8),
            onBackground = Color(0xFF211A1B),
            surface = Color(0xFFFEF8F8),
            onSurface = Color(0xFF211A1B),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFF8ECEE),
            surfaceContainerHigh = Color(0xFFF2E2E4),
            surfaceVariant = Color(0xFFEFDEE0),
            onSurfaceVariant = Color(0xFF554244),
            outlineVariant = Color(0xFFE4CFD2),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFFFFB2BC),
            onPrimary = Color(0xFF660019),
            primaryContainer = Color(0xFF8F0E2B),
            onPrimaryContainer = Color(0xFFFFD9DE),
            secondary = Color(0xFFE5BDC1),
            onSecondary = Color(0xFF44292D),
            secondaryContainer = Color(0xFF4F3135),
            onSecondaryContainer = Color(0xFFFFD9DD),
            background = Color(0xFF151011),
            onBackground = Color(0xFFF2E8E9),
            surface = Color(0xFF151011),
            onSurface = Color(0xFFF2E8E9),
            surfaceContainerLow = Color(0xFF1E1718),
            surfaceContainer = Color(0xFF251D1F),
            surfaceContainerHigh = Color(0xFF2F2527),
            surfaceVariant = Color(0xFF362B2D),
            onSurfaceVariant = Color(0xFFBDA5A8),
            outlineVariant = Color(0xFF3D2E31),
        ),
    ),
    AMBER(
        key = "amber",
        label = "琥珀橙",
        swatch = Color(0xFFD97706),
        lightScheme = lightColorScheme(
            primary = Color(0xFFB45E04),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFFFE0BE),
            onPrimaryContainer = Color(0xFF331800),
            secondary = Color(0xFF725A42),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFFEDDBB),
            onSecondaryContainer = Color(0xFF291806),
            background = Color(0xFFFEF9F4),
            onBackground = Color(0xFF201B16),
            surface = Color(0xFFFEF9F4),
            onSurface = Color(0xFF201B16),
            surfaceContainerLow = Color.White,
            surfaceContainer = Color(0xFFF7EFE6),
            surfaceContainerHigh = Color(0xFFF1E6DA),
            surfaceVariant = Color(0xFFEDE1D4),
            onSurfaceVariant = Color(0xFF534538),
            outlineVariant = Color(0xFFE0D2C2),
        ),
        darkScheme = darkColorScheme(
            primary = Color(0xFFFFB96C),
            onPrimary = Color(0xFF4C2700),
            primaryContainer = Color(0xFF6D3A00),
            onPrimaryContainer = Color(0xFFFFE0BE),
            secondary = Color(0xFFE0C1A3),
            onSecondary = Color(0xFF402C18),
            secondaryContainer = Color(0xFF4C3620),
            onSecondaryContainer = Color(0xFFFEDDBB),
            background = Color(0xFF15110D),
            onBackground = Color(0xFFF2EAE1),
            surface = Color(0xFF15110D),
            onSurface = Color(0xFFF2EAE1),
            surfaceContainerLow = Color(0xFF1E1914),
            surfaceContainer = Color(0xFF252019),
            surfaceContainerHigh = Color(0xFF2F2820),
            surfaceVariant = Color(0xFF362F26),
            onSurfaceVariant = Color(0xFFBBA997),
            outlineVariant = Color(0xFF3E342A),
        ),
    );

    companion object {
        fun fromKey(key: String?): KiraThemePalette =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SKY
    }
}

@Composable
fun KiraStreamTheme(
    themeMode: String = "system",
    themeSeed: String = "sky",
    dynamicColor: Boolean = false,
    pureBlack: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolvedMode = KiraThemeMode.fromKey(themeMode)
    val isDark = when (resolvedMode) {
        KiraThemeMode.LIGHT -> false
        KiraThemeMode.DARK -> true
        KiraThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val palette = KiraThemePalette.fromKey(themeSeed)
    val baseScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> palette.darkScheme
        else -> palette.lightScheme
    }
    val finalScheme = if (isDark && pureBlack) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLow = Color(0xFF0D1017),
        )
    } else {
        baseScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDark
            insetsController.isAppearanceLightNavigationBars = !isDark
        }
    }

    MaterialTheme(
        colorScheme = finalScheme,
        content = content,
    )
}
