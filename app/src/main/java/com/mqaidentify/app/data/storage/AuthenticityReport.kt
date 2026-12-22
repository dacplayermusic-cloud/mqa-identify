package com.mqaidentify.app.data.storage

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.mqaidentify.app.R
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AuthenticityReportRow(
    val fileName: String,
    val folderPath: String,
    val verdictLabel: String,
    val verdictColor: Int,
    val reasons: List<String>
)

/** A4-PDF mit den verdächtigen und unechten Dateien der Echtheitsprüfung. */
object AuthenticityReport {

    fun writePdf(
        context: Context,
        rows: List<AuthenticityReportRow>,
        checkedCount: Int,
        suspiciousCount: Int,
        fakeCount: Int,
        folderLabel: String?,
        out: OutputStream
    ) {
        val pageWidth = 595
        val pageHeight = 842
        val left = 40f
        val right = pageWidth - 40f
        val bottom = pageHeight - 56f
        val textLeft = left + 16f
        val textWidth = right - textLeft

        val accent = Color.rgb(0, 105, 120)
        val dark = Color.rgb(28, 32, 40)
        val grey = Color.rgb(110, 116, 126)
        val lineColor = Color.rgb(222, 226, 230)

        fun paintOf(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val titlePaint = paintOf(20f, accent, bold = true)
        val bigPaint = paintOf(13f, dark, bold = true)
        val namePaint = paintOf(10f, dark, bold = true)
        val smallPaint = paintOf(8f, grey)
        val folderPaint = paintOf(8.5f, grey)
        val reasonPaint = paintOf(8.5f, dark)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val separator = Paint().apply { color = lineColor; strokeWidth = 0.8f }

        fun fit(text: String, paint: Paint, width: Float): String {
            if (paint.measureText(text) <= width) return text
            val count = paint.breakText(text, true, width - paint.measureText("…"), null)
            return text.take(count) + "…"
        }

        fun wrap(text: String, paint: Paint, width: Float): List<String> {
            val lines = mutableListOf<String>()
            var rest = text
            while (rest.isNotEmpty()) {
                val n = paint.breakText(rest, true, width, null)
                if (n <= 0) break
                var cut = n
                if (n < rest.length) {
                    val space = rest.lastIndexOf(' ', n - 1)
                    if (space > 0) cut = space + 1
                }
                lines += rest.substring(0, cut).trimEnd()
                rest = rest.substring(cut)
            }
            return lines
        }

        val document = PdfDocument()
        try {
            var pageNumber = 0
            var page: PdfDocument.Page? = null
            var y = 0f

            fun finishPage() {
                page?.let {
                    it.canvas.drawText("MQA Identify", left, pageHeight - 30f, smallPaint)
                    val label = context.getString(R.string.report_page, pageNumber)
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
            canvas.drawText(context.getString(R.string.auth_report_title), left, y + 6f, titlePaint)
            y += 30f
            val timestamp = SimpleDateFormat(context.getString(R.string.report_date_pattern), Locale.getDefault()).format(Date())
            canvas.drawText(context.getString(R.string.report_created, timestamp), left, y, smallPaint)
            y += 12f
            if (!folderLabel.isNullOrBlank()) {
                canvas.drawText(fit(folderLabel, smallPaint, right - left), left, y, smallPaint)
                y += 12f
            }
            y += 8f
            canvas.drawText(
                context.getString(R.string.auth_report_summary, checkedCount, suspiciousCount, fakeCount),
                left, y, bigPaint
            )
            y += 22f

            for (row in rows) {
                val reasonLines = row.reasons.flatMap { wrap(it, reasonPaint, textWidth) }
                val height = 14f + 12f + 13f + reasonLines.size * 11.5f + 10f
                if (y + height > bottom) {
                    canvas = newPage()
                }
                dotPaint.color = row.verdictColor
                canvas.drawCircle(left + 5f, y - 3f, 4f, dotPaint)
                canvas.drawText(fit(row.fileName, namePaint, textWidth), textLeft, y, namePaint)
                y += 12f
                canvas.drawText(fit(row.folderPath, folderPaint, textWidth), textLeft, y, folderPaint)
                y += 13f
                val verdictPaint = paintOf(9f, row.verdictColor, bold = true)
                canvas.drawText(row.verdictLabel, textLeft, y, verdictPaint)
                y += 12f
                for (line in reasonLines) {
                    canvas.drawText(line, textLeft, y, reasonPaint)
                    y += 11.5f
                }
                y += 4f
                canvas.drawLine(left, y, right, y, separator)
                y += 14f
            }

            finishPage()
            document.writeTo(out)
        } finally {
            document.close()
        }
    }
}
