package app.linkora.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.formatBytes
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.PlatformColors
import coil.compose.AsyncImage

@Composable
fun LogoMark(size: Int = 34) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size / 3.4).dp))
            .background(Brush.linearGradient(listOf(Color(0xFFFF2D55), Color(0xFFE1306C)))),
        contentAlignment = Alignment.Center,
    ) {
        Text("L", color = Color.White, fontWeight = FontWeight.Black, fontSize = (size * 0.52).sp)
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
    Row(
        Modifier.fillMaxWidth().background(c.surface)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Tab.entries.forEach { tab ->
            val selected = tab == current
            Column(
                Modifier.clip(RoundedCornerShape(14.dp))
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
                    tint = if (selected) c.ink else c.mutedInk,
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
                "${item.platform.label} · ${item.formatLabel} · ${formatBytes(item.totalBytes)}",
                color = c.secondaryInk, fontSize = 12.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
            .background(if (enabled) c.accent else c.subtle)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = c.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = c.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        if (action != null) {
            Text(action, color = c.secondaryInk, fontSize = 13.sp,
                modifier = Modifier.clickable { onAction() }.padding(6.dp))
        }
    }
}
