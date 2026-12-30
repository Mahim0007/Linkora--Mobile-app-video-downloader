package app.linkora.net

import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.Prefs
import app.linkora.data.ResolvedMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class ResolveResult {
    data class Ok(val media: ResolvedMedia) : ResolveResult()
    data class Error(val kind: Kind, val message: String) : ResolveResult()
    enum class Kind { INVALID, PRIVATE, OFFLINE, SERVER_BUSY, UNKNOWN }
}

/**
 * Talks to the Linkora backend (FastAPI + yt-dlp). The heavy extraction and
 * MP3 conversion happen server-side so low-end phones stay smooth.
 * If no server URL is configured yet, a local demo resolver returns the
 * design's sample formats so the whole UI flow can be tested end to end.
 */
class Api(private val prefs: Prefs) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Only an https:// server is ever contacted; anything else (including
     *  a typed http:// URL) is ignored and the app stays in demo mode. */
    private fun base(): String =
        prefs.serverUrl.takeIf { it.startsWith("https://") } ?: ""

    suspend fun resolve(url: String): ResolveResult = withContext(Dispatchers.IO) {
        val platform = Platform.fromUrl(url)
        if (platform == Platform.UNKNOWN) {
            return@withContext ResolveResult.Error(
                ResolveResult.Kind.INVALID,
                "Paste a valid YouTube, Instagram, Facebook, X, or Reddit video link."
            )
        }
        if (base().isEmpty()) return@withContext ResolveResult.Ok(demoResolve(url, platform))
        try {
            val body = JSONObject().put("url", url).toString()
                .toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("${base()}/api/resolve")
                .header("X-Device-Id", prefs.deviceId)
                .apply { prefs.accessToken?.let { header("Authorization", "Bearer $it") } }
                .post(body).build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                when {
                    resp.code == 429 || resp.code == 503 -> ResolveResult.Error(
                        ResolveResult.Kind.SERVER_BUSY,
                        "High extraction traffic at the moment. Your link is kept ready."
                    )
                    resp.code == 403 || resp.code == 404 -> ResolveResult.Error(
                        ResolveResult.Kind.PRIVATE,
                        "This video is private, age-locked, or removed by its creator."
                    )
                    !resp.isSuccessful -> ResolveResult.Error(
                        ResolveResult.Kind.UNKNOWN, "Server error (${resp.code}). Try again."
                    )
                    else -> ResolveResult.Ok(parseResolved(url, platform, JSONObject(text)))
                }
            }
        } catch (e: IOException) {
            ResolveResult.Error(
                ResolveResult.Kind.OFFLINE,
                "You appear to be offline. Reconnect to Wi-Fi or mobile data."
            )
        }
    }

    private fun parseResolved(url: String, platform: Platform, j: JSONObject): ResolvedMedia {
        val formats = mutableListOf<FormatOption>()
        fun addAll(arrayName: String, kind: MediaKind) {
            val arr = j.optJSONArray(arrayName) ?: return
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val height = f.optInt("height", 0)
                val detail = when {
                    kind == MediaKind.AUDIO ->
                        f.optInt("bitrate_kbps", 0).takeIf { it > 0 }
                            ?.let { "$it kbps" } ?: "Original audio"
                    height > 0 -> buildString {
                        append("${height}p")
                        f.optInt("fps", 0).takeIf { it > 0 }?.let { append(" · ${it}fps") }
                        if (f.optBoolean("recommended")) append(" · Recommended")
                    }
                    else -> f.optString("ext", "mp4").uppercase()
                }
                formats += FormatOption(
                    formatId = f.optString("format_id"),
                    kind = kind,
                    label = f.optString("label"),
                    detail = detail,
                    sizeBytes = f.optLong("filesize", 0),
                    ext = f.optString("ext", if (kind == MediaKind.AUDIO) "mp3" else "mp4"),
                    recommended = f.optBoolean("recommended"),
                )
            }
        }
        addAll("video_formats", MediaKind.VIDEO)
        addAll("audio_formats", MediaKind.AUDIO)
        return ResolvedMedia(
            url = url, platform = platform,
            title = j.optString("title", "Untitled"),
            author = j.optString("uploader").ifEmpty { platform.label },
            durationSec = j.optLong("duration_seconds", 0),
            thumbnailUrl = j.optString("thumbnail").ifEmpty { null },
            formats = formats,
        )
    }

    /**
     * Ask the server to prepare the file, then poll the job (with the same
     * device/auth identity — the server only lets the job's creator poll)
     * until it is ready. Returns the signed download URL.
     */
    suspend fun createJob(url: String, format: FormatOption): String = withContext(Dispatchers.IO) {
        if (base().isEmpty()) return@withContext "" // demo mode: engine simulates
        fun authed(builder: Request.Builder): Request.Builder = builder
            .header("X-Device-Id", prefs.deviceId)
            .apply { prefs.accessToken?.let { header("Authorization", "Bearer $it") } }

        val body = JSONObject()
            .put("url", url).put("format_id", format.formatId)
            .put("kind", if (format.kind == MediaKind.AUDIO) "audio" else "video")
            .toString().toRequestBody("application/json".toMediaType())
        val jobId = http.newCall(
            authed(Request.Builder().url("${base()}/api/jobs")).post(body).build()
        ).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Server busy or link rejected (${resp.code}).")
            JSONObject(resp.body?.string().orEmpty()).optString("job_id")
        }
        if (jobId.isEmpty()) throw IOException("Server did not accept the download.")

        // Poll for up to ~30 minutes (large files queue server-side).
        repeat(360) {
            val view = http.newCall(
                authed(Request.Builder().url("${base()}/api/jobs/$jobId")).get().build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Lost track of the download (${resp.code}).")
                JSONObject(resp.body?.string().orEmpty())
            }
            when (view.optString("status")) {
                "ready" -> {
                    val path = view.optString("download_url")
                    if (path.isEmpty()) throw IOException("Download link missing.")
                    return@withContext if (path.startsWith("https://")) path else base() + path
                }
                "failed", "expired" ->
                    throw IOException(view.optString("error").ifEmpty { "Download failed on the server." })
                else -> delay(5_000)
            }
        }
        throw IOException("Download is taking too long. Try again later.")
    }

    suspend fun auth(path: String, email: String, password: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (base().isEmpty()) {
                // No server configured: do not fake a login. Guest mode
                // still works; accounts need the real backend.
                return@withContext Result.failure(
                    IOException("Accounts need the Linkora server. Continue as guest for now.")
                )
            }
            try {
                val body = JSONObject().put("email", email).put("password", password)
                    .toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url("${base()}/api/auth/$path")
                    .header("X-Device-Id", prefs.deviceId).post(body).build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = runCatching { JSONObject(text).optString("detail") }
                            .getOrNull()?.ifEmpty { null } ?: "Sign in failed (${resp.code})"
                        return@withContext Result.failure(IOException(msg))
                    }
                    val j = JSONObject(text)
                    prefs.accessToken = j.optString("access_token").ifEmpty { null }
                    prefs.refreshToken = j.optString("refresh_token").ifEmpty { null }
                    prefs.userEmail = email
                    Result.success(email)
                }
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    private fun demoResolve(url: String, platform: Platform): ResolvedMedia {
        val (title, author, dur) = when (platform) {
            Platform.INSTAGRAM -> Triple("Morning pour-over ritual at 7am", "@kissa.kyoto", 42L)
            Platform.FACEBOOK -> Triple("Old Dhaka Night Market — Street Food", "Dhaka Food Trails", 256L)
            Platform.X -> Triple("Tactile Hardware UI Motion Study", "@designcraft", 72L)
            Platform.REDDIT -> Triple("16mm Kodak Film Grain Test in Rain", "r/cinematography", 158L)
            else -> Triple("Tokyo Rain in 35mm — Leica Q3", "Kenji Mori", 868L)
        }
        return ResolvedMedia(
            url = url, platform = platform, title = title, author = author,
            durationSec = dur, thumbnailUrl = null,
            formats = listOf(
                FormatOption("v2160", MediaKind.VIDEO, "4K Ultra HD", "2160p · 60fps · HDR", 318_000_000, "mp4"),
                FormatOption("v1080", MediaKind.VIDEO, "Full HD", "1080p · 60fps · Recommended", 142_000_000, "mp4", true),
                FormatOption("v720", MediaKind.VIDEO, "Standard HD", "720p · 30fps · Fast save", 68_000_000, "mp4"),
                FormatOption("v360", MediaKind.VIDEO, "Data saver", "360p · MP4", 18_000_000, "mp4"),
                FormatOption("a320", MediaKind.AUDIO, "MP3 · 320 kbps", "Studio audio", 12_400_000, "mp3", true),
                FormatOption("a256", MediaKind.AUDIO, "M4A · 256 kbps", "Apple native", 9_800_000, "m4a"),
                FormatOption("a128", MediaKind.AUDIO, "MP3 · 128 kbps", "Small file", 4_900_000, "mp3"),
            ),
        )
    }
}
