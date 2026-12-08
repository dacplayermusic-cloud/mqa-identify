package com.mqaidentify.app.data.storage

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ExportFormat(val extension: String, val mimeType: String) {
    TXT("txt", "text/plain"),
    CSV("csv", "text/csv"),
    PDF("pdf", "application/pdf")
}

object ReportExporter {

    fun writeReport(
        context: Context,
        targetUri: Uri,
        results: List<MqaScanResult>,
        format: ExportFormat,
        scannedFlacCount: Int
    ): Boolean {
        return try {
            val content = when (format) {
                ExportFormat.TXT -> buildTextReport(results, scannedFlacCount)
                ExportFormat.PDF -> "" // eigenes Layout in writePdf
                ExportFormat.CSV -> buildCsvReport(results)
            }

            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                if (format == ExportFormat.PDF) {
                    writePdf(results, scannedFlacCount, out)
                } else {
                    OutputStreamWriter(out, StandardCharsets.UTF_8).use { writer ->
                        writer.write(content)
                        writer.flush()
                    }
                }
            } != null
        } catch (_: Throwable) {
            false
        }
    }

    /** Mehrseitiges A4-PDF (595 x 842 pt): Zusammenfassung, Tabelle je Ordner, Seitenzahlen. */
    private fun writePdf(results: List<MqaScanResult>, scannedFlacCount: Int, out: OutputStream) {
        val pageWidth = 595
        val pageHeight = 842
        val left = 40f
        val right = pageWidth - 40f
        val bottom = pageHeight - 56f
        val rowHeight = 17f
        val columns = listOf("#", "Titel", "Typ", "Format", "Original", "Erkennung", "Größe")
        val widths = floatArrayOf(22f, 181f, 62f, 90f, 48f, 62f, 50f)

        val accent = Color.rgb(0, 105, 120)
        val dark = Color.rgb(28, 32, 40)
        val grey = Color.rgb(110, 116, 126)
        val light = Color.rgb(243, 245, 247)

        fun paintOf(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val titlePaint = paintOf(20f, accent, bold = true)
        val bigPaint = paintOf(16f, dark, bold = true)
        val groupPaint = paintOf(11f, dark, bold = true)
        val headPaint = paintOf(8f, grey, bold = true)
        val cellPaint = paintOf(8.5f, dark)
        val smallPaint = paintOf(8f, grey)
        val fillPaint = Paint().apply { color = light }
        val linePaint = Paint().apply { color = accent; strokeWidth = 1.5f }

        fun fit(text: String, paint: Paint, width: Float): String {
            if (paint.measureText(text) <= width) return text
            val count = paint.breakText(text, true, width - paint.measureText("…"), null)
            return text.take(count) + "…"
        }

        val document = PdfDocument()
        try {
            var pageNumber = 0
            var page: PdfDocument.Page? = null
            var y = 0f

            fun finishPage() {
                page?.let {
                    it.canvas.drawText("MQA Identify", left, pageHeight - 30f, smallPaint)
                    val label = "Seite $pageNumber"
                    it.canvas.drawText(label, right - smallPaint.measureText(label), pageHeight - 30f, smallPaint)
                    document.finishPage(it)
                }
                page = null
            }

            fun newPage(): Canvas {
                finishPage()
                pageNumber++
                val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                val next = document.startPage(info)
                page = next
                y = 50f
                return next.canvas
            }

            var canvas = newPage()

            // Kopf mit Zusammenfassung
            canvas.drawText("MQA Identify – Scan-Bericht", left, y + 6f, titlePaint)
            val timestamp = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date())
            canvas.drawText("Erstellt am $timestamp", left, y + 22f, smallPaint)
            canvas.drawLine(left, y + 32f, right, y + 32f, linePaint)
            y += 44f

            val summary = listOf(
                "FLAC gescannt" to scannedFlacCount.toString(),
                "MQA" to results.count { it.mqaType == MqaType.MQA }.toString(),
                "MQA Studio" to results.count { it.mqaType == MqaType.MQA_STUDIO }.toString(),
                "Größe der Treffer" to formatFileSize(results.sumOf { it.sizeBytes })
            )
            val boxWidth = (right - left) / summary.size
            summary.forEachIndexed { index, (label, value) ->
                val x = left + index * boxWidth
                canvas.drawRect(x, y, x + boxWidth - 6f, y + 44f, fillPaint)
                canvas.drawText(value, x + 8f, y + 22f, bigPaint)
                canvas.drawText(label, x + 8f, y + 36f, smallPaint)
            }
            y += 68f

            fun drawRow(values: List<String>, paint: Paint) {
                var x = left
                values.forEachIndexed { index, value ->
                    canvas.drawText(fit(value, paint, widths[index] - 6f), x + 3f, y + 11.5f, paint)
                    x += widths[index]
                }
                y += rowHeight
            }

            fun drawGroupHeader(title: String) {
                canvas.drawText(fit(title, groupPaint, right - left), left, y + 10f, groupPaint)
                y += 18f
                drawRow(columns, headPaint)
            }

            if (results.isEmpty()) {
                canvas.drawText("Keine MQA-Dateien gefunden.", left, y, cellPaint)
            }

            var number = 0
            results.groupBy { it.folderPath }.forEach { (folder, items) ->
                val title = "$folder  (${items.size} Titel, ${formatFileSize(items.sumOf { it.sizeBytes })})"
                // Ordnerüberschrift nie allein am Seitenende
                if (y + 18f + 3 * rowHeight > bottom) canvas = newPage()
                drawGroupHeader(title)
                items.forEachIndexed { index, item ->
                    if (y + rowHeight > bottom) {
                        canvas = newPage()
                        drawGroupHeader("$folder (Fortsetzung)")
                    }
                    if (index % 2 == 0) canvas.drawRect(left, y, right, y + rowHeight, fillPaint)
                    number++
                    drawRow(
                        listOf(
                            number.toString(),
                            item.fileName.removeSuffix(".flac"),
                            item.mqaType.displayName,
                            item.audioInfo.formatSummary(),
                            item.originalSampleRateHz?.let { "${it / 1000.0} kHz" } ?: "–",
                            item.detectionMethod.displayName,
                            formatFileSize(item.sizeBytes)
                        ),
                        cellPaint
                    )
                }
                y += 16f
            }

            finishPage()
            document.writeTo(out)
        } finally {
            document.close()
        }
    }

    fun buildTextReport(results: List<MqaScanResult>, scannedFlacCount: Int): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.GERMANY).format(Date())
        return buildString {
            appendLine("MQA Identify – Scan-Bericht")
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
