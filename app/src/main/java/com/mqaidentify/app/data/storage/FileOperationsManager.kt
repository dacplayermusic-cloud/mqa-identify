package com.mqaidentify.app.data.storage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.mqaidentify.app.domain.model.MqaScanResult

data class BatchOperationSummary(
    val succeededUris: Set<String>,
    val failedCount: Int
)

/**
 * Führt sichere Dateioperationen (endgültiges Löschen, Verschieben in einen Zielordner)
 * auf Basis von Android SAF (DocumentsContract / DocumentFile) aus.
 */
class FileOperationsManager {

    fun deleteFiles(
        context: Context,
        items: List<MqaScanResult>
    ): BatchOperationSummary {
        val succeeded = mutableSetOf<String>()
        var failed = 0

        for (item in items) {
            val uri = Uri.parse(item.uriString)
            val deleted = deleteSingle(context, uri)
            if (deleted) {
                succeeded += item.uriString
            } else {
                failed++
            }
        }
        return BatchOperationSummary(succeededUris = succeeded, failedCount = failed)
    }

    fun moveFiles(
        context: Context,
        items: List<MqaScanResult>,
        parentUriMap: Map<String, Uri>,
        targetTreeUri: Uri
    ): BatchOperationSummary {
        val resolver = context.contentResolver
        val targetDirDocId = DocumentsContract.getTreeDocumentId(targetTreeUri)
        val targetParentUri = DocumentsContract.buildDocumentUriUsingTree(targetTreeUri, targetDirDocId)

        val succeeded = mutableSetOf<String>()
        var failed = 0

        for (item in items) {
            val sourceUri = Uri.parse(item.uriString)
            val sourceParentUri = parentUriMap[item.uriString]

            var moved = false
            // 1. Schneller nativer Move innerhalb desselben Storage-Providers/Volumes
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && sourceParentUri != null) {
                try {
                    val movedUri = DocumentsContract.moveDocument(
                        resolver,
                        sourceUri,
                        sourceParentUri,
                        targetParentUri
                    )
                    if (movedUri != null) {
                        moved = true
                    }
                } catch (_: Throwable) {
                    // Volume-übergreifend oder Provider unterstützt moveDocument nicht -> Copy + Delete
                }
            }

            // 2. Fallback: Sicheres Streaming-Copy + anschließendes Löschen der Quelldatei
            if (!moved) {
                moved = copyAndDelete(
                    context = context,
                    sourceUri = sourceUri,
                    targetParentUri = targetParentUri,
                    targetTreeUri = targetTreeUri,
                    fileName = item.fileName,
                    expectedSize = item.sizeBytes
                )
            }

            if (moved) {
                succeeded += item.uriString
            } else {
                failed++
            }
        }

        return BatchOperationSummary(succeededUris = succeeded, failedCount = failed)
    }

    private fun deleteSingle(context: Context, uri: Uri): Boolean {
        try {
            if (DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                return true
            }
        } catch (_: Throwable) {
        }
        return try {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun copyAndDelete(
        context: Context,
        sourceUri: Uri,
        targetParentUri: Uri,
        targetTreeUri: Uri,
        fileName: String,
        expectedSize: Long
    ): Boolean {
        val resolver = context.contentResolver
        var createdUri: Uri? = null
        return try {
            createdUri = try {
                DocumentsContract.createDocument(resolver, targetParentUri, "audio/flac", fileName)
            } catch (_: Throwable) {
                null
            } ?: DocumentFile.fromTreeUri(context, targetTreeUri)
                ?.createFile("audio/flac", fileName)
                ?.uri

            val destUri = createdUri ?: return false
            var copiedBytes = 0L

            resolver.openInputStream(sourceUri)?.use { input ->
                resolver.openOutputStream(destUri)?.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    output.flush()
                } ?: error("Zieldatei nicht beschreibbar")
            } ?: error("Quelldatei nicht lesbar")

            // Quelle nur löschen, wenn die Kopie vollständig ist
            if (copiedBytes <= 0L || (expectedSize > 0L && copiedBytes != expectedSize)) {
                deleteSingle(context, destUri)
                return false
            }

            deleteSingle(context, sourceUri)
        } catch (_: Throwable) {
            createdUri?.let { deleteSingle(context, it) }
            false
        }
    }
}
