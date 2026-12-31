package app.linkora.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.linkora.LinkoraApp
import app.linkora.MainActivity
import app.linkora.R
import app.linkora.data.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps downloads alive when the app is in the
 * background and shows progress in the notification shade. Stops itself
 * when the queue is empty so it never wastes battery or RAM.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val notif = buildNotification("Preparing downloads…", 0, 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        watchQueue()
        return START_STICKY
    }

    private fun watchQueue() {
        if (watchJob?.isActive == true) return
        val engine = (application as LinkoraApp).engine
        watchJob = scope.launch {
            engine.items.collect { items ->
                val active = items.filter {
                    it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED
                }
                if (active.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else if (!(application as LinkoraApp).prefs.queueAlerts) {
                    // Queue alerts off: keep only the minimal FGS
                    // notification (required by Android), no progress updates.
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(NOTIF_ID, buildNotification("Downloading in background", 0, 0, false))
                } else {
                    val current = active.firstOrNull { it.state == DownloadState.DOWNLOADING }
                    val pct = ((current?.progress ?: 0f) * 100).toInt()
                    val text = when {
                        current != null && active.size > 1 ->
                            "${current.title} · ${active.size - 1} in queue"
                        current != null -> current.title
                        else -> "${active.size} waiting in queue"
                    }
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(NOTIF_ID, buildNotification(text, 100, pct, current == null))
                }
            }
        }
    }

    private fun buildNotification(text: String, max: Int, progress: Int, indeterminate: Boolean): Notification {
        val open = openLibraryIntent(this, 0)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Linkora downloading")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, indeterminate)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val DONE_CHANNEL = "downloads_done"
        private const val NOTIF_ID = 1001
        private const val DONE_ID = 1002

        /** Extra MainActivity reads to open straight on the Library tab. */
        const val EXTRA_OPEN_LIBRARY = "app.linkora.extra.OPEN_LIBRARY"

        /**
         * Tap target for download notifications: brings the existing
         * MainActivity forward (CLEAR_TOP + SINGLE_TOP, so no duplicate
         * activity even without a singleTop launchMode) and asks it to
         * show the Library.
         */
        private fun openLibraryIntent(context: Context, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_OPEN_LIBRARY, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Creates both channels (quiet progress + completion alerts).
         *  Safe to call repeatedly; existing channels are left as-is so
         *  user-customized channel settings are never reset. */
        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW)
                        .apply { description = "Download progress" }
                )
            }
            if (nm.getNotificationChannel(DONE_CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        DONE_CHANNEL, "Download complete",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply { description = "Alerts when a download finishes" }
                )
            }
        }

        fun notifyComplete(context: Context, title: String) {
            ensureChannel(context)
            val open = openLibraryIntent(context, 1)
            val notif = NotificationCompat.Builder(context, DONE_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Download complete")
                .setContentText(title)
                .setStyle(NotificationCompat.BigTextStyle().bigText(title))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java)
                .notify(DONE_ID + (title.hashCode() and 0xFF), notif)
        }
    }
}
