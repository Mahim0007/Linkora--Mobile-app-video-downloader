package app.linkora.ui

import android.net.Uri
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
            item, queue, onBack, onShare, onOpenWith,
            onRename, onDelete, onToggleFavorite, onNext,
        )
    } else {
        VideoPlayerHost(
            item, queue, onBack, onShare, onOpenWith,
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
        item, queue, controller, onBack, onShare, onOpenWith,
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
        item, queue, player, onBack, onShare, onOpenWith,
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

    Column(
        Modifier.fillMaxSize().background(c.canvas).padding(horizontal = 20.dp),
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
                    if (item.kind == MediaKind.AUDIO) "Extracted audio · plays in background"
                    else "${item.formatLabel} · Saved locally",
                    color = c.secondaryInk, fontSize = 12.sp,
                )
            }
            Icon(Icons.Filled.MoreVert, "More", tint = c.ink,
                modifier = Modifier.size(26.dp).clickable { showOptions = true })
        }
        Spacer(Modifier.height(20.dp))

        if (item.kind == MediaKind.VIDEO) {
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
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(20.dp)).background(Color.Black),
            )
        } else {
            // Studio tape-deck style cover
            Box(
                Modifier.fillMaxWidth().aspectRatio(1.15f)
                    .clip(RoundedCornerShape(26.dp)).background(c.surface),
                contentAlignment = Alignment.Center,
            ) {
                val accent = c.accent; val ring = c.subtle
                Canvas(Modifier.fillMaxSize().padding(36.dp)) {
                    val r = size.minDimension / 4.4f
                    val cy = size.height / 2
                    listOf(size.width * 0.28f, size.width * 0.72f).forEachIndexed { i, cx ->
                        drawCircle(ring, r, Offset(cx, cy),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(10f))
                        if (i == 0) drawArc(accent, -90f, 250f, false,
                            topLeft = Offset(cx - r, cy - r),
                            size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(10f))
                        drawCircle(ring, r * 0.34f, Offset(cx, cy),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(6f))
                    }
                }
                Text(
                    "SIDE A · ${item.formatLabel.uppercase()}",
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
            Text("${item.author} · ${item.platform.label}",
                color = c.secondaryInk, fontSize = 13.5.sp)
            Text(item.formatLabel, color = c.secondaryInk, fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(c.raised)
                    .padding(horizontal = 10.dp, vertical = 4.dp))
        }
        Spacer(Modifier.height(18.dp))

        if (item.kind == MediaKind.AUDIO) {
            Waveform(
                progress = if (duration > 0) position.toFloat() / duration else 0f,
                seed = item.id,
            )
            Spacer(Modifier.height(6.dp))
        }
        Slider(
            value = (if (duration > 0) position.toFloat() / duration else 0f).coerceIn(0f, 1f),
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
                color = c.secondaryInk, fontSize = 12.5.sp)
            Text(formatBytes(item.totalBytes), color = c.mutedInk, fontSize = 12.sp)
            Text(formatDuration(duration / 1000).ifEmpty { "0:00" },
                color = c.secondaryInk, fontSize = 12.5.sp)
        }
        Spacer(Modifier.height(14.dp))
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
                        item.kind == MediaKind.AUDIO &&
                            player?.hasPreviousMediaItem() == true ->
                            player?.seekToPreviousMediaItem()
                        idx > 0 -> onNext(queue[idx - 1])
                        else -> player?.seekTo(0)
                    }
                })
            Box(
                Modifier.size(76.dp).clip(CircleShape).background(c.ink)
                    .clickable {
                        if (playing) {
                            player?.pause()
                        } else {
                            if (player?.playbackState == Player.STATE_ENDED) {
                                player.seekTo(0)
                            }
                            player?.play()
                        }
                    },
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
                    if (item.kind == MediaKind.AUDIO &&
                        player?.hasNextMediaItem() == true
                    ) {
                        player?.seekToNextMediaItem()
                    } else {
                        queue.getOrNull(idx + 1)?.let(onNext)
                    }
                })
            Text(
                "${speed}x", color = c.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.raised)
                    .clickable {
                        speed = when (speed) { 1f -> 1.25f; 1.25f -> 1.5f; 1.5f -> 2f; else -> 1f }
                        player?.setPlaybackSpeed(speed)
                    }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.raised).clickable { onShare(item) },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Share, null, tint = c.ink, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share", color = c.ink, fontWeight = FontWeight.Bold)
                }
            }
            Box(
                Modifier.weight(1f).height(54.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.raised).clickable { onOpenWith(item) },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.OpenInNew, null, tint = c.ink,
                        modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open with", color = c.ink, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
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
private fun Waveform(progress: Float, seed: Long) {
    val c = LocalLinkoraColors.current
    val accent = c.accent; val dim = c.subtle
    Canvas(Modifier.fillMaxWidth().height(56.dp)) {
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
