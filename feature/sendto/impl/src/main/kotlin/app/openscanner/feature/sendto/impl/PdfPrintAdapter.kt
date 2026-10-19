// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Prints an exported PDF by streaming it to the print service (M1 1.11-11, FR-SND-004).
 *
 * The earlier path loaded the file into a `WebView`, which cannot render a PDF at all and held the Activity in a static
 * field. This is a `PrintDocumentAdapter`: the framework asks for the document's description ([onLayout]) and then for its
 * bytes ([onWrite]), and the file is copied across in blocks - it is never read into memory whole, and a cancel from the
 * print dialog stops the copy.
 *
 * The whole document is written whatever range was asked for, and reported as all pages: a print service that wants fewer
 * picks them itself, which is permitted and is the one thing that cannot print the wrong pages.
 */
class PdfPrintAdapter(
    private val file: File,
    private val name: String,
) : PrintDocumentAdapter() {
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
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(pageCountOf(file))
            .build()
        callback.onLayoutFinished(info, newAttributes != oldAttributes)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val finished = runCatching {
            FileInputStream(file).use { input ->
                FileOutputStream(destination.fileDescriptor).use { output ->
                    PdfPrintCopy.copy(input, output) { cancellationSignal?.isCanceled == true }
                }
            }
        }
        when {
            cancellationSignal?.isCanceled == true -> callback.onWriteCancelled()
            finished.getOrDefault(false) -> callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            else -> callback.onWriteFailed(null)
        }
    }

    private fun pageCountOf(file: File): Int = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { it.pageCount }
        }
    }.getOrDefault(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
}

/** The block copy behind [PdfPrintAdapter], on plain streams so it can be tested without the print framework. */
internal object PdfPrintCopy {
    private const val BLOCK = 64 * 1024

    /**
     * Copies [input] to [output] a block at a time.
     *
     * @return true when everything was copied; false when [cancelled] said stop, in which case nothing more is written.
     */
    fun copy(input: InputStream, output: OutputStream, cancelled: () -> Boolean): Boolean {
        val buffer = ByteArray(BLOCK)
        while (true) {
            if (cancelled()) return false
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
        }
        output.flush()
        return true
    }
}
