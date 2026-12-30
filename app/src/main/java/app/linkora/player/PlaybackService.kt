package app.linkora.player

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import app.linkora.MainActivity
import com.google.common.util.concurrent.ListenableFuture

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
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaSession? = mediaSession

    /** Swiping the app away stops playback only if it was paused or
     *  empty; music that is playing keeps going in the background. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady ||
            player.mediaItemCount == 0
        ) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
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

    /** Stop background playback if the user deletes the active audio file. */
    fun stopIfPlayingId(id: Long) {
        cached?.takeIf { it.isConnected }?.let { ctrl ->
            if (ctrl.currentMediaItem?.mediaId == id.toString()) {
                ctrl.stop()
                ctrl.clearMediaItems()
            }
        }
    }

    /** Stop background playback when all downloads are deleted. */
    fun stopAll() {
        cached?.takeIf { it.isConnected }?.let { ctrl ->
            ctrl.stop()
            ctrl.clearMediaItems()
        }
    }
}
