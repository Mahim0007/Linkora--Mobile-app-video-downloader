package app.linkora.data

enum class Platform(val label: String) {
    YOUTUBE("YouTube"), INSTAGRAM("Instagram"), FACEBOOK("Facebook"),
    X("X"), REDDIT("Reddit"), TIKTOK("TikTok"), UNKNOWN("Link");

    companion object {
        fun fromUrl(url: String): Platform {
            val u = url.lowercase()
            return when {
                "youtube.com" in u || "youtu.be" in u ||
                    "youtube-nocookie.com" in u -> YOUTUBE
                "instagram.com" in u || "instagr.am" in u -> INSTAGRAM
                // fb.watch short links, /share/v|share/r/ share links
                // and m.facebook.com all land on facebook.com hosts.
                "facebook.com" in u || "fb.watch" in u || "fb.com" in u -> FACEBOOK
                "twitter.com" in u || "x.com" in u -> X
                // redd.it short links and v.redd.it DASH media links.
                "reddit.com" in u || "redd.it" in u -> REDDIT
                // www/m/vt/vm.tiktok.com and the /t/ short links all
                // live under tiktok.com (short links are expanded via redirect).
                "tiktok.com" in u -> TIKTOK
                else -> UNKNOWN
            }
        }
        val supported = listOf(YOUTUBE, INSTAGRAM, FACEBOOK, X, REDDIT, TIKTOK)
    }
}

enum class MediaKind { VIDEO, AUDIO }

data class FormatOption(
    val formatId: String,
    val kind: MediaKind,
    val label: String,          // "Full HD" / "MP3 · 320 kbps"
    val detail: String,         // "1080p · 60fps · Recommended"
    val sizeBytes: Long,
    val ext: String,            // mp4 / mp3 / m4a
    val recommended: Boolean = false,
)

data class ResolvedMedia(
    val url: String,
    val platform: Platform,
    val title: String,
    val author: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val formats: List<FormatOption>,
)

enum class DownloadState { QUEUED, DOWNLOADING, PAUSED, DONE, FAILED, CANCELLED }

data class DownloadItem(
    val id: Long,
    val url: String,
    val title: String,
    val author: String,
    val platform: Platform,
    val kind: MediaKind,
    val formatLabel: String,
    val ext: String,
    val thumbnailUrl: String?,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val state: DownloadState,
    val filePath: String?,
    val createdAt: Long,
    val error: String? = null,
    val favorite: Boolean = false,
    /** Server format_id chosen at enqueue time. Empty = "resolve the URL
     *  again at transfer time and take the recommended format of [kind]"
     *  (playlist items are queued this way, without resolving each first). */
    val formatId: String = "",
    /** "Save directly to Photos/Music" toggle chosen at enqueue time. */
    val saveToGallery: Boolean = false,
) {
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

/**
 * Client-side YouTube thumbnail, derived from the video id in the link.
 * Used whenever the resolver returns no thumbnail (demo mode, or a
 * server response with a missing/blank one) so the preview card is
 * never a blank box. Handles youtu.be, watch, shorts, embed, live
 * and /v/ links on any youtube.com subdomain. Null for non-YouTube
 * links (other platforms keep their server-provided thumbnail).
 */
fun youtubeThumbnailUrl(url: String): String? {
    val id = Regex(
        """(?i)(?:youtu\.be/|youtube\.com/(?:watch\?(?:[^#]*&)?v=|shorts/|embed/|live/|v/))([A-Za-z0-9_-]{6,20})"""
    ).find(url)?.groupValues?.getOrNull(1) ?: return null
    return "https://i.ytimg.com/vi/$id/hqdefault.jpg"
}

/**
 * Height in px from a Settings default ("2160p MP4"/"4K MP4").
 * Only the leading number counts — filtering every digit would turn
 * "1080p MP4" into 10804 and the default would never match.
 */
private fun defaultHeightOf(defaultQuality: String): Int = when {
    defaultQuality.startsWith("4K") -> 2160
    defaultQuality.startsWith("2K") -> 1440
    else -> defaultQuality.takeWhile { it.isDigit() }.toIntOrNull() ?: 1080
}

/** Height in px parsed from a format detail ("1080p · 60fps"), 0 if none. */
private fun heightOf(format: FormatOption): Int =
    format.detail.split("·").firstOrNull()?.trim()
        ?.takeIf { it.endsWith("p") && it.dropLast(1).all(Char::isDigit) }
        ?.dropLast(1)?.toIntOrNull() ?: 0

/** fps parsed from a format detail ("1080p · 60fps"), 0 if none. */
private fun fpsOf(format: FormatOption): Int =
    format.detail.split("·").map { it.trim() }
        .firstOrNull { it.endsWith("fps") }
        ?.filter { it.isDigit() }?.toIntOrNull() ?: 0

/**
 * The format quick save / the format sheet preselects: the user's
 * Settings default when the video offers it, otherwise the closest
 * quality at or below it (never a silent jump above, unless nothing
 * below exists), falling back to the engine's recommended format.
 * Pure logic, unit-tested in ModelsTest.
 */
fun pickPreferredFormat(
    formats: List<FormatOption>,
    kind: MediaKind,
    defaultQuality: String,
    defaultAudio: String,
): FormatOption? {
    val pool = formats.filter { it.kind == kind }
    if (pool.isEmpty()) return null
    if (kind == MediaKind.AUDIO) {
        val wantedId = when {
            defaultAudio.startsWith("M4A") -> "m4a"
            // "MP3 320k" -> mp3-320; filtering every digit would give
            // mp3-3320, which never matches an engine formatId.
            else -> "mp3-" + (Regex("""(\d+)\s*k""").find(defaultAudio)
                ?.groupValues?.getOrNull(1) ?: "320")
        }
        return pool.firstOrNull { it.formatId == wantedId }
            ?: pool.firstOrNull { it.recommended } ?: pool.first()
    }
    val wanted = defaultHeightOf(defaultQuality)
    val withHeight = pool.filter { heightOf(it) > 0 }
    if (withHeight.isEmpty()) {
        return pool.firstOrNull { it.recommended } ?: pool.first()
    }
    // Exact height first (60fps variant wins at that height), then
    // the highest height at or below the default, then the lowest
    // above it.
    return withHeight.filter { heightOf(it) == wanted }
        .maxByOrNull { fpsOf(it) }
        ?: withHeight.filter { heightOf(it) < wanted }
            .maxWithOrNull(compareBy({ heightOf(it) }, { it.sizeBytes }))
        ?: withHeight.minByOrNull { heightOf(it) }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "—"
    val mb = bytes / 1_000_000.0
    return if (mb >= 1000) "%.2f GB".format(mb / 1000)
    else if (mb >= 10) "%.0f MB".format(mb)
    else "%.1f MB".format(mb)
}

fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
