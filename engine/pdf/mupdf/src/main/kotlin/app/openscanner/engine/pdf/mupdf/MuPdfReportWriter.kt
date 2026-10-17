// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfReportWriter
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.ReportPage
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Draws report pages and writes them as a PDF through the PDF engine (M2 6.2-04, FR-AI-012).
 *
 * A text page is drawn into a bitmap at twice the point size and written as a JPEG, so the page is a picture for the eye; every line of text
 * is also written as an invisible text layer at the same place, so the report is searchable like the scans. A picture page is a receipt
 * photograph: its JPEG is embedded as it is, on a page the size of the picture fitted to an A4 box.
 */
class MuPdfReportWriter(
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
) : PdfReportWriter {
    override suspend fun write(destination: String, title: String, pages: List<ReportPage>): PdfWriteResult =
        withContext(dispatchers.io) {
            val images = ArrayList<PdfPageImage>(pages.size)
            val layers = ArrayList<List<PdfWord>>(pages.size)
            pages.forEach { page ->
                val picture = page.picture
                if (picture != null) {
                    val (widthPx, heightPx) = JpegSize.of(picture)
                        ?: return@withContext PdfWriteResult.Failed("report_picture_unreadable")
                    val scale = minOf(1f, PAGE_WIDTH / widthPx, PAGE_HEIGHT / heightPx)
                    images += PdfPageImage.Jpeg(
                        bytes = picture,
                        widthPx = widthPx,
                        heightPx = heightPx,
                        widthPt = widthPx * scale,
                        heightPt = heightPx * scale,
                    )
                    layers.add(emptyList())
                } else {
                    val (jpeg, words) = renderText(page)
                    images += PdfPageImage.Jpeg(
                        bytes = jpeg,
                        widthPx = PIXEL_WIDTH,
                        heightPx = PIXEL_HEIGHT,
                        widthPt = PAGE_WIDTH,
                        heightPt = PAGE_HEIGHT,
                    )
                    layers += words
                }
            }
            pdf.write(destination, title, images, layers)
        }

    /** One text page as a JPEG and its text layer. */
    private fun renderText(page: ReportPage): Pair<ByteArray, List<PdfWord>> {
        val bitmap = Bitmap.createBitmap(PIXEL_WIDTH, PIXEL_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
            val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.LTGRAY
                strokeWidth = SCALE.toFloat() * RULE_WIDTH
            }
            val words = ArrayList<PdfWord>(page.texts.size)
            page.texts.forEach { placed ->
                paint.textSize = placed.size * SCALE
                paint.typeface = if (placed.bold) BOLD else REGULAR
                val width = paint.measureText(placed.text) / SCALE
                val left = if (placed.alignRight) placed.x - width else placed.x
                canvas.drawText(placed.text, left * SCALE, placed.baseline * SCALE, paint)
                words += PdfWord(
                    text = placed.text,
                    left = left / PAGE_WIDTH,
                    top = (placed.baseline - placed.size) / PAGE_HEIGHT,
                    right = (left + width) / PAGE_WIDTH,
                    bottom = placed.baseline / PAGE_HEIGHT,
                )
            }
            page.rules.forEach { y ->
                canvas.drawLine(MARGIN * SCALE, y * SCALE, (PAGE_WIDTH - MARGIN) * SCALE, y * SCALE, rulePaint)
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            return out.toByteArray() to words
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val PAGE_WIDTH: Float = 595f
        const val PAGE_HEIGHT: Float = 842f
        const val MARGIN: Float = 48f
        const val SCALE: Int = 2
        const val PIXEL_WIDTH: Int = 595 * SCALE
        const val PIXEL_HEIGHT: Int = 842 * SCALE
        const val JPEG_QUALITY: Int = 92
        const val RULE_WIDTH: Float = 0.6f
        val REGULAR: Typeface = Typeface.DEFAULT
        val BOLD: Typeface = Typeface.DEFAULT_BOLD
    }
}

/**
 * The pixel width and height of a JPEG, read from its frame header, so a picture can be embedded at its own size without decoding it.
 * Null when the bytes are not a JPEG with a frame header.
 */
internal object JpegSize {
    fun of(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < MIN_BYTES || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + FRAME_HEADER_BYTES < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) return null
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xFF) {
                i++
                continue
            }
            val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isFrame) {
                val height = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 6].toInt() and 0xFF)
                val width = ((bytes[i + 7].toInt() and 0xFF) shl 8) or (bytes[i + 8].toInt() and 0xFF)
                return if (width > 0 && height > 0) width to height else null
            }
            val length = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            i += 2 + length
        }
        return null
    }

    private const val MIN_BYTES: Int = 4
    private const val FRAME_HEADER_BYTES: Int = 9
}
