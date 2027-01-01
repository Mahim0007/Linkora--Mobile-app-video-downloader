package app.linkora.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import app.linkora.BuildConfig
import app.linkora.R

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

/**
 * Figma type system as downloadable Google Fonts (no APK size cost):
 * Instrument Sans for UI text, JetBrains Mono for meta/size labels.
 * Fonts are fetched asynchronously through Play services; until they
 * arrive — and on devices without Play services — Compose falls back
 * to the system sans/mono, so nothing blocks or breaks offline.
 * Certificates: res/values/font_certs.xml (official compose-samples
 * copy). Instrument Sans ships weights 400-700 on Google Fonts, so
 * ExtraBold text matches to Bold instead of requesting a missing 800.
 */
@OptIn(ExperimentalTextApi::class)
private val googleFontProvider = GoogleFont.Provider(
    providerAuthority = "com.google.android.gms.fonts",
    providerPackage = "com.google.android.gms",
    certificates = R.array.com_google_android_gms_fonts_certs,
)

@OptIn(ExperimentalTextApi::class)
val InstrumentSans = FontFamily(
    Font(GoogleFont("Instrument Sans"), googleFontProvider, FontWeight.Normal),
    Font(GoogleFont("Instrument Sans"), googleFontProvider, FontWeight.Medium),
    Font(GoogleFont("Instrument Sans"), googleFontProvider, FontWeight.SemiBold),
    Font(GoogleFont("Instrument Sans"), googleFontProvider, FontWeight.Bold),
)

/** JetBrains Mono for meta/size labels (MonoFont call sites). */
@OptIn(ExperimentalTextApi::class)
val MonoFont = FontFamily(
    Font(GoogleFont("JetBrains Mono"), googleFontProvider, FontWeight.Normal),
    Font(GoogleFont("JetBrains Mono"), googleFontProvider, FontWeight.Medium),
    Font(GoogleFont("JetBrains Mono"), googleFontProvider, FontWeight.Bold),
)

/** Material typography with Instrument Sans and tabular numeric support. */
private val LinkoraTypography: Typography = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.copy(fontFamily = InstrumentSans),
        displayMedium = base.displayMedium.copy(fontFamily = InstrumentSans),
        displaySmall = base.displaySmall.copy(fontFamily = InstrumentSans),
        headlineLarge = base.headlineLarge.copy(fontFamily = InstrumentSans),
        headlineMedium = base.headlineMedium.copy(fontFamily = InstrumentSans),
        headlineSmall = base.headlineSmall.copy(fontFamily = InstrumentSans),
        titleLarge = base.titleLarge.copy(fontFamily = InstrumentSans),
        titleMedium = base.titleMedium.copy(fontFamily = InstrumentSans),
        titleSmall = base.titleSmall.copy(fontFamily = InstrumentSans),
        bodyLarge = base.bodyLarge.copy(fontFamily = InstrumentSans),
        bodyMedium = base.bodyMedium.copy(fontFamily = InstrumentSans),
        bodySmall = base.bodySmall.copy(fontFamily = InstrumentSans),
        labelLarge = base.labelLarge.copy(fontFamily = InstrumentSans),
        labelMedium = base.labelMedium.copy(fontFamily = InstrumentSans),
        labelSmall = base.labelSmall.copy(fontFamily = InstrumentSans),
    )
}

/** Tabular numbers + slashed zeros for speeds, percentages, sizes, and URLs. */
val TabularMonoFeatures = "tnum, zero"

// compositionLocalOf (not static): during the dark<->light animation the
// value changes every frame, and only composables that actually read the
// colors should recompose — not the whole tree.
val LocalLinkoraColors = compositionLocalOf { DarkColors }

enum class ThemeMode { DARK, LIGHT, SYSTEM }

/**
 * Smooth dark<->light transition: every design-token color animates to
 * its target over ~500ms instead of snapping, so toggling the theme in
 * the Home header or Settings cross-fades the whole app. On first
 * composition animateColorAsState starts at the target, so app launch
 * shows no animation. isDark flips immediately (it drives icon/branch
 * choices, not a color).
 */
@Composable
private fun animatedLinkoraColors(target: LinkoraColors): LinkoraColors {
    val spec = tween<Color>(durationMillis = 260, easing = FastOutSlowInEasing)
    val canvas by animateColorAsState(target.canvas, spec, label = "canvas")
    val surface by animateColorAsState(target.surface, spec, label = "surface")
    val raised by animateColorAsState(target.raised, spec, label = "raised")
    val subtle by animateColorAsState(target.subtle, spec, label = "subtle")
    val ink by animateColorAsState(target.ink, spec, label = "ink")
    val secondaryInk by animateColorAsState(target.secondaryInk, spec, label = "secondaryInk")
    val mutedInk by animateColorAsState(target.mutedInk, spec, label = "mutedInk")
    val accent by animateColorAsState(target.accent, spec, label = "accent")
    val accentSoft by animateColorAsState(target.accentSoft, spec, label = "accentSoft")
    val success by animateColorAsState(target.success, spec, label = "success")
    val onAccent by animateColorAsState(target.onAccent, spec, label = "onAccent")
    val border by animateColorAsState(target.border, spec, label = "border")
    return LinkoraColors(
        canvas = canvas, surface = surface, raised = raised, subtle = subtle,
        ink = ink, secondaryInk = secondaryInk, mutedInk = mutedInk,
        accent = accent, accentSoft = accentSoft, success = success,
        onAccent = onAccent, border = border, isDark = target.isDark,
    )
}

@Composable
fun LinkoraTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    // Animated token colors; the Material scheme below is built from the
    // same animated values so Material components cross-fade too.
    val colors = animatedLinkoraColors(if (dark) DarkColors else LightColors)
    val scheme = if (dark) darkColorScheme(
        primary = colors.accent, background = colors.canvas,
        surface = colors.surface, onBackground = colors.ink, onSurface = colors.ink,
    ) else lightColorScheme(
        primary = colors.accent, background = colors.canvas,
        surface = colors.surface, onBackground = colors.ink, onSurface = colors.ink,
    )
    // Same UI on every phone: the design is laid out for a
    // ~360dp-wide phone. On narrower screens the whole UI scales
    // down proportionally (instead of rows overflowing/clipping),
    // and the system font scale is clamped so a huge accessibility
    // font cannot break fixed-height controls - text still grows,
    // just within bounds the layout can absorb. Normal phones
    // (360dp+, default font) are completely unchanged.
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val widthDp = configuration.screenWidthDp
    // 32-bit-only layout calibration: older 32-bit phones (e.g. Samsung F13 with
    // One UI display zoom / large fontScale) push fixed-height rows and buttons
    // out of alignment. 64-bit builds stay 100% untouched.
    val uiScale = if (BuildConfig.IS_ARM32_BUILD) {
        when {
            widthDp in 1..359 -> (widthDp / 372f).coerceAtLeast(0.84f)
            widthDp in 360..400 -> 0.92f
            else -> 0.96f
        }
    } else if (widthDp in 1..359) {
        (widthDp / 360f).coerceAtLeast(0.85f)
    } else 1f
    val maxFontScale = if (BuildConfig.IS_ARM32_BUILD) 1.05f else 1.3f
    val adaptedDensity = Density(
        density = density.density * uiScale,
        fontScale = density.fontScale.coerceIn(0.85f, maxFontScale),
    )
    CompositionLocalProvider(
        LocalLinkoraColors provides colors,
        LocalDensity provides adaptedDensity,
    ) {
        MaterialTheme(colorScheme = scheme, typography = LinkoraTypography) {
            // Most Text() call sites set size/weight but no family;
            // this default style carries Instrument Sans into them
            // (explicit fontFamily = MonoFont still wins where set).
            ProvideTextStyle(TextStyle(fontFamily = InstrumentSans)) {
                content()
            }
        }
    }
}

object PlatformColors {
    val YouTube = Color(0xFFFF2D2D)
    val Instagram = Color(0xFFE1306C)
    val Facebook = Color(0xFF1877F2)
    val X = Color(0xFF9CA3AF)
    val Reddit = Color(0xFFFF4500)
    val TikTok = Color(0xFFFE2C55)
}
