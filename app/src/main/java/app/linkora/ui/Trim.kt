package app.linkora.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkora.data.Db
import app.linkora.data.DownloadItem
import app.linkora.data.MediaKind
import app.linkora.engine.TrimMode
import app.linkora.engine.Trimmer
import app.linkora.engine.clampRange
import app.linkora.engine.isTrimRangeUsable
import app.linkora.engine.trimClock
import app.linkora.theme.LocalLinkoraColors
import app.linkora.theme.MonoFont
import app.linkora.theme.TabularMonoFeatures
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Trim / Ringtone Cutter sheet.
 *
 * Reads the file duration, lets the user drag a start/end selection on a
 * waveform, then cuts with the bundled FFmpeg engine:
 *  - "Save clip" -> new Library row (MP3 320k or stream-copied video)
 *  - "Save as ringtone" -> audio-only MP3 in the system Ringtones folder
 *
 * Additive: the existing Player and Library only pass an `onTrim` callback;
 * all editing/execution state lives here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimSheet(
    item: DownloadItem,
    db: Db,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    val c = LocalLinkoraColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val jobKey = remember(item.id) { Trimmer.newJobKey() }

    var durationSec by remember(item.id) { mutableStateOf<Int?>(null) }
    var loadError by remember(item.id) { mutableStateOf<String?>(null) }
    var startSec by remember(item.id) { mutableIntStateOf(0) }
    var endSec by remember(item.id) { mutableIntStateOf(30) }
    var running by remember(item.id) { mutableStateOf(false) }
    var phase by remember(item.id) { mutableStateOf("Preparing file…") }
    var progress by remember(item.id) { mutableStateOf<Float?>(null) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(item.id) {
        val millis = withContext(Dispatchers.IO) {
            Trimmer.durationMs(context, item)
        }
        if (millis < 1_000L) {
            loadError = "Couldn't read this file's duration."
            return@LaunchedEffect
        }
        val seconds = (millis / 1000L).toInt()
        val range = clampRange(0, minOf(30, seconds), seconds)
        durationSec = seconds
        startSec = (range.startMs / 1000L).toInt()
        endSec = (range.endMs / 1000L).toInt()
    }
    // Leaving the sheet mid-run (back, swipe, tab switch) must always kill
    // FFmpeg so no temp file or half-published item is left behind. Only a
    // run that is still in flight is cancelled; a finished or never
    // started run needs no cancel.
    val runningNow by rememberUpdatedState(running)
    DisposableEffect(item.id) {
        onDispose { if (runningNow) Trimmer.cancel(jobKey) }
    }

    fun applyRange(nextStart: Int, nextEnd: Int) {
        val duration = durationSec ?: return
        val range = clampRange(nextStart, nextEnd, duration)
        startSec = (range.startMs / 1000L).toInt()
        endSec = (range.endMs / 1000L).toInt()
    }

    fun begin(mode: TrimMode) {
        val duration = durationSec ?: return
        if (running) return
        val range = clampRange(startSec, endSec, duration)
        if (!isTrimRangeUsable(range)) {
            error = "Choose a range of at least 1 second."
            return
        }
        running = true
        error = null
        progress = null
        phase = "Preparing file…"
        val usedStart = (range.startMs / 1000L).toInt()
        val usedEnd = (range.endMs / 1000L).toInt()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                Trimmer.execute(
                    context = context,
                    db = db,
                    jobKey = jobKey,
                    item = item,
                    startSec = usedStart,
                    endSec = usedEnd,
                    mode = mode,
                    onPhase = { value -> mainHandler.post { phase = value } },
                    onProgress = { value -> mainHandler.post { progress = value } },
                )
            }
            running = false
            progress = null
            when (result) {
                is Trimmer.TrimResult.Clip -> onSaved(
                    "Clip saved · ${figmaBytes(result.sizeBytes)} · in Library",
                )
                is Trimmer.TrimResult.Ringtone -> onSaved(
                    when {
                        result.inRingtonesFolder ->
                            "Ringtone saved. Set it in Settings → Sound → Phone ringtone."
                        result.privateFallback ->
                            "Ringtones folder unavailable — saved inside the app."
                        else -> "Ringtone saved to Download/Linkora."
                    },
                )
                is Trimmer.TrimResult.Failed -> error = result.message
                Trimmer.TrimResult.Cancelled -> Unit
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (running) Trimmer.cancel(jobKey)
            onDismiss()
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(13.dp))
                        .background(c.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.ContentCut, null, tint = c.accent,
                        modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Trim & ringtone", color = c.ink,
                        fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(item.title, color = c.secondaryInk, fontSize = 12.5.sp,
                        maxLines = 1)
                }
                Icon(Icons.Filled.Close, "Close", tint = c.secondaryInk,
                    modifier = Modifier.size(24.dp).clickable {
                        if (running) Trimmer.cancel(jobKey)
                        onDismiss()
                    })
            }
            Spacer(Modifier.height(18.dp))

            when {
                loadError != null -> TrimErrorCard(
                    message = loadError!!,
                    primaryLabel = null,
                    onPrimary = {},
                    onClose = { onDismiss() },
                )
                durationSec == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Reading this file…", color = c.secondaryInk, fontSize = 13.5.sp)
                }
                else -> {
                    val duration = durationSec!!
                    val lengthSec = endSec - startSec
                    TrimWaveform(
                        durationSec = duration,
                        startSec = startSec,
                        endSec = endSec,
                        seed = item.id,
                        onRangeChange = { s, e -> applyRange(s, e) },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrimTimeChip("Start", trimClock(startSec)) { delta ->
                            applyRange(startSec + delta, endSec)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Clip", color = c.mutedInk, fontSize = 11.sp,
                                fontWeight = FontWeight.Bold)
                            Text(
                                trimClock(lengthSec),
                                color = c.accent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                fontFamily = MonoFont,
                                style = TextStyle(
                                    fontFeatureSettings = TabularMonoFeatures,
                                ),
                            )
                        }
                        TrimTimeChip("End", trimClock(endSec)) { delta ->
                            applyRange(startSec, endSec + delta)
                        }
                    }
                    Spacer(Modifier.height(14.dp))

                    if (running) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(phase, color = c.ink, fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f))
                            progress?.let {
                                Text(
                                    "${(it.coerceIn(0f, 1f) * 100).toInt()}%",
                                    color = c.secondaryInk, fontSize = 12.5.sp,
                                    fontFamily = MonoFont,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        AnimatedDownloadBar(
                            progress = progress ?: 0f,
                            active = true,
                            indeterminate = progress == null,
                        )
                        Spacer(Modifier.height(10.dp))
                        TextButton(onClick = { Trimmer.cancel(jobKey) }) {
                            Text("Cancel", color = c.accent,
                                fontWeight = FontWeight.Bold)
                        }
                    } else {
                        error?.let { message ->
                            Spacer(Modifier.height(4.dp))
                            Text(message, color = c.accent, fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15, 30, 45).forEach { preset ->
                                val selected = lengthSec == preset ||
                                    (preset == 45 && lengthSec > 45)
                                Box(
                                    Modifier.clip(RoundedCornerShape(999.dp))
                                        .background(if (selected) c.accentSoft else c.raised)
                                        .border(
                                            1.dp,
                                            if (selected) c.accent.copy(alpha = 0.5f)
                                            else c.border,
                                            RoundedCornerShape(999.dp),
                                        )
                                        .clickable {
                                            applyRange(
                                                startSec,
                                                minOf(startSec + preset, duration),
                                            )
                                        }
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                ) {
                                    Text("${preset}s", color = if (selected) c.accent
                                        else c.secondaryInk,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (item.kind == MediaKind.AUDIO) {
                                "MP3 320 kbps · exact cut"
                            } else {
                                "Video cut snaps to the nearest keyframe; " +
                                    "ringtones and audio clips are exact."
                            },
                            color = c.mutedInk, fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton(
                            text = if (item.kind == MediaKind.AUDIO) {
                                "Save clip · MP3 320k"
                            } else {
                                "Save video clip"
                            },
                            enabled = lengthSec >= 1,
                            onClick = { begin(TrimMode.CLIP) },
                        )
                        Spacer(Modifier.height(10.dp))
                        TrimRingtoneButton(enabled = lengthSec >= 1) {
                            begin(TrimMode.RINGTONE)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Waveform strip with two drag handles. The bars are a deterministic
 * seeded pattern (same lightweight approach as the Player waveform) so no
 * audio decoding is needed to show a pleasant, stable shape.
 */
@Composable
private fun TrimWaveform(
    durationSec: Int,
    startSec: Int,
    endSec: Int,
    seed: Long,
    onRangeChange: (Int, Int) -> Unit,
) {
    val c = LocalLinkoraColors.current
    val haptic = LocalHapticFeedback.current
    val durationNow by rememberUpdatedState(durationSec)
    val startNow by rememberUpdatedState(startSec)
    val endNow by rememberUpdatedState(endSec)
    val onRangeNow by rememberUpdatedState(onRangeChange)
    var activeHandle by remember { mutableStateOf(0) }

    val startFrac = if (durationSec > 0) startSec.toFloat() / durationSec else 0f
    val endFrac = if (durationSec > 0) endSec.toFloat() / durationSec else 1f

    Box(
        Modifier.fillMaxWidth().height(96.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.raised)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        val duration = durationNow
                        if (duration <= 0) {
                            activeHandle = 0
                        } else {
                            val startX = startNow.toFloat() / duration * width
                            val endX = endNow.toFloat() / duration * width
                            activeHandle =
                                if (abs(offset.x - startX) <= abs(offset.x - endX)) 1
                                else 2
                        }
                    },
                    onDragEnd = { activeHandle = 0 },
                    onDragCancel = { activeHandle = 0 },
                    onDrag = { change, amount ->
                        change.consume()
                        val duration = durationNow
                        if (duration > 0 && activeHandle != 0) {
                            val width = size.width.toFloat().coerceAtLeast(1f)
                            val delta = (amount.x / width * duration).roundToInt()
                            if (delta != 0) {
                                if (activeHandle == 1) {
                                    val next = (startNow + delta)
                                        .coerceIn(0, (endNow - 1).coerceAtLeast(0))
                                    if (next != startNow) {
                                        onRangeNow(next, endNow)
                                        haptic.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove)
                                    }
                                } else {
                                    val next = (endNow + delta)
                                        .coerceIn(startNow + 1, duration)
                                    if (next != endNow) {
                                        onRangeNow(startNow, next)
                                        haptic.performHapticFeedback(
                                            HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                        }
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val bars = 56
            val gap = 2.dp.toPx()
            val barWidth = ((size.width - gap * (bars - 1)) / bars)
                .coerceAtLeast(1f)
            val selectionStart = startFrac * size.width
            val selectionEnd = endFrac * size.width
            for (i in 0 until bars) {
                val centerX = i * (barWidth + gap) + barWidth / 2f
                val wave = (sin(seed.toDouble() * 0.37 + i * 1.7) * 0.5 + 0.5)
                    .toFloat()
                val barHeight = size.height * (0.16f + 0.80f * wave)
                val inside = centerX >= selectionStart && centerX <= selectionEnd
                drawRoundRect(
                    color = if (inside) c.accent
                    else c.mutedInk.copy(alpha = 0.30f),
                    topLeft = Offset(i * (barWidth + gap),
                        (size.height - barHeight) / 2f),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
            listOf(selectionStart, selectionEnd).forEach { x ->
                val handle = x.coerceIn(0f, size.width)
                drawRoundRect(
                    color = c.ink,
                    topLeft = Offset(handle - 1.5.dp.toPx(), 0f),
                    size = Size(3.dp.toPx(), size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
    }
}

@Composable
private fun TrimTimeChip(
    label: String,
    value: String,
    onDelta: (Int) -> Unit,
) {
    val c = LocalLinkoraColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = c.mutedInk, fontSize = 11.sp,
            fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrimStepButton("−") { onDelta(-1) }
            Text(
                value, color = c.ink, fontSize = 14.sp,
                fontWeight = FontWeight.Bold, fontFamily = MonoFont,
                style = TextStyle(fontFeatureSettings = TabularMonoFeatures),
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            TrimStepButton("+") { onDelta(1) }
        }
    }
}

@Composable
private fun TrimStepButton(text: String, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
            .background(c.raised).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = c.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
}

@Composable
private fun TrimRingtoneButton(enabled: Boolean, onClick: () -> Unit) {
    val c = LocalLinkoraColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.raised)
            .border(1.dp, c.border, RoundedCornerShape(18.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                .background(c.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.MusicNote, null,
                tint = if (enabled) c.accent else c.mutedInk,
                modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Save as ringtone",
                color = if (enabled) c.ink else c.mutedInk,
                fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("Audio only · MP3 320k · goes to Ringtones",
                color = c.secondaryInk, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun TrimErrorCard(
    message: String,
    primaryLabel: String?,
    onPrimary: () -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalLinkoraColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(c.accentSoft)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Text(message, color = c.ink, fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row {
            if (primaryLabel != null) {
                TextButton(onClick = onPrimary) {
                    Text(primaryLabel, color = c.accent,
                        fontWeight = FontWeight.Bold)
                }
            }
            TextButton(onClick = onClose) {
                Text("Close", color = c.ink, fontWeight = FontWeight.Bold)
            }
        }
    }
}
