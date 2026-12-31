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
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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

    // Resolve cache: repeat paste of the same link is instant.
    // 30 min TTL; download reuses the raw info JSON below.
    private data class Cached(val at: Long, val result: ResolveResult)
    private val cache = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Cached>) = size > 32
    }
    private fun cacheKey(url: String) = normalizeUrl(url)

    /**
     * Canonical form: youtu.be/<id>?si=... and watch?v=<id>&si=...
     * become plain watch?v=<id> (tracking params stripped). Other
     * platforms: trim only.
     */
    fun normalizeUrl(raw: String): String {
        val url = raw.trim()
        val ytId = Regex(
            """(?i)(?:youtu\.be/|youtube\.com/(?:watch\?(?:[^#]*&)?v=|shorts/|embed/|live/|v/))([A-Za-z0-9_-]{6,20})"""
        ).find(url)?.groupValues?.getOrNull(1)
        if (ytId != null && "list=" !in url) {
            return "https://www.youtube.com/watch?v=$ytId"
        }
        return url.substringBefore("&si=").substringBefore("?si=")
    }

    // Raw info JSON from resolve, reused at download time via
    // --load-info-json so yt-dlp does NOT re-extract the page (that
    // second full extraction was the 10-15 s "download starts late"
    // delay). Stream URLs inside expire after a few hours; 90 min TTL
    // is safe, and even if a stream dies early yt-dlp's
    // download_with_info_file falls back to re-extracting webpage_url
    // with the same format selector (verified in yt-dlp source).
    private data class CachedInfo(val at: Long, val json: String)
    private val infoCache = object : LinkedHashMap<String, CachedInfo>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, CachedInfo>) = size > 16
    }
    private fun freshInfo(url: String): String? = synchronized(infoCache) {
        infoCache[cacheKey(url)]?.takeIf {
            System.currentTimeMillis() - it.at < 90 * 60 * 1000
        }?.json
    }

    data class QuickPreview(val title: String, val author: String, val thumbnailUrl: String?)

    /**
     * ~200-500 ms title/thumbnail via YouTube oEmbed, shown while the
     * full yt-dlp resolve (formats) runs. Null for non-YouTube/failure.
     */
    fun quickPreview(url: String): QuickPreview? {
        if (Platform.fromUrl(url) != Platform.YOUTUBE) return null
        return runCatching {
            val encoded = URLEncoder.encode(url, "UTF-8")
            val conn = URL("https://www.youtube.com/oembed?url=$encoded&format=json")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 4000; conn.readTimeout = 4000
            conn.setRequestProperty("User-Agent", "Linkora")
            if (conn.responseCode != 200) return null
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            QuickPreview(
                title = j.optString("title"),
                author = j.optString("author_name"),
                thumbnailUrl = j.optString("thumbnail_url").ifBlank { null }
                    ?: youtubeThumbnailUrl(url),
            )
        }.getOrNull()
    }

    /**
     * Self-heal for the extracted engine payload.
     *
     * youtubedl-android unzips libpython.zip.so / libffmpeg.zip.so into
     * noBackupFilesDir/youtubedl-android/packages/{python,ffmpeg} once,
     * then trusts a SharedPreferences flag ("pythonLibVersion" = zip
     * length) forever. If that extraction is ever partial or missing
     * (app killed mid-unzip, storage full, backup/restore bringing the
     * prefs back without the no-backup files), init() skips re-extract
     * and every fetch dies with:
     *   CANNOT LINK EXECUTABLE libpython.so:
     *   library "libandroid-support.so" not found
     * (libandroid-support.so lives inside the zip payload, not in the
     * APK's lib/ folder - verified in the v1.3.3 APK.) Detect the
     * broken payload BEFORE the library singleton initialises, wipe
     * it and clear its version flag so init() extracts it fresh.
     */
    private fun healExtractedPackages(context: Context) {
        runCatching {
            val packages = File(
                context.noBackupFilesDir, "youtubedl-android/packages"
            )
            val prefs = context.getSharedPreferences(
                "youtubedl-android", Context.MODE_PRIVATE
            )
            // Python sentinel is verified inside libpython.zip.so.
            // A missing dir with the version flag still set is the
            // broken state too: clear the flag so init() re-extracts.
            val pythonDir = File(packages, "python")
            val pythonLib = File(packages, "python/usr/lib/libandroid-support.so")
            if (!pythonDir.exists() || pythonLib.length() < 1000L) {
                pythonDir.deleteRecursively()
                prefs.edit().remove("pythonLibVersion").apply()
            }
            // FFmpeg: do NOT guess a sentinel filename. The earlier
            // libass.so guess could be absent from a healthy payload,
            // so heal wiped a working ffmpeg on every launch; if the
            // flag then survived, init() skipped re-extraction and
            // every video+audio merge failed at the end of download
            // (item -> Failed, unplayable). Only heal when the payload
            // is provably absent: dir missing or containing no files.
            // Partial payloads are caught at download time instead
            // (ffmpeg error -> resetEngineForNextLaunch).
            val ffmpegDir = File(packages, "ffmpeg")
            val ffmpegEmpty = ffmpegDir.exists() &&
                ffmpegDir.walkTopDown().none { it.isFile && it.length() > 0L }
            if (!ffmpegDir.exists() || ffmpegEmpty) {
                ffmpegDir.deleteRecursively()
                prefs.edit().remove("ffmpegLibVersion").apply()
            }
        }
    }

    /**
     * A link error at exec time means the payload broke after init;
     * the library singleton will not re-extract in this process, so
     * reset everything and let the next launch heal via
     * [healExtractedPackages].
     */
    private fun resetEngineForNextLaunch(context: Context) {
        runCatching {
            File(context.noBackupFilesDir, "youtubedl-android/packages")
                .deleteRecursively()
            context.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)
                .edit().clear().apply()
        }
    }

    private fun isLinkError(message: String?): Boolean {
        val lower = message.orEmpty().lowercase()
        return "cannot link executable" in lower ||
            "libandroid-support" in lower ||
            "library \"" in lower && "not found" in lower
    }

    /** Lazy, thread-safe init. Call off the main thread. */
    fun ensureInit(context: Context): Boolean {
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            healExtractedPackages(context.applicationContext)
            return try {
                FFmpeg.getInstance().init(context.applicationContext)
                YoutubeDL.getInstance().init(context.applicationContext)
                ready = true
                initError = null
                true
            } catch (e: Throwable) {
                initError = e.message ?: "engine init failed"
                false
            }
        }
    }

    fun processId(itemId: Long) = "linkora-$itemId"

    /**
     * Warm the Python/yt-dlp runtime at app start (import + filesystem
     * caches) so the first paste does not pay cold-start on top of
     * extraction. No network: --version only. Call off main thread.
     */
    fun preWarm(context: Context) {
        if (!ensureInit(context)) return
        runCatching {
            val req = YoutubeDLRequest(emptyList<String>()).apply {
                addOption("--ignore-config")
                addOption("--version")
            }
            YoutubeDL.getInstance().execute(req)
        }
    }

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

    /** Carries yt-dlp's raw stderr so retry logic can classify it. */
    class EngineFailure(val raw: String, message: String) : IOException(message)

    private fun execJson(context: Context, request: YoutubeDLRequest): JSONObject {
        if (!ensureInit(context)) {
            throw IOException("Download engine could not start on this phone. ${initError ?: ""}")
        }
        val response = try {
            YoutubeDL.getInstance().execute(request)
        } catch (e: Exception) {
            if (isLinkError(e.message)) {
                resetEngineForNextLaunch(context.applicationContext)
                throw EngineFailure(
                    e.message.orEmpty(),
                    "The download engine files were damaged and have been " +
                        "reset. Close Linkora completely and open it again."
                )
            }
            throw EngineFailure(e.message.orEmpty(), cleanError(e.message))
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
            "not a bot" in lower || "confirm you" in lower ->
                "The platform is blocking automated access right now (bot check). Try again in a few minutes."
            "http error 403" in lower || "403: forbidden" in lower ->
                "The platform refused the request (403). Try again in a few minutes."
            "http error 429" in lower || "too many requests" in lower ->
                "Too many requests right now. Wait a minute and try again."
            "private video" in lower || "this video is private" in lower ->
                "This video is private."
            "sign in" in lower || "login required" in lower || "cookies" in lower ->
                "This content needs a login on the platform, so it cannot be downloaded."
            "age" in lower && ("restrict" in lower || "confirm" in lower) ->
                "This video is age-restricted on the platform."
            "video unavailable" in lower || "has been removed" in lower ||
                "account associated" in lower || "no longer available" in lower ->
                "This video is unavailable or was removed."
            "requested format is not available" in lower ->
                "No downloadable format was found for this video. Try again."
            "unable to extract" in lower || "player response" in lower ->
                "The platform changed something and extraction failed. Try again shortly."
            "timed out" in lower || "timeout" in lower || "network" in lower ->
                "Network problem. Check your connection and try again."
            "cannot link executable" in lower || "libandroid-support" in lower ->
                "The download engine files were damaged. Close Linkora " +
                    "completely and open it again."
            "ffmpeg" in lower ->
                "Merging video and audio failed on this phone. Try again; if it repeats, close Linkora completely and reopen it."
            "unsupported url" in lower -> "This link is not supported."
            else -> m.lineSequence().lastOrNull { it.isNotBlank() }
                ?.take(220) ?: "Download failed. Try again."
        }
    }

    fun resolve(context: Context, url: String): ResolveResult {
        synchronized(cache) {
            cache[cacheKey(url)]?.let {
                if (System.currentTimeMillis() - it.at < 30 * 60 * 1000) return it.result
            }
        }
        val result = resolveUncached(context, url)
        if (result !is ResolveResult.Error) {
            synchronized(cache) { cache[cacheKey(url)] = Cached(System.currentTimeMillis(), result) }
        }
        return result
    }

    private fun resolveUncached(context: Context, rawUrl: String): ResolveResult {
        val url = normalizeUrl(rawUrl)
        val platform = Platform.fromUrl(url)
        val playlistLike = "list=" in url || "/playlist" in url ||
            "facebook.com/watch" in url && "v=" !in url
        fun buildRequest(client: String?) = YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--no-check-formats")
            // Some fallback clients return formats yt-dlp's default
            // selector rejects; we only need the format list here.
            addOption("--ignore-no-formats-error")
            addOption("--socket-timeout", "10")
            addOption("--retries", "1")
            addOption("--extractor-retries", "1")
            addOption("--no-write-subs")
            addOption("--no-write-auto-subs")
            addOption("--no-write-comments")
            if (client != null) {
                addOption("--extractor-args", "youtube:player_client=$client")
            }
            if (playlistLike) {
                addOption("--flat-playlist")
                addOption("--playlist-end", "50")
            } else addOption("--no-playlist")
        }
        // Default client first (full format list). On bot-check / 403 /
        // "unavailable" style failures YouTube often serves another
        // client fine, so retry those before giving up. Fallback
        // clients may list fewer formats - still far better than an
        // error for a video that plainly exists.
        val clients: List<String?> = if (platform == Platform.YOUTUBE && !playlistLike) {
            listOf(null, "android_vr", "web_safari", "tv")
        } else listOf(null)
        var json: JSONObject? = null
        var lastError: IOException? = null
        for (client in clients) {
            try {
                json = execJson(context, buildRequest(client))
                break
            } catch (e: IOException) {
                lastError = e
                val raw = (e as? EngineFailure)?.raw?.lowercase().orEmpty()
                val retryable = listOf(
                    "unavailable", "not a bot", "403", "429", "sign in",
                    "unable to extract", "player response", "format is not available",
                ).any { it in raw }
                if (!retryable) break
            }
        }
        if (json == null) {
            val e = lastError ?: IOException("Could not read this link.")
            val msg = e.message.orEmpty()
            val kind = if ("private" in msg.lowercase() ||
                "login" in msg.lowercase() ||
                "age-restricted" in msg.lowercase()
            ) ResolveResult.Kind.PRIVATE else ResolveResult.Kind.UNKNOWN
            return ResolveResult.Error(kind, msg.ifBlank { "Could not read this link." })
        }
        if (json.optString("_type") == "playlist" || json.has("entries")) {
            val items = mutableListOf<PlaylistItem>()
            val entries = json.optJSONArray("entries")
            if (entries != null) for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                val itemUrl = e.optString("url").ifEmpty { e.optString("webpage_url") }
                if (itemUrl.isEmpty()) continue
                items += PlaylistItem(
                    title = e.optString("title", "Untitled"),
                    url = itemUrl,
                    durationSec = e.optDouble("duration", 0.0).toLong(),
                    thumbnailUrl = thumbOf(e) ?: youtubeThumbnailUrl(itemUrl),
                    uploader = e.optString("uploader").ifEmpty { e.optString("channel") },
                )
                if (items.size >= 50) break
            }
            if (items.isNotEmpty()) {
                return ResolveResult.Playlist(
                    PlaylistInfo(
                        title = json.optString("title", "Playlist"),
                        uploader = json.optString("uploader"),
                        platform = platform,
                        items = items,
                    )
                )
            }
        }
        synchronized(infoCache) {
            infoCache[cacheKey(url)] = CachedInfo(System.currentTimeMillis(), json.toString())
        }
        return ResolveResult.Ok(parseMedia(url, platform, json))
    }

    private fun thumbOf(json: JSONObject): String? {
        json.optString("thumbnail").ifBlank { null }?.let { return it }
        val thumbs = json.optJSONArray("thumbnails") ?: return null
        var best: String? = null
        for (i in 0 until thumbs.length()) {
            val t = thumbs.optJSONObject(i) ?: continue
            val u = t.optString("url")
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
            val id = f.optString("format_id")
            if (id.isEmpty()) continue
            val size = f.optLong("filesize", 0).takeIf { it > 0 }
                ?: f.optLong("filesize_approx", 0)
            raws += Raw(
                id = id,
                ext = f.optString("ext", "mp4"),
                height = f.optInt("height", 0),
                fps = f.optDouble("fps", 0.0),
                vcodec = f.optString("vcodec", "none"),
                acodec = f.optString("acodec", "none"),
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
        // Audio: MP3 extraction via FFmpeg at fixed bitrates (SnapTube-style).
        fun mp3Size(kbps: Int) = if (duration > 0) duration * kbps * 1000 / 8 else 0L
        formats += FormatOption("mp3-320", MediaKind.AUDIO, "MP3 · 320 kbps",
            "Studio audio · Recommended", mp3Size(320), "mp3", recommended = true)
        formats += FormatOption("mp3-128", MediaKind.AUDIO, "MP3 · 128 kbps",
            "Small file", mp3Size(128), "mp3")

        return ResolvedMedia(
            url = url,
            platform = platform,
            title = json.optString("title", "Untitled"),
            author = json.optString("uploader").ifEmpty { json.optString("channel") }
                .ifEmpty { platform.label },
            durationSec = duration,
            thumbnailUrl = thumbOf(json) ?: youtubeThumbnailUrl(url),
            formats = formats,
        )
    }

    fun search(context: Context, query: String, limit: Int): List<SearchItem> {
        val request = YoutubeDLRequest("ytsearch${limit.coerceIn(1, 20)}:${query.trim()}").apply {
            addOption("--dump-single-json")
            addOption("--ignore-config")
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--socket-timeout", "10")
            addOption("--retries", "1")
        }
        val json = execJson(context, request)
        val items = mutableListOf<SearchItem>()
        val entries = json.optJSONArray("entries") ?: return items
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val id = e.optString("id")
            val itemUrl = e.optString("url").ifEmpty {
                if (id.isNotEmpty()) "https://www.youtube.com/watch?v=$id" else ""
            }
            if (itemUrl.isEmpty()) continue
            items += SearchItem(
                title = e.optString("title", "Untitled"),
                url = itemUrl,
                durationSec = e.optDouble("duration", 0.0).toLong(),
                thumbnailUrl = thumbOf(e) ?: youtubeThumbnailUrl(itemUrl),
                uploader = e.optString("uploader").ifEmpty { e.optString("channel") },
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
        // Reuse the resolve step's info JSON: no second extraction,
        // bytes start flowing as soon as Python boots (~1-2 s) instead
        // of after a full re-extract (10-15 s). URL is ignored by
        // yt-dlp when --load-info-json is present; on a dead stream it
        // falls back to webpage_url itself. Cache miss (app restarted,
        // playlist item, resume after process death) -> normal URL
        // extraction, .part still continues via --continue.
        val infoJson = freshInfo(url)
        val infoFile = infoJson?.let {
            runCatching {
                File(context.cacheDir, "linkora-info-$itemId.json")
                    .apply { writeText(it) }
            }.getOrNull()
        }
        val request = (if (infoFile != null) YoutubeDLRequest(emptyList<String>())
            else YoutubeDLRequest(url)).apply {
            if (infoFile != null) addOption("--load-info-json", infoFile.absolutePath)
            addOption("--no-playlist")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--newline")
            addOption("--continue")
            // Parallel fragments for DASH/HLS sources; chunked HTTP
            // avoids YouTube's single-connection throttling.
            addOption("--concurrent-fragments", "4")
            addOption("--http-chunk-size", "10485760")
            // Never hang forever on a dead socket: fail/retry instead
            // of a download stuck at one percent indefinitely.
            addOption("--socket-timeout", "30")
            addOption("--retries", "10")
            addOption("--fragment-retries", "10")
            addOption("--retry-sleep", "2")
            addOption("-o", File(dir, "$baseName.%(ext)s").absolutePath)
            if (kind == MediaKind.AUDIO) {
                val kbps = if (formatId == "mp3-128") "128" else "320"
                addOption("-f", "bestaudio/best")
                addOption("--extract-audio")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "${kbps}K")
            } else {
                val selector = when {
                    formatId.isEmpty() || formatId == "best" ->
                        "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                    else ->
                        // No /best fallback: silently downloading a
                        // different (1080p) format than the user picked
                        // is worse than a clear error.
                        "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio/$formatId"
                }
                addOption("-f", selector)
                addOption("--merge-output-format", "mp4")
            }
        }
        try {
            YoutubeDL.getInstance().execute(request, processId(itemId)) { progress, _, _ ->
                onProgress(progress.coerceIn(0f, 100f))
            }
        } catch (e: Exception) {
            val lower = e.message.orEmpty().lowercase()
            if (isLinkError(e.message) || "ffmpeg" in lower ||
                "postprocessing" in lower || "conversion failed" in lower
            ) {
                // Merge/convert step died: ffmpeg payload is broken.
                // Reset everything so next launch extracts it fresh
                // instead of failing every download at 100%.
                resetEngineForNextLaunch(context.applicationContext)
                throw IOException(
                    "Merging video and audio failed; the engine has been " +
                        "reset. Close Linkora completely, reopen it, and retry."
                )
            }
            throw IOException(cleanError(e.message))
        } finally {
            infoFile?.delete()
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
