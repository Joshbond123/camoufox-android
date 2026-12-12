package com.camoufox.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.getStringOrNull

data class HistoryEntry(val id: Long, val url: String, val title: String?, val visitedAt: Long)
data class BookmarkEntry(val id: Long, val url: String, val title: String?, val createdAt: Long)
data class DownloadEntry(
    val id: Long,
    val url: String,
    val fileName: String,
    val mimeType: String?,
    val filePath: String,
    val bytes: Long,
    val totalBytes: Long,
    val finished: Boolean,
    val createdAt: Long,
)
data class SitePermission(
    val origin: String,
    val permission: Int,
    val granted: Boolean,
)

/**
 * Local browser data: history, bookmarks, download records and per-origin
 * website permissions. Framework SQLite — no annotation processor, no
 * third-party runtime, and nothing leaves the device.
 */
class BrowserDatabase(context: Context) :
    SQLiteOpenHelper(context, "camoufox.db", null, SCHEMA_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL,
                title TEXT,
                visited_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_history_visited ON history(visited_at DESC)")
        db.execSQL("CREATE INDEX idx_history_url ON history(url)")

        db.execSQL(
            """CREATE TABLE bookmarks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL UNIQUE,
                title TEXT,
                created_at INTEGER NOT NULL
            )"""
        )

        db.execSQL(
            """CREATE TABLE downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                url TEXT NOT NULL,
                file_name TEXT NOT NULL,
                mime_type TEXT,
                file_path TEXT NOT NULL,
                bytes INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER NOT NULL DEFAULT -1,
                finished INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )"""
        )

        db.execSQL(
            """CREATE TABLE permissions (
                origin TEXT NOT NULL,
                permission INTEGER NOT NULL,
                granted INTEGER NOT NULL,
                PRIMARY KEY (origin, permission)
            )"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1: no migrations yet.
    }

    // ------------------------------------------------------------------
    // History
    // ------------------------------------------------------------------

    fun addHistory(url: String, title: String?) {
        val db = writableDatabase
        // Collapse repeated visits of the same URL within a minute.
        db.delete(
            "history", "url = ? AND visited_at > ?",
            arrayOf(url, (System.currentTimeMillis() - 60_000).toString())
        )
        val values = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("visited_at", System.currentTimeMillis())
        }
        db.insert("history", null, values)
        // Keep the table bounded.
        db.execSQL(
            """DELETE FROM history WHERE id NOT IN
               (SELECT id FROM history ORDER BY visited_at DESC LIMIT 5000)"""
        )
    }

    fun searchHistory(query: String, limit: Int = 100): List<HistoryEntry> {
        val out = mutableListOf<HistoryEntry>()
        readableDatabase.rawQuery(
            """SELECT id, url, title, visited_at FROM history
               WHERE url LIKE ? OR title LIKE ?
               ORDER BY visited_at DESC LIMIT ?""",
            arrayOf("%$query%", "%$query%", limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(c.toHistory())
        }
        return out
    }

    fun recentHistory(limit: Int = 200): List<HistoryEntry> {
        val out = mutableListOf<HistoryEntry>()
        readableDatabase.rawQuery(
            "SELECT id, url, title, visited_at FROM history ORDER BY visited_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c -> while (c.moveToNext()) out.add(c.toHistory()) }
        return out
    }

    fun deleteHistoryEntry(id: Long) {
        writableDatabase.delete("history", "id = ?", arrayOf(id.toString()))
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    // ------------------------------------------------------------------
    // Bookmarks
    // ------------------------------------------------------------------

    fun addBookmark(url: String, title: String?) {
        val values = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("bookmarks", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeBookmark(url: String) {
        writableDatabase.delete("bookmarks", "url = ?", arrayOf(url))
    }

    fun isBookmarked(url: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM bookmarks WHERE url = ?", arrayOf(url)).use { it.moveToFirst() }

    fun listBookmarks(): List<BookmarkEntry> {
        val out = mutableListOf<BookmarkEntry>()
        readableDatabase.rawQuery(
            "SELECT id, url, title, created_at FROM bookmarks ORDER BY created_at DESC", null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    BookmarkEntry(
                        id = c.getLong(0),
                        url = c.getString(1),
                        title = c.getStringOrNull(2),
                        createdAt = c.getLong(3),
                    )
                )
            }
        }
        return out
    }

    // ------------------------------------------------------------------
    // Downloads
    // ------------------------------------------------------------------

    fun insertDownload(url: String, fileName: String, mimeType: String?, filePath: String, totalBytes: Long): Long {
        val values = ContentValues().apply {
            put("url", url)
            put("file_name", fileName)
            put("mime_type", mimeType)
            put("file_path", filePath)
            put("total_bytes", totalBytes)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("downloads", null, values)
    }

    fun updateDownloadProgress(id: Long, bytes: Long, finished: Boolean) {
        val values = ContentValues().apply {
            put("bytes", bytes)
            put("finished", if (finished) 1 else 0)
        }
        writableDatabase.update("downloads", values, "id = ?", arrayOf(id.toString()))
    }

    fun listDownloads(): List<DownloadEntry> {
        val out = mutableListOf<DownloadEntry>()
        readableDatabase.rawQuery(
            """SELECT id, url, file_name, mime_type, file_path, bytes, total_bytes, finished, created_at
               FROM downloads ORDER BY created_at DESC LIMIT 500""", null
        ).use { c -> while (c.moveToNext()) out.add(c.toDownload()) }
        return out
    }

    fun deleteDownload(id: Long) {
        writableDatabase.delete("downloads", "id = ?", arrayOf(id.toString()))
    }

    // ------------------------------------------------------------------
    // Website permissions
    // ------------------------------------------------------------------

    fun permissionFor(origin: String, permission: Int): Boolean? {
        readableDatabase.rawQuery(
            "SELECT granted FROM permissions WHERE origin = ? AND permission = ?",
            arrayOf(origin, permission.toString())
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) == 1 else null
        }
    }

    fun setPermission(origin: String, permission: Int, granted: Boolean) {
        val values = ContentValues().apply {
            put("origin", origin)
            put("permission", permission)
            put("granted", if (granted) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("permissions", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearPermissions(origin: String) {
        writableDatabase.delete("permissions", "origin = ?", arrayOf(origin))
    }

    fun listPermissions(): List<SitePermission> {
        val out = mutableListOf<SitePermission>()
        readableDatabase.rawQuery("SELECT origin, permission, granted FROM permissions ORDER BY origin", null)
            .use { c ->
                while (c.moveToNext()) {
                    out.add(SitePermission(c.getString(0), c.getInt(1), c.getInt(2) == 1))
                }
            }
        return out
    }

    // ------------------------------------------------------------------

    private fun Cursor.toHistory() = HistoryEntry(
        id = getLong(0), url = getString(1), title = getStringOrNull(2), visitedAt = getLong(3)
    )

    private fun Cursor.toDownload() = DownloadEntry(
        id = getLong(0),
        url = getString(1),
        fileName = getString(2),
        mimeType = getStringOrNull(3),
        filePath = getString(4),
        bytes = getLong(5),
        totalBytes = getLong(6),
        finished = getInt(7) == 1,
        createdAt = getLong(8),
    )

    companion object {
        private const val SCHEMA_VERSION = 1
    }
}
