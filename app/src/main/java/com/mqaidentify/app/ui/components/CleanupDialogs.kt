package com.mqaidentify.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.mqaidentify.app.data.storage.ReportExporter

@Composable
fun DeleteConfirmDialog(
    selectedCount: Int,
    totalBytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val sizeText = ReportExporter.formatFileSize(totalBytes)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Endgültig löschen?") },
        text = {
            Text(
                "Möchtest du $selectedCount ausgewählte MQA-FLAC-Datei(en) " +
                    "($sizeText) unwiderruflich vom Gerät löschen?"
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text("Endgültig löschen")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen")
            }
        }
    )
}
