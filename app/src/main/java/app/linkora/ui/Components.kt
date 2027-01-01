package app.linkora.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.BuildConfig
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.PlatformColors
import app.linkora.theme.TabularMonoFeatures
import coil.compose.AsyncImage

/**
 * Figma size style (D01-D03): one decimal under 100 MB ("28.4 MB",
 * "41.0 MB", "3.1 MB"), whole MB at/above ("142 MB", "318 MB").
 * Unknown size (0) renders as an em dash, never a fake number.
 */
fun figmaBytes(bytes: Long): String {
    if (bytes <= 0) return "\u2014"
    val mb = bytes / 1_000_000.0
    return when {
        mb >= 1000 -> "%.2f GB".format(mb / 1000)
        mb >= 100 -> "%.0f MB".format(mb)
        else -> "%.1f MB".format(mb)
    }
}

/**
 * Smoothly animated download progress (0f..1f). Progress ticks from
 * the engine arrive in jumps; this eases between them so the bar and
 * the percentage count up fluidly instead of snapping.
 */
@Composable
fun rememberAnimatedProgress(progress: Float): Float {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "downloadProgress",
    )
    return animated
}

/**
 * Beautiful downloading bar: eased fill, flowing red gradient with
 * moving diagonal shine stripes while active, and a glowing tip.
 * [indeterminate] shows a travelling segment (starting/preparing).
 */
@Composable
fun AnimatedDownloadBar(
    progress: Float,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    indeterminate: Boolean = false,
) {
    val c = LocalLinkoraColors.current
    val animated = rememberAnimatedProgress(if (indeterminate) 0f else progress)
    val transition = rememberInfiniteTransition(label = "downloadShimmer")
    val flow by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "downloadFlow",
    )
    val gradient = Brush.horizontalGradient(
        listOf(c.accent, Color(0xFFFF6B4A), Color(0xFFFF2D55), c.accent),
    )
    Box(
        modifier.fillMaxWidth().height(8.dp)
            .clip(RoundedCornerShape(999.dp)).background(c.raised),
    ) {
        if (indeterminate) {
            // Travelling segment: slides across and wraps around.
            Canvas(Modifier.matchParentSize()) {
                val segmentW = size.width * 0.32f
                val startX = flow * (size.width + segmentW) - segmentW
                drawRoundRect(
                    brush = gradient,
                    topLeft = Offset(startX, 0f),
                    size = Size(segmentW, size.height),
                    cornerRadius = CornerRadius(size.height / 2, size.height / 2),
                )
            }
        } else if (animated > 0.001f) {
            Box(
                Modifier.fillMaxHeight()
                    .fillMaxWidth(animated.coerceIn(0.02f, 1f))
                    .clip(RoundedCornerShape(999.dp))
                    .background(gradient),
            ) {
                if (active && animated < 1f) {
                    // Moving diagonal shine stripes over the fill.
                    Canvas(Modifier.matchParentSize()) {
                        val stripeW = 14.dp.toPx()
                        val gap = 26.dp.toPx()
                        val shift = flow * (stripeW + gap)
                        var x = -size.height - gap + shift
                        while (x < size.width) {
                            drawLine(
                                color = Color.White.copy(alpha = 0.28f),
                                start = Offset(x, size.height),
                                end = Offset(x + size.height, 0f),
                                strokeWidth = stripeW,
                                cap = StrokeCap.Round,
                            )
                            x += stripeW + gap
                        }
                    }
                }
            }
            if (active && animated in 0.02f..0.99f) {
                // Glowing tip at the leading edge.
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .fillMaxWidth(animated)
                        .height(8.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.9f)),
                    )
                }
            }
        }
    }
}

/**
 * Kaiser's Linkora logo: pink-red gradient rounded square, white
 * chain-link above a download arrow + tray. Drawn with Canvas so it
 * matches the supplied artwork at every size (header, splash, auth).
 */
@Composable
fun LogoMark(size: Int = 34) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size / 3.4).dp))
            .background(Brush.linearGradient(listOf(Color(0xFFFF2D55), Color(0xFFD81B60)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size((size * 0.78f).dp)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = w * 0.11f
            // Two interlocking chain links, rotated -45 degrees.
            rotate(-45f, pivot = Offset(w * 0.5f, h * 0.34f)) {
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(w * 0.08f, h * 0.16f),
                    size = Size(w * 0.52f, h * 0.36f),
                    cornerRadius = CornerRadius(h * 0.18f, h * 0.18f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(w * 0.40f, h * 0.16f),
                    size = Size(w * 0.52f, h * 0.36f),
                    cornerRadius = CornerRadius(h * 0.18f, h * 0.18f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            // Download arrow.
            val arrow = Path().apply {
                moveTo(w * 0.44f, h * 0.52f)
                lineTo(w * 0.56f, h * 0.52f)
                lineTo(w * 0.56f, h * 0.68f)
                lineTo(w * 0.66f, h * 0.68f)
                lineTo(w * 0.50f, h * 0.84f)
                lineTo(w * 0.34f, h * 0.68f)
                lineTo(w * 0.44f, h * 0.68f)
                close()
            }
            drawPath(arrow, Color.White)
            // Tray.
            val tray = Path().apply {
                moveTo(w * 0.16f, h * 0.78f)
                lineTo(w * 0.16f, h * 0.92f)
                quadraticTo(w * 0.16f, h * 0.98f, w * 0.24f, h * 0.98f)
                lineTo(w * 0.76f, h * 0.98f)
                quadraticTo(w * 0.84f, h * 0.98f, w * 0.84f, h * 0.92f)
                lineTo(w * 0.84f, h * 0.78f)
            }
            drawPath(tray, Color.White, style = Stroke(width = stroke, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    val c = LocalLinkoraColors.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LogoMark(34)
        Spacer(Modifier.width(10.dp))
        Text(
            "Linkora", color = c.ink, fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

fun platformColor(p: Platform): Color = when (p) {
    Platform.YOUTUBE -> PlatformColors.YouTube
    Platform.INSTAGRAM -> PlatformColors.Instagram
    Platform.FACEBOOK -> PlatformColors.Facebook
    Platform.X -> PlatformColors.X
    Platform.REDDIT -> PlatformColors.Reddit
    Platform.TIKTOK -> PlatformColors.TikTok
    Platform.UNKNOWN -> Color.Gray
}

/** Bitrate parsed from a stored audio label ("MP3 - 320 kbps" -> 320). */
fun audioBitrateKbps(item: DownloadItem): Int? =
    Regex("""(\d+)\s*(?:kbps|k\b)""", RegexOption.IGNORE_CASE)
        .find(item.formatLabel)?.groupValues?.get(1)?.toIntOrNull()

/**
 * Figma display format ("1080p MP4", "MP3 320k", "M4A 256k") derived
 * from the stored resolver label ("Full HD", "MP3 - 320 kbps", ...),
 * which is kept untouched in the database.
 */
fun displayFormat(item: DownloadItem): String {
    val ext = item.ext.uppercase().ifBlank {
        if (item.kind == MediaKind.AUDIO) "MP3" else "MP4"
    }
    if (item.kind == MediaKind.AUDIO) {
        val kbps = audioBitrateKbps(item)
        return if (kbps != null) "$ext ${kbps}k" else ext
    }
    val height = Regex("""(\d{3,4})p""").find(item.formatLabel)?.groupValues?.get(1)
        ?: when {
            item.formatLabel.contains("4K", true) -> "2160"
            item.formatLabel.contains("2K", true) -> "1440"
            item.formatLabel.contains("Full HD", true) -> "1080"
            item.formatLabel.contains("Standard HD", true) -> "720"
            item.formatLabel.contains("SD", true) -> "480"
            else -> null
        }
    return if (height != null) "${height}p $ext" else ext
}

/**
 * Brand glyph drawn with Canvas (no binary assets can be pushed):
 * YouTube play button, Instagram camera, Facebook "f", X, Reddit alien.
 */
@Composable
fun PlatformGlyph(platform: Platform, size: Int = 20) {
    Canvas(Modifier.size(size.dp)) {
        val w = this.size.width
        val h = this.size.height
        when (platform) {
            Platform.YOUTUBE -> {
                drawRoundRect(
                    color = Color(0xFFFF0000),
                    topLeft = Offset(w * 0.02f, h * 0.14f),
                    size = Size(w * 0.96f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
                )
                val tri = Path().apply {
                    moveTo(w * 0.42f, h * 0.34f)
                    lineTo(w * 0.42f, h * 0.66f)
                    lineTo(w * 0.68f, h * 0.50f)
                    close()
                }
                drawPath(tri, Color.White)
            }
            Platform.INSTAGRAM -> {
                drawRoundRect(
                    brush = Brush.linearGradient(
                        listOf(Color(0xFF833AB4), Color(0xFFFD1D1D), Color(0xFFFCAF45)),
                        start = Offset(0f, h), end = Offset(w, 0f),
                    ),
                    topLeft = Offset(w * 0.04f, h * 0.04f),
                    size = Size(w * 0.92f, h * 0.92f),
                    cornerRadius = CornerRadius(w * 0.28f, w * 0.28f),
                )
                val sw = w * 0.09f
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(w * 0.22f, h * 0.22f),
                    size = Size(w * 0.56f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.18f, w * 0.18f),
                    style = Stroke(width = sw),
                )
                drawCircle(
                    color = Color.White, radius = w * 0.15f,
                    center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = sw),
                )
                drawCircle(Color.White, radius = w * 0.055f, center = Offset(w * 0.68f, h * 0.32f))
            }
            Platform.FACEBOOK -> {
                drawCircle(Color(0xFF1877F2), radius = w * 0.48f, center = Offset(w * 0.5f, h * 0.5f))
                // White lowercase "f": stem, top hook, crossbar.
                val f = Path().apply {
                    moveTo(w * 0.58f, h * 0.92f)
                    lineTo(w * 0.58f, h * 0.52f)
                    lineTo(w * 0.72f, h * 0.52f)
                    lineTo(w * 0.74f, h * 0.38f)
                    lineTo(w * 0.58f, h * 0.38f)
                    lineTo(w * 0.58f, h * 0.32f)
                    quadraticTo(w * 0.58f, h * 0.24f, w * 0.68f, h * 0.24f)
                    lineTo(w * 0.78f, h * 0.24f)
                    lineTo(w * 0.78f, h * 0.12f)
                    lineTo(w * 0.64f, h * 0.12f)
                    quadraticTo(w * 0.42f, h * 0.12f, w * 0.42f, h * 0.34f)
                    lineTo(w * 0.42f, h * 0.38f)
                    lineTo(w * 0.30f, h * 0.38f)
                    lineTo(w * 0.30f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.92f)
                    close()
                }
                drawPath(f, Color.White)
            }
            Platform.X -> {
                drawRoundRect(
                    color = Color(0xFF000000),
                    topLeft = Offset(w * 0.04f, h * 0.04f),
                    size = Size(w * 0.92f, h * 0.92f),
                    cornerRadius = CornerRadius(w * 0.24f, w * 0.24f),
                )
                val sw = w * 0.13f
                drawLine(Color.White, Offset(w * 0.28f, h * 0.26f), Offset(w * 0.72f, h * 0.74f), sw, StrokeCap.Round)
                drawLine(Color.White, Offset(w * 0.72f, h * 0.26f), Offset(w * 0.28f, h * 0.74f), sw, StrokeCap.Round)
            }
            Platform.REDDIT -> {
                drawCircle(Color(0xFFFF4500), radius = w * 0.48f, center = Offset(w * 0.5f, h * 0.5f))
                // Antenna + tip.
                drawLine(Color.White, Offset(w * 0.52f, h * 0.34f), Offset(w * 0.72f, h * 0.20f), w * 0.07f, StrokeCap.Round)
                drawCircle(Color.White, radius = w * 0.09f, center = Offset(w * 0.76f, h * 0.18f))
                // Ears.
                drawCircle(Color.White, radius = w * 0.11f, center = Offset(w * 0.20f, h * 0.52f))
                drawCircle(Color.White, radius = w * 0.11f, center = Offset(w * 0.80f, h * 0.52f))
                // Head.
                drawOval(
                    color = Color.White,
                    topLeft = Offset(w * 0.20f, h * 0.34f),
                    size = Size(w * 0.60f, h * 0.46f),
                )
                // Eyes + smile.
                drawCircle(Color(0xFFFF4500), radius = w * 0.065f, center = Offset(w * 0.38f, h * 0.55f))
                drawCircle(Color(0xFFFF4500), radius = w * 0.065f, center = Offset(w * 0.62f, h * 0.55f))
                drawArc(
                    color = Color(0xFFFF4500), startAngle = 20f, sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(w * 0.36f, h * 0.52f),
                    size = Size(w * 0.28f, h * 0.22f),
                    style = Stroke(width = w * 0.06f, cap = StrokeCap.Round),
                )
            }
            Platform.TIKTOK -> {
                drawRoundRect(
                    color = Color(0xFF010101),
                    topLeft = Offset(w * 0.04f, h * 0.04f),
                    size = Size(w * 0.92f, h * 0.92f),
                    cornerRadius = CornerRadius(w * 0.24f, w * 0.24f),
                )
                // Stylised musical note: cyan + pink offset layers, white on top.
                fun drawNote(dx: Float, dy: Float, color: Color) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(w * (0.56f + dx), h * (0.18f + dy)),
                        size = Size(w * 0.11f, h * 0.52f),
                        cornerRadius = CornerRadius(w * 0.055f, w * 0.055f),
                    )
                    drawCircle(
                        color = color, radius = w * 0.155f,
                        center = Offset(w * (0.42f + dx), h * (0.70f + dy)),
                    )
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(w * (0.56f + dx), h * (0.18f + dy)),
                        size = Size(w * 0.22f, h * 0.11f),
                        cornerRadius = CornerRadius(w * 0.055f, w * 0.055f),
                    )
                }
                drawNote(-0.055f, -0.03f, Color(0xFF25F4EE))
                drawNote(0.045f, 0.03f, Color(0xFFFE2C55))
                drawNote(0f, 0f, Color.White)
            }
            Platform.UNKNOWN -> {
                drawCircle(Color.Gray, radius = w * 0.42f, center = Offset(w * 0.5f, h * 0.5f))
            }
        }
    }
}

@Composable
fun PlatformBadge(platform: Platform, compact: Boolean = false) {
    val color = platformColor(platform)
    Row(
        Modifier.clip(RoundedCornerShape(11.dp))
            .background(color.copy(alpha = 0.13f))
            .border(1.dp, color.copy(alpha = 0.28f), RoundedCornerShape(11.dp))
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformGlyph(platform, size = if (compact) 18 else 20)
        Spacer(Modifier.width(6.dp))
        Text(
            platform.label, color = color,
            fontSize = if (compact) 12.sp else 12.5.sp,
            fontWeight = FontWeight.Bold, maxLines = 1,
        )
    }
}

@Composable
fun Thumb(url: String?, kind: MediaKind, modifier: Modifier = Modifier, corner: Int = 14) {
    val c = LocalLinkoraColors.current
    var loaded by remember(url) { mutableStateOf(false) }
    Box(
        modifier.clip(RoundedCornerShape(corner.dp))
            .background(Brush.linearGradient(listOf(c.raised, c.subtle))),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            // Placeholder while loading, and the fallback if the
            // thumbnail URL is dead (previously a blank gradient).
            Icon(
                if (kind == MediaKind.AUDIO) Icons.Filled.MusicNote else Icons.Filled.PlayArrow,
                contentDescription = null, tint = c.secondaryInk,
                modifier = Modifier.size(26.dp),
            )
        }
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url, contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}

enum class Tab(val label: String) { GRAB("Grab"), LIBRARY("Library"), PLAYER("Player") }

@Composable
fun BottomNav(current: Tab, onSelect: (Tab) -> Unit) {
    val c = LocalLinkoraColors.current
    Column(Modifier.fillMaxWidth().background(c.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
        val navHorizontalPad = if (BuildConfig.IS_ARM32_BUILD) 16.dp else 24.dp
        val navVerticalPad = if (BuildConfig.IS_ARM32_BUILD) 8.dp else 10.dp
        BoxWithConstraints(
            Modifier.fillMaxWidth()
                .padding(horizontal = navHorizontalPad, vertical = navVerticalPad),
        ) {
            val tabWidth = maxWidth / Tab.entries.size
            // Sliding indicator pill: springs to the selected tab.
            val pillOffset by animateDpAsState(
                targetValue = tabWidth * current.ordinal,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "navPill",
            )
            val pillHeight = if (BuildConfig.IS_ARM32_BUILD) 56.dp else 52.dp
            Box(
                Modifier.offset(x = pillOffset.coerceIn(0.dp, tabWidth * (Tab.entries.size - 1)))
                    .width(tabWidth).height(pillHeight)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.raised),
            )
            Row(Modifier.fillMaxWidth()) {
                Tab.entries.forEach { tab ->
                    val selected = tab == current
                    // Icon pops with a little bounce when selected.
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.18f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "navIcon",
                    )
                    val iconTint by animateColorAsState(
                        if (selected) c.accent else c.mutedInk,
                        tween(250), label = "navTint",
                    )
                    val labelColor by animateColorAsState(
                        if (selected) c.ink else c.mutedInk,
                        tween(250), label = "navLabel",
                    )
                    Column(
                        Modifier.weight(1f).heightIn(min = pillHeight)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelect(tab) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            when (tab) {
                                Tab.GRAB -> Icons.Filled.Download
                                Tab.LIBRARY -> Icons.Filled.LibraryMusic
                                Tab.PLAYER -> Icons.Filled.MusicNote
                            },
                            contentDescription = tab.label,
                            tint = iconTint,
                            modifier = Modifier.size(if (BuildConfig.IS_ARM32_BUILD) 22.dp else 24.dp).scale(iconScale),
                        )
                        Text(
                            tab.label, fontSize = 12.sp, maxLines = 1, softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            color = labelColor,
                            fontWeight = if (selected) FontWeight.Bold
                                else FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Saved-file row. [selected] = null hides the selection circle (normal mode);
 * true/false shows it (multi-select mode). [onLongClick] enters multi-select.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DownloadRow(
    item: DownloadItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    trailing: @Composable () -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(18.dp))
            .then(
                if (selected == true)
                    Modifier.border(1.5.dp, c.accent, RoundedCornerShape(18.dp))
                else Modifier
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            Box(
                Modifier.size(26.dp).clip(CircleShape)
                    .background(if (selected) c.accent else c.raised)
                    .border(
                        1.dp, if (selected) c.accent else c.border, CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(Icons.Filled.Check, "Selected", tint = c.onAccent,
                        modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
        }
        Thumb(item.thumbnailUrl ?: youtubeThumbnailUrl(item.url), item.kind, Modifier.size(52.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title, color = c.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "${item.platform.label} · ${displayFormat(item)} · ${figmaBytes(item.totalBytes)}",
                color = c.secondaryInk, fontSize = 12.5.sp, fontFamily = MonoFont,
                style = TextStyle(fontFeatureSettings = TabularMonoFeatures),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (item.state == app.linkora.data.DownloadState.FAILED &&
                !item.error.isNullOrBlank()
            ) {
                Spacer(Modifier.height(2.dp))
                Text(
                    item.error, color = c.accent, fontSize = 12.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

@Composable
fun PrimaryButton(
    text: String, enabled: Boolean = true,
    showDownloadIcon: Boolean = false,
    disabledReason: String? = null,
    onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "primaryBtnScale",
    )
    val debouncedClick = rememberDebouncedClick {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
    }
    val shape = RoundedCornerShape(16.dp)
    val labelColor = if (enabled) c.onAccent else c.mutedInk
    val displayText = if (!enabled && !disabledReason.isNullOrBlank()) disabledReason else text
    Box(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(
                if (enabled) Modifier.shadow(
                    elevation = 10.dp,
                    shape = shape,
                    ambientColor = c.accent.copy(alpha = 0.45f),
                    spotColor = c.accent.copy(alpha = 0.55f),
                ) else Modifier
            )
            .clip(shape)
            .background(if (enabled) c.accent else c.subtle)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = debouncedClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showDownloadIcon && enabled) {
                Icon(Icons.Filled.Download, null, tint = labelColor,
                    modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                displayText, color = labelColor, fontSize = if (!enabled && !disabledReason.isNullOrBlank()) 14.5.sp else 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Design D01: white Download button with dark text on the media card. */
@Composable
fun WhiteButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "whiteBtnScale",
    )
    val debouncedClick = rememberDebouncedClick {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
    }
    Box(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) c.ink else c.subtle)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = debouncedClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Download, null, tint = c.canvas,
                modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text, color = c.canvas, fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---- Reusable tactile, motion & loading primitives ----

/** Prevents accidental double-taps from triggering duplicate downloads/actions. */
@Composable
fun rememberDebouncedClick(windowMs: Long = 450L, action: () -> Unit): () -> Unit {
    val lastClickMs = remember { mutableLongStateOf(0L) }
    return remember(action, windowMs) {
        {
            val now = System.currentTimeMillis()
            if (now - lastClickMs.longValue >= windowMs) {
                lastClickMs.longValue = now
                action()
            }
        }
    }
}

/** Soft radial ambient glow behind hero/header elements (eased alpha falloff). */
fun Modifier.ambientGlow(color: Color, alpha: Float = 0.14f): Modifier = this.drawBehind {
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = alpha), Color.Transparent),
            center = Offset(size.width * 0.5f, size.height * 0.25f),
            radius = size.maxDimension * 0.68f,
        ),
        radius = size.maxDimension * 0.68f,
        center = Offset(size.width * 0.5f, size.height * 0.25f),
    )
}

/** Damped horizontal shake for error cards so failure feels unmistakable. */
@Composable
fun Modifier.shakeOnError(key: Any): Modifier {
    val offsetX = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        listOf(-12f, 10f, -7f, 5f, -2f, 0f).forEach { target ->
            offsetX.animateTo(target, tween(durationMillis = 42, easing = FastOutSlowInEasing))
        }
    }
    return this.graphicsLayer { translationX = offsetX.value }
}

/** Animated skeleton shimmer placeholder matching real content layout. */
@Composable
fun SkeletonShimmerBox(modifier: Modifier = Modifier, corner: Int = 10) {
    val c = LocalLinkoraColors.current
    val transition = rememberInfiniteTransition(label = "skeletonShimmer")
    val shift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "skeletonShift",
    )
    Box(
        modifier
            .clip(RoundedCornerShape(corner.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(c.raised, c.subtle.copy(alpha = 0.9f), c.raised),
                    start = Offset(shift * 600f - 300f, 0f),
                    end = Offset(shift * 600f, 0f),
                )
            )
    )
}

/** Copy-to-check control: flips briefly to a green checkmark + "Copied!". */
@Composable
fun CopyCheckButton(
    textToCopy: String,
    label: String = "Copy",
    modifier: Modifier = Modifier,
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var copied by remember(textToCopy) { mutableStateOf(false) }
    val pulse = remember { Animatable(1f) }

    LaunchedEffect(copied) {
        if (copied) {
            // Rule 76: crisp pulse-to-confirm spring on success.
            pulse.snapTo(1.12f)
            pulse.animateTo(
                1f,
                spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            )
            delay(1_800)
            copied = false
        }
    }

    Row(
        modifier
            .graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }
            .clip(RoundedCornerShape(12.dp))
            .background(if (copied) c.success.copy(alpha = 0.16f) else c.raised)
            .border(1.dp, if (copied) c.success.copy(alpha = 0.45f) else c.border, RoundedCornerShape(12.dp))
            .clickable {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Linkora", textToCopy))
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                copied = true
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = copied,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
            label = "copyCheck",
        ) { done ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (done) Icons.Filled.Check else Icons.Filled.ContentCopy,
                    contentDescription = if (done) "Copied" else label,
                    tint = if (done) c.success else c.ink,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (done) "Copied!" else label,
                    color = if (done) c.success else c.ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/** Undo toast banner with a live circular countdown ring and swipe-to-dismiss. */
@Composable
fun UndoToastBanner(
    message: String,
    durationMs: Long = 4_000L,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalLinkoraColors.current
    val progress = remember(message, durationMs) { Animatable(1f) }
    var dragOffsetX by remember(message) { mutableFloatStateOf(0f) }

    LaunchedEffect(message, durationMs) {
        progress.snapTo(1f)
        progress.animateTo(0f, tween(durationMs.toInt(), easing = LinearEasing))
        onDismiss()
    }

    Row(
        modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = dragOffsetX }
            .pointerInput(message) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (kotlin.math.abs(dragOffsetX) > 120f) onDismiss()
                        else dragOffsetX = 0f
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        dragOffsetX += dragAmount
                    },
                )
            }
            .shadow(12.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .border(1.dp, c.border, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(22.dp)) {
            val stroke = 2.5.dp.toPx()
            drawArc(
                color = c.border,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = c.accent,
                startAngle = -90f,
                sweepAngle = 360f * progress.value,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            message,
            color = c.ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            "Undo",
            color = c.accent,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { onUndo() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** Press-and-hold destructive confirmation control (prevents accidental permanent deletes). */
@Composable
fun HoldToConfirmButton(
    text: String,
    holdMs: Long = 900L,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalLinkoraColors.current
    val haptic = LocalHapticFeedback.current
    var holding by remember { mutableStateOf(false) }
    val fill = remember { Animatable(0f) }

    LaunchedEffect(holding) {
        if (holding) {
            fill.animateTo(1f, tween(holdMs.toInt(), easing = LinearEasing))
            if (holding) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                holding = false
                fill.snapTo(0f)
                onConfirmed()
            }
        } else {
            fill.animateTo(0f, tween(160, easing = FastOutSlowInEasing))
        }
    }

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.accentSoft)
            .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        holding = true
                        tryAwaitRelease()
                        holding = false
                    }
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (fill.value > 0.01f) {
            Box(
                Modifier.align(Alignment.CenterStart)
                    .fillMaxWidth(fill.value.coerceIn(0f, 1f))
                    .height(48.dp)
                    .background(c.accent)
            )
        }
        Text(
            if (holding) "Keep holding…" else text,
            color = if (fill.value > 0.55f) c.onAccent else c.accent,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, actionColor: Color? = null, onAction: (() -> Unit)? = null) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, color = c.ink, fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            Text(action, color = actionColor ?: c.secondaryInk, fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .then(
                        onAction?.let { handler ->
                            Modifier.clickable { handler() }
                        } ?: Modifier
                    )
                    .padding(6.dp))
        }
    }
}

/**
 * Rule 14 + Website cinema background: ultra-lightweight Compose Canvas
 * wave ribbons + floating bokeh dots (zero blur, ~24 segments per path,
 * 0 KB APK cost). Runs smoothly at 60fps even on 2-3 GB RAM phones and
 * stops cleanly when [enabled] is false or the composable leaves screen.
 */
@Composable
fun AmbientWaveBackground(
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val c = LocalLinkoraColors.current
    val transition = rememberInfiniteTransition(label = "ambientWaves")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ambientPhase",
    )
    val waveA = remember { Path() }
    val waveB = remember { Path() }
    val waveC = remember { Path() }
    val linePath = remember { Path() }
    val dots = remember {
        listOf(
            Triple(0.14f, 0.20f, 5.5f),
            Triple(0.82f, 0.16f, 4.5f),
            Triple(0.28f, 0.44f, 3.8f),
            Triple(0.74f, 0.48f, 6.0f),
            Triple(0.18f, 0.72f, 4.2f),
            Triple(0.88f, 0.76f, 5.0f),
            Triple(0.52f, 0.26f, 3.5f),
            Triple(0.46f, 0.84f, 4.8f),
            Triple(0.64f, 0.62f, 3.6f),
            Triple(0.08f, 0.56f, 4.0f),
        )
    }
    val alphaScale = if (c.isDark) 1f else 0.72f
    val colorA = c.accent.copy(alpha = 0.14f * alphaScale)
    val colorB = Color(0xFFFF2D55).copy(alpha = 0.10f * alphaScale)
    val colorC = Color(0xFF1877F2).copy(alpha = 0.08f * alphaScale)
    val strokeColor = Color(0xFFFF2D55).copy(alpha = 0.16f * alphaScale)
    val dotColors = remember(c.accent, c.success) {
        listOf(c.accent, Color(0xFFFF2D55), Color(0xFFE1306C), Color(0xFF1877F2), c.success)
    }

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val steps = 20
        val dx = w / steps

        fun drawRibbon(path: Path, yBase: Float, amp: Float, freq: Float, pOffset: Float, fill: Color) {
            path.reset()
            path.moveTo(0f, h)
            for (i in 0..steps) {
                val x = i * dx
                val y = yBase +
                    sin(i * freq + phase + pOffset) * amp +
                    cos(i * freq * 0.55f - phase * 1f + pOffset) * (amp * 0.45f)
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(
                path = path,
                brush = Brush.verticalGradient(
                    colors = listOf(fill, Color.Transparent),
                    startY = yBase - amp,
                    endY = h,
                ),
            )
        }

        drawRibbon(waveA, h * 0.56f, h * 0.036f, 0.42f, 0f, colorA)
        drawRibbon(waveB, h * 0.68f, h * 0.030f, 0.52f, 1.9f, colorB)
        drawRibbon(waveC, h * 0.80f, h * 0.024f, 0.36f, 3.6f, colorC)

        // Subtle horizontal signal line.
        linePath.reset()
        for (i in 0..steps) {
            val x = i * dx
            val y = h * 0.44f + sin(i * 0.48f + phase) * (h * 0.018f)
            if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
        }
        drawPath(linePath, color = strokeColor, style = Stroke(width = 1.4.dp.toPx()))

        // Soft floating bokeh particles.
        dots.forEachIndexed { idx, (bx, by, radiusDp) ->
            val driftX = sin(phase + idx * 0.8f) * 14.dp.toPx()
            val driftY = cos(phase + idx * 1.1f) * 10.dp.toPx()
            val cx = (bx * w + driftX).coerceIn(0f, w)
            val cy = (by * h + driftY).coerceIn(0f, h)
            val dotAlpha = (0.14f + 0.14f * (0.5f + 0.5f * sin(phase * 2f + idx))) * alphaScale
            drawCircle(
                color = dotColors[idx % dotColors.size].copy(alpha = dotAlpha),
                radius = radiusDp.dp.toPx(),
                center = Offset(cx, cy),
            )
        }
    }
}

/** Rule 77: crossfade + subtle scale & rotation on theme icon switch. */
@Composable
fun ThemeToggleIcon(isDark: Boolean, tint: Color, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = isDark,
        transitionSpec = {
            (fadeIn(tween(180)) + androidx.compose.animation.scaleIn(initialScale = 0.72f, animationSpec = tween(220))) togetherWith
                (fadeOut(tween(140)) + androidx.compose.animation.scaleOut(targetScale = 0.72f, animationSpec = tween(160)))
        },
        label = "themeIconSwap",
    ) { dark ->
        Icon(
            if (dark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
            contentDescription = if (dark) "Switch to light mode" else "Switch to dark mode",
            tint = tint,
            modifier = modifier,
        )
    }
}

/** Rule 93: soft shimmer sweep across loading status text. */
@Composable
fun ShimmerStatusText(
    text: String,
    fontSize: androidx.compose.ui.unit.TextUnit = 14.5.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    modifier: Modifier = Modifier,
) {
    val c = LocalLinkoraColors.current
    val transition = rememberInfiniteTransition(label = "textShimmer")
    val shift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "textShimmerShift",
    )
    Text(
        text = text,
        style = TextStyle(
            brush = Brush.linearGradient(
                colors = listOf(c.ink.copy(alpha = 0.55f), c.ink, c.accent, c.ink.copy(alpha = 0.55f)),
                start = Offset(shift * 500f - 250f, 0f),
                end = Offset(shift * 500f, 0f),
            ),
            fontSize = fontSize,
            fontWeight = fontWeight,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Rule 101: slide-to-confirm control for irreversible destructive actions. */
@Composable
fun SlideToConfirmButton(
    text: String,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalLinkoraColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val thumbSize = 46.dp
    val thumbPx = with(density) { thumbSize.toPx() }
    val padPx = with(density) { 4.dp.toPx() }
    var dragX by remember { mutableFloatStateOf(0f) }
    var confirmed by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.accentSoft)
            .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackW = with(density) { maxWidth.toPx() }
        val maxDrag = (trackW - thumbPx - padPx * 2).coerceAtLeast(1f)
        val fraction = (dragX / maxDrag).coerceIn(0f, 1f)
        val animatedDrag by animateFloatAsState(
            targetValue = dragX,
            animationSpec = if (dragX == 0f) spring(dampingRatio = 0.78f, stiffness = 420f)
                            else tween(0),
            label = "slideDrag",
        )

        if (fraction > 0.01f) {
            Box(
                Modifier.fillMaxHeight()
                    .fillMaxWidth((fraction * 0.94f + 0.06f).coerceIn(0f, 1f))
                    .background(c.accent.copy(alpha = 0.25f + fraction * 0.70f)),
            )
        }
        Text(
            if (confirmed) "Deleting…" else text,
            color = if (fraction > 0.55f) c.onAccent else c.accent,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 52.dp),
        )
        Box(
            Modifier
                .offset { IntOffset((padPx + animatedDrag).roundToInt(), 0) }
                .size(thumbSize)
                .clip(RoundedCornerShape(12.dp))
                .background(if (confirmed) c.success else c.accent)
                .pointerInput(maxDrag, confirmed) {
                    if (confirmed) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (dragX >= maxDrag * 0.85f) {
                                confirmed = true
                                dragX = maxDrag
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onConfirmed()
                            } else {
                                dragX = 0f
                            }
                        },
                        onDragCancel = { dragX = 0f },
                        onHorizontalDrag = { _, delta ->
                            dragX = (dragX + delta).coerceIn(0f, maxDrag)
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (confirmed) Icons.Filled.Check else Icons.Filled.ChevronRight,
                contentDescription = text,
                tint = c.onAccent,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
