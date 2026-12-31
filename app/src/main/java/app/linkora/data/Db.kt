package app.linkora.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * On-device history + download queue, stored in SQLite on the phone itself.
 * Works offline and in guest mode; nothing here needs an account.
 * All queries are parameterized (no string-built SQL).
 */
class Db(context: Context) : SQLiteOpenHelper(context, "linkora.db", null, 4) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE downloads(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              url TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL,
              platform TEXT NOT NULL, kind TEXT NOT NULL, format_label TEXT NOT NULL,
              ext TEXT NOT NULL, thumb TEXT, total INTEGER NOT NULL DEFAULT 0,
              downloaded INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL,
              file_path TEXT, created_at INTEGER NOT NULL, error TEXT,
              favorite INTEGER NOT NULL DEFAULT 0,
              format_id TEXT NOT NULL DEFAULT '',
              save_to_gallery INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_downloads_created ON downloads(created_at DESC)")
        db.execSQL("CREATE INDEX idx_downloads_state ON downloads(state)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            // v2: favorites. Existing rows default to not-favorite.
            db.execSQL(
                "ALTER TABLE downloads ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0"
            )
        }
        if (old < 3) {
            // v3: chosen server format_id. '' = resolve-at-transfer.
            db.execSQL(
                "ALTER TABLE downloads ADD COLUMN format_id TEXT NOT NULL DEFAULT ''"
            )
        }
        if (old < 4) {
            // v4: "Save directly to Photos/Music" toggle at enqueue time.
            db.execSQL(
                "ALTER TABLE downloads ADD COLUMN save_to_gallery INTEGER NOT NULL DEFAULT 0"
            )
        }
    }

    fun insert(item: DownloadItem): Long {
        val v = ContentValues().apply {
            put("url", item.url); put("title", item.title); put("author", item.author)
            put("platform", item.platform.name); put("kind", item.kind.name)
            put("format_label", item.formatLabel); put("ext", item.ext)
            put("thumb", item.thumbnailUrl); put("total", item.totalBytes)
            put("downloaded", item.downloadedBytes); put("state", item.state.name)
            put("file_path", item.filePath); put("created_at", item.createdAt)
            put("favorite", if (item.favorite) 1 else 0)
            put("format_id", item.formatId)
            put("save_to_gallery", if (item.saveToGallery) 1 else 0)
        }
        return writableDatabase.insert("downloads", null, v)
    }

    /**
     * Restore history from the reinstall backup (Backup.kt), keeping
     * the original ids so file names / favorites line up. Rows whose
     * id already exists are skipped, so a restore can never duplicate
     * or overwrite live history. One transaction: all or nothing.
     */
    fun restoreAll(items: List<DownloadItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            items.forEach { item ->
                val v = ContentValues().apply {
                    if (item.id > 0) put("id", item.id)
                    put("url", item.url); put("title", item.title)
                    put("author", item.author)
                    put("platform", item.platform.name); put("kind", item.kind.name)
                    put("format_label", item.formatLabel); put("ext", item.ext)
                    put("thumb", item.thumbnailUrl); put("total", item.totalBytes)
                    put("downloaded", item.downloadedBytes)
                    put("state", item.state.name)
                    put("file_path", item.filePath)
                    put("created_at", item.createdAt)
                    put("error", item.error)
                    put("favorite", if (item.favorite) 1 else 0)
                    put("format_id", item.formatId)
                    put("save_to_gallery", if (item.saveToGallery) 1 else 0)
                }
                db.insertWithOnConflict(
                    "downloads", null, v, SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun updateProgress(id: Long, downloaded: Long, total: Long, state: DownloadState, error: String? = null) {
        val v = ContentValues().apply {
            put("downloaded", downloaded)
            if (total > 0) put("total", total)
            put("state", state.name)
            put("error", error)
        }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    fun updateFile(id: Long, path: String, total: Long) {
        val v = ContentValues().apply {
            put("file_path", path); put("total", total); put("downloaded", total)
            put("state", DownloadState.DONE.name)
        }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    /** Thumbnail for a download restored from Download/Linkora
     *  after a reinstall (generated from the file itself). */
    fun updateThumbnail(id: Long, thumbnailUrl: String) {
        val v = ContentValues().apply { put("thumb", thumbnailUrl) }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    fun rename(id: Long, title: String) {
        val v = ContentValues().apply { put("title", title) }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    fun delete(id: Long) =
        writableDatabase.delete("downloads", "id=?", arrayOf(id.toString()))

    fun setFavorite(id: Long, favorite: Boolean) {
        val v = ContentValues().apply { put("favorite", if (favorite) 1 else 0) }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    /**
     * Remove history metadata for finished items (saved / failed / cancelled)
     * WITHOUT deleting the downloaded files. Active queue entries are left
     * untouched so an in-progress download is never orphaned.
     * Returns how many history entries were removed.
     */
    fun clearHistory(): Int = writableDatabase.delete(
        "downloads", "state IN (?,?,?)",
        arrayOf(
            DownloadState.DONE.name, DownloadState.FAILED.name,
            DownloadState.CANCELLED.name,
        ),
    )

    fun get(id: Long): DownloadItem? =
        query("id=?", arrayOf(id.toString()), null).firstOrNull()

    fun all(): List<DownloadItem> = query(null, null, "created_at DESC")

    /** Items that should resume after an app restart. */
    fun resumable(): List<DownloadItem> = query(
        "state IN (?,?,?)",
        arrayOf(DownloadState.QUEUED.name, DownloadState.DOWNLOADING.name, DownloadState.PAUSED.name),
        "created_at ASC",
    )

    private fun query(where: String?, args: Array<String>?, order: String?): List<DownloadItem> {
        val out = ArrayList<DownloadItem>()
        readableDatabase.query(
            "downloads", null, where, args, null, null, order, "1000"
        ).use { c ->
            while (c.moveToNext()) {
                out += DownloadItem(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    url = c.getString(c.getColumnIndexOrThrow("url")),
                    title = c.getString(c.getColumnIndexOrThrow("title")),
                    author = c.getString(c.getColumnIndexOrThrow("author")),
                    platform = runCatching {
                        Platform.valueOf(c.getString(c.getColumnIndexOrThrow("platform")))
                    }.getOrDefault(Platform.UNKNOWN),
                    kind = runCatching {
                        MediaKind.valueOf(c.getString(c.getColumnIndexOrThrow("kind")))
                    }.getOrDefault(MediaKind.VIDEO),
                    formatLabel = c.getString(c.getColumnIndexOrThrow("format_label")),
                    ext = c.getString(c.getColumnIndexOrThrow("ext")),
                    thumbnailUrl = c.getString(c.getColumnIndexOrThrow("thumb")),
                    totalBytes = c.getLong(c.getColumnIndexOrThrow("total")),
                    downloadedBytes = c.getLong(c.getColumnIndexOrThrow("downloaded")),
                    state = runCatching {
                        DownloadState.valueOf(c.getString(c.getColumnIndexOrThrow("state")))
                    }.getOrDefault(DownloadState.FAILED),
                    filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                    error = c.getString(c.getColumnIndexOrThrow("error")),
                    // Guarded (not OrThrow) so a pre-v2 row shape can never crash reads.
                    favorite = c.getColumnIndex("favorite")
                        .takeIf { it >= 0 }?.let { c.getInt(it) == 1 } ?: false,
                    formatId = c.getColumnIndex("format_id")
                        .takeIf { it >= 0 }?.let { c.getString(it) } ?: "",
                    saveToGallery = c.getColumnIndex("save_to_gallery")
                        .takeIf { it >= 0 }?.let { c.getInt(it) == 1 } ?: false,
                )
            }
        }
        return out
    }
}
