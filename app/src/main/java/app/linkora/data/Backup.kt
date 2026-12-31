package app.linkora.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.linkora.theme.ThemeMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Remember-everything backup that survives uninstall + reinstall.
 *
 * App-private storage (SharedPreferences, SQLite, getExternalFilesDir)
 * is wiped on uninstall, so a copy of everything the user would miss
 * is kept in the PUBLIC Downloads folder:
 *   Download/Linkora/.linkora-backup/linkora-backup.json
 * Public Downloads is not removed when the app is uninstalled, so a
 * fresh install on the same phone finds the backup on first launch
 * and restores history, favorites, settings and avatar seed before
 * the UI reads them — the phone is recognised, nothing is forgotten.
 *
 * What is backed up: download history/queue (incl. favorites,
 * format choice, file name), theme, default quality/audio,
 * clipboard/notify/wifi/repeat settings, onboarding-done, device id
 * and avatar seed, last signed-in email (for recognition only).
 * What is NEVER backed up: access/refresh tokens, passwords,
 * session id — after reinstall the user signs in again, but their
 * library and settings are already back.
 *
 * Writes go through MediaStore.Downloads on Android 10+ (no storage
 * permission needed) and also a direct public-file write where the
 * platform allows it (Android 9 and below / own-file access).
 * Restore reads both and takes the newest.
 */
object Backup {
    private const val FILE_NAME = "linkora-backup.json"
    private const val REL_DIR = "Download/Linkora/.linkora-backup"
    private const val REL_DIR_FALLBACK = "Download/Linkora"
    private const val VERSION = 1

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "linkora-backup").apply { isDaemon = true }
    }
    private var pending: ScheduledFuture<*>? = null
    private var lastHash: String? = null
    private var autoStarted = false

    // ------------------------------------------------------------ restore

    /**
     * First-launch restore. Only runs on a genuinely fresh install
     * (onboarding not done, no history yet) so it can never overwrite
     * data the user created in this install. Synchronous on purpose:
     * theme/onboarding/history must already be restored when the UI
     * first reads them. The file is small (history JSON), and any
     * failure just leaves a normal fresh start.
     */
    fun restoreIfFresh(context: Context, prefs: Prefs, db: Db) {
        runCatching {
            if (prefs.onboardingDone) return
            if (db.all().isNotEmpty()) return
            val json = readNewest(context) ?: return
            val root = JSONObject(json)
            if (root.optInt("version", 0) > VERSION) return

            root.optJSONObject("prefs")?.let { p ->
                runCatching {
                    prefs.themeMode = ThemeMode.valueOf(p.optString("theme", "DARK"))
                }
                prefs.onboardingDone = p.optBoolean("onboardingDone", false)
                prefs.clipboardDetect = p.optBoolean("clipboardDetect", true)
                prefs.lastClipboardHash = p.optInt("lastClipboardHash", 0)
                p.optString("defaultQuality").takeIf { it.isNotEmpty() }
                    ?.let { prefs.defaultQuality = it }
                p.optString("defaultAudio").takeIf { it.isNotEmpty() }
                    ?.let { prefs.defaultAudio = it }
                prefs.notifyComplete = p.optBoolean("notifyComplete", true)
                prefs.queueAlerts = p.optBoolean("queueAlerts", true)
                prefs.repeatMode = p.optInt("repeatMode", 0)
                prefs.videoRepeatMode = p.optInt("videoRepeatMode", 0)
                prefs.wifiOnly = p.optBoolean("wifiOnly", false)
                prefs.serverUrl = p.optString("serverUrl", "")
                // Same device id + avatar seed: the phone is recognised
                // as the same phone. Email is recognition only — it is
                // NOT restored as a signed-in session (no tokens here).
                p.optString("deviceId").takeIf { it.isNotEmpty() }
                    ?.let { prefs.deviceId = it }
                prefs.avatarSeed = p.optString("avatarSeed").takeIf { it.isNotEmpty() }
                prefs.lastEmail = p.optString("lastEmail").takeIf { it.isNotEmpty() }
            }

            val items = ArrayList<DownloadItem>()
            val arr = root.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                items += parseItem(context, o)
            }
            if (items.isNotEmpty()) db.restoreAll(items)

            // Content we just restored is by definition backed up;
            // don't immediately rewrite it.
            lastHash = hash(buildJson(prefs, db, includeSavedAt = false))
        }
    }

    private fun parseItem(context: Context, o: JSONObject): DownloadItem {
        val savedPath = o.optString("filePath").takeIf { it.isNotEmpty() }
        // The file survives only if it lived in public storage. Look
        // for it by name in public Download/Linkora as well, in case
        // the recorded path was app-private from an older version.
        val foundPath = savedPath?.takeIf {
            // Public downloads are stored as MediaStore content://
            // locations; those survive uninstall and stay valid.
            it.startsWith("content://") || File(it).exists()
        } ?: savedPath?.let { findInPublicDownloads(File(it).name) }
        var state = runCatching {
            DownloadState.valueOf(o.optString("state", "FAILED"))
        }.getOrDefault(DownloadState.FAILED)
        var error = o.optString("error").takeIf { it.isNotEmpty() }
        if (state == DownloadState.DONE && foundPath == null) {
            // History is back, but the file itself was removed with
            // the old install. Keep the entry (title, thumbnail,
            // favorite) and let Retry download it again in one tap,
            // instead of showing a broken "saved" item.
            state = DownloadState.FAILED
            error = "File was removed with the old install. Tap retry to download again."
        }
        if (state == DownloadState.DOWNLOADING) state = DownloadState.QUEUED
        return DownloadItem(
            id = o.optLong("id", 0),
            url = o.optString("url"),
            title = o.optString("title"),
            author = o.optString("author"),
            platform = runCatching {
                Platform.valueOf(o.optString("platform", "UNKNOWN"))
            }.getOrDefault(Platform.UNKNOWN),
            kind = runCatching {
                MediaKind.valueOf(o.optString("kind", "VIDEO"))
            }.getOrDefault(MediaKind.VIDEO),
            formatLabel = o.optString("formatLabel"),
            ext = o.optString("ext"),
            thumbnailUrl = o.optString("thumbnailUrl").takeIf { it.isNotEmpty() },
            totalBytes = o.optLong("totalBytes", 0),
            downloadedBytes = if (state == DownloadState.DONE) {
                o.optLong("totalBytes", 0)
            } else {
                o.optLong("downloadedBytes", 0)
            },
            state = state,
            filePath = foundPath,
            createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            error = error,
            favorite = o.optBoolean("favorite", false),
            formatId = o.optString("formatId", ""),
            saveToGallery = o.optBoolean("saveToGallery", false),
        )
    }

    private fun publicLinkoraDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "Linkora",
    )

    private fun findInPublicDownloads(name: String): String? = runCatching {
        File(publicLinkoraDir(), name).takeIf { it.exists() }?.absolutePath
    }.getOrNull()

    // ------------------------------------------------------------ backup

    /** Debounced backup request; called whenever history changes. */
    @Synchronized
    fun request(context: Context, prefs: Prefs, db: Db) {
        val app = context.applicationContext
        pending?.cancel(false)
        pending = executor.schedule({
            runCatching { writeIfChanged(app, prefs, db) }
        }, 3, TimeUnit.SECONDS)
    }

    /**
     * Periodic safety net for settings changes (theme, quality, ...)
     * that don't pass through the download engine: check every 15s
     * while the process lives, write only when something changed.
     */
    @Synchronized
    fun startAutoBackup(context: Context, prefs: Prefs, db: Db) {
        if (autoStarted) return
        autoStarted = true
        val app = context.applicationContext
        executor.scheduleWithFixedDelay({
            runCatching { writeIfChanged(app, prefs, db) }
        }, 5, 15, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun writeIfChanged(context: Context, prefs: Prefs, db: Db) {
        val body = buildJson(prefs, db, includeSavedAt = false)
        val h = hash(body)
        if (h == lastHash) return
        val full = buildJson(prefs, db, includeSavedAt = true)
        var wrote = false
        if (Build.VERSION.SDK_INT >= 29) {
            wrote = writeViaMediaStore(context, full) || wrote
        }
        wrote = writeDirectFile(full) || wrote
        if (wrote) lastHash = h
    }

    private fun buildJson(prefs: Prefs, db: Db, includeSavedAt: Boolean): String {
        val p = JSONObject()
            .put("theme", prefs.themeMode.name)
            .put("onboardingDone", prefs.onboardingDone)
            .put("clipboardDetect", prefs.clipboardDetect)
            .put("lastClipboardHash", prefs.lastClipboardHash)
            .put("defaultQuality", prefs.defaultQuality)
            .put("defaultAudio", prefs.defaultAudio)
            .put("notifyComplete", prefs.notifyComplete)
            .put("queueAlerts", prefs.queueAlerts)
            .put("repeatMode", prefs.repeatMode)
            .put("videoRepeatMode", prefs.videoRepeatMode)
            .put("wifiOnly", prefs.wifiOnly)
            .put("serverUrl", prefs.serverUrl)
            .put("deviceId", prefs.deviceId)
            .put("avatarSeed", prefs.avatarSeed ?: "")
            // Recognition only; never a session. No tokens/passwords.
            .put("lastEmail", prefs.userEmail ?: prefs.lastEmail ?: "")
        val items = JSONArray()
        db.all().forEach { item ->
            items.put(
                JSONObject()
                    .put("id", item.id)
                    .put("url", item.url)
                    .put("title", item.title)
                    .put("author", item.author)
                    .put("platform", item.platform.name)
                    .put("kind", item.kind.name)
                    .put("formatLabel", item.formatLabel)
                    .put("ext", item.ext)
                    .put("thumbnailUrl", item.thumbnailUrl ?: "")
                    .put("totalBytes", item.totalBytes)
                    .put("downloadedBytes", item.downloadedBytes)
                    .put("state", item.state.name)
                    .put("filePath", item.filePath ?: "")
                    .put("createdAt", item.createdAt)
                    .put("error", item.error ?: "")
                    .put("favorite", item.favorite)
                    .put("formatId", item.formatId)
                    .put("saveToGallery", item.saveToGallery),
            )
        }
        val root = JSONObject()
            .put("app", "Linkora")
            .put("version", VERSION)
            .put("prefs", p)
            .put("items", items)
        if (includeSavedAt) root.put("savedAt", System.currentTimeMillis())
        return root.toString()
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------ storage

    private fun writeDirectFile(json: String): Boolean = runCatching {
        val dir = File(publicLinkoraDir(), ".linkora-backup")
        if (!dir.exists()) dir.mkdirs()
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        val target = File(dir, FILE_NAME)
        if (!tmp.renameTo(target)) {
            target.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
        target.exists() && target.length() > 0
    }.getOrDefault(false)

    private fun readDirectFile(): String? = runCatching {
        File(File(publicLinkoraDir(), ".linkora-backup"), FILE_NAME)
            .takeIf { it.exists() && it.length() in 1..20_000_000 }
            ?.readText(Charsets.UTF_8)
    }.getOrNull()

    private fun mediaStoreUri(context: Context): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        context.contentResolver.query(
            collection, projection, selection,
            arrayOf(FILE_NAME, "Download/Linkora/%"), null,
        )?.use { c ->
            if (c.moveToFirst()) {
                return ContentUris.withAppendedId(collection, c.getLong(0))
            }
        }
        return null
    }

    private fun writeViaMediaStore(context: Context, json: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val resolver = context.contentResolver
        // Update our existing backup entry in place when there is one,
        // so repeated backups never pile up duplicate files.
        mediaStoreUri(context)?.let { uri ->
            return runCatching {
                resolver.openOutputStream(uri, "wt")?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                } != null
            }.getOrDefault(false)
        }
        for (relDir in listOf(REL_DIR, REL_DIR_FALLBACK)) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = runCatching {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull() ?: continue
            val ok = runCatching {
                resolver.openOutputStream(uri, "wt")?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                } != null
            }.getOrDefault(false)
            runCatching {
                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
            }
            if (ok) return true
            runCatching { resolver.delete(uri, null, null) }
        }
        return false
    }

    private fun readViaMediaStore(context: Context): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        val uri = runCatching { mediaStoreUri(context) }.getOrNull() ?: return null
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                it.readBytes().takeIf { b -> b.size in 1..20_000_000 }
                    ?.toString(Charsets.UTF_8)
            }
        }.getOrNull()
    }

    /** Newest backup wins when both storage paths have one. */
    private fun readNewest(context: Context): String? {
        val candidates = listOfNotNull(readDirectFile(), readViaMediaStore(context))
        return candidates.maxByOrNull { json ->
            runCatching { JSONObject(json).optLong("savedAt", 0) }.getOrDefault(0)
        }
    }
}
