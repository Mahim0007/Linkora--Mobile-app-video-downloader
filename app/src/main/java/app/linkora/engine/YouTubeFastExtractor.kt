package app.linkora.engine

import android.util.Log
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import app.linkora.data.youtubeThumbnailUrl
import okhttp3.Call
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * Fast (1-3 s) pure-JVM YouTube extractor and chunked HTTP Range downloader
 * powered by NewPipeExtractor + OkHttp + bundled native FFmpeg.
 *
 * Any failure in [resolve] or [download] throws an exception so [OnDevice]
 * can fall back seamlessly to `youtubedl-android`.
 */
object YouTubeFastExtractor {

    private const val TAG = "LinkoraFastYT"

    /** 3 MB Range chunks avoid YouTube's single-connection bandwidth throttling. */
    private const val CHUNK_BYTES = 3L * 1024L * 1024L
    /** 2 MB sequential Range chunks keep small/audio streams at full YouTube CDN burst speed. */
    private const val SMALL_CHUNK_BYTES = 2L * 1024L * 1024L
    /** 1 MB initial probe detects Range support early without stalling near 30%. */
    private const val PROBE_BYTES = 1L * 1024L * 1024L
    /** Streams at or below 8 MB download sequentially in 2 MB Range chunks (no thread-pool overhead). */
    private const val PARALLEL_MIN_BYTES = 8L * 1024L * 1024L
    /** Safe parallel segment ceiling (3 avoids YouTube CDN soft-throttling and HTTP 429). */
    internal const val MAX_PARALLEL_CHUNKS = 3
    private const val PLAN_TTL_MS = 45L * 60L * 1000L

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,20}$")
    private val RESERVED_SEGMENTS = setOf(
        "playlist", "channel", "c", "user", "results", "feed", "gaming", "premium", "watch"
    )

    internal data class FastVideoTrack(
        val formatId: String,
        val url: String,
        val height: Int,
        val fps: Int,
        val isVideoOnly: Boolean,
        val ext: String,
        val codec: String,
        val bitrateBps: Long,
        val contentLength: Long,
    )

    internal data class FastAudioTrack(
        val formatId: String,
        val url: String,
        val ext: String,
        val isM4a: Boolean,
        val avgBitrateKbps: Int,
        val bitrateBps: Long,
        val contentLength: Long,
        val isOriginalTrack: Boolean,
    )

    internal data class FastStreamPlan(
        val cleanUrl: String,
        val title: String,
        val author: String,
        val durationSec: Long,
        val thumbnailUrl: String?,
        val fetchedAtMs: Long,
        val videoTracks: List<FastVideoTrack>,
        val bestM4aAudio: FastAudioTrack?,
        val bestAnyAudio: FastAudioTrack?,
        val media: ResolvedMedia,
    )

    private class StreamHttpException(val code: Int, message: String) : IOException(message)

    private val planCache = object : LinkedHashMap<String, FastStreamPlan>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FastStreamPlan>) =
            size > 24
    }

    private val activeCalls = ConcurrentHashMap<Long, MutableSet<Call>>()

    /**
     * Extracts the single-video YouTube ID from watch, mobile, short, Shorts,
     * live, or embed URLs while ignoring pure `/playlist?list=...` links.
     */
    fun extractSingleVideoId(raw: String): String? {
        val token = Regex("""https?://\S+""").find(raw.trim())?.value ?: raw.trim()
        val cleaned = token.trimEnd('.', ',', ')', ']', '"', '\'')
        if (!cleaned.startsWith("http://", ignoreCase = true) &&
            !cleaned.startsWith("https://", ignoreCase = true)
        ) return null

        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val isShortHost = host == "youtu.be"
        val isYouTubeHost = isShortHost ||
            host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")
        if (!isYouTubeHost) return null

        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (isShortHost) {
            return segments.firstOrNull()?.takeIf { isValidVideoId(it) }
        }

        val first = segments.firstOrNull()?.lowercase() ?: return null
        if (first == "playlist") return null

        // /shorts/<id>, /live/<id>, /embed/<id>, /v/<id>
        if (first in setOf("shorts", "live", "embed", "v")) {
            return segments.getOrNull(1)?.takeIf { isValidVideoId(it) }
        }

        // /watch?v=<id> (even when &list=..., &index=..., &si=... are present)
        val query = uri.rawQuery.orEmpty()
        if (query.isNotEmpty()) {
            val vParam = query.split('&')
                .firstOrNull { it.startsWith("v=") }
                ?.substringAfter('=')
                ?.takeIf { isValidVideoId(it) }
            if (vParam != null) return vParam
        }
        return null
    }

    private fun isValidVideoId(candidate: String): Boolean =
        candidate.lowercase() !in RESERVED_SEGMENTS && VIDEO_ID_REGEX.matches(candidate)

    /** True when [raw] points to a single YouTube video (including Shorts & watch+list links). */
    fun isSingleYouTubeVideo(raw: String): Boolean = extractSingleVideoId(raw) != null

    /**
     * Canonical single-video YouTube URL with playlist/tracking parameters
     * (`&list=...`, `&index=...`, `&si=...`, `&pp=...`, `&t=...`) stripped.
     */
    fun cleanSingleVideoUrl(raw: String): String? =
        extractSingleVideoId(raw)?.let { "https://www.youtube.com/watch?v=$it" }

    fun cancel(itemId: Long) {
        activeCalls.remove(itemId)?.forEach { call ->
            runCatching { call.cancel() }
        }
    }

    /**
     * Fast metadata + stream resolution via NewPipeExtractor (~1-3 s).
     * Must be called off the main thread (e.g. `Dispatchers.IO`).
     */
    @Throws(Exception::class)
    fun resolve(rawUrl: String): ResolvedMedia {
        val cleanUrl = cleanSingleVideoUrl(rawUrl)
            ?: throw IllegalArgumentException("Not a single YouTube video URL")
        synchronized(planCache) {
            planCache[cleanUrl]?.takeIf {
                System.currentTimeMillis() - it.fetchedAtMs < PLAN_TTL_MS
            }?.let { return it.media }
        }
        return extractPlan(cleanUrl).media
    }

    @Throws(Exception::class)
    private fun extractPlan(cleanUrl: String): FastStreamPlan {
        val started = System.currentTimeMillis()
        NewPipeDownloader.ensureInit()
        val info = StreamInfo.getInfo(ServiceList.YouTube, cleanUrl)

        if (info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM
        ) {
            throw IOException("Live stream requires manifest downloader")
        }

        val duration = info.duration.coerceAtLeast(0L)
        val audioTracks = info.audioStreams.orEmpty().mapNotNull { mapAudioStream(it, duration) }
        val progressiveVideos = info.videoStreams.orEmpty()
            .mapNotNull { mapVideoStream(it, isVideoOnly = false, durationSec = duration) }
        val adaptiveVideos = info.videoOnlyStreams.orEmpty()
            .mapNotNull { mapVideoStream(it, isVideoOnly = true, durationSec = duration) }
        val allVideoTracks = progressiveVideos + adaptiveVideos

        if (allVideoTracks.isEmpty() && audioTracks.isEmpty()) {
            throw IOException("No direct progressive/adaptive YouTube streams found")
        }

        // Prefer original (non-auto-dubbed) audio tracks first, then highest bitrate.
        val audioComparator = compareBy<FastAudioTrack> { if (it.isOriginalTrack) 1 else 0 }
            .thenBy { it.avgBitrateKbps }
            .thenBy { it.bitrateBps }
            .thenBy { it.contentLength }

        val bestM4aAudio = audioTracks.filter { it.isM4a }.maxWithOrNull(audioComparator)
        val bestAnyAudio = audioTracks.maxWithOrNull(audioComparator)
        val muxAudioBytes = (bestM4aAudio ?: bestAnyAudio)?.contentLength ?: 0L

        val bestThumb = info.thumbnails.maxByOrNull {
            val h = it.height.coerceAtLeast(0)
            val w = it.width.coerceAtLeast(0)
            h * 10_000 + w
        }?.url?.takeIf { it.isNotBlank() } ?: youtubeThumbnailUrl(cleanUrl)

        val formats = buildFormatOptions(
            durationSec = duration,
            videoTracks = allVideoTracks,
            muxAudioBytes = muxAudioBytes,
        )

        val media = ResolvedMedia(
            url = cleanUrl,
            platform = Platform.YOUTUBE,
            title = info.name?.takeIf { it.isNotBlank() } ?: "Untitled",
            author = info.uploaderName?.takeIf { it.isNotBlank() } ?: Platform.YOUTUBE.label,
            durationSec = duration,
            thumbnailUrl = bestThumb,
            formats = formats,
        )

        val plan = FastStreamPlan(
            cleanUrl = cleanUrl,
            title = media.title,
            author = media.author,
            durationSec = duration,
            thumbnailUrl = bestThumb,
            fetchedAtMs = System.currentTimeMillis(),
            videoTracks = allVideoTracks,
            bestM4aAudio = bestM4aAudio,
            bestAnyAudio = bestAnyAudio,
            media = media,
        )
        synchronized(planCache) {
            planCache[cleanUrl] = plan
        }
        runCatching {
            Log.i(
                TAG,
                "NewPipe resolved ${allVideoTracks.size}v/${audioTracks.size}a in " +
                    "${System.currentTimeMillis() - started} ms"
            )
        }
        return plan
    }

    private fun mapVideoStream(
        s: VideoStream,
        isVideoOnly: Boolean,
        durationSec: Long,
    ): FastVideoTrack? {
        if (!s.isUrl || s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return null
        val streamUrl = s.content
        if (!streamUrl.startsWith("http")) return null

        val h = s.height
        val w = s.width
        val effHeight = when {
            h > 0 && w > 0 -> min(h, w)
            h > 0 -> h
            else -> Regex("""(\d{3,4})p""").find(s.getResolution())
                ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }
        if (effHeight <= 0) return null

        val itagItem = s.itagItem
        val fps = s.fps.takeIf { it > 0 }
            ?: itagItem?.getFps()?.takeIf { it > 0 }
            ?: if (s.getResolution().contains("60")) 60 else 30

        val format = s.format ?: itagItem?.mediaFormat
        val ext = when (format) {
            MediaFormat.WEBM -> "webm"
            MediaFormat.v3GPP -> "3gp"
            else -> "mp4"
        }
        val codec = (s.codec ?: itagItem?.codec).orEmpty().lowercase()
        val bitrateBps = s.bitrate.takeIf { it > 0 }?.toLong()
            ?: itagItem?.bitrate?.takeIf { it > 0 }?.toLong()
            ?: 0L
        val exactLen = itagItem?.contentLength?.takeIf { it > 0L } ?: 0L
        val estLen = if (exactLen > 0L) exactLen
        else if (bitrateBps > 0L && durationSec > 0L) (bitrateBps * durationSec) / 8L
        else 0L

        val id = s.itag.takeIf { it > 0 }?.toString()
            ?: s.id.trim().ifEmpty { "${effHeight}p-$ext" }

        return FastVideoTrack(
            formatId = id,
            url = streamUrl,
            height = effHeight,
            fps = fps,
            isVideoOnly = isVideoOnly,
            ext = ext,
            codec = codec,
            bitrateBps = bitrateBps,
            contentLength = estLen,
        )
    }

    private fun mapAudioStream(s: AudioStream, durationSec: Long): FastAudioTrack? {
        if (!s.isUrl || s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) return null
        val streamUrl = s.content
        if (!streamUrl.startsWith("http")) return null

        val itagItem = s.itagItem
        val format = s.format ?: itagItem?.mediaFormat
        val isM4a = format == MediaFormat.M4A ||
            (s.codec ?: itagItem?.codec).orEmpty().startsWith("mp4a", ignoreCase = true)
        val ext = when {
            isM4a -> "m4a"
            format == MediaFormat.MP3 -> "mp3"
            else -> "webm"
        }

        val bitrateBps = s.bitrate.takeIf { it > 0 }?.toLong()
            ?: itagItem?.bitrate?.takeIf { it > 0 }?.toLong()
            ?: 0L
        val avgKbps = s.averageBitrate.takeIf { it > 0 }
            ?: itagItem?.averageBitrate?.takeIf { it > 0 }
            ?: if (bitrateBps > 0L) (bitrateBps / 1000L).toInt() else 128

        val exactLen = itagItem?.contentLength?.takeIf { it > 0L } ?: 0L
        val estLen = if (exactLen > 0L) exactLen
        else if (bitrateBps > 0L && durationSec > 0L) (bitrateBps * durationSec) / 8L
        else if (durationSec > 0L) (avgKbps * 1000L * durationSec) / 8L
        else 0L

        val trackType = s.audioTrackType ?: itagItem?.audioTrackType
        val autoGen = itagItem?.isAutoGenerated == true
        val isOriginal = !autoGen && (trackType == null || trackType == AudioTrackType.ORIGINAL)

        val id = s.itag.takeIf { it > 0 }?.toString()
            ?: s.id.trim().ifEmpty { "audio-$ext-$avgKbps" }

        return FastAudioTrack(
            formatId = id,
            url = streamUrl,
            ext = ext,
            isM4a = isM4a,
            avgBitrateKbps = avgKbps,
            bitrateBps = bitrateBps,
            contentLength = estLen,
            isOriginalTrack = isOriginal,
        )
    }

    internal fun buildFormatOptions(
        durationSec: Long,
        videoTracks: List<FastVideoTrack>,
        muxAudioBytes: Long,
    ): List<FormatOption> {
        val formats = mutableListOf<FormatOption>()
        val byHeightFps = videoTracks.groupBy { it.height to (it.fps >= 50) }

        val recommendedKey = when {
            (1080 to true) in byHeightFps -> 1080 to true
            (1080 to false) in byHeightFps -> 1080 to false
            else -> byHeightFps.keys
                .filter { it.first < 1080 }
                .maxWithOrNull(compareBy({ it.first }, { it.second }))
                ?: byHeightFps.keys.minWithOrNull(compareBy({ it.first }, { !it.second }))
        }

        val sortedKeys = byHeightFps.keys.sortedWith(
            compareByDescending<Pair<Int, Boolean>> { it.first }
                .thenByDescending { it.second }
        )

        for (key in sortedKeys) {
            val (height, highFps) = key
            val candidates = byHeightFps[key].orEmpty()
            val pick = candidates.maxWithOrNull(
                compareBy<FastVideoTrack> { if (it.ext == "mp4") 1 else 0 }
                    .thenBy { if (it.codec.startsWith("avc")) 1 else 0 }
                    .thenBy { if (!it.isVideoOnly && it.ext == "mp4") 1 else 0 }
                    .thenBy { it.fps }
                    .thenBy { it.bitrateBps }
                    .thenBy { it.contentLength }
            ) ?: continue

            val totalBytes = if (pick.contentLength > 0L) {
                pick.contentLength + if (pick.isVideoOnly) muxAudioBytes else 0L
            } else 0L

            val tierName = when {
                height >= 2160 -> "4K Ultra HD"
                height >= 1440 -> "2K QHD"
                height >= 1080 -> "Full HD"
                height >= 720 -> "HD"
                height >= 480 -> "SD"
                height >= 360 -> "Low"
                else -> "Data saver"
            }
            val fpsLabel = if (pick.fps >= 50) "${pick.fps}fps" else null
            formats += FormatOption(
                formatId = pick.formatId,
                kind = MediaKind.VIDEO,
                label = "${height}p" + (fpsLabel?.let { " $it" } ?: "") + " \u00b7 $tierName",
                detail = buildString {
                    append("${height}p")
                    if (fpsLabel != null) append(" \u00b7 $fpsLabel")
                    append(" \u00b7 MP4")
                    if (key == recommendedKey) append(" \u00b7 Recommended")
                    if (height == 720 && !highFps) append(" \u00b7 Fast save")
                },
                sizeBytes = totalBytes,
                ext = "mp4",
                recommended = key == recommendedKey,
            )
        }

        fun audioSize(kbps: Int) = if (durationSec > 0L) durationSec * kbps * 1000L / 8L else 0L
        val m4aSize = muxAudioBytes.takeIf { it > 0L } ?: audioSize(128)
        formats += FormatOption(
            "mp3-320", MediaKind.AUDIO, "MP3 \u00b7 320 kbps",
            "Studio audio \u00b7 Recommended", audioSize(320), "mp3", recommended = true,
        )
        formats += FormatOption(
            "mp3-192", MediaKind.AUDIO, "MP3 \u00b7 192 kbps",
            "High quality", audioSize(192), "mp3",
        )
        formats += FormatOption(
            "mp3-128", MediaKind.AUDIO, "MP3 \u00b7 128 kbps",
            "Small file", audioSize(128), "mp3",
        )
        formats += FormatOption(
            "mp3-64", MediaKind.AUDIO, "MP3 \u00b7 64 kbps",
            "Tiny file \u00b7 Data saver", audioSize(64), "mp3",
        )
        formats += FormatOption(
            "m4a", MediaKind.AUDIO, "M4A \u00b7 Original",
            "Apple native \u00b7 AAC", m4aSize, "m4a",
        )
        return formats
    }

    /**
     * Downloads the selected YouTube stream(s) using 3 MB HTTP `Range` chunks
     * and muxes/converts with bundled FFmpeg. Automatically refreshes expired
     * stream URLs once on 403/410.
     */
    @Throws(Exception::class)
    fun download(
        itemId: Long,
        rawUrl: String,
        kind: MediaKind,
        formatId: String,
        dir: File,
        baseName: String,
        wantedHeight: Int,
        isCancelled: () -> Boolean,
        runFfmpeg: (List<String>) -> Unit,
        onProgress: (Float) -> Unit,
    ): File {
        val cleanUrl = cleanSingleVideoUrl(rawUrl)
            ?: throw IllegalArgumentException("Not a single YouTube video URL")

        var plan = synchronized(planCache) {
            planCache[cleanUrl]?.takeIf {
                System.currentTimeMillis() - it.fetchedAtMs < PLAN_TTL_MS
            }
        } ?: extractPlan(cleanUrl)

        return try {
            executePlanDownload(
                plan = plan,
                itemId = itemId,
                kind = kind,
                formatId = formatId,
                dir = dir,
                baseName = baseName,
                wantedHeight = wantedHeight,
                isCancelled = isCancelled,
                runFfmpeg = runFfmpeg,
                onProgress = onProgress,
            )
        } catch (e: StreamHttpException) {
            if (isCancelled() || (e.code != 403 && e.code != 410)) throw e
            // Signed stream URL expired: evict cached plan, re-extract fresh URLs once, and retry.
            synchronized(planCache) { planCache.remove(cleanUrl) }
            cleanupIntermediates(dir, baseName)
            plan = extractPlan(cleanUrl)
            executePlanDownload(
                plan = plan,
                itemId = itemId,
                kind = kind,
                formatId = formatId,
                dir = dir,
                baseName = baseName,
                wantedHeight = wantedHeight,
                isCancelled = isCancelled,
                runFfmpeg = runFfmpeg,
                onProgress = onProgress,
            )
        }
    }

    private fun executePlanDownload(
        plan: FastStreamPlan,
        itemId: Long,
        kind: MediaKind,
        formatId: String,
        dir: File,
        baseName: String,
        wantedHeight: Int,
        isCancelled: () -> Boolean,
        runFfmpeg: (List<String>) -> Unit,
        onProgress: (Float) -> Unit,
    ): File {
        dir.mkdirs()
        if (kind == MediaKind.AUDIO) {
            val wantM4a = formatId == "m4a"
            val audio = (if (wantM4a) plan.bestM4aAudio ?: plan.bestAnyAudio
                         else plan.bestAnyAudio ?: plan.bestM4aAudio)
                ?: throw IOException("No audio stream available")

            val rawAudioFile = File(dir, "$baseName.npa.${audio.ext}")
            val outExt = if (wantM4a) "m4a" else "mp3"
            val outFile = File(dir, "$baseName.$outExt")
            try {
                downloadStreamChunked(
                    itemId = itemId,
                    streamUrl = audio.url,
                    expectedBytes = audio.contentLength,
                    destFile = rawAudioFile,
                    isCancelled = isCancelled,
                ) { pct ->
                    onProgress((pct * 0.86f).coerceIn(0f, 86f))
                }
                if (isCancelled()) throw IOException("Download cancelled.")
                onProgress(90f)
                if (wantM4a) {
                    val args = if (audio.isM4a) {
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", rawAudioFile.absolutePath,
                            "-vn", "-c:a", "copy", "-movflags", "+faststart",
                            outFile.absolutePath,
                        )
                    } else {
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", rawAudioFile.absolutePath,
                            "-vn", "-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart",
                            outFile.absolutePath,
                        )
                    }
                    runFfmpeg(args)
                } else {
                    val kbps = formatId.removePrefix("mp3-")
                        .toIntOrNull()?.takeIf { it in 32..320 } ?: 320
                    runFfmpeg(
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", rawAudioFile.absolutePath,
                            "-vn", "-c:a", "libmp3lame", "-b:a", "${kbps}k",
                            outFile.absolutePath,
                        )
                    )
                }
                if (!outFile.isFile || outFile.length() <= 0L) {
                    throw IOException("FFmpeg audio conversion produced no output")
                }
                onProgress(100f)
                return outFile
            } finally {
                runCatching { rawAudioFile.delete() }
                runCatching { File(rawAudioFile.parentFile, rawAudioFile.name + ".part").delete() }
            }
        }

        // Video download: exact formatId -> best at/below wantedHeight -> best overall.
        val video = pickVideoTrack(plan.videoTracks, formatId, wantedHeight)
            ?: throw IOException("No downloadable video stream found")

        val outFile = File(dir, "$baseName.mp4")

        // Progressive MP4 already has video + audio muxed: single chunked download!
        if (!video.isVideoOnly && video.ext == "mp4") {
            downloadStreamChunked(
                itemId = itemId,
                streamUrl = video.url,
                expectedBytes = video.contentLength,
                destFile = outFile,
                isCancelled = isCancelled,
                onProgress = onProgress,
            )
            if (!outFile.isFile || outFile.length() <= 0L) {
                throw IOException("Progressive download produced empty file")
            }
            onProgress(100f)
            return outFile
        }

        // Adaptive videoOnlyStream (1080p / 2K / 4K / 60fps) or WebM progressive:
        // download video + best matching audio via chunked Range requests, then mux with FFmpeg (-c copy).
        val videoTmp = File(dir, "$baseName.npv.${video.ext}")
        val audio = if (video.isVideoOnly) {
            plan.bestM4aAudio ?: plan.bestAnyAudio
                ?: throw IOException("No audio stream available for muxing")
        } else null
        val audioTmp = audio?.let { File(dir, "$baseName.npa.${it.ext}") }

        val vWeight = if (audio != null) {
            val vLen = video.contentLength.coerceAtLeast(1L)
            val aLen = audio.contentLength.coerceAtLeast(1L)
            (vLen.toFloat() / (vLen + aLen).toFloat() * 94f).coerceIn(70f, 92f)
        } else 94f

        val audioDone = if (audio != null && audioTmp != null) CountDownLatch(1) else null
        var audioThread: Thread? = null
        try {
            // Download audio concurrently while video downloads so large videos (e.g. 700 MB)
            // never pause at ~90% waiting for the audio stream to start afterward.
            val audioPctRef = AtomicLong(0L)
            val videoPctRef = AtomicLong(0L)
            fun emitCombinedProgress() {
                val vp = java.lang.Double.longBitsToDouble(videoPctRef.get()).toFloat()
                val ap = if (audio != null) java.lang.Double.longBitsToDouble(audioPctRef.get()).toFloat() else 100f
                val span = 94f - vWeight
                val combined = (vp / 100f * vWeight) + (ap / 100f * span)
                onProgress(combined.coerceIn(0f, 94f))
            }

            val audioError = AtomicReference<Throwable?>(null)
            audioThread = if (audio != null && audioTmp != null && audioDone != null) {
                Thread({
                    try {
                        downloadStreamChunked(
                            itemId = itemId,
                            streamUrl = audio.url,
                            expectedBytes = audio.contentLength,
                            destFile = audioTmp,
                            isCancelled = isCancelled,
                        ) { pct ->
                            audioPctRef.set(java.lang.Double.doubleToRawLongBits(pct.toDouble()))
                            emitCombinedProgress()
                        }
                    } catch (t: Throwable) {
                        audioError.compareAndSet(null, t)
                    } finally {
                        audioDone.countDown()
                    }
                }, "linkora-audio-$itemId").apply { start() }
            } else null

            downloadStreamChunked(
                itemId = itemId,
                streamUrl = video.url,
                expectedBytes = video.contentLength,
                destFile = videoTmp,
                isCancelled = isCancelled,
            ) { pct ->
                videoPctRef.set(java.lang.Double.doubleToRawLongBits(pct.toDouble()))
                emitCombinedProgress()
            }

            audioDone?.await()
            audioThread?.join(500L)
            audioError.get()?.let { throw it }

            if (isCancelled()) throw IOException("Download cancelled.")
            onProgress(95f)

            // Tip #3: try zero-subprocess Android MediaMuxer first (H.264/AAC MP4);
            // automatically fall back to bundled libffmpeg.so for VP9/AV1/Opus or quirks.
            if (NativeMuxer.muxMp4(videoTmp, audioTmp, outFile, isCancelled) { muxPct ->
                    onProgress((95f + muxPct * 4f).coerceIn(95f, 99f))
                }) {
                onProgress(100f)
                return outFile
            }
            runCatching { outFile.delete() }

            // Local offline playback does not need `-movflags +faststart`, which rewrites
            // the entire MP4 a second time (1.4 GB I/O on a 700 MB file -> ~20s stall at 96%).
            if (audioTmp != null && audio != null) {
                val copyMuxArgs = listOf(
                    "-y", "-hide_banner", "-loglevel", "error",
                    "-i", videoTmp.absolutePath,
                    "-i", audioTmp.absolutePath,
                    "-map", "0:v:0", "-map", "1:a:0",
                    "-c", "copy",
                    outFile.absolutePath,
                )
                try {
                    runFfmpeg(copyMuxArgs)
                } catch (muxErr: Exception) {
                    if (isCancelled()) throw muxErr
                    // Fallback when a non-M4A audio codec rejects lossless MP4 copy:
                    // keep video stream lossless (-c:v copy) and transcode audio to AAC.
                    runCatching { outFile.delete() }
                    runFfmpeg(
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", videoTmp.absolutePath,
                            "-i", audioTmp.absolutePath,
                            "-map", "0:v:0", "-map", "1:a:0",
                            "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
                            outFile.absolutePath,
                        )
                    )
                }
            } else {
                runFfmpeg(
                    listOf(
                        "-y", "-hide_banner", "-loglevel", "error",
                        "-i", videoTmp.absolutePath,
                        "-c", "copy",
                        outFile.absolutePath,
                    )
                )
            }

            if (!outFile.isFile || outFile.length() <= 0L) {
                throw IOException("FFmpeg muxing produced no output")
            }
            onProgress(100f)
            return outFile
        } finally {
            val t = audioThread
            if (t != null && t.isAlive) {
                t.interrupt()
                runCatching { audioDone?.await(2L, java.util.concurrent.TimeUnit.SECONDS) }
            }
            runCatching { videoTmp.delete() }
            runCatching { File(videoTmp.parentFile, videoTmp.name + ".part").delete() }
            if (audioTmp != null) {
                runCatching { audioTmp.delete() }
                runCatching { File(audioTmp.parentFile, audioTmp.name + ".part").delete() }
            }
        }
    }

    internal fun pickVideoTrack(
        tracks: List<FastVideoTrack>,
        formatId: String,
        wantedHeight: Int,
    ): FastVideoTrack? {
        if (tracks.isEmpty()) return null
        if (formatId.isNotEmpty() && formatId != "best") {
            tracks.firstOrNull { it.formatId == formatId }?.let { return it }
        }
        val rank = compareBy<FastVideoTrack> { if (it.ext == "mp4") 1 else 0 }
            .thenBy { if (it.codec.startsWith("avc")) 1 else 0 }
            .thenBy { it.fps }
            .thenBy { it.bitrateBps }
        if (wantedHeight > 0) {
            tracks.filter { it.height == wantedHeight }.maxWithOrNull(rank)?.let { return it }
            tracks.filter { it.height < wantedHeight }
                .maxWithOrNull(compareBy<FastVideoTrack> { it.height }.then(rank))
                ?.let { return it }
        }
        return tracks.maxWithOrNull(compareBy<FastVideoTrack> { it.height }.then(rank))
    }

    /**
     * Shared entry point so [SocialFastExtractor] reuses the exact same parallel
     * segmented Range downloader.
     */
    internal fun downloadDirectStream(
        itemId: Long,
        streamUrl: String,
        expectedBytes: Long,
        destFile: File,
        isCancelled: () -> Boolean,
        headers: Map<String, String> = emptyMap(),
        onProgress: (Float) -> Unit,
    ) = downloadStreamChunked(itemId, streamUrl, expectedBytes, destFile, isCancelled, headers, onProgress)

    /**
     * Pure segment planner (JVM unit-testable): partitions `[startOffset, totalBytes)`
     * into fixed-size `[start, end]` inclusive HTTP `Range` segments.
     */
    internal fun buildByteSegments(
        totalBytes: Long,
        chunkSize: Long = CHUNK_BYTES,
        startOffset: Long = 0L,
    ): List<LongRange> {
        if (totalBytes <= 0L || chunkSize <= 0L || startOffset >= totalBytes) return emptyList()
        val segments = mutableListOf<LongRange>()
        var cursor = startOffset.coerceAtLeast(0L)
        while (cursor < totalBytes) {
            val end = min(cursor + chunkSize - 1L, totalBytes - 1L)
            segments += cursor..end
            cursor = end + 1L
        }
        return segments
    }

    /**
     * Tip #1: Parallel segmented HTTP `Range` downloader (`MAX_PARALLEL_CHUNKS = 4`)
     * backed by positional `FileChannel.write(buffer, position)` — avoids YouTube's
     * single-connection throttle while falling back automatically to sequential streaming
     * if the CDN ignores `Range` (`200 OK`) or omits `Content-Length`.
     */
    private fun downloadStreamChunked(
        itemId: Long,
        streamUrl: String,
        expectedBytes: Long,
        destFile: File,
        isCancelled: () -> Boolean,
        headers: Map<String, String> = emptyMap(),
        onProgress: (Float) -> Unit,
    ) {
        if (destFile.isFile && destFile.length() > 0L &&
            (expectedBytes <= 0L || destFile.length() >= expectedBytes)
        ) {
            onProgress(100f)
            return
        }

        val client = NewPipeDownloader.httpClient()
        val partFile = File(destFile.parentFile, destFile.name + ".part")
        val callsForItem = activeCalls.computeIfAbsent(itemId) {
            Collections.synchronizedSet(HashSet())
        }

        // Always send an initial 1 MB Range probe: omitting Range causes YouTube
        // (googlevideo.com) to throttle small/audio streams down to ~0.2 MB/s.
        val probeEnd = if (expectedBytes > 0L) min(PROBE_BYTES - 1L, expectedBytes - 1L) else PROBE_BYTES - 1L
        var totalBytes = if (expectedBytes > 0L) expectedBytes else -1L
        var isPartial = false
        var useParallel = false
        var firstChunkBytesWritten = 0L

        val probeReq = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
            .apply { headers.forEach { (key, value) -> header(key, value) } }
            .header("Range", "bytes=0-$probeEnd")
            .build()
        val probeCall = client.newCall(probeReq)
        callsForItem.add(probeCall)
        try {
            probeCall.execute().use { resp ->
                val code = resp.code
                if (code != 206 && code != 200) {
                    throw StreamHttpException(code, "Stream HTTP $code")
                }
                val body = resp.body ?: throw IOException("Empty stream body")
                if (code == 206) {
                    isPartial = true
                    parseTotalFromContentRange(resp.header("Content-Range"))
                        ?.takeIf { it > 0L }
                        ?.let { totalBytes = it }
                    val buf = ByteArray(32 * 1024)
                    FileOutputStream(partFile, false).use { out ->
                        val input = body.byteStream()
                        while (true) {
                            if (isCancelled() || Thread.currentThread().isInterrupted) {
                                throw IOException("Download cancelled.")
                            }
                            val n = input.read(buf)
                            if (n == -1) break
                            out.write(buf, 0, n)
                            firstChunkBytesWritten += n
                            if (totalBytes > 0L) {
                                onProgress((firstChunkBytesWritten.toFloat() * 100f / totalBytes.toFloat()).coerceIn(0f, 100f))
                            }
                        }
                        out.flush()
                    }
                    useParallel = totalBytes > PARALLEL_MIN_BYTES && totalBytes > firstChunkBytesWritten
                } else {
                    // Server ignored Range (200 OK): stream sequentially in one pass.
                    val len = body.contentLength()
                    if (len > 0L) totalBytes = len
                    val buf = ByteArray(32 * 1024)
                    FileOutputStream(partFile, false).use { out ->
                        val input = body.byteStream()
                        while (true) {
                            if (isCancelled() || Thread.currentThread().isInterrupted) {
                                throw IOException("Download cancelled.")
                            }
                            val n = input.read(buf)
                            if (n == -1) break
                            out.write(buf, 0, n)
                            firstChunkBytesWritten += n
                            if (totalBytes > 0L) {
                                onProgress((firstChunkBytesWritten.toFloat() * 100f / totalBytes.toFloat()).coerceIn(0f, 100f))
                            }
                        }
                        out.flush()
                    }
                }
            }
        } finally {
            callsForItem.remove(probeCall)
        }

        if (isPartial && !useParallel && totalBytes > firstChunkBytesWritten) {
            // Small/audio stream (<= 8 MB): finish sequentially in 2 MB Range chunks
            // on the keep-alive pool — avoids both thread-pool stalls and YouTube's
            // non-Range/large-Range throttling (~0.2 MB/s).
            val remaining = buildByteSegments(totalBytes, SMALL_CHUNK_BYTES, firstChunkBytesWritten)
            val buf = ByteArray(32 * 1024)
            var doneNow = firstChunkBytesWritten
            FileOutputStream(partFile, true).use { out ->
                for (segment in remaining) {
                    var attempt = 0
                    while (true) {
                        if (isCancelled() || Thread.currentThread().isInterrupted) {
                            throw IOException("Download cancelled.")
                        }
                        val segReq = Request.Builder()
                            .url(streamUrl)
                            .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
                            .apply { headers.forEach { (key, value) -> header(key, value) } }
                            .header("Range", "bytes=${segment.first}-${segment.last}")
                            .build()
                        val segCall = client.newCall(segReq)
                        callsForItem.add(segCall)
                        var segWritten = 0L
                        try {
                            segCall.execute().use { resp ->
                                if (resp.code != 206) {
                                    if (resp.code in 500..599 && attempt < 2) {
                                        throw IOException("Transient CDN error (${resp.code})")
                                    }
                                    throw StreamHttpException(resp.code, "Stream HTTP ${resp.code}")
                                }
                                val body = resp.body ?: throw IOException("Empty stream body")
                                val input = body.byteStream()
                                while (true) {
                                    if (isCancelled() || Thread.currentThread().isInterrupted) {
                                        throw IOException("Download cancelled.")
                                    }
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    out.write(buf, 0, n)
                                    segWritten += n
                                    doneNow += n
                                    onProgress((doneNow.toFloat() * 100f / totalBytes.toFloat()).coerceIn(0f, 100f))
                                }
                            }
                            break
                        } catch (e: StreamHttpException) {
                            throw e
                        } catch (e: IOException) {
                            if (isCancelled() || segWritten > 0L || attempt >= 2) throw e
                            attempt++
                            Thread.sleep(350L * attempt)
                        } finally {
                            callsForItem.remove(segCall)
                        }
                    }
                }
                out.flush()
            }
        } else if (useParallel && totalBytes > firstChunkBytesWritten) {
            val remaining = buildByteSegments(totalBytes, CHUNK_BYTES, firstChunkBytesWritten)
            val workers = min(MAX_PARALLEL_CHUNKS, remaining.size)
            val writtenCounter = AtomicLong(firstChunkBytesWritten)
            val firstError = AtomicReference<Throwable?>(null)
            val raf = RandomAccessFile(partFile, "rw")
            raf.setLength(totalBytes)
            val channel = raf.channel
            val pool = Executors.newFixedThreadPool(workers)
            val latch = CountDownLatch(remaining.size)

            try {
                for (segment in remaining) {
                    pool.execute {
                        try {
                            if (isCancelled() || firstError.get() != null) return@execute
                            val segBuf = ByteArray(32 * 1024)
                            var attempt = 0
                            while (true) {
                                if (isCancelled() || firstError.get() != null) return@execute
                                val req = Request.Builder()
                                    .url(streamUrl)
                                    .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
                                    .apply { headers.forEach { (key, value) -> header(key, value) } }
                                    .header("Range", "bytes=${segment.first}-${segment.last}")
                                    .build()
                                val call = client.newCall(req)
                                callsForItem.add(call)
                                try {
                                    call.execute().use { resp ->
                                        if (resp.code != 206) {
                                            if (resp.code in 500..599 && attempt < 2) {
                                                throw IOException("Transient CDN error (${resp.code})")
                                            }
                                            throw StreamHttpException(resp.code, "Segment HTTP ${resp.code}")
                                        }
                                        val body = resp.body ?: throw IOException("Empty segment body")
                                        val input = body.byteStream()
                                        var pos = segment.first
                                        while (pos <= segment.last) {
                                            if (isCancelled() || firstError.get() != null) {
                                                throw IOException("Download cancelled.")
                                            }
                                            val n = input.read(segBuf)
                                            if (n == -1) break
                                            val bb = ByteBuffer.wrap(segBuf, 0, n)
                                            while (bb.hasRemaining()) {
                                                pos += channel.write(bb, pos)
                                            }
                                            val doneNow = writtenCounter.addAndGet(n.toLong())
                                            onProgress((doneNow.toFloat() * 100f / totalBytes.toFloat()).coerceIn(0f, 100f))
                                        }
                                    }
                                    break
                                } catch (e: StreamHttpException) {
                                    throw e
                                } catch (e: IOException) {
                                    if (isCancelled() || firstError.get() != null || attempt >= 2) throw e
                                    attempt++
                                    Thread.sleep(350L * attempt)
                                } finally {
                                    callsForItem.remove(call)
                                }
                            }
                        } catch (t: Throwable) {
                            firstError.compareAndSet(null, t)
                        } finally {
                            latch.countDown()
                        }
                    }
                }
                latch.await()
            } finally {
                pool.shutdownNow()
                runCatching { channel.close() }
                runCatching { raf.close() }
            }

            firstError.get()?.let { err ->
                runCatching { partFile.delete() }
                throw err
            }
        }

        if (isCancelled()) throw IOException("Download cancelled.")
        if (!partFile.isFile || partFile.length() <= 0L) {
            throw IOException("Downloaded stream is empty")
        }
        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
        onProgress(100f)
    }

    internal fun parseTotalFromContentRange(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val totalPart = contentRange.substringAfter('/', "").trim()
        if (totalPart.isEmpty() || totalPart == "*") return null
        return totalPart.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun cleanupIntermediates(dir: File, baseName: String) {
        dir.listFiles()
            ?.filter { it.name.startsWith("$baseName.npv.") || it.name.startsWith("$baseName.npa.") }
            ?.forEach { runCatching { it.delete() } }
    }
}
