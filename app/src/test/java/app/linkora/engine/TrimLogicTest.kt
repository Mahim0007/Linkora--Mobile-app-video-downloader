package app.linkora.engine

import app.linkora.data.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimLogicTest {

    // ---- clampRange ----

    @Test
    fun clampRangeNormalSelection() {
        val r = clampRange(10, 40, 120)
        assertEquals(10_000L, r.startMs)
        assertEquals(40_000L, r.endMs)
        assertTrue(isTrimRangeUsable(r))
    }

    @Test
    fun clampRangeNegativeStart() {
        val r = clampRange(-5, 20, 120)
        assertEquals(0L, r.startMs)
        assertEquals(20_000L, r.endMs)
    }

    @Test
    fun clampRangeEndPastDuration() {
        val r = clampRange(100, 5000, 120)
        assertEquals(100_000L, r.startMs)
        assertEquals(120_000L, r.endMs)
    }

    @Test
    fun clampRangeEndAtOrBeforeStart() {
        val r = clampRange(60, 60, 120)
        assertEquals(60_000L, r.startMs)
        assertEquals(61_000L, r.endMs)
        assertTrue(isTrimRangeUsable(r))
    }

    @Test
    fun clampRangeTooShortFile() {
        val r = clampRange(0, 10, 0)
        assertEquals(0L, r.startMs)
        assertEquals(0L, r.endMs)
        assertFalse(isTrimRangeUsable(r))
    }

    @Test
    fun clampRangeOneSecondFile() {
        val r = clampRange(0, 1, 1)
        assertEquals(0L, r.startMs)
        assertEquals(1_000L, r.endMs)
        assertTrue(isTrimRangeUsable(r))
    }

    // ---- ffmpegArgs ----

    @Test
    fun audioClipArgsUseMp3EncodeAndSeekBeforeInput() {
        val args = ffmpegArgs(
            srcPath = "/cache/in.mp3", outPath = "/cache/out.mp3",
            startMs = 12_000L, endMs = 42_000L,
            kind = MediaKind.AUDIO, mode = TrimMode.CLIP, title = "Song",
        )
        assertTrue(args.contains("-vn"))
        assertTrue(args.contains("libmp3lame"))
        assertTrue(args.contains("320k"))
        assertEquals("/cache/out.mp3", args.last())
        // -ss must come before -i so ffmpeg seeks instead of decoding.
        assertTrue(args.indexOf("-ss") < args.indexOf("-i"))
        assertEquals("12.000", args[args.indexOf("-ss") + 1])
        assertEquals("30.000", args[args.indexOf("-t") + 1])
        assertTrue(args.contains("-progress"))
        assertTrue(args.contains("pipe:1"))
        assertFalse(args.contains("-c"))
    }

    @Test
    fun ringtoneFromVideoExtractsAudioOnly() {
        val args = ffmpegArgs(
            srcPath = "/cache/in.mp4", outPath = "/cache/out.mp3",
            startMs = 0L, endMs = 25_000L,
            kind = MediaKind.VIDEO, mode = TrimMode.RINGTONE, title = "Reel",
        )
        assertTrue(args.contains("-vn"))
        assertTrue(args.contains("libmp3lame"))
        assertFalse(args.contains("libx264"))
        assertEquals("title=Reel", args[args.indexOf("-metadata") + 1])
    }

    @Test
    fun videoClipStreamCopies() {
        val args = ffmpegArgs(
            srcPath = "/cache/in.mp4", outPath = "/cache/out.mp4",
            startMs = 5_000L, endMs = 15_000L,
            kind = MediaKind.VIDEO, mode = TrimMode.CLIP, title = "Clip",
        )
        assertTrue(args.contains("-c"))
        assertEquals("copy", args[args.indexOf("-c") + 1])
        assertTrue(args.contains("0:v:0"))
        assertTrue(args.contains("0:a:0?"))
        assertFalse(args.contains("libmp3lame"))
        assertEquals("10.000", args[args.indexOf("-t") + 1])
    }

    // ---- videoOutputExt ----

    @Test
    fun videoOutputExtFollowsSourceContainer() {
        assertEquals("mp4", videoOutputExt("mp4"))
        assertEquals("mp4", videoOutputExt("MOV"))
        assertEquals("mkv", videoOutputExt("mkv"))
        assertEquals("webm", videoOutputExt("webm"))
        assertEquals("mp4", videoOutputExt("avi"))
    }

    // ---- parseProgressSeconds ----

    @Test
    fun parseProgressMicroseconds() {
        assertEquals(1.5, parseProgressSeconds("out_time_us=1500000")!!, 0.0001)
        assertEquals(1.5, parseProgressSeconds("out_time_ms=1500000")!!, 0.0001)
    }

    @Test
    fun parseProgressOutTime() {
        assertEquals(3725.5, parseProgressSeconds("out_time=01:02:05.500000")!!, 0.0001)
    }

    @Test
    fun parseProgressIgnoresOtherLines() {
        assertNull(parseProgressSeconds("progress=continue"))
        assertNull(parseProgressSeconds("out_time=N/A"))
        assertNull(parseProgressSeconds("frame=42"))
        assertNull(parseProgressSeconds(""))
    }

    // ---- names ----

    @Test
    fun safeBaseKeepsBanglaAndStripsIllegalChars() {
        assertEquals("গান_test", safeTrimBase("গান/test"))
    }

    @Test
    fun safeBaseFallsBackWhenEmpty() {
        assertEquals("Linkora", safeTrimBase(""))
        assertEquals("Linkora", safeTrimBase("   "))
    }

    @Test
    fun fileNameHelpers() {
        assertEquals("Song (clip 12s).mp3", clipFileName("Song", 12, "mp3"))
        assertEquals("Song ringtone.mp3", ringtoneFileName("Song"))
    }

    // ---- clock ----

    @Test
    fun trimClockFormats() {
        assertEquals("00:00", trimClock(0))
        assertEquals("00:42", trimClock(42))
        assertEquals("12:05", trimClock(725))
        assertEquals("1:00:00", trimClock(3600))
    }
}
