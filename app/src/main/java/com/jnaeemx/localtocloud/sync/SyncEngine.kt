package com.jnaeemx.localtocloud.sync

import android.content.Context
import android.net.Uri
import com.jnaeemx.localtocloud.data.AppDatabase
import com.jnaeemx.localtocloud.data.AppSettings
import com.jnaeemx.localtocloud.data.FolderPair
import com.jnaeemx.localtocloud.data.LogKind
import com.jnaeemx.localtocloud.data.SyncedFile
import com.jnaeemx.localtocloud.drive.DriveClient
import com.jnaeemx.localtocloud.drive.DriveException
import com.jnaeemx.localtocloud.drive.DriveItem
import com.jnaeemx.localtocloud.drive.GoogleAuth
import com.jnaeemx.localtocloud.drive.NeedsUserConsent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

data class SyncProgress(val pairName: String, val done: Int, val total: Int)
data class SyncSummary(val uploaded: Int, val failed: Int)

/** The phone folder can no longer be read (permission removed or folder deleted). */
class FolderAccessException : Exception("Folder can't be read")

/** Drive is full or asks us to slow down. */
class DriveBusyException(message: String) : IOException(message)

/**
 * Backs up every enabled folder to Google Drive.
 *
 * Safety rule for this version: it only creates and updates files in Drive.
 * It never deletes anything, on the phone or in Drive.
 */
class SyncEngine(private val context: Context) {

    private val db = AppDatabase.get(context)
    private val settings = AppSettings(context)

    private var email: String = ""
    private var token: String = ""
    private var client: DriveClient? = null

    suspend fun run(
        isStopped: () -> Boolean,
        onProgress: suspend (SyncProgress) -> Unit,
    ): SyncSummary {
        // Only one sync at a time, so the same file is never uploaded twice.
        if (!lock.tryLock()) return SyncSummary(0, 0)
        try {
            email = settings.accountEmail ?: throw NeedsUserConsent()
            token = GoogleAuth.token(context, email)
            client = DriveClient(token)
            settings.needsSignIn = false

            val rootId = ensureRoot()
            var uploaded = 0
            var failed = 0
            for (pair in db.pairs().filter { it.enabled }) {
                if (isStopped()) break
                try {
                    val result = syncPair(pair, rootId, isStopped, onProgress)
                    uploaded += result.uploaded
                    failed += result.failed
                    if (result.uploaded > 0 || result.failed > 0) {
                        db.addLog(pair.name, LogKind.DONE, "${result.uploaded}|${result.failed}")
                    }
                } catch (e: FolderAccessException) {
                    db.addLog(pair.name, LogKind.FOLDER_ACCESS, "")
                    failed++
                } catch (e: DriveBusyException) {
                    db.addLog(pair.name, LogKind.DRIVE_FULL, e.message.orEmpty())
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NeedsUserConsent) {
                    throw e
                } catch (e: IOException) {
                    // Network or Drive trouble: stop now and try again later.
                    throw e
                } catch (e: Exception) {
                    db.addLog(pair.name, LogKind.ERROR, e.message ?: e.javaClass.simpleName)
                    failed++
                }
            }
            return SyncSummary(uploaded, failed)
        } finally {
            lock.unlock()
        }
    }

    // ---- One folder ----

    private class PairResult(val uploaded: Int, val failed: Int)

    private suspend fun syncPair(
        pair: FolderPair,
        rootId: String,
        isStopped: () -> Boolean,
        onProgress: suspend (SyncProgress) -> Unit,
    ): PairResult {
        val resolver = context.contentResolver
        val tree = Uri.parse(pair.treeUri)
        val hasAccess = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
        if (!hasAccess) throw FolderAccessException()

        // 1. Make sure this folder's copy in Drive still exists.
        val savedFolderId = pair.driveFolderId
        val folderId: String
        if (savedFolderId != null && drive { it.isAlive(savedFolderId) }) {
            folderId = savedFolderId
        } else {
            folderId = drive { it.findFolder(pair.name, rootId) }
                ?: drive { it.createFolder(pair.name, rootId) }
            db.clearPairState(pair.id)
            db.setPairDriveFolder(pair.id, folderId)
        }

        // 2. List the phone folder and find new or changed files.
        val local = try {
            withContext(Dispatchers.IO) { FolderScanner.scan(resolver, tree, isStopped) }
        } catch (e: SecurityException) {
            throw FolderAccessException()
        } catch (e: IllegalArgumentException) {
            throw FolderAccessException()
        }
        val known = db.files(pair.id)
        val changed = local.filter { f ->
            val k = known[f.relPath]
            k == null || k.size != f.size || k.modified != f.modified
        }
        if (changed.isEmpty()) {
            db.setPairSynced(pair.id, System.currentTimeMillis())
            return PairResult(0, 0)
        }

        // 3. Upload them.
        val folderIds = HashMap(db.folders(pair.id))
        folderIds[""] = folderId
        val listings = HashMap<String, MutableList<DriveItem>>()
        var uploaded = 0
        var failed = 0
        for ((index, f) in changed.withIndex()) {
            if (isStopped()) break
            onProgress(SyncProgress(pair.name, index, changed.size))
            try {
                val result = uploadOne(pair, f, known[f.relPath], folderIds, listings)
                db.upsertFile(pair.id, SyncedFile(f.relPath, f.size, f.modified, result.id))
                if (result.uploaded) {
                    uploaded++
                    db.addLog(pair.name, LogKind.UPLOAD, f.relPath)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeedsUserConsent) {
                throw e
            } catch (e: DriveException) {
                if (isBusy(e)) throw DriveBusyException(e.message.orEmpty())
                if (e.code >= 500) throw e
                failed++
                db.addLog(pair.name, LogKind.ERROR, "${f.relPath}: ${e.message}")
            } catch (e: FileNotFoundException) {
                // Deleted or moved since we listed it; nothing to back up.
            } catch (e: SecurityException) {
                failed++
                db.addLog(pair.name, LogKind.ERROR, "${f.relPath}: ${e.message}")
            }
        }
        if (!isStopped()) {
            onProgress(SyncProgress(pair.name, changed.size, changed.size))
            db.setPairSynced(pair.id, System.currentTimeMillis())
        }
        return PairResult(uploaded, failed)
    }

    private class UploadResult(val id: String, val uploaded: Boolean)

    private suspend fun uploadOne(
        pair: FolderPair,
        f: LocalFile,
        previous: SyncedFile?,
        folderIds: MutableMap<String, String>,
        listings: MutableMap<String, MutableList<DriveItem>>,
    ): UploadResult {
        val resolver = context.contentResolver
        val open: () -> InputStream = {
            resolver.openInputStream(f.uri) ?: throw FileNotFoundException(f.relPath)
        }

        // Changed file we uploaded before: replace its content in Drive.
        if (previous != null) {
            try {
                val id = drive { it.uploadUpdate(previous.driveId, f.mime, f.size, f.modified, open) }
                return UploadResult(id, true)
            } catch (e: DriveException) {
                if (e.code != 404) throw e
                // The Drive copy is gone; upload it again below.
            }
        }

        val parentId = ensureFolder(pair.id, f.parentRel, folderIds, listings)

        // A copy from an earlier install may already be there: reuse it instead of making a duplicate.
        val existing = listing(parentId, listings).firstOrNull { !it.isFolder && it.name == f.name }
        if (existing != null) {
            if (existing.size == f.size) return UploadResult(existing.id, false)
            val id = drive { it.uploadUpdate(existing.id, f.mime, f.size, f.modified, open) }
            return UploadResult(id, true)
        }

        val id = try {
            drive { it.uploadNew(parentId, f.name, f.mime, f.size, f.modified, open) }
        } catch (e: DriveException) {
            if (e.code != 404 || f.parentRel.isEmpty()) throw e
            // A subfolder we created earlier was deleted in Drive. Look the folders up again.
            folderIds.keys.removeAll { it.isNotEmpty() }
            val freshParent = ensureFolder(pair.id, f.parentRel, folderIds, listings)
            drive { it.uploadNew(freshParent, f.name, f.mime, f.size, f.modified, open) }
        }
        listings[parentId]?.add(DriveItem(id, f.name, false, f.size))
        return UploadResult(id, true)
    }

    /** Returns the Drive id for a subfolder path, creating missing folders. */
    private suspend fun ensureFolder(
        pairId: Long,
        rel: String,
        folderIds: MutableMap<String, String>,
        listings: MutableMap<String, MutableList<DriveItem>>,
    ): String {
        folderIds[rel]?.let { return it }
        val parentRel = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        val parentId = ensureFolder(pairId, parentRel, folderIds, listings)
        val found = listing(parentId, listings).firstOrNull { it.isFolder && it.name == name }
        val id = found?.id ?: drive { it.createFolder(name, parentId) }.also { newId ->
            listings[parentId]?.add(DriveItem(newId, name, true, 0))
        }
        folderIds[rel] = id
        db.upsertFolder(pairId, rel, id)
        return id
    }

    private suspend fun listing(
        folderId: String,
        listings: MutableMap<String, MutableList<DriveItem>>,
    ): MutableList<DriveItem> =
        listings[folderId] ?: drive { it.listChildren(folderId) }.toMutableList().also {
            listings[folderId] = it
        }

    private suspend fun ensureRoot(): String {
        settings.rootFolderId?.let { saved ->
            if (drive { it.isAlive(saved) }) return saved
        }
        val id = drive { it.findFolder(ROOT_FOLDER_NAME, null) }
            ?: drive { it.createFolder(ROOT_FOLDER_NAME, null) }
        settings.rootFolderId = id
        return id
    }

    /** Runs a Drive call off the main thread. Gets a fresh token once if Google rejects the old one. */
    private suspend fun <T> drive(block: (DriveClient) -> T): T {
        val current = client ?: DriveClient(token).also { client = it }
        return try {
            withContext(Dispatchers.IO) { block(current) }
        } catch (e: DriveException) {
            if (e.code != 401) throw e
            GoogleAuth.forget(context, token)
            token = GoogleAuth.token(context, email)
            val fresh = DriveClient(token)
            client = fresh
            try {
                withContext(Dispatchers.IO) { block(fresh) }
            } catch (e2: DriveException) {
                if (e2.code == 401) throw NeedsUserConsent() else throw e2
            }
        }
    }

    private fun isBusy(e: DriveException): Boolean {
        if (e.code == 429) return true
        if (e.code != 403) return false
        val m = e.message.orEmpty().lowercase()
        return "quota" in m || "rate limit" in m || "storage" in m
    }

    companion object {
        const val ROOT_FOLDER_NAME = "Local to Cloud"
        private val lock = Mutex()
    }
}
