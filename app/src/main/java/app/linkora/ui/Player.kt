package app.linkora.ui

import android.net.Uri
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.data.formatBytes
import app.linkora.data.formatDuration
import app.linkora.player.AudioController
import app.linkora.theme.LocalLinkoraColors
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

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
    onOpenWith: (DownloadItem) -> Unit = {},
    onSaveToGallery: (DownloadItem) -> Unit = {},
    onExtractAudio: (DownloadItem) -> Unit = {},
    onRename: (Long, String) -> Unit = { _, _ -> },
    onDelete: (DownloadItem, Boolean) -> Unit = { _, _ -> },
    onToggleFavorite: (DownloadItem) -> Unit = {},
    onNext: (DownloadItem) -> Unit,
) {
    val c = LocalLinkoraColors.current
    if (item == null || item.filePath == null || !File(item.filePath).exists()) {
        Column(
            Modifier.fillMaxSize().background(c.canvas).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.MusicNote, null, tint = c.mutedInk, modifier = Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text("Nothing playing yet", color = c.ink, fontWeight = FontWeight.Bold,
                fontSize = 19.sp)
            Spacer(Modifier.height(8.dp))
            Text("Download a video or song, then tap it in Library to play offline.",
                color = c.secondaryInk, fontSize = 14.sp)
        }
        return
    }

    if (item.kind == MediaKind.AUDIO) {
        AudioPlayerHost(
            item, queue, onBack, onShare, onOpenWith, onSaveToGallery, onExtractAudio,
            onRename, onDelete, onToggleFavorite, onNext,
        )
    } else {
        VideoPlayerHost(
            item, queue, onBack, onShare, onOpenWith, onSaveToGallery, onExtractAudio,
            onRename, onDelete, onToggleFavorite, onNext,
        )
    }
}

@Composable
private fun AudioPlayerHost(
    item: DownloadItem,
    queue: List<DownloadItem>,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit = {},
    onSaveToGallery: (DownloadItem) -> Unit = {},
    onExtractAudio: (DownloadItem) -> Unit = {},
    onRename: (Long, String) -> Unit = { _, _ -> },
    onDelete: (DownloadItem, Boolean) -> Unit = { _, _ -> },
    onToggleFavorite: (DownloadItem) -> Unit = {},
    onNext: (DownloadItem) -> Unit,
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
        controller?.let { syncAudioQueue(it, item, queue) }
    }
    PlayerContent(
        item, queue, controller, onBack, onShare, onOpenWith, onSaveToGallery, onExtractAudio,
        onRename, onDelete, onToggleFavorite, onNext,
    )
}

/** Point the service queue at [item] within the downloaded-audio list,
 *  without restarting a song that is already playing. */
private fun syncAudioQueue(
    controller: MediaController,
    item: DownloadItem,
    queue: List<DownloadItem>,
) {
    val audioQueue = queue.filter {
        it.kind == MediaKind.AUDIO && it.filePath != null &&
            File(it.filePath).exists()
    }.ifEmpty { listOf(item) }
    val startIndex = audioQueue.indexOfFirst { it.id == item.id }
        .takeIf { it >= 0 } ?: 0
    val wantedIds = audioQueue.map { it.id.toString() }
    val currentIds = (0 until controller.mediaItemCount)
        .map { controller.getMediaItemAt(it).mediaId }
    when {
        // Same queue, same song already loaded: leave it playing/paused.
        currentIds == wantedIds &&
            controller.currentMediaItem?.mediaId == item.id.toString() -> Unit
        // Same queue, different song tapped: jump within the queue.
        currentIds == wantedIds -> {
            controller.seekTo(startIndex, 0)
            controller.play()
        }
        // New/changed queue: load it at the tapped song.
        else -> {
            controller.setMediaItems(
                audioQueue.map { entry ->
                    MediaItem.Builder()
                        .setMediaId(entry.id.toString())
                        .setUri(Uri.fromFile(File(entry.filePath!!)))
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(entry.title)
                                .setArtist(entry.author)
                                .setAlbumTitle(entry.platform.label)
                                .build()
                        )
                        .build()
                },
                startIndex,
                0,
            )
            controller.prepare()
            controller.play()
        }
    }
}

@Composable
private fun VideoPlayerHost(
    item: DownloadItem,
    queue: List<DownloadItem>,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit = {},
    onSaveToGallery: (DownloadItem) -> Unit = {},
    onExtractAudio: (DownloadItem) -> Unit = {},
    onRename: (Long, String) -> Unit = { _, _ -> },
    onDelete: (DownloadItem, Boolean) -> Unit = { _, _ -> },
    onToggleFavorite: (DownloadItem) -> Unit = {},
    onNext: (DownloadItem) -> Unit,
) {
    val context = LocalContext.current
    val player = remember(item.id) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(File(item.filePath!!).toURI().toString()))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(item.id) {
        // Don't let background audio talk over the video, and pause video
        // when the user switches away from the app.
        AudioController.pauseIfPlaying()
        val lifecycle = (context as? LifecycleOwner)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            player.release()
        }
    }
    PlayerContent(
        item, queue, player, onBack, onShare, onOpenWith, onSaveToGallery, onExtractAudio,
        onRename, onDelete, onToggleFavorite, onNext,
    )
}

@Composable
private fun PlayerContent(
    item: DownloadItem,
    queue: List<DownloadItem>,
    player: Player?,
    onBack: () -> Unit,
    onShare: (DownloadItem) -> Unit,
    onOpenWith: (DownloadItem) -> Unit = {},
    onSaveToGallery: (DownloadItem) -> Unit = {},
    onExtractAudio: (DownloadItem) -> Unit = {},
    onRename: (Long, String) -> Unit = { _, _ -> },
    onDelete: (DownloadItem, Boolean) -> Unit = { _, _ -> },
    onToggleFavorite: (DownloadItem) -> Unit = {},
    onNext: (DownloadItem) -> Unit,
) {
    val c = LocalLinkoraColors.current
    var playing by remember { mutableStateOf(false) }
    var position by remember(item.id) { mutableLongStateOf(0L) }
    var duration by remember(item.id) { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1f) }
    var repeat by remember { mutableStateOf(false) }
    var muted by remember(item.id) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    val repeatNow by rememberUpdatedState(repeat)
    val itemNow by rememberUpdatedState(item)
    val queueNow by rememberUpdatedState(queue)

    // Apply speed/repeat to whichever player instance is current
    // (a fresh ExoPlayer per video; the shared controller for audio).
    LaunchedEffect(player) {
        player?.setPlaybackSpeed(speed)
        player?.repeatMode =
            if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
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
                if (state == Player.STATE_ENDED && !repeatNow &&
                    itemNow.kind == MediaKind.VIDEO
                ) {
                    val idx = queueNow.indexOfFirst { it.id == itemNow.id }
                    queueNow.getOrNull(idx + 1)?.let(onNext)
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

    fun togglePlay() {
        if (playing) {
            player?.pause()
        } else {
            if (player?.playbackState == Player.STATE_ENDED) {
                player.seekTo(0)
            }
            player?.play()
        }
    }

    fun seekBy(deltaMs: Long) {
        val target = (position + deltaMs).coerceIn(0L, duration.coerceAtLeast(0L))
        player?.seekTo(target)
        position = target
    }

    val progress = (if (duration > 0) position.toFloat() / duration else 0f).coerceIn(0f, 1f)

    Column(
        Modifier.fillMaxSize().background(c.canvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        // Figma D05 / P05 header: bordered square buttons + centered title & monospace subtitle
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(12.dp))
                    .clickable { onBack() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, "Back", tint = c.ink,
                    modifier = Modifier.size(22.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (item.kind == MediaKind.AUDIO) "Now playing" else "Offline video",
                    color = c.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    if (item.kind == MediaKind.AUDIO) "Extracted audio · Offline"
                    else "${item.formatLabel} · ${item.ext.uppercase()}",
                    color = c.secondaryInk, fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(12.dp))
                    .clickable { showOptions = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.MoreHoriz, "More", tint = c.ink,
                    modifier = Modifier.size(21.dp))
            }
        }
        Spacer(Modifier.height(18.dp))

        if (item.kind == MediaKind.VIDEO) {
            // Figma P05: Video stage with -10 / Play-Pause / +10 overlay
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(20.dp)).background(Color.Black),
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = false
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    update = { view ->
                        if (view.player !== player) view.player = player
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(46.dp).clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .clickable { seekBy(-10_000L) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("-10", color = Color.White, fontSize = 13.sp,
                            fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                    Box(
                        Modifier.size(62.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.92f))
                            .clickable { togglePlay() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = "Play or pause", tint = Color.Black,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                    Box(
                        Modifier.size(46.dp).clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .clickable { seekBy(10_000L) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+10", color = Color.White, fontSize = 13.sp,
                            fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Slider(
                value = progress,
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
                Text(formatDuration(position / 1000).ifEmpty { "0:00" },
                    color = c.secondaryInk, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text("${formatBytes(item.totalBytes)} · Saved locally",
                    color = c.mutedInk, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                Text(formatDuration(duration / 1000).ifEmpty { "0:00" },
                    color = c.secondaryInk, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(18.dp))
            Text(item.title, color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text("${item.author} · Downloaded from ${item.platform.label}",
                color = c.secondaryInk, fontSize = 13.5.sp)
            Spacer(Modifier.height(16.dp))
            // Figma P05: 3 studio action pills (Speed, Sound on/Muted, Fullscreen)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(13.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(13.dp))
                        .clickable {
                            speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
                            player?.setPlaybackSpeed(speed)
                        },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Speed, null, tint = c.secondaryInk, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${speed}x", color = c.ink, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
                Row(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(13.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(13.dp))
                        .clickable {
                            muted = !muted
                            player?.volume = if (muted) 0f else 1f
                        },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                        null, tint = if (muted) c.accent else c.secondaryInk,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (muted) "Muted" else "Sound on", color = c.ink, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold)
                }
                Row(
                    Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(13.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(13.dp))
                        .clickable { fullscreen = true },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Fullscreen, null, tint = c.secondaryInk,
                        modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Fullscreen", color = c.ink, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(14.dp))
            // Figma P05: Extract audio track card
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .background(c.surface)
                    .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                    .clickable { onExtractAudio(item) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.GraphicEq, null, tint = c.accent, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Extract audio track", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 15.5.sp)
                    Text("Save as MP3 320k", color = c.secondaryInk, fontSize = 12.5.sp,
                        fontFamily = FontFamily.Monospace)
                }
                Icon(Icons.Filled.ChevronRight, null, tint = c.accent, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.height(16.dp))
            // Figma P05: Primary white "Save to Gallery" + bordered "Share video"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(15.dp))
                        .background(c.ink).clickable { onSaveToGallery(item) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Download, null, tint = c.canvas, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Save to Gallery", color = c.canvas, fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp)
                }
                Row(
                    Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(15.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(15.dp))
                        .clickable { onShare(item) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Share, null, tint = c.ink, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share video", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp)
                }
            }
        } else {
            // Figma D05: Studio tape-deck cover with reels, tape path, VU meter & LED bar
            Box(
                Modifier.fillMaxWidth().aspectRatio(1.05f)
                    .clip(RoundedCornerShape(26.dp)).background(c.surface)
                    .border(1.dp, c.border, RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val accent = c.accent
                val ring = c.subtle
                val border = c.border
                val success = c.success
                val amber = Color(0xFFF59E0B)
                Canvas(Modifier.fillMaxSize().padding(22.dp)) {
                    val w = size.width
                    val h = size.height
                    // Inner bezel
                    drawRoundRect(
                        color = border,
                        cornerRadius = CornerRadius(24f, 24f),
                        style = Stroke(2f),
                    )
                    val r = w * 0.175f
                    val cy = h * 0.43f
                    val leftX = w * 0.30f
                    val rightX = w * 0.70f
                    // Reels
                    listOf(leftX, rightX).forEachIndexed { i, cx ->
                        drawCircle(ring, r, Offset(cx, cy), style = Stroke(8f))
                        if (i == 0) {
                            drawArc(
                                accent.copy(alpha = 0.75f), -90f, 360f * (0.35f + 0.65f * progress),
                                false, topLeft = Offset(cx - r * 0.78f, cy - r * 0.78f),
                                size = Size(r * 1.56f, r * 1.56f), style = Stroke(10f),
                            )
                        }
                        drawCircle(ring, r * 0.34f, Offset(cx, cy), style = Stroke(5f))
                    }
                    // Tape path + rollers
                    val rollerY = h * 0.67f
                    val r1 = Offset(w * 0.41f, rollerY)
                    val r2 = Offset(w * 0.59f, rollerY)
                    drawLine(accent.copy(alpha = 0.7f), Offset(leftX + r * 0.55f, cy + r * 0.8f), r1, strokeWidth = 3f)
                    drawLine(accent.copy(alpha = 0.7f), r1, r2, strokeWidth = 3f)
                    drawLine(accent.copy(alpha = 0.7f), r2, Offset(rightX - r * 0.55f, cy + r * 0.8f), strokeWidth = 3f)
                    drawCircle(ring, 7f, r1)
                    drawCircle(ring, 7f, r2)
                    // Divider line above VU deck
                    drawLine(border, Offset(18f, h * 0.73f), Offset(w - 18f, h * 0.73f), strokeWidth = 2f)
                    // VU meter box (left)
                    val vuLeft = w * 0.08f
                    val vuTop = h * 0.78f
                    val vuW = w * 0.42f
                    val vuH = h * 0.16f
                    drawRoundRect(
                        color = amber.copy(alpha = 0.35f),
                        topLeft = Offset(vuLeft, vuTop),
                        size = Size(vuW, vuH),
                        cornerRadius = CornerRadius(14f, 14f),
                        style = Stroke(2f),
                    )
                    drawArc(
                        amber.copy(alpha = 0.6f), 205f, 95f, false,
                        topLeft = Offset(vuLeft + vuW * 0.12f, vuTop + vuH * 0.35f),
                        size = Size(vuW * 0.76f, vuH * 1.1f), style = Stroke(3f),
                    )
                    drawArc(
                        accent, 300f, 35f, false,
                        topLeft = Offset(vuLeft + vuW * 0.12f, vuTop + vuH * 0.35f),
                        size = Size(vuW * 0.76f, vuH * 1.1f), style = Stroke(3.5f),
                    )
                    val needleX = vuLeft + vuW * (if (playing) 0.66f else 0.32f)
                    drawLine(
                        Color(0xFFFDE68A),
                        Offset(vuLeft + vuW * 0.50f, vuTop + vuH * 0.92f),
                        Offset(needleX, vuTop + vuH * 0.18f),
                        strokeWidth = 3.5f, cap = StrokeCap.Round,
                    )
                    // 5 LED dots + level bar (right)
                    val ledStart = w * 0.61f
                    val ledY = h * 0.82f
                    val ledColors = listOf(success, success, success, amber, accent, ring)
                    ledColors.forEachIndexed { idx, col ->
                        drawCircle(
                            if (playing || idx < 3) col else ring,
                            5.5f, Offset(ledStart + idx * (w * 0.048f), ledY),
                        )
                    }
                    val barTop = h * 0.89f
                    val barW = w * 0.28f
                    drawRoundRect(ring, Offset(ledStart - 4f, barTop), Size(barW, 10f), CornerRadius(5f, 5f))
                    drawRoundRect(
                        accent, Offset(ledStart - 4f, barTop),
                        Size(barW * (if (playing) 0.64f else 0.25f), 10f), CornerRadius(5f, 5f),
                    )
                }
                Text(
                    "SIDE A · ${item.formatLabel.uppercase()}",
                    color = c.mutedInk, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 34.dp, top = 32.dp),
                )
                Box(
                    Modifier.align(Alignment.TopEnd).padding(end = 34.dp, top = 34.dp).size(9.dp)
                        .clip(CircleShape).background(c.accent),
                )
            }

            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = c.ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Text("${item.author} · ${item.platform.label}",
                        color = c.secondaryInk, fontSize = 13.5.sp)
                }
                Spacer(Modifier.width(10.dp))
                Text(item.formatLabel, color = c.secondaryInk, fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(18.dp))

            // Interactive seekable waveform (Figma D05)
            Waveform(
                progress = progress,
                seed = item.id,
                onSeek = { frac ->
                    if (duration > 0) {
                        val target = (frac * duration).toLong()
                        player?.seekTo(target)
                        position = target
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatDuration(position / 1000).ifEmpty { "0:00" },
                    color = c.secondaryInk, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text(formatBytes(item.totalBytes), color = c.mutedInk, fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace)
                Text(formatDuration(duration / 1000).ifEmpty { "0:00" },
                    color = c.secondaryInk, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Repeat, "Repeat",
                    tint = if (repeat) c.accent else c.secondaryInk,
                    modifier = Modifier.size(26.dp).clickable {
                        repeat = !repeat
                        player?.repeatMode =
                            if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    })
                Icon(Icons.Filled.SkipPrevious, "Previous", tint = c.ink,
                    modifier = Modifier.size(34.dp).clickable {
                        val idx = queue.indexOfFirst { it.id == item.id }
                        when {
                            player?.hasPreviousMediaItem() == true ->
                                player.seekToPreviousMediaItem()
                            idx > 0 -> onNext(queue[idx - 1])
                            else -> player?.seekTo(0)
                        }
                    })
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(c.ink)
                        .clickable { togglePlay() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = "Play or pause", tint = c.canvas,
                        modifier = Modifier.size(36.dp),
                    )
                }
                Icon(Icons.Filled.SkipNext, "Next", tint = c.ink,
                    modifier = Modifier.size(34.dp).clickable {
                        val idx = queue.indexOfFirst { it.id == item.id }
                        if (player?.hasNextMediaItem() == true) {
                            player.seekToNextMediaItem()
                        } else {
                            queue.getOrNull(idx + 1)?.let(onNext)
                        }
                    })
                Text(
                    "${speed}x", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.surface)
                        .border(1.dp, c.border, RoundedCornerShape(10.dp))
                        .clickable {
                            speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
                            player?.setPlaybackSpeed(speed)
                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(15.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(15.dp))
                        .clickable { onSaveToGallery(item) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Folder, null, tint = c.ink, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Save to Files", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp)
                }
                Row(
                    Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(15.dp))
                        .background(c.surface).border(1.dp, c.border, RoundedCornerShape(15.dp))
                        .clickable { onShare(item) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Share, null, tint = c.ink, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share audio", color = c.ink, fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }

    if (fullscreen && item.kind == MediaKind.VIDEO) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = true
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }
                    },
                    update = { view ->
                        if (view.player !== player) view.player = player
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier.align(Alignment.TopEnd).padding(16.dp).size(42.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                        .clickable { fullscreen = false },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Close, "Exit fullscreen", tint = Color.White,
                        modifier = Modifier.size(22.dp))
                }
            }
        }
    }

    if (showOptions) {
        FileOptionsSheet(
            item = item,
            onDismiss = { showOptions = false },
            onPlay = { showOptions = false },
            onShare = { showOptions = false; onShare(item) },
            onOpenWith = { showOptions = false; onOpenWith(item) },
            onRename = { name -> onRename(item.id, name) },
            onDelete = { deleteFile ->
                showOptions = false
                player?.pause()
                onDelete(item, deleteFile)
                onBack()
            },
            onToggleFavorite = {
                showOptions = false
                onToggleFavorite(item)
            },
        )
    }
}

@Composable
private fun Waveform(progress: Float, seed: Long, onSeek: (Float) -> Unit) {
    val c = LocalLinkoraColors.current
    val accent = c.accent; val dim = c.subtle; val head = c.ink
    Canvas(
        Modifier.fillMaxWidth().height(56.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    onSeek((offset.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    onSeek((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) {
        val bars = 48
        val gap = size.width / bars
        for (i in 0 until bars) {
            val h = (0.22f + 0.78f * abs(sin((i + seed % 17) * 0.55f))) * size.height
            val x = gap * i + gap / 2
            drawLine(
                color = if (i.toFloat() / bars <= progress) accent else dim,
                start = Offset(x, (size.height - h) / 2),
                end = Offset(x, (size.height + h) / 2),
                strokeWidth = gap * 0.45f,
                cap = StrokeCap.Round,
            )
        }
        // Crisp vertical playhead (Figma D05)
        val playX = (progress * size.width).coerceIn(2f, size.width - 2f)
        drawLine(
            color = head,
            start = Offset(playX, 2f),
            end = Offset(playX, size.height - 2f),
            strokeWidth = 3.5f,
            cap = StrokeCap.Round,
        )
    }
}
