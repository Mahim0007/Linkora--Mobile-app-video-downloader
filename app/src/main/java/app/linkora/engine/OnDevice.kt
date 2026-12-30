package app.linkora.engine

import android.content.Context
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.net.PlaylistInfo
import app.linkora.net.PlaylistItem
import app.linkora.net.ResolveResult
import app.linkora.net.SearchItem
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * SnapTube-style on-device engine: bundled yt-dlp (Python) + FFmpeg via
 * youtubedl-android. No server needed — resolve and download happen on
 * the phone for YouTube, Facebook, Instagram, X and Reddit.
 *
 * Limits (honest): private / login-required / age-locked content fails
 * with a clear error; platforms change often, so yt-dlp is updated
 * in-app weekly (see [updateIfStale]). Pause destroys the yt-dlp
 * process; its .part file stays and resume continues it (--continue).
 */
object OnDevice {
    @Volatile private var ready = false
    @Volatile private var initError: String? = null
    private val lock = Any()

    /** Lazy, thread-safe init. Call off the main thread. */
    fun ensureInit(context: Context): Boolean {
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            return try {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
                ready = true
                initError = null
                true
            } catch (e: Throwable) {
                initError = "${e.javaClass.simpleName}: ${e.message ?: "engine init failed"}"
                false
            }
        }
    }

    fun processId(itemId: Long) = "linkora-$itemId"

    fun cancel(itemId: Long) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId(itemId)) }
    }

    /** Weekly in-app yt-dlp update so platform changes don't break downloads. */
    fun updateIfStale(context: Context) {
        val prefs = context.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE)
        val last = prefs.getLong("ytdlp_updated_at", 0L)
        if (System.currentTimeMillis() - last < 7L * 24 * 3600 * 1000) return
        if (!ensureInit(context)) return
        runCatching {
            YoutubeDL.getInstance()
                .updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            prefs.edit().putLong("ytdlp_updated_at", System.currentTimeMillis()).apply()
        }
    }

    private fun JSONObject.str(key: String, fallback: String = ""): String =
        if (isNull(key)) fallback else optString(key, fallback)

    private fun execJson(context: Context, request: YoutubeDLRequest): JSONObject {
        if (!ensureInit(context)) {
            throw IOException("Download engine could not start on this phone. ${initError ?: ""}")
        }
        val response = try {
            YoutubeDL.getInstance().execute(request)
        } catch (e: Throwable) {
            throw IOException(cleanError(e.message ?: e.javaClass.simpleName))
        }
        val out = response.out?.trim().orEmpty()
        val start = out.indexOf('{')
        if (start < 0) throw IOException("Could not read this link. It may be private or removed.")
        return JSONObject(out.substring(start))
    }

    private fun cleanError(message: String?): String {
        val m = message.orEmpty()
        val lower = m.lowercase()
        return when {
            "private" in lower -> "This video is private."
            "sign in" in lower || "login" in lower || "cookies" in lower ->
                "This content needs a login on the platform, so it cannot be downloaded."
            "age" in lower -> "This video is age-restricted on the platform."
            "unavailable" in lower || "removed" in lower || "not found" in lower ->
                "This video is unavailable or was removed."
            "unsupported url" in lower -> "This link is not supported."
            else -> m.lineSequence().lastOrNull { it.isNotBlank() }
                ?.take(220) ?: "Download failed. Try again."
        }
    }

    fun resolve(context: Context, url: String): ResolveResult {
        val platform = Platform.fromUrl(url)
        // A single YouTube watch URL carrying list= (e.g. from a Mix) stays a
        // single video; bare playlist URLs or /playlist paths are playlists.
        val playlistLike = "/playlist" in url ||
            ("list=" in url && "v=" !in url) ||
            ("facebook.com/watch" in url && "v=" !in url)
        val request = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-warnings")
            if (playlistLike) addOption("--flat-playlist") else addOption("--no-playlist")
        }
        val json = try {
            execJson(context, request)
        } catch (e: IOException) {
            val kind = if ("private" in e.message.orEmpty().lowercase() ||
                "login" in e.message.orEmpty().lowercase() ||
                "age" in e.message.orEmpty().lowercase()
            ) ResolveResult.Kind.PRIVATE else ResolveResult.Kind.UNKNOWN
            return ResolveResult.Error(kind, e.message ?: "Could not read this link.")
        }
        if (json.str("_type") == "playlist" || json.has("entries")) {
            val items = mutableListOf<PlaylistItem>()
            val entries = json.optJSONArray("entries")
            if (entries != null) for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                val rawUrl = e.str("webpage_url").ifEmpty { e.str("url") }
                val id = e.str("id")
                val itemUrl = when {
                    rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
                    platform == Platform.YOUTUBE && id.isNotEmpty() ->
                        "https://www.youtube.com/watch?v=$id"
                    platform == Platform.YOUTUBE && rawUrl.isNotEmpty() ->
                        "https://www.youtube.com/watch?v=$rawUrl"
                    else -> rawUrl
                }
                if (itemUrl.isEmpty()) continue
                items += PlaylistItem(
                    title = e.str("title", "Untitled").ifEmpty { "Untitled" },
                    url = itemUrl,
                    durationSec = e.optDouble("duration", 0.0).toLong(),
                    thumbnailUrl = thumbOf(e) ?: youtubeThumbnailUrl(itemUrl),
                    uploader = e.str("uploader").ifEmpty { e.str("channel") },
                )
                if (items.size >= 50) break
            }
            if (items.isNotEmpty()) {
                return ResolveResult.Playlist(
                    PlaylistInfo(
                        title = json.str("title", "Playlist").ifEmpty { "Playlist" },
                        uploader = json.str("uploader").ifEmpty { json.str("channel") },
                        platform = platform,
                        items = items,
                    )
                )
            }
        }
        return ResolveResult.Ok(parseMedia(url, platform, json))
    }

    private fun thumbOf(json: JSONObject): String? {
        json.str("thumbnail").ifBlank { null }?.let { return it }
        val thumbs = json.optJSONArray("thumbnails") ?: return null
        var best: String? = null
        for (i in 0 until thumbs.length()) {
            val t = thumbs.optJSONObject(i) ?: continue
            val u = t.str("url")
            if (u.isNotEmpty()) best = u
        }
        return best
    }

    private fun parseMedia(url: String, platform: Platform, json: JSONObject): ResolvedMedia {
        val duration = json.optDouble("duration", 0.0).toLong()
        val formats = mutableListOf<FormatOption>()
        val raw = json.optJSONArray("formats")

        data class Raw(
            val id: String, val ext: String, val height: Int, val fps: Double,
            val vcodec: String, val acodec: String, val size: Long, val abr: Double,
        )
        val raws = mutableListOf<Raw>()
        if (raw != null) for (i in 0 until raw.length()) {
            val f = raw.optJSONObject(i) ?: continue
            val id = f.str("format_id")
            if (id.isEmpty()) continue
            val size = f.optLong("filesize", 0).takeIf { it > 0 }
                ?: f.optLong("filesize_approx", 0)
            raws += Raw(
                id = id,
                ext = f.str("ext", "mp4").ifEmpty { "mp4" },
                height = f.optInt("height", 0),
                fps = f.optDouble("fps", 0.0),
                vcodec = f.str("vcodec", "none").ifEmpty { "none" },
                acodec = f.str("acodec", "none").ifEmpty { "none" },
                size = size,
                abr = f.optDouble("abr", 0.0),
            )
        }
        val bestAudioSize = raws.filter { it.vcodec == "none" && it.acodec != "none" }
            .maxOfOrNull { it.size } ?: 0L

        // One video option per height: prefer mp4/avc for phone playback.
        val byHeight = raws.filter { it.vcodec != "none" && it.height > 0 }
            .groupBy { it.height }
        val heights = byHeight.keys.sortedDescending()
        for (height in heights) {
            val candidates = byHeight[height].orEmpty()
            val pick = candidates.maxWithOrNull(
                compareBy<Raw> { if (it.ext == "mp4") 1 else 0 }
                    .thenBy { if (it.vcodec.startsWith("avc")) 1 else 0 }
                    .thenBy { it.fps }
                    .thenBy { it.size }
            ) ?: continue
            val needsAudio = pick.acodec == "none"
            val total = pick.size + if (needsAudio) bestAudioSize else 0
            val label = when {
                height >= 2160 -> "4K Ultra HD"
                height >= 1440 -> "2K QHD"
                height >= 1080 -> "Full HD"
                height >= 720 -> "Standard HD"
                height >= 480 -> "SD"
                else -> "Data saver"
            }
            formats += FormatOption(
                formatId = pick.id,
                kind = MediaKind.VIDEO,
                label = label,
                detail = buildString {
                    append("${height}p")
                    if (pick.fps >= 50) append(" · ${pick.fps.toInt()}fps")
                    if (height == 1080 || (height < 1080 && heights.firstOrNull() == height)) {
                        append(" · Recommended")
                    }
                },
                sizeBytes = total,
                ext = "mp4",
                recommended = height == 1080 || (height < 1080 && heights.firstOrNull() == height),
            )
        }
        if (formats.none { it.kind == MediaKind.VIDEO }) {
            // Single-format sources (many FB/IG/X/Reddit posts).
            formats += FormatOption(
                formatId = "best", kind = MediaKind.VIDEO, label = "Best quality",
                detail = "Original · Recommended", sizeBytes = 0, ext = "mp4",
                recommended = true,
            )
        }
        // Audio: MP3 extraction via FFmpeg + native M4A option.
        fun mp3Size(kbps: Int) = if (duration > 0) duration * kbps * 1000 / 8 else 0L
        formats += FormatOption("mp3-320", MediaKind.AUDIO, "MP3 · 320 kbps",
            "Studio audio · Recommended", mp3Size(320), "mp3", recommended = true)
        formats += FormatOption("m4a-best", MediaKind.AUDIO, "M4A · Original audio",
            "Native audio", bestAudioSize, "m4a")
        formats += FormatOption("mp3-128", MediaKind.AUDIO, "MP3 · 128 kbps",
            "Small file", mp3Size(128), "mp3")

        return ResolvedMedia(
            url = url,
            platform = platform,
            title = json.str("title", "Untitled").ifEmpty { "Untitled" },
            author = json.str("uploader").ifEmpty { json.str("channel") }
                .ifEmpty { platform.label },
            durationSec = duration,
            thumbnailUrl = thumbOf(json) ?: youtubeThumbnailUrl(url),
            formats = formats,
        )
    }

    fun search(context: Context, query: String, limit: Int): List<SearchItem> {
        val request = YoutubeDLRequest("ytsearch${limit.coerceIn(1, 20)}:${query.trim()}").apply {
            addOption("--dump-single-json")
            addOption("--flat-playlist")
            addOption("--no-warnings")
        }
        val json = execJson(context, request)
        val items = mutableListOf<SearchItem>()
        val entries = json.optJSONArray("entries") ?: return items
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val id = e.str("id")
            val rawUrl = e.str("webpage_url").ifEmpty { e.str("url") }
            val itemUrl = when {
                rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
                id.isNotEmpty() -> "https://www.youtube.com/watch?v=$id"
                rawUrl.isNotEmpty() -> "https://www.youtube.com/watch?v=$rawUrl"
                else -> ""
            }
            if (itemUrl.isEmpty()) continue
            items += SearchItem(
                title = e.str("title", "Untitled").ifEmpty { "Untitled" },
                url = itemUrl,
                durationSec = e.optDouble("duration", 0.0).toLong(),
                thumbnailUrl = thumbOf(e) ?: youtubeThumbnailUrl(itemUrl),
                uploader = e.str("uploader").ifEmpty { e.str("channel") },
            )
        }
        return items
    }

    /**
     * Download [url] into [dir] as `<baseName>.<ext>` and return the file.
     * [onProgress] receives 0..100 percent. Blocking: call on IO thread.
     * Cancel/pause via [cancel] (destroys the yt-dlp process).
     */
    fun download(
        context: Context,
        itemId: Long,
        url: String,
        kind: MediaKind,
        formatId: String,
        dir: File,
        baseName: String,
        onProgress: (Float) -> Unit,
    ): File {
        if (!ensureInit(context)) {
            throw IOException("Download engine could not start on this phone. ${initError ?: ""}")
        }
        dir.mkdirs()
        val request = YoutubeDLRequest(url).apply {
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--newline")
            addOption("--continue")
            addOption("-o", File(dir, "$baseName.%(ext)s").absolutePath)
            if (kind == MediaKind.AUDIO) {
                if (formatId == "m4a-best" || formatId == "audio-m4a-best") {
                    addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                } else {
                    val kbps = if (formatId == "mp3-128" || formatId == "audio-mp3-128") "128" else "320"
                    addOption("-f", "bestaudio/best")
                    addOption("--extract-audio")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "${kbps}K")
                }
            } else {
                val selector = when {
                    formatId.isEmpty() || formatId == "best" ->
                        "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                    else ->
                        "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio/$formatId/best"
                }
                addOption("-f", selector)
                addOption("--merge-output-format", "mp4")
            }
        }
        try {
            YoutubeDL.getInstance().execute(request, processId(itemId)) { progress, _, _ ->
                onProgress(progress.coerceIn(0f, 100f))
            }
        } catch (e: Throwable) {
            throw IOException(cleanError(e.message ?: e.javaClass.simpleName))
        }
        val produced = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("$baseName.") &&
                !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
        if (produced == null || produced.length() == 0L) {
            throw IOException("Download finished but no file was produced. Try again.")
        }
        return produced
    }
}
