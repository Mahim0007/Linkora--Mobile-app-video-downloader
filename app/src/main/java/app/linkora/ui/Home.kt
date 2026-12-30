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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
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
import app.linkora.data.pickPreferredFormat
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.data.formatDuration
import app.linkora.net.PlaylistInfo
import app.linkora.net.PlaylistItem
import app.linkora.net.ResolveResult
import app.linkora.net.SearchItem
import kotlinx.coroutines.launch
import app.linkora.theme.LocalLinkoraColors

sealed class HomeState {
    data object Idle : HomeState()
    data object Loading : HomeState()
    data class Ready(val media: ResolvedMedia, val fromClipboard: Boolean) : HomeState()
    data class PlaylistReady(val playlist: PlaylistInfo) : HomeState()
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
    onDownload: (ResolvedMedia, FormatOption, Boolean) -> Unit,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    recent: List<DownloadItem>,
    onOpenLibrary: () -> Unit,
    onOpenProfile: () -> Unit,
    onToggleTheme: () -> Unit,
    onPlayItem: (DownloadItem) -> Unit,
    onShareItem: (DownloadItem) -> Unit = {},
    onOpenWithItem: (DownloadItem) -> Unit = {},
    onDeleteItem: (DownloadItem, Boolean) -> Unit = { _, _ -> },
    onRenameItem: (Long, String) -> Unit = { _, _ -> },
    onToggleFavoriteItem: (DownloadItem) -> Unit = {},
    hasServer: Boolean = false,
    onSearch: suspend (String) -> Result<List<SearchItem>> = {
        Result.failure(IllegalStateException("Search needs the Linkora server."))
    },
    onQueuePlaylist: (PlaylistInfo, List<PlaylistItem>, MediaKind) -> Unit =
        { _, _, _ -> },
) {
    val c = LocalLinkoraColors.current
    val scope = rememberCoroutineScope()
    var sheetFor by remember { mutableStateOf<ResolvedMedia?>(null) }
    var playlistSheet by remember { mutableStateOf<PlaylistInfo?>(null) }
    var optionsFor by remember { mutableStateOf<DownloadItem?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<SearchItem>?>(null) }
    var searchError by remember { mutableStateOf<String?>(null) }

    fun runSearch() {
        val q = searchQuery.trim()
        if (q.isEmpty() || searching) return
        searching = true; searchError = null
        scope.launch {
            onSearch(q)
                .onSuccess { searchResults = it }
                .onFailure {
                    searchResults = null
                    searchError = it.message ?: "Search failed. Try again."
                }
            searching = false
        }
    }

    // A resolved playlist opens its picker straight away (clipboard too).
    LaunchedEffect(state) {
        if (state is HomeState.PlaylistReady) playlistSheet = state.playlist
    }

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
            is HomeState.PlaylistReady -> item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                        .background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(22.dp))
                        .padding(20.dp),
                ) {
                    PlatformBadge(s.playlist.platform)
                    Spacer(Modifier.height(12.dp))
                    Text(s.playlist.title, color = c.ink, fontSize = 18.sp,
                        fontWeight = FontWeight.Bold, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOf(s.playlist.uploader,
                            "${s.playlist.items.size} items in this playlist")
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        color = c.secondaryInk, fontSize = 13.5.sp,
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("Choose items to download") {
                        playlistSheet = s.playlist
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Clear", color = c.secondaryInk, fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { onClear() }.padding(6.dp))
                }
            }
            is HomeState.Ready -> item {
                MediaCard(
                    media = s.media, fromClipboard = s.fromClipboard,
                    defaultQuality = defaultQuality,
                    defaultAudio = defaultAudio,
                    onClose = onClear,
                    onQuickDownload = { format -> onDownload(s.media, format, true) },
                    onMoreFormats = { sheetFor = s.media },
                )
            }
        }

        item {
            SectionTitle("Search YouTube")
            if (!hasServer) {
                Text(
                    "Search needs the Linkora server. Set it in " +
                        "Settings → Server — pasting links works in demo mode.",
                    color = c.secondaryInk, fontSize = 13.5.sp,
                )
            } else {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(18.dp))
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Search, null, tint = c.mutedInk,
                        modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text("Search YouTube videos or songs",
                                color = c.mutedInk, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(color = c.ink, fontSize = 14.sp),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(
                                imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { runSearch() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .background(c.raised)
                            .clickable(enabled = !searching) { runSearch() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(if (searching) "…" else "Search",
                            color = c.ink, fontWeight = FontWeight.Bold,
                            fontSize = 14.sp)
                    }
                }
                if (searching) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = c.accent,
                            modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Searching YouTube…", color = c.secondaryInk,
                            fontSize = 13.5.sp)
                    }
                }
                searchError?.let { error ->
                    Spacer(Modifier.height(12.dp))
                    Text(error, color = c.accent, fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold)
                }
                val results = searchResults
                if (!searching && results != null && results.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("No results. Try different words.",
                        color = c.secondaryInk, fontSize = 13.5.sp)
                }
            }
        }
        val results = searchResults
        if (hasServer && !results.isNullOrEmpty()) {
            itemsIndexed(results, key = { i, r -> "$i-${r.url}" }) { _, result ->
                SearchResultRow(result) { onResolve(result.url) }
            }
        }

        if (recent.isNotEmpty()) {
            item { SectionTitle("Recent saves", "See all") { onOpenLibrary() } }
            items(recent.take(5), key = { it.id }) { item ->
                DownloadRow(item, onClick = { onPlayItem(item) }) {
                    Icon(Icons.Filled.MoreVert, "Options", tint = c.secondaryInk,
                        modifier = Modifier.size(23.dp)
                            .clickable { optionsFor = item }
                            .padding(2.dp))
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    optionsFor?.let { item ->
        FileOptionsSheet(
            item = item,
            onDismiss = { optionsFor = null },
            onPlay = { optionsFor = null; onPlayItem(item) },
            onShare = { optionsFor = null; onShareItem(item) },
            onOpenWith = { optionsFor = null; onOpenWithItem(item) },
            onRename = { name -> onRenameItem(item.id, name) },
            onDelete = { deleteFile ->
                optionsFor = null; onDeleteItem(item, deleteFile)
            },
            onToggleFavorite = {
                optionsFor = null; onToggleFavoriteItem(item)
            },
        )
    }
    sheetFor?.let { media ->
        FormatSheet(
            media = media,
            defaultQuality = defaultQuality,
            defaultAudio = defaultAudio,
            onDismiss = { sheetFor = null },
            onDownload = { format, saveToGallery ->
                sheetFor = null
                onDownload(media, format, saveToGallery)
            },
        )
    }
    playlistSheet?.let { playlist ->
        PlaylistSheet(
            playlist = playlist,
            onDismiss = { playlistSheet = null },
            onQueue = { entries, kind ->
                playlistSheet = null
                onQueuePlaylist(playlist, entries, kind)
            },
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
    defaultQuality: String,
    defaultAudio: String,
    onClose: () -> Unit,
    onQuickDownload: (FormatOption) -> Unit,
    onMoreFormats: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(media.url) { mutableStateOf(MediaKind.VIDEO) }
    val bestVideo = pickPreferredFormat(media.formats, MediaKind.VIDEO, defaultQuality, defaultAudio)
    val bestAudio = pickPreferredFormat(media.formats, MediaKind.AUDIO, defaultQuality, defaultAudio)
    val best = if (kind == MediaKind.VIDEO) bestVideo else bestAudio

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
            Thumb(media.thumbnailUrl ?: youtubeThumbnailUrl(media.url), MediaKind.VIDEO,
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
            listOf(
                MediaKind.VIDEO to (bestVideo?.let { "Video · ${it.label}" } ?: "Video"),
                MediaKind.AUDIO to (bestAudio?.let { "Audio · ${it.ext.uppercase()}" } ?: "Audio MP3"),
            )
                .forEach { (k, label) ->
                    val selected = kind == k
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) c.surface else Color.Transparent)
                            .clickable { kind = k },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.Bold,
                            color = if (selected) c.ink else c.secondaryInk,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                PrimaryButton(
                    text = if (kind == MediaKind.VIDEO) "Download video"
                           else "Download ${bestAudio?.ext?.uppercase() ?: "audio"}",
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
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    onDismiss: () -> Unit,
    onDownload: (FormatOption, Boolean) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember { mutableStateOf(MediaKind.VIDEO) }
    var selected by remember {
        mutableStateOf(
            pickPreferredFormat(media.formats, MediaKind.VIDEO, defaultQuality, defaultAudio)
                ?: media.formats.firstOrNull()
        )
    }
    var saveToGallery by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(media.thumbnailUrl ?: youtubeThumbnailUrl(media.url), MediaKind.VIDEO, Modifier.size(64.dp, 44.dp), corner = 10)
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
                                    selected = pickPreferredFormat(
                                        media.formats, k, defaultQuality, defaultAudio
                                    )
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
            ) { selected?.let { onDownload(it, saveToGallery) } }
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

/** Playlist picker: checkboxes + select all/none + one format choice
 *  for the whole batch. Items queue by URL; the engine resolves each
 *  when its turn comes (recommended video, or MP3 320 for audio). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistSheet(
    playlist: PlaylistInfo,
    onDismiss: () -> Unit,
    onQueue: (List<PlaylistItem>, MediaKind) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(playlist) { mutableStateOf(MediaKind.VIDEO) }
    var selected by remember(playlist) {
        mutableStateOf(playlist.items.indices.toSet())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.88f)
                .padding(horizontal = 20.dp).padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(playlist.title, color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 17.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(playlist.uploader, "${playlist.items.size} items",
                            playlist.platform.label)
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        color = c.secondaryInk, fontSize = 12.5.sp,
                    )
                }
                Icon(Icons.Filled.Close, "Close", tint = c.secondaryInk,
                    modifier = Modifier.size(24.dp).clickable { onDismiss() })
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(c.raised).padding(5.dp),
            ) {
                listOf(
                    MediaKind.VIDEO to "Video · best up to 1080p",
                    MediaKind.AUDIO to "Audio · MP3 320",
                ).forEach { (k, label) ->
                    val sel = kind == k
                    Box(
                        Modifier.weight(1f).height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (sel) c.surface else Color.Transparent)
                            .clickable { kind = k },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (sel) c.ink else c.secondaryInk)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${selected.size} of ${playlist.items.size} selected",
                    color = c.secondaryInk, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold)
                Row {
                    Text("Select all", color = c.accent, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable {
                            selected = playlist.items.indices.toSet()
                        }.padding(6.dp))
                    Text("None", color = c.accent, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { selected = emptySet() }
                            .padding(6.dp))
                }
            }
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(playlist.items.indices.toList(), key = { it }) { index ->
                    val entry = playlist.items[index]
                    val checked = index in selected
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(if (checked) c.accentSoft else c.raised)
                            .clickable {
                                selected = if (checked) selected - index
                                           else selected + index
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = {
                                selected = if (it) selected + index
                                           else selected - index
                            },
                        )
                        Thumb(entry.thumbnailUrl ?: youtubeThumbnailUrl(entry.url), MediaKind.VIDEO,
                            Modifier.size(64.dp, 44.dp), corner = 10)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(entry.title, color = c.ink, fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                            Text(
                                listOf(entry.uploader,
                                    formatDuration(entry.durationSec))
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                color = c.secondaryInk, fontSize = 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            PrimaryButton(
                text = if (selected.isEmpty()) "Select at least one item"
                       else "Queue ${selected.size} download" +
                           if (selected.size == 1) "" else "s",
                enabled = selected.isNotEmpty(),
            ) {
                onQueue(
                    playlist.items.filterIndexed { i, _ -> i in selected },
                    kind,
                )
            }
        }
    }
}

@Composable
private fun SearchResultRow(item: SearchItem, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(18.dp))
            .clickable { onClick() }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(item.thumbnailUrl ?: youtubeThumbnailUrl(item.url), MediaKind.VIDEO,
            Modifier.size(88.dp, 54.dp), corner = 12)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = c.ink, fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(
                listOf(item.uploader, formatDuration(item.durationSec))
                    .filter { it.isNotBlank() }.joinToString(" · "),
                color = c.secondaryInk, fontSize = 12.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Filled.Download, "Download options", tint = c.accent,
            modifier = Modifier.size(22.dp))
    }
}
