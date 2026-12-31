package app.linkora.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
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
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.data.formatDuration
import app.linkora.net.PlaylistInfo
import app.linkora.net.PlaylistItem
import app.linkora.net.ResolveResult
import app.linkora.net.SearchItem
import kotlinx.coroutines.launch
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont

sealed class HomeState {
    data object Idle : HomeState()
    data class Loading(
        val url: String = "",
        val previewTitle: String? = null,
        val previewAuthor: String? = null,
        val previewThumb: String? = null,
    ) : HomeState()
    data class Ready(val media: ResolvedMedia, val fromClipboard: Boolean) : HomeState()
    data class PlaylistReady(val playlist: PlaylistInfo) : HomeState()
    data class Failed(val kind: ResolveResult.Kind, val message: String) : HomeState()
}

/**
 * Entrance for the link-preview template (and its loading / error /
 * playlist variants): when a link is pasted or detected from the
 * clipboard, the card slides up, fades in and settles from a slight
 * scale instead of popping in. Keyed by [entranceKey] so a new link
 * replays it while recompositions of the same card do not.
 * [expand] also animates the card's height so the sections below
 * glide down instead of jumping; it stays off inside the format
 * sheet, whose own slide-up already moves the whole surface.
 */
@Composable
private fun PreviewCardEntrance(
    entranceKey: Any,
    expand: Boolean = true,
    slideDivisor: Int = 3,
    content: @Composable () -> Unit,
) {
    var visible by remember(entranceKey) { mutableStateOf(false) }
    LaunchedEffect(entranceKey) { visible = true }
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = tween(420, easing = FastOutSlowInEasing),
        ) { it / slideDivisor } + fadeIn(tween(340)) + scaleIn(
            initialScale = 0.96f,
            animationSpec = tween(420, easing = FastOutSlowInEasing),
            transformOrigin = TransformOrigin(0.5f, 0f),
        ) + (if (expand) expandVertically(
            expandFrom = Alignment.Top,
            animationSpec = tween(420, easing = FastOutSlowInEasing),
        ) else EnterTransition.None),
        exit = slideOutVertically(tween(220)) { it / 4 } +
            fadeOut(tween(180)) + scaleOut(
                targetScale = 0.97f,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
                transformOrigin = TransformOrigin(0.5f, 0f),
            ) + (if (expand) shrinkVertically(
                shrinkTowards = Alignment.Top,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
            ) else ExitTransition.None),
    ) { content() }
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
    onOpenSettings: () -> Unit = {},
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
    /** Header avatar seed: account email when signed in, otherwise
     *  the phone-tied guest seed, so a cartoon avatar shows from the
     *  first entry. Null (person icon) only as a last-resort fallback. */
    avatarSeed: String? = null,
    /** Settings defaults, used by quick save + format sheet. */
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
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
    // Tapping a search result's download must open the format sheet
    // directly (the resolved preview card sits far above the results,
    // so without this the tap looks like it did nothing).
    var pendingSearchSheet by remember { mutableStateOf(false) }
    var resolvingUrl by remember { mutableStateOf<String?>(null) }
    // Settings gear spins on tap, then Settings slides in.
    val gearRotation = remember { Animatable(0f) }
    var gearBusy by remember { mutableStateOf(false) }

    // Back clears search results/query before leaving Home; format,
    // playlist and options sheets handle their own back first.
    BackHandler(
        enabled = searchResults != null || searchError != null ||
            searchQuery.isNotEmpty(),
    ) {
        searchResults = null
        searchError = null
        searchQuery = ""
    }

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
        if (state is HomeState.Ready && pendingSearchSheet) {
            pendingSearchSheet = false
            resolvingUrl = null
            sheetFor = state.media
        }
        if (state is HomeState.Failed) {
            pendingSearchSheet = false
            resolvingUrl = null
        }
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
                    IconCircle(
                        Icons.Filled.Settings,
                        rotation = gearRotation.value,
                    ) {
                        if (!gearBusy) {
                            gearBusy = true
                            scope.launch {
                                gearRotation.animateTo(
                                    gearRotation.value + 180f,
                                    tween(380, easing = FastOutSlowInEasing),
                                )
                                gearBusy = false
                                onOpenSettings()
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    IconCircle(if (c.isDark) Icons.Filled.LightMode else Icons.Filled.DarkMode) { onToggleTheme() }
                    Spacer(Modifier.width(10.dp))
                    if (avatarSeed != null) {
                        UserAvatar(
                            seed = avatarSeed,
                            modifier = Modifier.size(42.dp)
                                .clickable { onOpenProfile() },
                        )
                    } else {
                        IconCircle(Icons.Filled.Person) { onOpenProfile() }
                    }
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
                // Figma: "Paste" on Home (D01); once a link is loaded the
                // extractor/loading screens show "Clear" (D03, P01-P03).
                // A hand-typed link that has not run yet keeps "Fetch".
                val loaded = state is HomeState.Ready ||
                    state is HomeState.Loading || state is HomeState.PlaylistReady
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                        .clickable {
                            when {
                                linkText.isEmpty() -> onPaste()
                                loaded -> onClear()
                                else -> onResolve(linkText)
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        when {
                            linkText.isEmpty() -> "Paste"
                            loaded -> "Clear"
                            else -> "Fetch"
                        },
                        color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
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
            is HomeState.Loading -> item {
                PreviewCardEntrance("loading-" + s.url) {
                    LoadingCard(s, onStop = onClear)
                }
            }
            is HomeState.Failed -> item {
                PreviewCardEntrance("failed-" + s.message) {
                    ErrorCard(s.kind, s.message,
                        onRetry = { onResolve(linkText) }, onClear = onClear)
                }
            }
            is HomeState.PlaylistReady -> item {
                PreviewCardEntrance("playlist-" + s.playlist.title) {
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
            }
            is HomeState.Ready -> item {
                // Clipboard-detected links land here too, so the
                // clipboard preview card animates in the same way.
                PreviewCardEntrance("ready-" + s.media.url) {
                if (s.media.platform == Platform.YOUTUBE ||
                    s.media.platform == Platform.UNKNOWN
                ) {
                    MediaCard(
                        media = s.media, fromClipboard = s.fromClipboard,
                        defaultQuality = defaultQuality,
                        defaultAudio = defaultAudio,
                        onClose = onClear,
                        onQuickDownload = { format -> onDownload(s.media, format) },
                        onMoreFormats = { sheetFor = s.media },
                    )
                } else {
                    ExtractorCard(
                        media = s.media, fromClipboard = s.fromClipboard,
                        defaultQuality = defaultQuality,
                        defaultAudio = defaultAudio,
                        onClose = onClear,
                        onDownload = { format -> onDownload(s.media, format) },
                        onMoreFormats = { sheetFor = s.media },
                    )
                }
                }
            }
        }

        if (recent.isNotEmpty()) {
            item { SectionTitle("Recent saves", "See all") { onOpenLibrary() } }
            items(recent.take(5), key = { it.id }) { item ->
                DownloadRow(item, onClick = { onPlayItem(item) }) {
                    Box(
                        Modifier.size(42.dp).clip(RoundedCornerShape(13.dp))
                            .background(c.raised)
                            .clickable { optionsFor = item },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.MoreVert, "Options",
                            tint = c.secondaryInk, modifier = Modifier.size(22.dp))
                    }
                }
            }
        }
        item {
            SectionTitle("Search YouTube")
            run {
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
        if (!results.isNullOrEmpty()) {
            itemsIndexed(results, key = { i, r -> "$i-${r.url}" }) { _, result ->
                SearchResultRow(result, resolving = resolvingUrl == result.url) {
                    if (resolvingUrl == null) {
                        pendingSearchSheet = true
                        resolvingUrl = result.url
                        onResolve(result.url)
                    }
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
            onDownload = { format -> sheetFor = null; onDownload(media, format) },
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
private fun IconCircle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    rotation: Float = 0f,
    onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(14.dp))
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, null, tint = c.ink,
            modifier = Modifier.size(21.dp)
                .graphicsLayer { rotationZ = rotation },
        )
    }
}

/** Resolution token from a format detail ("1080p \u00b7 60fps" -> "1080p"). */
private fun resolutionOf(format: FormatOption?): String? =
    format?.detail?.split("\u00b7")?.firstOrNull()?.trim()
        ?.takeIf { it.endsWith("p") && it.dropLast(1).all(Char::isDigit) }

/** fps token from a format detail ("1080p \u00b7 60fps" -> "60fps"). */
private fun fpsOf(format: FormatOption?): String? =
    format?.detail?.split("\u00b7")?.map { it.trim() }
        ?.firstOrNull { it.endsWith("fps") }

/** D01 thumbnail chip: "4K 60fps" / "1080p 60fps" (not the row label). */
private fun qualityChip(format: FormatOption): String {
    val res = when {
        "4K" in format.label -> "4K"
        "2K" in format.label -> "2K"
        else -> resolutionOf(format) ?: format.label
    }
    return listOfNotNull(res, fpsOf(format)).joinToString(" ")
}


/** Height in px from a Settings default ("2160p MP4"/"4K MP4"). */
private fun defaultHeightOf(defaultQuality: String): Int = when {
    defaultQuality.startsWith("4K") -> 2160
    else -> defaultQuality.filter { it.isDigit() }.toIntOrNull() ?: 1080
}

private fun heightOf(format: FormatOption): Int =
    resolutionOf(format)?.dropLast(1)?.toIntOrNull() ?: 0

/**
 * The format quick save / the format sheet preselects: the user's
 * Settings default when the video offers it, otherwise the closest
 * quality at or below it (never a silent jump above, unless nothing
 * below exists), falling back to the engine's recommended format.
 */
private fun preferredFormat(
    formats: List<FormatOption>,
    kind: MediaKind,
    defaultQuality: String,
    defaultAudio: String,
): FormatOption? {
    val pool = formats.filter { it.kind == kind }
    if (pool.isEmpty()) return null
    if (kind == MediaKind.AUDIO) {
        val wantedId = when {
            defaultAudio.startsWith("M4A") -> "m4a"
            else -> "mp3-" + defaultAudio.filter { it.isDigit() }
        }
        return pool.firstOrNull { it.formatId == wantedId }
            ?: pool.firstOrNull { it.recommended } ?: pool.first()
    }
    val wanted = defaultHeightOf(defaultQuality)
    val withHeight = pool.filter { heightOf(it) > 0 }
    if (withHeight.isEmpty()) {
        return pool.firstOrNull { it.recommended } ?: pool.first()
    }
    // Exact height first (60fps variant wins at that height), then
    // the highest height at or below the default, then the lowest
    // above it.
    return withHeight.filter { heightOf(it) == wanted }
        .maxByOrNull { fpsOf(it)?.filter { ch -> ch.isDigit() }?.toIntOrNull() ?: 0 }
        ?: withHeight.filter { heightOf(it) < wanted }
            .maxWithOrNull(compareBy({ heightOf(it) }, { it.sizeBytes }))
        ?: withHeight.minByOrNull { heightOf(it) }
}

@Composable
private fun MediaCard(
    media: ResolvedMedia,
    fromClipboard: Boolean,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    onClose: () -> Unit,
    onQuickDownload: (FormatOption) -> Unit,
    onMoreFormats: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(media.url) { mutableStateOf(MediaKind.VIDEO) }
    val best = preferredFormat(media.formats, kind, defaultQuality, defaultAudio)

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformBadge(media.platform)
            Spacer(Modifier.width(10.dp))
            if (fromClipboard) {
                Text("From clipboard", color = c.secondaryInk, fontSize = 13.sp)
            }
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
            media.formats.filter { it.kind == MediaKind.VIDEO }
                .maxByOrNull { it.sizeBytes }?.let { top ->
                    Text(
                        qualityChip(top), color = Color.White, fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold, fontFamily = MonoFont,
                        modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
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
                Text("${it.ext.uppercase()} · ${figmaBytes(it.sizeBytes)}",
                    color = c.secondaryInk, fontSize = 13.sp, fontFamily = MonoFont)
            }
        }
        Spacer(Modifier.height(16.dp))
        // Video / Audio toggle
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised)
                .padding(5.dp),
        ) {
            val videoLabel = "Video " + (resolutionOf(
                preferredFormat(media.formats, MediaKind.VIDEO,
                    defaultQuality, defaultAudio),
            ) ?: "1080p")
            val audioLabel = "Audio " + (preferredFormat(
                media.formats, MediaKind.AUDIO, defaultQuality, defaultAudio,
            )?.ext?.uppercase() ?: "MP3")
            listOf(MediaKind.VIDEO to videoLabel, MediaKind.AUDIO to audioLabel)
                .forEach { (k, label) ->
                    val selected = kind == k
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) c.surface else Color.Transparent)
                            .border(1.dp, if (selected) c.border else Color.Transparent,
                                RoundedCornerShape(12.dp))
                            .clickable { kind = k },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (k == MediaKind.VIDEO) Icons.Filled.Videocam
                                else Icons.Filled.MusicNote,
                                null, modifier = Modifier.size(19.dp),
                                tint = if (selected) c.ink else c.secondaryInk,
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.Bold,
                                color = if (selected) c.ink else c.secondaryInk)
                        }
                    }
                }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                WhiteButton(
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

/**
 * Extractor screens D03 (Instagram) / P01 (Facebook) / P02 (X) /
 * P03 (Reddit): platform label, thumbnail with duration, author +
 * caption, a "Save <platform> video" card with a Save pill, then
 * "Extract audio only" with MP3/M4A chips and a Download audio
 * button. Copy templates are Figma's; every spec (resolution, fps,
 * size, bitrate) comes from the resolved formats, never invented.
 */
@Composable
private fun ExtractorCard(
    media: ResolvedMedia,
    fromClipboard: Boolean,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    onClose: () -> Unit,
    onDownload: (FormatOption) -> Unit,
    onMoreFormats: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val video = preferredFormat(media.formats, MediaKind.VIDEO,
        defaultQuality, defaultAudio)
    val audios = media.formats.filter { it.kind == MediaKind.AUDIO }
    var audio by remember(media.url) {
        mutableStateOf(preferredFormat(media.formats, MediaKind.AUDIO,
            defaultQuality, defaultAudio))
    }
    val res = resolutionOf(video)
    val size = video?.let { figmaBytes(it.sizeBytes) }?.takeIf { it != "\u2014" }
    val saveTitle = when (media.platform) {
        Platform.INSTAGRAM -> "Save Reel video"
        Platform.FACEBOOK -> "Save Facebook video"
        Platform.X -> "Save X video"
        Platform.REDDIT -> "Save Reddit video + audio"
        else -> "Save video"
    }
    val saveSubtitle = listOfNotNull(
        listOfNotNull(res, video?.ext?.uppercase()).joinToString(" ")
            .ifBlank { null },
        when (media.platform) {
            Platform.FACEBOOK -> "HD"
            Platform.X -> fpsOf(video)
            Platform.REDDIT -> "Merged"
            else -> null
        },
        size,
        if (media.platform == Platform.INSTAGRAM) "Clean" else null,
    ).joinToString(" \u00b7 ")
    val subline = when (media.platform) {
        Platform.INSTAGRAM -> listOf(
            "Original audio", formatDuration(media.durationSec),
        ).filter { it.isNotBlank() }.joinToString(" \u00b7 ")
        Platform.FACEBOOK -> "Facebook Watch reel \u00b7 " +
            listOfNotNull(res, "HD stream detected").joinToString(" ")
        Platform.X -> "Embedded X post video \u00b7 Highest bitrate variant ready"
        Platform.REDDIT -> listOf(
            media.author.takeIf { it.isNotBlank() }?.let { "Posted by $it" },
            "DASH video + audio auto-merged",
        ).filterNotNull().joinToString(" \u00b7 ")
        else -> ""
    }
    val thumbChip = when (media.platform) {
        Platform.FACEBOOK -> "HD Watch"
        Platform.X -> fpsOf(video)
        Platform.REDDIT -> "Audio merged"
        else -> null
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(media.platform.label, color = c.ink, fontSize = 15.sp,
                fontWeight = FontWeight.Bold)
            if (fromClipboard) {
                Spacer(Modifier.width(10.dp))
                Text("From clipboard", color = c.secondaryInk, fontSize = 13.sp)
            }
            Spacer(Modifier.weight(1f))
            Icon(Icons.Filled.Tune, "All formats", tint = c.secondaryInk,
                modifier = Modifier.size(22.dp).clickable { onMoreFormats() })
            Spacer(Modifier.width(14.dp))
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
            thumbChip?.let { chip ->
                Text(
                    chip, color = Color.White, fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold, fontFamily = MonoFont,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            if (media.durationSec > 0) {
                Text(
                    formatDuration(media.durationSec), color = Color.White,
                    fontSize = 12.sp, fontFamily = MonoFont,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformBadge(media.platform)
            if (media.author.isNotBlank()) {
                Spacer(Modifier.width(10.dp))
                Text(media.author, color = c.ink, fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(media.title, color = c.ink, fontSize = 17.sp,
            fontWeight = FontWeight.Bold, maxLines = 3,
            overflow = TextOverflow.Ellipsis)
        if (subline.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subline, color = c.secondaryInk, fontSize = 13.sp)
        }
        if (media.platform == Platform.INSTAGRAM) {
            Spacer(Modifier.height(18.dp))
            Text("Save Reel or extract audio", color = c.ink, fontSize = 16.sp,
                fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(c.raised).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(saveTitle, color = c.ink, fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold)
                if (saveSubtitle.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(saveSubtitle, color = c.secondaryInk, fontSize = 12.5.sp,
                        fontFamily = MonoFont)
                }
            }
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .background(if (video != null) c.ink else c.subtle)
                    .clickable(enabled = video != null) { video?.let(onDownload) }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text("Save", color = c.canvas, fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp)
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("Extract audio only", color = c.ink, fontSize = 16.sp,
            fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        val audioSize = audio?.let { figmaBytes(it.sizeBytes) }
            ?.takeIf { it != "\u2014" }
        val kbps = audio?.label?.substringAfter("\u00b7", "")
            ?.trim()?.takeIf { it.contains("kbps") }
        Text(
            listOfNotNull(kbps, audioSize).joinToString(" \u00b7 ")
                .ifBlank { "Audio track" },
            color = c.secondaryInk, fontSize = 13.sp, fontFamily = MonoFont,
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            audios.distinctBy { it.ext.lowercase() }.forEach { option ->
                val sel = audio?.ext.equals(option.ext, ignoreCase = true)
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp))
                        .background(if (sel) c.accentSoft else c.raised)
                        .border(1.5.dp, if (sel) c.accent else Color.Transparent,
                            RoundedCornerShape(12.dp))
                        .clickable {
                            audio = audios.firstOrNull {
                                it.ext.equals(option.ext, ignoreCase = true) &&
                                    it.recommended
                            } ?: option
                        }
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                ) {
                    Text(option.ext.uppercase(), fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (sel) c.ink else c.secondaryInk)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            text = audio?.let {
                "Download audio ${it.ext.uppercase()}" +
                    (audioSize?.let { s -> " \u00b7 $s" } ?: "")
            } ?: "Download audio",
            enabled = audio != null,
            showDownloadIcon = true,
        ) { audio?.let(onDownload) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(
    media: ResolvedMedia,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    onDismiss: () -> Unit,
    onDownload: (FormatOption) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember { mutableStateOf(MediaKind.VIDEO) }
    var selected by remember {
        mutableStateOf(
            preferredFormat(media.formats, MediaKind.VIDEO,
                defaultQuality, defaultAudio) ?: media.formats.firstOrNull()
        )
    }
    var saveToGallery by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        // Scrollable list + sticky Download button: with many formats
        // (4K..144p + MP3) the button used to fall off the bottom of
        // the sheet with no way to reach it. The content also slides
        // and fades in on top of the sheet's own slide-up entrance.
        PreviewCardEntrance(
            "format-" + media.url, expand = false, slideDivisor = 8,
        ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
        item {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(media.thumbnailUrl ?: youtubeThumbnailUrl(media.url), MediaKind.VIDEO, Modifier.size(64.dp, 44.dp), corner = 10)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(media.title, color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(media.author, formatDuration(media.durationSec),
                            media.platform.label)
                            .filter { it.isNotBlank() }.joinToString(" \u00b7 "),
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
                                    selected = preferredFormat(
                                        media.formats, k,
                                        defaultQuality, defaultAudio)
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
                        Text(
                            if (resolutionOf(format) == "720p" &&
                                "Fast save" !in format.detail
                            ) "${format.detail} \u00b7 Fast save" else format.detail,
                            color = c.secondaryInk, fontSize = 12.5.sp)
                    }
                    Text(figmaBytes(format.sizeBytes), color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 14.5.sp,
                        fontFamily = MonoFont)
                }
            }
            }
            if (kind == MediaKind.VIDEO) {
                val audioFormats = media.formats.filter { it.kind == MediaKind.AUDIO }
                if (audioFormats.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text("Or save audio track only", color = c.secondaryInk,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    // D02 cards are MP3 then M4A; fall back to the
                    // first two audio formats when no M4A exists.
                    val audioCards = listOfNotNull(
                        audioFormats.firstOrNull { it.ext.equals("mp3", true) },
                        audioFormats.firstOrNull { it.ext.equals("m4a", true) },
                    ).ifEmpty { audioFormats.take(2) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        audioCards.forEach { format ->
                            val cardSel = selected?.formatId == format.formatId
                            Column(
                                Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                    .background(if (cardSel) c.accentSoft else c.raised)
                                    .border(1.5.dp,
                                        if (cardSel) c.accent else Color.Transparent,
                                        RoundedCornerShape(18.dp))
                                    .clickable {
                                        kind = MediaKind.AUDIO; selected = format
                                    }
                                    .padding(16.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.MusicNote, null, tint = c.accent,
                                        modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(7.dp))
                                    Text(format.label, color = c.ink,
                                        fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                                }
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    (when {
                                        format.ext.equals("m4a", true) -> "Apple native"
                                        format.ext.equals("mp3", true) -> "Studio audio"
                                        else -> format.detail
                                    }) + " \u00b7 " + figmaBytes(format.sizeBytes),
                                    color = c.secondaryInk, fontSize = 12.sp,
                                    fontFamily = MonoFont,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.raised)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Save directly to Photos", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("Also keeps a copy inside Linkora Library",
                        color = c.secondaryInk, fontSize = 12.5.sp)
                }
                Switch(
                    checked = saveToGallery,
                    onCheckedChange = { saveToGallery = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = c.success,
                        checkedBorderColor = c.success,
                    ),
                )
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                text = selected?.let { format ->
                    val size = figmaBytes(format.sizeBytes)
                        .takeIf { it != "\u2014" }
                    val head = if (format.kind == MediaKind.VIDEO) {
                        "Download " + listOfNotNull(
                            resolutionOf(format), format.ext.uppercase(),
                        ).joinToString(" ")
                    } else {
                        "Download audio ${format.ext.uppercase()}"
                    }
                    head + (size?.let { " \u00b7 $it" } ?: "")
                } ?: "Download",
                enabled = selected != null,
                showDownloadIcon = true,
            ) { selected?.let(onDownload) }
        }
        }
    }
}

@Composable
private fun LoadingCard(
    state: HomeState.Loading = HomeState.Loading(),
    onStop: () -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(18.dp),
    ) {
        // E03: "Fetching info..." + link + Stop, then the resolving copy.
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = c.accent, modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp)
            Spacer(Modifier.width(12.dp))
            Text("Fetching info...", color = c.accent, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                    .clickable { onStop() }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text("Stop", color = c.ink, fontWeight = FontWeight.Bold,
                    fontSize = 13.5.sp)
            }
        }
        if (state.url.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(state.url, color = c.secondaryInk, fontSize = 13.sp,
                fontFamily = MonoFont, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(16.dp))
        val thumb = state.previewThumb ?: youtubeThumbnailUrl(state.url)
        if (thumb != null) {
            Thumb(thumb, MediaKind.VIDEO,
                Modifier.fillMaxWidth().aspectRatio(16f / 9f), corner = 18)
        } else {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(18.dp)).background(c.raised))
        }
        Spacer(Modifier.height(14.dp))
        if (!state.previewTitle.isNullOrBlank()) {
            Text(state.previewTitle, color = c.ink, fontWeight = FontWeight.Bold,
                fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!state.previewAuthor.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(state.previewAuthor, color = c.secondaryInk, fontSize = 13.sp)
            }
        } else {
            Box(Modifier.fillMaxWidth(0.8f).height(16.dp)
                .clip(RoundedCornerShape(8.dp)).background(c.raised))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.5f).height(14.dp)
                .clip(RoundedCornerShape(7.dp)).background(c.raised))
        }
        Spacer(Modifier.height(16.dp))
        Text("Resolving streams", color = c.ink, fontWeight = FontWeight.Bold,
            fontSize = 14.5.sp)
        Spacer(Modifier.height(4.dp))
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
    val (title, body, action) = when (kind) {
        ResolveResult.Kind.INVALID -> Triple(
            "Invalid or unsupported link",
            "Paste a valid YouTube, Instagram, Facebook, X, or Reddit video link.",
            "Paste again")
        ResolveResult.Kind.PRIVATE -> Triple(
            "Private or restricted video",
            "This video is private, age-locked, or removed by its creator.",
            "Try another link")
        ResolveResult.Kind.OFFLINE -> Triple(
            "No internet connection",
            "You appear to be offline. Reconnect to Wi-Fi or mobile data.",
            "Retry")
        ResolveResult.Kind.SERVER_BUSY -> Triple(
            "Server busy right now",
            "High extraction traffic at the moment. Your link is kept ready.",
            "Retry in 5s")
        ResolveResult.Kind.UNKNOWN -> Triple(
            "Something went wrong", message, "Retry")
    }
    val icon = when (kind) {
        ResolveResult.Kind.INVALID -> Icons.Filled.LinkOff
        ResolveResult.Kind.PRIVATE -> Icons.Filled.Lock
        ResolveResult.Kind.OFFLINE -> Icons.Filled.WifiOff
        ResolveResult.Kind.SERVER_BUSY -> Icons.Filled.Dns
        ResolveResult.Kind.UNKNOWN -> Icons.Filled.LinkOff
    }
    val tint = when (kind) {
        ResolveResult.Kind.PRIVATE -> Color(0xFFF5A623)
        ResolveResult.Kind.OFFLINE -> c.secondaryInk
        else -> c.accent
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
            .border(1.dp, tint.copy(alpha = 0.45f), RoundedCornerShape(22.dp))
            .padding(20.dp),
    ) {
        Row {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.height(4.dp))
                Text(body, color = c.secondaryInk, fontSize = 13.5.sp)
                if (kind != ResolveResult.Kind.UNKNOWN && message.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(message, color = c.mutedInk, fontSize = 12.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                    .clickable {
                        if (action == "Retry" || action == "Retry in 5s") onRetry()
                        else onClear()
                    }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) { Text(action, color = c.ink, fontWeight = FontWeight.Bold) }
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
private fun SearchResultRow(item: SearchItem, resolving: Boolean = false, onClick: () -> Unit) {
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
        if (resolving) {
            CircularProgressIndicator(
                color = c.accent, strokeWidth = 2.5.dp,
                modifier = Modifier.size(22.dp))
        } else {
            Icon(Icons.Filled.Download, "Download options", tint = c.accent,
                modifier = Modifier.size(22.dp))
        }
    }
}
