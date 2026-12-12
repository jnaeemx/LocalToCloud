package com.jnaeemx.localtocloud.sync

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** One file found in a phone folder. [relPath] uses "/" and is relative to the picked folder. */
data class LocalFile(
    val relPath: String,
    val name: String,
    val parentRel: String,
    val uri: Uri,
    val size: Long,
    val modified: Long,
    val mime: String,
)

/** Lists every file under a folder the user picked, using the Storage Access Framework. */
object FolderScanner {

    private val PROJECTION = arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED,
    )

    fun scan(resolver: ContentResolver, treeUri: Uri, isStopped: () -> Boolean): List<LocalFile> {
        val out = mutableListOf<LocalFile>()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        walk(resolver, treeUri, rootId, "", out, isStopped)
        return out
    }

    private fun walk(
        resolver: ContentResolver,
        treeUri: Uri,
        documentId: String,
        rel: String,
        out: MutableList<LocalFile>,
        isStopped: () -> Boolean,
    ) {
        if (isStopped()) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val subfolders = mutableListOf<Pair<String, String>>()
        val cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
            ?: throw SecurityException("Folder can't be read")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                // Skip hidden and temporary files (".thumbnails", ".pending-...", ".trashed-...").
                if (name.startsWith(".")) continue
                val mime = c.getString(2) ?: "application/octet-stream"
                val childRel = if (rel.isEmpty()) name else "$rel/$name"
                if (mime == Document.MIME_TYPE_DIR) {
                    subfolders += id to childRel
                } else {
                    out += LocalFile(
                        relPath = childRel,
                        name = name,
                        parentRel = rel,
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                        size = if (c.isNull(3)) 0L else c.getLong(3),
                        modified = if (c.isNull(4)) 0L else c.getLong(4),
                        mime = mime,
                    )
                }
            }
        }
        for ((id, childRel) in subfolders) {
            walk(resolver, treeUri, id, childRel, out, isStopped)
        }
    }
}
