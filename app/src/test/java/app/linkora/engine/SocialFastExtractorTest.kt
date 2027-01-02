package app.linkora.engine

import app.linkora.data.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun parsesInstagramVideoVersionsWithHeightsAndAuthor() {
        val html = """
            <html><head><meta property="og:title" content="NASA Reel" />
            <meta property="og:image" content="https://scontent.cdninstagram.com/thumb.jpg" />
            </head><body><script>
            {"owner":{"username":"nasa"},"video_versions":[
              {"width":720,"height":1280,"type":101,"url":"https:\/\/scontent.cdninstagram.com\/ig720.mp4?v=1\u0026a=2"},
              {"width":1080,"height":1920,"type":101,"url":"https:\/\/scontent.cdninstagram.com\/ig1080.mp4?v=1\u0026a=2"}
            ]}
            </script></body></html>
        """.trimIndent()

        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.instagram.com/reel/abc123/",
            Platform.INSTAGRAM,
            html,
        )

        assertEquals("NASA Reel", plan.media.title)
        assertEquals("@nasa", plan.media.author)
        assertEquals(2, plan.tracks.size)
        assertEquals("https://scontent.cdninstagram.com/ig720.mp4?v=1&a=2", plan.tracks[0].url)
        assertEquals(720, plan.tracks[0].height)
        assertEquals("https://scontent.cdninstagram.com/ig1080.mp4?v=1&a=2", plan.tracks[1].url)
        assertEquals(1080, plan.tracks[1].height)
        assertTrue(plan.media.formats.any { it.formatId == "ig-720p" })
        assertTrue(plan.media.formats.any { it.formatId == "ig-1080p" })
    }

    @Test
    fun extractsTikTokVideoIdFromAllUrlForms() {
        assertEquals(
            "7679483952507276558",
            SocialFastExtractor.extractTikTokVideoId(
                "https://www.tiktok.com/@tiktok/video/7679483952507276558",
            ),
        )
        assertEquals(
            "7679483952507276558",
            SocialFastExtractor.extractTikTokVideoId(
                "https://www.tiktok.com/@/video/7679483952507276558",
            ),
        )
        assertEquals(
            "7679483952507276558",
            SocialFastExtractor.extractTikTokVideoId(
                "https://m.tiktok.com/v/7679483952507276558.html",
            ),
        )
        // Short share links have no id until the redirect is followed.
        assertNull(
            SocialFastExtractor.extractTikTokVideoId(
                "https://www.tiktok.com/t/ZTabc123/",
            ),
        )
        assertNull(
            SocialFastExtractor.extractTikTokVideoId(
                "https://vt.tiktok.com/ZSabc123/",
            ),
        )
    }

    @Test
    fun parsesTikTokRehydrationJsonWithWatermarkFreePlayAddr() {
        val json = """
            {"__DEFAULT_SCOPE__":{"webapp.reflow.video.detail":{"itemInfo":{"itemStruct":{
              "id":"7679483952507276558",
              "desc":"Dhaka sunset \u0997\u09be\u09a8",
              "author":{"uniqueId":"nasa","nickname":"NASA"},
              "video":{
                "duration":15,
                "width":720,
                "height":1280,
                "cover":"https://p16-sign.tiktokcdn.com/cover.jpg",
                "playAddr":"https://v16-webapp.tiktokcdn.com/clean-nw.mp4?tk=1",
                "downloadAddr":"https://v16-webapp.tiktokcdn.com/wm.mp4?tk=1"
              }
            }}}}}
        """.trimIndent()
        val html = """<html><body>
            <script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">$json</script>
        </body></html>"""

        val headers = mapOf(
            "Referer" to "https://www.tiktok.com/",
            "Cookie" to "ttwid=abc; tt_chain_token=def",
        )
        val plan = SocialFastExtractor.parseTikTokHtml(
            "https://www.tiktok.com/@nasa/video/7679483952507276558",
            html,
            headers,
        )

        assertEquals(Platform.TIKTOK, plan.media.platform)
        assertEquals("Dhaka sunset \u0997\u09be\u09a8", plan.media.title)
        assertEquals("@nasa", plan.media.author)
        assertEquals(15L, plan.media.durationSec)
        assertEquals(720, plan.tracks[0].height)
        assertEquals("https://v16-webapp.tiktokcdn.com/clean-nw.mp4?tk=1", plan.tracks[0].url)
        assertTrue(
            "watermarked downloadAddr must be ignored",
            plan.tracks.none { it.url == "https://v16-webapp.tiktokcdn.com/wm.mp4?tk=1" },
        )
        assertEquals(headers, plan.tracks[0].requestHeaders)
        assertTrue(plan.media.formats.any { it.formatId == "tiktok-720p" })
        assertTrue(plan.media.formats.any { it.formatId == "mp3-320" })
    }

    @Test(expected = java.io.IOException::class)
    fun tikTokWithoutPlayAddrThrowsSoYtDlpFallbackRuns() {
        val json = """
            {"__DEFAULT_SCOPE__":{"webapp.video-detail":{"itemInfo":{"itemStruct":{
              "id":"1","desc":"only watermarked",
              "author":{"uniqueId":"x"},
              "video":{"downloadAddr":"https://cdn/watermark.mp4"}
            }}}}}
        """.trimIndent()
        val html = """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">$json</script>"""
        SocialFastExtractor.parseTikTokHtml(
            "https://www.tiktok.com/@x/video/7679483952507276558",
            html,
        )
    }

    // ---- Instagram target / media id / API JSON / escaped HTML ----

    @Test
    fun parsesInstagramTargetForAllPostForms() {
        assertEquals(
            "reel" to "AbC123xyz",
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/reel/AbC123xyz/?igsh=abc",
            )?.let { it.kind to it.shortcode },
        )
        assertEquals(
            "reel" to "AbC123xyz",
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/reels/AbC123xyz",
            )?.let { it.kind to it.shortcode },
        )
        assertEquals(
            "p" to "AbC123xyz",
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/p/AbC123xyz/",
            )?.let { it.kind to it.shortcode },
        )
        assertEquals(
            "p" to "AbC123xyz",
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/tv/AbC123xyz/",
            )?.let { it.kind to it.shortcode },
        )
        // Share links have no id until the redirect is followed.
        assertNull(
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/share/reel/BAxyz123/",
            ),
        )
        assertNull(
            SocialFastExtractor.parseInstagramTarget(
                "https://www.instagram.com/share/BAxyz123/",
            ),
        )
    }

    @Test
    fun instagramShortcodeMediaIdRoundTrip() {
        // Canonical IG shortcodes never start with 'A': that is the zero
        // digit, which has no leading-zero representation in the numeric id.
        val shortcodes = listOf(
            "AbC123xyz".drop(1), "Yv5Pcb2ZU36", "B8kQ1zXy-_9", "C1234567890",
        )
        for (sc in shortcodes) {
            val id = SocialFastExtractor.instagramShortcodeToMediaId(sc)
            assertEquals("media id for $sc", true, id != null && id.isNotBlank())
            assertEquals(sc, SocialFastExtractor.instagramMediaIdToShortcode(id!!))
        }
        assertEquals("0", SocialFastExtractor.instagramShortcodeToMediaId("A"))
        assertEquals("A", SocialFastExtractor.instagramMediaIdToShortcode("0"))
        assertNull(SocialFastExtractor.instagramShortcodeToMediaId("bad!code"))
        assertNull(SocialFastExtractor.instagramShortcodeToMediaId(""))
        assertNull(SocialFastExtractor.instagramMediaIdToShortcode("not-a-number"))
    }

    @Test
    fun parsesInstagramApiJsonWithVersionsAuthorCaption() {
        val json = """
            {"items":[{
              "user":{"username":"nasa"},
              "caption":{"text":"Hello from orbit\n#NASA"},
              "video_duration":12.4,
              "image_versions2":{"candidates":[{"url":"https:\/\/scontent.cdninstagram.com\/thumb.jpg"}]},
              "video_versions":[
                {"width":720,"height":1280,"url":"https:\/\/scontent.cdninstagram.com\/ig720.mp4?v=1\u0026a=2"},
                {"width":1080,"height":1920,"url":"https:\/\/scontent.cdninstagram.com\/ig1080.mp4?v=1\u0026a=2"}
              ]
            }]}
        """.trimIndent()
        val plan = SocialFastExtractor.parseInstagramApiJson(
            "https://www.instagram.com/reel/AbC123xyz/", json,
        )
        assertEquals("@nasa", plan.media.author)
        assertEquals("Hello from orbit #NASA", plan.media.title)
        assertEquals(12L, plan.media.durationSec)
        assertEquals("https://scontent.cdninstagram.com/thumb.jpg", plan.media.thumbnailUrl)
        assertEquals(2, plan.tracks.size)
        assertEquals("ig-720p", plan.tracks[0].formatId)
        assertEquals("ig-1080p", plan.tracks[1].formatId)
        assertTrue(plan.media.formats.any { it.formatId == "ig-1080p" })
    }

    @Test
    fun instagramApiJsonPhotoOnlyThrows() {
        val json = """
            {"items":[{"user":{"username":"nasa"},
              "image_versions2":{"candidates":[{"url":"https://cdn/thumb.jpg"}]}}]}
        """.trimIndent()
        try {
            SocialFastExtractor.parseInstagramApiJson(
                "https://www.instagram.com/p/AbC123xyz/", json,
            )
            org.junit.Assert.fail("photo-only post should throw")
        } catch (e: java.io.IOException) {
            // expected: yt-dlp fallback handles non-video posts
        }
    }

    @Test
    fun instagramApiJsonCarouselUsesFirstVideo() {
        val json = """
            {"items":[{
              "user":{"username":"creator"},
              "carousel_media":[
                {"image_versions2":{"candidates":[{"url":"https://cdn/photo.jpg"}]}},
                {"video_versions":[{"width":720,"height":720,"url":"https://cdn/carousel.mp4"}]}
              ]
            }]}
        """.trimIndent()
        val plan = SocialFastExtractor.parseInstagramApiJson(
            "https://www.instagram.com/p/AbC123xyz/", json,
        )
        assertEquals("https://cdn/carousel.mp4", plan.tracks[0].url)
        assertEquals(720, plan.tracks[0].height)
    }

    @Test
    fun parsesEscapedInstagramContextJson() {
        // Instagram embeds media JSON inside a string with \" and \/ escapes.
        val html = """
            <html><head>
            <meta property="og:title" content="Escaped Reel" />
            <meta property="og:image" content="https://scontent.cdninstagram.com/t.jpg" />
            </head><body>
            <script>window.__additionalDataLoaded = {"contextJSON":
              "{\"video_url\":\"https:\\/\\/scontent.cdninstagram.com\\/escaped.mp4?v=1\\u0026a=2\",\"owner\":{\"username\":\"tokyo\"}}"};
            </script>
            </body></html>
        """.trimIndent()
        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.instagram.com/reel/AbC123xyz/",
            Platform.INSTAGRAM,
            html,
        )
        assertEquals("https://scontent.cdninstagram.com/escaped.mp4?v=1&a=2", plan.tracks[0].url)
        assertEquals("@tokyo", plan.media.author)
        assertTrue(plan.media.formats.isNotEmpty())
    }

    @Test
    fun parsesEscapedInstagramVideoVersions() {
        val html = """
            <html><head><meta property="og:title" content="Escaped Versions" /></head>
            <body><script>{"video_versions":[
              {\"width\":720,\"height\":1280,\"url\":\"https:\\/\\/scontent.cdninstagram.com\\/v720.mp4\"},
              {\"width\":1080,\"height\":1920,\"url\":\"https:\\/\\/scontent.cdninstagram.com\\/v1080.mp4\"}
            ]}</script></body></html>
        """.trimIndent()
        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.instagram.com/reel/AbC123xyz/",
            Platform.INSTAGRAM,
            html,
        )
        assertEquals(2, plan.tracks.size)
        assertEquals(720, plan.tracks[0].height)
        assertEquals(1080, plan.tracks[1].height)
        assertEquals("https://scontent.cdninstagram.com/v720.mp4", plan.tracks[0].url)
    }

    @Test
    fun parsesInstagramPlainVideoTag() {
        val html = """
            <html><head>
            <meta property="og:title" content="Tag Reel" />
            <meta property="og:video:height" content="720" />
            <meta property="og:video:width" content="1280" />
            </head><body><video src="https://scontent.cdninstagram.com/tag.mp4" playsinline></video></body></html>
        """.trimIndent()
        val plan = SocialFastExtractor.parseOgVideoHtml(
            "https://www.instagram.com/reel/AbC123xyz/",
            Platform.INSTAGRAM,
            html,
        )
        assertEquals("https://scontent.cdninstagram.com/tag.mp4", plan.tracks[0].url)
        assertEquals(720, plan.tracks[0].height)
    }
}
