package app.linkora.ui

import android.content.Context
import android.os.Environment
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.theme.LocalLinkoraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Actual on-device folder downloads are written to (app-private storage). */
fun downloadFolderPath(context: Context): String {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: context.filesDir
    return File(base, "Linkora").absolutePath
}

private fun dirSize(file: File?): Long {
    if (file == null || !file.exists()) return 0
    if (file.isFile) return file.length()
    return file.listFiles()?.sumOf { dirSize(it) } ?: 0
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
    val downloadsBytes = saved.sumOf { it.totalBytes }

    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var cacheRefresh by remember { mutableStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmDeleteAll by remember { mutableStateOf(false) }

    LaunchedEffect(cacheRefresh) {
        cacheBytes = withContext(Dispatchers.IO) {
            dirSize(context.cacheDir) + dirSize(context.externalCacheDir)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.ink,
                    modifier = Modifier.size(26.dp).clickable { onBack() })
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
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(24.dp)).padding(20.dp),
            ) {
                StorageStatRow(
                    Icons.Filled.Storage, "Downloads",
                    "${saved.size} saved ${if (saved.size == 1) "file" else "files"}",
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
                    .border(1.dp, c.border, RoundedCornerShape(22.dp)).padding(18.dp),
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
                    "This is Linkora's private app folder on this phone. " +
                        "Files appear in the Library and can be shared from " +
                        "there. Uninstalling Linkora removes this folder.",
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
                    "Frees ${cacheBytes?.let { formatStorageBytes(it) } ?: "…"} · " +
                        "downloads are not touched",
                    enabled = (cacheBytes ?: 0) > 0, destructive = false,
                ) {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            clearDir(context.cacheDir)
                            clearDir(context.externalCacheDir)
                        }
                        message = "Cache cleared. Your downloads are untouched."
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
                    "Deletes ${saved.size} saved files " +
                        "(${formatStorageBytes(downloadsBytes)}) permanently",
                    enabled = saved.isNotEmpty(), destructive = true,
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
                        "themselves stay in Linkora's folder on this phone — " +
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
                Text(
                    "All ${saved.size} saved files " +
                        "(${formatStorageBytes(downloadsBytes)}) will be " +
                        "permanently deleted from this phone, along with " +
                        "their history entries. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false
                    onDeleteAllDownloads()
                    message = "All downloads deleted."
                }) {
                    Text("Delete all", color = c.accent, fontWeight = FontWeight.Bold)
                }
            },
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
        Text(value, color = c.ink, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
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
            Text(subtitle, color = c.secondaryInk, fontSize = 12.5.sp)
        }
    }
}
