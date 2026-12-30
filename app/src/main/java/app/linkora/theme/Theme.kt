package app.linkora.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/** Design tokens from Kaiser's Figma design system (Studio Graphite + Warm Paper). */
data class LinkoraColors(
    val canvas: Color,
    val surface: Color,
    val raised: Color,
    val subtle: Color,
    val ink: Color,
    val secondaryInk: Color,
    val mutedInk: Color,
    val accent: Color,          // Studio REC red
    val accentSoft: Color,
    val success: Color,
    val onAccent: Color,
    val border: Color,
    val isDark: Boolean,
)

val DarkColors = LinkoraColors(
    canvas = Color(0xFF101012),
    surface = Color(0xFF17171A),
    raised = Color(0xFF212126),
    subtle = Color(0xFF2A2A30),
    ink = Color(0xFFF4F4F5),
    secondaryInk = Color(0xFFA1A1AA),
    mutedInk = Color(0xFF82828D),
    accent = Color(0xFFF04438),
    accentSoft = Color(0xFF3A1714),
    success = Color(0xFF3ECF8E),
    onAccent = Color.White,
    border = Color(0xFF2A2A30),
    isDark = true,
)

val LightColors = LinkoraColors(
    canvas = Color(0xFFF6F5F2),   // Warm Paper
    surface = Color(0xFFFFFFFF),
    raised = Color(0xFFEFEEE9),
    subtle = Color(0xFFE7E5DE),
    ink = Color(0xFF17171A),
    secondaryInk = Color(0xFF55555E),
    mutedInk = Color(0xFF82828D),
    accent = Color(0xFFE0342B),
    accentSoft = Color(0xFFFDECEA),
    success = Color(0xFF12805C),
    onAccent = Color.White,
    border = Color(0xFFE3E1D9),
    isDark = false,
)

/** JetBrains Mono stand-in for meta/size labels until font files ship. */
val MonoFont = FontFamily.Monospace

val LocalLinkoraColors = staticCompositionLocalOf { DarkColors }

enum class ThemeMode { DARK, LIGHT, SYSTEM }

@Composable
fun LinkoraTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colors = if (dark) DarkColors else LightColors
    val scheme = if (dark) darkColorScheme(
        primary = colors.accent, background = colors.canvas,
        surface = colors.surface, onBackground = colors.ink, onSurface = colors.ink,
    ) else lightColorScheme(
        primary = colors.accent, background = colors.canvas,
        surface = colors.surface, onBackground = colors.ink, onSurface = colors.ink,
    )
    CompositionLocalProvider(LocalLinkoraColors provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

object PlatformColors {
    val YouTube = Color(0xFFFF2D2D)
    val Instagram = Color(0xFFE1306C)
    val Facebook = Color(0xFF1877F2)
    val X = Color(0xFF9CA3AF)
    val Reddit = Color(0xFFFF4500)
}
