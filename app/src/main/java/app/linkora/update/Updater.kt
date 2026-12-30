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
import org.json.JSONObject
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
    private const val RELEASES_API =
        "https://api.github.com/repos/Mahim0007/Linkora--Mobile-app-video-downloader/releases/latest"

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val j = JSONObject(resp.body?.string().orEmpty())
                val tag = j.optString("tag_name").removePrefix("v")
                if (tag.isEmpty() || !isNewer(tag, BuildConfig.VERSION_NAME)) {
                    return@withContext null
                }
                val assets = j.optJSONArray("assets") ?: return@withContext null
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) {
                        return@withContext UpdateInfo(
                            versionName = tag,
                            notes = j.optString("body").take(500),
                            apkUrl = a.optString("browser_download_url"),
                            sizeBytes = a.optLong("size"),
                        )
                    }
                }
                null
            }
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
