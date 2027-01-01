package app.linkora

import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.FormatOption
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.formatBytes
import app.linkora.data.formatDuration
import app.linkora.data.pickPreferredFormat
import app.linkora.data.youtubeThumbnailUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** JVM unit tests for pure logic — run in CI via :app:testDebugUnitTest. */
class ModelsTest {

    @Test
    fun platformDetection() {
        assertEquals(Platform.YOUTUBE, Platform.fromUrl("https://www.youtube.com/watch?v=x"))
        assertEquals(Platform.YOUTUBE, Platform.fromUrl("https://youtu.be/x"))
        assertEquals(Platform.INSTAGRAM, Platform.fromUrl("https://www.instagram.com/reel/x/"))
        assertEquals(Platform.FACEBOOK, Platform.fromUrl("https://www.facebook.com/watch/?v=1"))
        assertEquals(Platform.FACEBOOK, Platform.fromUrl("https://fb.watch/x/"))
        assertEquals(Platform.X, Platform.fromUrl("https://x.com/user/status/1"))
        assertEquals(Platform.X, Platform.fromUrl("https://twitter.com/user/status/1"))
        assertEquals(Platform.REDDIT, Platform.fromUrl("https://www.reddit.com/r/videos/1"))
        assertEquals(Platform.REDDIT, Platform.fromUrl("https://redd.it/x"))
        assertEquals(Platform.TIKTOK, Platform.fromUrl("https://www.tiktok.com/@user/video/7679483952507276558"))
        assertEquals(Platform.TIKTOK, Platform.fromUrl("https://vt.tiktok.com/ZSabc123/"))
        assertEquals(Platform.TIKTOK, Platform.fromUrl("https://vm.tiktok.com/ZMabc123/"))
        assertEquals(Platform.TIKTOK, Platform.fromUrl("https://m.tiktok.com/v/7679483952507276558.html"))
        assertEquals(Platform.UNKNOWN, Platform.fromUrl("https://example.com/video"))
        assertEquals(Platform.UNKNOWN, Platform.fromUrl(""))
        // Case-insensitive
        assertEquals(Platform.YOUTUBE, Platform.fromUrl("HTTPS://WWW.YOUTUBE.COM/watch?v=x"))
    }

    @Test
    fun supportedPlatformsIncludeTikTok() {
        assertEquals(6, Platform.supported.size)
        assert(Platform.TIKTOK in Platform.supported)
    }

    @Test
    fun formatBytesValues() {
        assertEquals("—", formatBytes(0))
        assertEquals("—", formatBytes(-5))
        assertEquals("0.5 MB", formatBytes(500_000))
        assertEquals("9.5 MB", formatBytes(9_500_000))
        assertEquals("142 MB", formatBytes(142_000_000))
        assertEquals("1.50 GB", formatBytes(1_500_000_000))
    }

    @Test
    fun formatDurationValues() {
        assertEquals("", formatDuration(0))
        assertEquals("", formatDuration(-1))
        assertEquals("0:45", formatDuration(45))
        assertEquals("3:05", formatDuration(185))
        assertEquals("1:02:03", formatDuration(3723))
    }

    @Test
    fun youtubeThumbnailDerivedFromLink() {
        val expected = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        assertEquals(expected, youtubeThumbnailUrl("https://youtu.be/dQw4w9WgXcQ?si=x"))
        assertEquals(expected, youtubeThumbnailUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=4"))
        assertEquals(expected, youtubeThumbnailUrl("https://m.youtube.com/watch?app=desktop&v=dQw4w9WgXcQ"))
        assertEquals(expected, youtubeThumbnailUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals(expected, youtubeThumbnailUrl("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(expected, youtubeThumbnailUrl("https://www.youtube.com/live/dQw4w9WgXcQ"))
        assertEquals(expected, youtubeThumbnailUrl("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertNull(youtubeThumbnailUrl("https://www.instagram.com/reel/abc/"))
        assertNull(youtubeThumbnailUrl("https://www.youtube.com/@somechannel"))
        assertNull(youtubeThumbnailUrl(""))
    }

    @Test
    fun downloadProgressClamped() {
        fun item(total: Long, done: Long) = DownloadItem(
            id = 1, url = "u", title = "t", author = "a",
            platform = Platform.YOUTUBE, kind = MediaKind.VIDEO,
            formatLabel = "1080p", ext = "mp4", thumbnailUrl = null,
            totalBytes = total, downloadedBytes = done,
            state = DownloadState.DOWNLOADING, filePath = null, createdAt = 0,
        )
        assertEquals(0f, item(0, 0).progress)
        assertEquals(0.5f, item(100, 50).progress)
        assertEquals(1f, item(100, 150).progress) // never above 100%
    }

    @Test
    fun preferredFormatHonorsSettingsAndFallsBack() {
        // formatIds/details exactly as the on-device engine produces them
        // (mp3-<kbps> / m4a, "<height>p · <fps>fps").
        val formats = listOf(
            FormatOption("v2160", MediaKind.VIDEO, "4K Ultra HD", "2160p · 60fps", 300, "mp4"),
            FormatOption("v1080", MediaKind.VIDEO, "Full HD", "1080p · 60fps", 140, "mp4", true),
            FormatOption("v720", MediaKind.VIDEO, "HD", "720p · 30fps", 70, "mp4"),
            FormatOption("mp3-320", MediaKind.AUDIO, "MP3 · 320 kbps", "320 kbps", 12, "mp3", true),
            FormatOption("mp3-128", MediaKind.AUDIO, "MP3 · 128 kbps", "128 kbps", 5, "mp3"),
            FormatOption("m4a", MediaKind.AUDIO, "M4A · Original", "Original audio", 9, "m4a"),
        )
        assertEquals("v720", pickPreferredFormat(formats, MediaKind.VIDEO, "720p MP4", "MP3 320k")?.formatId)
        assertEquals("v2160", pickPreferredFormat(formats, MediaKind.VIDEO, "4K MP4", "MP3 320k")?.formatId)
        // Missing 1440p falls to the closest quality at/below it (1080p),
        // never a silent jump up to 2160p.
        assertEquals("v1080", pickPreferredFormat(formats, MediaKind.VIDEO, "1440p MP4", "MP3 320k")?.formatId)
        // Nothing at/below 360p exists, so the lowest available (720p) wins.
        assertEquals("v720", pickPreferredFormat(formats, MediaKind.VIDEO, "360p MP4", "MP3 320k")?.formatId)
        assertEquals("mp3-128", pickPreferredFormat(formats, MediaKind.AUDIO, "1080p MP4", "MP3 128k")?.formatId)
        assertEquals("m4a", pickPreferredFormat(formats, MediaKind.AUDIO, "1080p MP4", "M4A Original")?.formatId)
        assertNull(pickPreferredFormat(emptyList(), MediaKind.VIDEO, "1080p MP4", "MP3 320k"))
    }
}
