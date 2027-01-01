package app.linkora.ui

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.filled.Edit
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.BuildConfig
import app.linkora.data.DownloadItem
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.data.formatDuration
import app.linkora.data.pickPreferredFormat
import app.linkora.net.PlaylistInfo
import app.linkora.net.PlaylistItem
import app.linkora.net.ResolveResult
import app.linkora.net.SearchItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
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

/**
 * "Save directly to Photos" (format-sheet toggle) bookkeeping.
 *
 * The toggle used to flip local state that nothing read, so the copy
 * it promised never happened. Now, when a download is queued with
 * the toggle on, a pending export is persisted (the app jumps to
 * Library on download, so Home may not be composed when the file
 * finishes) and fulfilled from [HomeScreen] as soon as the finished
 * item shows up in the recent-saves list: the file is copied into
 * Movies/Linkora (video, so it appears in Photos/Gallery) or
 * Music/Linkora (audio) via MediaStore, same as the player's
 * "Save to Photos". Matching is by URL + kind + extension, newer
 * than every finished item that existed when the download was
 * queued, so an older copy of the same link is never exported
 * instead of the new one.
 */
private data class PendingGalleryExport(
    val url: String,
    val kind: MediaKind,
    val ext: String,
    val baselineMaxId: Long,
    val requestedAt: Long,
)

private const val GALLERY_EXPORT_PREFS = "linkora_gallery_export"
private const val GALLERY_EXPORT_KEY = "pending"

private fun loadPendingGalleryExports(context: Context): List<PendingGalleryExport> {
    val raw = context.getSharedPreferences(GALLERY_EXPORT_PREFS, Context.MODE_PRIVATE)
        .getString(GALLERY_EXPORT_KEY, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            PendingGalleryExport(
                url = o.getString("url"),
                kind = MediaKind.valueOf(o.getString("kind")),
                ext = o.getString("ext"),
                baselineMaxId = o.getLong("baseline"),
                requestedAt = o.getLong("at"),
            )
        }
    }.getOrDefault(emptyList())
}

private fun storePendingGalleryExports(
    context: Context,
    pending: List<PendingGalleryExport>,
) {
    val arr = JSONArray()
    pending.forEach { p ->
        arr.put(
            JSONObject()
                .put("url", p.url)
                .put("kind", p.kind.name)
                .put("ext", p.ext)
                .put("baseline", p.baselineMaxId)
                .put("at", p.requestedAt),
        )
    }
    context.getSharedPreferences(GALLERY_EXPORT_PREFS, Context.MODE_PRIVATE)
        .edit().putString(GALLERY_EXPORT_KEY, arr.toString()).apply()
}

private fun queueGalleryExport(
    context: Context,
    media: ResolvedMedia,
    format: FormatOption,
    baselineMaxId: Long,
) {
    val pending = loadPendingGalleryExports(context) + PendingGalleryExport(
        url = media.url,
        kind = format.kind,
        ext = format.ext.lowercase(),
        baselineMaxId = baselineMaxId,
        requestedAt = System.currentTimeMillis(),
    )
    storePendingGalleryExports(context, pending)
}

/** Copy a finished download into the device media library. */
private fun exportCopyToDeviceLibrary(context: Context, item: DownloadItem): Boolean {
    // Source may be a public Download/Linkora content:// URI or a
    // legacy app-private path; openInput handles both.
    if (!app.linkora.download.PublicDownloads.exists(context, item.filePath)) {
        return false
    }
    val ext = item.ext.lowercase().ifBlank {
        if (item.kind == MediaKind.AUDIO) "mp3" else "mp4"
    }
    val mime = when (ext) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> if (item.kind == MediaKind.AUDIO) "audio/*" else "video/*"
    }
    val safeTitle = item.title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        .ifBlank { "Linkora" }
    val collection = if (item.kind == MediaKind.AUDIO)
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$safeTitle.$ext")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                if (item.kind == MediaKind.AUDIO) "Music/Linkora" else "Movies/Linkora",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(collection, values) ?: return false
    return try {
        val out = resolver.openOutputStream(uri) ?: return false
        out.use { o ->
            val input = app.linkora.download.PublicDownloads
                .openInput(context, item.filePath)
                ?: throw IllegalStateException("Source file unreadable")
            input.use { it.copyTo(o) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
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
    onTrimItem: (DownloadItem) -> Unit = {},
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
    // User-edited file name (title) for the fetched link. null = keep the
    // resolver's title. Reset when a different link lands.
    var customTitle by remember { mutableStateOf<String?>(null) }
    var editingName by remember { mutableStateOf(false) }
    val readyUrl = (state as? HomeState.Ready)?.media?.url
    LaunchedEffect(readyUrl) { customTitle = null }
    fun edited(media: ResolvedMedia): ResolvedMedia {
        val name = customTitle?.trim()
        return if (name.isNullOrEmpty()) media else media.copy(title = name.take(120))
    }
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
    val context = LocalContext.current

    // Fulfil "Save directly to Photos" exports whose download has
    // finished (see PendingGalleryExport). Runs on entry and
    // whenever the finished-items list changes; each pending export
    // is consumed once, whether the copy succeeds or not, and the
    // user is told either way instead of the toggle silently lying.
    LaunchedEffect(recent) {
        val pending = loadPendingGalleryExports(context)
        if (pending.isEmpty()) return@LaunchedEffect
        val weekMs = 7L * 24 * 60 * 60 * 1000
        val now = System.currentTimeMillis()
        val remaining = mutableListOf<PendingGalleryExport>()
        val matches = mutableListOf<DownloadItem>()
        for (p in pending) {
            val match = recent.firstOrNull { item ->
                item.id > p.baselineMaxId && item.url == p.url &&
                    item.kind == p.kind &&
                    item.ext.equals(p.ext, ignoreCase = true) &&
                    item.createdAt >= p.requestedAt - 5_000
            }
            when {
                match != null -> matches += match
                // Give up on exports whose download never landed
                // (deleted, cancelled) instead of matching some
                // unrelated future download of the same link.
                now - p.requestedAt > weekMs -> Unit
                else -> remaining += p
            }
        }
        // Claim matched exports before copying, so a recomposition
        // or tab switch mid-copy cannot export the same file twice.
        if (remaining.size != pending.size) {
            storePendingGalleryExports(context, remaining)
        }
        var exported = 0
        var failed = 0
        for (match in matches) {
            val ok = withContext(Dispatchers.IO) {
                exportCopyToDeviceLibrary(context, match)
            }
            if (ok) exported++ else failed++
        }
        if (exported > 0) {
            Toast.makeText(
                context,
                if (exported == 1) "Also saved to Photos / Music library"
                else "$exported files also saved to Photos / Music library",
                Toast.LENGTH_SHORT,
            ).show()
        }
        if (failed > 0) {
            Toast.makeText(
                context,
                "Saved in Linkora, but copying to Photos failed",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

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
        // Background quality enrich: if the format sheet is open
        // for this link, swap in the richer format list (sheet
        // state is keyed by URL, so the user's selection stays).
        if (state is HomeState.Ready && sheetFor?.url == state.media.url) {
            sheetFor = state.media
        }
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

    val homePadH = if (BuildConfig.IS_ARM32_BUILD) 16.dp else 18.dp
    val homeGap = if (BuildConfig.IS_ARM32_BUILD) 16.dp else 14.dp
    LazyColumn(
        Modifier.fillMaxSize().background(Color.Transparent)
            .ambientGlow(c.accent, alpha = 0.08f)
            .padding(horizontal = homePadH),
        verticalArrangement = Arrangement.spacedBy(homeGap),
    ) {
        item {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Wordmark(Modifier.weight(1f, fill = false))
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
                    Box(
                        Modifier.size(42.dp).clip(CircleShape)
                            .background(c.surface)
                            .border(1.dp, c.border, CircleShape)
                            .clickable { onToggleTheme() },
                        contentAlignment = Alignment.Center,
                    ) {
                        ThemeToggleIcon(isDark = c.isDark, tint = c.ink, modifier = Modifier.size(21.dp))
                    }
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
            // Figma: "Paste" on Home (D01); once a link is loaded the
            // extractor/loading screens show "Clear" (D03, P01-P03).
            // A hand-typed link that has not run yet keeps "Fetch".
            val loaded = state is HomeState.Ready ||
                state is HomeState.Loading || state is HomeState.PlaylistReady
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
                        Text("Paste YouTube, Instagram, Facebook, X, Reddit or TikTok link",
                            color = c.mutedInk, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                        value = linkText, onValueChange = onLinkChange, singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 14.sp),
                        cursorBrush = SolidColor(c.accent),
                        // Keyboard Go does what the pill does (it used
                        // to do nothing at all).
                        keyboardOptions = KeyboardOptions(
                            imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                when {
                                    linkText.isBlank() -> onPaste()
                                    loaded -> onClear()
                                    else -> onResolve(linkText)
                                }
                            }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
                        .clickable {
                            when {
                                linkText.isBlank() -> onPaste()
                                loaded -> onClear()
                                else -> onResolve(linkText)
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    AnimatedContent(
                        targetState = when {
                            linkText.isBlank() -> "Paste"
                            loaded -> "Clear"
                            else -> "Fetch"
                        },
                        transitionSpec = {
                            (fadeIn(tween(150)) + slideInVertically(tween(180)) { it / 3 }) togetherWith
                                (fadeOut(tween(120)) + slideOutVertically(tween(140)) { -it / 3 })
                        },
                        label = "pasteBtnLabel",
                    ) { label ->
                        Text(label, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                    }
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
                            textAlign = TextAlign.Center,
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
                val editedMedia = edited(s.media)
                PreviewCardEntrance("ready-" + s.media.url) {
                if (editedMedia.platform == Platform.YOUTUBE ||
                    editedMedia.platform == Platform.UNKNOWN
                ) {
                    MediaCard(
                        media = editedMedia, fromClipboard = s.fromClipboard,
                        defaultQuality = defaultQuality,
                        defaultAudio = defaultAudio,
                        onClose = onClear,
                        onEditName = { editingName = true },
                        onQuickDownload = { format -> onDownload(editedMedia, format) },
                        onMoreFormats = { sheetFor = editedMedia },
                    )
                } else {
                    ExtractorCard(
                        media = editedMedia, fromClipboard = s.fromClipboard,
                        defaultQuality = defaultQuality,
                        defaultAudio = defaultAudio,
                        onClose = onClear,
                        onEditName = { editingName = true },
                        onDownload = { format -> onDownload(editedMedia, format) },
                        onMoreFormats = { sheetFor = editedMedia },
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
                    if (searchQuery.isNotEmpty() ||
                        searchResults != null || searchError != null
                    ) {
                        Icon(Icons.Filled.Close, "Clear search",
                            tint = c.secondaryInk,
                            modifier = Modifier.size(20.dp).clickable {
                                searchQuery = ""
                                searchResults = null
                                searchError = null
                            }.padding(2.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .background(c.raised)
                            // Blank query used to swallow the tap.
                            .clickable(
                                enabled = !searching && searchQuery.isNotBlank(),
                            ) { runSearch() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(if (searching) "…" else "Search",
                            color = if (searchQuery.isBlank() && !searching)
                                c.mutedInk else c.ink,
                            fontWeight = FontWeight.Bold,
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
                SearchResultRow(
                    result,
                    resolving = resolvingUrl == result.url,
                    // While one result resolves, the rest are
                    // disabled instead of silently swallowing taps.
                    enabled = resolvingUrl == null || resolvingUrl == result.url,
                ) {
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
            onTrim = { optionsFor = null; onTrimItem(item) },
        )
    }
    sheetFor?.let { rawMedia ->
        val media = edited(rawMedia)
        FormatSheet(
            media = media,
            defaultQuality = defaultQuality,
            defaultAudio = defaultAudio,
            onDismiss = { sheetFor = null },
            onTitleChange = { customTitle = it },
            onDownload = { format, saveToGallery ->
                sheetFor = null
                val chosen = edited(rawMedia)
                if (saveToGallery) {
                    queueGalleryExport(
                        context, chosen, format,
                        baselineMaxId = recent.maxOfOrNull { it.id } ?: 0L,
                    )
                }
                onDownload(chosen, format)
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
    if (editingName) {
        val ready = state as? HomeState.Ready
        val currentTitle = ready?.let { edited(it.media).title }.orEmpty()
        var draft by remember(currentTitle) { mutableStateOf(currentTitle) }
        AlertDialog(
            onDismissRequest = { editingName = false },
            containerColor = c.surface,
            title = {
                Text("File name", color = c.ink, fontWeight = FontWeight.Bold,
                    fontSize = 18.sp)
            },
            text = {
                Column {
                    Text("Used for the saved file and in History.",
                        color = c.secondaryInk, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(c.raised).border(1.dp, c.border,
                                RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        if (draft.isEmpty()) {
                            Text("Video name", color = c.mutedInk, fontSize = 14.5.sp)
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it.replace("\n", " ").take(120) },
                            singleLine = true,
                            textStyle = TextStyle(color = c.ink, fontSize = 14.5.sp),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                customTitle = draft.trim().takeIf { it.isNotEmpty() }
                                editingName = false
                            }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    customTitle = draft.trim().takeIf { it.isNotEmpty() }
                    editingName = false
                }) {
                    Text("Save", color = c.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingName = false }) {
                    Text("Cancel", color = c.secondaryInk,
                        fontWeight = FontWeight.Bold)
                }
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


/** Delegates to the unit-tested pure logic in data/Models.kt. */
private fun preferredFormat(
    formats: List<FormatOption>,
    kind: MediaKind,
    defaultQuality: String,
    defaultAudio: String,
): FormatOption? = pickPreferredFormat(formats, kind, defaultQuality, defaultAudio)

@Composable
private fun MediaCard(
    media: ResolvedMedia,
    fromClipboard: Boolean,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    onClose: () -> Unit,
    onEditName: () -> Unit = {},
    onQuickDownload: (FormatOption) -> Unit,
    onMoreFormats: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(media.url) {
        mutableStateOf(
            if (media.formats.any { it.kind == MediaKind.VIDEO })
                MediaKind.VIDEO else MediaKind.AUDIO
        )
    }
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(media.title, color = c.ink, fontSize = 19.sp,
                fontWeight = FontWeight.Bold, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                    .background(c.raised).clickable { onEditName() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Edit, "Edit file name", tint = c.secondaryInk,
                    modifier = Modifier.size(17.dp))
            }
        }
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
                    // A kind with no formats is a dead end (empty
                    // list, disabled Download): disable its segment.
                    val available = media.formats.any { it.kind == k }
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (selected) c.surface else Color.Transparent)
                            .border(1.dp, if (selected) c.border else Color.Transparent,
                                RoundedCornerShape(12.dp))
                            .clickable(enabled = available) { kind = k },
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (k == MediaKind.VIDEO) Icons.Filled.Videocam
                                else Icons.Filled.MusicNote,
                                null, modifier = Modifier.size(19.dp),
                                tint = when {
                                    !available -> c.mutedInk
                                    selected -> c.ink
                                    else -> c.secondaryInk
                                },
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.Bold,
                                color = when {
                                    !available -> c.mutedInk
                                    selected -> c.ink
                                    else -> c.secondaryInk
                                })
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
    onEditName: () -> Unit = {},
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
        Platform.TIKTOK -> "Save TikTok video"
        else -> "Save video"
    }
    val saveSubtitle = listOfNotNull(
        listOfNotNull(res, video?.ext?.uppercase()).joinToString(" ")
            .ifBlank { null },
        when (media.platform) {
            Platform.FACEBOOK -> "HD"
            Platform.X -> fpsOf(video)
            Platform.REDDIT -> "Merged"
            Platform.TIKTOK -> "No watermark"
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
        Platform.TIKTOK -> listOfNotNull(
            media.author.takeIf { it.isNotBlank() }?.let { "Posted by $it" },
            "Watermark-free stream",
            formatDuration(media.durationSec).takeIf { it.isNotBlank() },
        ).joinToString(" \u00b7 ")
        else -> ""
    }
    val thumbChip = when (media.platform) {
        Platform.FACEBOOK -> "HD Watch"
        Platform.X -> fpsOf(video)
        Platform.REDDIT -> "Audio merged"
        Platform.TIKTOK -> "No watermark"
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(media.title, color = c.ink, fontSize = 17.sp,
                fontWeight = FontWeight.Bold, maxLines = 3,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                    .background(c.raised).clickable { onEditName() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Edit, "Edit file name", tint = c.secondaryInk,
                    modifier = Modifier.size(17.dp))
            }
        }
        if (subline.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subline, color = c.secondaryInk, fontSize = 13.sp)
        }
        if (media.platform == Platform.INSTAGRAM || media.platform == Platform.TIKTOK) {
            Spacer(Modifier.height(18.dp))
            Text(
                if (media.platform == Platform.TIKTOK) "Save TikTok or extract audio"
                else "Save Reel or extract audio",
                color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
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
        // No audio formats resolved: the whole extract section
        // (chips + disabled button) would be a dead end, hide it.
        if (audios.isNotEmpty()) {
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(
    media: ResolvedMedia,
    defaultQuality: String = "1080p MP4",
    defaultAudio: String = "MP3 320k",
    /** Optional: when set, the sheet shows an editable file name field
     *  ("Save as") that updates the title used for the saved file. */
    onTitleChange: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
    /** Second argument: the "Save directly to Photos" toggle. */
    onDownload: (FormatOption, Boolean) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var kind by remember(media.url) {
        mutableStateOf(
            if (media.formats.any { it.kind == MediaKind.VIDEO })
                MediaKind.VIDEO else MediaKind.AUDIO
        )
    }
    var selected by remember(media.url) {
        mutableStateOf(
            preferredFormat(media.formats, kind,
                defaultQuality, defaultAudio) ?: media.formats.firstOrNull()
        )
    }
    var saveToGallery by remember(media.url) { mutableStateOf(true) }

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
        // weight(fill=false): footer (save toggle + Download) is
        // reserved first; the list shrinks in short windows
        // instead of clipping the button off the sheet.
        LazyColumn(Modifier.weight(1f, fill = false)
            .heightIn(max = 520.dp)) {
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
                        val available = media.formats.any { it.kind == k }
                        Box(
                            Modifier.weight(1f).heightIn(min = 50.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) c.surface else Color.Transparent)
                                .clickable(enabled = available) {
                                    kind = k
                                    selected = preferredFormat(
                                        media.formats, k,
                                        defaultQuality, defaultAudio)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                color = when {
                                    !available -> c.mutedInk
                                    sel -> c.ink
                                    else -> c.secondaryInk
                                })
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
            if (onTitleChange != null) {
                Spacer(Modifier.height(12.dp))
                Text("FILE NAME", color = c.mutedInk, fontSize = 11.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(c.raised)
                        .border(1.dp, c.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Edit, null, tint = c.mutedInk,
                        modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(
                        value = media.title,
                        onValueChange = {
                            onTitleChange(it.replace("\n", " ").take(120))
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 14.sp),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.raised)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (kind == MediaKind.AUDIO)
                            "Save directly to Music library"
                        else "Save directly to Photos",
                        color = c.ink,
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
            ) { selected?.let { onDownload(it, saveToGallery) } }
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
    val engineStatus by app.linkora.engine.OnDevice.engineStatus.collectAsState()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(18.dp),
    ) {
        // E03: "Fetching info..." (or live "Updating engine...") + link + Stop.
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = c.accent, modifier = Modifier.size(20.dp),
                strokeWidth = 2.5.dp)
            Spacer(Modifier.width(12.dp))
            Text(engineStatus ?: "Fetching info...", color = c.accent, fontWeight = FontWeight.Bold)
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
            SkeletonShimmerBox(Modifier.fillMaxWidth().aspectRatio(16f / 9f), corner = 18)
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
            SkeletonShimmerBox(Modifier.fillMaxWidth(0.8f).height(16.dp), corner = 8)
            Spacer(Modifier.height(8.dp))
            SkeletonShimmerBox(Modifier.fillMaxWidth(0.5f).height(14.dp), corner = 7)
        }
        Spacer(Modifier.height(16.dp))
        ShimmerStatusText("Resolving streams")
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
    // "Retry in 5s" (server busy) now actually waits: the button
    // counts down disabled instead of retrying instantly.
    var retryIn by remember(kind, message) {
        mutableStateOf(if (kind == ResolveResult.Kind.SERVER_BUSY) 5 else 0)
    }
    LaunchedEffect(kind, message) {
        while (retryIn > 0) {
            delay(1_000)
            retryIn--
        }
    }
    val (title, body, action) = when (kind) {
        ResolveResult.Kind.INVALID -> Triple(
            "Invalid or unsupported link",
            "Paste a valid YouTube, Instagram, Facebook, X, Reddit, or TikTok video link.",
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
        Modifier.fillMaxWidth()
            .shakeOnError(kind.name + message)
            .clip(RoundedCornerShape(22.dp)).background(c.surface)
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
                    .clickable(enabled = retryIn == 0) {
                        if (action == "Retry" || action == "Retry in 5s") onRetry()
                        else onClear()
                    }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
            ) {
                Text(
                    if (retryIn > 0) "Retry in ${retryIn}s" else action,
                    color = if (retryIn > 0) c.mutedInk else c.ink,
                    fontWeight = FontWeight.Bold,
                )
            }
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
private fun SearchResultRow(
    item: SearchItem,
    resolving: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(18.dp))
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .clickable(enabled = enabled) { onClick() }.padding(12.dp),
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
