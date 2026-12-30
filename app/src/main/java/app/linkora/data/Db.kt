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
class Db(context: Context) : SQLiteOpenHelper(context, "linkora.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE downloads(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              url TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL,
              platform TEXT NOT NULL, kind TEXT NOT NULL, format_label TEXT NOT NULL,
              ext TEXT NOT NULL, thumb TEXT, total INTEGER NOT NULL DEFAULT 0,
              downloaded INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL,
              file_path TEXT, created_at INTEGER NOT NULL, error TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_downloads_created ON downloads(created_at DESC)")
        db.execSQL("CREATE INDEX idx_downloads_state ON downloads(state)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    fun insert(item: DownloadItem): Long {
        val v = ContentValues().apply {
            put("url", item.url); put("title", item.title); put("author", item.author)
            put("platform", item.platform.name); put("kind", item.kind.name)
            put("format_label", item.formatLabel); put("ext", item.ext)
            put("thumb", item.thumbnailUrl); put("total", item.totalBytes)
            put("downloaded", item.downloadedBytes); put("state", item.state.name)
            put("file_path", item.filePath); put("created_at", item.createdAt)
        }
        return writableDatabase.insert("downloads", null, v)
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

    fun rename(id: Long, title: String) {
        val v = ContentValues().apply { put("title", title) }
        writableDatabase.update("downloads", v, "id=?", arrayOf(id.toString()))
    }

    fun delete(id: Long) =
        writableDatabase.delete("downloads", "id=?", arrayOf(id.toString()))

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
                )
            }
        }
        return out
    }
}
