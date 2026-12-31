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

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * Uses the releases/latest redirect instead of the GitHub API:
     * the unauthenticated API is rate-limited (60/hr per IP) and was
     * silently failing, so update popups never appeared.
     */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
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
            val apkName = selectApkFilename(Build.SUPPORTED_64_BIT_ABIS)
            UpdateInfo(
                versionName = tag,
                notes = "Linkora $tag is ready. Update inside the app; " +
                    "your history and files stay.",
                apkUrl = "https://github.com/Mahim0007/" +
                    "Linkora--Mobile-app-video-downloader/releases/download/" +
                    "v$tag/$apkName",
                sizeBytes = 0,
            )
        }.getOrNull()
    }

    /** Picks the matching release APK for 64-bit vs 32-bit Android devices (e.g. Samsung F13). */
    internal fun selectApkFilename(supported64BitAbis: Array<String>): String =
        if (supported64BitAbis.any { it.equals("arm64-v8a", ignoreCase = true) }) {
            "app-release.apk"
        } else {
            "app-armeabi-v7a-release.apk"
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
            check(resp.isSuccessful) { "Download failed (${resp.code})" }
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
