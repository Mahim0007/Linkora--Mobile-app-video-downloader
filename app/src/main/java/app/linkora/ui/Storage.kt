package app.linkora.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.download.PublicDownloads
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.TabularMonoFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Public folder finished downloads live in: Download/Linkora.
 * Unlike the app-private folder it is NOT removed on uninstall,
 * so reinstalling Linkora brings the downloads back into the
 * Library automatically.
 */
@Suppress("DEPRECATION")
fun downloadFolderPath(context: Context): String =
    File(
        Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS,
        ),
        "Linkora",
    ).absolutePath

/** App-private staging folder downloads are written to first. */
private fun stagingFolderPath(context: Context): String {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: context.filesDir
    return File(base, "Linkora").absolutePath
}

private fun dirSize(file: File?): Long {
    if (file == null || !file.exists()) return 0
    if (file.isFile) return file.length()
    return file.listFiles()?.sumOf { dirSize(it) } ?: 0
}

/** Finished download files in the folder. In-progress .part/.ytdl
 *  files are excluded: they belong to the live queue, never to a
 *  storage cleanup. */
private fun finishedDownloadFiles(context: Context): List<File> {
    val dir = File(stagingFolderPath(context))
    return dir.listFiles()?.filter {
        it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl")
    } ?: emptyList()
}

private fun clearDir(file: File?) {
    file?.listFiles()?.forEach { child ->
        if (child.isDirectory) clearDir(child)
        child.delete()
    }
}

/** Like formatBytes but keeps small cache sizes readable and shows 0. */
private fun formatStorageBytes(bytes: Long): String = when {
    bytes <= 0 -> "0 MB"
    bytes < 1_000_000 -> "%.0f KB".format(bytes / 1_000.0)
    bytes < 1_000_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    else -> "%.2f GB".format(bytes / 1_000_000_000.0)
}

private data class PhoneStorage(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0)
}

/** Whole-phone storage via StatFs on the volume Linkora downloads live on. */
private fun phoneStorage(context: Context): PhoneStorage? = runCatching {
    val dir = context.getExternalFilesDir(null) ?: Environment.getDataDirectory()
    val stat = StatFs(dir.absolutePath)
    PhoneStorage(stat.totalBytes, stat.availableBytes)
}.getOrNull()

/**
 * Phone storage overview: total / used / free with an animated ring and a
 * segmented bar splitting used space into Linkora downloads, Linkora cache,
 * and everything else on the phone.
 */
@Composable
private fun PhoneStorageCard(
    phone: PhoneStorage,
    downloadsBytes: Long,
    cacheBytes: Long,
) {
    val c = LocalLinkoraColors.current
    val total = phone.totalBytes.coerceAtLeast(1)
    val usedFraction = (phone.usedBytes.toFloat() / total).coerceIn(0f, 1f)
    val downloadsFraction = (downloadsBytes.toFloat() / total).coerceIn(0f, 1f)
    val cacheFraction = (cacheBytes.toFloat() / total).coerceIn(0f, 1f)
    val otherFraction = (usedFraction - downloadsFraction - cacheFraction).coerceAtLeast(0f)

    val spec = tween<Float>(durationMillis = 900, easing = FastOutSlowInEasing)
    val animUsed by animateFloatAsState(usedFraction, spec, label = "usedFraction")
    val animDownloads by animateFloatAsState(downloadsFraction, spec, label = "downloadsFraction")
    val animCache by animateFloatAsState(cacheFraction, spec, label = "cacheFraction")
    val animOther by animateFloatAsState(otherFraction, spec, label = "otherFraction")

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
            .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 13.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = c.raised, startAngle = -90f, sweepAngle = 360f,
                        useCenter = false, topLeft = topLeft, size = arcSize,
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                    if (animUsed > 0f) {
                        drawArc(
                            color = c.accent, startAngle = -90f,
                            sweepAngle = 360f * animUsed,
                            useCenter = false, topLeft = topLeft, size = arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "${(animUsed * 100).toInt()}%",
                        color = c.ink, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp,
                    )
                    Text("filled", color = c.secondaryInk, fontSize = 11.5.sp)
                }
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Phone storage", color = c.ink,
                    fontWeight = FontWeight.Bold, fontSize = 17.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${formatStorageBytes(phone.usedBytes)} used of " +
                        formatStorageBytes(phone.totalBytes),
                    color = c.secondaryInk, fontSize = 13.5.sp, lineHeight = 19.sp,
                )
                Text(
                    "${formatStorageBytes(phone.freeBytes)} free",
                    color = c.success, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp,
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        // Segmented usage bar: downloads | cache | other apps & files | free.
        Row(
            Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp))
                .background(c.raised),
        ) {
            if (animDownloads > 0f) {
                Box(Modifier.fillMaxSize().weight(animDownloads).background(c.accent))
            }
            if (animCache > 0f) {
                Box(Modifier.fillMaxSize().weight(animCache).background(c.success))
            }
            if (animOther > 0f) {
                Box(Modifier.fillMaxSize().weight(animOther).background(c.mutedInk))
            }
            val freeFraction = (1f - animDownloads - animCache - animOther)
                .coerceAtLeast(0.0001f)
            Spacer(Modifier.weight(freeFraction))
        }
        Spacer(Modifier.height(14.dp))
        StorageLegendRow(c.accent, "Linkora downloads", downloadsBytes, total)
        Spacer(Modifier.height(8.dp))
        StorageLegendRow(c.success, "Linkora cache", cacheBytes, total)
        Spacer(Modifier.height(8.dp))
        StorageLegendRow(
            c.mutedInk, "Other apps & files",
            (phone.usedBytes - downloadsBytes - cacheBytes).coerceAtLeast(0), total,
        )
        Spacer(Modifier.height(8.dp))
        StorageLegendRow(c.raised, "Free space", phone.freeBytes, total)
    }
}

@Composable
private fun StorageLegendRow(
    color: androidx.compose.ui.graphics.Color,
    label: String,
    bytes: Long,
    totalBytes: Long,
) {
    val c = LocalLinkoraColors.current
    val percent = if (totalBytes > 0) bytes * 100.0 / totalBytes else 0.0
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Spacer(Modifier.width(10.dp))
        Text(label, color = c.ink, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
        Text(
            "${formatStorageBytes(bytes)} · ${"%.1f".format(percent)}%",
            color = c.secondaryInk, fontSize = 13.sp,
        )
    }
}

/**
 * Storage manager: what downloads + cache use, and safe ways to free space.
 * Clearing cache never touches downloads; clearing history removes only the
 * metadata entries (files stay on disk); deleting downloads removes both.
 */
@Composable
fun StorageScreen(
    items: List<DownloadItem>,
    onBack: () -> Unit,
    onClearHistory: () -> Unit,
    onDeleteAllDownloads: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val saved = items.filter { it.state == DownloadState.DONE }
    val historyCount = items.count {
        it.state == DownloadState.DONE || it.state == DownloadState.FAILED ||
            it.state == DownloadState.CANCELLED
    }
    // DB totalBytes can be an estimate (or 0); the folder on disk is
    // the truth for the ring, the stat and "delete all". Files left
    // behind by Clear history (metadata removed, files kept) are
    // orphans: still counted, and still deletable from here.
    val dbDownloadsBytes = saved.sumOf { it.totalBytes }
    var folderBytes by remember { mutableStateOf<Long?>(null) }
    var orphanFiles by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    val downloadsBytes = folderBytes ?: dbDownloadsBytes
    val orphanBytes = orphanFiles.sumOf { it.second }

    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var cacheRefresh by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    LaunchedEffect(cacheRefresh) {
        cacheBytes = withContext(Dispatchers.IO) {
            dirSize(context.cacheDir) + dirSize(context.externalCacheDir)
        }
    }
    // Re-scan the real folder whenever the item list changes (a
    // download finished, history cleared, delete-all ran).
    LaunchedEffect(items, cacheRefresh) {
        val known = saved.mapNotNull { it.filePath }.toSet()
        val (bytes, orphans) = withContext(Dispatchers.IO) {
            // Finished files live in public Download/Linkora;
            // older ones may still be in the app-private staging
            // folder. Count both, and treat either kind left
            // behind by Clear history as an orphan.
            val staged = finishedDownloadFiles(context)
            val public = PublicDownloads.listPublic(context)
            val orphanList =
                staged.filter { it.absolutePath !in known }
                    .map { it.absolutePath to it.length() } +
                    (public ?: emptyList())
                        .filter { it.location !in known }
                        .map { it.location to it.sizeBytes }
            val total = staged.sumOf { it.length() } +
                (public?.sumOf { it.sizeBytes } ?: dbDownloadsBytes)
            total to orphanList
        }
        folderBytes = bytes
        orphanFiles = orphans
    }

    LazyColumn(
        Modifier.fillMaxSize().background(Color.Transparent).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                    modifier = Modifier.size(40.dp).clip(CircleShape)
                        .clickable { onBack() }.padding(7.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text("Storage & cache", color = c.ink, fontSize = 21.sp,
                        fontWeight = FontWeight.Bold)
                    Text("Downloads and history stay on this phone",
                        color = c.secondaryInk, fontSize = 12.5.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        item {
            // Re-read StatFs whenever downloads/cache change so the ring,
            // bar and free space stay current after a clear/delete.
            val phone = remember(downloadsBytes, cacheBytes, cacheRefresh) {
                phoneStorage(context)
            }
            if (phone != null && phone.totalBytes > 0) {
                PhoneStorageCard(phone, downloadsBytes, cacheBytes ?: 0)
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(20.dp),
            ) {
                StorageStatRow(
                    Icons.Filled.Storage, "Downloads",
                    "${saved.size} saved ${if (saved.size == 1) "file" else "files"}" +
                        if (orphanFiles.isNotEmpty())
                            " · ${orphanFiles.size} unlisted " +
                                "(${formatStorageBytes(orphanBytes)})"
                        else "",
                    formatStorageBytes(downloadsBytes),
                )
                Spacer(Modifier.height(16.dp))
                StorageStatRow(
                    Icons.Filled.CleaningServices, "Cache",
                    "Thumbnails and temporary files",
                    cacheBytes?.let { formatStorageBytes(it) } ?: "…",
                )
                Spacer(Modifier.height(16.dp))
                StorageStatRow(
                    Icons.Filled.History, "History entries",
                    "Saved, failed and cancelled items",
                    historyCount.toString(),
                )
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp))
                    .clickable {
                        val cm = context.getSystemService(
                            Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(
                            "Linkora download folder", downloadFolderPath(context)))
                        message = "Download folder path copied."
                    }
                    .padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Folder, null, tint = c.secondaryInk,
                        modifier = Modifier.size(23.dp))
                    Spacer(Modifier.width(14.dp))
                    Text("Download folder", color = c.ink,
                        fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    downloadFolderPath(context),
                    color = c.secondaryInk, fontSize = 13.sp, lineHeight = 19.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Downloads are saved in this public folder on the " +
                        "phone. Uninstalling Linkora does not delete " +
                        "them - reinstall the app and they come back " +
                        "into the Library automatically. " +
                        "Tap to copy the path.",
                    color = c.mutedInk, fontSize = 12.5.sp, lineHeight = 18.sp,
                )
            }
        }
        item {
            Text("Free up space", color = c.secondaryInk, fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp)
            Spacer(Modifier.height(8.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(22.dp))
                    .padding(vertical = 6.dp),
            ) {
                StorageActionRow(
                    Icons.Filled.CleaningServices, "Clear cache",
                    if (clearingCache) "Clearing…"
                    else "Frees ${cacheBytes?.let { formatStorageBytes(it) } ?: "…"} · " +
                        "downloads are not touched",
                    enabled = !clearingCache && (cacheBytes ?: 0) > 0,
                    destructive = false,
                ) {
                    clearingCache = true
                    scope.launch {
                        val remaining = withContext(Dispatchers.IO) {
                            clearDir(context.cacheDir)
                            clearDir(context.externalCacheDir)
                            dirSize(context.cacheDir) +
                                dirSize(context.externalCacheDir)
                        }
                        // A file in use can survive the sweep; say so
                        // instead of always claiming success.
                        message = if (remaining <= 0)
                            "Cache cleared. Your downloads are untouched."
                        else
                            "Cache mostly cleared — " +
                                "${formatStorageBytes(remaining)} is still " +
                                "in use and will clear later."
                        clearingCache = false
                        cacheRefresh++
                    }
                }
                StorageActionRow(
                    Icons.Filled.History, "Clear history",
                    "Removes $historyCount history entries · files stay on the phone",
                    enabled = historyCount > 0, destructive = false,
                ) { confirmClearHistory = true }
                StorageActionRow(
                    Icons.Filled.Delete, "Delete all downloads",
                    "Deletes ${saved.size + orphanFiles.size} files " +
                        "(${formatStorageBytes(downloadsBytes)}) permanently" +
                        if (orphanFiles.isNotEmpty())
                            ", including ${orphanFiles.size} unlisted"
                        else "",
                    enabled = saved.isNotEmpty() || orphanFiles.isNotEmpty(),
                    destructive = true,
                ) { confirmDeleteAll = true }
            }
            if (message != null) {
                Spacer(Modifier.height(12.dp))
                Text(message!!, color = c.success, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(28.dp))
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear history?") },
            text = {
                Text(
                    "$historyCount history entries (including favorites) will " +
                        "be removed from the Library. The downloaded files " +
                        "themselves stay in Download/Linkora on this phone — " +
                        "they just won't be listed in the app. Downloads still " +
                        "in progress are not affected."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearHistory = false
                    onClearHistory()
                    message = "History cleared. Files were kept on the phone."
                }) { Text("Clear history", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("Delete all downloads?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "All ${saved.size + orphanFiles.size} download files " +
                            "(${formatStorageBytes(downloadsBytes)}) will be " +
                            "permanently deleted from this phone, along with " +
                            "their history entries" +
                            if (orphanFiles.isNotEmpty())
                                ", including ${orphanFiles.size} files no longer " +
                                    "listed in the Library (left by Clear history)"
                            else "" +
                            ". Downloads still in progress are not touched. " +
                            "This cannot be undone."
                    )
                    // Rule 101: slide to confirm irreversible bulk deletion.
                    SlideToConfirmButton(
                        text = "Slide to delete all",
                        onConfirmed = {
                            confirmDeleteAll = false
                            val orphans = orphanFiles
                            onDeleteAllDownloads()
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    orphans.forEach { PublicDownloads.delete(context, it.first) }
                                }
                                message = "All downloads deleted."
                                cacheRefresh++
                            }
                        },
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun StorageStatRow(icon: ImageVector, title: String, subtitle: String, value: String) {
    val c = LocalLinkoraColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(15.dp)).background(c.raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = c.accent, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = c.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Text(
            value, color = c.ink, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp,
            fontFamily = MonoFont,
            style = TextStyle(fontFeatureSettings = TabularMonoFeatures),
        )
    }
}

@Composable
private fun StorageActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    destructive: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    val titleColor = when {
        !enabled -> c.mutedInk
        destructive -> c.accent
        else -> c.ink
    }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 18.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon, null,
            tint = if (enabled && destructive) c.accent else c.secondaryInk,
            modifier = Modifier.size(23.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = titleColor, fontWeight = FontWeight.SemiBold,
                fontSize = 15.5.sp)
            Text(subtitle, color = if (enabled) c.secondaryInk else c.mutedInk,
                fontSize = 12.5.sp)
        }
    }
}
