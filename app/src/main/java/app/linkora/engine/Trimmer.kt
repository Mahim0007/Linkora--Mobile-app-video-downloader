package app.linkora.engine

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import app.linkora.data.Db
import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.MediaKind
import app.linkora.download.PublicDownloads
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * On-device Trim / Ringtone Cutter.
 *
 * Uses the FFmpeg binary already bundled by `youtubedl-android`
 * (`libffmpeg.so`) exactly like `OnDevice` does for muxing, but through its
 * own process registry so cancelling a trim can never touch a running
 * download (and vice versa). Everything is self-contained: no new
 * dependency, no APK size growth, no server, no permission.
 *
 * Outputs:
 *  - ringtone: audio-only MP3 320k -> system Ringtones folder (MediaStore)
 *  - clip: audio -> MP3 320k / video -> stream-copied MP4/MKV/WEBM ->
 *    public Download/Linkora + a new Library history row (state DONE)
 */
object Trimmer {

    sealed interface TrimResult {
        /** New Library row was inserted. */
        data class Clip(
            val itemId: Long,
            val title: String,
            val location: String,
            val sizeBytes: Long,
        ) : TrimResult

        /** Ringtone file written; not part of the Library history. */
        data class Ringtone(
            val displayName: String,
            val location: String?,
            val inRingtonesFolder: Boolean,
            /** True only when even public Download/Linkora was unavailable. */
            val privateFallback: Boolean = false,
        ) : TrimResult

        data class Failed(val message: String) : TrimResult

        data object Cancelled : TrimResult
    }

    private class TrimCancelled : Exception()

    private class FfmpegRun(
        val code: Int,
        val cancelled: Boolean,
        val outputTail: String,
    )

    private const val CANCELLED_EXIT = Int.MIN_VALUE

    private val running = ConcurrentHashMap<Long, Process>()
    private val activeJobs =
        Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val cancelledJobs =
        Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val jobCounter = AtomicLong(1_000L)
    private val staleCleanupAt = AtomicLong(0L)

    /** A unique key per trim run; pass it back to [cancel] on dismiss. */
    fun newJobKey(): Long = jobCounter.incrementAndGet()

    /**
     * Kill the FFmpeg process for [jobKey]. Also marks the job cancelled
     * even when it has not started yet (sheet dismissed right after Save),
     * so [execute] sees the flag as soon as it begins and does no work.
     */
    fun cancel(jobKey: Long) {
        cancelledJobs.add(jobKey)
        running.remove(jobKey)?.let { runCatching { it.destroy() } }
    }

    fun isCancelled(jobKey: Long): Boolean = jobKey in cancelledJobs

    /**
     * Duration of the saved file in milliseconds, read with
     * `MediaMetadataRetriever` (works for both `content://` URIs and
     * plain paths). Returns 0 when the file is missing or unreadable.
     */
    fun durationMs(context: Context, item: DownloadItem): Long {
        val location = item.filePath ?: return 0L
        if (!PublicDownloads.exists(context, location)) return 0L
        val retriever = MediaMetadataRetriever()
        return try {
            if (PublicDownloads.isContentLocation(location)) {
                retriever.setDataSource(context, Uri.parse(location))
            } else {
                retriever.setDataSource(location)
            }
            retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L) ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Cut [item] between [startSec] and [endSec]. Blocking: call from
     * `Dispatchers.IO`. [onPhase] / [onProgress] are invoked on the calling
     * (worker) thread; the UI marshals them to the main thread itself.
     */
    fun execute(
        context: Context,
        db: Db,
        jobKey: Long,
        item: DownloadItem,
        startSec: Int,
        endSec: Int,
        mode: TrimMode,
        onPhase: (String) -> Unit,
        onProgress: (Float) -> Unit,
    ): TrimResult {
        val appContext = context.applicationContext
        activeJobs.add(jobKey)
        try {
            // Cancel can arrive before the IO coroutine reaches here
            // (sheet closed right after tapping Save): honour it.
            if (isCancelled(jobKey)) return TrimResult.Cancelled
            if (item.state != DownloadState.DONE) {
                return TrimResult.Failed("This file is not saved yet.")
            }
            val location = item.filePath
            if (location.isNullOrBlank() ||
                !PublicDownloads.exists(appContext, location)
            ) {
                return TrimResult.Failed("File is missing on this device.")
            }
            val durationSec = (durationMs(appContext, item) / 1000L).toInt()
            if (durationSec < 1) {
                return TrimResult.Failed(
                    "Couldn't read this file. It may be damaged."
                )
            }
            val range = clampRange(startSec, endSec, durationSec)
            if (!isTrimRangeUsable(range)) {
                return TrimResult.Failed(
                    "Choose a range of at least 1 second."
                )
            }

            val trimRoot = File(appContext.cacheDir, "trim").apply { mkdirs() }
            cleanStaleJobs(trimRoot)
            val jobDir = File(trimRoot, "job-$jobKey").apply { mkdirs() }
            try {
                onPhase("Preparing file…")
                val source = stageInput(appContext, item, jobDir, jobKey)
                if (isCancelled(jobKey)) return TrimResult.Cancelled

                val audioOut = mode == TrimMode.RINGTONE ||
                    item.kind == MediaKind.AUDIO
                val outExt = if (audioOut) {
                    "mp3"
                } else {
                    videoOutputExt(
                        item.ext.ifBlank { source.extension.ifBlank { "mp4" } }
                    )
                }
                val outName = if (mode == TrimMode.RINGTONE) {
                    ringtoneFileName(item.title)
                } else {
                    clipFileName(item.title, (range.startMs / 1000L).toInt(), outExt)
                }
                val outFile = File(jobDir, outName)
                val args = ffmpegArgs(
                    srcPath = source.absolutePath,
                    outPath = outFile.absolutePath,
                    startMs = range.startMs,
                    endMs = range.endMs,
                    kind = item.kind,
                    mode = mode,
                    title = item.title,
                )
                onPhase("Cutting…")
                onProgress(0f)
                val run = runFfmpeg(
                    appContext, jobKey, args,
                    clipMs = range.endMs - range.startMs,
                    onProgress = onProgress,
                )
                if (run.cancelled || isCancelled(jobKey)) {
                    return TrimResult.Cancelled
                }
                if (run.code != 0 ||
                    !outFile.isFile || outFile.length() < 1_024L
                ) {
                    return TrimResult.Failed(
                        friendlyError(run.outputTail, isVideoCopy = !audioOut)
                    )
                }
                onProgress(1f)
                onPhase("Saving…")
                if (isCancelled(jobKey)) return TrimResult.Cancelled

                return if (mode == TrimMode.RINGTONE) {
                    saveRingtone(appContext, outFile, item, jobKey)
                } else {
                    saveClip(appContext, db, outFile, item, outExt, jobKey)
                }
            } finally {
                runCatching { jobDir.deleteRecursively() }
            }
        } catch (e: TrimCancelled) {
            return TrimResult.Cancelled
        } catch (e: Exception) {
            return TrimResult.Failed(
                e.message?.takeIf { it.isNotBlank() }
                    ?: "Couldn't cut the clip. Try again."
            )
        } finally {
            running.remove(jobKey)
            activeJobs.remove(jobKey)
            cancelledJobs.remove(jobKey)
        }
    }

    // ---- staging ----

    private fun cleanStaleJobs(trimRoot: File) {
        val now = System.currentTimeMillis()
        if (now - staleCleanupAt.get() < 10 * 60 * 1000L) return
        staleCleanupAt.set(now)
        runCatching {
            trimRoot.listFiles()
                ?.filter { it.lastModified() < now - 60 * 60 * 1000L }
                ?.forEach { runCatching { it.deleteRecursively() } }
        }
    }

    /**
     * FFmpeg cannot read `content://` URIs, so a MediaStore source is copied
     * into the job's cache folder first (plain paths are used in place).
     */
    private fun stageInput(
        context: Context,
        item: DownloadItem,
        jobDir: File,
        jobKey: Long,
    ): File {
        val location = item.filePath ?: throw IOException("File is missing on this device.")
        if (!PublicDownloads.isContentLocation(location)) {
            val file = File(location)
            if (!file.isFile) throw IOException("File is missing on this device.")
            return file
        }
        val size = maxOf(item.totalBytes, querySize(context, location))
        val free = runCatching {
            StatFs(context.cacheDir.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)
        if (size > 0L && free < size + 16L * 1024L * 1024L) {
            throw IOException("Not enough free space to prepare this file.")
        }
        // `ext` comes from DB/backup JSON: never trust it as part of a
        // file name (path separators / ".." must not escape the job dir).
        val ext = item.ext.lowercase()
            .filter { it.isLetterOrDigit() }.take(8).ifEmpty { "mp4" }
        val out = File(jobDir, "input.$ext")
        val input = PublicDownloads.openInput(context, location)
            ?: throw IOException("Couldn't read this file.")
        input.use { source ->
            out.outputStream().use { target ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    if (isCancelled(jobKey)) throw TrimCancelled()
                    val read = source.read(buffer)
                    if (read < 0) break
                    target.write(buffer, 0, read)
                }
                target.flush()
            }
        }
        if (out.length() <= 0L) throw IOException("Couldn't read this file.")
        return out
    }

    private fun querySize(context: Context, location: String): Long =
        runCatching {
            context.contentResolver.query(
                Uri.parse(location),
                arrayOf(android.provider.MediaStore.MediaColumns.SIZE),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)

    // ---- FFmpeg ----

    private fun runFfmpeg(
        context: Context,
        jobKey: Long,
        args: List<String>,
        clipMs: Long,
        onProgress: (Float) -> Unit,
    ): FfmpegRun {
        if (!OnDevice.ensureFfmpegInit(context) && !OnDevice.ensureInit(context)) {
            return FfmpegRun(-1, false, "ffmpeg could not be initialized")
        }
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val binary = File(nativeDir, "libffmpeg.so")
        if (!binary.isFile) {
            return FfmpegRun(-1, false, "ffmpeg binary not found")
        }
        val packages = File(
            context.noBackupFilesDir, "youtubedl-android/packages",
        )
        val ldPath = listOf(
            File(packages, "ffmpeg/usr/lib").absolutePath,
            File(packages, "python/usr/lib").absolutePath,
            nativeDir.absolutePath,
        ).joinToString(":")
        val command = ArrayList<String>(args.size + 1).apply {
            add(binary.absolutePath)
            addAll(args)
        }
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).apply {
                environment()["LD_LIBRARY_PATH"] = ldPath
                environment()["TMPDIR"] = context.cacheDir.absolutePath
            }.start()
        } catch (e: Exception) {
            return FfmpegRun(-1, false, e.message ?: "ffmpeg could not start")
        }
        running[jobKey] = process
        val tail = ArrayDeque<String>()
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    if (isCancelled(jobKey)) {
                        runCatching { process.destroy() }
                    }
                    val line = raw.trim()
                    if (line.isEmpty()) continue
                    val seconds = parseProgressSeconds(line)
                    if (seconds != null) {
                        if (clipMs > 0L) {
                            val fraction = (seconds * 1000.0 / clipMs)
                                .toFloat().coerceIn(0f, 0.99f)
                            onProgress(fraction)
                        }
                        continue
                    }
                    if (!isProgressKey(line)) {
                        tail.addLast(line)
                        if (tail.size > 20) tail.removeFirst()
                    }
                }
            }
            val code = runCatching { process.waitFor() }
                .getOrDefault(CANCELLED_EXIT)
            val wasCancelled = isCancelled(jobKey)
            return FfmpegRun(
                if (wasCancelled) CANCELLED_EXIT else code,
                wasCancelled,
                tail.joinToString("\n"),
            )
        } catch (e: Exception) {
            val wasCancelled = isCancelled(jobKey)
            runCatching { process.destroy() }
            return FfmpegRun(CANCELLED_EXIT, wasCancelled, tail.joinToString("\n"))
        } finally {
            running.remove(jobKey, process)
        }
    }

    /**
     * `-progress pipe:1` also prints keys we never show; keeping them out of
     * the error tail means a real FFmpeg error message survives.
     */
    private fun isProgressKey(line: String): Boolean {
        val key = line.substringBefore('=')
        return key in setOf(
            "frame", "fps", "stream_0_0_q", "bitrate", "total_size", "out_time",
            "out_time_us", "out_time_ms", "dup_frames", "drop_frames", "speed",
            "progress", "chapter",
        ) || key.startsWith("stream_")
    }

    private fun friendlyError(tail: String, isVideoCopy: Boolean): String {
        val lower = tail.lowercase()
        return when {
            "does not contain any stream" in lower ||
                "stream map '0:a:0'" in lower ||
                "matches no streams" in lower ->
                "This video has no audio track, so a ringtone can't be made."
            "invalid data found" in lower || "moov atom not found" in lower ->
                "This file can't be read."
            "no such file" in lower -> "File is missing on this device."
            isVideoCopy ->
                "Couldn't cut this video on this device. " +
                    "Try Save as ringtone or a shorter range."
            else -> "Couldn't cut the clip. Try a different range."
        }
    }

    // ---- saving ----

    private fun saveRingtone(
        context: Context,
        outFile: File,
        item: DownloadItem,
        jobKey: Long,
    ): TrimResult {
        val displayName = outFile.name
        val ringtoneLocation =
            PublicDownloads.publishRingtone(context, outFile, displayName)
        if (ringtoneLocation != null) {
            if (isCancelled(jobKey)) {
                PublicDownloads.delete(context, ringtoneLocation)
                return TrimResult.Cancelled
            }
            return TrimResult.Ringtone(displayName, ringtoneLocation, true)
        }
        // Ringtones folder unavailable (e.g. legacy storage without
        // permission). Try a normal public save so the MP3 still lands in
        // Download/Linkora where the user can find it; only if that also
        // fails keep it in the app-private folder so nothing is lost.
        val publicStaging = DownloadItem(
            id = 0L,
            url = "",
            title = "${item.title} ringtone",
            author = item.author,
            platform = item.platform,
            kind = MediaKind.AUDIO,
            formatLabel = "MP3 · 320 kbps",
            ext = "mp3",
            thumbnailUrl = item.thumbnailUrl,
            totalBytes = outFile.length(),
            downloadedBytes = outFile.length(),
            state = DownloadState.DONE,
            filePath = null,
            createdAt = System.currentTimeMillis(),
        )
        val publicLocation = PublicDownloads.publish(context, outFile, publicStaging)
        if (publicLocation != null) {
            if (isCancelled(jobKey)) {
                PublicDownloads.delete(context, publicLocation)
                return TrimResult.Cancelled
            }
            return TrimResult.Ringtone(displayName, publicLocation, false, privateFallback = false)
        }
        val fallback = publishFallback(context, outFile, item, ringtone = true)
            ?: return TrimResult.Failed("Couldn't save the ringtone.")
        if (isCancelled(jobKey)) {
            PublicDownloads.delete(context, fallback)
            return TrimResult.Cancelled
        }
        return TrimResult.Ringtone(displayName, fallback, false, privateFallback = true)
    }

    private fun saveClip(
        context: Context,
        db: Db,
        outFile: File,
        item: DownloadItem,
        ext: String,
        jobKey: Long,
    ): TrimResult {
        val title = "${item.title} (clip)"
        val staging = DownloadItem(
            id = 0L,
            // No source link: existing rows hide "copy/open original"
            // when url is blank, exactly like restored downloads.
            url = "",
            title = title,
            author = item.author,
            platform = item.platform,
            kind = if (ext == "mp3") MediaKind.AUDIO else MediaKind.VIDEO,
            formatLabel = if (ext == "mp3") {
                "MP3 · 320 kbps"
            } else {
                item.formatLabel.ifBlank { "MP4" }
            },
            ext = ext,
            thumbnailUrl = item.thumbnailUrl,
            totalBytes = outFile.length(),
            downloadedBytes = outFile.length(),
            state = DownloadState.DONE,
            filePath = null,
            createdAt = System.currentTimeMillis(),
        )
        val location = PublicDownloads.publish(context, outFile, staging)
            ?: publishFallback(context, outFile, item, ringtone = false)
            ?: return TrimResult.Failed("Couldn't save the clip.")
        val id = db.insert(staging.copy(filePath = location))
        if (id <= 0L) {
            PublicDownloads.delete(context, location)
            return TrimResult.Failed("Couldn't save the clip.")
        }
        if (isCancelled(jobKey)) {
            db.delete(id)
            PublicDownloads.delete(context, location)
            return TrimResult.Cancelled
        }
        return TrimResult.Clip(id, title, location, outFile.length())
    }

    /**
     * Publish failed (old Android without storage permission, rejected
     * MediaStore insert): move the file into the same app-private staging
     * folder `DownloadEngine` uses, so nothing is lost.
     */
    private fun publishFallback(
        context: Context,
        outFile: File,
        item: DownloadItem,
        ringtone: Boolean,
    ): String? {
        val directory = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir,
            "Linkora",
        ).apply { mkdirs() }
        var target = File(directory, outFile.name)
        var index = 1
        while (target.exists()) {
            val base = outFile.nameWithoutExtension
            target = File(directory, "$base (${index++}).${outFile.extension}")
        }
        val moved = runCatching {
            if (outFile.renameTo(target)) {
                true
            } else {
                outFile.copyTo(target, overwrite = true)
                outFile.delete()
                true
            }
        }.getOrDefault(false)
        if (!moved) return null
        if (ringtone) return target.absolutePath
        // A clip row uses the path as-is; DownloadEngine.migrateExisting
        // moves such app-private files to Download/Linkora on next launch.
        return target.absolutePath
    }
}
