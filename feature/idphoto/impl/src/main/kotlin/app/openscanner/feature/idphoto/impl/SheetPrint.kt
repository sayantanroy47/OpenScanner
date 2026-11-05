// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import app.openscanner.core.domain.idphoto.PrintSheet
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * The print sheet to a printer at its true size (M1 1.20-02): a one-page PDF exactly the sheet's size in points, with the sheet's
 * picture filling it, so a 35 x 45 mm copy prints at 35 x 45 mm on paper of the same size. The print dialog chooses the printer
 * and its paper; on paper of another size the framework scales it, which the screen's note about the sheet size warns of.
 */
internal object SheetPrint {
    fun print(context: Context, sheetJpeg: File, sheet: PrintSheet.Sheet, name: String) {
        val manager = context.getSystemService(PrintManager::class.java) ?: return
        val media = when (sheet) {
            PrintSheet.Sheet.A4 -> PrintAttributes.MediaSize.ISO_A4
            PrintSheet.Sheet.LETTER -> PrintAttributes.MediaSize.NA_LETTER
            PrintSheet.Sheet.FOUR_BY_SIX -> PrintAttributes.MediaSize.NA_INDEX_4X6
            PrintSheet.Sheet.FIVE_BY_SEVEN -> PrintAttributes.MediaSize("os_5x7", "5 x 7 in", FIVE_MILS, SEVEN_MILS)
        }
        val attributes = PrintAttributes.Builder()
            .setMediaSize(media)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        manager.print(name, Adapter(sheetJpeg, sheet, name), attributes)
    }

    /** Writes the PDF when the framework asks for it, from the sheet's picture. */
    private class Adapter(private val jpeg: File, private val sheet: PrintSheet.Sheet, private val name: String) :
        PrintDocumentAdapter() {
        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal?,
            callback: LayoutResultCallback,
            extras: Bundle?,
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(name)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO)
                .setPageCount(1)
                .build()
            callback.onLayoutFinished(info, newAttributes != oldAttributes)
        }

        /**
         * The framework calls this on the main thread, and an A4 sheet at 300 dpi is a 35 MB bitmap to decode and compress, so
         * the work runs on a thread of its own; the callback may be answered from any thread.
         */
        override fun onWrite(
            pages: Array<out PageRange>?,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal?,
            callback: WriteResultCallback,
        ) {
            thread(name = "IdPhotoSheetPrint") {
                val written = runCatching {
                    FileOutputStream(destination.fileDescriptor).use { out -> writePdf(jpeg, sheet, out) }
                }
                when {
                    cancellationSignal?.isCanceled == true -> callback.onWriteCancelled()
                    written.isSuccess -> callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    else -> callback.onWriteFailed(null)
                }
            }
        }
    }

    /**
     * The sheet's page in PDF points, to the nearest point: A4 is 595 x 842. Cutting the fraction off made it 841 points tall,
     * so the picture was squeezed 0.1 % on one axis only and the page no longer matched the A4 paper it was sent to.
     */
    internal fun pagePoints(sheet: PrintSheet.Sheet): Pair<Int, Int> =
        (sheet.widthMm / MM_PER_INCH * POINTS_PER_INCH).roundToInt() to
            (sheet.heightMm / MM_PER_INCH * POINTS_PER_INCH).roundToInt()

    /** The sheet as a one-page PDF of its true size. */
    fun writePdf(jpeg: File, sheet: PrintSheet.Sheet, out: java.io.OutputStream) {
        val (width, height) = pagePoints(sheet)
        val bitmap = BitmapFactory.decodeFile(jpeg.absolutePath) ?: error("The sheet could not be read")
        val pdf = PdfDocument()
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, 1).create())
            val whole = RectF(0f, 0f, width.toFloat(), height.toFloat())
            page.canvas.drawBitmap(bitmap, null, whole, Paint(Paint.FILTER_BITMAP_FLAG))
            pdf.finishPage(page)
            pdf.writeTo(out)
        } finally {
            pdf.close()
            bitmap.recycle()
        }
    }

    private const val FIVE_MILS = 5000
    private const val SEVEN_MILS = 7000
    private const val MM_PER_INCH = 25.4f
    private const val POINTS_PER_INCH = 72f
}
