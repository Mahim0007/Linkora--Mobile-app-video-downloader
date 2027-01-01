package app.linkora.engine

import android.util.Log
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Multi-platform pure-JVM fast path (1-3 s, zero Python boot) for:
 *  - Reddit (`.json` + `v.redd.it` DASH audio muxing)
 *  - X / Twitter (public FxTwitter JSON API with MP4 variants)
 *  - Instagram / Facebook (embed-first streaming HTML probe with short timeout)
 *  - TikTok (mobile page SSR JSON, watermark-free `playAddr`, cookies carried to CDN)
 *
 * Any missing direct stream, login wall, carousel, or HTTP error throws so
 * [OnDevice] seamlessly falls back to `youtubedl-android` Nightly.
 */
object SocialFastExtractor {

    private const val TAG = "LinkoraFastSocial"
    private const val PLAN_TTL_MS = 30L * 60L * 1000L

    // Chrome-on-Android UA: Instagram/TikTok serve the lighter mobile
    // HTML + SSR JSON to this UA; the desktop UA gets an empty shell.
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    // Fast-probe budgets: a slow/failed probe must give way to the
    // yt-dlp fallback quickly instead of hanging for the shared
    // client's default 60 s read timeout.
    private const val IG_EMBED_TIMEOUT_MS = 2_600L
    private const val IG_CANONICAL_TIMEOUT_MS = 3_400L
    private const val FB_TIMEOUT_MS = 2_800L
    private const val TIKTOK_TIMEOUT_MS = 3_400L

    private const val MAX_IG_BYTES = 900_000
    private const val MAX_FB_BYTES = 700_000
    private const val TIKTOK_MAX_BYTES = 900_000

    private val probeClient: OkHttpClient by lazy {
        NewPipeDownloader.httpClient().newBuilder()
            .callTimeout(4_000L, TimeUnit.MILLISECONDS)
            .connectTimeout(2_200L, TimeUnit.MILLISECONDS)
            .readTimeout(3_800L, TimeUnit.MILLISECONDS)
            .build()
    }

    private val REDDIT_AUDIO_SUFFIXES = listOf(
        "CMAF_AUDIO_128.mp4",
        "DASH_AUDIO_128.mp4",
        "CMAF_AUDIO_64.mp4",
        "DASH_AUDIO_64.mp4",
        "DASH_audio.mp4",
    )

    internal data class SocialVideoTrack(
        val formatId: String,
        val url: String,
        val height: Int,
        val width: Int,
        val bitrateBps: Long,
        val contentLength: Long,
        val audioCandidateUrls: List<String> = emptyList(),
        /** Extra headers required by the CDN (e.g. TikTok needs Cookie + Referer). */
        val requestHeaders: Map<String, String> = emptyMap(),
    )

    internal data class SocialPlan(
        val key: String,
        val platform: Platform,
        val fetchedAtMs: Long,
        val tracks: List<SocialVideoTrack>,
        val media: ResolvedMedia,
    )

    private val planCache = object : LinkedHashMap<String, SocialPlan>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SocialPlan>) =
            size > 24
    }

    fun supports(platform: Platform): Boolean =
        platform == Platform.REDDIT ||
            platform == Platform.X ||
            platform == Platform.INSTAGRAM ||
            platform == Platform.FACEBOOK ||
            platform == Platform.TIKTOK

    fun hasCachedPlan(normalizedUrl: String): Boolean = synchronized(planCache) {
        planCache[normalizedUrl]?.let {
            System.currentTimeMillis() - it.fetchedAtMs < PLAN_TTL_MS
        } == true
    }

    @Throws(Exception::class)
    fun resolve(normalizedUrl: String, platform: Platform): ResolvedMedia {
        synchronized(planCache) {
            planCache[normalizedUrl]?.takeIf {
                System.currentTimeMillis() - it.fetchedAtMs < PLAN_TTL_MS
            }?.let { return it.media }
        }
        val started = System.currentTimeMillis()
        val plan = when (platform) {
            Platform.REDDIT -> resolveReddit(normalizedUrl)
            Platform.X -> resolveX(normalizedUrl)
            Platform.INSTAGRAM -> resolveInstagram(normalizedUrl)
            Platform.FACEBOOK -> resolveFacebook(normalizedUrl)
            Platform.TIKTOK -> resolveTikTok(normalizedUrl)
            else -> throw UnsupportedOperationException("Unsupported fast platform: $platform")
        }
        synchronized(planCache) {
            planCache[normalizedUrl] = plan
        }
        runCatching {
            Log.i(TAG, "$platform fast-resolved ${plan.tracks.size} track(s) in ${System.currentTimeMillis() - started} ms")
        }
        return plan.media
    }

    @Throws(Exception::class)
    fun download(
        itemId: Long,
        normalizedUrl: String,
        platform: Platform,
        kind: MediaKind,
        formatId: String,
        dir: File,
        baseName: String,
        wantedHeight: Int,
        isCancelled: () -> Boolean,
        runFfmpeg: (List<String>) -> Unit,
        onProgress: (Float) -> Unit,
    ): File {
        val plan = synchronized(planCache) {
            planCache[normalizedUrl]?.takeIf {
                System.currentTimeMillis() - it.fetchedAtMs < PLAN_TTL_MS
            }
        } ?: run {
            resolve(normalizedUrl, platform)
            synchronized(planCache) { planCache[normalizedUrl] }
                ?: throw IOException("No fast plan available for $normalizedUrl")
        }

        val track = pickTrack(plan.tracks, formatId, wantedHeight)
            ?: throw IOException("No downloadable fast stream found")

        dir.mkdirs()
        if (kind == MediaKind.AUDIO) {
            val tmpVideo = File(dir, "$baseName.socv.mp4")
            val outExt = if (formatId == "m4a") "m4a" else "mp3"
            val outFile = File(dir, "$baseName.$outExt")
            val audioSourceUrl = findReachableAudioUrl(track.audioCandidateUrls) ?: track.url
            try {
                YouTubeFastExtractor.downloadDirectStream(
                    itemId = itemId,
                    streamUrl = audioSourceUrl,
                    expectedBytes = if (audioSourceUrl == track.url) track.contentLength else 0L,
                    destFile = tmpVideo,
                    isCancelled = isCancelled,
                    headers = track.requestHeaders,
                ) { pct -> onProgress((pct * 0.85f).coerceIn(0f, 85f)) }

                if (isCancelled()) throw IOException("Download cancelled.")
                onProgress(90f)
                if (formatId == "m4a") {
                    runFfmpeg(
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", tmpVideo.absolutePath,
                            "-vn", "-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart",
                            outFile.absolutePath,
                        )
                    )
                } else {
                    val kbps = formatId.removePrefix("mp3-").toIntOrNull()?.takeIf { it in 32..320 } ?: 320
                    runFfmpeg(
                        listOf(
                            "-y", "-hide_banner", "-loglevel", "error",
                            "-i", tmpVideo.absolutePath,
                            "-vn", "-c:a", "libmp3lame", "-b:a", "${kbps}k",
                            outFile.absolutePath,
                        )
                    )
                }
                if (!outFile.isFile || outFile.length() <= 0L) {
                    throw IOException("Audio extraction produced empty file")
                }
                onProgress(100f)
                return outFile
            } finally {
                runCatching { tmpVideo.delete() }
                runCatching { File(tmpVideo.parentFile, tmpVideo.name + ".part").delete() }
            }
        }

        val outFile = File(dir, "$baseName.mp4")
        val audioUrl = if (track.audioCandidateUrls.isNotEmpty()) {
            findReachableAudioUrl(track.audioCandidateUrls)
        } else null

        if (audioUrl == null) {
            YouTubeFastExtractor.downloadDirectStream(
                itemId = itemId,
                streamUrl = track.url,
                expectedBytes = track.contentLength,
                destFile = outFile,
                isCancelled = isCancelled,
                headers = track.requestHeaders,
                onProgress = onProgress,
            )
            onProgress(100f)
            return outFile
        }

        val videoTmp = File(dir, "$baseName.socv.mp4")
        val audioTmp = File(dir, "$baseName.soca.mp4")
        try {
            YouTubeFastExtractor.downloadDirectStream(
                itemId = itemId,
                streamUrl = track.url,
                expectedBytes = track.contentLength,
                destFile = videoTmp,
                isCancelled = isCancelled,
                headers = track.requestHeaders,
            ) { pct -> onProgress((pct * 0.80f).coerceIn(0f, 80f)) }

            YouTubeFastExtractor.downloadDirectStream(
                itemId = itemId,
                streamUrl = audioUrl,
                expectedBytes = 0L,
                destFile = audioTmp,
                isCancelled = isCancelled,
                headers = track.requestHeaders,
            ) { pct -> onProgress((80f + pct * 0.14f).coerceIn(80f, 94f)) }

            if (isCancelled()) throw IOException("Download cancelled.")
            onProgress(96f)

            // Tip #3: try zero-subprocess Android MediaMuxer first, then fall back to FFmpeg.
            val muxedNatively = NativeMuxer.muxMp4(videoTmp, audioTmp, outFile, isCancelled)
            if (!muxedNatively) {
                runCatching { outFile.delete() }
                runFfmpeg(
                    listOf(
                        "-y", "-hide_banner", "-loglevel", "error",
                        "-i", videoTmp.absolutePath,
                        "-i", audioTmp.absolutePath,
                        "-map", "0:v:0", "-map", "1:a:0",
                        "-c", "copy", "-movflags", "+faststart",
                        outFile.absolutePath,
                    )
                )
            }
            if (!outFile.isFile || outFile.length() <= 0L) {
                throw IOException("Social video mux produced empty file")
            }
            onProgress(100f)
            return outFile
        } finally {
            runCatching { videoTmp.delete() }
            runCatching { audioTmp.delete() }
            runCatching { File(videoTmp.parentFile, videoTmp.name + ".part").delete() }
            runCatching { File(audioTmp.parentFile, audioTmp.name + ".part").delete() }
        }
    }

    private fun pickTrack(
        tracks: List<SocialVideoTrack>,
        formatId: String,
        wantedHeight: Int,
    ): SocialVideoTrack? {
        if (tracks.isEmpty()) return null
        if (formatId.isNotEmpty() && formatId != "best") {
            tracks.firstOrNull { it.formatId == formatId }?.let { return it }
        }
        val rank = compareBy<SocialVideoTrack> { it.height }.thenBy { it.bitrateBps }
        if (wantedHeight > 0) {
            tracks.filter { it.height == wantedHeight }.maxWithOrNull(rank)?.let { return it }
            tracks.filter { it.height < wantedHeight }.maxWithOrNull(rank)?.let { return it }
        }
        return tracks.maxWithOrNull(rank)
    }

    private fun findReachableAudioUrl(candidates: List<String>): String? {
        val client = NewPipeDownloader.httpClient()
        for (url in candidates) {
            val ok = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .head()
                    .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
                    .build()
                client.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (ok) return url
        }
        return null
    }

    // ---- Reddit (.json + v.redd.it) ----

    private fun resolveReddit(normalizedUrl: String): SocialPlan {
        val client = NewPipeDownloader.httpClient()
        val jsonUrl = normalizedUrl.trimEnd('/') + ".json?raw_json=1"
        val req = Request.Builder()
            .url(jsonUrl)
            .header("User-Agent", "android:app.linkora:v1.5.0 (by /u/linkora)")
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Reddit JSON HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        return parseRedditJson(normalizedUrl, body)
    }

    internal fun parseRedditJson(normalizedUrl: String, jsonText: String): SocialPlan {
        val arr = JSONArray(jsonText)
        val post = arr.optJSONObject(0)
            ?.optJSONObject("data")
            ?.optJSONArray("children")
            ?.optJSONObject(0)
            ?.optJSONObject("data")
            ?: throw IOException("Reddit post data missing")

        val videoObj = post.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: post.optJSONObject("media")?.optJSONObject("reddit_video")
            ?: post.optJSONArray("crosspost_parent_list")?.optJSONObject(0)
                ?.optJSONObject("secure_media")?.optJSONObject("reddit_video")
            ?: throw IOException("No direct Reddit video in post")

        val fallbackUrl = videoObj.optString("fallback_url").ifBlank {
            throw IOException("Reddit fallback_url missing")
        }
        val duration = videoObj.optLong("duration", 0L).coerceAtLeast(0L)
        val h = videoObj.optInt("height", 0)
        val w = videoObj.optInt("width", 0)
        val effHeight = if (h > 0 && w > 0) minOf(h, w) else h
        val baseDir = fallbackUrl.substringBefore('?').substringBeforeLast('/')
        val hasAudio = !videoObj.optBoolean("is_gif", false)
        val audioCandidates = if (hasAudio && baseDir.startsWith("http")) {
            REDDIT_AUDIO_SUFFIXES.map { "$baseDir/$it" }
        } else emptyList()

        val title = post.optString("title").ifBlank { "Reddit video" }
        val author = post.optString("author").takeIf { it.isNotBlank() }?.let { "u/$it" } ?: "Reddit"
        val thumb = post.optJSONObject("preview")
            ?.optJSONArray("images")?.optJSONObject(0)
            ?.optJSONObject("source")?.optString("url")
            ?.takeIf { it.startsWith("http") }
            ?: post.optString("thumbnail").takeIf { it.startsWith("http") }

        val track = SocialVideoTrack(
            formatId = if (effHeight > 0) "reddit-${effHeight}p" else "reddit-best",
            url = fallbackUrl,
            height = effHeight,
            width = w,
            bitrateBps = videoObj.optLong("bitrate_kbps", 0L) * 1000L,
            contentLength = 0L,
            audioCandidateUrls = audioCandidates,
        )
        return buildPlan(normalizedUrl, Platform.REDDIT, title, author, duration, thumb, listOf(track))
    }

    // ---- X / Twitter (FxTwitter public JSON API) ----

    internal fun extractXStatusId(url: String): String? =
        Regex("""(?i)(?:x|twitter)\.com/[^/\s]+/status/(\d+)""")
            .find(url)?.groupValues?.getOrNull(1)

    private fun resolveX(normalizedUrl: String): SocialPlan {
        val statusId = extractXStatusId(normalizedUrl)
            ?: throw IOException("No X/Twitter status id in URL")
        val client = NewPipeDownloader.httpClient()
        val req = Request.Builder()
            .url("https://api.fxtwitter.com/status/$statusId")
            .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("FxTwitter HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        return parseFxTwitterJson(normalizedUrl, body)
    }

    internal fun parseFxTwitterJson(normalizedUrl: String, jsonText: String): SocialPlan {
        val root = JSONObject(jsonText)
        val tweet = root.optJSONObject("tweet") ?: throw IOException("Tweet object missing")
        val videos = tweet.optJSONObject("media")?.optJSONArray("videos")
            ?: throw IOException("No video in X post")
        if (videos.length() == 0) throw IOException("Empty X video list")

        val video = videos.optJSONObject(0) ?: throw IOException("Invalid X video entry")
        val duration = video.optDouble("duration", 0.0).toLong().coerceAtLeast(0L)
        val thumb = video.optString("thumbnail_url").takeIf { it.startsWith("http") }
        val author = tweet.optJSONObject("author")?.let { a ->
            a.optString("screen_name").takeIf { it.isNotBlank() }?.let { "@$it" }
                ?: a.optString("name").takeIf { it.isNotBlank() }
        } ?: "X"
        val title = tweet.optString("text").replace('\n', ' ').trim()
            .take(80).ifBlank { "Video by $author" }

        val tracks = mutableListOf<SocialVideoTrack>()
        val formatsArr = video.optJSONArray("formats")
        if (formatsArr != null) {
            for (i in 0 until formatsArr.length()) {
                val f = formatsArr.optJSONObject(i) ?: continue
                val url = f.optString("url")
                val container = f.optString("container", "mp4").lowercase()
                if (!url.startsWith("http") || (container != "mp4" && !url.contains(".mp4"))) continue
                val bitrate = f.optLong("bitrate", 0L)
                val dims = Regex("""/(\d{2,4})x(\d{2,4})/""").find(url)
                val w = dims?.groupValues?.getOrNull(1)?.toIntOrNull() ?: video.optInt("width", 0)
                val h = dims?.groupValues?.getOrNull(2)?.toIntOrNull() ?: video.optInt("height", 0)
                val eff = if (h > 0 && w > 0) minOf(h, w) else h
                tracks += SocialVideoTrack(
                    formatId = "x-${eff}p-$i",
                    url = url,
                    height = eff,
                    width = w,
                    bitrateBps = bitrate,
                    contentLength = if (bitrate > 0L && duration > 0L) (bitrate * duration) / 8L else 0L,
                )
            }
        }
        if (tracks.isEmpty()) {
            val direct = video.optString("url")
            if (!direct.startsWith("http")) throw IOException("No direct MP4 URL in X post")
            val w = video.optInt("width", 0)
            val h = video.optInt("height", 0)
            val eff = if (h > 0 && w > 0) minOf(h, w) else h
            tracks += SocialVideoTrack(
                formatId = "x-best",
                url = direct,
                height = eff,
                width = w,
                bitrateBps = 0L,
                contentLength = 0L,
            )
        }
        return buildPlan(normalizedUrl, Platform.X, title, author, duration, thumb, tracks)
    }

    // ---- Instagram / Facebook (embed-first streaming HTML probe; yt-dlp handles login/complex pages) ----

    private data class ProbePage(
        val html: String,
        val chainHeaders: List<Headers>,
    )

    /**
     * Streams a page with a hard per-call timeout and stops reading as soon
     * as one of [stopMarkers] is seen (plus one extra chunk so a value that
     * straddles the chunk boundary is still complete). The body is decoded
     * once as UTF-8 at the end; marker scanning uses raw bytes (ASCII-safe)
     * so a multi-byte character split across chunks cannot corrupt it.
     */
    private fun fetchHtmlLimited(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        stopMarkers: List<String>,
        maxBytes: Int,
    ): ProbePage {
        val builder = Request.Builder().url(url)
        headers.forEach { (key, value) -> builder.header(key, value) }
        val call = probeClient.newCall(builder.build())
        call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        val started = System.currentTimeMillis()
        call.execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty body")
            val chain = generateSequence(resp) { it.priorResponse }
                .map { it.headers }
                .toList()
            val source = body.source()
            val bytes = ByteArrayOutputStream(64 * 1024)
            val window = StringBuilder()
            val chunk = ByteArray(16 * 1024)
            var total = 0
            var markersHit = stopMarkers.isEmpty()
            var extraAfterHit = 0
            while (total < maxBytes) {
                val read = source.read(chunk, 0, minOf(chunk.size, maxBytes - total))
                if (read <= 0) break
                bytes.write(chunk, 0, read)
                total += read
                if (!markersHit) {
                    window.append(String(chunk, 0, read, Charsets.ISO_8859_1))
                    if (stopMarkers.any { window.contains(it) }) markersHit = true
                    if (window.length > 65_536) window.delete(0, window.length - 32_768)
                } else if (stopMarkers.isNotEmpty()) {
                    extraAfterHit += read
                    if (extraAfterHit >= 24_576) break
                }
            }
            Log.i(
                TAG,
                "probe ${url.substringBefore('?')} -> $total bytes in " +
                    "${System.currentTimeMillis() - started} ms",
            )
            return ProbePage(String(bytes.toByteArray(), Charsets.UTF_8), chain)
        }
    }

    /** Collects `Set-Cookie` name=value pairs from the whole redirect chain. */
    private fun cookieHeaderFrom(chain: List<Headers>): String {
        val pairs = LinkedHashMap<String, String>()
        for (headers in chain) {
            for (raw in headers.values("Set-Cookie")) {
                val first = raw.substringBefore(';')
                val name = first.substringBefore('=').trim()
                val value = first.substringAfter('=', "").trim()
                if (name.isNotEmpty() && value.isNotEmpty() &&
                    name.length <= 64 && value.length <= 2048
                ) {
                    pairs[name] = value
                }
            }
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun extractInstagramShortcode(url: String): String? =
        Regex("""(?i)instagram\.com/(?:reel|reels|p|tv)/([A-Za-z0-9_-]{5,20})""")
            .find(url)?.groupValues?.getOrNull(1)

    /**
     * Instagram fast probe (target 1-3 s):
     *  1. `/embed/captioned/` page — a few dozen KB, usually contains
     *     `video_url` / `video_versions` without a login wall. Read with
     *     early exit as soon as the video JSON appears.
     *  2. Canonical post page as fallback, also streamed with early exit.
     * Both probes use a hard 2.6-3.4 s call timeout so a failure hands
     * over to yt-dlp quickly instead of hanging on the 60 s default.
     */
    private fun resolveInstagram(normalizedUrl: String): SocialPlan {
        val shortcode = extractInstagramShortcode(normalizedUrl)
            ?: throw IOException("No Instagram post id in URL")
        val kind = if (Regex("""(?i)instagram\.com/(?:reel|reels)/""")
                .containsMatchIn(normalizedUrl)
        ) "reel" else "p"
        val embedUrl = "https://www.instagram.com/$kind/$shortcode/embed/captioned/"
        val headers = mapOf(
            "User-Agent" to MOBILE_UA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
        )
        val markers = listOf("\"video_url\"", "\"video_versions\"", "og:video")

        // 1) Embed page first.
        val embedStarted = System.currentTimeMillis()
        val embed = runCatching {
            fetchHtmlLimited(embedUrl, headers, IG_EMBED_TIMEOUT_MS, markers, MAX_IG_BYTES)
        }.getOrNull()
        if (embed != null) {
            val embedMs = System.currentTimeMillis() - embedStarted
            val parsed = runCatching {
                parseOgVideoHtml(normalizedUrl, Platform.INSTAGRAM, embed.html)
            }.getOrNull()
            if (parsed != null) {
                Log.i(TAG, "IG embed probe resolved in $embedMs ms (${embed.html.length} chars)")
                return parsed
            }
            Log.i(TAG, "IG embed probe had no direct stream ($embedMs ms); trying canonical page")
        } else {
            Log.i(TAG, "IG embed probe failed in ${System.currentTimeMillis() - embedStarted} ms")
        }

        // 2) Canonical page fallback, still streamed with early exit.
        val canonicalStarted = System.currentTimeMillis()
        val canonical = fetchHtmlLimited(
            normalizedUrl,
            headers + ("User-Agent" to NewPipeDownloader.DEFAULT_USER_AGENT),
            IG_CANONICAL_TIMEOUT_MS,
            markers,
            MAX_IG_BYTES,
        )
        Log.i(TAG, "IG canonical probe fetched in ${System.currentTimeMillis() - canonicalStarted} ms")
        return parseOgVideoHtml(normalizedUrl, Platform.INSTAGRAM, canonical.html)
    }

    private fun resolveFacebook(normalizedUrl: String): SocialPlan {
        val headers = mapOf(
            "User-Agent" to NewPipeDownloader.DEFAULT_USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "none",
        )
        val markers = listOf(
            "browser_native_hd_url", "browser_native_sd_url",
            "playable_url_quality_hd", "hd_src", "og:video",
        )
        val started = System.currentTimeMillis()
        val page = fetchHtmlLimited(normalizedUrl, headers, FB_TIMEOUT_MS, markers, MAX_FB_BYTES)
        Log.i(TAG, "FB probe fetched ${page.html.length} chars in ${System.currentTimeMillis() - started} ms")
        return parseOgVideoHtml(normalizedUrl, Platform.FACEBOOK, page.html)
    }

    // ---- TikTok (mobile SSR JSON; playAddr is watermark-free) ----

    internal fun extractTikTokVideoId(url: String): String? =
        // `@` may be empty in the lightweight `/@/video/<id>?_r=1` page URL.
        Regex("""(?i)tiktok\.com/(?:@[^/\s]*/)?video/(\d{15,22})""")
            .find(url)?.groupValues?.getOrNull(1)
            ?: Regex("""(?i)tiktok\.com/v/(\d{15,22})\.html""")
                .find(url)?.groupValues?.getOrNull(1)

    /**
     * TikTok fast probe. The lightest mobile page with SSR data is
     * `https://www.tiktok.com/@/video/<id>?_r=1` (~330 KB raw, ~70 KB gzip)
     * and short links (`vt.`/`vm.`/`/t/`) are followed via redirect. The
     * watermark-free URL comes from `video.playAddr`; `downloadAddr` is the
     * watermarked "save video" file and is deliberately ignored.
     *
     * TikTok's CDN rejects stream requests unless they carry the cookies
     * set by the page response (ttwid / tt_chain_token / msToken) plus a
     * `Referer: https://www.tiktok.com/`, so those are captured here and
     * attached to the plan's tracks for the fast downloader.
     */
    private fun resolveTikTok(normalizedUrl: String): SocialPlan {
        val headers = mapOf(
            "User-Agent" to MOBILE_UA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9",
        )
        val id = extractTikTokVideoId(normalizedUrl)
        val pageUrl = if (id != null) "https://www.tiktok.com/@/video/$id?_r=1" else normalizedUrl
        val started = System.currentTimeMillis()
        val page = fetchHtmlLimited(pageUrl, headers, TIKTOK_TIMEOUT_MS, emptyList(), TIKTOK_MAX_BYTES)
        val cookie = cookieHeaderFrom(page.chainHeaders)
        val downloadHeaders = buildMap {
            put("Referer", "https://www.tiktok.com/")
            put("User-Agent", MOBILE_UA)
            if (cookie.isNotBlank()) put("Cookie", cookie)
        }
        val plan = parseTikTokHtml(normalizedUrl, page.html, downloadHeaders)
        Log.i(
            TAG,
            "TikTok probe+parse took ${System.currentTimeMillis() - started} ms " +
                "(tracks=${plan.tracks.size}, cookies=${downloadHeaders.containsKey("Cookie")})",
        )
        return plan
    }

    internal fun parseTikTokHtml(
        normalizedUrl: String,
        html: String,
        requestHeaders: Map<String, String> = emptyMap(),
    ): SocialPlan {
        val json = extractTikTokRehydrationJson(html)
            ?: throw IOException("TikTok page data missing")
        val scope = JSONObject(json).optJSONObject("__DEFAULT_SCOPE__")
            ?: throw IOException("TikTok scope missing")
        val item = findTikTokItem(scope) ?: throw IOException("TikTok item missing")
        val video = item.optJSONObject("video") ?: throw IOException("TikTok video missing")
        val playUrl = video.optString("playAddr").takeIf { it.startsWith("http") }
            ?: throw IOException("TikTok watermark-free stream missing")
        val title = item.optString("desc").replace('\n', ' ').trim().take(80)
            .ifBlank { "TikTok video" }
        val authorObj = item.optJSONObject("author")
        val author = authorObj?.optString("uniqueId").orEmpty().ifBlank {
            authorObj?.optString("nickname").orEmpty()
        }.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "TikTok"
        val duration = video.optLong("duration", 0L).coerceAtLeast(0L)
        val w = video.optInt("width", 0)
        val h = video.optInt("height", 0)
        val eff = if (w > 0 && h > 0) minOf(w, h) else maxOf(w, h)
        val thumb = video.optString("originCover").takeIf { it.startsWith("http") }
            ?: video.optString("cover").takeIf { it.startsWith("http") }

        val tracks = mutableListOf<SocialVideoTrack>()
        val bitrates = video.optJSONArray("bitrateInfo")
        if (bitrates != null) {
            for (i in 0 until bitrates.length()) {
                val br = bitrates.optJSONObject(i) ?: continue
                val addrs = br.optJSONArray("PlayAddr") ?: continue
                for (j in 0 until addrs.length()) {
                    val addr = addrs.optJSONObject(j) ?: continue
                    val u = addr.optString("Uri", addr.optString("url", ""))
                        .replace("\\/", "/")
                    if (!u.startsWith("http")) continue
                    val bw = addr.optInt("Width", addr.optInt("width", 0))
                    val bh = addr.optInt("Height", addr.optInt("height", 0))
                    val e = if (bw > 0 && bh > 0) minOf(bw, bh) else maxOf(bw, bh)
                    tracks += SocialVideoTrack(
                        formatId = if (e > 0) "tiktok-${e}p" else "tiktok-best",
                        url = u,
                        height = e,
                        width = maxOf(bw, bh),
                        bitrateBps = br.optLong("Bitrate", 0L).coerceAtLeast(0L),
                        contentLength = addr.optLong("DataSize", 0L).coerceAtLeast(0L),
                        requestHeaders = requestHeaders,
                    )
                }
            }
        }
        if (tracks.isEmpty() || tracks.none { it.height == eff }) {
            tracks.add(
                0,
                SocialVideoTrack(
                    formatId = if (eff > 0) "tiktok-${eff}p" else "tiktok-best",
                    url = playUrl,
                    height = eff,
                    width = maxOf(w, h),
                    bitrateBps = 0L,
                    contentLength = 0L,
                    requestHeaders = requestHeaders,
                ),
            )
        }
        return buildPlan(normalizedUrl, Platform.TIKTOK, title, author, duration, thumb, tracks)
    }

    private fun extractTikTokRehydrationJson(html: String): String? {
        val marker = html.indexOf("__UNIVERSAL_DATA_FOR_REHYDRATION__")
        if (marker < 0) return null
        val start = html.indexOf('>', marker)
        if (start < 0) return null
        val end = html.indexOf("</script>", start + 1)
        if (end < 0) return null
        return html.substring(start + 1, end).trim()
    }

    private fun findTikTokItem(scope: JSONObject): JSONObject? {
        for (key in listOf("webapp.video-detail", "webapp.reflow.video.detail")) {
            val v = scope.optJSONObject(key) ?: continue
            (v.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
                ?: v.optJSONObject("itemStruct"))?.let { return it }
        }
        // Scope keys differ between TikTok builds (web vs reflow).
        for (key in scope.keys()) {
            val v = scope.optJSONObject(key) ?: continue
            v.optJSONObject("itemInfo")?.optJSONObject("itemStruct")?.let { return it }
            v.optJSONObject("itemStruct")?.let { return it }
        }
        return null
    }

    private fun unescapeJsonUrl(raw: String): String {
        val unescaped = raw
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("&#x2F;", "/")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
        return Regex("""\\u([0-9a-fA-F]{4})""").replace(unescaped) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
    }

    internal fun parseOgVideoHtml(
        normalizedUrl: String,
        platform: Platform,
        html: String,
    ): SocialPlan {
        fun meta(property: String): String? {
            val regex = Regex(
                """<meta[^>]+(?:property|name)=["']$property["'][^>]+content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE,
            )
            val alt = Regex(
                """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$property["']""",
                RegexOption.IGNORE_CASE,
            )
            val raw = (regex.find(html) ?: alt.find(html))?.groupValues?.getOrNull(1) ?: return null
            return unescapeJsonUrl(raw)
        }

        fun jsonStringField(vararg keys: String): String? {
            for (k in keys) {
                val m = Regex(""""$k"\s*:\s*"(https?:[^"\\]*(?:\\.[^"\\]*)*)"""").find(html)
                val url = m?.groupValues?.getOrNull(1)?.let { unescapeJsonUrl(it) }
                if (!url.isNullOrBlank() && url.startsWith("http")) return url
            }
            return null
        }

        val title = meta("og:title")?.take(100)?.ifBlank { null } ?: "${platform.label} video"
        val thumb = meta("og:image")?.takeIf { it.startsWith("http") } ?: run {
            Regex(""""display_url"\s*:\s*"((?:[^"\\]|\\.)+)"""").find(html)
                ?.groupValues?.getOrNull(1)?.let { unescapeJsonUrl(it) }
                ?.takeIf { it.startsWith("http") }
        }
        val author = if (platform == Platform.INSTAGRAM) {
            Regex(""""owner"\s*:\s*\{[^{}]{0,160}?"username"\s*:\s*"([^"]{1,40})"""")
                .find(html)?.groupValues?.getOrNull(1)?.let { "@$it" }
                ?: platform.label
        } else platform.label
        val tracks = mutableListOf<SocialVideoTrack>()

        if (platform == Platform.FACEBOOK) {
            val hdUrl = jsonStringField("browser_native_hd_url", "playable_url_quality_hd", "hd_src_no_ratelimit", "hd_src")
            val sdUrl = jsonStringField("browser_native_sd_url", "playable_url", "sd_src_no_ratelimit", "sd_src")
            if (hdUrl != null) {
                tracks += SocialVideoTrack("fb-720p", hdUrl, height = 720, width = 1280, bitrateBps = 2_500_000L, contentLength = 0L)
            }
            if (sdUrl != null && sdUrl != hdUrl) {
                tracks += SocialVideoTrack("fb-480p", sdUrl, height = 480, width = 854, bitrateBps = 1_000_000L, contentLength = 0L)
            }
        } else if (platform == Platform.INSTAGRAM) {
            // Newer IG pages expose `video_versions` with real dimensions
            // (multiple heights); older/embed pages only `video_url`.
            val versions = Regex(""""video_versions"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1)
            if (versions != null) {
                for (obj in Regex("""\{[^{}]*}""").findAll(versions)) {
                    val o = obj.value
                    val u = Regex(""""url"\s*:\s*"((?:[^"\\]|\\.)+)"""")
                        .find(o)?.groupValues?.getOrNull(1)?.let { unescapeJsonUrl(it) }
                    if (u.isNullOrBlank() || !u.startsWith("http") ||
                        !u.contains(".mp4", ignoreCase = true)
                    ) continue
                    if (tracks.any { it.url == u }) continue
                    val vw = Regex(""""width"\s*:\s*(\d+)""").find(o)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    val vh = Regex(""""height"\s*:\s*(\d+)""").find(o)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    val eff = if (vw > 0 && vh > 0) minOf(vw, vh) else maxOf(vw, vh)
                    tracks += SocialVideoTrack(
                        formatId = if (eff > 0) "ig-${eff}p" else "ig-best",
                        url = u,
                        height = eff,
                        width = maxOf(vw, vh),
                        bitrateBps = 0L,
                        contentLength = 0L,
                    )
                }
            }
            if (tracks.isEmpty()) {
                val igUrl = jsonStringField("video_url")
                if (igUrl != null && igUrl.contains(".mp4", ignoreCase = true)) {
                    val vh = meta("og:video:height")?.toIntOrNull() ?: 0
                    val vw = meta("og:video:width")?.toIntOrNull() ?: 0
                    val eff = if (vw > 0 && vh > 0) minOf(vw, vh) else vh
                    tracks += SocialVideoTrack(
                        formatId = if (eff > 0) "ig-${eff}p" else "ig-best",
                        url = igUrl,
                        height = eff,
                        width = vw,
                        bitrateBps = 0L,
                        contentLength = 0L,
                    )
                }
            }
        }

        if (tracks.isEmpty()) {
            val videoUrl = meta("og:video:secure_url") ?: meta("og:video")
                ?: throw IOException("No direct video URL on ${platform.label} page")
            if (!videoUrl.startsWith("http") || !videoUrl.contains(".mp4", ignoreCase = true)) {
                throw IOException("${platform.label} og:video is not a direct MP4")
            }
            val h = meta("og:video:height")?.toIntOrNull() ?: 0
            val w = meta("og:video:width")?.toIntOrNull() ?: 0
            val eff = if (h > 0 && w > 0) minOf(h, w) else h
            tracks += SocialVideoTrack(
                formatId = if (eff > 0) "${platform.name.lowercase()}-${eff}p" else "best",
                url = videoUrl,
                height = eff,
                width = w,
                bitrateBps = 0L,
                contentLength = 0L,
            )
        }

        return buildPlan(normalizedUrl, platform, title, author, 0L, thumb, tracks)
    }

    private fun buildPlan(
        key: String,
        platform: Platform,
        title: String,
        author: String,
        durationSec: Long,
        thumb: String?,
        tracks: List<SocialVideoTrack>,
    ): SocialPlan {
        val byHeight = tracks.groupBy { it.height }
        val sortedHeights = byHeight.keys.sortedDescending()
        val recommendedHeight = sortedHeights.firstOrNull { it in 720..1080 } ?: sortedHeights.firstOrNull() ?: 0

        val formats = mutableListOf<FormatOption>()
        for (height in sortedHeights) {
            val pick = byHeight[height].orEmpty().maxByOrNull { it.bitrateBps } ?: continue
            val isRec = height == recommendedHeight
            val label = if (height > 0) {
                val tier = when {
                    height >= 1080 -> "Full HD"
                    height >= 720 -> "HD"
                    height >= 480 -> "SD"
                    else -> "Standard"
                }
                "${height}p \u00b7 $tier"
            } else {
                "Best quality"
            }
            val detail = buildString {
                if (height > 0) append("${height}p \u00b7 ")
                append("MP4")
                if (isRec) append(" \u00b7 Recommended")
            }
            formats += FormatOption(
                formatId = pick.formatId,
                kind = MediaKind.VIDEO,
                label = label,
                detail = detail,
                sizeBytes = pick.contentLength,
                ext = "mp4",
                recommended = isRec,
            )
        }

        fun audioSize(kbps: Int) = if (durationSec > 0L) durationSec * kbps * 1000L / 8L else 0L
        formats += FormatOption("mp3-320", MediaKind.AUDIO, "MP3 \u00b7 320 kbps",
            "Studio audio \u00b7 Recommended", audioSize(320), "mp3", recommended = true)
        formats += FormatOption("mp3-128", MediaKind.AUDIO, "MP3 \u00b7 128 kbps",
            "Small file", audioSize(128), "mp3")
        formats += FormatOption("m4a", MediaKind.AUDIO, "M4A \u00b7 Original",
            "Apple native \u00b7 AAC", audioSize(128), "m4a")

        val media = ResolvedMedia(
            url = key,
            platform = platform,
            title = title,
            author = author,
            durationSec = durationSec,
            thumbnailUrl = thumb,
            formats = formats,
        )
        return SocialPlan(
            key = key,
            platform = platform,
            fetchedAtMs = System.currentTimeMillis(),
            tracks = tracks,
            media = media,
        )
    }
}
