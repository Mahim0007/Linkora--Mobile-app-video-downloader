package app.linkora.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.PlatformColors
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
fun Wordmark() {
    val c = LocalLinkoraColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        LogoMark(34)
        Spacer(Modifier.width(10.dp))
        Text("Linkora", color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
    }
}

fun platformColor(p: Platform): Color = when (p) {
    Platform.YOUTUBE -> PlatformColors.YouTube
    Platform.INSTAGRAM -> PlatformColors.Instagram
    Platform.FACEBOOK -> PlatformColors.Facebook
    Platform.X -> PlatformColors.X
    Platform.REDDIT -> PlatformColors.Reddit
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

@Composable
fun PlatformBadge(platform: Platform, compact: Boolean = false) {
    val color = platformColor(platform)
    val label = when (platform) {
        Platform.YOUTUBE -> if (compact) "YT" else "YouTube"
        Platform.INSTAGRAM -> if (compact) "IG" else "Instagram"
        Platform.FACEBOOK -> if (compact) "FB" else "Facebook"
        else -> platform.label
    }
    Row(
        Modifier.clip(RoundedCornerShape(9.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Thumb(url: String?, kind: MediaKind, modifier: Modifier = Modifier, corner: Int = 14) {
    val c = LocalLinkoraColors.current
    Box(
        modifier.clip(RoundedCornerShape(corner.dp))
            .background(Brush.linearGradient(listOf(c.raised, c.subtle))),
        contentAlignment = Alignment.Center,
    ) {
        if (!url.isNullOrBlank()) {
            // Coil loads the (https) thumbnail; the placeholder icon is
            // only for when there is no image at all, never overlaid.
            AsyncImage(
                model = url, contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(
                if (kind == MediaKind.AUDIO) Icons.Filled.MusicNote else Icons.Filled.PlayArrow,
                contentDescription = null, tint = c.secondaryInk,
                modifier = Modifier.size(26.dp),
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
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
        Tab.entries.forEach { tab ->
            val selected = tab == current
            Column(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(if (selected) c.raised else Color.Transparent)
                    .clickable { onSelect(tab) }
                    .padding(horizontal = 22.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    when (tab) {
                        Tab.GRAB -> Icons.Filled.Download
                        Tab.LIBRARY -> Icons.Filled.LibraryMusic
                        Tab.PLAYER -> Icons.Filled.MusicNote
                    },
                    contentDescription = tab.label,
                    tint = if (selected) c.accent else c.mutedInk,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    tab.label, fontSize = 12.sp,
                    color = if (selected) c.ink else c.mutedInk,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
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
    showDownloadIcon: Boolean = false, onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
            .background(if (enabled) c.accent else c.subtle)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showDownloadIcon) {
                Icon(Icons.Filled.Download, null, tint = c.onAccent,
                    modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, color = c.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Design D01: white Download button with dark text on the media card. */
@Composable
fun WhiteButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
            .background(if (enabled) c.ink else c.subtle)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Download, null, tint = c.canvas,
                modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, color = c.canvas, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, actionColor: Color? = null, onAction: () -> Unit = {}) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (action != null) {
            Text(action, color = actionColor ?: c.secondaryInk, fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onAction() }.padding(6.dp))
        }
    }
}
