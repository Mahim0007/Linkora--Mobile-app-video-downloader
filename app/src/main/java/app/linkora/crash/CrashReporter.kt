package app.linkora.crash

import android.content.Context
import android.os.Build
import app.linkora.BuildConfig
import app.linkora.net.Api
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Minimal, privacy-first crash reporting (no third-party SDK):
 *  - An uncaught-exception handler writes the stack trace to a small
 *    local file, then chains to the previous handler so the process
 *    still dies exactly as Android expects.
 *  - On the next launch, stored reports upload to the Linkora server
 *    (POST /api/crash-reports) if one is configured, and are deleted
 *    after a successful upload.
 *  - Only app version, Android version, device model and the stack
 *    trace are stored — no email, no links, no file names, no PII.
 *  - Hard caps: at most [MAX_FILES] reports, each stack truncated to
 *    the server's 16 KB limit, at most [MAX_UPLOADS_PER_LAUNCH]
 *    uploads per launch. Every step is wrapped so the crash handler
 *    itself can never crash.
 */
object CrashReporter {

    private const val MAX_FILES = 5
    private const val MAX_UPLOADS_PER_LAUNCH = 3
    private const val MAX_STACK_CHARS = 16_384

    private fun dir(context: Context): File =
        File(context.filesDir, "crash-reports").apply { mkdirs() }

    /** Install the handler. Call once, early in Application.onCreate. */
    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                save(appContext, error)
            } catch (ignored: Throwable) {
                // The crash handler must never crash.
            }
            // Chain: let Android / the previous handler finish the job.
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private fun save(context: Context, error: Throwable) {
        val writer = StringWriter()
        error.printStackTrace(PrintWriter(writer))
        val report = JSONObject()
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("android_version", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("device_model", deviceModel())
            .put("stack_trace", writer.toString().take(MAX_STACK_CHARS))
            .put("message", (error.message ?: error.javaClass.simpleName).take(1024))
        val folder = dir(context)
        File(folder, "crash-${System.currentTimeMillis()}.json")
            .writeText(report.toString())
        // Cap the store: drop the oldest reports beyond the limit.
        folder.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_FILES)
            ?.forEach { runCatching { it.delete() } }
    }

    /**
     * Upload stored reports (newest first, a few at most) and delete the
     * ones the server accepted. Demo mode / offline keeps them for a
     * later launch. Fire-and-forget; never blocks startup.
     */
    fun uploadPending(context: Context, api: Api) {
        if (!api.hasServer) return
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val files = dir(appContext).listFiles()
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(MAX_UPLOADS_PER_LAUNCH)
                    .orEmpty()
                for (file in files) {
                    val sent = try {
                        val j = JSONObject(file.readText())
                        api.uploadCrashReport(
                            appVersion = j.optString("app_version", "unknown"),
                            androidVersion = j.optString("android_version"),
                            deviceModel = j.optString("device_model"),
                            stackTrace = j.optString("stack_trace"),
                            message = j.optString("message").ifEmpty { null },
                        )
                    } catch (e: Exception) {
                        // Unreadable/corrupt report: drop it, don't retry forever.
                        file.delete()
                        continue
                    }
                    if (sent) file.delete() else break // offline: retry next launch
                }
            } catch (ignored: Exception) {
                // Reporting must never affect the app.
            }
        }
    }

    private fun deviceModel(): String =
        listOf(Build.MANUFACTURER, Build.MODEL)
            .map { it?.trim().orEmpty() }.filter { it.isNotEmpty() }
            .distinct().joinToString(" ").ifEmpty { "Android device" }
            .take(128)
}
