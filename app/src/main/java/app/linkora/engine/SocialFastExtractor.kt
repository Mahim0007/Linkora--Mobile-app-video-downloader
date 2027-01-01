package app.linkora.engine

import android.util.Log
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.ResolvedMedia
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Multi-platform pure-JVM fast path (1-2 s, zero Python boot) for:
 *  - Reddit (`.json` + `v.redd.it` DASH audio muxing)
 *  - X / Twitter (public FxTwitter JSON API with MP4 variants)
 *  - Instagram / Facebook (lightweight `og:video` probe with short timeout)
 *
 * Any missing direct stream, login wall, carousel, or HTTP error throws so
 * [OnDevice] seamlessly falls back to `youtubedl-android` Nightly.
 */
object SocialFastExtractor {

    private const val TAG = "LinkoraFastSocial"
    private const val PLAN_TTL_MS = 30L * 60L * 1000L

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
            platform == Platform.FACEBOOK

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
            Platform.INSTAGRAM, Platform.FACEBOOK -> resolveMetaOgVideo(normalizedUrl, platform)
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
            ) { pct -> onProgress((pct * 0.80f).coerceIn(0f, 80f)) }

            YouTubeFastExtractor.downloadDirectStream(
                itemId = itemId,
                streamUrl = audioUrl,
                expectedBytes = 0L,
                destFile = audioTmp,
                isCancelled = isCancelled,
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

    // ---- Instagram / Facebook (fast HTML/JSON probe; yt-dlp handles login/complex pages) ----

    private fun resolveMetaOgVideo(normalizedUrl: String, platform: Platform): SocialPlan {
        val client = NewPipeDownloader.httpClient()
        val req = Request.Builder()
            .url(normalizedUrl)
            .header("User-Agent", NewPipeDownloader.DEFAULT_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .build()
        val html = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("${platform.label} HTTP ${resp.code}")
            resp.body?.string().orEmpty().take(1_200_000)
        }
        return parseOgVideoHtml(normalizedUrl, platform, html)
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
        val thumb = meta("og:image")?.takeIf { it.startsWith("http") }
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
            val igUrl = jsonStringField("video_url")
            if (igUrl != null && igUrl.contains(".mp4", ignoreCase = true)) {
                tracks += SocialVideoTrack("ig-best", igUrl, height = 720, width = 0, bitrateBps = 0L, contentLength = 0L)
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

        return buildPlan(normalizedUrl, platform, title, platform.label, 0L, thumb, tracks)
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
