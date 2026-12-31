package app.linkora.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import app.linkora.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Background audio playback.
 *
 * The service owns the ExoPlayer used for downloaded audio, so music
 * keeps playing with the screen off / app backgrounded. Media3's
 * MediaSessionService shows the media notification (play/pause/
 * next/previous) and wires lock-screen, headset and Bluetooth controls
 * through the media session automatically. Video playback stays in the
 * activity (it needs the screen anyway).
 *
 * The queue is the downloaded-audio list, set by the player UI through
 * [AudioController]; next/previous in the notification walk that queue.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Restore persisted repeat mode (0=off, 1=all, 2=one) so
        // background playback repeats even before the UI reconnects.
        player.repeatMode = when (
            app.linkora.data.Prefs(this).repeatMode
        ) {
            1 -> androidx.media3.common.Player.REPEAT_MODE_ALL
            2 -> androidx.media3.common.Player.REPEAT_MODE_ONE
            else -> androidx.media3.common.Player.REPEAT_MODE_OFF
        }
        // Tapping the media notification (or lock-screen card) must
        // land on the Player screen showing the track that is
        // playing, not just reopen the app wherever it was left
        // (Kaiser's report). The extra tells MainActivity to switch
        // to the Player tab and sync to the current track; the
        // distinct action keeps this PendingIntent from being
        // conflated with plain launcher intents (PendingIntent
        // identity ignores extras).
        val openApp = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).apply {
                action = ACTION_OPEN_PLAYER
                putExtra(EXTRA_OPEN_PLAYER, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(StopCallback())
            // Song thumbnail as notification/lock-screen artwork.
            // Media3's default bitmap loader cannot fetch http(s)
            // artworkUri, so without this the card falls back to a
            // generic play icon (Kaiser's report).
            .setBitmapLoader(ArtworkBitmapLoader(applicationContext))
            .build()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaSession? = mediaSession

    /** Swiping the app away: audio that is playing keeps going in the
     *  background (stoppable from the notification Stop button);
     *  paused/empty playback stops and the notification goes away.
     *  Video never reaches this service, so it can never continue. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady ||
            player.mediaItemCount == 0
        ) {
            player?.stop()
            player?.clearMediaItems()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    /**
     * Adds a Stop button to the media notification (next to
     * play/pause/next/previous). Stop fully ends playback, clears the
     * queue, removes the notification and stops the service - so
     * background audio is always stoppable without reopening the app.
     * Pausing also makes the notification swipe-dismissable.
     */
    @OptIn(UnstableApi::class)
    private inner class StopCallback : MediaSession.Callback {
        private val stopCommand =
            SessionCommand(ACTION_STOP, Bundle.EMPTY)
        private val stopButton = CommandButton.Builder(CommandButton.ICON_STOP)
            .setDisplayName("Stop")
            .setSessionCommand(stopCommand)
            .build()

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            if (!session.isMediaNotificationController(controller)) {
                return MediaSession.ConnectionResult
                    .AcceptedResultBuilder(session).build()
            }
            val commands = MediaSession.ConnectionResult
                .DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(stopCommand)
                .build()
            return MediaSession.ConnectionResult
                .AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setCustomLayout(listOf(stopButton))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_STOP) {
                session.player.pause()
                session.player.stop()
                session.player.clearMediaItems()
                stopSelf()
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return Futures.immediateFuture(
                SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED))
        }
    }

    companion object {
        private const val ACTION_STOP = "app.linkora.action.STOP_PLAYBACK"
        const val ACTION_OPEN_PLAYER = "app.linkora.action.OPEN_PLAYER"
        const val EXTRA_OPEN_PLAYER = "app.linkora.extra.OPEN_PLAYER"
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}

/**
 * Loads song-thumbnail artwork for the media notification and
 * lock-screen card. Artwork URIs are remote thumbnails
 * (https://i.ytimg.com/... or the platform CDN), which Media3's
 * default loader refuses, so fetch them here: async on a small
 * executor, downscaled to at most 512px (the card shows it small
 * on the left), with a tiny in-memory cache so next/previous and
 * notification refreshes do not refetch. Any failure simply
 * leaves the generic icon; playback is never blocked on artwork.
 */
@OptIn(UnstableApi::class)
private class ArtworkBitmapLoader(
    private val context: Context,
) : BitmapLoader {

    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "linkora-artwork").apply { isDaemon = true }
    }
    private val cache = LruCache<String, Bitmap>(24)

    // Media3 1.5.1 BitmapLoader requires this: we can decode any
    // image/* artwork (jpeg/png/webp thumbnails via BitmapFactory).
    override fun supportsMimeType(mimeType: String): Boolean =
        mimeType.startsWith("image/")

    // Media3 1.5.1 BitmapLoader also requires decodeBitmap for
    // embedded artworkData. Decode on the same executor (never on
    // the caller's thread) with the same size cap/downscale as
    // fetched artwork; failures complete exceptionally so Media3
    // falls back to the generic icon.
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        if (data.isEmpty() || data.size > MAX_ARTWORK_BYTES) {
            return Futures.immediateFailedFuture(
                IllegalArgumentException(
                    "Artwork data empty or too large: ${data.size} bytes"))
        }
        val future = SettableFuture.create<Bitmap>()
        executor.execute {
            val bitmap = runCatching { decodeBytes(data) }.getOrNull()
            if (bitmap != null) {
                future.set(bitmap)
            } else {
                future.setException(
                    IllegalStateException("Artwork decode failed"))
            }
        }
        return future
    }

    override fun loadBitmapFromMetadata(
        metadata: MediaMetadata,
    ): ListenableFuture<Bitmap>? {
        metadata.artworkData?.let { data ->
            if (data.isNotEmpty()) return decodeBitmap(data)
        }
        return metadata.artworkUri?.let { loadBitmap(it) }
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val key = uri.toString()
        cache.get(key)?.let { return Futures.immediateFuture(it) }
        val future = SettableFuture.create<Bitmap>()
        executor.execute {
            val bitmap = runCatching { fetch(uri) }.getOrNull()
            if (bitmap != null) {
                cache.put(key, bitmap)
                future.set(bitmap)
            } else {
                future.setException(
                    IllegalStateException("Artwork load failed: $uri"))
            }
        }
        return future
    }

    private fun fetch(uri: Uri): Bitmap? {
        val bytes = when (uri.scheme?.lowercase()) {
            "http", "https" -> {
                val connection =
                    URL(uri.toString()).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 5_000
                    connection.readTimeout = 8_000
                    connection.instanceFollowRedirects = true
                    connection.setRequestProperty(
                        "User-Agent", "Linkora/1.0 (Android)")
                    if (connection.responseCode !in 200..299) return null
                    connection.inputStream.use { it.readBytes() }
                } finally {
                    connection.disconnect()
                }
            }
            "content", "android.resource", "file" ->
                context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() } ?: return null
            else -> return null
        }
        return decodeBytes(bytes)
    }

    /** Decode bounds first, then downscale: notification artwork
     *  is shown small, a full-size thumbnail would waste RAM. */
    private fun decodeBytes(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return null
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_ARTWORK_PX &&
            bounds.outHeight / (sample * 2) >= MAX_ARTWORK_PX
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }

    private companion object {
        const val MAX_ARTWORK_PX = 512
        const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
    }
}

/**
 * One shared [MediaController] for the whole app, connected lazily the
 * first time the audio player opens. Keeping the controller (instead of
 * releasing it with the player screen) is what lets audio continue in
 * the background; the service stops itself when playback ends/pauses
 * and the task is removed.
 *
 * All calls must happen on the main thread (MediaController's
 * application looper), which is where Compose runs.
 */
object AudioController {

    @Volatile
    private var cached: MediaController? = null

    @Volatile
    private var future: ListenableFuture<MediaController>? = null

    fun connect(context: Context, onReady: (MediaController) -> Unit) {
        cached?.takeIf { it.isConnected }?.let {
            onReady(it)
            return
        }
        if (cached != null) {
            // Service died since last connect: start a fresh connection.
            cached = null
            future = null
        }
        val appContext = context.applicationContext
        val pending = future ?: MediaController.Builder(
            appContext,
            SessionToken(
                appContext,
                ComponentName(appContext, PlaybackService::class.java),
            ),
        ).buildAsync().also { future = it }
        pending.addListener(
            {
                val controller = runCatching { pending.get() }.getOrNull()
                if (controller != null) {
                    cached = controller
                    onReady(controller)
                } else if (future === pending) {
                    future = null // allow a retry on next connect
                }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }

    /** Used when a video starts, so background audio doesn't talk over it. */
    fun pauseIfPlaying() {
        cached?.takeIf { it.isConnected }?.let {
            if (it.isPlaying) it.pause()
        }
    }

    /**
     * Items were deleted from the library. If the currently playing
     * (or paused) track is one of them, playback must stop NOW -
     * otherwise the deleted MP3 keeps playing in the background from
     * the already-open file even though it is gone from the app
     * (Kaiser's report). Queue is cleared and the service stopped so
     * the media notification goes away too. Deleted items that are
     * only queued (next/previous) are removed from the queue so they
     * can never start playing later.
     *
     * Safe to call from any thread; MediaController work is posted
     * to the main looper. If no controller is connected nothing can
     * be playing (playback only starts through this controller, in
     * this process), so there is nothing to stop.
     */
    fun onItemsDeleted(context: Context, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val idSet = ids.map { it.toString() }.toSet()
        val appContext = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val controller = cached?.takeIf { it.isConnected }
                ?: return@post
            runCatching {
                val currentId = controller.currentMediaItem?.mediaId
                if (currentId != null && currentId in idSet) {
                    controller.pause()
                    controller.stop()
                    controller.clearMediaItems()
                    // Notification + service gone, not just silent.
                    appContext.stopService(
                        Intent(appContext, PlaybackService::class.java))
                } else {
                    // Remove deleted tracks from the queue, highest
                    // index first so earlier indices stay valid.
                    for (i in controller.mediaItemCount - 1 downTo 0) {
                        if (controller.getMediaItemAt(i).mediaId in idSet) {
                            controller.removeMediaItem(i)
                        }
                    }
                }
            }
        }
    }
}
