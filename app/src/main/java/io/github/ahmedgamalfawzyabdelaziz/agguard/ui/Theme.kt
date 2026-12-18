package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Fallback palette (used below Android 12, or when dynamic color is off):
// a calm teal/green identity that matches the shield launcher icon family.
private val LightColors = lightColorScheme(
    primary = Color(0xFF00695C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB2DFDB),
    onPrimaryContainer = Color(0xFF00251F),
    secondary = Color(0xFF1565C0),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6E4F7),
    onSecondaryContainer = Color(0xFF0A2A4A),
    tertiary = Color(0xFFEF6C00),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF7FAF9),
    onBackground = Color(0xFF141C1A),
    surface = Color(0xFFF7FAF9),
    onSurface = Color(0xFF141C1A),
    surfaceVariant = Color(0xFFDEE8E4),
    onSurfaceVariant = Color(0xFF3E4A46),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF6F7B76),
    outlineVariant = Color(0xFFB9C6C0),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F5F2),
    surfaceContainer = Color(0xFFE8F0EC),
    surfaceContainerHigh = Color(0xFFE0EAE5),
    surfaceContainerHighest = Color(0xFFD8E4DE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4DB6AC),
    onPrimary = Color(0xFF00332C),
    primaryContainer = Color(0xFF004D40),
    onPrimaryContainer = Color(0xFFB2DFDB),
    secondary = Color(0xFF90CAF9),
    onSecondary = Color(0xFF0A2A4A),
    secondaryContainer = Color(0xFF17497A),
    onSecondaryContainer = Color(0xFFD6E4F7),
    tertiary = Color(0xFFFFB74D),
    onTertiary = Color(0xFF4A2A00),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFE1E8E4),
    surface = Color(0xFF0E1513),
    onSurface = Color(0xFFE1E8E4),
    surfaceVariant = Color(0xFF24312C),
    onSurfaceVariant = Color(0xFFBFC9C3),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8A968F),
    outlineVariant = Color(0xFF3E4A45),
    surfaceContainerLowest = Color(0xFF090F0D),
    surfaceContainerLow = Color(0xFF131B18),
    surfaceContainer = Color(0xFF18211D),
    surfaceContainerHigh = Color(0xFF1F2A25),
    surfaceContainerHighest = Color(0xFF27332D),
)

/**
 * Material 3 theme honoring the user's choices:
 *  - SYSTEM follows the device dark mode; LIGHT/DARK force it; AMOLED is a
 *    dark scheme with a true-black background (OLED pixels off) and
 *    dark-gray card surfaces + visible outlines for separation.
 *  - Dynamic (Material You) colors on Android 12+ when enabled, including
 *    in AMOLED mode (accents stay dynamic, background goes pure black).
 */
@Composable
fun AgGuardTheme(settings: UiSettings, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var colors = when {
        settings.dynamicColor && dynamicAvailable && dark -> dynamicDarkColorScheme(context)
        settings.dynamicColor && dynamicAvailable -> dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    if (settings.themeMode == ThemeMode.AMOLED) {
        // Pure-black background (OLED pixels off) but clearly separated
        // surfaces: cards sit on dark-gray fills with visible outlines,
        // otherwise everything melts into one black sheet. Every
        // surface/outline role below differs from the background.
        colors = colors.copy(
            background = Color.Black,
            onBackground = Color(0xFFE8E8E8),
            surface = Color(0xFF101010),
            onSurface = Color(0xFFE8E8E8),
            surfaceVariant = Color(0xFF1E1E1E),
            onSurfaceVariant = Color(0xFFBDBDBD),
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF141414),
            surfaceContainerHigh = Color(0xFF1C1C1C),
            surfaceContainerHighest = Color(0xFF242424),
            outline = Color(0xFF4A4A4A),
            outlineVariant = Color(0xFF2E2E2E),
        )
    }
    MaterialTheme(
        colorScheme = colors,
        shapes = AgGuardShapes,
        typography = AgGuardTypography,
        content = content,
    )
}

// Soft, consistent corners across cards, buttons and fields.
private val AgGuardShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

// Slightly roomier line heights: Arabic text and plain-language
// explanations stay readable at large system font scales.
private val AgGuardTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold,
    ),
    headlineSmall = TextStyle(
        fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
)
