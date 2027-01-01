package app.linkora.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import app.linkora.data.Db
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.FormatOption
import app.linkora.data.Prefs
import app.linkora.data.ResolvedMedia
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.net.Api
import app.linkora.net.ResolveResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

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
    private val jobs = mutableMapOf<Long, Job>()
    private val paused = mutableSetOf<Long>()
    // Ids deleted while a transfer may still be unwinding: finish()
    // checks this so a late completion cannot resurrect the file.
    private val deleted = mutableSetOf<Long>()

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items

    private val _speeds = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val speeds: StateFlow<Map<Long, Long>> = _speeds

    // Items tapped but with no bytes yet (engine preparing): the UI
    // shows "Starting..." instantly instead of a dead 0% / queue label.
    private val _starting = MutableStateFlow<Set<Long>>(emptySet())
    val starting: StateFlow<Set<Long>> = _starting
    private fun markStarting(id: Long) { _starting.update { it + id } }
    private fun clearStarting(id: Long) { _starting.update { it - id } }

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
        // Every history change (download, favorite, rename, delete,
        // clear) refreshes the reinstall backup, debounced + only
        // when content actually changed (see data/Backup.kt).
        app.linkora.data.Backup.request(context, prefs, db)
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
        db.resumable()
            .filter { it.state != DownloadState.PAUSED }
            .forEach { launch(it.id) }
        // Reinstall restore + migration, off the main thread:
        // 1) downloads from older versions still in the app-private
        //    folder move to public Download/Linkora, so they
        //    survive an uninstall;
        // 2) on the first launch after a reinstall, files already
        //    in Download/Linkora are imported back into history.
        scope.launch {
            runCatching {
                PublicDownloads.migrateExisting(context, db)
                if (!prefs.restoreScanDone) {
                    // A download running right now publishes into
                    // the same folder; scanning mid-transfer could
                    // import it twice, so wait for a quiet launch.
                    val busy = db.all().any {
                        it.state == DownloadState.DOWNLOADING ||
                            it.state == DownloadState.QUEUED
                    }
                    if (!busy &&
                        PublicDownloads.scanAndImport(context, db) >= 0
                    ) {
                        prefs.restoreScanDone = true
                    }
                }
            }
            refresh()
        }
    }

    fun enqueue(media: ResolvedMedia, format: FormatOption): Long {
        val item = DownloadItem(
            id = 0, url = media.url, title = media.title, author = media.author,
            platform = media.platform, kind = format.kind,
            formatLabel = format.label, ext = format.ext,
            thumbnailUrl = media.thumbnailUrl, totalBytes = format.sizeBytes,
            downloadedBytes = 0, state = DownloadState.QUEUED, filePath = null,
            createdAt = System.currentTimeMillis(),
            formatId = format.formatId,
        )
        val id = db.insert(item)
        markStarting(id)
        refresh()
        DownloadService.start(context)
        launch(id)
        return id
    }

    /**
     * Queue one playlist/search item by URL + chosen kind, without
     * resolving it first. formatId stays empty, so [transfer] resolves
     * the URL when its turn comes and takes the recommended format of
     * [kind] (best video, or MP3 320 for audio). Bounded by the same
     * queue semaphore as every other download.
     */
    fun enqueueByUrl(
        url: String,
        title: String,
        author: String,
        platform: Platform,
        kind: MediaKind,
        thumbnailUrl: String?,
    ): Long {
        val item = DownloadItem(
            id = 0, url = url, title = title, author = author,
            platform = platform, kind = kind,
            formatLabel = if (kind == MediaKind.AUDIO) "MP3 · 320 kbps" else "Best video",
            ext = if (kind == MediaKind.AUDIO) "mp3" else "mp4",
            thumbnailUrl = thumbnailUrl, totalBytes = 0,
            downloadedBytes = 0, state = DownloadState.QUEUED, filePath = null,
            createdAt = System.currentTimeMillis(),
            formatId = "",
        )
        val id = db.insert(item)
        markStarting(id)
        refresh()
        DownloadService.start(context)
        launch(id)
        return id
    }

    fun pause(id: Long) {
        clearStarting(id)
        paused += id
        // On-device: destroy yt-dlp process; .part stays for --continue resume.
        app.linkora.engine.OnDevice.cancel(id)
        jobs[id]?.cancel()
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.PAUSED)
        }
        refresh()
    }

    fun resume(id: Long) {
        markStarting(id)
        paused -= id
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.QUEUED)
        }
        refresh()
        DownloadService.start(context)
        launch(id)
    }

    fun cancel(id: Long) {
        clearStarting(id)
        paused -= id
        app.linkora.engine.OnDevice.cancel(id)
        jobs[id]?.cancel()
        db.get(id)?.let {
            db.updateProgress(id, it.downloadedBytes, it.totalBytes, DownloadState.CANCELLED)
            deletePartials(it)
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
        val fresh = db.get(item.id) ?: item
        // If this track is playing in the background, stop it before
        // the file/entry disappears - a deleted MP3 must not keep
        // playing from the notification queue.
        app.linkora.player.AudioController
            .onItemsDeleted(context, listOf(fresh.id))
        deleted += fresh.id
        clearStarting(fresh.id)
        paused -= fresh.id
        _speeds.update { it - fresh.id }
        // Stop any running transfer first (paused items have none, but
        // queued/downloading ones may); .part cleanup happens below.
        app.linkora.engine.OnDevice.cancel(fresh.id)
        jobs.remove(fresh.id)?.cancel()
        // Incomplete downloads (paused/queued/failed) always lose
        // their partial files: there is no finished file to keep,
        // and leaving .part behind would orphan storage.
        deletePartials(fresh)
        if (deleteFile) {
            // Works for public Download/Linkora files (content://)
            // and legacy app-private paths alike.
            PublicDownloads.delete(context, fresh.filePath)
        }
        db.delete(fresh.id)
        refresh()
        // A transfer that was mid-write when cancelled can recreate a
        // .part a moment later; sweep again shortly after, but only
        // while the item is still gone from the database.
        scope.launch {
            delay(1_500)
            if (db.get(fresh.id) == null) deletePartials(fresh)
            delay(3_500)
            if (db.get(fresh.id) == null) deletePartials(fresh)
        }
    }

    /**
     * Remove every partial/intermediate file for [item]: the server
     * path's "<title>.<ext>.part" plus on-device yt-dlp variants
     * "<title>-<id>.f137.mp4.part", ".ytdl" state files and unmerged
     * stream files. The per-item "-<id>" suffix keeps same-title
     * downloads from deleting each other's files.
     */
    private fun deletePartials(item: DownloadItem) {
        runCatching { partFile(item).delete() }
        val base = safeName(item).substringBeforeLast('.')
        val ownPrefix = "$base-${item.id}."
        downloadDir().listFiles()?.filter { f ->
            (f.name.startsWith(ownPrefix)) ||
                (f.name.startsWith("$base.") &&
                    (f.name.endsWith(".part") || f.name.endsWith(".ytdl")))
        }?.forEach { f -> runCatching { f.delete() } }
    }

    fun rename(id: Long, title: String) {
        db.rename(id, title)
        refresh()
    }

    private fun launch(id: Long) {
        if (jobs[id]?.isActive == true) return
        jobs[id] = scope.launch {
            gate.withPermit {
                if (id in paused) return@withPermit
                runCatching { transfer(id) }
                    .onFailure { e ->
                        clearStarting(id)
                        if (e is CancellationException) throw e
                        val item = db.get(id) ?: return@onFailure
                        if (item.state != DownloadState.PAUSED &&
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
        }
    }

    private fun downloadDir(): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        return File(base, "Linkora").apply { mkdirs() }
    }

    private fun safeName(item: DownloadItem): String {
        // Keep letters/digits from any script (Bangla, etc.) so an edited
        // or non-English file name survives; only filesystem-illegal
        // characters are replaced. Dots are stripped because callers split
        // the extension with substringBeforeLast('.').
        val clean = item.title.replace(Regex("""[^\p{L}\p{N} _-]"""), " ").trim()
            .replace(Regex("\\s+"), " ").take(60).ifEmpty { "Linkora-${item.id}" }
        return "$clean.${item.ext}"
    }

    private fun partFile(item: DownloadItem) =
        File(downloadDir(), safeName(item) + ".part")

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
        if (item.state == DownloadState.DONE) return
        if (prefs.wifiOnly && !onWifi()) {
            clearStarting(id)
            db.updateProgress(id, item.downloadedBytes, item.totalBytes,
                DownloadState.PAUSED, "Waiting for Wi-Fi")
            refresh(); return
        }
        db.updateProgress(id, item.downloadedBytes, item.totalBytes, DownloadState.DOWNLOADING)
        refresh()

        // Playlist items are queued with no format_id: resolve the URL
        // now (inside the bounded queue) and take the recommended
        // format of the chosen kind. Single downloads already carry
        // the format_id the user picked in the format sheet.
        val format = if (item.formatId.isNotEmpty()) {
            FormatOption(
                formatId = item.formatId, kind = item.kind,
                label = item.formatLabel, detail = "",
                sizeBytes = item.totalBytes, ext = item.ext,
            )
        } else {
            when (val r = api.resolve(item.url)) {
                is ResolveResult.Ok -> r.media.formats
                    .firstOrNull { it.kind == item.kind && it.recommended }
                    ?: r.media.formats.firstOrNull { it.kind == item.kind }
                    ?: throw IOException("No ${item.kind.name.lowercase()} format available for this link.")
                is ResolveResult.Playlist ->
                    throw IOException("This link is a playlist; pick items from it instead.")
                is ResolveResult.Error -> throw IOException(r.message)
            }
        }
        if (!api.hasServer) {
            onDeviceTransfer(item, format)
            return
        }
        val fileUrl = api.createJob(item.url, format)

        val part = partFile(item)
        var downloaded = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(fileUrl)
            .header("X-Device-Id", prefs.deviceId)
            .apply { if (downloaded > 0) header("Range", "bytes=$downloaded-") }
            .build()

        api.http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("Server error (${resp.code})")
            }
            if (resp.code == 200 && downloaded > 0) downloaded = 0 // range ignored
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
                    val read = input.read(buf)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    clearStarting(id)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 300) {   // throttle DB/UI updates
                        lastUi = now
                        val speed = (downloaded - lastBytes) * 1000 / maxOf(1, now - lastTime)
                        lastBytes = downloaded; lastTime = now
                        _speeds.update { it + (id to speed) }
                        db.updateProgress(id, downloaded, total, DownloadState.DOWNLOADING)
                        refresh()
                    }
                }
                out.flush()
            }
            finish(item, part, downloaded)
        }
    }

    /**
     * On-device transfer (no server configured): bundled yt-dlp +
     * FFmpeg download the real file. Progress percent maps onto the
     * item's totalBytes for the existing UI; speed is estimated.
     */
    private fun onDeviceTransfer(item: DownloadItem, format: FormatOption) {
        // Unique per item: same-title downloads must not overwrite or
        // be mistaken for each other's produced file.
        val baseName = safeName(item).substringBeforeLast('.') + "-" + item.id
        var lastUi = 0L
        var lastBytes = 0L
        var maxPercent = 0f
        var lastTime = System.currentTimeMillis()
        // Chosen height, so a 403 fallback client that lacks the exact
        // formatId can take the best format at the same height instead
        // of failing (or silently grabbing a different resolution).
        val height = Regex("""(\d{3,4})p""").find(format.detail + " " + format.label)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: when {
                format.label.contains("4K", true) -> 2160
                format.label.contains("2K", true) -> 1440
                format.label.contains("Full HD", true) -> 1080
                format.label.contains("Standard HD", true) -> 720
                format.label.contains("SD", true) -> 480
                else -> 0
            }
        val produced = app.linkora.engine.OnDevice.download(
            context = context,
            itemId = item.id,
            url = item.url,
            kind = item.kind,
            formatId = format.formatId,
            dir = downloadDir(),
            baseName = baseName,
            height = height,
        ) { percent ->
            // yt-dlp reports per-stream percent (video, then audio,
            // then merge with none): never let the UI go backwards.
            if (percent > 0f) clearStarting(item.id)
            if (percent > maxPercent) maxPercent = percent
            val now = System.currentTimeMillis()
            if (now - lastUi > 300) {
                lastUi = now
                val total = item.totalBytes
                val downloaded = if (total > 0) (total * maxPercent / 100f).toLong() else 0L
                val speed = if (downloaded > lastBytes)
                    (downloaded - lastBytes) * 1000 / maxOf(1, now - lastTime) else 0L
                lastBytes = downloaded; lastTime = now
                if (speed > 0) _speeds.update { it + (item.id to speed) }
                db.updateProgress(item.id, downloaded, total, DownloadState.DOWNLOADING)
                refresh()
            }
        }
        // Normalize extension/name through the normal finish path.
        val part = partFile(item)
        if (produced.absolutePath != part.absolutePath) {
            if (part.exists()) part.delete()
            if (!produced.renameTo(part)) {
                produced.copyTo(part, overwrite = true); produced.delete()
            }
        }
        finish(item, part, part.length())
    }

    private fun finish(item: DownloadItem, part: File, size: Long) {
        clearStarting(item.id)
        if (item.id in deleted || db.get(item.id) == null) {
            runCatching { part.delete() }
            deletePartials(item)
            return
        }
        val dest = finalFile(item)
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true); part.delete()
        }
        // Publish into public Download/Linkora so the file survives
        // an uninstall and comes back on reinstall. The staged
        // app-private copy is removed once the public one exists;
        // if publishing is impossible (old Android, no permission)
        // the download simply stays in the app folder as before.
        val location = PublicDownloads.publish(context, dest, item)
        if (location != null) {
            runCatching { dest.delete() }
            db.updateFile(item.id, location, size)
        } else {
            db.updateFile(item.id, dest.absolutePath, size)
        }
        _speeds.update { it - item.id }
        refresh()
        if (prefs.notifyComplete) {
            DownloadService.notifyComplete(context, item.title)
        }
    }

}
