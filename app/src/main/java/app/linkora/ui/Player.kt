package app.linkora.ui

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.data.Prefs
import app.linkora.data.youtubeThumbnailUrl
import app.linkora.download.PublicDownloads
import app.linkora.player.AudioController
import app.linkora.player.VideoPip
import app.linkora.theme.LocalLinkoraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Repeat-one "1" badge. Always laid out fully INSIDE its parent
 * box (parent must reserve room and must not clip to a circle,
 * which used to slice the badge at the corner). The ring colour
 * separates it from the icon behind it.
 */
@Composable
private fun RepeatOneBadge(
    modifier: Modifier = Modifier,
    accent: Color,
    ring: Color,
) {
    Box(
        modifier.size(14.dp).clip(CircleShape)
            .background(accent)
            .border(1.5.dp, ring, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "1", color = Color.White, fontSize = 8.sp, lineHeight = 8.sp,
            fontWeight = FontWeight.Bold, maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/**
 * Audio plays through the background [app.linkora.player.PlaybackService]
 * (notification + lock-screen controls, keeps playing screen-off);
 * video uses an in-activity ExoPlayer. Both feed the same UI below via
 * the common [Player] interface. [queue] is the downloaded-files list;
 * for audio the service queue is its audio subset, so notification
 * next/previous walk downloaded songs.
 */
@Composable
fun PlayerScreen(
    item: DownloadItem?,
    queue: List<DownloadItem>,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit,
    onNext: (DownloadItem) -> Unit,
    onExtractAudio: (DownloadItem) -> Unit,
    onFullscreenChanged: (Boolean) -> Unit,
    onTrim: (DownloadItem) -> Unit = {},
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    if (item == null ||
        !PublicDownloads.exists(context, item.filePath)
    ) {
        Column(
            Modifier.fillMaxSize().background(Color.Transparent).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.MusicNote, null, tint = c.mutedInk, modifier = Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text(
                if (item == null) "Nothing playing yet" else "File not found",
                color = c.ink, fontWeight = FontWeight.Bold, fontSize = 19.sp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (item == null)
                    "Download a video or song, then tap it in Library to play offline."
                else "This download's file is missing from the phone. " +
                    "Pick another item in Library.",
                color = c.secondaryInk, fontSize = 14.sp,
            )
            Spacer(Modifier.height(20.dp))
            Box(
                Modifier.clip(RoundedCornerShape(14.dp)).background(c.accent)
                    .clickable { onBack() }
                    .padding(horizontal = 22.dp, vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Back to Library", color = c.onAccent,
                    fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        return
    }

    if (item.kind == MediaKind.AUDIO) {
        AudioPlayerHost(item, queue, onBack, onShare, onOpenWith, onNext, onExtractAudio, onFullscreenChanged, onTrim)
    } else {
        VideoPlayerHost(item, queue, onBack, onShare, onOpenWith, onNext, onExtractAudio, onFullscreenChanged, onTrim)
    }
}

@Composable
private fun AudioPlayerHost(
    item: DownloadItem,
    queue: List<DownloadItem>,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit,
    onNext: (DownloadItem) -> Unit,
    onExtractAudio: (DownloadItem) -> Unit,
    onFullscreenChanged: (Boolean) -> Unit,
    onTrim: (DownloadItem) -> Unit,
) {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }
    // Connect once; the controller intentionally outlives this screen so
    // playback continues in the background (see AudioController).
    DisposableEffect(Unit) {
        AudioController.connect(context) { controller = it }
        onDispose { }
    }
    LaunchedEffect(controller, item.id) {
        controller?.let { syncAudioQueue(context, it, item, queue) }
    }
    PlayerContent(item, queue, controller, onBack, onShare, onOpenWith, onNext, onExtractAudio, onFullscreenChanged, onTrim)
}

/** Point the service queue at [item] within the downloaded-audio list,
 *  without restarting a song that is already playing. */
private fun syncAudioQueue(
    context: Context,
    controller: MediaController,
    item: DownloadItem,
    queue: List<DownloadItem>,
) {
    val audioQueue = queue.filter {
        it.kind == MediaKind.AUDIO &&
            PublicDownloads.exists(context, it.filePath)
    }.ifEmpty { listOf(item) }
    val startIndex = audioQueue.indexOfFirst { it.id == item.id }
        .takeIf { it >= 0 } ?: 0
    val wantedIds = audioQueue.map { it.id.toString() }
    val currentIds = (0 until controller.mediaItemCount)
        .map { controller.getMediaItemAt(it).mediaId }
    // A queue loaded by an older app version has no artworkUri, so
    // the notification shows a generic play icon instead of the
    // song's thumbnail (Kaiser's report). Reload such a queue once
    // (preserving position/play state below) to attach artwork.
    val artworkMissing = currentIds == wantedIds &&
        audioQueue.any { entry ->
            (entry.thumbnailUrl ?: youtubeThumbnailUrl(entry.url)) != null
        } && (0 until controller.mediaItemCount).any {
            controller.getMediaItemAt(it).mediaMetadata.artworkUri == null
        }
    when {
        // Same queue, same song already loaded: leave it playing/paused.
        !artworkMissing && currentIds == wantedIds &&
            controller.currentMediaItem?.mediaId == item.id.toString() -> Unit
        // Same queue, different song tapped: jump within the queue.
        !artworkMissing && currentIds == wantedIds -> {
            controller.seekTo(startIndex, 0)
            controller.play()
        }
        // New/changed queue (or artwork-less queue): load it at the
        // tapped song, keeping position/state when it is the song
        // already playing so attaching artwork never restarts it.
        else -> {
            val sameSong =
                controller.currentMediaItem?.mediaId == item.id.toString()
            val resumePosition =
                if (sameSong) controller.currentPosition else 0L
            val wasPlaying = controller.playWhenReady
            controller.setMediaItems(
                audioQueue.map { entry -> audioMediaItem(context, entry) },
                startIndex,
                resumePosition,
            )
            controller.prepare()
            if (!sameSong || wasPlaying) controller.play()
        }
    }
}

/** MediaItem for one downloaded song, with the song's thumbnail as
 *  notification/lock-screen artwork so the card shows the template
 *  image small on the left instead of a generic play icon. The
 *  bitmap itself is fetched async by PlaybackService's BitmapLoader
 *  (Media3's default loader cannot fetch http(s) artwork). */
private fun audioMediaItem(context: Context, entry: DownloadItem): MediaItem {
    val artwork = entry.thumbnailUrl ?: youtubeThumbnailUrl(entry.url)
    return MediaItem.Builder()
        .setMediaId(entry.id.toString())
        .setUri(PublicDownloads.playableUri(context, entry.filePath!!))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(entry.title)
                .setArtist(entry.author)
                .setAlbumTitle(entry.platform.label)
                .apply {
                    if (!artwork.isNullOrBlank()) {
                        setArtworkUri(Uri.parse(artwork))
                    }
                }
                .build()
        )
        .build()
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPlayerHost(
    item: DownloadItem,
    queue: List<DownloadItem>,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit,
    onNext: (DownloadItem) -> Unit,
    onExtractAudio: (DownloadItem) -> Unit,
    onFullscreenChanged: (Boolean) -> Unit,
    onTrim: (DownloadItem) -> Unit,
) {
    val context = LocalContext.current
    val player = remember(item.id) {
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    forceEnableMediaCodecAsynchronousQueueing()
                }
            }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 500, 1_000)
            .setTargetBufferBytes(32 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .build()
            .apply {
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                videoChangeFrameRateStrategy =
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                setMediaItem(MediaItem.fromUri(PublicDownloads.playableUri(context, item.filePath!!)))
                prepare()
                playWhenReady = true
            }
    }
    DisposableEffect(item.id) {
        // Don't let background audio talk over the video.
        AudioController.pauseIfPlaying()
        // Picture-in-picture: leaving the app while this video
        // plays shrinks it into the floating mini-player instead
        // of pausing (Kaiser's YouTube-Premium-style request,
        // superseding pause-on-leave for playing video). Keep
        // the system's PiP params fresh: aspect from the real
        // video size, play/pause action, auto-enter on Android
        // 12+ only while actually playing.
        val activity = context as? ComponentActivity
        VideoPip.register(player)
        player.videoSize.takeIf { it.width > 0 }?.let {
            VideoPip.setVideoSize(
                it.width, it.height, it.unappliedRotationDegrees,
                it.pixelWidthHeightRatio)
        }
        activity?.let { VideoPip.updateParams(it) }
        val pipListener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                VideoPip.setVideoSize(
                    videoSize.width, videoSize.height,
                    videoSize.unappliedRotationDegrees,
                    videoSize.pixelWidthHeightRatio)
                activity?.let { VideoPip.updateParams(it) }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                activity?.let { VideoPip.updateParams(it) }
            }
        }
        player.addListener(pipListener)
        // Pause when the app leaves the foreground UNLESS the
        // video is going into / already in PiP. Paused video,
        // PiP disabled in system settings, or old Android: pause
        // exactly as before. onStop still always pauses, which
        // covers dismissing the PiP window and screen-off; PiP
        // itself only pauses the activity, never stops it.
        // Audio is different: it continues via PlaybackService.
        val observer = object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) {
                if (!VideoPip.shouldKeepPlaying(activity)) player.pause()
            }
            override fun onStop(owner: LifecycleOwner) { player.pause() }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            player.removeListener(pipListener)
            VideoPip.unregister(player)
            // No video on screen anymore: auto-enter off.
            activity?.let { VideoPip.updateParams(it) }
            // Leaving the player screen (back / tab switch): stop the
            // video completely, including its audio track.
            player.pause()
            player.stop()
            player.clearMediaItems()
            player.release()
        }
    }
    PlayerContent(item, queue, player, onBack, onShare, onOpenWith, onNext, onExtractAudio, onFullscreenChanged, onTrim)
}

@Composable
private fun PlayerContent(
    item: DownloadItem,
    queue: List<DownloadItem>,
    player: Player?,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit,
    onNext: (DownloadItem) -> Unit,
    onExtractAudio: (DownloadItem) -> Unit,
    onFullscreenChanged: (Boolean) -> Unit,
    onTrim: (DownloadItem) -> Unit,
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var position by remember(item.id) { mutableLongStateOf(0L) }
    var duration by remember(item.id) { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1f) }
    // Standard audio-player repeat cycle, persisted:
    // 0 = off, 1 = repeat all (whole queue), 2 = repeat one.
    var repeatMode by remember {
        mutableStateOf(Prefs(context).repeatMode)
    }
    // Video loop cycle, persisted separately from audio repeat:
    // 0 = off, 1 = loop all (queue wraps), 2 = loop this video.
    var videoRepeatMode by remember {
        mutableStateOf(Prefs(context).videoRepeatMode)
    }
    var soundOn by remember(item.id) { mutableStateOf(true) }
    var fullscreen by remember { mutableStateOf(false) }
    var showFsControls by remember { mutableStateOf(true) }
    // Double-tap seek feedback (YouTube style): side + accumulated
    // seconds; rapid double taps add up (10, 20, 30...).
    var seekHintForward by remember { mutableStateOf<Boolean?>(null) }
    var seekHintSeconds by remember { mutableStateOf(0) }
    var seekHintKey by remember { mutableStateOf(0) }
    val doubleTapSeek: (Boolean) -> Unit = { forward ->
        val current = player?.currentPosition ?: position
        val target = (current + if (forward) 10_000L else -10_000L)
            .coerceIn(0L, maxOf(duration, current))
        player?.seekTo(target)
        position = target
        seekHintSeconds =
            if (seekHintForward == forward) seekHintSeconds + 10 else 10
        seekHintForward = forward
        seekHintKey++
    }
    // pointerInput(Unit) keeps its first lambda, so route through
    // updated-state holders to always see current player/playing.
    val doubleTapSeekNow by rememberUpdatedState(doubleTapSeek)
    val playingNow by rememberUpdatedState(playing)
    val playerNow by rememberUpdatedState(player)
    val showFsControlsNow by rememberUpdatedState(showFsControls)
    LaunchedEffect(seekHintKey) {
        if (seekHintKey > 0) {
            delay(750)
            seekHintForward = null
            seekHintSeconds = 0
        }
    }
    val scope = rememberCoroutineScope()
    // Audio controller connects async; tapping play before it is
    // ready used to be a silent no-op.
    val togglePlay: () -> Unit = {
        val p = player
        if (p == null) {
            Toast.makeText(context, "Connecting player\u2026",
                Toast.LENGTH_SHORT).show()
        } else if (playing) p.pause() else p.play()
    }
    // Tap cycles video loop off -> loop all -> loop one -> off,
    // same as the audio repeat button. Loop-one is handed to
    // ExoPlayer (REPEAT_MODE_ONE); loop-all is manual queue
    // advance with wrap-around in the STATE_ENDED handler below,
    // because the video player holds a single media item.
    val cycleVideoRepeat: () -> Unit = {
        videoRepeatMode = (videoRepeatMode + 1) % 3
        Prefs(context).videoRepeatMode = videoRepeatMode
        player?.repeatMode = if (videoRepeatMode == 2) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
        // Turning loop on after the video already ended restarts it.
        if (videoRepeatMode != 0 &&
            player?.playbackState == Player.STATE_ENDED
        ) {
            player?.seekTo(0)
            player?.play()
        }
        Toast.makeText(
            context,
            when (videoRepeatMode) {
                1 -> "Loop all videos"
                2 -> "Loop this video"
                else -> "Loop off"
            },
            Toast.LENGTH_SHORT,
        ).show()
    }
    val itemNow by rememberUpdatedState(item)
    val queueNow by rememberUpdatedState(queue)
    val videoRepeatNow by rememberUpdatedState(videoRepeatMode)

    // Apply speed/repeat to whichever player instance is current
    // (a fresh ExoPlayer per video; the shared controller for audio).
    LaunchedEffect(player) {
        player?.setPlaybackSpeed(speed)
        player?.volume = if (soundOn) 1f else 0f
        player?.repeatMode = if (item.kind != MediaKind.AUDIO) {
            // Loop-one loops inside ExoPlayer; loop-all/off advance
            // manually on STATE_ENDED (single-item player).
            if (videoRepeatMode == 2) Player.REPEAT_MODE_ONE
            else Player.REPEAT_MODE_OFF
        } else when (repeatMode) {
            1 -> Player.REPEAT_MODE_ALL
            2 -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        playing = player?.isPlaying == true
    }

    DisposableEffect(player) {
        val current = player ?: return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    duration = current.duration.coerceAtLeast(0)
                }
                // Video only: audio auto-advances inside the service
                // queue and reports through onMediaItemTransition.
                // Video loop: one = restart this video (normally
                // ExoPlayer REPEAT_MODE_ONE never reaches ENDED),
                // all = next video, wrapping to the first at the
                // end of the queue; off = next video only.
                if (state == Player.STATE_ENDED &&
                    itemNow.kind == MediaKind.VIDEO
                ) {
                    val idx = queueNow.indexOfFirst { it.id == itemNow.id }
                    when (videoRepeatNow) {
                        2 -> {
                            current.seekTo(0)
                            current.play()
                        }
                        1 -> {
                            val next = queueNow.getOrNull(idx + 1)
                                ?: queueNow.firstOrNull()
                            if (next != null && next.id != itemNow.id) {
                                onNext(next)
                            } else {
                                current.seekTo(0)
                                current.play()
                            }
                        }
                        else -> queueNow.getOrNull(idx + 1)?.let(onNext)
                    }
                }
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                // Notification / lock-screen next-previous (or auto-
                // advance) changed the song: follow it in the UI.
                val id = mediaItem?.mediaId?.toLongOrNull() ?: return
                if (id != itemNow.id) {
                    queueNow.firstOrNull { it.id == id }?.let(onNext)
                }
            }
        }
        current.addListener(listener)
        onDispose { current.removeListener(listener) }
    }
    LaunchedEffect(player, item.id) {
        while (true) {
            if (player != null) {
                position = player.currentPosition.coerceAtLeast(0)
                val d = player.duration
                if (d > 0) duration = d
                playing = player.isPlaying
            }
            delay(400)
        }
    }

    // Proper fullscreen: landscape lock + immersive system bars,
    // restored on exit or when leaving the screen.
    val activity = context as? Activity
    // PiP mini-player: video-only UI; drop fullscreen so the
    // window is not landscape-locked/immersive while floating,
    // and returning from PiP lands in the normal player.
    val inPip = VideoPip.inPip && item.kind == MediaKind.VIDEO
    LaunchedEffect(inPip) {
        if (inPip && fullscreen) fullscreen = false
    }
    // Tell MainActivity so it hides the bottom nav and drops the
    // safe-area padding - otherwise the Scaffold bar stays visible
    // under the video and it is not true fullscreen.
    LaunchedEffect(fullscreen, item.kind) {
        if (item.kind != MediaKind.VIDEO && fullscreen) fullscreen = false
        onFullscreenChanged(fullscreen && item.kind == MediaKind.VIDEO)
    }
    DisposableEffect(Unit) {
        onDispose { onFullscreenChanged(false) }
    }
    DisposableEffect(fullscreen, item.kind) {
        if (fullscreen && item.kind == MediaKind.VIDEO && activity != null) {
            activity.requestedOrientation =
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            // Edge-to-edge into the cutout area + immersive bars.
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                activity.window.attributes =
                    activity.window.attributes.apply {
                        layoutInDisplayCutoutMode =
                            android.view.WindowManager.LayoutParams
                                .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }
            val controller = WindowCompat.getInsetsController(
                activity.window, activity.window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            onDispose {
                activity.requestedOrientation =
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.setDecorFitsSystemWindows(activity.window, true)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    activity.window.attributes =
                        activity.window.attributes.apply {
                            layoutInDisplayCutoutMode =
                                android.view.WindowManager.LayoutParams
                                    .LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                        }
                }
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        } else {
            onDispose { }
        }
    }
    // Back exits fullscreen first instead of leaving the player.
    BackHandler(enabled = fullscreen && item.kind == MediaKind.VIDEO) {
        fullscreen = false
    }
    // Auto-hide fullscreen controls after a few seconds.
    LaunchedEffect(fullscreen, showFsControls, playing) {
        if (fullscreen && showFsControls && playing) {
            delay(3500)
            showFsControls = false
        }
    }

    if (inPip) {
        // Floating mini-player: just the video, filling the
        // WHOLE PiP window. No tap layer - the system owns taps
        // here (expand back to the app) and shows the play/pause
        // RemoteAction from VideoPip params.
        //
        // Fill fix: RESIZE_MODE_FIT left the picture parked in
        // the top-left corner whenever the window aspect and
        // the surface size disagreed (stale surface from the
        // full-size player box, clamped PiP aspect, user
        // resizing the window). ZOOM scales the picture to
        // cover the window edge to edge - with the PiP aspect
        // now matching the display aspect (VideoPip), that is
        // a fill, not a crop, for normal videos. key() forces
        // a fresh PlayerView sized to the PiP window instead
        // of reusing the full-screen surface, and update()
        // re-asserts MATCH_PARENT + relayout on every pass.
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            key(item.id) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            keepScreenOn = true
                            resizeMode =
                                androidx.media3.ui.AspectRatioFrameLayout
                                    .RESIZE_MODE_ZOOM
                            setShutterBackgroundColor(
                                android.graphics.Color.BLACK)
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    update = { view ->
                        if (view.player !== player) view.player = player
                        val zoom = androidx.media3.ui.AspectRatioFrameLayout
                            .RESIZE_MODE_ZOOM
                        if (view.resizeMode != zoom) view.resizeMode = zoom
                        if (view.layoutParams?.width !=
                                ViewGroup.LayoutParams.MATCH_PARENT ||
                            view.layoutParams?.height !=
                                ViewGroup.LayoutParams.MATCH_PARENT
                        ) {
                            view.layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            view.requestLayout()
                        }
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        return
    }

    if (fullscreen && item.kind == MediaKind.VIDEO) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                        keepScreenOn = true
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { if (it.player !== player) it.player = player },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            // Transparent tap layer above PlayerView, which can
            // otherwise swallow taps meant for controls/seek.
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showFsControls = !showFsControlsNow },
                        onDoubleTap = { offset ->
                            doubleTapSeekNow(offset.x > size.width / 2f)
                        },
                    )
                },
            )
            seekHintForward?.let { forward ->
                SeekHint(forward, seekHintSeconds,
                    Modifier.align(
                        if (forward) Alignment.CenterEnd
                        else Alignment.CenterStart))
            }
            if (showFsControls) {
                // Top bar: title + exit
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopStart)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(item.title, color = Color.White, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.FullscreenExit, "Exit fullscreen",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                            .clickable { fullscreen = false })
                }
                // Center play/pause
                Box(
                    Modifier.align(Alignment.Center).size(72.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable { if (playing) player?.pause() else player?.play() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = "Play or pause", tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
                // Bottom: seek + times + exit
                Column(
                    Modifier.fillMaxWidth().align(Alignment.BottomStart)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Slider(
                        value = if (duration > 0) position.toFloat() / duration else 0f,
                        onValueChange = { frac ->
                            if (duration > 0) {
                                player?.seekTo((frac * duration).toLong())
                                position = (frac * duration).toLong()
                            }
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent, activeTrackColor = c.accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                        ),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${paddedTime(position / 1000)} / ${paddedTime(duration / 1000)}",
                            color = Color.White, fontSize = 13.sp,
                        )
                        Text("-10", color = Color.White, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                val t = (position - 10_000L).coerceAtLeast(0L)
                                player?.seekTo(t); position = t
                            }.padding(horizontal = 10.dp, vertical = 6.dp))
                        Text("+10", color = Color.White, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                val t = (position + 10_000L)
                                    .coerceAtMost(maxOf(duration, position))
                                player?.seekTo(t); position = t
                            }.padding(horizontal = 10.dp, vertical = 6.dp))
                        // Loop: off -> all -> one, same cycle as
                        // the normal player chip.
                        // Visible button box: the "1" badge is inset
                        // INSIDE this box (never overlaid past its
                        // edge), so it can never look outside.
                        Box(
                            Modifier.size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.14f))
                                .clickable { cycleVideoRepeat() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Repeat,
                                when (videoRepeatMode) {
                                    1 -> "Loop all videos"
                                    2 -> "Loop this video"
                                    else -> "Loop off"
                                },
                                tint = if (videoRepeatMode != 0) c.accent
                                    else Color.White,
                                modifier = Modifier.size(22.dp))
                            if (videoRepeatMode == 2) {
                                RepeatOneBadge(
                                    Modifier.align(Alignment.TopEnd)
                                        .padding(top = 4.dp, end = 4.dp),
                                    accent = c.accent, ring = Color.Black,
                                )
                            }
                            if (videoRepeatMode != 0) {
                                Box(
                                    Modifier.align(Alignment.BottomCenter)
                                        .padding(bottom = 4.dp)
                                        .size(4.dp).clip(CircleShape)
                                        .background(c.accent),
                                )
                            }
                        }
                        Icon(Icons.Filled.FullscreenExit, "Exit fullscreen",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                                .clickable { fullscreen = false })
                    }
                }
            }
        }
        return
    }

    Column(
        Modifier.fillMaxSize().background(Color.Transparent)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.KeyboardArrowDown, "Back", tint = c.ink,
                modifier = Modifier.size(30.dp).clickable { onBack() })
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (item.kind == MediaKind.AUDIO) "Now playing" else "Offline video",
                    color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    if (item.kind == MediaKind.AUDIO) "Extracted audio · Offline"
                    else displayFormat(item).replace(" ", " · "),
                    color = c.secondaryInk, fontSize = 12.sp,
                )
            }
            Icon(Icons.Filled.MoreVert, "Open with", tint = c.ink,
                modifier = Modifier.size(26.dp).clickable { onOpenWith(item) })
        }
        Spacer(Modifier.height(20.dp))

        if (item.kind == MediaKind.VIDEO) {
          Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(20.dp)).background(Color.Black)
                // Shrink-animation origin for PiP entry.
                .onGloballyPositioned { coords ->
                    if (!VideoPip.inPip) {
                        val b = coords.boundsInWindow()
                        VideoPip.sourceRect = android.graphics.Rect(
                            b.left.toInt(), b.top.toInt(),
                            b.right.toInt(), b.bottom.toInt(),
                        )
                    }
                },
          ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                        keepScreenOn = true
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                    }
                },
                update = { if (it.player !== player) it.player = player },
                onRelease = { it.player = null },
                modifier = Modifier.fillMaxSize(),
            )
            // Transparent tap layer above PlayerView (see fullscreen).
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            if (playingNow) playerNow?.pause()
                            else playerNow?.play()
                        },
                        onDoubleTap = { offset ->
                            doubleTapSeekNow(offset.x > size.width / 2f)
                        },
                    )
                },
            )
            seekHintForward?.let { forward ->
                SeekHint(forward, seekHintSeconds,
                    Modifier.align(
                        if (forward) Alignment.CenterEnd
                        else Alignment.CenterStart))
            }
          }
        } else {
            // Studio tape-deck style cover
            Box(
                Modifier.fillMaxWidth().aspectRatio(1.15f)
                    .clip(RoundedCornerShape(26.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(26.dp))
                    .clickable { togglePlay() },
                contentAlignment = Alignment.Center,
            ) {
                CassetteReels(
                    playing = playing,
                    progress = if (duration > 0)
                        (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                )
                Text(
                    sideALabel(item),
                    color = c.mutedInk, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(18.dp),
                )
                Box(
                    Modifier.align(Alignment.TopEnd).padding(18.dp).size(9.dp)
                        .clip(CircleShape).background(c.accent)
                )
            }
        }

        Spacer(Modifier.height(22.dp))
        Text(item.title, color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                if (item.kind == MediaKind.AUDIO)
                    "${item.author} · ${item.platform.label} Audio"
                else "${item.author} · Downloaded from ${item.platform.label}",
                color = c.secondaryInk, fontSize = 13.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(displayFormat(item), color = c.secondaryInk, fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(c.raised)
                    .padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Spacer(Modifier.height(18.dp))

        if (item.kind == MediaKind.AUDIO) {
            Waveform(
                progress = if (duration > 0) position.toFloat() / duration else 0f,
                seed = item.id,
                onSeek = { frac ->
                    if (duration > 0) {
                        val target = (frac * duration).toLong()
                        player?.seekTo(target)
                        position = target
                    }
                },
            )
            Spacer(Modifier.height(6.dp))
        }
        Slider(
            value = if (duration > 0) position.toFloat() / duration else 0f,
            onValueChange = { frac ->
                if (duration > 0) {
                    player?.seekTo((frac * duration).toLong())
                    position = (frac * duration).toLong()
                }
            },
            colors = SliderDefaults.colors(
                thumbColor = c.accent, activeTrackColor = c.accent,
                inactiveTrackColor = c.raised,
            ),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(paddedTime(position / 1000), color = c.secondaryInk, fontSize = 12.5.sp)
            Text(
                if (item.kind == MediaKind.AUDIO) figmaBytes(item.totalBytes)
                else "${figmaBytes(item.totalBytes)} · Saved locally",
                color = c.mutedInk, fontSize = 12.sp,
            )
            Text(paddedTime(duration / 1000), color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Spacer(Modifier.height(14.dp))
        val seekBy: (Long) -> Unit = { deltaMs ->
            val target = (position + deltaMs).coerceIn(0L, maxOf(duration, position))
            player?.seekTo(target)
            position = target
        }
        val cycleSpeed: () -> Unit = {
            speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
            player?.setPlaybackSpeed(speed)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (item.kind == MediaKind.AUDIO) {
                // Tap cycles off -> repeat all -> repeat one -> off,
                // like every standard audio player. Red when active,
                // small "1" badge for repeat-one. Persisted.
                // Visible button box: the "1" badge is inset INSIDE
                // this box (never overlaid past its edge), so it can
                // never look like it escaped the button.
                Box(
                    Modifier.size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.raised)
                        .clickable {
                        repeatMode = (repeatMode + 1) % 3
                        Prefs(context).repeatMode = repeatMode
                        player?.repeatMode = when (repeatMode) {
                            1 -> Player.REPEAT_MODE_ALL
                            2 -> Player.REPEAT_MODE_ONE
                            else -> Player.REPEAT_MODE_OFF
                        }
                        Toast.makeText(
                            context,
                            when (repeatMode) {
                                1 -> "Repeat all"
                                2 -> "Repeat one"
                                else -> "Repeat off"
                            },
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Repeat,
                        when (repeatMode) {
                            1 -> "Repeat all"
                            2 -> "Repeat one"
                            else -> "Repeat off"
                        },
                        tint = if (repeatMode != 0) c.accent else c.secondaryInk,
                        modifier = Modifier.size(22.dp))
                    if (repeatMode == 2) {
                        RepeatOneBadge(
                            Modifier.align(Alignment.TopEnd)
                                .padding(top = 4.dp, end = 4.dp),
                            accent = c.accent, ring = c.raised,
                        )
                    }
                    if (repeatMode != 0) {
                        // Active dot inside the button box.
                        Box(
                            Modifier.align(Alignment.BottomCenter)
                                .padding(bottom = 4.dp)
                                .size(4.dp).clip(CircleShape)
                                .background(c.accent),
                        )
                    }
                }
            } else {
                // P05: -10s seek
                Text(
                    "-10", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.raised)
                        .clickable { seekBy(-10_000L) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            Icon(Icons.Filled.SkipPrevious, "Previous", tint = c.ink,
                modifier = Modifier.size(34.dp).clickable {
                    val idx = queue.indexOfFirst { it.id == item.id }
                    when {
                        item.kind == MediaKind.AUDIO &&
                            player?.hasPreviousMediaItem() == true ->
                            player?.seekToPreviousMediaItem()
                        idx > 0 -> onNext(queue[idx - 1])
                        player != null -> player?.seekTo(0)
                        else -> Toast.makeText(
                            context, "Start of queue", Toast.LENGTH_SHORT,
                        ).show()
                    }
                })
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(c.ink)
                    .clickable { togglePlay() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = "Play or pause", tint = c.canvas,
                    modifier = Modifier.size(38.dp),
                )
            }
            Icon(Icons.Filled.SkipNext, "Next", tint = c.ink,
                modifier = Modifier.size(34.dp).clickable {
                    val idx = queue.indexOfFirst { it.id == item.id }
                    val next = queue.getOrNull(idx + 1)
                    if (item.kind == MediaKind.AUDIO &&
                        player?.hasNextMediaItem() == true
                    ) {
                        player?.seekToNextMediaItem()
                    } else if (next != null) {
                        onNext(next)
                    } else {
                        Toast.makeText(
                            context, "End of queue", Toast.LENGTH_SHORT,
                        ).show()
                    }
                })
            if (item.kind == MediaKind.AUDIO) {
                Text(
                    "${speed}x", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.raised)
                        .clickable { cycleSpeed() }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else {
                // P05: +10s seek
                Text(
                    "+10", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.raised)
                        .clickable { seekBy(10_000L) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }

        if (item.kind == MediaKind.VIDEO) {
            Spacer(Modifier.height(16.dp))
            // P05 chips: 1.0x / Sound on / Fullscreen
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PlayerChip(Modifier.weight(1f), "${speed}x") { cycleSpeed() }
                Row(
                    Modifier.weight(1.4f).clip(RoundedCornerShape(12.dp))
                        .background(c.raised)
                        .clickable {
                            soundOn = !soundOn
                            player?.volume = if (soundOn) 1f else 0f
                        }
                        .padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (soundOn) Icons.Filled.VolumeUp else Icons.Filled.VolumeOff,
                        null, tint = c.ink, modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(if (soundOn) "Sound on" else "Sound off",
                        color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    Modifier.weight(1.4f).clip(RoundedCornerShape(12.dp))
                        .background(c.raised)
                        .clickable {
                            showFsControls = true
                            fullscreen = !fullscreen
                        }
                        .padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (fullscreen) Icons.Filled.FullscreenExit
                        else Icons.Filled.Fullscreen,
                        null, tint = c.ink, modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text("Fullscreen", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(10.dp))
            // Loop chip (full width): loop cycles off -> all -> one,
            // red when active with a "1" badge for loop-one.
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .background(
                            if (videoRepeatMode != 0) c.accentSoft
                            else c.raised
                        )
                        .clickable { cycleVideoRepeat() }
                        .padding(vertical = 11.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Icon and "1" badge sit side by side in the
                    // chip's own row (never overlaid on the icon), so
                    // the badge is always fully inside the chip box
                    // with clear space around it on every side.
                    Icon(
                        Icons.Filled.Repeat,
                        when (videoRepeatMode) {
                            1 -> "Loop all videos"
                            2 -> "Loop this video"
                            else -> "Loop off"
                        },
                        tint = if (videoRepeatMode != 0) c.accent
                            else c.ink,
                        modifier = Modifier.size(18.dp),
                    )
                    if (videoRepeatMode == 2) {
                        Spacer(Modifier.width(5.dp))
                        RepeatOneBadge(
                            accent = c.accent,
                            ring = c.accentSoft,
                        )
                    }
                    Spacer(Modifier.width(7.dp))
                    Text(
                        when (videoRepeatMode) {
                            1 -> "Loop all"
                            2 -> "Loop one"
                            else -> "Loop off"
                        },
                        color = if (videoRepeatMode != 0) c.accent
                            else c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            // P05: Extract audio track card
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(18.dp))
                    .clickable { onExtractAudio(item) }
                    .padding(horizontal = 16.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))
                        .background(c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.MusicNote, null, tint = c.accent,
                        modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Extract audio track", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                    Text(
                        if (duration > 0)
                            "Save as MP3 320k · ${figmaBytes(duration / 1000 * 40_000L)}"
                        else "Save as MP3 320k",
                        color = c.secondaryInk, fontSize = 12.5.sp,
                    )
                }
                Icon(Icons.Filled.Download, "Extract audio", tint = c.secondaryInk,
                    modifier = Modifier.size(22.dp))
            }
        }

        Spacer(Modifier.height(14.dp))
        // Trim / ringtone cutter: cut a clip or make a ringtone on-device.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(c.surface)
                .border(1.dp, c.border, RoundedCornerShape(18.dp))
                .clickable { onTrim(item) }
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))
                    .background(c.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.ContentCut, null, tint = c.accent,
                    modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Trim & ringtone", color = c.ink,
                    fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
                Text(
                    if (item.kind == MediaKind.AUDIO)
                        "Cut a clip or make a ringtone · MP3 320k"
                    else "Cut a video clip or make a ringtone",
                    color = c.secondaryInk, fontSize = 12.5.sp,
                )
            }
            Icon(Icons.Filled.ChevronRight, "Trim", tint = c.secondaryInk,
                modifier = Modifier.size(22.dp))
        }

        Spacer(Modifier.height(18.dp))
        // D05: Save to Files / Share audio · P05: Save to Photos / Share video
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.ink)
                    .clickable {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                saveCopyToDevice(context, item)
                            }
                            Toast.makeText(
                                context,
                                if (ok) {
                                    if (item.kind == MediaKind.AUDIO) "Saved to Files"
                                    else "Saved to Photos"
                                } else "Couldn't save a copy",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Download, null, tint = c.canvas,
                        modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (item.kind == MediaKind.AUDIO) "Save to Files"
                        else "Save to Photos",
                        color = c.canvas, fontWeight = FontWeight.Bold,
                    )
                }
            }
            Box(
                Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.raised).clickable { onShare(item) },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Share, null, tint = c.ink, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (item.kind == MediaKind.AUDIO) "Share audio" else "Share video",
                        color = c.ink, fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PlayerChip(modifier: Modifier, label: String, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(c.raised)
            .clickable { onClick() }.padding(vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}


/**
 * Cassette deck (Kaiser's design): BOTH reels fill together, in
 * lockstep, as the audio advances. The red fill starts at the top
 * of each wheel and its front edge travels gradually downward -
 * top half red at 50%, the whole wheel red when the song ends -
 * while a red arc sweeps around both outer rings from the top,
 * down the sides, to the bottom. Both wheels rotate while playing
 * (pause freezes them); seeking moves both fills to match.
 */
@Composable
private fun CassetteReels(playing: Boolean, progress: Float) {
    val c = LocalLinkoraColors.current
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        if (!playing) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (true) {
            val now = withFrameMillis { it }
            // ~90 degrees/sec, frame-rate independent.
            angle = (angle + (now - last) * 0.09f) % 360f
            last = now
        }
    }
    // Progress arrives in ~400ms steps; ease it so the red front
    // glides downward instead of jumping.
    val animatedProgress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = 450,
            easing = androidx.compose.animation.core.LinearEasing,
        ),
        label = "cassetteFill",
    )
    val accent = c.accent; val ring = c.subtle
    val tape = c.raised; val ink = c.ink; val surface = c.surface
    Canvas(Modifier.fillMaxSize().padding(36.dp)) {
        val r = size.minDimension / 4.4f
        val cy = size.height / 2
        val p = animatedProgress.coerceIn(0f, 1f)
        val lx = size.width * 0.28f; val rx = size.width * 0.72f

        // Tape strand joining the two wheels along the top; the red
        // portion grows with progress, tying the pair together.
        drawLine(ring, Offset(lx, cy - r), Offset(rx, cy - r),
            strokeWidth = 5f)
        if (p > 0f) {
            drawLine(
                accent, Offset(lx, cy - r),
                Offset(lx + (rx - lx) * p, cy - r),
                strokeWidth = 5f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }

        // Identical treatment for both wheels: same size, same fill.
        listOf(lx, rx).forEach { cx ->
            val center = Offset(cx, cy)
            // Base disc + faint tape grooves.
            drawCircle(tape, r, center)
            for (groove in listOf(0.86f, 0.70f, 0.54f)) {
                drawCircle(
                    ring.copy(alpha = 0.55f), r * groove, center,
                    style = Stroke(2.5f),
                )
            }

            // Red fill: clipped to the wheel, front edge descending
            // from the top (p=0) to the bottom (p=1).
            if (p > 0f) {
                val top = cy - r
                val frontY = top + 2f * r * p
                val wheel = Path().apply {
                    addOval(Rect(cx - r, top, cx + r, cy + r))
                }
                clipPath(wheel) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                accent.copy(alpha = 0.95f),
                                accent.copy(alpha = 0.62f),
                            ),
                            startY = top,
                            endY = cy + r,
                        ),
                        topLeft = Offset(cx - r, top),
                        size = Size(2f * r, frontY - top),
                    )
                    // Grooves stay faintly visible through the fill.
                    for (groove in listOf(0.86f, 0.70f, 0.54f)) {
                        drawCircle(
                            Color.White.copy(alpha = 0.16f),
                            r * groove, center, style = Stroke(2.5f),
                        )
                    }
                }
                // Glowing leading edge where the fill has reached -
                // the chord across the wheel at the front line.
                if (p < 1f) {
                    val dy = frontY - cy
                    val halfChord = sqrt(maxOf(r * r - dy * dy, 0f))
                    drawLine(
                        accent.copy(alpha = 0.35f),
                        Offset(cx - halfChord, frontY),
                        Offset(cx + halfChord, frontY),
                        strokeWidth = 14f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                    drawLine(
                        Color.White.copy(alpha = 0.85f),
                        Offset(cx - halfChord, frontY),
                        Offset(cx + halfChord, frontY),
                        strokeWidth = 4f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }

            // Outer guide ring, then the red progress arc sweeping
            // from the top down around BOTH wheels.
            drawCircle(ring, r, center, style = Stroke(10f))
            if (p > 0f) {
                drawArc(
                    accent, -90f, 360f * p, false,
                    topLeft = Offset(cx - r, cy - r),
                    size = Size(2f * r, 2f * r),
                    style = Stroke(
                        10f,
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    ),
                )
            }

            // Rotating arms over the fill so the spin stays visible
            // at every fill level, on both wheels together.
            for (i in 0 until 6) {
                val a = Math.toRadians((angle + i * 60f).toDouble())
                val inner = r * 0.30f; val outer = r * 0.60f
                drawLine(
                    ink.copy(alpha = 0.72f),
                    Offset(cx + inner * cos(a).toFloat(),
                        cy + inner * sin(a).toFloat()),
                    Offset(cx + outer * cos(a).toFloat(),
                        cy + outer * sin(a).toFloat()),
                    strokeWidth = 9f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                drawCircle(
                    ink.copy(alpha = 0.72f), r * 0.055f,
                    Offset(cx + outer * cos(a).toFloat(),
                        cy + outer * sin(a).toFloat()),
                )
            }
            // Hub: solid centre disc, ring, spokes, red core.
            drawCircle(surface, r * 0.30f, center)
            drawCircle(ink.copy(alpha = 0.72f), r * 0.30f, center,
                style = Stroke(6f))
            for (i in 0 until 6) {
                val a = Math.toRadians((angle + i * 60f).toDouble())
                drawLine(
                    ink.copy(alpha = 0.72f),
                    Offset(cx + r * 0.13f * cos(a).toFloat(),
                        cy + r * 0.13f * sin(a).toFloat()),
                    Offset(cx + r * 0.24f * cos(a).toFloat(),
                        cy + r * 0.24f * sin(a).toFloat()),
                    strokeWidth = 7f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            drawCircle(accent, r * 0.09f, center)
            drawCircle(Color.White.copy(alpha = 0.9f), r * 0.035f, center)
        }
    }
}

/** D05 tape label: "SIDE A · 320 KBPS · 48 KHZ" for studio audio. */
private fun sideALabel(item: DownloadItem): String {
    val kbps = audioBitrateKbps(item)
    return when {
        kbps == 320 -> "SIDE A · 320 KBPS · 48 KHZ"
        kbps != null -> "SIDE A · $kbps KBPS"
        else -> "SIDE A · ${item.ext.uppercase()}"
    }
}

/** Figma player times are zero-padded: 01:42 / 03:18 / 04:18. */
private fun paddedTime(sec: Long): String {
    val s = maxOf(sec, 0L)
    val h = s / 3600; val m = (s % 3600) / 60; val r = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, r)
    else "%02d:%02d".format(m, r)
}

/**
 * Copy the saved file into the device media library: audio to
 * Music/Linkora ("Save to Files"), video to Movies/Linkora so it
 * shows in Photos/Gallery ("Save to Photos"). Runs off the UI thread.
 */
private fun saveCopyToDevice(context: Context, item: DownloadItem): Boolean {
    // Source may be a public Download/Linkora content:// URI or a
    // legacy app-private path; openInput handles both.
    if (!PublicDownloads.exists(context, item.filePath)) return false
    val ext = item.ext.lowercase().ifBlank {
        if (item.kind == MediaKind.AUDIO) "mp3" else "mp4"
    }
    val mime = when (ext) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> if (item.kind == MediaKind.AUDIO) "audio/*" else "video/*"
    }
    val safeTitle = item.title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        .ifBlank { "Linkora" }
    val collection = if (item.kind == MediaKind.AUDIO)
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "$safeTitle.$ext")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                if (item.kind == MediaKind.AUDIO) "Music/Linkora" else "Movies/Linkora",
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = try {
        resolver.insert(collection, values)
    } catch (e: Exception) {
        null
    } ?: return false
    return try {
        val out = resolver.openOutputStream(uri) ?: run {
            runCatching { resolver.delete(uri, null, null) }
            return false
        }
        out.use { o ->
            val input = PublicDownloads.openInput(context, item.filePath)
                ?: throw IllegalStateException("Source file unreadable")
            input.use { it.copyTo(o) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        true
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        false
    }
}

@Composable
private fun Waveform(progress: Float, seed: Long, onSeek: (Float) -> Unit) {
    val c = LocalLinkoraColors.current
    val accent = c.accent; val dim = c.subtle
    // pointerInput(Unit) keeps its first lambda; route through an
    // updated-state holder so duration/player are never stale.
    val onSeekNow by rememberUpdatedState(onSeek)
    Canvas(
        Modifier.fillMaxWidth().height(56.dp).pointerInput(Unit) {
            detectTapGestures { offset ->
                if (size.width > 0) {
                    onSeekNow((offset.x / size.width).coerceIn(0f, 1f))
                }
            }
        },
    ) {
        val bars = 56
        val gap = size.width / bars
        for (i in 0 until bars) {
            val h = (0.25f + 0.75f * abs(sin((i + seed % 17) * 0.55f))) * size.height
            val x = gap * i + gap / 2
            drawLine(
                color = if (i.toFloat() / bars <= progress) accent else dim,
                start = Offset(x, (size.height - h) / 2),
                end = Offset(x, (size.height + h) / 2),
                strokeWidth = gap * 0.45f,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }
    }
}


/** YouTube-style double-tap seek feedback: ripple disc + label. */
@Composable
private fun SeekHint(forward: Boolean, seconds: Int, modifier: Modifier) {
    Box(
        modifier.padding(horizontal = 28.dp).size(96.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.22f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                if (forward) Icons.Filled.FastForward
                else Icons.Filled.FastRewind,
                contentDescription = null, tint = Color.White,
                modifier = Modifier.size(34.dp),
            )
            Text("$seconds seconds", color = Color.White,
                fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}
