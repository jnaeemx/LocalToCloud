package com.jnaeemx.localtocloud.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** A phone folder that is backed up into a folder in Google Drive. */
data class FolderPair(
    val id: Long,
    val name: String,
    val treeUri: String,
    val driveFolderId: String?,
    val enabled: Boolean,
    val lastSyncAt: Long,
    val fileCount: Int,
)

/** What we last uploaded for one file, so unchanged files are skipped. */
data class SyncedFile(
    val relPath: String,
    val size: Long,
    val modified: Long,
    val driveId: String,
)

data class LogEntry(
    val id: Long,
    val time: Long,
    val pairName: String?,
    val kind: String,
    val message: String,
)

object LogKind {
    const val UPLOAD = "upload"
    const val ERROR = "error"
    const val DONE = "done"
    const val FOLDER_ACCESS = "folder_access"
    const val DRIVE_FULL = "drive_full"
}

class AppDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, "localtocloud.db", null, 1) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE pairs(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                tree_uri TEXT NOT NULL,
                drive_folder_id TEXT,
                enabled INTEGER NOT NULL DEFAULT 1,
                last_sync_at INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE files(
                pair_id INTEGER NOT NULL,
                rel_path TEXT NOT NULL,
                size INTEGER NOT NULL,
                modified INTEGER NOT NULL,
                drive_id TEXT NOT NULL,
                PRIMARY KEY(pair_id, rel_path))"""
        )
        db.execSQL(
            """CREATE TABLE folders(
                pair_id INTEGER NOT NULL,
                rel_path TEXT NOT NULL,
                drive_id TEXT NOT NULL,
                PRIMARY KEY(pair_id, rel_path))"""
        )
        db.execSQL(
            """CREATE TABLE log(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                time INTEGER NOT NULL,
                pair_name TEXT,
                kind TEXT NOT NULL,
                message TEXT NOT NULL)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // First version; future schema changes go here.
    }

    // ---- Folder pairs ----

    fun pairs(): List<FolderPair> {
        val list = mutableListOf<FolderPair>()
        readableDatabase.rawQuery(
            """SELECT p.id, p.name, p.tree_uri, p.drive_folder_id, p.enabled, p.last_sync_at,
                      (SELECT COUNT(*) FROM files f WHERE f.pair_id = p.id)
               FROM pairs p ORDER BY p.id""",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                list += FolderPair(
                    id = c.getLong(0),
                    name = c.getString(1),
                    treeUri = c.getString(2),
                    driveFolderId = if (c.isNull(3)) null else c.getString(3),
                    enabled = c.getInt(4) != 0,
                    lastSyncAt = c.getLong(5),
                    fileCount = c.getInt(6),
                )
            }
        }
        return list
    }

    fun addPair(name: String, treeUri: String): Long {
        val values = ContentValues().apply {
            put("name", name)
            put("tree_uri", treeUri)
            put("enabled", 1)
        }
        return writableDatabase.insert("pairs", null, values)
    }

    fun setPairEnabled(id: Long, enabled: Boolean) {
        val values = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("pairs", values, "id = ?", arrayOf(id.toString()))
    }

    fun setPairDriveFolder(id: Long, driveFolderId: String) {
        val values = ContentValues().apply { put("drive_folder_id", driveFolderId) }
        writableDatabase.update("pairs", values, "id = ?", arrayOf(id.toString()))
    }

    fun setPairSynced(id: Long, time: Long) {
        val values = ContentValues().apply { put("last_sync_at", time) }
        writableDatabase.update("pairs", values, "id = ?", arrayOf(id.toString()))
    }

    /** Forgets a pair on the phone only. Nothing in Google Drive is touched. */
    fun deletePair(id: Long) {
        val db = writableDatabase
        val args = arrayOf(id.toString())
        db.beginTransaction()
        try {
            db.delete("files", "pair_id = ?", args)
            db.delete("folders", "pair_id = ?", args)
            db.delete("pairs", "id = ?", args)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Clears what we know about uploads for a pair, e.g. when its Drive folder was replaced. */
    fun clearPairState(id: Long) {
        val db = writableDatabase
        val args = arrayOf(id.toString())
        db.delete("files", "pair_id = ?", args)
        db.delete("folders", "pair_id = ?", args)
    }

    // ---- Files and folders already in Drive ----

    fun files(pairId: Long): Map<String, SyncedFile> {
        val map = HashMap<String, SyncedFile>()
        readableDatabase.rawQuery(
            "SELECT rel_path, size, modified, drive_id FROM files WHERE pair_id = ?",
            arrayOf(pairId.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val f = SyncedFile(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3))
                map[f.relPath] = f
            }
        }
        return map
    }

    fun upsertFile(pairId: Long, file: SyncedFile) {
        val values = ContentValues().apply {
            put("pair_id", pairId)
            put("rel_path", file.relPath)
            put("size", file.size)
            put("modified", file.modified)
            put("drive_id", file.driveId)
        }
        writableDatabase.insertWithOnConflict("files", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun folders(pairId: Long): Map<String, String> {
        val map = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT rel_path, drive_id FROM folders WHERE pair_id = ?",
            arrayOf(pairId.toString()),
        ).use { c ->
            while (c.moveToNext()) map[c.getString(0)] = c.getString(1)
        }
        return map
    }

    fun upsertFolder(pairId: Long, relPath: String, driveId: String) {
        val values = ContentValues().apply {
            put("pair_id", pairId)
            put("rel_path", relPath)
            put("drive_id", driveId)
        }
        writableDatabase.insertWithOnConflict("folders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---- Activity log ----

    fun addLog(pairName: String?, kind: String, message: String) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("time", System.currentTimeMillis())
            put("pair_name", pairName)
            put("kind", kind)
            put("message", message)
        }
        db.insert("log", null, values)
        // Keep the log small.
        db.execSQL("DELETE FROM log WHERE id <= (SELECT MAX(id) FROM log) - $MAX_LOG")
    }

    fun recentLog(limit: Int = 200): List<LogEntry> {
        val list = mutableListOf<LogEntry>()
        readableDatabase.rawQuery(
            "SELECT id, time, pair_name, kind, message FROM log ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                list += LogEntry(
                    id = c.getLong(0),
                    time = c.getLong(1),
                    pairName = if (c.isNull(2)) null else c.getString(2),
                    kind = c.getString(3),
                    message = c.getString(4),
                )
            }
        }
        return list
    }

    companion object {
        private const val MAX_LOG = 500

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: AppDatabase(context.applicationContext).also { instance = it }
            }
    }
}
