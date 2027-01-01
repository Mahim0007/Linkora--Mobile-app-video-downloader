package app.linkora.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Zero-subprocess MP4 muxer backed by Android's built-in [MediaExtractor]
 * and [MediaMuxer]. Avoids forking `libffmpeg.so` for standard H.264/HEVC +
 * AAC MP4 merges so 2 GB RAM devices stay fast and cool.
 *
 * Returns `false` on unsupported codecs (VP9/AV1/Opus) or any container
 * quirk so callers seamlessly fall back to bundled FFmpeg.
 */
object NativeMuxer {

    private const val TAG = "LinkoraMuxer"
    private const val BUFFER_BYTES = 1024 * 1024

    private val SUPPORTED_VIDEO_MIMES = setOf(
        MediaFormat.MIMETYPE_VIDEO_AVC,
        MediaFormat.MIMETYPE_VIDEO_HEVC,
        MediaFormat.MIMETYPE_VIDEO_MPEG4,
    )

    private val SUPPORTED_AUDIO_MIMES = setOf(
        MediaFormat.MIMETYPE_AUDIO_AAC,
    )

    /** Pure compatibility helper (JVM unit-testable). */
    internal fun isSupportedVideoMime(mime: String?): Boolean =
        mime != null && mime.lowercase() in SUPPORTED_VIDEO_MIMES

    internal fun isSupportedAudioMime(mime: String?): Boolean =
        mime != null && mime.lowercase() in SUPPORTED_AUDIO_MIMES

    /** True when PTS moves backwards (H.264/HEVC B-frames in decode order). */
    internal fun hasOutOfOrderPts(lastPtsUs: Long, rawPtsUs: Long): Boolean =
        lastPtsUs >= 0L && rawPtsUs < lastPtsUs

    /**
     * Muxes [videoFile] (and optional [audioFile]) into [outputFile] as MP4.
     * Returns `true` only when [outputFile] was written cleanly and is non-empty.
     */
    fun muxMp4(
        videoFile: File,
        audioFile: File?,
        outputFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        if (!videoFile.isFile || videoFile.length() <= 0L) return false
        if (audioFile != null && (!audioFile.isFile || audioFile.length() <= 0L)) return false

        val videoExtractor = MediaExtractor()
        val audioExtractor = if (audioFile != null) MediaExtractor() else null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var succeeded = false

        return try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            val vTrackIndex = findFirstTrack(videoExtractor) { mime -> isSupportedVideoMime(mime) }
            if (vTrackIndex < 0) return false
            val vFormat = videoExtractor.getTrackFormat(vTrackIndex)

            var aTrackIndex = -1
            var aFormat: MediaFormat? = null
            if (audioExtractor != null && audioFile != null) {
                audioExtractor.setDataSource(audioFile.absolutePath)
                aTrackIndex = findFirstTrack(audioExtractor) { mime -> isSupportedAudioMime(mime) }
                if (aTrackIndex < 0) return false
                aFormat = audioExtractor.getTrackFormat(aTrackIndex)
            }

            if (isCancelled()) return false
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideoTrack = muxer.addTrack(vFormat)
            val outAudioTrack = aFormat?.let { muxer.addTrack(it) } ?: -1
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
            val bufferInfo = MediaCodec.BufferInfo()

            val vDurationUs = runCatching { vFormat.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            videoExtractor.selectTrack(vTrackIndex)
            if (!copyTrack(videoExtractor, muxer, outVideoTrack, buffer, bufferInfo, isCancelled, vDurationUs) { p ->
                    onProgress((p * 0.85f).coerceIn(0f, 0.85f))
                }) {
                return false
            }

            if (audioExtractor != null && outAudioTrack >= 0) {
                val aDurationUs = runCatching { aFormat?.getLong(MediaFormat.KEY_DURATION) ?: 0L }.getOrDefault(0L)
                audioExtractor.selectTrack(aTrackIndex)
                if (!copyTrack(audioExtractor, muxer, outAudioTrack, buffer, bufferInfo, isCancelled, aDurationUs) { p ->
                        onProgress((0.85f + p * 0.15f).coerceIn(0.85f, 1f))
                    }) {
                    return false
                }
            }

            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            val ok = outputFile.isFile && outputFile.length() > 0L
            if (ok) {
                succeeded = true
                runCatching { Log.i(TAG, "NativeMuxer succeeded: ${outputFile.length()} bytes") }
            }
            ok
        } catch (e: Throwable) {
            runCatching { Log.w(TAG, "NativeMuxer fallback to FFmpeg: ${e.message}") }
            false
        } finally {
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor?.release() }
            if (muxer != null) {
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
            if (!succeeded && outputFile.exists()) {
                runCatching { outputFile.delete() }
            }
        }
    }

    private fun findFirstTrack(
        extractor: MediaExtractor,
        predicate: (String?) -> Boolean,
    ): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME)
            if (predicate(mime)) return i
        }
        return -1
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        outTrackIndex: Int,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        isCancelled: () -> Boolean,
        durationUs: Long = 0L,
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        var lastPtsUs = -1L
        var sampleCount = 0
        while (true) {
            if (isCancelled() || Thread.currentThread().isInterrupted) return false
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val rawPts = extractor.sampleTime
            if (rawPts < 0L) {
                extractor.advance()
                continue
            }
            // B-frames produce non-monotonic PTS in decode order; bail out so
            // FFmpeg -c copy preserves exact composition timestamps (ctts) and full FPS.
            if (hasOutOfOrderPts(lastPtsUs, rawPts)) return false
            val pts = rawPts
            lastPtsUs = pts

            info.offset = 0
            info.size = sampleSize
            info.presentationTimeUs = pts
            val sampleFlags = extractor.sampleFlags
            var codecFlags = 0
            if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
            }
            info.flags = codecFlags
            muxer.writeSampleData(outTrackIndex, buffer, info)
            sampleCount++
            if (durationUs > 0L && (sampleCount and 255) == 0) {
                onProgress((pts.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
            }
            extractor.advance()
        }
        return true
    }
}
