package app.linkora

import app.linkora.data.MediaKind
import app.linkora.data.Platform
import app.linkora.data.pickPreferredFormat
import app.linkora.engine.NativeMuxer
import app.linkora.engine.NewPipeDownloader
import app.linkora.engine.OnDevice
import app.linkora.engine.SocialFastExtractor
import app.linkora.engine.YouTubeFastExtractor
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

class YouTubeFastExtractorTest {

    @Test
    fun singleYouTubeUrlDetectionAndPlaylistParamStripping() {
        val canonical = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

        assertEquals(
            canonical,
            YouTubeFastExtractor.cleanSingleVideoUrl(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ&index=2&t=30s"
            )
        )
        assertEquals(
            canonical,
            YouTubeFastExtractor.cleanSingleVideoUrl(
                "https://m.youtube.com/watch?app=desktop&list=PL123&v=dQw4w9WgXcQ&index=5"
            )
        )
        assertEquals(
            canonical,
            YouTubeFastExtractor.cleanSingleVideoUrl("https://youtu.be/dQw4w9WgXcQ?si=abc&list=PL123")
        )
        assertEquals(
            canonical,
            YouTubeFastExtractor.cleanSingleVideoUrl("https://www.youtube.com/shorts/dQw4w9WgXcQ?feature=share")
        )
        assertEquals(
            canonical,
            YouTubeFastExtractor.cleanSingleVideoUrl("Watch this: https://youtu.be/dQw4w9WgXcQ?si=xyz.")
        )

        // Pure playlist links must NOT be treated as single videos
        assertFalse(
            YouTubeFastExtractor.isSingleYouTubeVideo("https://www.youtube.com/playlist?list=PL123456789")
        )
        assertEquals(
            "https://www.youtube.com/playlist?list=PL123456789",
            OnDevice.normalizeUrl("https://www.youtube.com/playlist?list=PL123456789&si=track")
        )

        // Non-YouTube platforms stay routed to youtubedl-android
        assertFalse(YouTubeFastExtractor.isSingleYouTubeVideo("https://www.instagram.com/reel/abc123/"))
        assertFalse(YouTubeFastExtractor.isSingleYouTubeVideo("https://www.facebook.com/watch/?v=12345"))
        assertFalse(YouTubeFastExtractor.isSingleYouTubeVideo("https://x.com/user/status/12345"))
        assertFalse(YouTubeFastExtractor.isSingleYouTubeVideo("https://www.reddit.com/r/videos/comments/abc/"))
    }

    @Test
    fun formatMappingIntegratesWithPreferredFormatSelector() {
        val tracks = listOf(
            YouTubeFastExtractor.FastVideoTrack(
                formatId = "313", url = "https://cdn.example/4k.webm",
                height = 2160, fps = 30, isVideoOnly = true,
                ext = "webm", codec = "vp9", bitrateBps = 18_000_000L, contentLength = 200_000_000L,
            ),
            YouTubeFastExtractor.FastVideoTrack(
                formatId = "299", url = "https://cdn.example/1080p60.mp4",
                height = 1080, fps = 60, isVideoOnly = true,
                ext = "mp4", codec = "avc1.64002a", bitrateBps = 5_500_000L, contentLength = 65_000_000L,
            ),
            YouTubeFastExtractor.FastVideoTrack(
                formatId = "137", url = "https://cdn.example/1080p.mp4",
                height = 1080, fps = 30, isVideoOnly = true,
                ext = "mp4", codec = "avc1.640028", bitrateBps = 3_800_000L, contentLength = 45_000_000L,
            ),
            YouTubeFastExtractor.FastVideoTrack(
                formatId = "18", url = "https://cdn.example/360p.mp4",
                height = 360, fps = 30, isVideoOnly = false,
                ext = "mp4", codec = "avc1.42001E", bitrateBps = 600_000L, contentLength = 8_000_000L,
            ),
        )
        val formats = YouTubeFastExtractor.buildFormatOptions(
            durationSec = 100L,
            videoTracks = tracks,
            muxAudioBytes = 1_600_000L,
        )

        val picked1080 = pickPreferredFormat(formats, MediaKind.VIDEO, "1080p MP4", "MP3 320k")
        assertNotNull(picked1080)
        assertEquals("299", picked1080?.formatId)
        assertEquals(66_600_000L, picked1080?.sizeBytes) // videoOnly + muxAudioBytes

        val picked4k = pickPreferredFormat(formats, MediaKind.VIDEO, "4K MP4", "MP3 320k")
        assertEquals("313", picked4k?.formatId)

        val picked360 = pickPreferredFormat(formats, MediaKind.VIDEO, "360p MP4", "MP3 320k")
        assertEquals("18", picked360?.formatId)
        assertEquals(8_000_000L, picked360?.sizeBytes) // progressive: no extra mux audio added

        val pickedMp3 = pickPreferredFormat(formats, MediaKind.AUDIO, "1080p MP4", "MP3 320k")
        assertEquals("mp3-320", pickedMp3?.formatId)
    }

    @Test
    fun contentRangeTotalParser() {
        assertEquals(57_424_332L, YouTubeFastExtractor.parseTotalFromContentRange("bytes 0-3145727/57424332"))
        assertNull(YouTubeFastExtractor.parseTotalFromContentRange("bytes 0-1023/*"))
        assertNull(YouTubeFastExtractor.parseTotalFromContentRange(null))
    }

    @Test
    fun downloaderForwardsHeadersBodyAndMaps429ToReCaptcha() {
        var seenMethod = ""
        var seenHeader = ""
        var seenBody = ""

        val okClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                seenMethod = req.method
                seenHeader = req.header("X-YouTube-Client-Name").orEmpty()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                seenBody = buf.readUtf8()

                val code = if (req.url.encodedPath.contains("captcha")) 429 else 200
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 429) "Too Many Requests" else "OK")
                    .header("X-Reply", "yes")
                    .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val downloader = NewPipeDownloader(okClient)
        val postReq = Request.newBuilder()
            .post("https://www.youtube.com/youtubei/v1/player", """{"videoId":"abc"}""".toByteArray())
            .setHeader("X-YouTube-Client-Name", "1")
            .build()

        val resp = downloader.execute(postReq)
        assertEquals("POST", seenMethod)
        assertEquals("1", seenHeader)
        assertEquals("""{"videoId":"abc"}""", seenBody)
        assertEquals(200, resp.responseCode())
        assertEquals("yes", resp.getHeader("X-Reply"))
        assertTrue(resp.responseBody().contains("ok"))

        try {
            downloader.execute(Request.newBuilder().get("https://www.youtube.com/captcha").build())
            fail("Expected ReCaptchaException on HTTP 429")
        } catch (e: ReCaptchaException) {
            assertEquals("https://www.youtube.com/captcha", e.url)
        }
    }

    @Test
    fun nightlyChannelAnd15MinuteCooldown() {
        assertEquals(YoutubeDL.UpdateChannel.NIGHTLY, OnDevice.NIGHTLY_CHANNEL)
        assertEquals(15L * 60L * 1000L, OnDevice.UPDATE_COOLDOWN_MS)

        val t0 = 1_000_000_000L
        assertTrue(OnDevice.isCooldownElapsed(t0, 0L))
        assertFalse(OnDevice.isCooldownElapsed(t0 + 14 * 60 * 1000L, t0))
        assertTrue(OnDevice.isCooldownElapsed(t0 + 15 * 60 * 1000L, t0))
    }

    @Test
    fun retryableFetchErrorClassifier() {
        assertTrue(
            OnDevice.isRetryableFetchError(
                OnDevice.EngineFailure("ERROR: HTTP Error 403: Forbidden", "The platform refused the request (403).")
            )
        )
        assertTrue(
            OnDevice.isRetryableFetchError(
                OnDevice.EngineFailure("ERROR: [youtube] Unable to extract player response", "Extraction failed.")
            )
        )
        assertTrue(OnDevice.isRetryableFetchError(YoutubeDLException("Extractor failed")))

        // Permanent or cancelled errors must NOT trigger an engine update retry
        assertFalse(
            OnDevice.isRetryableFetchError(
                OnDevice.EngineFailure("ERROR: Private video", "This video is private.")
            )
        )
        assertFalse(OnDevice.isRetryableFetchError(java.io.IOException("Download cancelled.")))
    }

    @Test
    fun ensureNetworkOptionsAttachesMissingFlagsWithoutOverwriting() {
        val req = YoutubeDLRequest("https://www.instagram.com/reel/abc/")
        OnDevice.ensureNetworkOptions(req, "/tmp/linkora-cache")

        assertTrue(req.hasOption("--force-ipv4"))
        assertEquals("10", req.getOption("--socket-timeout"))
        assertEquals("/tmp/linkora-cache", req.getOption("--cache-dir"))

        // Existing custom socket-timeout / cache-dir must be preserved when already present
        val custom = YoutubeDLRequest("https://x.com/u/status/1").apply {
            addOption("--socket-timeout", "15")
            addOption("--cache-dir", "/custom/cache")
        }
        OnDevice.ensureNetworkOptions(custom, "/tmp/linkora-cache")
        assertTrue(custom.hasOption("--force-ipv4"))
        assertEquals("15", custom.getOption("--socket-timeout"))
        assertEquals("/custom/cache", custom.getOption("--cache-dir"))
    }

    @Test
    fun parallelByteSegmentsPartitionCleanly() {
        val segs = YouTubeFastExtractor.buildByteSegments(totalBytes = 10_000_000L, chunkSize = 3_000_000L, startOffset = 3_000_000L)
        assertEquals(3, segs.size)
        assertEquals(3_000_000L..5_999_999L, segs[0])
        assertEquals(6_000_000L..8_999_999L, segs[1])
        assertEquals(9_000_000L..9_999_999L, segs[2])
        val audioSegs = YouTubeFastExtractor.buildByteSegments(totalBytes = 6_000_000L, chunkSize = 2_000_000L, startOffset = 1_000_000L)
        assertEquals(listOf(1_000_000L..2_999_999L, 3_000_000L..4_999_999L, 5_000_000L..5_999_999L), audioSegs)
        assertTrue(YouTubeFastExtractor.buildByteSegments(0L).isEmpty())
    }

    @Test
    fun nativeMuxerMimeCompatibility() {
        assertTrue(NativeMuxer.isSupportedVideoMime("video/avc"))
        assertTrue(NativeMuxer.isSupportedVideoMime("video/hevc"))
        assertFalse(NativeMuxer.isSupportedVideoMime("video/x-vnd.on2.vp9"))
        assertTrue(NativeMuxer.isSupportedAudioMime("audio/mp4a-latm"))
        assertFalse(NativeMuxer.isSupportedAudioMime("audio/opus"))
        assertFalse(NativeMuxer.hasOutOfOrderPts(-1L, 0L))
        assertFalse(NativeMuxer.hasOutOfOrderPts(33_333L, 66_666L))
        assertTrue(NativeMuxer.hasOutOfOrderPts(133_333L, 66_666L))
    }

    @Test
    fun socialFastExtractorsParseRedditXAndOgVideo() {
        val redditJson = """
            [{"data":{"children":[{"data":{
              "title":"Cool clip",
              "author":"mahim",
              "secure_media":{"reddit_video":{
                "fallback_url":"https://v.redd.it/xyz/DASH_720.mp4?source=fallback",
                "height":720,"width":1280,"duration":18,"bitrate_kbps":2400,"is_gif":false
              }}
            }}]}}]
        """.trimIndent()
        val rPlan = SocialFastExtractor.parseRedditJson("https://www.reddit.com/r/videos/comments/abc/", redditJson)
        assertEquals(Platform.REDDIT, rPlan.platform)
        assertEquals("Cool clip", rPlan.media.title)
        assertEquals("u/mahim", rPlan.media.author)
        assertTrue(rPlan.tracks.first().audioCandidateUrls.any { it.contains("CMAF_AUDIO_128.mp4") })

        val xJson = """
            {"tweet":{
              "text":"Launch video!",
              "author":{"screen_name":"linkora","name":"Linkora"},
              "media":{"videos":[{
                "duration":12.4,
                "width":1280,"height":720,
                "thumbnail_url":"https://pbs.twimg.com/thumb.jpg",
                "formats":[
                  {"url":"https://video.twimg.com/ext/1280x720/a.mp4","container":"mp4","bitrate":2176000},
                  {"url":"https://video.twimg.com/ext/640x360/b.mp4","container":"mp4","bitrate":832000}
                ]
              }]}
            }}
        """.trimIndent()
        val xPlan = SocialFastExtractor.parseFxTwitterJson("https://x.com/linkora/status/123456", xJson)
        assertEquals(Platform.X, xPlan.platform)
        assertEquals("@linkora", xPlan.media.author)
        assertEquals(2, xPlan.tracks.size)

        val ogHtml = """
            <html><head>
              <meta property="og:title" content="IG Reel" />
              <meta property="og:image" content="https://cdn.example/thumb.jpg" />
              <meta property="og:video:secure_url" content="https://cdn.example/reel.mp4?a=1&amp;b=2" />
              <meta property="og:video:width" content="1080" />
              <meta property="og:video:height" content="1920" />
            </head></html>
        """.trimIndent()
        val igPlan = SocialFastExtractor.parseOgVideoHtml("https://www.instagram.com/reel/xyz/", Platform.INSTAGRAM, ogHtml)
        assertEquals("IG Reel", igPlan.media.title)
        assertEquals("https://cdn.example/reel.mp4?a=1&b=2", igPlan.tracks.first().url)
        assertEquals(1080, igPlan.tracks.first().height)
    }
}
