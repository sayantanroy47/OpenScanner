// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import app.openscanner.core.domain.stack.QrEncoder
import app.openscanner.core.domain.stack.SeparatorReader
import java.io.File
import java.util.Locale

/**
 * A sheet of numbered ASN labels to print and stick on paper documents (M1 1.16-03): forty to an A4 page, four across and ten
 * down, the size of the common 48.5 x 25.4 mm label sheets. Each carries a QR code reading `ASN00042` and the number in words
 * beside it; a page scanned with one on it gets that number, as a separator sheet with one does.
 */
internal object AsnLabelsPdf {
    /** Four across, ten down. */
    const val PER_SHEET = 40

    /** The sheet of labels [first] to [first] + [PER_SHEET] - 1, in the export cache. */
    fun write(context: Context, first: Long): File {
        val folder = File(context.cacheDir, "export").apply { mkdirs() }
        val target = File(folder, "openscanner-asn-labels-${SeparatorReader.asnLabel(first)}.pdf")
        val pdf = PdfDocument()
        try {
            val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT.toInt(), PAGE_HEIGHT_PT.toInt(), 1).create()
            val page = pdf.startPage(info)
            draw(page.canvas, first)
            pdf.finishPage(page)
            target.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
        return target
    }

    private fun draw(canvas: Canvas, first: Long) {
        val black = Paint().apply { color = Color.BLACK }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = TEXT_SIZE
        }
        // The label's own size, not the page shared out: ten rows of 25.4 mm stickers drift off a sheet whose rows are
        // anything else, by the last row most of a centimetre.
        val labelWidth = LABEL_WIDTH_PT
        val labelHeight = LABEL_HEIGHT_PT
        for (index in 0 until PER_SHEET) {
            val number = first + index
            val left = MARGIN_X + (index % COLUMNS) * labelWidth
            val top = MARGIN_Y + (index / COLUMNS) * labelHeight
            val label = SeparatorReader.asnLabel(number)
            val code = QrEncoder.encode(label, QrEncoder.Ecc.M)
            val side = labelHeight - 2 * PADDING
            val module = side / (code.size + 2 * QUIET)
            val x0 = left + PADDING + QUIET * module
            val y0 = top + PADDING + QUIET * module
            for (my in 0 until code.size) {
                for (mx in 0 until code.size) {
                    if (!code[mx, my]) continue
                    val x = x0 + mx * module
                    val y = y0 + my * module
                    canvas.drawRect(x, y, x + module, y + module, black)
                }
            }
            canvas.drawText("ASN", left + PADDING + side + GAP, top + labelHeight / 2f - TEXT_SIZE / 2, text)
            val textX = left + PADDING + side + GAP
            // Latin digits whatever the phone's language: the label is matched by eye against the code's ASN00042.
            canvas.drawText(String.format(Locale.ROOT, "%05d", number), textX, top + labelHeight / 2f + TEXT_SIZE, text)
        }
    }

    private const val COLUMNS = 4
    private const val ROWS = 10
    private const val PAGE_WIDTH_PT = 595f
    private const val PAGE_HEIGHT_PT = 842f
    private const val POINTS_PER_MM = 72f / 25.4f

    /** One label of the common 48.5 x 25.4 mm sheet, in points. */
    private const val LABEL_WIDTH_PT = 48.5f * POINTS_PER_MM
    private const val LABEL_HEIGHT_PT = 25.4f * POINTS_PER_MM

    /** The grid centred on the page, as the label sheets are. */
    private const val MARGIN_X = (PAGE_WIDTH_PT - COLUMNS * LABEL_WIDTH_PT) / 2f
    private const val MARGIN_Y = (PAGE_HEIGHT_PT - ROWS * LABEL_HEIGHT_PT) / 2f
    private const val PADDING = 8f
    private const val GAP = 6f
    private const val QUIET = 1
    private const val TEXT_SIZE = 11f
}
