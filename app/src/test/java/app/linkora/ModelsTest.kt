package app.linkora

import app.linkora.data.DownloadItem
import app.linkora.data.DownloadState
import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.formatBytes
import app.linkora.data.formatDuration
import org.junit.Assert.assertEquals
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
        assertEquals(Platform.UNKNOWN, Platform.fromUrl("https://example.com/video"))
        assertEquals(Platform.UNKNOWN, Platform.fromUrl(""))
        // Case-insensitive
        assertEquals(Platform.YOUTUBE, Platform.fromUrl("HTTPS://WWW.YOUTUBE.COM/watch?v=x"))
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
}
