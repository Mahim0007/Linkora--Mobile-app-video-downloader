package app.linkora.engine

import android.content.Context
import android.util.Log
import app.linkora.BuildConfig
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
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/**
 * SnapTube-style on-device engine: bundled yt-dlp (Python) + FFmpeg via
 * youtubedl-android. No server needed — resolve and download happen on
 * the phone for YouTube, Facebook, Instagram, X and Reddit.
 *
 * Limits (honest): private / login-required / age-locked content fails
 * with a clear error; platforms change often, so yt-dlp is updated
 * in-app daily (see [updateIfStale]). Pause destroys the yt-dlp
 * process; its .part file stays and resume continues it (--continue).
 */
object OnDevice {
    @Volatile private var ready = false
    @Volatile private var ffmpegReady = false
    @Volatile private var initError: String? = null
    @Volatile private var cachedAppContext: Context? = null
    private val lock = Any()
    private val ffmpegLock = Any()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ffmpegProcesses = ConcurrentHashMap<Long, Process>()

    /** Nightly channel constant from `youtubedl-android` (`0.18.1`). */
    internal val NIGHTLY_CHANNEL: YoutubeDL.UpdateChannel = YoutubeDL.UpdateChannel.NIGHTLY

    /** 15-minute cooldown between automatic engine update attempts. */
    internal const val UPDATE_COOLDOWN_MS = 15L * 60L * 1000L

    /** Coroutine-safe lock guarding all yt-dlp update operations. */
    private val updateMutex = Mutex()
    @Volatile private var lastUpdateAttemptAtMs = 0L

    private val _engineStatus = MutableStateFlow<String?>(null)
    /** Emits live status such as `"Updating engine..."` during auto-recovery or manual update. */
    val engineStatus: StateFlow<String?> = _engineStatus.asStateFlow()

    private fun rememberContext(context: Context): Context {
        val appCtx = context.applicationContext
        cachedAppContext = appCtx
        return appCtx
    }

    private fun ytdlpCacheDir(context: Context): String =
        File(context.cacheDir, "yt-dlp").apply { mkdirs() }.absolutePath

    /**
     * Ensures `--force-ipv4`, `--socket-timeout 10`, and `--cache-dir` are attached
     * to [request] whenever missing.
     */
    internal fun ensureNetworkOptions(
        request: YoutubeDLRequest,
        cacheDirPath: String,
    ): YoutubeDLRequest {
        if (!request.hasOption("--force-ipv4")) {
            request.addOption("--force-ipv4")
        }
        if (!request.hasOption("--socket-timeout")) {
            request.addOption("--socket-timeout", "10")
        }
        if (!request.hasOption("--cache-dir")) {
            request.addOption("--cache-dir", cacheDirPath)
        }
        return request
    }

    // Resolve cache: repeat paste of the same link is instant.
    // 30 min TTL; download reuses the raw info JSON below.
    private data class Cached(val at: Long, val result: ResolveResult)
    private val cache = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Cached>) = size > 32
    }
    private fun cacheKey(url: String) = normalizeUrl(url)

    /**
     * Canonical form for every platform. Share sheets hand us URLs
     * buried in text and loaded with tracking params (?igsh=,
     * ?fbclid=, ?si=, ?s=20, ?share_id=...) that make some
     * extractors return login/empty pages, so: pull the first URL
     * out of the text, drop the query except params the platform
     * actually needs (YouTube v=/list=, Facebook watch v= and
     * story ids), and fold mobile/short hosts onto the canonical
     * host yt-dlp's extractor expects:
     *  - youtu.be/<id>, shorts/live/embed -> watch?v=<id>
     *  - fb.watch/<id>, facebook.com/share/v|share/r/<id>,
     *    /reel/<id>, /watch?v=<id> (kept; yt-dlp follows the redirect)
     *  - instagram.com/reel|reels|p|tv/<id>
     *  - x.com / twitter.com / mobile.twitter.com /<user>/status/<id>
     *  - reddit.com/r/<sub>/comments/<id>, /r/<sub>/s/<id> share
     *    links, redd.it/<id>, v.redd.it/<id> (DASH video+audio)
     */
    fun normalizeUrl(raw: String): String {
        YouTubeFastExtractor.cleanSingleVideoUrl(raw)?.let { return it }
        var url = Regex("""https?://\S+""").find(raw.trim())?.value ?: raw.trim()
        url = url.trimEnd('.', ',', ')', ']', '"', '\'')
        val lower = url.lowercase()
        // Params that carry the video identity and must survive.
        val keepParams = when {
            "facebook.com/watch" in lower -> listOf("v")
            "facebook.com/story" in lower || "story.php" in lower ->
                listOf("story_fbid", "id")
            "youtube" in lower -> listOf("v", "list")
            else -> emptyList()
        }
        val base = url.substringBefore('?').substringBefore('#')
        val query = url.substringAfter('?', "").substringBefore('#')
        val kept = if (keepParams.isEmpty() || query.isEmpty()) "" else
            query.split('&').filter { part ->
                part.substringBefore('=') in keepParams
            }.joinToString("&").let { if (it.isEmpty()) "" else "?$it" }
        var out = base + kept
        // Canonical hosts (mobile/old subdomains get bot-walled or
        // login-walled more often than the main host).
        out = out
            .replace(Regex("""(?i)^https?://(m|mobile|touch)\.facebook\.com"""),
                "https://www.facebook.com")
            .replace(Regex("""(?i)^https?://(m|mobile)\.twitter\.com"""),
                "https://x.com")
            .replace(Regex("""(?i)^https?://(www\.)?twitter\.com"""),
                "https://x.com")
            .replace(Regex("""(?i)^https?://(old|new|m|mobile)\.reddit\.com"""),
                "https://www.reddit.com")
            .replace(Regex("""(?i)^https?://(www\.)?instagr\.am"""),
                "https://www.instagram.com")
        // Instagram's plural /reels/<id> share form -> /reel/<id>.
        out = out.replace(Regex("""(?i)(instagram\.com)/reels/"""), "$1/reel/")
        return out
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

    // The same info JSON also lives on disk (cacheDir, 90 min TTL) so
    // re-pasting a link after the app was killed/swiped away is
    // still instant instead of a fresh 5-15 s extraction. Stream
    // URLs inside expire after a few hours, same TTL reasoning as
    // the in-memory cache; a dead stream falls back to re-extract.
    private fun infoCacheFile(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey(url).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "info-cache"), "$digest.json")
    }

    private fun diskInfo(context: Context, url: String): String? =
        runCatching {
            val f = infoCacheFile(context, url)
            if (!f.isFile ||
                System.currentTimeMillis() - f.lastModified() > 90 * 60 * 1000
            ) null else f.readText().takeIf { it.startsWith("{") }
        }.getOrNull()

    private fun putInfo(context: Context, url: String, json: String) {
        synchronized(infoCache) {
            infoCache[cacheKey(url)] = CachedInfo(System.currentTimeMillis(), json)
        }
        runCatching {
            val f = infoCacheFile(context, url)
            f.parentFile?.mkdirs()
            f.writeText(json)
            // Keep the disk cache small on low-storage phones.
            f.parentFile?.listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.drop(32)?.forEach { it.delete() }
        }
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
            conn.connectTimeout = 1500; conn.readTimeout = 1500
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
            // Cheap emptiness probe (no full tree walk on cold
            // init): a healthy payload has entries at the top and
            // files one level down (usr/...).
            val ffmpegEmpty = ffmpegDir.exists() &&
                ffmpegDir.listFiles().orEmpty().none { entry ->
                    (entry.isFile && entry.length() > 0L) ||
                        entry.listFiles().orEmpty()
                            .any { it.isFile && it.length() > 0L }
                }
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

    /**
     * Lazy, thread-safe init of the yt-dlp/Python engine only.
     * FFmpeg is deliberately NOT initialised here: resolve/search
     * never use it, and on first launch its payload unzip was
     * serialised in front of the first paste (a slow phone paid
     * both unzips before any options could appear). FFmpeg init
     * is deferred to [ensureFfmpegInit] at download time, and
     * pre-warmed in the background after startup. Call off the
     * main thread.
     */
    fun ensureInit(context: Context): Boolean {
        val appCtx = rememberContext(context)
        if (ready) return true
        synchronized(lock) {
            if (ready) return true
            healExtractedPackages(appCtx)
            return try {
                YoutubeDL.getInstance().init(appCtx)
                ready = true
                initError = null
                true
            } catch (e: Throwable) {
                initError = e.message ?: "engine init failed"
                false
            }
        }
    }

    /**
     * FFmpeg init, independent of Python/yt-dlp init so NewPipe YouTube
     * muxing and MP3/M4A conversion never wait on Python unpacking.
     */
    fun ensureFfmpegInit(context: Context): Boolean {
        if (ffmpegReady) return true
        synchronized(ffmpegLock) {
            if (ffmpegReady) return true
            val appCtx = context.applicationContext
            runCatching {
                val ffmpegDir = File(appCtx.noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
                val ffmpegEmpty = ffmpegDir.exists() &&
                    ffmpegDir.listFiles().orEmpty().none { entry ->
                        (entry.isFile && entry.length() > 0L) ||
                            entry.listFiles().orEmpty()
                                .any { it.isFile && it.length() > 0L }
                    }
                if (!ffmpegDir.exists() || ffmpegEmpty) {
                    ffmpegDir.deleteRecursively()
                    appCtx.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE)
                        .edit().remove("ffmpegLibVersion").apply()
                }
            }
            return try {
                FFmpeg.getInstance().init(appCtx)
                ffmpegReady = true
                true
            } catch (e: Throwable) {
                initError = e.message ?: "ffmpeg init failed"
                false
            }
        }
    }

    /** Executes bundled native `libffmpeg.so` directly (zero Python overhead) with cancellation support. */
    private fun execFfmpeg(context: Context, itemId: Long, args: List<String>) {
        if (!ensureFfmpegInit(context) && !ensureInit(context)) {
            throw IOException("FFmpeg could not initialize on this device. ${initError ?: ""}")
        }
        val appCtx = context.applicationContext

        fun runOnce(): Pair<Int, String> {
            val binDir = File(appCtx.applicationInfo.nativeLibraryDir)
            val ffmpegBin = File(binDir, "libffmpeg.so")
            val packagesDir = File(appCtx.noBackupFilesDir, "youtubedl-android/packages")
            val ldPath = listOf(
                File(packagesDir, "ffmpeg/usr/lib").absolutePath,
                File(packagesDir, "python/usr/lib").absolutePath,
                binDir.absolutePath,
            ).joinToString(":")
            val cmd = ArrayList<String>(args.size + 1).apply {
                add(ffmpegBin.absolutePath)
                addAll(args)
            }
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = ldPath
            pb.environment()["TMPDIR"] = appCtx.cacheDir.absolutePath
            val proc = pb.start()
            ffmpegProcesses[itemId] = proc
            return try {
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                val code = proc.waitFor()
                code to out
            } catch (e: InterruptedException) {
                proc.destroy()
                Thread.currentThread().interrupt()
                throw IOException("Download cancelled.", e)
            } finally {
                ffmpegProcesses.remove(itemId, proc)
            }
        }

        var (code, out) = runOnce()
        if (code != 0 && isLinkError(out) && !ready) {
            ensureInit(appCtx)
            val retry = runOnce()
            code = retry.first
            out = retry.second
        }
        if (code != 0) {
            if (downloadGen[itemId] == null) {
                throw IOException("Download cancelled.")
            }
            if (isLinkError(out)) {
                resetEngineForNextLaunch(appCtx)
                throw IOException(
                    "Merging video and audio failed; the engine has been reset. " +
                        "Close Linkora completely, reopen it, and retry."
                )
            }
            throw IOException("FFmpeg failed ($code): ${out.takeLast(240)}")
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

    // Download generations: pause/cancel/resume reuse the same itemId
    // and processId. A retry loop must never resurrect a download the
    // user paused, nor race the fresh download a resume just started,
    // so each download() call takes a generation and cancel()
    // invalidates the current one; retries only run while their
    // generation is still current.
    private val downloadGen = ConcurrentHashMap<Long, Long>()
    private val genCounter = AtomicLong(0)

    fun cancel(itemId: Long) {
        downloadGen.remove(itemId)
        YouTubeFastExtractor.cancel(itemId)
        ffmpegProcesses.remove(itemId)?.let { runCatching { it.destroy() } }
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId(itemId)) }
    }

    /**
     * Force a yt-dlp update after a download failure (403 / bot check
     * is often a stale extractor vs a platform change). Once per
     * download() call, and skipped if one already ran in the last
     * 6 hours so a hard-blocked link does not re-download yt-dlp on
     * every manual retry.
     */
    private fun ytDlpVersion(context: Context): String? {
        if (!ensureInit(context)) return null
        return runCatching {
            val req = YoutubeDLRequest(emptyList<String>()).apply {
                addOption("--ignore-config"); addOption("--version")
            }
            YoutubeDL.getInstance().execute(req).out?.trim()
                ?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
        }.getOrNull()
    }

    /** Bundled yt-dlp is 2025.11.12; YouTube SABR enforcement needs
     *  >= 2026.12.06. */
    private fun ytDlpTooOld(version: String?): Boolean {
        if (version == null) return true
        val parts = version.substringBefore("-").split(".")
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        if (parts.size < 3) return true
        return parts[0] < 2026 || (parts[0] == 2026 &&
            (parts[1] < 12 || (parts[1] == 12 && parts[2] < 6)))
    }

    // ---- Engine (yt-dlp) Nightly update guarded by Kotlin Mutex + 15-min cooldown ----
    @Volatile var engineVersion: String? = null
        private set
    @Volatile var engineUpdateError: String? = null
        private set

    private fun ytdlpFile(context: Context) = File(
        File(File(context.noBackupFilesDir, "youtubedl-android"), "yt-dlp"),
        "yt-dlp",
    )

    /** Visible engine version for Settings; reads prefs, no exec. */
    fun storedEngineVersion(context: Context): String? {
        val appCtx = rememberContext(context)
        return engineVersion ?: appCtx.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE)
            .getString("ytdlp_version", null)
    }

    internal fun isCooldownElapsed(
        nowMs: Long,
        lastAttemptMs: Long,
        cooldownMs: Long = UPDATE_COOLDOWN_MS,
    ): Boolean = lastAttemptMs <= 0L || (nowMs - lastAttemptMs) >= cooldownMs

    private fun lastUpdateAttempt(appContext: Context): Long {
        val persisted = appContext.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE)
            .getLong("ytdlp_last_attempt_at", 0L)
        return maxOf(lastUpdateAttemptAtMs, persisted)
    }

    private fun recordUpdateAttempt(appContext: Context, nowMs: Long) {
        lastUpdateAttemptAtMs = nowMs
        appContext.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE)
            .edit()
            .putLong("ytdlp_last_attempt_at", nowMs)
            .apply()
    }

    /**
     * Updates yt-dlp to the [NIGHTLY_CHANNEL] (`YoutubeDL.UpdateChannel.NIGHTLY`).
     * Pre-backs up the current binary before calling `updateYoutubeDL` so an interrupted
     * update can never leave local files missing, and falls back to the direct nightly
     * release asset if GitHub's REST API rate-limits shared mobile carrier IPs.
     * Caller MUST hold [updateMutex].
     */
    private fun performNightlyUpdateLocked(appContext: Context): Boolean {
        if (!ensureInit(appContext)) return false
        val before = storedEngineVersion(appContext)
        engineVersion = before
        val target = ytdlpFile(appContext)
        target.parentFile?.mkdirs()
        val backup = File(target.parentFile, "yt-dlp.bak")
        if (target.isFile && target.length() > 0L) {
            runCatching { target.copyTo(backup, overwrite = true) }
        }

        return try {
            val updatedViaLibrary = try {
                YoutubeDL.getInstance().updateYoutubeDL(appContext, NIGHTLY_CHANNEL)
                target.isFile && target.length() > 1_000_000L
            } catch (apiErr: Exception) {
                Log.w("LinkoraEngine", "updateYoutubeDL(NIGHTLY) failed; trying direct nightly asset", apiErr)
                if ((!target.isFile || target.length() == 0L) && backup.isFile) {
                    runCatching { backup.copyTo(target, overwrite = true) }
                }
                false
            }

            if (!updatedViaLibrary) {
                downloadNightlyAssetAtomic(target, backup)
            }

            val after = YoutubeDL.getInstance().version(appContext)
                ?.takeIf { it.isNotBlank() }
                ?: ytDlpVersion(appContext)
            if (after == null || (!target.isFile || target.length() <= 0L)) {
                if (backup.isFile) {
                    target.delete()
                    if (!backup.renameTo(target)) backup.copyTo(target, overwrite = true)
                }
                throw IOException("Engine verification failed after nightly update ($after)")
            }
            backup.delete()
            engineVersion = after
            engineUpdateError = null
            val now = System.currentTimeMillis()
            appContext.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE).edit()
                .putLong("ytdlp_updated_at", now)
                .putLong("ytdlp_last_attempt_at", now)
                .putString("ytdlp_version", after)
                .putInt("ytdlp_for_app_version", BuildConfig.VERSION_CODE)
                .apply()
            Log.i("LinkoraEngine", "yt-dlp nightly update complete: $before -> $after")
            true
        } catch (e: Exception) {
            if ((!target.isFile || target.length() == 0L) && backup.isFile) {
                runCatching { backup.copyTo(target, overwrite = true) }
            }
            backup.delete()
            engineUpdateError = e.message ?: "engine update failed"
            Log.w("LinkoraEngine", "yt-dlp nightly update failed", e)
            false
        }
    }

    private fun downloadNightlyAssetAtomic(target: File, backup: File) {
        val tmp = File(target.parentFile, "yt-dlp-nightly.tmp")
        val conn = URL(
            "https://github.com/yt-dlp/yt-dlp-nightly-builds/releases/latest/download/yt-dlp"
        ).openConnection() as HttpURLConnection
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Linkora")
        if (conn.responseCode != 200) {
            throw IOException("HTTP ${conn.responseCode} fetching nightly engine")
        }
        conn.inputStream.use { input ->
            tmp.outputStream().use { input.copyTo(it, 64 * 1024) }
        }
        val head = ByteArray(64)
        val headLen = tmp.inputStream().use { it.read(head) }
        val valid = tmp.length() > 1_000_000L && headLen > 0 &&
            String(head, 0, headLen).contains("python")
        if (!valid) {
            tmp.delete()
            throw IOException("Downloaded nightly engine file is invalid")
        }
        if (target.exists()) {
            backup.delete()
            if (!target.renameTo(backup)) target.copyTo(backup, overwrite = true)
        }
        tmp.setExecutable(true, false)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    /**
     * Single Mutex-guarded entry point for all yt-dlp updates.
     * Prevents concurrent updates from overlapping or corrupting local files,
     * enforces the 15-minute cooldown unless [ignoreCooldown] is true, and
     * emits `"Updating engine..."` while running.
     */
    private suspend fun runEngineUpdateLocked(
        context: Context,
        ignoreCooldown: Boolean,
        requireStale: Boolean = false,
        onStatus: ((String) -> Unit)? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = rememberContext(context)
        updateMutex.withLock {
            val now = System.currentTimeMillis()
            if (!ignoreCooldown && !isCooldownElapsed(now, lastUpdateAttempt(appContext))) {
                return@withLock false
            }
            if (requireStale && !isEngineStale(appContext, now)) {
                return@withLock false
            }
            recordUpdateAttempt(appContext, now)
            _engineStatus.value = "Updating engine..."
            onStatus?.invoke("Updating engine...")
            try {
                performNightlyUpdateLocked(appContext)
            } finally {
                _engineStatus.value = null
            }
        }
    }

    private fun isEngineStale(appContext: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = appContext.getSharedPreferences("linkora_engine", Context.MODE_PRIVATE)
        val stored = storedEngineVersion(appContext)
        val tooOld = ytDlpTooOld(stored)
        val appUpdated = prefs.getInt("ytdlp_for_app_version", 0) != BuildConfig.VERSION_CODE
        val stale = nowMs - prefs.getLong("ytdlp_updated_at", 0L) > 24L * 3600L * 1000L
        return tooOld || appUpdated || stale
    }

    /**
     * Settings hook: forces a Nightly engine update on [Dispatchers.IO] using
     * the shared [updateMutex] so it never collides with background or retry updates.
     */
    suspend fun forceUpdateEngine(context: Context? = cachedAppContext): Boolean {
        val ctx = context ?: throw IOException("Application context not initialized yet.")
        return runEngineUpdateLocked(
            context = ctx,
            ignoreCooldown = true,
            requireStale = false,
        )
    }

    /**
     * Non-blocking Nightly yt-dlp update check. Runs asynchronously on [Dispatchers.IO]
     * under [updateMutex] with a 15-minute cooldown and never blocks callers.
     */
    fun updateIfStale(context: Context) {
        val appContext = rememberContext(context)
        if (!isEngineStale(appContext)) return
        if (!isCooldownElapsed(System.currentTimeMillis(), lastUpdateAttempt(appContext))) return
        bgScope.launch {
            runCatching {
                runEngineUpdateLocked(
                    context = appContext,
                    ignoreCooldown = false,
                    requireStale = true,
                )
            }.onFailure { e ->
                Log.w("LinkoraEngine", "async nightly updateIfStale failed", e)
            }
        }
    }

    fun scheduleBackgroundUpdateIfNeeded(context: Context) = updateIfStale(context)

    /**
     * Failures no retry can fix (checked on the cleaned message).
     * Everything else - 403/429, bot/login walls, expired signed
     * URLs, SABR "page needs to be reloaded", format-list changes,
     * fragment/network flakes on FB/IG/X/Reddit CDNs - gets the
     * fresh-extract / alternate-client / generic retry chain,
     * because platform extractors fail in too many wordings to
     * whitelist and a second extraction very often just works.
     */
    private fun isPermanentError(message: String?): Boolean {
        val lower = message.orEmpty().lowercase()
        return listOf(
            "this video is private", "private video",
            "unavailable or was removed", "has been removed",
            "age-restricted", "copyright",
            "not available in your country", "blocked in your country",
            "account associated with this video has been terminated",
            "this link is not supported",
        ).any { it in lower }
    }

    /** Height of [formatId] from the cached resolve JSON, 0 if unknown. */
    private fun heightFromInfo(infoJson: String?, formatId: String): Int {
        if (infoJson == null || formatId.isEmpty() || formatId == "best") return 0
        return runCatching {
            val formats = JSONObject(infoJson).optJSONArray("formats") ?: return 0
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                if (f.optString("format_id") == formatId) return f.optInt("height", 0)
            }
            0
        }.getOrDefault(0)
    }

    /**
     * Classifies whether a yt-dlp failure is an HTTP 403 or extractor failure
     * that a Nightly engine update + single auto-retry can fix.
     */
    internal fun isRetryableFetchError(error: Throwable): Boolean {
        val rawText = buildString {
            if (error is EngineFailure) append(error.raw).append('\n')
            append(error.message.orEmpty()).append('\n')
            append(error.cause?.message.orEmpty())
        }
        val lower = rawText.lowercase()
        if ("download cancelled" in lower || "canceled" in lower) return false
        if (isLinkError(lower) || isPermanentError(lower)) return false

        val matches403OrExtractor = listOf(
            "403",
            "forbidden",
            "extractor",
            "unable to extract",
            "extraction",
            "player response",
            "nsig",
            "signature",
            "cipher",
            "sabr",
            "page needs to be reloaded",
            "po token",
            "requested format is not available",
            "precondition check failed",
            "unsupported url",
        ).any { it in lower }

        return matches403OrExtractor || error is YoutubeDLException
    }

    /**
     * Wraps primary `YoutubeDL.execute` fetch/download calls: on an HTTP 403 or
     * extractor exception, if the 15-minute cooldown allows, runs the [updateMutex]-guarded
     * Nightly update once, emits `"Updating engine..."`, and retries [block] once.
     */
    private fun <T> executeWithEngineRetry(
        context: Context,
        onStatus: ((String) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        onBeforeRetry: () -> Unit = {},
        block: () -> T,
    ): T {
        val appCtx = rememberContext(context)
        try {
            return block()
        } catch (firstErr: Throwable) {
            if (isCancelled() || !isRetryableFetchError(firstErr)) throw firstErr
            if (!isCooldownElapsed(System.currentTimeMillis(), lastUpdateAttempt(appCtx))) {
                throw firstErr
            }
            val updated = runBlocking(Dispatchers.IO) {
                runEngineUpdateLocked(
                    context = appCtx,
                    ignoreCooldown = false,
                    requireStale = false,
                    onStatus = onStatus,
                )
            }
            if (!updated || isCancelled()) throw firstErr
            onBeforeRetry()
            return block()
        }
    }

    /** Carries yt-dlp's raw stderr so retry logic can classify it. */
    class EngineFailure(val raw: String, message: String) : IOException(message)

    private fun execJson(
        context: Context,
        request: YoutubeDLRequest,
        processId: String? = null,
        onStatus: ((String) -> Unit)? = null,
    ): JSONObject {
        val appCtx = rememberContext(context)
        if (!ensureInit(appCtx)) {
            throw IOException("Download engine could not start on this phone. ${initError ?: ""}")
        }
        ensureNetworkOptions(request, ytdlpCacheDir(appCtx))
        val response = executeWithEngineRetry(
            context = appCtx,
            onStatus = onStatus,
        ) {
            try {
                if (processId != null) {
                    YoutubeDL.getInstance().execute(request, processId) { _, _, _ -> }
                } else {
                    YoutubeDL.getInstance().execute(request)
                }
            } catch (e: Exception) {
                if (isLinkError(e.message)) {
                    resetEngineForNextLaunch(appCtx)
                    throw EngineFailure(
                        e.message.orEmpty(),
                        "The download engine files were damaged and have been " +
                            "reset. Close Linkora completely and open it again."
                    )
                }
                throw EngineFailure(e.message.orEmpty(), cleanError(e.message))
            }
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
            "page needs to be reloaded" in lower || "needs to be reloaded" in lower ->
                "YouTube blocked this download path (SABR check). Tap retry - Linkora will use another path."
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

    /**
     * Fast-path-only resolve (no yt-dlp Python boot, no server): YouTube
     * single video plus the pure-OkHttp Reddit/X/Instagram/Facebook/TikTok
     * probes, then the in-memory cache. Returns null on a miss so callers
     * fall through to the server or yt-dlp. [Api.resolve] calls this even
     * when a server is configured, so social links still resolve on-device
     * in 1-3 s and leave a warm fast-download plan behind.
     */
    fun fastResolve(context: Context, url: String): ResolveResult? {
        val key = cacheKey(url)
        synchronized(cache) {
            cache[key]?.let {
                if (System.currentTimeMillis() - it.at < 30 * 60 * 1000 &&
                    it.result is ResolveResult.Ok
                ) {
                    return it.result
                }
            }
        }
        val startedAt = System.currentTimeMillis()
        if (YouTubeFastExtractor.isSingleYouTubeVideo(url)) {
            val fast = runCatching {
                val media = YouTubeFastExtractor.resolve(url)
                val ok = ResolveResult.Ok(media)
                synchronized(cache) {
                    cache[key] = Cached(System.currentTimeMillis(), ok)
                }
                Log.i(
                    "LinkoraEngine",
                    "fastResolve youtube took ${System.currentTimeMillis() - startedAt} ms",
                )
                ok
            }.getOrNull()
            if (fast != null) return fast
        }
        val normalized = normalizeUrl(url)
        val platform = Platform.fromUrl(normalized)
        if (SocialFastExtractor.supports(platform) &&
            "list=" !in normalized && "/playlist" !in normalized
        ) {
            return try {
                val media = SocialFastExtractor.resolve(normalized, platform)
                val ok = ResolveResult.Ok(media)
                synchronized(cache) {
                    cache[key] = Cached(System.currentTimeMillis(), ok)
                }
                Log.i(
                    "LinkoraEngine",
                    "fastResolve ${platform.name.lowercase()} took " +
                        "${System.currentTimeMillis() - startedAt} ms",
                )
                ok
            } catch (e: Throwable) {
                Log.i(
                    "LinkoraEngine",
                    "fast ${platform.name.lowercase()} failed in " +
                        "${System.currentTimeMillis() - startedAt} ms: " +
                        "${e.message}; falling back to yt-dlp",
                )
                null
            }
        }
        return null
    }

    /**
     * [onUsable] fires as soon as a usable format list exists,
     * even if a richer list is still being hunted in the
     * background (the returned result then replaces it). This is
     * what puts download options on screen within ~5 s on a slow
     * phone instead of after every fallback client has finished.
     * Called on the resolve (IO) thread.
     */
    fun resolve(
        context: Context,
        url: String,
        onUsable: ((ResolveResult) -> Unit)? = null,
    ): ResolveResult {
        val startedAt = System.currentTimeMillis()
        val key = cacheKey(url)
        // Cache BEFORE any extractor: a repeat paste is instant (0 ms).
        synchronized(cache) {
            cache[key]?.let {
                if (System.currentTimeMillis() - it.at < 30 * 60 * 1000) return it.result
            }
        }

        // Hybrid fast path 1: single YouTube videos resolve in ~1-3 s via
        // NewPipeExtractor + OkHttp without booting embedded Python.
        if (YouTubeFastExtractor.isSingleYouTubeVideo(url)) {
            try {
                val media = YouTubeFastExtractor.resolve(url)
                val ok = ResolveResult.Ok(media)
                synchronized(cache) {
                    cache[key] = Cached(System.currentTimeMillis(), ok)
                }
                Log.i(
                    "LinkoraEngine",
                    "resolve fast-youtube took ${System.currentTimeMillis() - startedAt} ms"
                )
                return ok
            } catch (e: Throwable) {
                Log.w("LinkoraEngine", "NewPipe fast resolve failed; falling back to yt-dlp", e)
            }
        }

        // Hybrid fast path 2: Reddit / X / Instagram / Facebook / TikTok pure-JVM OkHttp
        // extractors (1-3 s, zero Python boot), falling back seamlessly to yt-dlp Nightly on failure.
        val normalized = normalizeUrl(url)
        val fastPlatform = Platform.fromUrl(normalized)
        if (SocialFastExtractor.supports(fastPlatform) &&
            "list=" !in normalized && "/playlist" !in normalized
        ) {
            try {
                val media = SocialFastExtractor.resolve(normalized, fastPlatform)
                val ok = ResolveResult.Ok(media)
                synchronized(cache) {
                    cache[key] = Cached(System.currentTimeMillis(), ok)
                }
                Log.i(
                    "LinkoraEngine",
                    "resolve fast-${fastPlatform.name.lowercase()} took " +
                        "${System.currentTimeMillis() - startedAt} ms"
                )
                return ok
            } catch (e: Throwable) {
                Log.w(
                    "LinkoraEngine",
                    "Social fast resolve failed for $fastPlatform in " +
                        "${System.currentTimeMillis() - startedAt} ms " +
                        "(${e.message}); falling back to yt-dlp",
                    e
                )
            }
        }

        // Disk info cache (survives app kill): single-media only,
        // playlists always re-resolve so entries stay current.
        diskInfo(context, url)?.let { info ->
            val parsed = runCatching {
                val json = JSONObject(info)
                if (json.has("entries")) null
                else ResolveResult.Ok(
                    parseMedia(normalizeUrl(url), Platform.fromUrl(normalizeUrl(url)), json))
            }.getOrNull()
            if (parsed != null) {
                synchronized(cache) {
                    cache[key] = Cached(System.currentTimeMillis(), parsed)
                }
                Log.i("LinkoraEngine",
                    "resolve disk-cache hit in ${System.currentTimeMillis() - startedAt} ms")
                return parsed
            }
        }

        // Non-blocking refresh check; never stalls the active fetch.
        scheduleBackgroundUpdateIfNeeded(context.applicationContext)

        val result = resolveUncached(context, url, onUsable)
        if (result !is ResolveResult.Error) {
            synchronized(cache) { cache[key] = Cached(System.currentTimeMillis(), result) }
        }
        Log.i("LinkoraEngine",
            "resolve took ${System.currentTimeMillis() - startedAt} ms")
        return result
    }

    private fun resolveUncached(
        context: Context,
        rawUrl: String,
        onUsable: ((ResolveResult) -> Unit)? = null,
    ): ResolveResult {
        val url = normalizeUrl(rawUrl)
        val platform = Platform.fromUrl(url)
        val playlistLike = "list=" in url || "/playlist" in url ||
            "facebook.com/watch" in url && "v=" !in url
        fun buildRequest(client: String?, generic: Boolean = false) =
            YoutubeDLRequest(url).apply {
            addOption("--dump-single-json")
            addOption("--no-warnings")
            addOption("--ignore-config")
            addOption("--force-ipv4")
            addOption("--cache-dir", ytdlpCacheDir(context))
            addOption("--no-check-formats")
            // Some fallback clients return formats yt-dlp's default
            // selector rejects; we only need the format list here.
            addOption("--ignore-no-formats-error")
            addOption("--socket-timeout", "10")
            addOption("--retries", "0")
            addOption("--extractor-retries", "0")
            addOption("--no-write-subs")
            addOption("--no-write-auto-subs")
            addOption("--no-write-comments")
            if (generic) {
                // Last resort for FB/IG/X/Reddit pages whose
                // extractor is broken by a site change: the generic
                // extractor still finds the og:video / direct mp4.
                addOption("--force-generic-extractor")
            }
            if (client != null) {
                addOption("--extractor-args", "youtube:player_client=$client")
            }
            if (playlistLike) {
                addOption("--flat-playlist")
                addOption("--playlist-end", "50")
            } else addOption("--no-playlist")
        }
        // Attempt order is built for a slow phone, options in
        // ~5 s, all qualities eventually:
        //  * YouTube: android_vr FIRST - it skips the web client's
        //    JS/SABR challenge solving (the CPU-heavy part on a
        //    low-end phone) and returns a usable list fast, so
        //    options appear immediately via onUsable. The default
        //    client then enriches in the background with the full
        //    144p-4K60 list and replaces it; tv is last resort.
        //  * Other platforms: normal extractor, one fresh retry
        //    (FB/IG/X/Reddit flake on login walls / expired signed
        //    URLs), then the generic extractor.
        // Attempts run SEQUENTIALLY, one Python process at a time:
        // the old parallel batch (3 yt-dlp processes + unbounded
        // latch) thrashed 2 GB phones and waited for the slowest
        // process - that was the 40-50 s fetch. Each attempt also
        // has a hard timeout and is killed on expiry.
        // (playerClient, forceGeneric, timeoutMs)
        val clients: List<Triple<String?, Boolean, Long>> =
            if (platform == Platform.YOUTUBE && !playlistLike) {
                // Interactive paste (onUsable set): fast client
                // first, enrich after. Background queue resolve
                // (no UI waiting): default first, one rich
                // extraction and done, as before.
                // Generous timeouts so slower 32-bit CPUs (e.g. Exynos 850)
                // finish Python boot + extraction instead of getting killed early.
                if (onUsable != null) listOf(
                    Triple("android_vr", false, 14_000L),
                    Triple(null, false, 22_000L),
                    Triple("tv", false, 14_000L),
                ) else listOf(
                    Triple(null, false, 22_000L),
                    Triple("android_vr", false, 14_000L),
                    Triple("tv", false, 14_000L),
                )
            } else if (playlistLike) {
                listOf(
                    Triple(null, false, 22_000L),
                    Triple(null, false, 20_000L),
                )
            } else {
                listOf(
                    Triple(null, false, 25_000L),
                    Triple(null, false, 20_000L),
                    Triple(null, true, 15_000L),
                )
            }
        var json: JSONObject? = null
        var lastError: IOException? = null
        // A client can "succeed" yet return a degraded format list
        // (SABR: storyboards/audio only, or a single height) - that
        // is how the sheet ended up showing only "Best quality" for
        // a 4K video. Keep the richest list. The chosen JSON is also
        // the cached info JSON, so download formatIds always match.
        fun usable(candidate: JSONObject): Boolean =
            playlistLike || candidate.has("entries") ||
                videoHeights(candidate).isNotEmpty() ||
                candidate.optString("url").isNotEmpty() ||
                (candidate.optJSONArray("formats")?.length() ?: 0) > 0
        // "Rich enough to stop hunting": YouTube needs a real
        // ladder reaching at least 1080p (android_vr alone caps
        // lower, so it never stops the enrich step); other
        // platforms legitimately have 1-2 heights or one direct
        // URL, so usable is enough there.
        fun enough(candidate: JSONObject): Boolean = when {
            playlistLike || candidate.has("entries") -> true
            platform == Platform.YOUTUBE -> {
                val heights = videoHeights(candidate)
                heights.size >= 3 && (heights.maxOrNull() ?: 0) >= 1080
            }
            else -> usable(candidate)
        }
        fun consider(candidate: JSONObject) {
            if (json == null ||
                videoHeights(candidate).size > videoHeights(json!!).size
            ) json = candidate
        }
        var deliveredUsable = false
        fun deliverUsable() {
            // Only single-media results can be shown early;
            // playlists/entries finish through the normal path.
            val current = json ?: return
            if (deliveredUsable || onUsable == null || playlistLike ||
                current.has("entries")
            ) return
            deliveredUsable = true
            // Cache THIS json first so a download tapped right
            // away uses formatIds that exist in it; the enrich
            // step overwrites it with the richer list.
            putInfo(context, url, current.toString())
            val callback = onUsable ?: return
            runCatching {
                callback(ResolveResult.Ok(parseMedia(url, platform, current)))
            }
        }
        val resolveStartedAt = System.currentTimeMillis()
        for ((index, attempt) in clients.withIndex()) {
            val (client, generic, timeoutMs) = attempt
            val attemptStartedAt = System.currentTimeMillis()
            val processId = "linkora-resolve-${System.nanoTime()}"
            // Run the attempt on its own thread so it can be
            // timed out and killed; a hung extraction must not
            // hold the sheet hostage.
            var attemptJson: JSONObject? = null
            var attemptError: IOException? = null
            val latch = CountDownLatch(1)
            Thread {
                try {
                    attemptJson = execJson(
                        context, buildRequest(client, generic), processId)
                } catch (e: IOException) {
                    attemptError = e
                } finally {
                    latch.countDown()
                }
            }.apply { isDaemon = true }.start()
            val finished = latch.await(
                timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching {
                    YoutubeDL.getInstance().destroyProcessById(processId)
                }
                attemptError = IOException(
                    "Network problem. Check your connection and try again.")
            }
            Log.i(
                "LinkoraEngine",
                "resolve attempt client=${client ?: "default"} " +
                    "generic=$generic took " +
                    "${System.currentTimeMillis() - attemptStartedAt} ms " +
                    "heights=${attemptJson?.let { videoHeights(it).size } ?: -1} " +
                    "error=${attemptError?.message?.take(80)}",
            )
            if (attemptJson != null) {
                consider(attemptJson!!)
                if (enough(json!!)) break
                // Usable but not rich: show options NOW, keep
                // hunting richer qualities in the background.
                if (index < clients.lastIndex) deliverUsable()
                // The default YouTube client is authoritative for
                // the full list; once it answered as the enrich
                // step, stop hunting. (As the first attempt with
                // a degraded list, keep hunting instead.)
                if (platform == Platform.YOUTUBE && client == null &&
                    !playlistLike && index > 0
                ) break
                // Background enrich budget: if options are already
                // on screen and this has dragged on, stop spending
                // the phone's CPU on it.
                if (deliveredUsable &&
                    System.currentTimeMillis() - resolveStartedAt > 20_000
                ) break
            } else {
                lastError = attemptError ?: lastError
                // Clearly permanent + nothing usable: no later
                // client will fix a private/removed video. (For
                // YouTube only trust that from the default client;
                // android_vr wording can be client-specific.)
                if (json == null && isPermanentError(attemptError?.message) &&
                    (platform != Platform.YOUTUBE || client == null)
                ) break
                if (deliveredUsable &&
                    System.currentTimeMillis() - resolveStartedAt > 20_000
                ) break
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
        // IG carousel / X multi-video / FB album posts come back as
        // "entries" even though the user pasted ONE post: resolve
        // the first video entry directly instead of dead-ending in
        // a playlist picker whose items point back at the same post.
        if (!playlistLike && platform != Platform.YOUTUBE && json.has("entries")) {
            val entries = json.optJSONArray("entries")
            var entry: JSONObject? = null
            if (entries != null) for (i in 0 until entries.length()) {
                val e = entries.optJSONObject(i) ?: continue
                if ((e.optJSONArray("formats")?.length() ?: 0) > 0 ||
                    e.optString("url").isNotEmpty()
                ) { entry = e; break }
            }
            if (entry != null) {
                if (entry.optString("title").isEmpty()) {
                    entry.put("title", json.optString("title", "Untitled"))
                }
                if (entry.optString("uploader").isEmpty()) {
                    entry.put("uploader", json.optString("uploader"))
                }
                if (entry.optString("thumbnail").isEmpty()) {
                    thumbOf(json)?.let { entry.put("thumbnail", it) }
                }
                putInfo(context, url, entry.toString())
                return ResolveResult.Ok(parseMedia(url, platform, entry))
            }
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
        putInfo(context, url, json.toString())
        return ResolveResult.Ok(parseMedia(url, platform, json))
    }

    /** Distinct effective video heights in a resolve JSON. */
    private fun videoHeights(json: JSONObject): Set<Int> {
        val raw = json.optJSONArray("formats") ?: return emptySet()
        val heights = mutableSetOf<Int>()
        for (i in 0 until raw.length()) {
            val f = raw.optJSONObject(i) ?: continue
            if (f.optString("vcodec", "") == "none") continue
            val h = f.optInt("height", 0); val w = f.optInt("width", 0)
            val eff = if (h > 0 && w > 0) minOf(h, w) else h
            if (eff > 0) heights += eff
        }
        return heights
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
            // Storyboards / thumbnails are not downloadable video.
            if (f.optString("ext") == "mhtml" ||
                f.optString("format_note").contains("storyboard", true)
            ) continue
            // Effective height: portrait video (Shorts/Reels) is
            // 1080x1920 but everyone calls it 1080p, not 1920p/4K.
            val h = f.optInt("height", 0); val w = f.optInt("width", 0)
            val height = if (h > 0 && w > 0) minOf(h, w) else h
            // Missing filesize is common (DASH): estimate from the
            // total bitrate so every row shows a size, not "-".
            val tbr = f.optDouble("tbr", 0.0)
                .takeIf { it > 0 } ?: f.optDouble("vbr", 0.0)
            val size = f.optLong("filesize", 0).takeIf { it > 0 }
                ?: f.optLong("filesize_approx", 0).takeIf { it > 0 }
                ?: if (tbr > 0 && duration > 0) (tbr * 1000 / 8 * duration).toLong()
                   else 0L
            raws += Raw(
                id = id,
                ext = f.optString("ext", "mp4"),
                height = height,
                fps = f.optDouble("fps", 0.0),
                // Absent vcodec field != "none": some extractors omit
                // it on real video formats; only an explicit "none"
                // means audio-only/storyboard.
                vcodec = f.optString("vcodec", ""),
                acodec = f.optString("acodec", ""),
                size = size,
                abr = f.optDouble("abr", 0.0),
            )
        }
        val audioRaws = raws.filter { it.vcodec == "none" && it.acodec != "none" }
        val bestAudioSize = audioRaws.maxOfOrNull { it.size }?.takeIf { it > 0 }
            ?: audioRaws.maxOfOrNull { it.abr }
                ?.takeIf { it > 0 && duration > 0 }
                ?.let { (it * 1000 / 8 * duration).toLong() }
            ?: if (duration > 0) duration * 128_000 / 8 else 0L

        // EVERY quality the source offers, 144p..2160p (4K), with
        // high-fps as its own row: a 1080p60 video lists both
        // "1080p · 60fps" and "1080p", 4K60 lists "2160p · 60fps".
        // Per (height, fps-bucket) prefer mp4/avc for phone playback.
        val byHeightFps = raws.filter { it.vcodec != "none" && it.height > 0 }
            .groupBy { it.height to (it.fps >= 50) }
        val heights = byHeightFps.keys.map { it.first }.distinct().sortedDescending()
        // One recommended row: 1080p (60fps variant when present),
        // else the best available below that.
        val recommendedKey = when {
            (1080 to true) in byHeightFps -> 1080 to true
            (1080 to false) in byHeightFps -> 1080 to false
            else -> byHeightFps.keys
                .filter { it.first < 1080 }
                .maxWithOrNull(compareBy({ it.first }, { it.second }))
                ?: byHeightFps.keys.minWithOrNull(
                    compareBy({ it.first }, { !it.second }))
        }
        val sortedKeys = byHeightFps.keys.sortedWith(
            compareByDescending<Pair<Int, Boolean>> { it.first }
                .thenByDescending { it.second })
        for (key in sortedKeys) {
            val (height, highFps) = key
            val candidates = byHeightFps[key].orEmpty()
            val pick = candidates.maxWithOrNull(
                compareBy<Raw> { if (it.ext == "mp4") 1 else 0 }
                    .thenBy { if (it.vcodec.startsWith("avc")) 1 else 0 }
                    .thenBy { it.fps }
                    .thenBy { it.size }
            ) ?: continue
            val needsAudio = pick.acodec == "none" || pick.acodec.isEmpty()
            val total = pick.size + if (needsAudio) bestAudioSize else 0
            val name = when {
                height >= 2160 -> "4K Ultra HD"
                height >= 1440 -> "2K QHD"
                height >= 1080 -> "Full HD"
                height >= 720 -> "HD"
                height >= 480 -> "SD"
                height >= 360 -> "Low"
                else -> "Data saver"
            }
            val fpsLabel = if (pick.fps >= 50) "${pick.fps.toInt()}fps" else null
            formats += FormatOption(
                formatId = pick.id,
                kind = MediaKind.VIDEO,
                label = "${height}p" + (fpsLabel?.let { " $it" } ?: "") + " \u00b7 $name",
                detail = buildString {
                    append("${height}p")
                    if (fpsLabel != null) append(" \u00b7 $fpsLabel")
                    append(" \u00b7 MP4")
                    if (key == recommendedKey) append(" \u00b7 Recommended")
                    if (height == 720 && !highFps) append(" \u00b7 Fast save")
                },
                sizeBytes = total,
                ext = "mp4",
                recommended = key == recommendedKey,
            )
        }
        if (formats.none { it.kind == MediaKind.VIDEO }) {
            // Single-format sources (many FB/IG/X/Reddit posts) whose
            // extractor reports no height at all.
            formats += FormatOption(
                formatId = "best", kind = MediaKind.VIDEO, label = "Best quality",
                detail = "Original \u00b7 Recommended", sizeBytes = 0, ext = "mp4",
                recommended = true,
            )
        }
        // Audio: every format - MP3 extraction via FFmpeg at fixed
        // bitrates (SnapTube-style) plus original M4A (AAC, no
        // re-encode loss). Sizes estimated from duration.
        fun audioSize(kbps: Int) = if (duration > 0) duration * kbps * 1000L / 8 else 0L
        formats += FormatOption("mp3-320", MediaKind.AUDIO, "MP3 \u00b7 320 kbps",
            "Studio audio \u00b7 Recommended", audioSize(320), "mp3", recommended = true)
        formats += FormatOption("mp3-192", MediaKind.AUDIO, "MP3 \u00b7 192 kbps",
            "High quality", audioSize(192), "mp3")
        formats += FormatOption("mp3-128", MediaKind.AUDIO, "MP3 \u00b7 128 kbps",
            "Small file", audioSize(128), "mp3")
        formats += FormatOption("mp3-64", MediaKind.AUDIO, "MP3 \u00b7 64 kbps",
            "Tiny file \u00b7 Data saver", audioSize(64), "mp3")
        formats += FormatOption("m4a", MediaKind.AUDIO, "M4A \u00b7 Original",
            "Apple native \u00b7 AAC", bestAudioSize, "m4a")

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
        scheduleBackgroundUpdateIfNeeded(context.applicationContext)
        val request = YoutubeDLRequest("ytsearch${limit.coerceIn(1, 20)}:${query.trim()}").apply {
            addOption("--dump-single-json")
            addOption("--ignore-config")
            addOption("--force-ipv4")
            addOption("--cache-dir", ytdlpCacheDir(context))
            addOption("--flat-playlist")
            addOption("--no-warnings")
            addOption("--no-check-formats")
            addOption("--socket-timeout", "10")
            addOption("--retries", "0")
            addOption("--extractor-retries", "0")
        }
        val json = execJson(context, request)
        val items = mutableListOf<SearchItem>()
        val entries = json.optJSONArray("entries") ?: return items
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val id = e.optString("id")
            // ytsearch also returns channels/playlists (no duration,
            // channel/playlist URLs) - tapping those cannot download.
            // Keep only real videos: 11-char video id + a duration.
            val duration = e.optDouble("duration", 0.0).toLong()
            if (id.length != 11 || duration <= 0) continue
            val itemUrl = "https://www.youtube.com/watch?v=$id"
            if (items.any { it.url == itemUrl }) continue
            items += SearchItem(
                title = e.optString("title", "Untitled"),
                url = itemUrl,
                durationSec = duration,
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
     *
     * Fast path reuses the resolve step's info JSON (no second
     * extraction, bytes in ~1-2 s). YouTube increasingly 403s those
     * stream URLs (PO-token / SABR enforcement on the default client,
     * or simply stale URLs), so on a 403-style failure this retries
     * with FRESH extraction - first the default client again after a
     * forced yt-dlp update, then alternate player clients
     * (android_vr, web_safari, tv, ios) that are not PO-token gated.
     * Fallback attempts keep the user's exact formatId when that
     * client offers it, else the best format at or below the chosen
     * [height] - never a silent upgrade, and a same-height file beats
     * a Failed row. Pause/cancel (generation invalidated) stops the
     * retry loop immediately.
     */
    fun download(
        context: Context,
        itemId: Long,
        url: String,
        kind: MediaKind,
        formatId: String,
        dir: File,
        baseName: String,
        height: Int = 0,
        onProgress: (Float) -> Unit,
    ): File {
        dir.mkdirs()
        val gen = genCounter.incrementAndGet()
        downloadGen[itemId] = gen
        fun stillCurrent() = downloadGen[itemId] == gen

        // Hybrid fast path 1 for YouTube: parallel segmented HTTP Range requests
        // + zero-subprocess NativeMuxer (H.264/AAC MP4) with FFmpeg fallback.
        if (YouTubeFastExtractor.isSingleYouTubeVideo(url)) {
            try {
                val fastFile = YouTubeFastExtractor.download(
                    itemId = itemId,
                    rawUrl = url,
                    kind = kind,
                    formatId = formatId,
                    dir = dir,
                    baseName = baseName,
                    wantedHeight = height,
                    isCancelled = { !stillCurrent() },
                    runFfmpeg = { args -> execFfmpeg(context, itemId, args) },
                    onProgress = onProgress,
                )
                if (stillCurrent()) downloadGen.remove(itemId)
                return fastFile
            } catch (fastErr: Throwable) {
                if (!stillCurrent()) {
                    throw IOException("Download cancelled.")
                }
                Log.w("LinkoraEngine", "Fast YouTube download failed; falling back to yt-dlp", fastErr)
            }
        }

        // Hybrid fast path 2 for Reddit / X / Instagram / Facebook:
        // direct parallel Range download + NativeMuxer (with FFmpeg/yt-dlp fallback).
        val normalizedSocial = normalizeUrl(url)
        val socialPlatform = Platform.fromUrl(normalizedSocial)
        if (SocialFastExtractor.supports(socialPlatform) &&
            SocialFastExtractor.hasCachedPlan(normalizedSocial)
        ) {
            try {
                val fastFile = SocialFastExtractor.download(
                    itemId = itemId,
                    normalizedUrl = normalizedSocial,
                    platform = socialPlatform,
                    kind = kind,
                    formatId = formatId,
                    dir = dir,
                    baseName = baseName,
                    wantedHeight = height,
                    isCancelled = { !stillCurrent() },
                    runFfmpeg = { args -> execFfmpeg(context, itemId, args) },
                    onProgress = onProgress,
                )
                if (stillCurrent()) downloadGen.remove(itemId)
                return fastFile
            } catch (fastErr: Throwable) {
                if (!stillCurrent()) {
                    throw IOException("Download cancelled.")
                }
                Log.w(
                    "LinkoraEngine",
                    "Fast $socialPlatform download failed; falling back to yt-dlp",
                    fastErr
                )
            }
        }

        if (!ensureInit(context) || !ensureFfmpegInit(context)) {
            if (stillCurrent()) downloadGen.remove(itemId)
            throw IOException("Download engine could not start on this phone. ${initError ?: ""}")
        }

        val infoJson = freshInfo(url) ?: diskInfo(context, url)
        val infoFile = infoJson?.let {
            runCatching {
                File(context.cacheDir, "linkora-info-$itemId.json")
                    .apply { writeText(it) }
            }.getOrNull()
        }
        val wantedHeight = if (height > 0) height else heightFromInfo(infoJson, formatId)
        val isYouTube = Platform.fromUrl(normalizeUrl(url)) == Platform.YOUTUBE

        scheduleBackgroundUpdateIfNeeded(context.applicationContext)

        // (playerClient, useCachedInfoJson). First attempt is the fast
        // path; every retry re-extracts fresh - replaying the same
        // cached stream URLs would just 403 again. android_vr goes
        // FIRST among fallbacks: it is the client least gated by
        // PO-token/SABR ("page needs to be reloaded" is a default
        // client error, retrying default fresh second just repeats
        // it). Default fresh stays as the last resort.
        // (playerClient, useCachedInfoJson, forceGenericExtractor)
        val attempts: List<Triple<String?, Boolean, Boolean>> = if (isYouTube) {
            // Default client first (cached info, then fresh extract):
            // player_client overrides CAUSE page-reload/SABR errors on
            // current YouTube; overrides are last resort only.
            listOf(
                Triple(null, infoFile != null, false),
                Triple(null, false, false),
                Triple("android_vr", false, false),
                Triple("tv", false, false),
            )
        } else {
            // Facebook / Instagram / X / Reddit: cached info (fast),
            // then fresh extraction (signed CDN URLs expire and
            // extractors flake), then the generic extractor, which
            // still finds og:video/direct mp4 when a site change
            // breaks the dedicated extractor. Reddit DASH and IG
            // dash video+audio merge via FFmpeg on every attempt.
            listOf(
                Triple(null, infoFile != null, false),
                Triple(null, false, false),
                Triple(null, false, true),
            )
        }

        fun buildRequest(
            client: String?, useInfo: Boolean, generic: Boolean, fallback: Boolean,
        ): YoutubeDLRequest {
            val request = if (useInfo && infoFile != null) {
                YoutubeDLRequest(emptyList<String>())
            } else {
                YoutubeDLRequest(normalizeUrl(url))
            }
            ensureNetworkOptions(request, ytdlpCacheDir(context))
            return request.apply {
                if (useInfo && infoFile != null) {
                    addOption("--load-info-json", infoFile.absolutePath)
                }
                if (client != null) {
                    addOption("--extractor-args", "youtube:player_client=$client")
                }
                if (generic) addOption("--force-generic-extractor")
                addOption("--force-ipv4")
                addOption("--no-playlist")
                addOption("--cache-dir", ytdlpCacheDir(context))
                addOption("--no-warnings")
                addOption("--ignore-config")
                addOption("--newline")
                addOption("--continue")
                // Parallel fragments for DASH/HLS sources (Reddit,
                // X, IG). Chunked HTTP avoids YouTube's
                // single-connection throttling but some FB/IG CDN
                // edges reject ranged chunk requests, so it stays
                // YouTube-only.
                addOption("--concurrent-fragments", "4")
                if (isYouTube) addOption("--http-chunk-size", "10485760")
                addOption("--socket-timeout", "10")
                addOption("--retries", if (fallback) "3" else "10")
                addOption("--fragment-retries", if (fallback) "5" else "10")
                addOption("--retry-sleep", "2")
                addOption("-o", File(dir, "$baseName.%(ext)s").absolutePath)
                if (kind == MediaKind.AUDIO) {
                    addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                    addOption("--extract-audio")
                    if (formatId == "m4a") {
                        // Original AAC track, best quality, no MP3
                        // re-encode.
                        addOption("--audio-format", "m4a")
                        addOption("--audio-quality", "0")
                    } else {
                        val kbps = formatId.removePrefix("mp3-")
                            .toIntOrNull()?.takeIf { it in 32..320 } ?: 320
                        addOption("--audio-format", "mp3")
                        addOption("--audio-quality", "${kbps}K")
                    }
                } else {
                    // Universal fallback ladder, every platform:
                    // exact chosen format -> same-height mp4/avc
                    // (phone-playable) -> same-height anything ->
                    // best mp4/avc -> bestvideo+bestaudio (Reddit/IG
                    // DASH merge) -> progressive best (FB sd/hd, X
                    // http variants, generic og:video). A format
                    // list that changed between resolve and download
                    // therefore still downloads instead of failing.
                    val anyBest = "bestvideo[ext=mp4]+bestaudio[ext=m4a]/" +
                        "bestvideo[vcodec^=avc]+bestaudio/" +
                        "bestvideo+bestaudio/best"
                    val selector = when {
                        formatId.isEmpty() || formatId == "best" -> anyBest
                        wantedHeight > 0 ->
                            "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio/$formatId/" +
                                "bestvideo[height<=$wantedHeight][ext=mp4]+bestaudio[ext=m4a]/" +
                                "bestvideo[height<=$wantedHeight][vcodec^=avc]+bestaudio/" +
                                "bestvideo[height<=$wantedHeight]+bestaudio/" +
                                "best[height<=$wantedHeight]/" + anyBest
                        else ->
                            "$formatId+bestaudio[ext=m4a]/$formatId+bestaudio/$formatId/" +
                                anyBest
                    }
                    addOption("-f", selector)
                    addOption("--merge-output-format", "mp4")
                }
            }
        }

        var lastError: IOException? = null
        try {
            for ((index, attempt) in attempts.withIndex()) {
                if (!stillCurrent()) {
                    throw lastError ?: IOException("Download cancelled.")
                }
                val (client, useInfo, generic) = attempt
                try {
                    var useCachedForCall = useInfo
                    executeWithEngineRetry(
                        context = context,
                        isCancelled = { !stillCurrent() },
                        onBeforeRetry = {
                            useCachedForCall = false
                            synchronized(infoCache) { infoCache.remove(cacheKey(url)) }
                            synchronized(cache) { cache.remove(cacheKey(url)) }
                        },
                    ) {
                        YoutubeDL.getInstance()
                            .execute(
                                buildRequest(client, useCachedForCall, generic, fallback = index > 0),
                                processId(itemId),
                            ) { progress, _, _ ->
                                onProgress(progress.coerceIn(0f, 100f))
                            }
                    }
                    val produced = dir.listFiles()
                        ?.filter { it.isFile && it.name.startsWith("$baseName.") &&
                            !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") &&
                            it.extension.lowercase() in setOf(
                                "mp4", "mkv", "webm", "mov", "m4v", "3gp",
                                "mp3", "m4a", "aac", "opus", "ogg", "wav",
                            ) }
                        ?.maxByOrNull { it.length() }
                    if (produced != null && produced.length() > 0L) return produced
                    lastError = IOException(
                        "Download finished but no file was produced. Try again."
                    )
                    // No file from a "successful" run: another client
                    // may serve a real stream; keep trying.
                    if (index == attempts.lastIndex || !stillCurrent()) throw lastError!!
                } catch (e: Exception) {
                    if (e is IOException && e === lastError) throw e
                    val lower = e.message.orEmpty().lowercase()
                    if (isLinkError(e.message) || "ffmpeg" in lower ||
                        "postprocessing" in lower || "conversion failed" in lower
                    ) {
                        // Merge/convert step died: ffmpeg payload is
                        // broken. Reset everything so next launch
                        // extracts it fresh instead of failing every
                        // download at 100%.
                        resetEngineForNextLaunch(context.applicationContext)
                        throw IOException(
                            "Merging video and audio failed; the engine has been " +
                                "reset. Close Linkora completely, reopen it, and retry."
                        )
                    }
                    lastError = IOException(cleanError(e.message))
                    if (isPermanentError(lastError!!.message) ||
                        index == attempts.lastIndex || !stillCurrent()
                    ) {
                        throw lastError!!
                    }
                    // Evict poisoned cached stream URLs so the next client attempt re-extracts fresh.
                    synchronized(infoCache) { infoCache.remove(cacheKey(url)) }
                    synchronized(cache) { cache.remove(cacheKey(url)) }
                }
            }
            throw lastError ?: IOException("Download failed. Try again.")
        } finally {
            infoFile?.delete()
            if (stillCurrent()) downloadGen.remove(itemId)
        }
    }
}
