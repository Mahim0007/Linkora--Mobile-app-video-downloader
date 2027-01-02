package app.linkora.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.BuildConfig
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.TabularMonoFeatures

private enum class LibrarySort(val label: String) {
    NEWEST("Newest"), OLDEST("Oldest"), LARGEST("Largest"), NAME("Name")
}

/** Human ETA: "45s left", "3m 20s left", "1h 05m left" (never "3725s"). */
internal fun formatEta(seconds: Long): String = when {
    seconds <= 0 -> "Almost done"
    seconds < 60 -> "${seconds}s left"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s left"
    else -> "${seconds / 3600}h %02dm left".format((seconds % 3600) / 60)
}

@Composable
fun LibraryScreen(
    items: List<DownloadItem>,
    speeds: Map<Long, Long>,
    startingIds: Set<Long> = emptySet(),
    onPlay: (DownloadItem) -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onDelete: (DownloadItem, Boolean) -> Unit,
    onOpenWith: (DownloadItem) -> Unit = {},
    onRename: (Long, String) -> Unit,
    onShare: (DownloadItem) -> Unit,
    onPasteLink: () -> Unit,
    onToggleFavorite: (DownloadItem) -> Unit = {},
    onTrim: (DownloadItem) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    var sort by remember { mutableStateOf(LibrarySort.NEWEST) }
    var sortOpen by remember { mutableStateOf(false) }
    var optionsFor by remember { mutableStateOf<DownloadItem?>(null) }
    var downloadingFor by remember { mutableStateOf<DownloadItem?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    var confirmDeleteItem by remember { mutableStateOf<DownloadItem?>(null) }

    // Back steps out of transient modes before leaving the tab:
    // sort dropdown -> selection mode -> search query. Sheets and
    // dialogs above handle their own back first.
    BackHandler(enabled = sortOpen || selecting || query.isNotEmpty()) {
        when {
            sortOpen -> sortOpen = false
            selecting -> { selecting = false; selectedIds = emptySet() }
            else -> query = ""
        }
    }

    // Keep selection honest as items change underneath (download finishes,
    // item deleted elsewhere); leave select mode when nothing is saved.
    LaunchedEffect(items) {
        val savedIds = items.filter { it.state == DownloadState.DONE }
            .mapTo(HashSet()) { it.id }
        selectedIds = selectedIds.intersect(savedIds)
        if (savedIds.isEmpty()) selecting = false
    }

    val done = items.filter { it.state == DownloadState.DONE }
    val totalOnDevice = done.sumOf { it.totalBytes }
    // D04 chip order first; Favorites + remaining platforms follow.
    // Built from Platform.supported so new platforms (e.g. TikTok) are
    // never silently missing from the filter row.
    val filters = listOf(
        "All", "Video", "Audio", "YouTube", "Instagram",
        "Favorites",
    ) + Platform.supported.map { it.label }
        .filter { it != "YouTube" && it != "Instagram" }
    // Optimistic undo queue: hides a deleted item immediately and waits
    // 4 s (countdown ring + swipe-to-dismiss) before permanent removal.
    var pendingUndo by remember { mutableStateOf<Pair<DownloadItem, Boolean>?>(null) }

    fun scheduleDeleteWithUndo(item: DownloadItem, deleteFile: Boolean) {
        pendingUndo?.let { (prev, prevDel) -> onDelete(prev, prevDel) }
        pendingUndo = item to deleteFile
    }

    // Memoized so progress/speed ticks don't re-filter and re-sort the list.
    val visible = remember(items, filter, query, pendingUndo) {
        val hiddenId = pendingUndo?.first?.id
        items.filter { item ->
            if (item.id == hiddenId) return@filter false
            val matchesFilter = when (filter) {
                "All" -> true
                "Favorites" -> item.favorite
                "Video" -> item.kind == MediaKind.VIDEO
                "Audio" -> item.kind == MediaKind.AUDIO
                else -> item.platform.label == filter
            }
            matchesFilter && (query.isBlank() ||
                item.title.contains(query, ignoreCase = true) ||
                item.author.contains(query, ignoreCase = true))
        }
    }
    // Sort applies to every section, not just saved items: picking
    // "Name"/"Largest" used to leave active and failed rows in
    // whatever order they arrived, so the control looked broken
    // whenever the saved list was empty.
    fun sorted(list: List<DownloadItem>): List<DownloadItem> = when (sort) {
        LibrarySort.NEWEST -> list.sortedByDescending { it.createdAt }
        LibrarySort.OLDEST -> list.sortedBy { it.createdAt }
        LibrarySort.LARGEST -> list.sortedByDescending { it.totalBytes }
        LibrarySort.NAME -> list.sortedBy { it.title.lowercase() }
    }
    val active = sorted(visible.filter {
        it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED ||
            it.state == DownloadState.PAUSED
    })
    val saved = remember(visible, sort) {
        sorted(visible.filter { it.state == DownloadState.DONE })
    }
    val failed = sorted(visible.filter { it.state == DownloadState.FAILED })
    // Cancelled downloads used to match no section at all: after
    // tapping Cancel the row vanished but search/filter/sort stayed
    // over a blank list, with no way to retry or delete the entry.
    val cancelled = sorted(visible.filter { it.state == DownloadState.CANCELLED })

    fun toggleSelected(id: Long) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    fun exitSelecting() {
        selecting = false
        selectedIds = emptySet()
    }

    val libPadH = if (BuildConfig.IS_ARM32_BUILD) 16.dp else 18.dp
    val libGap = if (BuildConfig.IS_ARM32_BUILD) 12.dp else 12.dp
    Box(Modifier.fillMaxSize().background(Color.Transparent)) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = libPadH),
        verticalArrangement = Arrangement.spacedBy(libGap),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            if (selecting) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(c.surface)
                        .border(1.dp, c.accent.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Close, "Exit selection", tint = c.ink,
                        modifier = Modifier.size(24.dp).clickable { exitSelecting() })
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "${selectedIds.size} selected", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    // Select-all acts on the visible (filtered)
                    // saved items only, unioning with / removing
                    // from any selection made under another filter
                    // instead of silently discarding it.
                    val visibleSavedIds = saved.mapTo(HashSet()) { it.id }
                    val allVisibleSelected = visibleSavedIds.isNotEmpty() &&
                        selectedIds.containsAll(visibleSavedIds)
                    Text(
                        if (allVisibleSelected) "Clear" else "Select all",
                        color = if (visibleSavedIds.isEmpty()) c.mutedInk
                            else c.secondaryInk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        modifier = Modifier.clickable(
                            enabled = visibleSavedIds.isNotEmpty(),
                        ) {
                            selectedIds = if (allVisibleSelected)
                                selectedIds - visibleSavedIds
                            else selectedIds + visibleSavedIds
                        }.padding(8.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(12.dp))
                            .background(if (selectedIds.isEmpty()) c.raised else c.accentSoft)
                            .clickable(enabled = selectedIds.isNotEmpty()) {
                                confirmDeleteSelected = true
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Delete, "Delete selected",
                            tint = if (selectedIds.isEmpty()) c.mutedInk else c.accent,
                            modifier = Modifier.size(19.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Delete",
                            color = if (selectedIds.isEmpty()) c.mutedInk else c.accent,
                            fontWeight = FontWeight.Bold, fontSize = 13.5.sp,
                        )
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Library", color = c.ink, fontSize = 30.sp,
                            fontWeight = FontWeight.ExtraBold)
                        Text(
                            "${done.size} saved items · " +
                                "${if (totalOnDevice > 0) figmaBytes(totalOnDevice) else "0 MB"} on device",
                            color = c.secondaryInk, fontSize = 13.sp,
                            fontFamily = MonoFont,
                            style = TextStyle(fontFeatureSettings = TabularMonoFeatures),
                        )
                    }
                    // Only when something visible can actually be
                    // selected; under a filter with no saved items
                    // this used to open an empty selection mode.
                    if (saved.isNotEmpty()) {
                        Text(
                            "Select", color = c.secondaryInk,
                            fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                .background(c.surface)
                                .border(1.dp, c.border, RoundedCornerShape(12.dp))
                                .clickable { selecting = true }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            if (items.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Search, null, tint = c.mutedInk, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search saved history",
                        color = c.mutedInk, fontSize = 14.sp)
                    BasicTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        textStyle = TextStyle(color = c.ink, fontSize = 14.sp),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(Icons.Filled.Close, "Clear search", tint = c.secondaryInk,
                        modifier = Modifier.size(20.dp).clickable { query = "" })
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters) { f ->
                    val sel = filter == f
                    Box(
                        Modifier.clip(RoundedCornerShape(999.dp))
                            .background(if (sel) c.ink else c.surface)
                            .border(1.dp, c.border, RoundedCornerShape(999.dp))
                            .clickable { filter = f }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(f, fontSize = 13.5.sp, fontWeight = FontWeight.Bold,
                            color = if (sel) c.canvas else c.secondaryInk)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // Single sort bar; tap expands the options vertically,
            // tap again (or pick one) collapses it.
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(16.dp)),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable { sortOpen = !sortOpen }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sort", color = c.mutedInk, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(12.dp))
                    Text(sort.label, color = c.ink, fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Icon(
                        if (sortOpen) Icons.Filled.KeyboardArrowUp
                        else Icons.Filled.KeyboardArrowDown,
                        if (sortOpen) "Collapse sort options"
                        else "Expand sort options",
                        tint = c.secondaryInk, modifier = Modifier.size(22.dp),
                    )
                }
                AnimatedVisibility(
                    visible = sortOpen,
                    enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
                ) {
                    Column {
                        LibrarySort.entries.forEach { option ->
                            val sel = sort == option
                            Row(
                                Modifier.fillMaxWidth()
                                    .background(if (sel) c.accentSoft else Color.Transparent)
                                    .clickable { sort = option; sortOpen = false }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(option.label, fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (sel) c.accent else c.ink,
                                    modifier = Modifier.weight(1f))
                                if (sel) Icon(Icons.Filled.Check, "Selected",
                                    tint = c.accent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
            if (done.isNotEmpty() && !selecting) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Tip: long-press a file to select many at once. " +
                        "Tap the 3-dot menu for copy link, original page and file details.",
                    color = c.mutedInk, fontSize = 12.sp,
                )
            }
            if (query.isNotBlank() || filter != "All") {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${visible.size} result${if (visible.size == 1) "" else "s"}",
                        color = c.secondaryInk, fontSize = 12.5.sp,
                        fontFamily = MonoFont,
                        style = TextStyle(fontFeatureSettings = TabularMonoFeatures),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "Clear filters", color = c.accent, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { query = ""; filter = "All" }
                            .padding(6.dp),
                    )
                }
            }
            }
        }

        if (items.isEmpty()) {
            item { EmptyLibrary(onPasteLink) }
        } else if (visible.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Filled.Search, null, tint = c.mutedInk,
                        modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        if (filter == "Favorites" && query.isBlank())
                            "No favorites yet" else "No matching files",
                        color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            filter == "Favorites" && query.isBlank() ->
                                "Tap the heart on any saved file to keep it here."
                            query.isNotBlank() ->
                                "Nothing in your saved history matched \"$query\". " +
                                    "Check the spelling or clear filters."
                            else ->
                                "Nothing saved under the \"$filter\" filter yet."
                        },
                        color = c.secondaryInk, fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Box(
                        Modifier.clip(RoundedCornerShape(14.dp)).background(c.ink)
                            .clickable { query = ""; filter = "All" }
                            .padding(horizontal = 22.dp, vertical = 13.dp),
                    ) {
                        Text(
                            if (filter == "All") "Clear search"
                            else "Clear search & filters",
                            color = c.canvas, fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        items(active, key = { it.id }) { item ->
            ActiveDownloadCard(
                item = item, speed = speeds[item.id] ?: 0,
                starting = item.id in startingIds,
                onClick = { downloadingFor = item },
                onPause = { onPause(item.id) },
                onResume = { onResume(item.id) },
                onDelete = { confirmDeleteItem = item },
            )
        }
        if (saved.isNotEmpty()) {
            val startOfToday = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val savedToday = saved.filter { it.createdAt >= startOfToday }
            val savedEarlier = saved.filter { it.createdAt < startOfToday }
            // D04: "Saved today" then "Earlier" in newest-first order.
            val grouped = sort == LibrarySort.NEWEST && filter != "Favorites"
            if (grouped) {
                if (savedToday.isNotEmpty()) {
                    item { SectionTitle("Saved today") }
                    items(savedToday, key = { it.id }) { item ->
                        SavedRow(item, selecting, selectedIds,
                            onToggleSelect = { toggleSelected(item.id) },
                            onLongSelect = {
                                selecting = true; selectedIds = setOf(item.id)
                            },
                            onPlay = { onPlay(item) },
                            onToggleFavorite = { onToggleFavorite(item) },
                            onOptions = { optionsFor = item })
                    }
                }
                if (savedEarlier.isNotEmpty()) {
                    item { SectionTitle("Earlier") }
                    items(savedEarlier, key = { it.id }) { item ->
                        SavedRow(item, selecting, selectedIds,
                            onToggleSelect = { toggleSelected(item.id) },
                            onLongSelect = {
                                selecting = true; selectedIds = setOf(item.id)
                            },
                            onPlay = { onPlay(item) },
                            onToggleFavorite = { onToggleFavorite(item) },
                            onOptions = { optionsFor = item })
                    }
                }
            } else {
                item {
                    SectionTitle(
                        if (filter == "Favorites") "Favorites"
                        else "Saved on this phone"
                    )
                }
                items(saved, key = { it.id }) { item ->
                    SavedRow(item, selecting, selectedIds,
                        onToggleSelect = { toggleSelected(item.id) },
                        onLongSelect = {
                            selecting = true; selectedIds = setOf(item.id)
                        },
                        onPlay = { onPlay(item) },
                        onToggleFavorite = { onToggleFavorite(item) },
                        onOptions = { optionsFor = item })
                }
            }
        }
        if (failed.isNotEmpty()) {
            item { SectionTitle("Failed") }
            items(failed, key = { it.id }) { item ->
                DownloadRow(item, onClick = { onResume(item.id) }) {
                    Icon(Icons.Filled.Refresh, "Retry", tint = c.accent,
                        modifier = Modifier.size(22.dp).clickable { onResume(item.id) })
                    Spacer(Modifier.width(10.dp))
                    Icon(Icons.Filled.Delete, "Delete download", tint = c.accent,
                        modifier = Modifier.size(22.dp)
                            .clickable { confirmDeleteItem = item })
                }
            }
        }
        if (cancelled.isNotEmpty()) {
            item { SectionTitle("Cancelled") }
            items(cancelled, key = { it.id }) { item ->
                DownloadRow(item, onClick = { onResume(item.id) }) {
                    Icon(Icons.Filled.Refresh, "Download again", tint = c.accent,
                        modifier = Modifier.size(22.dp).clickable { onResume(item.id) })
                    Spacer(Modifier.width(10.dp))
                    Icon(Icons.Filled.Delete, "Delete download", tint = c.accent,
                        modifier = Modifier.size(22.dp)
                            .clickable { confirmDeleteItem = item })
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
    pendingUndo?.let { (undoItem, undoDeleteFile) ->
        UndoToastBanner(
            message = "Removed \"${undoItem.title.take(28)}\"",
            onUndo = { pendingUndo = null },
            onDismiss = {
                pendingUndo = null
                onDelete(undoItem, undoDeleteFile)
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
    }

    optionsFor?.let { item ->
        FileOptionsSheet(
            item = item,
            onDismiss = { optionsFor = null },
            onPlay = { optionsFor = null; onPlay(item) },
            onShare = { optionsFor = null; onShare(item) },
            onOpenWith = { optionsFor = null; onOpenWith(item) },
            onRename = { name -> onRename(item.id, name) },
            onDelete = { deleteFile ->
                optionsFor = null
                if (deleteFile) onDelete(item, true)
                else scheduleDeleteWithUndo(item, false)
            },
            onToggleFavorite = { optionsFor = null; onToggleFavorite(item) },
            onTrim = { optionsFor = null; onTrim(item) },
        )
    }
    downloadingFor?.let { item ->
        val live = items.firstOrNull { it.id == item.id } ?: item
        DownloadingSheet(
            item = live,
            queue = items.filter {
                it.id != live.id &&
                    (it.state == DownloadState.QUEUED ||
                        it.state == DownloadState.PAUSED)
            },
            speed = speeds[live.id] ?: 0,
            starting = live.id in startingIds,
            onDismiss = { downloadingFor = null },
            onPause = { onPause(live.id) },
            onResume = { onResume(live.id) },
            onCancel = { downloadingFor = null; onCancel(live.id) },
            onDelete = { target ->
                if (target.id == live.id) downloadingFor = null
                onDelete(target, true)
            },
            onClearQueue = {
                items.filter {
                    it.id != live.id &&
                        (it.state == DownloadState.QUEUED ||
                            it.state == DownloadState.PAUSED)
                }.forEach { onCancel(it.id) }
            },
            onSelectQueueItem = { downloadingFor = it },
        )
    }
    confirmDeleteItem?.let { item ->
        DeleteDownloadDialog(
            item = item,
            onDismiss = { confirmDeleteItem = null },
            onConfirm = {
                confirmDeleteItem = null
                onDelete(item, true)
            },
        )
    }
    if (confirmDeleteSelected) {
        // All selected items, including ones selected under a
        // different filter/search than the current one.
        val selectedItems = done.filter { it.id in selectedIds }
        val count = selectedItems.size
        val noun = if (count == 1) "file" else "files"
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text("Delete $count $noun?") },
            text = {
                Column {
                    Text(
                        "Choose how to delete the selected $count $noun " +
                            "(${figmaBytes(selectedItems.sumOf { it.totalBytes })}):"
                    )
                    Spacer(Modifier.height(14.dp))
                    DeleteChoiceRow(
                        "Delete from this app",
                        "Removes them from Linkora history only. " +
                            "Files stay on your device.",
                    ) {
                        confirmDeleteSelected = false
                        selectedItems.forEach { onDelete(it, false) }
                        exitSelecting()
                    }
                    Spacer(Modifier.height(8.dp))
                    DeleteChoiceRow(
                        "Delete from device",
                        "Permanently deletes the files from device " +
                            "storage and from Linkora.",
                        danger = true,
                    ) {
                        confirmDeleteSelected = false
                        selectedItems.forEach { onDelete(it, true) }
                        exitSelecting()
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun EmptyLibrary(onPasteLink: () -> Unit) {
    val c = LocalLinkoraColors.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 70.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(c.surface)
                .border(1.dp, c.border, RoundedCornerShape(26.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Download, null, tint = c.accent, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(20.dp))
        Text("No saved media yet", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            "Copy any link from YouTube, Instagram, Facebook, X, Reddit, or TikTok " +
                "to save video or audio offline.",
            color = c.secondaryInk, fontSize = 14.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.clip(RoundedCornerShape(16.dp)).background(c.ink)
                .clickable { onPasteLink() }.padding(horizontal = 26.dp, vertical = 15.dp),
        ) { Text("Paste a link", color = c.canvas, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
    }
}

@Composable
private fun ActiveDownloadCard(
    item: DownloadItem, speed: Long,
    starting: Boolean = false,
    onClick: () -> Unit, onPause: () -> Unit, onResume: () -> Unit,
    onDelete: () -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val animatedProgress = rememberAnimatedProgress(item.progress)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface)
            .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .clickable { onClick() }.padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Thumb(item.thumbnailUrl ?: youtubeThumbnailUrl(item.url), item.kind, Modifier.size(52.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, color = c.ink, fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row {
                    Text(
                        "${item.platform.label} · ${displayFormat(item)} · ",
                        color = c.secondaryInk, fontSize = 12.5.sp,
                    )
                    Text(
                        when {
                            starting -> "Starting\u2026"
                            item.state == DownloadState.DOWNLOADING -> "Saving"
                            item.state == DownloadState.PAUSED -> "Paused"
                            else -> "Waiting in queue"
                        },
                        color = c.accent, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(c.raised)
                    .clickable {
                        // Queued items pause too; resuming an
                        // already-queued item was a silent no-op
                        // behind a Play icon.
                        if (item.state == DownloadState.PAUSED) onResume()
                        else onPause()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (item.state == DownloadState.PAUSED) Icons.Filled.PlayArrow
                    else Icons.Filled.Pause,
                    contentDescription = if (item.state == DownloadState.PAUSED)
                        "Resume download" else "Pause download",
                    tint = c.ink,
                )
            }
            Spacer(Modifier.width(8.dp))
            // Paused/queued downloads must be deletable, not only
            // resumable. Delete icon (was a 3-dot menu icon that
            // opened no menu, just the delete confirmation).
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(c.raised)
                    .clickable { onDelete() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Delete, "Delete download", tint = c.accent)
            }
        }
        Spacer(Modifier.height(12.dp))
        AnimatedDownloadBar(
            progress = item.progress,
            active = item.state == DownloadState.DOWNLOADING,
            indeterminate = starting,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (starting) "Preparing streams\u2026"
                else "${figmaBytes(item.downloadedBytes)} / ${figmaBytes(item.totalBytes)}" +
                    " (${(animatedProgress * 100).toInt()}%)",
                color = c.secondaryInk, fontSize = 12.5.sp, fontFamily = MonoFont,
            )
            if (speed > 0) {
                val remaining = if (item.totalBytes > item.downloadedBytes)
                    (item.totalBytes - item.downloadedBytes) / speed else 0
                Text("${figmaBytes(speed)}/s · ${formatEta(remaining)}",
                    color = c.secondaryInk, fontSize = 12.5.sp,
                    fontFamily = MonoFont)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadingSheet(
    item: DownloadItem,
    queue: List<DownloadItem>,
    speed: Long,
    starting: Boolean = false,
    onDismiss: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onClearQueue: () -> Unit = {},
    onDelete: (DownloadItem) -> Unit = {},
    onSelectQueueItem: (DownloadItem) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    var confirmDelete by remember { mutableStateOf<DownloadItem?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        // Scrollable: ring + stats + buttons + queue exceed the
        // sheet height in landscape / split-screen / large font,
        // and Pause/Cancel/Delete must stay reachable.
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp).padding(bottom = 30.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (starting) "Starting download\u2026" else "Active download",
                    color = c.ink, fontWeight = FontWeight.Bold,
                    fontSize = 18.sp)
                if (queue.isNotEmpty()) {
                    Text(
                        "${queue.size} in queue", color = c.accent, fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(999.dp))
                            .background(c.accentSoft)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            val animatedProgress = rememberAnimatedProgress(item.progress)
            Box(contentAlignment = Alignment.Center) {
                val accent = c.accent; val track = c.raised
                Canvas(Modifier.size(190.dp)) {
                    val stroke = 16.dp.toPx()
                    drawArc(track, -90f, 360f, false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round))
                    drawArc(
                        brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                            listOf(accent, Color(0xFFFF6B4A), Color(0xFFFF2D55), accent),
                        ),
                        startAngle = -90f,
                        sweepAngle = 360f * animatedProgress,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${(animatedProgress * 100).toInt()}%", color = c.ink,
                        fontSize = 42.sp, fontWeight = FontWeight.ExtraBold)
                    if (speed > 0) Text("${figmaBytes(speed)}/s", color = c.accent,
                        fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(item.title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${item.platform.label} · ${displayFormat(item)}",
                color = c.secondaryInk, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
            AnimatedDownloadBar(
                progress = item.progress,
                active = item.state == DownloadState.DOWNLOADING,
                indeterminate = starting,
            )
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatBox(Modifier.weight(1f), figmaBytes(item.downloadedBytes), "Downloaded")
                StatBox(Modifier.weight(1f), figmaBytes(item.totalBytes), "Total size")
                StatBox(
                    Modifier.weight(1f),
                    if (speed > 0 && item.totalBytes > item.downloadedBytes)
                        formatEta((item.totalBytes - item.downloadedBytes) / speed) else "—",
                    "Remaining",
                )
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                        .background(c.ink)
                        .clickable {
                            // Queued pauses; only a paused item
                            // resumes (resuming a queued item was
                            // a no-op).
                            if (item.state == DownloadState.PAUSED) onResume()
                            else onPause()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (item.state == DownloadState.PAUSED) "Resume" else "Pause",
                        color = c.canvas, fontWeight = FontWeight.Bold, fontSize = 15.5.sp,
                    )
                }
                Box(
                    Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                        .background(c.accentSoft).clickable { onCancel() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Cancel", color = c.accent, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
            // Delete removes the download, its partial file and its
            // history entry (works paused, queued or downloading).
            Row(
                Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.accentSoft)
                    .clickable { confirmDelete = item },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Delete, null, tint = c.accent,
                    modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Delete download", color = c.accent,
                    fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
            }
            if (queue.isNotEmpty()) {
                Spacer(Modifier.height(22.dp))
                SectionTitle("Up next in queue", "Clear all", c.accent) { onClearQueue() }
                queue.take(6).forEach { q ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp)
                            .clip(RoundedCornerShape(16.dp)).background(c.raised)
                            // Tapping a queued row opens that
                            // download in this sheet (was dead).
                            .clickable { onSelectQueueItem(q) }
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(q.title, color = c.ink, fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text("${q.platform.label} · ${displayFormat(q)} · ${figmaBytes(q.totalBytes)}",
                                color = c.secondaryInk, fontSize = 12.sp)
                        }
                        Text(
                            if (q.state == DownloadState.PAUSED) "Paused" else "Waiting",
                            color = if (q.state == DownloadState.PAUSED) c.accent
                                    else c.secondaryInk,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(10.dp))
                        Icon(Icons.Filled.Delete, "Delete queued download",
                            tint = c.accent, modifier = Modifier.size(20.dp)
                                .clickable { confirmDelete = q })
                    }
                }
            }
        }
    }
    confirmDelete?.let { target ->
        DeleteDownloadDialog(
            item = target,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                confirmDelete = null
                onDelete(target)
            },
        )
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete this download?") },
        text = {
            Text(
                "\"${item.title}\" will be removed from Linkora and " +
                    "its partial file deleted from this phone. " +
                    "It cannot be resumed after deleting."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = c.accent, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Keep") }
        },
    )
}

@Composable
private fun StatBox(modifier: Modifier, value: String, label: String) {
    val c = LocalLinkoraColors.current
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(c.raised)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp,
            fontFamily = MonoFont, style = TextStyle(fontFeatureSettings = TabularMonoFeatures))
        Text(label, color = c.secondaryInk, fontSize = 11.5.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileOptionsSheet(
    item: DownloadItem,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onOpenWith: () -> Unit = {},
    onRename: (String) -> Unit,
    onDelete: (Boolean) -> Unit,
    onToggleFavorite: () -> Unit = {},
    onTrim: () -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var newName by remember(item.id, item.title) { mutableStateOf(item.title) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Thumb(item.thumbnailUrl ?: youtubeThumbnailUrl(item.url), item.kind, Modifier.size(54.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${item.platform.label} · ${displayFormat(item)} · ${figmaBytes(item.totalBytes)}",
                        color = c.secondaryInk, fontSize = 12.5.sp,
                    )
                }
                Icon(Icons.Filled.Close, "Close", tint = c.secondaryInk,
                    modifier = Modifier.size(24.dp).clickable { onDismiss() })
            }
            Spacer(Modifier.height(18.dp))
            OptionRow(Icons.Filled.PlayArrow,
                if (item.kind == MediaKind.AUDIO) "Play audio" else "Play video",
                "Open in Linkora Studio Player") { onPlay() }
            OptionRow(Icons.Filled.Share, "Share file",
                "AirDrop, WhatsApp, Telegram, Files") { onShare() }
            OptionRow(Icons.Filled.OpenInNew, "Open with",
                if (item.kind == MediaKind.AUDIO)
                    "Play in another music player on this phone"
                else "Play in another video player on this phone") { onOpenWith() }
            OptionRow(
                if (item.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                if (item.favorite) "Remove from favorites" else "Add to favorites",
                "Find it fast with the Favorites filter",
                iconTint = if (item.favorite) c.accent else null,
            ) { onToggleFavorite() }
            if (item.url.isNotBlank()) {
                OptionRow(Icons.Filled.ContentCopy, "Copy original link",
                    "Copy the ${item.platform.label} link to clipboard") {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                        as? ClipboardManager
                    clipboard?.setPrimaryClip(
                        ClipData.newPlainText("Linkora link", item.url))
                    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
                OptionRow(Icons.Filled.Link, "Open original",
                    "Open this ${item.platform.label} page in its app or browser") {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                    }.onFailure {
                        Toast.makeText(context, "No app can open this link",
                            Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                }
                OptionRow(Icons.Filled.Share, "Share link",
                    "Send the original link, not the file") {
                    runCatching {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, item.url)
                            putExtra(Intent.EXTRA_SUBJECT, item.title)
                        }
                        context.startActivity(Intent.createChooser(send, "Share link"))
                    }.onFailure {
                        Toast.makeText(context, "Sharing is not available",
                            Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                }
            }
            OptionRow(Icons.Filled.Info, "File details",
                "Format, size, saved date and source") { showDetails = true }
            if (item.state == DownloadState.DONE) {
                OptionRow(Icons.Filled.ContentCut, "Trim / ringtone",
                    "Cut a clip or save a ringtone from this file") { onTrim() }
            }
            OptionRow(Icons.Filled.Edit, "Rename file", "Edit title stored on device") {
                showRename = true
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 5.dp)
                    .clip(RoundedCornerShape(18.dp)).background(c.accentSoft)
                    .clickable { showDelete = true }
                    .padding(horizontal = 16.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Delete, null, tint = c.accent)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Delete file", color = c.accent, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp)
                    Text("Remove permanently from storage", color = c.secondaryInk,
                        fontSize = 12.5.sp)
                }
            }
        }
    }

    if (showDetails) {
        val savedDate = java.text.SimpleDateFormat(
            "d MMM yyyy, h:mm a", java.util.Locale.getDefault())
            .format(java.util.Date(item.createdAt))
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("File details") },
            text = {
                Column {
                    DetailLine("Title", item.title)
                    if (item.author.isNotBlank()) DetailLine("Author", item.author)
                    DetailLine("Platform", item.platform.label)
                    DetailLine("Format", displayFormat(item))
                    DetailLine("Size", figmaBytes(item.totalBytes))
                    DetailLine("Saved", savedDate)
                    if (item.url.isNotBlank()) {
                        DetailLine("Source link", item.url)
                        Spacer(Modifier.height(8.dp))
                        CopyCheckButton(textToCopy = item.url, label = "Copy link")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDetails = false }) { Text("Done") }
            },
        )
    }
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename file") },
            text = {
                OutlinedTextField(value = newName, onValueChange = { newName = it },
                    singleLine = true)
            },
            confirmButton = {
                TextButton(
                    // Blank name: Save disabled instead of
                    // silently doing nothing. On save the whole
                    // sheet closes, so it never shows the stale
                    // pre-rename title.
                    enabled = newName.isNotBlank(),
                    onClick = {
                        onRename(newName.trim())
                        showRename = false
                        onDismiss()
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRename = false }) { Text("Cancel") }
            },
        )
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = {
                Text(if (item.kind == MediaKind.AUDIO) "Delete audio file?"
                     else "Delete video file?")
            },
            text = {
                Column {
                    Text(
                        "${item.title} (${figmaBytes(item.totalBytes)}) will be " +
                            "removed from Linkora. Choose whether it is also " +
                            "permanently removed from device storage."
                    )
                    Spacer(Modifier.height(14.dp))
                    DeleteChoiceRow(
                        "Delete from this app",
                        "Removes it from Linkora history only. " +
                            "The file stays on your device.",
                    ) { showDelete = false; onDelete(false) }
                    Spacer(Modifier.height(10.dp))
                    HoldToConfirmButton(
                        text = "Hold to delete from device",
                        onConfirmed = { showDelete = false; onDelete(true) },
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showDelete = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    val c = LocalLinkoraColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, color = c.mutedInk, fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold)
        Text(value, color = c.ink, fontSize = 14.sp)
    }
}

@Composable
private fun DeleteChoiceRow(
    title: String, subtitle: String, danger: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (danger) c.accentSoft else c.raised)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Delete, null,
            tint = if (danger) c.accent else c.ink)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = if (danger) c.accent else c.ink,
                fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun OptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String, subtitle: String,
    iconTint: Color? = null, onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp)
            .clip(RoundedCornerShape(18.dp)).background(c.raised)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = iconTint ?: c.ink)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
    }
}


@Composable
private fun SavedRow(
    item: DownloadItem,
    selecting: Boolean,
    selectedIds: Set<Long>,
    onToggleSelect: () -> Unit,
    onLongSelect: () -> Unit,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOptions: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    DownloadRow(
        item,
        onClick = { if (selecting) onToggleSelect() else onPlay() },
        onLongClick = { if (!selecting) onLongSelect() },
        selected = if (selecting) item.id in selectedIds else null,
    ) {
        if (!selecting) {
            Icon(
                if (item.favorite) Icons.Filled.Favorite
                else Icons.Filled.FavoriteBorder,
                if (item.favorite) "Remove from favorites"
                else "Add to favorites",
                tint = if (item.favorite) c.accent else c.mutedInk,
                // Padding inside the clickable: ~39dp touch
                // target instead of the bare 23dp icon.
                modifier = Modifier.clickable { onToggleFavorite() }
                    .padding(8.dp).size(23.dp),
            )
            Icon(Icons.Filled.MoreVert, "Options", tint = c.secondaryInk,
                modifier = Modifier.clickable { onOptions() }
                    .padding(8.dp).size(23.dp))
        }
    }
}
