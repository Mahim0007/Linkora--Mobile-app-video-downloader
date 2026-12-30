package app.linkora.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.DownloadItem
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import app.linkora.data.formatBytes
import app.linkora.data.formatDuration
import app.linkora.net.ResolveResult
import app.linkora.theme.LocalLinkoraColors

sealed class HomeState {
    data object Idle : HomeState()
    data object Loading : HomeState()
    data class Ready(val media: ResolvedMedia, val fromClipboard: Boolean) : HomeState()
    data class Failed(val kind: ResolveResult.Kind, val message: String) : HomeState()
}

@Composable
fun HomeScreen(
    state: HomeState,
    linkText: String,
    onLinkChange: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    onResolve: (String) -> Unit,
    onDownload: (ResolvedMedia, FormatOption) -> Unit,
    recent: List<DownloadItem>,
    onOpenLibrary: () -> Unit,
    onOpenProfile: () -> Unit,
    onToggleTheme: () -> Unit,
    onPlayItem: (DownloadItem) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var sheetFor by remember { mutableStateOf<ResolvedMedia?>(null) }

    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Wordmark()
                Row {
                    IconCircle(if (c.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode) { onToggleTheme() }
                    Spacer(Modifier.width(10.dp))
                    IconCircle(Icons.Filled.Person) { onOpenProfile() }
                }
            }
        }
        item {
            // Link input bar
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(c.surface).border(1.dp, c.border, RoundedCornerShape(18.dp))
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Link, null, tint = c.mutedInk, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (linkText.isEmpty()) {
                        Text("Paste YouTube, Instagram, Facebook, X or Reddit link",
                            color = c.mutedInk, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = linkText, onValueChange = onLinkChange, singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 14.sp),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                        .clickable { if (linkText.isEmpty()) onPaste() else onResolve(linkText) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(if (linkText.isEmpty()) "Paste" else "Fetch",
                        color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Platform.supported.forEach { PlatformBadge(it, compact = true) }
            }
        }

        when (val s = state) {
            is HomeState.Idle -> item {
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                        .background(c.surface).padding(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Download, null, tint = c.accent,
                            modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("Copy a link, open Linkora", color = c.ink,
                            fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Video resolutions and MP3 options appear instantly. " +
                                "No account needed — history stays on this phone.",
                            color = c.secondaryInk, fontSize = 13.5.sp,
                        )
                    }
                }
            }
            is HomeState.Loading -> item { LoadingCard() }
            is HomeState.Failed -> item {
                ErrorCard(s.kind, s.message, onRetry = { onResolve(linkText) }, onClear = onClear)
            }
            is HomeState.Ready -> item {
                MediaCard(
                    media = s.media, fromClipboard = s.fromClipboard,
                    onClose = onClear,
                    onQuickDownload = { format -> onDownload(s.media, format) },
                    onMoreFormats = { sheetFor = s.media },
                )
            }
        }

        if (recent.isNotEmpty()) {
            item { SectionTitle("Recent saves", "See all") { onOpenLibrary() } }
            items(recent.take(5), key = { it.id }) { item ->
                DownloadRow(item, onClick = { onPlayItem(item) })
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    sheetFor?.let { media ->
        FormatSheet(
            media = media,
            onDismiss = { sheetFor = null },
            onDownload = { format -> sheetFor = null; onDownload(media, format) },
        )
    }
}

@Composable
private fun IconCircle(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(14.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = c.ink, modifier = Modifier.size(21.dp)) }
}

@Composable
private fun MediaCard(
    media: ResolvedMedia,
    fromClipboard: Boolean,
    onClose: () -> Unit,
    onQuickDownload: (FormatOption) -> Unit,
    onMoreFormats: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(media.url) { mutableStateOf(MediaKind.VIDEO) }
    val best = media.formats.firstOrNull { it.kind == kind && it.recommended }
        ?: media.formats.firstOrNull { it.kind == kind }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformBadge(media.platform)
            Spacer(Modifier.width(10.dp))
            Text(if (fromClipboard) "From clipboard" else "Ready",
                color = c.secondaryInk, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Filled.Close, "Close", tint = c.secondaryInk,
                modifier = Modifier.size(22.dp).clickable { onClose() })
        }
        Spacer(Modifier.height(14.dp))
        Box {
            Thumb(media.thumbnailUrl, MediaKind.VIDEO,
                Modifier.fillMaxWidth().aspectRatio(16f / 9f), corner = 18)
            Box(
                Modifier.align(Alignment.Center).size(58.dp).clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White,
                    modifier = Modifier.size(30.dp))
            }
            if (media.durationSec > 0) {
                Text(
                    formatDuration(media.durationSec), color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(media.title, color = c.ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(media.author, color = c.secondaryInk, fontSize = 13.5.sp)
            best?.let {
                Text("${it.ext.uppercase()} · ${formatBytes(it.sizeBytes)}",
                    color = c.secondaryInk, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        // Video / Audio toggle
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                .padding(5.dp),
        ) {
            listOf(MediaKind.VIDEO to "Video 1080p", MediaKind.AUDIO to "Audio MP3")
                .forEach { (k, label) ->
                    val selected = kind == k
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) c.surface else Color.Transparent)
                            .clickable { kind = k },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.Bold,
                            color = if (selected) c.ink else c.secondaryInk)
                    }
                }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                PrimaryButton(
                    text = if (kind == MediaKind.VIDEO) "Download video" else "Download audio MP3",
                    enabled = best != null,
                ) { best?.let(onQuickDownload) }
            }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(c.raised)
                    .clickable { onMoreFormats() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Tune, "All formats", tint = c.ink) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(
    media: ResolvedMedia,
    onDismiss: () -> Unit,
    onDownload: (FormatOption) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember { mutableStateOf(MediaKind.VIDEO) }
    var selected by remember {
        mutableStateOf(media.formats.firstOrNull { it.recommended && it.kind == MediaKind.VIDEO }
            ?: media.formats.firstOrNull())
    }
    var saveToGallery by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(media.thumbnailUrl, MediaKind.VIDEO, Modifier.size(64.dp, 44.dp), corner = 10)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(media.title, color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${media.author} · ${formatDuration(media.durationSec)} · ${media.platform.label}",
                        color = c.secondaryInk, fontSize = 12.5.sp,
                    )
                }
                Icon(Icons.Filled.Close, "Close", tint = c.secondaryInk,
                    modifier = Modifier.size(24.dp).clickable { onDismiss() })
            }
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                    .padding(5.dp),
            ) {
                listOf(MediaKind.VIDEO to "Video (MP4)", MediaKind.AUDIO to "Audio only (MP3 / M4A)")
                    .forEach { (k, label) ->
                        val sel = kind == k
                        Box(
                            Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (sel) c.surface else Color.Transparent)
                                .clickable {
                                    kind = k
                                    selected = media.formats.firstOrNull { it.kind == k && it.recommended }
                                        ?: media.formats.firstOrNull { it.kind == k }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                color = if (sel) c.ink else c.secondaryInk)
                        }
                    }
            }
            Spacer(Modifier.height(14.dp))
            media.formats.filter { it.kind == kind }.forEach { format ->
                val sel = selected?.formatId == format.formatId
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (sel) c.accentSoft else c.raised)
                        .border(1.5.dp, if (sel) c.accent else Color.Transparent,
                            RoundedCornerShape(18.dp))
                        .clickable { selected = format }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape)
                            .border(2.dp, if (sel) c.accent else c.mutedInk, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (sel) Box(Modifier.size(12.dp).clip(CircleShape).background(c.accent))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(format.label, color = c.ink, fontWeight = FontWeight.Bold,
                            fontSize = 16.sp)
                        Text(format.detail, color = c.secondaryInk, fontSize = 12.5.sp)
                    }
                    Text(formatBytes(format.sizeBytes), color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.raised)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Save to Downloads / Gallery", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Also keeps a copy inside Linkora Library",
                        color = c.secondaryInk, fontSize = 12.5.sp)
                }
                Switch(checked = saveToGallery, onCheckedChange = { saveToGallery = it })
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                text = selected?.let {
                    "Download ${it.label} · ${formatBytes(it.sizeBytes)}"
                } ?: "Download",
                enabled = selected != null,
            ) { selected?.let(onDownload) }
        }
    }
}

@Composable
private fun LoadingCard() {
    val c = LocalLinkoraColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = c.accent, modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp)
            Spacer(Modifier.width(12.dp))
            Text("Fetching info…", color = c.accent, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("Resolving streams", color = c.mutedInk, fontSize = 12.5.sp)
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(18.dp)).background(c.raised))
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth(0.8f).height(16.dp)
            .clip(RoundedCornerShape(8.dp)).background(c.raised))
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(0.5f).height(14.dp)
            .clip(RoundedCornerShape(7.dp)).background(c.raised))
        Spacer(Modifier.height(14.dp))
        Text("Checking 4K / 1080p video and 320 kbps audio tracks",
            color = c.secondaryInk, fontSize = 12.5.sp)
    }
}

@Composable
private fun ErrorCard(
    kind: ResolveResult.Kind, message: String,
    onRetry: () -> Unit, onClear: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val title = when (kind) {
        ResolveResult.Kind.INVALID -> "Invalid or unsupported link"
        ResolveResult.Kind.PRIVATE -> "Private or restricted video"
        ResolveResult.Kind.OFFLINE -> "No internet connection"
        ResolveResult.Kind.SERVER_BUSY -> "Server busy right now"
        ResolveResult.Kind.UNKNOWN -> "Something went wrong"
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
            .border(1.dp, c.accent.copy(alpha = 0.5f), RoundedCornerShape(22.dp))
            .padding(20.dp),
    ) {
        Text(title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        Text(message, color = c.secondaryInk, fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        Row {
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                    .clickable { onClear() }.padding(horizontal = 18.dp, vertical = 12.dp),
            ) { Text("Paste again", color = c.ink, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(10.dp))
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(c.accent)
                    .clickable { onRetry() }.padding(horizontal = 18.dp, vertical = 12.dp),
            ) { Text("Retry", color = Color.White, fontWeight = FontWeight.Bold) }
        }
    }
}
