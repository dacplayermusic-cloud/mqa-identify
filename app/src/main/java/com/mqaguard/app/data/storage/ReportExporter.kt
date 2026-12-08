package com.mqaguard.app.data.storage

import android.content.Context
import android.net.Uri
import com.mqaguard.app.domain.model.MqaScanResult
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(val extension: String, val mimeType: String) {
    TXT("txt", "text/plain"),
    CSV("csv", "text/csv")
}

object ReportExporter {

    fun writeReport(
        context: Context,
        targetUri: Uri,
        results: List<MqaScanResult>,
        format: ExportFormat,
        scannedFlacCount: Int
    ): Boolean {
        val content = when (format) {
            ExportFormat.TXT -> buildTextReport(results, scannedFlacCount)
            ExportFormat.CSV -> buildCsvReport(results)
        }

        return try {
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
                    writer.write(content)
                    writer.flush()
                }
            } != null
        } catch (_: Throwable) {
            false
        }
    }

    fun buildTextReport(results: List<MqaScanResult>, scannedFlacCount: Int): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date())
        return buildString {
            appendLine("MQA Guard – Scan-Bericht")
            appendLine("Erstellt am: $timestamp")
            appendLine("Gescannte FLAC-Dateien: $scannedFlacCount")
            appendLine("Gefundene MQA-Dateien: ${results.size}")
            appendLine("=".repeat(64))
            appendLine()

            if (results.isEmpty()) {
                appendLine("Keine MQA-Dateien gefunden.")
            } else {
                results.forEachIndexed { index, item ->
                    appendLine("${index + 1}. ${item.fileName}")
                    appendLine("   Ordner: ${item.folderPath}")
                    appendLine("   Typ: ${item.mqaType.displayName}")
                    appendLine("   Audio: ${item.audioInfo.formatSummary()} (${item.audioInfo.channels} Ch)")
                    appendLine("   Größe: ${formatFileSize(item.sizeBytes)}")
                    val methodDetail = buildString {
                        append(item.detectionMethod.displayName)
                        item.detectedBitPosition?.let { append(" (Bit $it)") }
                        item.tagEvidence?.let { append(" [$it]") }
                    }
                    appendLine("   Erkennung: $methodDetail")
                    item.originalSampleRateHz?.let { orig ->
                        appendLine("   MQA Original-Samplerate: ${orig / 1000.0} kHz")
                    }
                    appendLine()
                }
            }
        }
    }

    fun buildCsvReport(results: List<MqaScanResult>): String {
        return buildString {
            // UTF-8 BOM für saubere Umlaut-Darstellung in Excel
            append('\uFEFF')
            appendLine("Dateiname,Ordnerpfad,Dateigroesse_Bytes,Dateigroesse,MQA_Typ,Bittiefe,Samplerate_Hz,Kanaele,Erkennungsmethode,Bit_Position,Tag_Nachweis,Original_Samplerate_Hz,URI")
            for (item in results) {
                val row = listOf(
                    item.fileName,
                    item.folderPath,
                    item.sizeBytes.toString(),
                    formatFileSize(item.sizeBytes),
                    item.mqaType.displayName,
                    item.audioInfo.bitsPerSample.toString(),
                    item.audioInfo.sampleRateHz.toString(),
                    item.audioInfo.channels.toString(),
                    item.detectionMethod.displayName,
                    item.detectedBitPosition?.toString() ?: "",
                    item.tagEvidence ?: "",
                    item.originalSampleRateHz?.toString() ?: "",
                    item.uriString
                ).joinToString(",") { escapeCsv(it) }
                appendLine(row)
            }
        }
    }

    private fun escapeCsv(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        return if (needsQuotes) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }
}
