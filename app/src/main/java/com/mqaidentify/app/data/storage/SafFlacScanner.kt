package com.mqaidentify.app.data.storage

import com.mqaidentify.app.R
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class DiscoveredFlacFile(
    val uri: Uri,
    val parentUri: Uri,
    val fileName: String,
    val folderPath: String,
    val sizeBytes: Long,
    val lastModified: Long
)

/**
 * Schnelle rekursive Traversierung eines per SAF (ACTION_OPEN_DOCUMENT_TREE) gewählten
 * Ordners inklusive aller Unterordner über DocumentsContract-Queries.
 */
class SafFlacScanner {

    private val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    suspend fun discoverFlacFiles(
        context: Context,
        treeUri: Uri,
        onDirectoryVisited: ((String) -> Unit)? = null
    ): List<DiscoveredFlacFile> {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
        val rootName = rootDoc?.name?.takeIf { it.isNotBlank() } ?: context.getString(R.string.folder_selected)
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)

        val results = mutableListOf<DiscoveredFlacFile>()
        traverseRecursive(
            context = context,
            treeUri = treeUri,
            parentDocId = rootDocId,
            currentPath = rootName,
            out = results,
            onDirectoryVisited = onDirectoryVisited
        )
        return results
    }

    private suspend fun traverseRecursive(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        currentPath: String,
        out: MutableList<DiscoveredFlacFile>,
        onDirectoryVisited: ((String) -> Unit)?
    ) {
        currentCoroutineContext().ensureActive()
        onDirectoryVisited?.invoke(currentPath)

        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val subDirs = mutableListOf<Pair<String, String>>()

        try {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                val modifiedIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()

                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) ?: "" else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L

                    val modified = if (modifiedIdx >= 0 && !cursor.isNull(modifiedIdx)) {
                        cursor.getLong(modifiedIdx)
                    } else {
                        0L
                    }

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (name.isNotBlank() && !name.startsWith(".")) {
                            subDirs += docId to "$currentPath/$name"
                        }
                    } else if (isFlacFile(name, mime)) {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out += DiscoveredFlacFile(
                            uri = fileUri,
                            parentUri = parentUri,
                            fileName = name,
                            folderPath = currentPath,
                            sizeBytes = size,
                            lastModified = modified
                        )
                    }
                }
            }
        } catch (_: SecurityException) {
            // Einzelne geschützte Systemunterordner überspringen
        } catch (_: IllegalArgumentException) {
            // Ungültiger Unterordner überspringen
        }

        for ((subDocId, subPath) in subDirs) {
            traverseRecursive(
                context = context,
                treeUri = treeUri,
                parentDocId = subDocId,
                currentPath = subPath,
                out = out,
                onDirectoryVisited = onDirectoryVisited
            )
        }
    }

    private fun isFlacFile(name: String, mimeType: String): Boolean {
        return name.endsWith(".flac", ignoreCase = true) ||
            mimeType.equals("audio/flac", ignoreCase = true) ||
            mimeType.equals("audio/x-flac", ignoreCase = true)
    }
}
