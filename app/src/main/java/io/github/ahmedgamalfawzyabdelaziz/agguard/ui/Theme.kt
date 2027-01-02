package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// Fixed teal-navy identity in both modes (never Material You). Light
// accents are darkened until normal text on the background and on card
// containers, and white text on the accents themselves, all clear the
// WCAG AA 4.5:1 contrast floor (measured, not eyeballed).
private val LightColors = lightColorScheme(
    primary = Color(0xFF026A94),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB2DFDB),
    onPrimaryContainer = Color(0xFF00251F),
    secondary = Color(0xFF0A7550),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6E4F7),
    onSecondaryContainer = Color(0xFF0A2A4A),
    tertiary = Color(0xFFA34D08),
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
    primary = Color(0xFF22C8F5),
    onPrimary = Color(0xFF04222E),
    primaryContainer = Color(0xFF123A4A),
    onPrimaryContainer = Color(0xFFBDEFFF),
    secondary = Color(0xFF2EE6A8),
    onSecondary = Color(0xFF04301F),
    secondaryContainer = Color(0xFF0E3D2C),
    onSecondaryContainer = Color(0xFFB9F5DC),
    tertiary = Color(0xFF2EE6A8),
    onTertiary = Color(0xFF04301F),
    background = Color(0xFF071826),
    onBackground = Color(0xFFF4FAFF),
    surface = Color(0xFF0A2233),
    onSurface = Color(0xFFF4FAFF),
    surfaceVariant = Color(0xFF122A3D),
    onSurfaceVariant = Color(0xFF9FB3C8),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF2A4A5E),
    outlineVariant = Color(0xFF1D3A4D),
    surfaceContainerLowest = Color(0xFF040D16),
    surfaceContainerLow = Color(0xFF0A2233),
    surfaceContainer = Color(0xFF0E2A3F),
    surfaceContainerHigh = Color(0xFF12334B),
    surfaceContainerHighest = Color(0xFF173D57),
)

/**
 * Material 3 theme honoring the user's choices:
 *  - SYSTEM follows the device dark mode; LIGHT/DARK force it; AMOLED is a
 *    dark scheme with a true-black background (OLED pixels off) and
 *    dark-gray card surfaces + visible outlines for separation.
 *  - Dynamic color is deliberately NOT applied: the fixed brand
 *    identity washed out under it (user report). The stored
 *    preference is kept only for settings/backup compatibility.
 */
@Composable
fun AgGuardTheme(settings: UiSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    // Brand identity on every page: Material You washed the neon home
    // style out (user report), so dynamic color no longer overrides it.
    var colors = if (dark) DarkColors else LightColors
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
    // Status/navigation bar icons follow the IN-APP theme choice, not
    // the phone theme: light app on a dark phone (or the reverse) left
    // white-on-light / dark-on-dark icons that nearly vanished.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    // In-app font size multiplies the system font scale; layout dp
    // density is untouched. DEFAULT (factor exactly 1.0) provides the
    // ambient density unchanged, so default rendering is identical.
    // No silent cap: the largest choice on the largest system scale
    // is the user's explicit choice, and layouts stack/wrap for it.
    val ambientDensity = LocalDensity.current
    val density = if (settings.fontSize == AppFontSize.DEFAULT) {
        ambientDensity
    } else {
        Density(
            density = ambientDensity.density,
            fontScale = ambientDensity.fontScale * settings.fontSize.factor,
        )
    }
    CompositionLocalProvider(LocalDensity provides density) {
        MaterialTheme(
            colorScheme = colors,
            shapes = AgGuardShapes,
            typography = AgGuardTypography,
            content = content,
        )
    }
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
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
)
