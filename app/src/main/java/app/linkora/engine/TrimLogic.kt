package app.linkora.engine

import app.linkora.data.MediaKind
import java.util.Locale

/**
 * Which output the user asked for: a normal clip or a system ringtone.
 * Ringtone output is always audio-only MP3; a clip keeps the source kind
 * (audio source -> MP3, video source -> stream-copied video).
 */
enum class TrimMode { CLIP, RINGTONE }

/** Trim window in milliseconds, guaranteed to satisfy start < end. */
data class TrimRange(val startMs: Long, val endMs: Long)

/**
 * Pure trim logic (no Android imports) so it can be unit-tested on the JVM.
 * All FFmpeg argument building and progress parsing lives here; [Trimmer]
 * only performs I/O around it.
 */

private const val MIN_CLIP_MS = 1_000L

/**
 * Clamp a user selection to the file duration. Guarantees
 * `0 <= start < end <= duration` and at least one second of content.
 * Returns `TrimRange(0, 0)` when the file is shorter than one second.
 */
fun clampRange(startSec: Int, endSec: Int, durationSec: Int): TrimRange {
    if (durationSec < 1) return TrimRange(0L, 0L)
    var start = startSec.coerceIn(0, durationSec - 1)
    var end = endSec.coerceIn(0, durationSec)
    if (end <= start) end = (start + 1).coerceAtMost(durationSec)
    if (end <= start) start = (end - 1).coerceAtLeast(0)
    return TrimRange(start.toLong() * 1000L, end.toLong() * 1000L)
}

/** Valid when a real clip can be produced. */
fun isTrimRangeUsable(range: TrimRange): Boolean =
    range.endMs - range.startMs >= MIN_CLIP_MS

private fun seconds(value: Double): String =
    String.format(Locale.US, "%.3f", value)

/**
 * FFmpeg argument list (without the binary path) for one trim run.
 *
 * Audio / ringtone: re-encode to MP3 320 kbps with `-ss` before `-i`, so the
 * cut is sample-accurate and the input is only read from the seek point.
 * Video clip: stream copy (`-c copy`) — instant on low-RAM phones; the start
 * snaps to the nearest keyframe, which the UI states explicitly.
 */
fun ffmpegArgs(
    srcPath: String,
    outPath: String,
    startMs: Long,
    endMs: Long,
    kind: MediaKind,
    mode: TrimMode,
    title: String,
): List<String> {
    val start = seconds(startMs.coerceAtLeast(0L) / 1000.0)
    val length = seconds((endMs - startMs).coerceAtLeast(0L) / 1000.0)
    val head = listOf(
        "-y", "-hide_banner", "-loglevel", "error", "-nostats",
        "-progress", "pipe:1",
        "-ss", start,
        "-i", srcPath,
        "-t", length,
    )
    val audioOut = mode == TrimMode.RINGTONE || kind == MediaKind.AUDIO
    return if (audioOut) {
        head + listOf(
            "-vn",
            "-map", "0:a:0",
            "-c:a", "libmp3lame",
            "-b:a", "320k",
            "-ar", "44100",
            "-ac", "2",
            "-id3v2_version", "3",
            "-metadata", "title=$title",
            outPath,
        )
    } else {
        val copyOptions = mutableListOf(
            "-map", "0:v:0",
            "-map", "0:a:0?",
            "-c", "copy",
            "-avoid_negative_ts", "make_zero",
        )
        // movflags only exists for the MP4/MOV muxer; passing it to
        // Matroska/WebM would fail the run.
        if (outPath.endsWith(".mp4", ignoreCase = true)) {
            copyOptions += listOf("-movflags", "+faststart")
        }
        head + copyOptions + outPath
    }
}

/** Output container for a video clip, following the source container. */
fun videoOutputExt(sourceExt: String): String = when (sourceExt.lowercase()) {
    "mp4", "m4v", "mov", "3gp" -> "mp4"
    "mkv" -> "mkv"
    "webm" -> "webm"
    else -> "mp4"
}

/**
 * Parse one `-progress pipe:1` line into elapsed output seconds.
 * Handles `out_time_us=` (microseconds), `out_time_ms=` (ffmpeg's
 * historically misnamed microsecond value) and `out_time=HH:MM:SS.ffffff`.
 * Returns null for every other line.
 */
fun parseProgressSeconds(line: String): Double? {
    val trimmed = line.trim()
    if (trimmed.startsWith("out_time_us=") || trimmed.startsWith("out_time_ms=")) {
        val raw = trimmed.substringAfter('=').trim().toLongOrNull() ?: return null
        return raw / 1_000_000.0
    }
    if (trimmed.startsWith("out_time=")) {
        val value = trimmed.substringAfter('=').trim()
        if (value == "N/A" || value.isEmpty()) return null
        val parts = value.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val s = parts[2].toDoubleOrNull() ?: return null
        return h * 3600.0 + m * 60.0 + s
    }
    return null
}

/** `mm:ss` (or `h:mm:ss` past an hour) for the trim sheet. */
fun trimClock(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.US, h, m, s)
    else "%02d:%02d".format(Locale.US, m, s)
}

/** Filesystem-safe base name that keeps Bangla and other Unicode titles. */
fun safeTrimBase(title: String): String =
    title.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(60)
        .ifBlank { "Linkora" }

fun clipFileName(title: String, startSec: Int, ext: String): String =
    "${safeTrimBase(title)} (clip ${startSec.coerceAtLeast(0)}s).${ext.lowercase()}"

fun ringtoneFileName(title: String): String =
    "${safeTrimBase(title)} ringtone.mp3"
