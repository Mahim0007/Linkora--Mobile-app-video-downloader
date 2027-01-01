package app.linkora.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.linkora.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long,
)

/**
 * In-app update: checks the GitHub Releases of the Linkora repo.
 * When Kaiser pushes a new release (tag vX.Y.Z with the APK attached),
 * installed apps see "Update available", download the APK inside the app
 * and install it over the existing app — no manual re-download, and
 * history/files/settings are kept because it is a normal Android upgrade.
 */
object Updater {
    private const val RELEASES_PAGE =
        "https://github.com/Mahim0007/Linkora--Mobile-app-video-downloader/releases/latest"

    /** A real release APK is ~50-60 MB; anything smaller is a placeholder
     *  or an asset that is still being uploaded. */
    private const val MIN_APK_BYTES = 5L * 1024L * 1024L

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    internal fun apkAssetNameForAbis(supportedAbis: Array<String>): String =
        if (supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }) {
            "app-release.apk"
        } else {
            "app-armeabi-v7a-release.apk"
        }

    /**
     * True when this run must never show the in-app update popup:
     *  - debug builds,
     *  - CI/emulator test builds (`IS_TEST_BUILD`: x86_64 ABI or -PciTest=true),
     *  - any release build running on an emulator (local dev/testing).
     *
     * Published arm64-v8a / armeabi-v7a release builds on real phones
     * return false, so only they check for official releases.
     */
    fun isTestBuild(): Boolean =
        BuildConfig.DEBUG || BuildConfig.IS_TEST_BUILD || isEmulator()

    /**
     * Pure check, unit-testable: detects AVD/emulator fingerprints without
     * touching Android APIs (fields are passed in; null-safe for JVM tests).
     */
    internal fun isEmulatorFingerprint(
        fingerprint: String?,
        model: String?,
        product: String?,
        hardware: String?,
    ): Boolean {
        val fp = fingerprint.orEmpty().lowercase()
        val md = model.orEmpty().lowercase()
        val pr = product.orEmpty().lowercase()
        val hw = hardware.orEmpty().lowercase()
        return fp.startsWith("generic") ||
            "emulator" in fp ||
            "sdk_gphone" in md ||
            "emulator" in md ||
            "android sdk built for" in md ||
            pr.startsWith("sdk") ||
            "emulator" in pr ||
            hw == "goldfish" || "ranchu" in hw || "goldfish" in hw || "vbox" in hw
    }

    private fun isEmulator(): Boolean = isEmulatorFingerprint(
        Build.FINGERPRINT, Build.MODEL, Build.PRODUCT, Build.HARDWARE,
    )

    /**
     * Total APK size from a `Range: bytes=0-0` probe response, or null when
     * the asset is missing/not a download (pure, unit-testable).
     * GitHub answers with `Content-Range: bytes 0-0/<total>` (206); some
     * CDNs fall back to `Content-Length` on a 200.
     */
    internal fun parseAssetTotalSize(contentRange: String?, contentLength: String?): Long? {
        val fromRange = contentRange
            ?.substringAfterLast('/')
            ?.trim()
            ?.toLongOrNull()
        if (fromRange != null && fromRange > 0L) return fromRange
        return contentLength?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * Verify the release's APK asset is actually present and downloadable
     * before offering the update. A tag can exist for several minutes
     * before the signed APK finishes uploading (or a release can be
     * created without assets) — showing the popup in that window made
     * "Update now" fail with 403/404. Cost: one tiny range request, and
     * only when a newer tag already exists.
     */
    private fun probeReadyApkSize(apkUrl: String): Long? {
        return try {
            val probeClient = http.newBuilder()
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(apkUrl)
                .header("Range", "bytes=0-0")
                .header("Accept", "application/octet-stream")
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (resp.code != 206 && resp.code != 200) return null
                val total = parseAssetTotalSize(
                    resp.header("Content-Range"),
                    resp.header("Content-Length"),
                )
                if (total != null && total >= MIN_APK_BYTES) total else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Uses the releases/latest redirect instead of the GitHub API:
     * the unauthenticated API is rate-limited (60/hr per IP) and was
     * silently failing, so update popups never appeared.
     *
     * Never returns an update for test builds (debug / CI emulator runs),
     * and only returns one when the official release's APK asset is
     * actually uploaded and downloadable.
     */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        if (isTestBuild()) return@withContext null
        runCatching {
            val noRedirect = http.newBuilder().followRedirects(false).build()
            val req = Request.Builder().url(RELEASES_PAGE).head().build()
            val location = noRedirect.newCall(req).execute().use { resp ->
                resp.header("Location")
            } ?: return@withContext null
            val tag = location.substringAfterLast("/tag/").removePrefix("v")
            if (tag.isEmpty() || tag.contains("/") ||
                !isNewer(tag, BuildConfig.VERSION_NAME)
            ) {
                return@withContext null
            }
            val assetName = apkAssetNameForAbis(Build.SUPPORTED_ABIS)
            val apkUrl = "https://github.com/Mahim0007/" +
                "Linkora--Mobile-app-video-downloader/releases/download/" +
                "v$tag/$assetName"
            // Official release only: wait until the signed APK is uploaded.
            val size = probeReadyApkSize(apkUrl) ?: return@withContext null
            UpdateInfo(
                versionName = tag,
                notes = "Linkora $tag is ready. Update inside the app; " +
                    "your history and files stay.",
                apkUrl = apkUrl,
                sizeBytes = size,
            )
        }.getOrNull()
    }

    private fun isNewer(remote: String, current: String): Boolean {
        val r = remote.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val c = current.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, c.size)) {
            val rv = r.getOrElse(i) { 0 }; val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    /** Downloads the APK (streaming, progress 0f..1f) and returns the file. */
    suspend fun download(
        context: Context, info: UpdateInfo, onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "linkora-${info.versionName}.apk")
        val req = Request.Builder().url(info.apkUrl).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val hint = if (resp.code == 403 || resp.code == 404) {
                    "This update isn't available yet. Try again in a few minutes."
                } else {
                    "Download failed (${resp.code})"
                }
                error(hint)
            }
            val body = resp.body ?: error("Empty response")
            val total = if (body.contentLength() > 0) body.contentLength() else info.sizeBytes
            var done = 0L
            FileOutputStream(out).use { fos ->
                val buf = ByteArray(64 * 1024)
                val input = body.byteStream()
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    fos.write(buf, 0, read)
                    done += read
                    if (total > 0) onProgress(done.toFloat() / total)
                }
                fos.flush()
            }
        }
        out
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    fun requestInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(
            context, "app.linkora.fileprovider", apk
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
