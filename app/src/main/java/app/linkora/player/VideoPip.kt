package app.linkora.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import app.linkora.R

/**
 * YouTube-Premium-style picture-in-picture for the video player.
 *
 * The in-activity video [Player] registers itself here while the
 * Player tab shows a video. MainActivity asks [enter] from
 * onUserLeaveHint (and, on Android 12+, params carry
 * autoEnterEnabled so the system shrinks the window smoothly on
 * the Home gesture), so leaving the app keeps the video playing
 * in the small floating window instead of pausing it. Audio is
 * unaffected: it already plays in the background service and
 * never registers here.
 *
 * All calls happen on the main thread (Compose / activity
 * lifecycle / broadcast receiver), so no synchronisation is
 * needed beyond Compose snapshot state for [inPip].
 */
object VideoPip {

    const val ACTION_TOGGLE = "app.linkora.action.PIP_TOGGLE_PLAY"

    /** True while the activity is shrunk into the PiP window.
     *  Compose reads this to render video-only (no nav/chrome). */
    var inPip by mutableStateOf(false)
        private set

    /** Set just before enterPictureInPictureMode so the player's
     *  lifecycle observer does not pause during the transition,
     *  before onPictureInPictureModeChanged reports PiP. */
    var entering: Boolean = false
        private set

    private var player: Player? = null
    private var aspectRatio: Rational = Rational(16, 9)

    /** Bounds of the on-screen video, for the shrink animation. */
    var sourceRect: Rect? = null

    fun isSupported(activity: Activity): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE,
            )

    fun register(videoPlayer: Player) {
        player = videoPlayer
    }

    fun unregister(videoPlayer: Player) {
        if (player === videoPlayer) {
            player = null
            entering = false
            sourceRect = null
        }
    }

    /** Playing, or buffering with intent to play: either way the
     *  user expects the video to follow them out of the app. A
     *  paused/ended video stays in the app (old behaviour). */
    val wantsPip: Boolean
        get() {
            val p = player ?: return false
            return p.playWhenReady &&
                p.playbackState != Player.STATE_ENDED &&
                p.playbackState != Player.STATE_IDLE
        }

    /** True when a lifecycle pause must be skipped because the
     *  video is (or is just becoming) the PiP window. */
    fun shouldKeepPlaying(activity: Activity?): Boolean =
        entering || inPip ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                activity?.isInPictureInPictureMode == true)

    fun setVideoSize(
        width: Int,
        height: Int,
        rotationDegrees: Int,
        pixelWidthHeightRatio: Float = 1f,
    ) {
        if (width <= 0 || height <= 0) return
        // Display aspect, not just coded size: anamorphic sources
        // carry non-square pixels, and a PiP window shaped from
        // the coded size alone would not match the picture the
        // PlayerView renders - the video then sits in a corner
        // of the window instead of filling it.
        val par = if (pixelWidthHeightRatio > 0f) {
            pixelWidthHeightRatio
        } else {
            1f
        }
        val rotated = rotationDegrees == 90 || rotationDegrees == 270
        val displayW = if (rotated) height.toFloat() else width * par
        val displayH = if (rotated) width * par else height.toFloat()
        // PiP aspect must stay within ~0.418..2.39 or the system
        // throws; clamp ultra-wide / ultra-tall sources.
        val ratio = displayW / displayH
        aspectRatio = when {
            ratio > 2.39f -> Rational(239, 100)
            ratio < 0.418f -> Rational(418, 1000)
            // Scaled integers keep the exact display ratio
            // (including the pixel ratio) without huge values.
            else -> Rational(
                (ratio * 1000f).toInt().coerceAtLeast(1), 1000)
        }
    }

    fun togglePlayPause() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0)
                p.play()
            }
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    /**
     * Enter PiP now. [force] is for the in-player mini-player
     * button, which also works while paused; leaving the app
     * only enters while the video is actually playing.
     * Returns false when PiP is unavailable (old Android, no PiP
     * feature, or the user disabled PiP for Linkora in system
     * settings) - the caller then keeps the old pause-on-leave.
     */
    fun enter(activity: Activity, force: Boolean = false): Boolean {
        if (!isSupported(activity)) return false
        if (activity.isInPictureInPictureMode) return true
        if (!force && !wantsPip) return false
        if (player == null) return false
        entering = true
        val ok = runCatching {
            activity.enterPictureInPictureMode(buildParams(activity))
        }.getOrDefault(false)
        if (!ok) entering = false
        return ok
    }

    fun onModeChanged(isInPip: Boolean) {
        inPip = isInPip
        entering = false
    }

    /**
     * Push current params (aspect, play/pause action, Android 12+
     * auto-enter) to the system. Called when the video registers,
     * starts/stops playing, or its size becomes known, so the
     * Home gesture can shrink it without a stale snapshot. Safe
     * to call while already in PiP - it refreshes the controls.
     */
    fun updateParams(activity: Activity) {
        if (!isSupported(activity)) return
        runCatching {
            activity.setPictureInPictureParams(buildParams(activity))
        }
    }

    private fun buildParams(activity: Activity): PictureInPictureParams {
        val playing = player?.isPlaying == true
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatio)
            .setActions(listOf(toggleAction(activity, playing)))
        sourceRect?.takeIf { it.width() > 0 && it.height() > 0 }?.let {
            builder.setSourceRectHint(it)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Smooth shrink on Home gesture / app switch, only
            // while a video is actually playing.
            builder.setAutoEnterEnabled(wantsPip)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun toggleAction(activity: Activity, playing: Boolean): RemoteAction {
        val intent = Intent(ACTION_TOGGLE).setPackage(activity.packageName)
        val pending = PendingIntent.getBroadcast(
            activity, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val label = if (playing) "Pause" else "Play"
        return RemoteAction(
            Icon.createWithResource(
                activity,
                if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play,
            ),
            label, label, pending,
        )
    }
}
