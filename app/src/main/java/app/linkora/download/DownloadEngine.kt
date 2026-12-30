package app.linkora.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.linkora.data.Db
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.FormatOption
import app.linkora.data.Prefs
import app.linkora.data.ResolvedMedia
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.pickPreferredFormat
import app.linkora.net.Api
import app.linkora.net.ResolveResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Download queue engineered so 20–30 queued downloads never crash the app:
 *  - At most [MAX_PARALLEL] transfers run at once (1 on low-RAM devices),
 *    the rest wait in a persisted queue.
 *  - Files stream to disk in small chunks; a whole file is never in RAM.
 *  - Queue + history live in SQLite, so killing the app loses nothing;
 *    unfinished items resume on next launch (HTTP Range when supported).
 *  - Every failure is caught per-item: one bad download cannot take down
 *    the queue or the UI.
 */
class DownloadEngine(
    private val context: Context,
    private val db: Db,
    private val prefs: Prefs,
    private val api: Api,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val activeCalls = ConcurrentHashMap<Long, Call>()
    private val paused: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items

    private val _speeds = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val speeds: StateFlow<Map<Long, Long>> = _speeds

    private val parallel: Int
        get() {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE)
                    as android.app.ActivityManager
            val mem = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mem)
            val totalGb = mem.totalMem / (1024.0 * 1024 * 1024)
            return if (totalGb <= 2.5) 1 else 2   // low-end mode
        }

    private var gate = Semaphore(2)

    fun refresh() {
        _items.value = db.all()
    }

    /** Restore queue after process death; DOWNLOADING items go back to QUEUED. */
    fun restore() {
        gate = Semaphore(parallel)
        db.resumable().forEach { item ->
            if (item.state == DownloadState.DOWNLOADING) {
                db.updateProgress(item.id, item.downloadedBytes, item.totalBytes, DownloadState.QUEUED)
            }
        }
        refresh()
        val toResume = db.resumable().filter { it.state != DownloadState.PAUSED }
        if (toResume.isNotEmpty()) DownloadService.start(context)
        toResume.forEach { launch(it.id) }
    }

    fun enqueue(
        media: ResolvedMedia,
        format: FormatOption,
        saveToGallery: Boolean = true,
    ): Long {
        val item = DownloadItem(
            id = 0, url = media.url, title = media.title, author = media.author,
            platform = media.platform, kind = format.kind,
            formatLabel = format.label, ext = format.ext,
            thumbnailUrl = media.thumbnailUrl, totalBytes = format.sizeBytes,
            downloadedBytes = 0, state = DownloadState.QUEUED, filePath = null,
            createdAt = System.currentTimeMillis(),
            formatId = format.formatId,
            saveToGallery = saveToGallery,
        )
        val id = db.insert(item)
        refresh()
        DownloadService.start(context)
        launch(id)
        return id
    }

    /**
     * Queue one playlist/search item by URL + chosen kind, without
     * resolving it first. formatId stays empty, so [transfer] resolves
     * the URL when its turn comes and takes the preferred format of
     * [kind] (matching Settings, or recommended). Bounded by the same
     * queue semaphore as every other download.
     */
    fun enqueueByUrl(
        url: String,
        title: String,
        author: String,
        platform: Platform,
        kind: MediaKind,
        thumbnailUrl: String?,
        saveToGallery: Boolean = true,
    ): Long {
        val item = DownloadItem(
            id = 0, url = url, title = title, author = author,
            platform = platform, kind = kind,
            formatLabel = if (kind == MediaKind.AUDIO) prefs.defaultAudio else prefs.defaultQuality,
            ext = if (kind == MediaKind.AUDIO) {
                if ("m4a" in prefs.defaultAudio.lowercase()) "m4a" else "mp3"
            } else "mp4",
            thumbnailUrl = thumbnailUrl, totalBytes = 0,
            downloadedBytes = 0, state = DownloadState.QUEUED, filePath = null,
            createdAt = System.currentTimeMillis(),
            formatId = "",
            saveToGallery = saveToGallery,
        )
        val id = db.insert(item)
        refresh()
        DownloadService.start(context)
        launch(id)
        return id
    }

    fun pause(id: Long) {
        paused += id
        // On-device: destroy yt-dlp process; .part stays for --continue resume.
        app.linkora.engine.OnDevice.cancel(id)
        activeCalls.remove(id)?.cancel()
        jobs.remove(id)?.cancel()
        _speeds.update { it - id }
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.PAUSED)
        }
        refresh()
    }

    fun resume(id: Long) {
        paused -= id
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.QUEUED)
        }
        refresh()
        DownloadService.start(context)
        launch(id)
    }

    fun cancel(id: Long) {
        paused -= id
        app.linkora.engine.OnDevice.cancel(id)
        activeCalls.remove(id)?.cancel()
        jobs.remove(id)?.cancel()
        _speeds.update { it - id }
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.CANCELLED)
            cleanupTempFiles(id)
        }
        refresh()
    }

    fun retry(id: Long) = resume(id)

    /**
     * deleteFile=true  -> "Delete from device": file + history entry gone.
     * deleteFile=false -> "Delete from this app": history entry only,
     * the downloaded file stays in Downloads/Linkora on the device.
     */
    fun delete(item: DownloadItem, deleteFile: Boolean = true) {
        paused -= item.id
        app.linkora.engine.OnDevice.cancel(item.id)
        activeCalls.remove(item.id)?.cancel()
        jobs.remove(item.id)?.cancel()
        _speeds.update { it - item.id }
        if (deleteFile) {
            item.filePath?.let { runCatching { File(it).delete() } }
            cleanupTempFiles(item.id)
        }
        db.delete(item.id)
        refresh()
    }

    fun rename(id: Long, title: String) {
        db.rename(id, title)
        refresh()
    }

    private fun launch(id: Long) {
        if (jobs[id]?.isActive == true) return
        jobs[id] = scope.launch {
            try {
                gate.withPermit {
                    if (id in paused) return@withPermit
                    runCatching { transfer(id) }
                        .onFailure { e ->
                            if (e is CancellationException) throw e
                            _speeds.update { it - id }
                            val item = db.get(id) ?: return@onFailure
                            if (id !in paused &&
                                item.state != DownloadState.PAUSED &&
                                item.state != DownloadState.CANCELLED
                            ) {
                                db.updateProgress(
                                    id, item.downloadedBytes, item.totalBytes,
                                    DownloadState.FAILED, e.message ?: "Download failed"
                                )
                                refresh()
                            }
                        }
                }
            } finally {
                jobs.remove(id)
                activeCalls.remove(id)
                _speeds.update { it - id }
            }
        }
    }

    private fun downloadDir(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        return File(base, "Linkora").apply { mkdirs() }
    }

    private fun safeName(item: DownloadItem): String {
        val clean = item.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim()
            .replace(Regex("\\s+"), " ").take(60).ifEmpty { "Linkora-${item.id}" }
        return "$clean.${item.ext}"
    }

    /** Temp base name keyed by item id so renaming or downloading two
     *  formats of the same title never collides on partial files. */
    private fun tempBase(id: Long) = "linkora-$id"

    private fun partFile(id: Long) = File(downloadDir(), "${tempBase(id)}.part")

    private fun cleanupTempFiles(id: Long) {
        val prefix = "${tempBase(id)}."
        downloadDir().listFiles()
            ?.filter { it.isFile && it.name.startsWith(prefix) }
            ?.forEach { runCatching { it.delete() } }
    }

    private fun finalFile(item: DownloadItem): File {
        var f = File(downloadDir(), safeName(item))
        var n = 1
        while (f.exists()) {
            val base = safeName(item).substringBeforeLast('.')
            f = File(downloadDir(), "$base (${n++}).${item.ext}")
        }
        return f
    }

    private fun onWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun transfer(id: Long) {
        var item = db.get(id) ?: return
        if (item.state == DownloadState.DONE || id in paused) return
        if (prefs.wifiOnly && !onWifi()) {
            db.updateProgress(id, item.downloadedBytes, item.totalBytes,
                DownloadState.PAUSED, "Waiting for Wi-Fi")
            refresh(); return
        }
        db.updateProgress(id, item.downloadedBytes, item.totalBytes, DownloadState.DOWNLOADING)
        refresh()

        // Playlist items are queued with no format_id: resolve the URL
        // now (inside the bounded queue) and take the format matching
        // Settings (or recommended). Single downloads already carry
        // the format_id the user picked in the format sheet.
        val format = if (item.formatId.isNotEmpty()) {
            FormatOption(
                formatId = item.formatId, kind = item.kind,
                label = item.formatLabel, detail = "",
                sizeBytes = item.totalBytes, ext = item.ext,
            )
        } else {
            when (val r = api.resolve(item.url)) {
                is ResolveResult.Ok -> {
                    val chosen = pickPreferredFormat(
                        r.media.formats, item.kind,
                        prefs.defaultQuality, prefs.defaultAudio,
                    ) ?: throw IOException("No ${item.kind.name.lowercase()} format available for this link.")
                    db.updateFormat(id, chosen.formatId, chosen.label, chosen.ext, chosen.sizeBytes)
                    item = db.get(id) ?: item
                    refresh()
                    chosen
                }
                is ResolveResult.Playlist ->
                    throw IOException("This link is a playlist; pick items from it instead.")
                is ResolveResult.Error -> throw IOException(r.message)
            }
        }
        coroutineContext.ensureActive()
        if (!api.hasServer) {
            onDeviceTransfer(item, format)
            return
        }
        val fileUrl = api.createJob(item.url, format)
        coroutineContext.ensureActive()

        val part = partFile(item.id)
        val startAt = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(fileUrl)
            .header("X-Device-Id", prefs.deviceId)
            .apply { if (startAt > 0) header("Range", "bytes=$startAt-") }
            .build()
        val downloaded = streamToPart(item, req, part, startAt)
        finish(item, part, downloaded)
    }

    private suspend fun streamToPart(
        item: DownloadItem,
        req: Request,
        part: File,
        startAt: Long,
    ): Long {
        val call = api.http.newCall(req)
        activeCalls[item.id] = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    throw IOException("Server error (${resp.code})")
                }
                var downloaded = if (resp.code == 206) startAt else 0L
                val body = resp.body ?: throw IOException("Empty response")
                val total = if (body.contentLength() > 0) downloaded + body.contentLength()
                            else item.totalBytes
                var lastUi = 0L
                var lastBytes = downloaded
                var lastTime = System.currentTimeMillis()
                FileOutputStream(part, downloaded > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    val input = body.byteStream()
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 300) {   // throttle DB/UI updates
                            lastUi = now
                            val speed = (downloaded - lastBytes) * 1000 / maxOf(1, now - lastTime)
                            lastBytes = downloaded; lastTime = now
                            _speeds.update { it + (item.id to speed) }
                            db.updateProgress(item.id, downloaded, total, DownloadState.DOWNLOADING)
                            refresh()
                        }
                    }
                    out.flush()
                }
                return downloaded
            }
        } finally {
            activeCalls.remove(item.id, call)
        }
    }

    /**
     * On-device transfer (no server configured): bundled yt-dlp +
     * FFmpeg download the real file. When totalBytes is unknown (e.g.
     * single-format social videos or playlists), estimates total from
     * on-disk partial bytes + yt-dlp percent so progress never stalls.
     */
    private fun onDeviceTransfer(item: DownloadItem, format: FormatOption) {
        val dir = downloadDir()
        val baseName = tempBase(item.id)
        val prefix = "$baseName."
        var lastUi = 0L
        var lastBytes = 0L
        var lastTime = System.currentTimeMillis()
        val produced = app.linkora.engine.OnDevice.download(
            context = context,
            itemId = item.id,
            url = item.url,
            kind = item.kind,
            formatId = format.formatId,
            dir = dir,
            baseName = baseName,
        ) { percent ->
            val now = System.currentTimeMillis()
            if (now - lastUi > 300) {
                lastUi = now
                val diskBytes = dir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith(prefix) }
                    ?.sumOf { it.length() } ?: 0L
                val total = when {
                    item.totalBytes > 0 -> item.totalBytes
                    diskBytes > 0 && percent >= 1f -> (diskBytes * 100f / percent).toLong()
                    else -> 0L
                }
                val downloaded = when {
                    item.totalBytes > 0 -> (item.totalBytes * percent / 100f).toLong()
                    diskBytes > 0 -> diskBytes
                    else -> 0L
                }
                val speed = if (downloaded > lastBytes)
                    (downloaded - lastBytes) * 1000 / maxOf(1, now - lastTime) else 0L
                lastBytes = downloaded; lastTime = now
                if (speed > 0) _speeds.update { it + (item.id to speed) }
                db.updateProgress(item.id, downloaded, total, DownloadState.DOWNLOADING)
                refresh()
            }
        }
        val actualExt = produced.extension.lowercase()
        if (actualExt.isNotEmpty() && !actualExt.equals(item.ext, ignoreCase = true)) {
            db.updateFormat(item.id, format.formatId, item.formatLabel, actualExt, produced.length())
        }
        finish(item, produced, produced.length())
    }

    private fun finish(item: DownloadItem, part: File, size: Long) {
        val latest = db.get(item.id)
        if (item.id in paused || latest == null ||
            latest.state == DownloadState.PAUSED ||
            latest.state == DownloadState.CANCELLED
        ) {
            return
        }
        val dest = finalFile(latest)
        if (part.absolutePath != dest.absolutePath) {
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true); part.delete()
            }
        }
        if (latest.saveToGallery) {
            runCatching { exportToPublicStorage(dest, latest) }
        }
        db.updateFile(latest.id, dest.absolutePath, size)
        _speeds.update { it - latest.id }
        refresh()
        if (prefs.notifyComplete) {
            DownloadService.notifyComplete(context, latest.title)
        }
    }

    /** Publish a copy to Android's public Gallery / Music / Downloads folder
     *  so the file appears in system Gallery and Files apps. */
    private fun exportToPublicStorage(source: File, item: DownloadItem) {
        val mime = when {
            item.kind == MediaKind.AUDIO && item.ext.equals("m4a", true) -> "audio/mp4"
            item.kind == MediaKind.AUDIO -> "audio/mpeg"
            item.ext.equals("webm", true) -> "video/webm"
            item.ext.equals("mkv", true) -> "video/x-matroska"
            else -> "video/mp4"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val isAudio = item.kind == MediaKind.AUDIO
            val collection = if (isAudio) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativePath = if (isAudio) {
                Environment.DIRECTORY_MUSIC + "/Linkora"
            } else {
                Environment.DIRECTORY_MOVIES + "/Linkora"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: return
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { it.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
            }
        } else {
            @Suppress("DEPRECATION")
            val publicDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "Linkora",
            )
            if (publicDir.exists() || publicDir.mkdirs()) {
                val target = File(publicDir, source.name)
                source.copyTo(target, overwrite = true)
                MediaScannerConnection.scanFile(
                    context, arrayOf(target.absolutePath), arrayOf(mime), null,
                )
            }
        }
    }

}
