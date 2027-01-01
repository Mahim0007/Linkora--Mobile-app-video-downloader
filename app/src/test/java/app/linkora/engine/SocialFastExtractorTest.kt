package app.linkora.engine

import app.linkora.data.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialFastExtractorTest {

    @Test
    fun parsesFacebookNativeHdAndSdUrlsFromHtmlJson() {
        val html = """
            <html><head>
              <meta property="og:title" content="Dhaka Sunset Reel" />
              <meta property="og:image" content="https://scontent.xx.fbcdn.net/thumb.jpg" />
            </head><body>
              <script>{"browser_native_hd_url":"https:\/\/video.xx.fbcdn.net\/hd.mp4?efg=1\u0026oe=2","browser_native_sd_url":"https:\/\/video.xx.fbcdn.net\/sd.mp4?efg=1\u0026oe=2"}</script>
            </body></html>
        """.trimIndent()

        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.facebook.com/reel/123456",
            Platform.FACEBOOK,
            html,
        )

        assertEquals("Dhaka Sunset Reel", plan.media.title)
        assertEquals(2, plan.tracks.size)
        assertEquals("https://video.xx.fbcdn.net/hd.mp4?efg=1&oe=2", plan.tracks[0].url)
        assertEquals("https://video.xx.fbcdn.net/sd.mp4?efg=1&oe=2", plan.tracks[1].url)
        assertTrue(plan.media.formats.any { it.formatId == "fb-720p" })
        assertTrue(plan.media.formats.any { it.formatId == "fb-480p" })
    }

    @Test
    fun parsesInstagramJsonVideoUrl() {
        val html = """
            <html><head><meta property="og:title" content="IG Clip" /></head>
            <body><script>{"video_url":"https:\/\/scontent.cdninstagram.com\/clip.mp4?v=1\u0026a=2"}</script></body></html>
        """.trimIndent()

        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.instagram.com/reel/abc123/",
            Platform.INSTAGRAM,
            html,
        )

        assertEquals(1, plan.tracks.size)
        assertEquals("https://scontent.cdninstagram.com/clip.mp4?v=1&a=2", plan.tracks[0].url)
    }
}
