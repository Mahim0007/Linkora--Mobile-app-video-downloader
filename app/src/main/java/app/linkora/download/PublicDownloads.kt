package app.linkora.download

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.linkora.data.Db
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Finished downloads live in the PUBLIC Download/Linkora folder, not
 * in the app-private folder that Android deletes on uninstall.
 *
 * That is what makes Kaiser's restore flow work: download 4 videos,
 * uninstall Linkora, reinstall it, and the same 4 files are still on
 * the phone - [scanAndImport] finds them in Download/Linkora on the
 * first launch after reinstall and puts them back into the Library
 * history automatically.
 *
 * On Android 10+ the file is published through MediaStore.Downloads
 * and the database stores the content:// URI as the item's location.
 * MediaStore ownership is tied to the package name, so a reinstall
 * of the same app can still see, play and delete its own files
 * without any storage permission. On Android 9 and below the file
 * is copied into the public folder directly (needs the legacy
 * WRITE_EXTERNAL_STORAGE permission; without it the caller keeps
 * the app-private copy as a fallback).
 *
 * A stored location is therefore either a content:// URI string
 * (public, survives uninstall) or a plain file path (legacy /
 * not-yet-migrated downloads). Every helper here accepts both.
 */
object PublicDownloads {

    /** Public folder, as shown in Settings / Storage. */
    const val RELATIVE_PATH = "Download/Linkora"

    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "3gp", "avi")
    private val MEDIA_EXTS = AUDIO_EXTS + VIDEO_EXTS

    /** One finished file found in the public folder. */
    data class PublicFile(
        val location: String,
        val displayName: String,
        val title: String?,
        val mimeType: String?,
        val sizeBytes: Long,
        val addedAtMs: Long,
    )

    fun isContentLocation(location: String?): Boolean =
        location?.startsWith("content://") == true

    fun mimeFor(ext: String, kind: MediaKind): String =
        when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "mp4", "mov", "3gp" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "avi" -> "video/x-msvideo"
            else -> if (kind == MediaKind.AUDIO) "audio/*" else "video/*"
        }

    /**
     * Copy a finished file from the app-private staging folder into
     * public Download/Linkora. Returns the stored location
     * (content:// URI on Android 10+, absolute path below), or null
     * when publishing is impossible - the caller then keeps the
     * staged file where it is instead of losing the download.
     */
    fun publish(context: Context, src: File, item: DownloadItem): String? {
        if (!src.exists() || src.length() <= 0L) return null
        val ext = item.ext.lowercase().ifBlank {
            src.extension.lowercase().ifBlank {
                if (item.kind == MediaKind.AUDIO) "mp3" else "mp4"
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishViaMediaStore(context, src, item, ext)
        } else {
            publishLegacy(context, src, ext, item.kind)
        }
    }

    /** System Ringtones folder. A file inserted here appears in the
     *  phone's ringtone picker; no special permission is required. */
    val RINGTONE_RELATIVE_PATH = Environment.DIRECTORY_RINGTONES + "/"

    /**
     * Copy an MP3 into the system Ringtones folder so the user can pick it
     * in Settings -> Sound (MediaStore `IS_RINGTONE` on Android 10+).
     * Returns the stored location or null when the folder is not writable
     * (e.g. Android 9 without storage permission); the caller then falls
     * back to a normal saved file.
     */
    fun publishRingtone(
        context: Context,
        src: File,
        displayName: String,
    ): String? {
        if (!src.exists() || src.length() <= 0L) return null
        val name = if (displayName.endsWith(".mp3", ignoreCase = true)) {
            displayName
        } else {
            "$displayName.mp3"
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publishRingtoneViaMediaStore(context, src, name)
        } else {
            publishRingtoneLegacy(context, src, name)
        }
    }

    private fun publishRingtoneViaMediaStore(
        context: Context,
        src: File,
        displayName: String,
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.TITLE, displayName.substringBeforeLast('.'))
            put(MediaStore.MediaColumns.RELATIVE_PATH, RINGTONE_RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.Audio.AudioColumns.IS_RINGTONE, 1)
            put(MediaStore.Audio.AudioColumns.IS_ALARM, 0)
            put(MediaStore.Audio.AudioColumns.IS_NOTIFICATION, 0)
            put(MediaStore.Audio.AudioColumns.IS_MUSIC, 0)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null
        return try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("No output stream for $uri")
            out.use { o ->
                src.inputStream().use { it.copyTo(o, bufferSize = 1024 * 1024) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun publishRingtoneLegacy(
        context: Context,
        src: File,
        displayName: String,
    ): String? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_RINGTONES,
            ),
            "Linkora",
        )
        if (!dir.exists() && !dir.mkdirs()) return null
        var dest = File(dir, displayName)
        var n = 1
        while (dest.exists()) {
            val base = displayName.substringBeforeLast('.')
            dest = File(dir, "$base (${n++}).mp3")
        }
        return runCatching {
            src.inputStream().use { input ->
                FileOutputStream(dest).use {
                    input.copyTo(it, bufferSize = 1024 * 1024)
                }
            }
            MediaScannerConnection.scanFile(
                context, arrayOf(dest.absolutePath),
                arrayOf("audio/mpeg"), null,
            )
            dest.absolutePath
        }.getOrElse {
            runCatching { dest.delete() }
            null
        }
    }

    private fun publishViaMediaStore(
        context: Context,
        src: File,
        item: DownloadItem,
        ext: String,
    ): String? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, src.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(ext, item.kind))
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            // Full title survives even when the file name was
            // truncated for the filesystem; the reinstall scan
            // reads it back.
            put(MediaStore.MediaColumns.TITLE, item.title)
        }
        val uri = runCatching {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null
        return try {
            val out = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("No output stream for $uri")
            // 1 MB buffer avoids ~90k 8 KB FUSE IPC syscalls on 700 MB+ files.
            out.use { o -> src.inputStream().use { it.copyTo(o, bufferSize = 1024 * 1024) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri.toString()
        } catch (e: Exception) {
            // Never leave a half-written pending entry behind.
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun publishLegacy(
        context: Context,
        src: File,
        ext: String,
        kind: MediaKind,
    ): String? {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS,
            ),
            "Linkora",
        )
        if (!dir.exists() && !dir.mkdirs()) return null
        var dest = File(dir, src.name)
        var n = 1
        while (dest.exists()) {
            val base = src.nameWithoutExtension
            dest = File(dir, "$base (${n++}).$ext")
        }
        return runCatching {
            src.inputStream().use { input ->
                FileOutputStream(dest).use { input.copyTo(it, bufferSize = 1024 * 1024) }
            }
            MediaScannerConnection.scanFile(
                context, arrayOf(dest.absolutePath),
                arrayOf(mimeFor(ext, kind)), null,
            )
            dest.absolutePath
        }.getOrElse {
            runCatching { dest.delete() }
            null
        }
    }

    /** True when the stored location still points at a real file. */
    fun exists(context: Context, location: String?): Boolean {
        if (location.isNullOrBlank()) return false
        if (!isContentLocation(location)) return File(location).exists()
        return runCatching {
            context.contentResolver.query(
                Uri.parse(location),
                arrayOf(MediaStore.MediaColumns._ID),
                null, null, null,
            )?.use { it.moveToFirst() } == true
        }.getOrDefault(false)
    }

    /** URI ExoPlayer / Media3 can play directly. */
    fun playableUri(context: Context, location: String): Uri =
        if (isContentLocation(location)) Uri.parse(location)
        else Uri.fromFile(File(location))

    /** URI safe to hand to other apps (share / open with). */
    fun shareUri(context: Context, location: String): Uri =
        if (isContentLocation(location)) Uri.parse(location)
        else FileProvider.getUriForFile(
            context, "app.linkora.fileprovider", File(location),
        )

    /** Read stream for copying the file elsewhere (gallery export). */
    fun openInput(context: Context, location: String?): InputStream? {
        if (location.isNullOrBlank()) return null
        return runCatching {
            if (isContentLocation(location)) {
                context.contentResolver.openInputStream(Uri.parse(location))
            } else {
                File(location).takeIf { it.exists() }?.inputStream()
            }
        }.getOrNull()
    }

    /**
     * "Delete from device" for either location kind. MediaStore
     * deletes only succeed for files this package owns - which
     * includes files from before an uninstall/reinstall, since
     * ownership follows the package name.
     */
    fun delete(context: Context, location: String?): Boolean {
        if (location.isNullOrBlank()) return false
        return runCatching {
            if (isContentLocation(location)) {
                context.contentResolver.delete(
                    Uri.parse(location), null, null,
                ) > 0
            } else {
                File(location).delete()
            }
        }.getOrDefault(false)
    }

    /** Every finished media file currently in Download/Linkora. */
    fun listPublic(context: Context): List<PublicFile>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listViaMediaStore(context)
        } else {
            listLegacy()
        }
    }

    private fun listViaMediaStore(context: Context): List<PublicFile>? {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.TITLE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.IS_PENDING,
        )
        val cursor = runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$RELATIVE_PATH%"),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )
        }.getOrNull() ?: return null
        val out = ArrayList<PublicFile>()
        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol =
                c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val titleCol = c.getColumnIndex(MediaStore.MediaColumns.TITLE)
            val mimeCol = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val addedCol =
                c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
            val pendingCol =
                c.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
            while (c.moveToNext()) {
                if (pendingCol >= 0 && c.getInt(pendingCol) == 1) continue
                val name = c.getString(nameCol) ?: continue
                if (name.substringAfterLast('.', "").lowercase()
                        !in MEDIA_EXTS
                ) continue
                val uri = ContentUris.withAppendedId(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    c.getLong(idCol),
                )
                out += PublicFile(
                    location = uri.toString(),
                    displayName = name,
                    title = if (titleCol >= 0) c.getString(titleCol) else null,
                    mimeType = if (mimeCol >= 0) c.getString(mimeCol) else null,
                    sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
                    addedAtMs = if (addedCol >= 0) {
                        c.getLong(addedCol) * 1000L
                    } else 0L,
                )
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun listLegacy(): List<PublicFile> {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS,
            ),
            "Linkora",
        )
        return dir.listFiles()
            ?.filter {
                it.isFile &&
                    it.extension.lowercase() in MEDIA_EXTS
            }
            ?.sortedByDescending { it.lastModified() }
            ?.map {
                PublicFile(
                    location = it.absolutePath,
                    displayName = it.name,
                    title = null,
                    mimeType = null,
                    sizeBytes = it.length(),
                    addedAtMs = it.lastModified(),
                )
            }
            ?: emptyList()
    }

    /**
     * Move downloads made by older versions (app-private folder,
     * deleted on uninstall) into the public folder, so they too
     * survive an uninstall/reinstall. Best-effort per item; a file
     * that cannot be published stays where it is and is retried on
     * the next launch.
     */
    fun migrateExisting(context: Context, db: Db): Int {
        var moved = 0
        db.all()
            .filter { it.state == DownloadState.DONE }
            .forEach { item ->
                val path = item.filePath ?: return@forEach
                if (isContentLocation(path)) return@forEach
                val src = File(path)
                if (!src.exists()) return@forEach
                // Already public (Android 9 and below): nothing to do.
                if (path.contains("/Download/Linkora/")) return@forEach
                val location = publish(context, src, item)
                    ?: return@forEach
                // The item may have been deleted while copying;
                // never resurrect it, and don't leave the copy
                // behind for the scan to import as a duplicate.
                val fresh = db.get(item.id)
                if (fresh == null || fresh.filePath != path) {
                    delete(context, location)
                    return@forEach
                }
                db.updateFile(item.id, location, src.length())
                runCatching { src.delete() }
                moved++
            }
        return moved
    }

    /**
     * First launch after a reinstall: everything still sitting in
     * Download/Linkora that the (fresh, empty) history does not
     * know about is imported back as a saved item, newest first,
     * with a thumbnail generated from the file itself.
     *
     * Returns how many items were imported, or -1 when the folder
     * could not be read at all (caller retries next launch instead
     * of marking the restore done).
     */
    fun scanAndImport(context: Context, db: Db): Int {
        val files = listPublic(context) ?: return -1
        var imported = 0
        files.forEach { file ->
            // Re-check right before inserting: a download that
            // finished during the scan must not be duplicated.
            val known = db.all()
            if (known.any { it.filePath == file.location }) return@forEach
            val nameKey = file.displayName.lowercase()
            if (known.any {
                    it.state == DownloadState.DONE &&
                        it.totalBytes == file.sizeBytes &&
                        file.sizeBytes > 0 &&
                        it.title.lowercase() ==
                        nameKey.substringBeforeLast('.')
                }
            ) return@forEach

            val ext = file.displayName.substringAfterLast('.', "")
                .lowercase()
            val kind = when {
                file.mimeType?.startsWith("audio/") == true ||
                    ext in AUDIO_EXTS -> MediaKind.AUDIO
                else -> MediaKind.VIDEO
            }
            val title = file.title?.takeIf { it.isNotBlank() }
                ?: file.displayName.substringBeforeLast('.')
                    .ifBlank { "Linkora download" }
            val id = db.insert(
                DownloadItem(
                    id = 0,
                    // The original link is not stored in the file;
                    // copy/open-original rows hide on a blank URL.
                    url = "",
                    title = title,
                    author = "Linkora",
                    platform = Platform.UNKNOWN,
                    kind = kind,
                    formatLabel = ext.uppercase()
                        .ifBlank { if (kind == MediaKind.AUDIO) "MP3" else "MP4" },
                    ext = ext.ifBlank {
                        if (kind == MediaKind.AUDIO) "mp3" else "mp4"
                    },
                    thumbnailUrl = null,
                    totalBytes = file.sizeBytes,
                    downloadedBytes = file.sizeBytes,
                    state = DownloadState.DONE,
                    filePath = file.location,
                    createdAt = file.addedAtMs
                        .takeIf { it > 0 } ?: System.currentTimeMillis(),
                ),
            )
            if (id > 0) {
                imported++
                makeThumbnail(context, file.location, id)
                    ?.let { db.updateThumbnail(id, it) }
            }
        }
        return imported
    }

    /**
     * Poster frame / album art from the restored file itself,
     * cached as a small JPEG the Library rows can load offline.
     * Best-effort: no thumbnail just means the placeholder icon.
     */
    private fun makeThumbnail(
        context: Context,
        location: String,
        itemId: Long,
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (!isContentLocation(location)) return null
        return runCatching {
            val bitmap = context.contentResolver.loadThumbnail(
                Uri.parse(location), Size(320, 320), null,
            )
            val dir = File(context.filesDir, "thumbs").apply { mkdirs() }
            val out = File(dir, "restored-$itemId.jpg")
            FileOutputStream(out).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)
            }
            Uri.fromFile(out).toString()
        }.getOrNull()
    }
}
