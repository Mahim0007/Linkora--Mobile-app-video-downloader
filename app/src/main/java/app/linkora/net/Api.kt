package app.linkora.net

import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import android.os.Build
import android.util.Base64
import app.linkora.data.Prefs
import app.linkora.data.ResolvedMedia
import app.linkora.data.youtubeThumbnailUrl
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

/** One signed-in device, from GET /api/me/sessions. */
data class SessionInfo(
    val sessionId: String,
    val deviceName: String,
    val ip: String,
    val createdAtSec: Long,
    val lastUsedAtSec: Long,
    val current: Boolean,
)

/** One row of the user's own login history. */
data class LoginEventInfo(
    val event: String,
    val deviceName: String,
    val ip: String,
    val createdAtSec: Long,
)

data class AccountActivity(
    val sessions: List<SessionInfo>,
    val events: List<LoginEventInfo>,
)

data class PlaylistItem(
    val title: String,
    val url: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val uploader: String,
)

data class PlaylistInfo(
    val title: String,
    val uploader: String,
    val platform: Platform,
    val items: List<PlaylistItem>,
)

/** One YouTube search result (server /api/search is YouTube-only). */
data class SearchItem(
    val title: String,
    val url: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val uploader: String,
)

data class MeInfo(val email: String, val emailVerified: Boolean)

/** forgot-password outcome. [devToken] is only ever present when the
 *  server runs in a non-production environment (for testing without
 *  SMTP); production sends the code by email only. */
data class ForgotResult(val message: String, val devToken: String?)

sealed class ResolveResult {
    data class Ok(val media: ResolvedMedia) : ResolveResult()
    data class Playlist(val playlist: PlaylistInfo) : ResolveResult()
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

    /** True when a real (https) server is configured; false = demo mode. */
    val hasServer: Boolean get() = base().isNotEmpty()

    /** Android's JSONObject.optString returns the literal "null" for JSON
     *  null values; this returns [fallback] instead so null fields never
     *  leak into UI text, thumbnail URLs, or prefilled tokens. */
    private fun JSONObject.str(key: String, fallback: String = ""): String =
        if (isNull(key)) fallback else optString(key, fallback)

    private data class HttpResult(val code: Int, val text: String) {
        val isSuccessful: Boolean get() = code in 200..299
    }

    private val refreshLock = Any()

    private fun executeOnce(request: Request): HttpResult =
        http.newCall(request).execute().use { resp ->
            HttpResult(resp.code, resp.body?.string().orEmpty())
        }

    /**
     * Stay-logged-in core: run an authenticated request; on 401, exchange
     * the saved refresh token for fresh tokens once and retry the original
     * request once. Access tokens live ~15 min, refresh tokens ~30 days,
     * so a login survives app restarts and weeks of use without the user
     * ever seeing a sign-in screen again. If refresh fails (expired /
     * revoked / device logged out elsewhere), the saved session is cleared.
     */
    private fun executeWithRefresh(build: (accessToken: String?) -> Request): HttpResult {
        // Refresh proactively when the access token is already expired, so
        // the request goes out as the signed-in user (higher limits, own
        // job ownership) instead of silently degrading to guest.
        val saved = prefs.accessToken
        if (saved != null && isAccessTokenExpired(saved) &&
            prefs.refreshToken != null && !refreshTokens(saved)
        ) {
            prefs.signOut()
        }
        val tokenUsed = prefs.accessToken
        var result = executeOnce(build(tokenUsed))
        if (result.code == 401 && prefs.refreshToken != null) {
            if (refreshTokens(tokenUsed)) {
                result = executeOnce(build(prefs.accessToken))
            } else {
                prefs.signOut()
            }
        }
        return result
    }

    private fun isAccessTokenExpired(token: String): Boolean = try {
        val payload = token.split(".").getOrNull(1) ?: return true
        val json = JSONObject(
            String(Base64.decode(payload + "=".repeat((4 - payload.length % 4) % 4),
                    Base64.URL_SAFE), Charsets.UTF_8)
        )
        json.optLong("exp", 0) <= System.currentTimeMillis() / 1000 + 30
    } catch (e: Exception) {
        true
    }

    private fun refreshTokens(staleAccessToken: String?): Boolean {
        synchronized(refreshLock) {
            // Another thread may have refreshed while we waited.
            val current = prefs.accessToken
            if (current != null && current != staleAccessToken) return true
            val refresh = prefs.refreshToken ?: return false
            return try {
                val body = JSONObject().put("refresh_token", refresh)
                    .toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url("${base()}/api/auth/refresh")
                    .header("X-Device-Id", prefs.deviceId).post(body).build()
                val result = executeOnce(req)
                if (!result.isSuccessful) return false
                val j = JSONObject(result.text)
                val access = j.str("access_token").ifEmpty { null }
                val rotated = j.str("refresh_token").ifEmpty { null }
                if (access == null || rotated == null) return false
                prefs.accessToken = access
                prefs.refreshToken = rotated
                j.str("session_id").ifEmpty { null }
                    ?.let { prefs.sessionId = it }
                true
            } catch (e: IOException) {
                // Offline is not a logout: keep the saved session and let
                // the caller surface the original 401 as a server error.
                // Returning true would retry pointlessly, so report the
                // refresh as handled only when tokens actually rotated;
                // to avoid clearing the session offline we rethrow.
                throw e
            }
        }
    }

    private fun authedBuilder(url: String, accessToken: String?): Request.Builder =
        Request.Builder().url(url)
            .header("X-Device-Id", prefs.deviceId)
            .apply {
                accessToken?.let { header("Authorization", "Bearer $it") }
                prefs.sessionId?.let { header("X-Session-Id", it) }
            }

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
            val bodyText = JSONObject().put("url", url).toString()
            val resp = executeWithRefresh { token ->
                authedBuilder("${base()}/api/resolve", token)
                    .post(bodyText.toRequestBody("application/json".toMediaType()))
                    .build()
            }
            when {
                resp.code == 429 || resp.code == 503 -> ResolveResult.Error(
                    ResolveResult.Kind.SERVER_BUSY,
                    "High extraction traffic at the moment. Your link is kept ready."
                )
                resp.code == 403 || resp.code == 404 -> ResolveResult.Error(
                    ResolveResult.Kind.PRIVATE,
                    "This video is private, age-locked, or removed by its creator."
                )
                resp.code == 422 -> {
                    val detail = runCatching {
                        JSONObject(resp.text).str("detail").ifEmpty { null }
                    }.getOrNull() ?: "Could not read that link."
                    val lower = detail.lowercase()
                    val kind = when {
                        "private" in lower || "sign-in" in lower || "sign in" in lower ||
                            "unavailable" in lower || "removed" in lower ->
                            ResolveResult.Kind.PRIVATE
                        "unsupported" in lower || "invalid" in lower || "url" in lower ->
                            ResolveResult.Kind.INVALID
                        else -> ResolveResult.Kind.UNKNOWN
                    }
                    ResolveResult.Error(kind, detail)
                }
                !resp.isSuccessful -> ResolveResult.Error(
                    ResolveResult.Kind.UNKNOWN, "Server error (${resp.code}). Try again."
                )
                else -> {
                    val j = JSONObject(resp.text)
                    if (j.str("type") == "playlist") {
                        ResolveResult.Playlist(parsePlaylist(platform, j))
                    } else {
                        ResolveResult.Ok(parseResolved(url, platform, j))
                    }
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
                    else -> f.str("ext", "mp4").uppercase()
                }
                formats += FormatOption(
                    formatId = f.str("format_id"),
                    kind = kind,
                    label = f.str("label"),
                    detail = detail,
                    sizeBytes = f.optLong("filesize", 0),
                    ext = f.str("ext", if (kind == MediaKind.AUDIO) "mp3" else "mp4"),
                    recommended = f.optBoolean("recommended"),
                )
            }
        }
        addAll("video_formats", MediaKind.VIDEO)
        addAll("audio_formats", MediaKind.AUDIO)
        return ResolvedMedia(
            url = url, platform = platform,
            title = j.str("title", "Untitled").ifEmpty { "Untitled" },
            author = j.str("uploader").ifEmpty { platform.label },
            durationSec = j.optLong("duration_seconds", 0),
            thumbnailUrl = j.str("thumbnail").ifBlank { null }
                ?: youtubeThumbnailUrl(url),
            formats = formats,
        )
    }

    private fun parsePlaylist(platform: Platform, j: JSONObject): PlaylistInfo {
        val items = mutableListOf<PlaylistItem>()
        val arr = j.optJSONArray("items")
        if (arr != null) for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val itemUrl = o.str("url")
            if (itemUrl.isEmpty()) continue
            items += PlaylistItem(
                title = o.str("title", "Untitled").ifEmpty { "Untitled" },
                url = itemUrl,
                durationSec = o.optLong("duration_seconds", 0),
                thumbnailUrl = o.str("thumbnail").ifBlank { null }
                        ?: youtubeThumbnailUrl(itemUrl),
                uploader = o.str("uploader"),
            )
        }
        return PlaylistInfo(
            title = j.str("title", "Playlist").ifEmpty { "Playlist" },
            uploader = j.str("uploader"),
            platform = platform,
            items = items,
        )
    }

    /**
     * Ask the server to prepare the file, then poll the job (with the same
     * device/auth identity — the server only lets the job's creator poll)
     * until it is ready. Returns the signed download URL.
     */
    suspend fun createJob(url: String, format: FormatOption): String = withContext(Dispatchers.IO) {
        if (base().isEmpty()) return@withContext "" // demo mode: engine simulates
        val bodyText = JSONObject()
            .put("url", url).put("format_id", format.formatId)
            .put("kind", if (format.kind == MediaKind.AUDIO) "audio" else "video")
            .toString()
        val created = executeWithRefresh { token ->
            authedBuilder("${base()}/api/jobs", token)
                .post(bodyText.toRequestBody("application/json".toMediaType()))
                .build()
        }
        if (!created.isSuccessful) {
            throw serverError(created, "Server busy or link rejected")
        }
        val jobId = JSONObject(created.text).str("job_id")
        if (jobId.isEmpty()) throw IOException("Server did not accept the download.")

        // Poll for up to ~30 minutes (large files queue server-side).
        repeat(360) {
            val polled = executeWithRefresh { token ->
                authedBuilder("${base()}/api/jobs/$jobId", token).get().build()
            }
            if (!polled.isSuccessful) {
                throw IOException("Lost track of the download (${polled.code}).")
            }
            val view = JSONObject(polled.text)
            when (view.str("status")) {
                "ready" -> {
                    val path = view.str("download_url")
                    if (path.isEmpty()) throw IOException("Download link missing.")
                    return@withContext if (path.startsWith("https://")) path else base() + path
                }
                "failed", "expired" ->
                    throw IOException(view.str("error").ifEmpty { "Download failed on the server." })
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
                    .put("device_name", deviceName())
                    .toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url("${base()}/api/auth/$path")
                    .header("X-Device-Id", prefs.deviceId).post(body).build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        val msg = runCatching { JSONObject(text).str("detail") }
                            .getOrNull()?.ifEmpty { null } ?: "Sign in failed (${resp.code})"
                        return@withContext Result.failure(IOException(msg))
                    }
                    val j = JSONObject(text)
                    prefs.accessToken = j.str("access_token").ifEmpty { null }
                    prefs.refreshToken = j.str("refresh_token").ifEmpty { null }
                    prefs.sessionId = j.str("session_id").ifEmpty { null }
                    if (j.has("email_verified")) {
                        prefs.emailVerified = j.optBoolean("email_verified")
                    }
                    prefs.userEmail = email
                    Result.success(email)
                }
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    private fun deviceName(): String =
        listOf(Build.MANUFACTURER, Build.MODEL)
            .map { it?.trim().orEmpty() }.filter { it.isNotEmpty() }
            .distinct().joinToString(" ").ifEmpty { "Android device" }

    /** Tell the server to revoke this device's session, then clear local
     *  state. Local sign-out happens even if the server is unreachable. */
    suspend fun logout() = withContext(Dispatchers.IO) {
        val refresh = prefs.refreshToken
        if (base().isNotEmpty() && refresh != null) {
            runCatching {
                val body = JSONObject().put("refresh_token", refresh)
                    .toString().toRequestBody("application/json".toMediaType())
                val req = Request.Builder().url("${base()}/api/auth/logout")
                    .header("X-Device-Id", prefs.deviceId).post(body).build()
                executeOnce(req)
            }
        }
        prefs.signOut()
    }

    /** Signed-in devices + recent login activity for the profile screen.
     *  Null in demo mode / signed out / on any failure (UI shows a calm
     *  empty state instead of an error). */
    suspend fun fetchAccountActivity(): AccountActivity? =
        withContext(Dispatchers.IO) {
            if (base().isEmpty() || !prefs.isSignedIn) return@withContext null
            try {
                val sessionsResp = executeWithRefresh { token ->
                    authedBuilder("${base()}/api/me/sessions", token).get().build()
                }
                val historyResp = executeWithRefresh { token ->
                    authedBuilder("${base()}/api/me/login-history?limit=20", token)
                        .get().build()
                }
                if (!sessionsResp.isSuccessful || !historyResp.isSuccessful) {
                    return@withContext null
                }
                val sessions = mutableListOf<SessionInfo>()
                val sArr = JSONObject(sessionsResp.text).optJSONArray("sessions")
                if (sArr != null) for (i in 0 until sArr.length()) {
                    val o = sArr.getJSONObject(i)
                    sessions += SessionInfo(
                        sessionId = o.str("session_id"),
                        deviceName = o.str("device_name").ifEmpty { "Unknown device" },
                        ip = o.str("ip"),
                        createdAtSec = o.optLong("created_at", 0),
                        lastUsedAtSec = o.optLong("last_used_at", 0),
                        current = o.optBoolean("current"),
                    )
                }
                val events = mutableListOf<LoginEventInfo>()
                val eArr = JSONObject(historyResp.text).optJSONArray("events")
                if (eArr != null) for (i in 0 until eArr.length()) {
                    val o = eArr.getJSONObject(i)
                    events += LoginEventInfo(
                        event = o.str("event"),
                        deviceName = o.str("device_name"),
                        ip = o.str("ip"),
                        createdAtSec = o.optLong("created_at", 0),
                    )
                }
                AccountActivity(sessions, events)
            } catch (e: IOException) {
                null
            }
        }

    /** Log out another device signed in to this account. */
    suspend fun revokeSession(sessionId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (base().isEmpty() || sessionId.isEmpty()) return@withContext false
            try {
                executeWithRefresh { token ->
                    authedBuilder("${base()}/api/me/sessions/$sessionId", token)
                        .delete().build()
                }.isSuccessful
            } catch (e: IOException) {
                false
            }
        }

    // -- account recovery / verification / account management ------------

    private fun serverError(resp: HttpResult, fallback: String): IOException {
        val detail = runCatching {
            (JSONObject(resp.text).opt("detail") as? String)?.ifEmpty { null }
        }.getOrNull()
        return IOException(detail ?: "$fallback (${resp.code})")
    }

    private fun noServer(what: String): IOException =
        IOException("$what needs the Linkora server. Set it in Settings → Server, or continue as guest.")

    /** POST JSON; [authed] goes through the refresh-token retry and sends
     *  Authorization + X-Session-Id (change-password uses the session id
     *  to keep this device signed in while revoking the others). */
    private fun postJson(path: String, body: JSONObject, authed: Boolean): HttpResult {
        val text = body.toString()
        return if (authed) {
            executeWithRefresh { token ->
                authedBuilder("${base()}$path", token)
                    .post(text.toRequestBody("application/json".toMediaType()))
                    .build()
            }
        } else {
            executeOnce(
                Request.Builder().url("${base()}$path")
                    .header("X-Device-Id", prefs.deviceId)
                    .post(text.toRequestBody("application/json".toMediaType()))
                    .build()
            )
        }
    }

    /** Always answers generically server-side (no account enumeration):
     *  success here only means "if an account exists, a code was sent". */
    suspend fun forgotPassword(email: String): Result<ForgotResult> =
        withContext(Dispatchers.IO) {
            if (!hasServer) return@withContext Result.failure(noServer("Password reset"))
            try {
                val resp = postJson(
                    "/api/auth/forgot-password",
                    JSONObject().put("email", email.trim()), authed = false,
                )
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        serverError(resp, "Could not request a reset code"))
                }
                val j = JSONObject(resp.text)
                Result.success(ForgotResult(
                    message = j.str("message").ifEmpty {
                        "If an account exists for that email, a password reset code has been sent."
                    },
                    // Non-production servers only; null/absent in production.
                    devToken = j.str("dev_reset_token").ifEmpty { null },
                ))
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    suspend fun resetPassword(token: String, newPassword: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!hasServer) return@withContext Result.failure(noServer("Password reset"))
            try {
                val resp = postJson(
                    "/api/auth/reset-password",
                    JSONObject().put("token", token.trim())
                        .put("new_password", newPassword),
                    authed = false,
                )
                if (resp.isSuccessful) Result.success(Unit)
                else Result.failure(serverError(resp, "Password reset failed"))
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    suspend fun verifyEmail(token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!hasServer) return@withContext Result.failure(noServer("Email verification"))
            try {
                val resp = postJson(
                    "/api/auth/verify-email",
                    JSONObject().put("token", token.trim()), authed = false,
                )
                if (resp.isSuccessful) {
                    prefs.emailVerified = true
                    Result.success(Unit)
                } else {
                    Result.failure(serverError(resp, "Verification failed"))
                }
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    /** Returns the account's verified flag after the request. A dev token
     *  (non-production server only) is returned via [onDevToken] so the UI
     *  can prefill it while testing without SMTP. */
    suspend fun resendVerification(
        onDevToken: (String) -> Unit = {},
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!hasServer) return@withContext Result.failure(noServer("Email verification"))
        if (!prefs.isSignedIn) {
            return@withContext Result.failure(IOException("Sign in first."))
        }
        try {
            val resp = postJson(
                "/api/auth/resend-verification", JSONObject(), authed = true,
            )
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    serverError(resp, "Could not resend the verification code"))
            }
            val j = JSONObject(resp.text)
            val verified = j.optBoolean("email_verified")
            prefs.emailVerified = verified
            j.str("dev_email_verification_token").ifEmpty { null }
                ?.let(onDevToken)
            Result.success(verified)
        } catch (e: IOException) {
            Result.failure(IOException("No internet connection."))
        }
    }

    /** Other devices are signed out server-side; this device's session is
     *  kept via the X-Session-Id header authedBuilder already sends. */
    suspend fun changePassword(
        currentPassword: String, newPassword: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!hasServer) return@withContext Result.failure(noServer("Changing your password"))
        if (!prefs.isSignedIn) {
            return@withContext Result.failure(IOException("Sign in first."))
        }
        try {
            val resp = postJson(
                "/api/auth/change-password",
                JSONObject().put("current_password", currentPassword)
                    .put("new_password", newPassword),
                authed = true,
            )
            if (resp.isSuccessful) Result.success(Unit)
            else Result.failure(serverError(resp, "Could not change password"))
        } catch (e: IOException) {
            Result.failure(IOException("No internet connection."))
        }
    }

    /** Deletes the account server-side, then wipes the local session.
     *  Downloaded files/history on this phone are NOT touched. */
    suspend fun deleteAccount(password: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!hasServer) return@withContext Result.failure(noServer("Deleting your account"))
            if (!prefs.isSignedIn) {
                return@withContext Result.failure(IOException("Sign in first."))
            }
            try {
                val text = JSONObject().put("password", password).toString()
                val resp = executeWithRefresh { token ->
                    authedBuilder("${base()}/api/me", token)
                        .delete(text.toRequestBody("application/json".toMediaType()))
                        .build()
                }
                if (resp.isSuccessful) {
                    prefs.signOut()
                    Result.success(Unit)
                } else {
                    Result.failure(serverError(resp, "Could not delete account"))
                }
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    /** GET /api/me; refreshes the stored email + verified flag.
     *  Null in demo mode / signed out / on any failure. */
    suspend fun fetchMe(): MeInfo? = fetchMeInternal(requireSignedIn = true)

    private suspend fun fetchMeInternal(
        requireSignedIn: Boolean,
    ): MeInfo? = withContext(Dispatchers.IO) {
        if (!hasServer || (requireSignedIn && !prefs.isSignedIn)) {
            return@withContext null
        }
        try {
            val resp = executeWithRefresh { token ->
                authedBuilder("${base()}/api/me", token).get().build()
            }
            if (!resp.isSuccessful) return@withContext null
            val j = JSONObject(resp.text)
            val me = MeInfo(
                email = j.str("email"),
                emailVerified = j.optBoolean("email_verified"),
            )
            if (me.email.isNotEmpty()) prefs.userEmail = me.email
            prefs.emailVerified = me.emailVerified
            me
        } catch (e: IOException) {
            null
        }
    }

    // -- search (YouTube only, via the server) ----------------------------

    suspend fun search(query: String, limit: Int = 20): Result<List<SearchItem>> =
        withContext(Dispatchers.IO) {
            if (!hasServer) {
                return@withContext Result.failure(
                    IOException("Search needs the Linkora server. Set it in Settings → Server."))
            }
            try {
                val resp = postJson(
                    "/api/search",
                    JSONObject().put("query", query.trim())
                        .put("limit", limit.coerceIn(1, 20)),
                    authed = true,
                )
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        serverError(resp, "Search failed"))
                }
                val items = mutableListOf<SearchItem>()
                val arr = JSONObject(resp.text).optJSONArray("items")
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val itemUrl = o.str("url")
                    if (itemUrl.isEmpty()) continue
                    items += SearchItem(
                        title = o.str("title", "Untitled").ifEmpty { "Untitled" },
                        url = itemUrl,
                        durationSec = o.optLong("duration_seconds", 0),
                        thumbnailUrl = o.str("thumbnail").ifBlank { null }
                        ?: youtubeThumbnailUrl(itemUrl),
                        uploader = o.str("uploader"),
                    )
                }
                Result.success(items)
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    // -- Google sign-in ----------------------------------------------------

    /**
     * Exchange a Google ID token for a Linkora session. The token itself
     * is obtained by the Credential Manager flow, which is only wired up
     * when BuildConfig.GOOGLE_CLIENT_ID is configured (see README) — this
     * method is ready for it. Returns the account email (fetched from
     * /api/me, since the token response carries no email).
     */
    suspend fun googleLogin(idToken: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (!hasServer) return@withContext Result.failure(noServer("Google sign-in"))
            try {
                val resp = postJson(
                    "/api/auth/google",
                    JSONObject().put("id_token", idToken)
                        .put("device_name", deviceName()),
                    authed = false,
                )
                if (resp.code == 501) {
                    return@withContext Result.failure(IOException(
                        "Google sign-in is not configured on the server yet."))
                }
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        serverError(resp, "Google sign-in failed"))
                }
                val j = JSONObject(resp.text)
                prefs.accessToken = j.str("access_token").ifEmpty { null }
                prefs.refreshToken = j.str("refresh_token").ifEmpty { null }
                prefs.sessionId = j.str("session_id").ifEmpty { null }
                if (j.has("email_verified")) {
                    prefs.emailVerified = j.optBoolean("email_verified")
                }
                // isSignedIn needs an email; fetch it before reporting success.
                val me = fetchMeInternal(requireSignedIn = false)
                if (me == null || me.email.isEmpty()) {
                    prefs.signOut()
                    return@withContext Result.failure(
                        IOException("Google sign-in failed. Try again."))
                }
                Result.success(me.email)
            } catch (e: IOException) {
                Result.failure(IOException("No internet connection."))
            }
        }

    // -- push tokens (registration only; no FCM in the app yet) -----------

    suspend fun registerPushToken(token: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!hasServer || !prefs.isSignedIn || token.isEmpty()) {
                return@withContext false
            }
            try {
                postJson(
                    "/api/me/push-token",
                    JSONObject().put("token", token).put("platform", "android"),
                    authed = true,
                ).isSuccessful
            } catch (e: IOException) {
                false
            }
        }

    suspend fun unregisterPushToken(token: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!hasServer || !prefs.isSignedIn || token.isEmpty()) {
                return@withContext false
            }
            try {
                val text = JSONObject().put("token", token).toString()
                executeWithRefresh { access ->
                    authedBuilder("${base()}/api/me/push-token", access)
                        .delete(text.toRequestBody("application/json".toMediaType()))
                        .build()
                }.isSuccessful
            } catch (e: IOException) {
                false
            }
        }

    // -- crash reports ------------------------------------------------------

    /** Upload one stored crash report. False = keep it for a later launch
     *  (demo mode / offline / server error). Never throws. */
    suspend fun uploadCrashReport(
        appVersion: String,
        androidVersion: String,
        deviceModel: String,
        stackTrace: String,
        message: String?,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!hasServer) return@withContext false
        try {
            val body = JSONObject()
                .put("app_version", appVersion.take(64).ifEmpty { "unknown" })
                .put("android_version", androidVersion.take(64))
                .put("device_model", deviceModel.take(128))
                .put("stack_trace", stackTrace.take(16_384).ifEmpty { "unknown" })
            if (!message.isNullOrEmpty()) body.put("message", message.take(1024))
            postJson("/api/crash-reports", body, authed = true).isSuccessful
        } catch (e: Exception) {
            false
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
            durationSec = dur, thumbnailUrl = youtubeThumbnailUrl(url),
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
