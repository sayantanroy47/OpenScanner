// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID
import kotlin.math.roundToLong

/**
 * A measurement the writer could not make, for example because the storage is full. The actions that predict a size catch it and
 * report [reasonKey] as their failure, so a full disk never reaches the screen as a crash.
 */
class SizePredictionException(val reasonKey: String, cause: Throwable?) :
    IllegalStateException("the size prediction failed: $reasonKey", cause)

/**
 * Predicts the size of a PDF before it is written (FR-PDF-004: "predicted size shown before export", within ±15 %).
 *
 * The prediction is measured, not modelled. The real writer produces a one-page file and a few-page file from sample pages
 * at the setting in question. A PDF's size is a fixed cost (the file structure, shared fonts) plus a cost per page, so a line
 * through the two measurements, extended to every page, gives the whole file's size. Pages are sampled evenly, so a file whose
 * first pages are text and last pages are photographs is still measured on both kinds.
 *
 * The scratch files are written beside [scratchDirectory] and deleted straight away; nothing from a prediction reaches the
 * library.
 */
class PdfSizePredictor(
    private val editor: PdfEditor,
    private val scratchDirectory: File,
) {
    /**
     * The predicted size of the file that [source]'s pages make, written with [title] and [compression] (null for no
     * recompression). A source with no pages predicts zero.
     */
    suspend fun predict(
        source: PdfSource,
        title: String,
        compression: PdfCompression?,
        /** Told how many of the measurements are made, one file at a time; the last call is total of total. */
        onProgress: PageProgress? = null,
    ): Long {
        val count = source.pages.size
        if (count == 0) return 0L
        val sampleCount = minOf(SAMPLE_PAGES, count)
        // One file of a page is measured, then, for a longer source, the file of the sample pages.
        val total = if (count == 1) 1 else 1 + sampleCount
        onProgress?.invoke(0, total)
        val one = measure(source, listOf(source.pages[count / 2]), title, compression)
        onProgress?.invoke(1, total)
        if (count == 1) return one
        val sampled = (0 until sampleCount).map { source.pages[it * count / sampleCount] }
        val many = measure(source, sampled, title, compression)
        onProgress?.invoke(total, total)
        val slope = (many - one).toDouble() / (sampleCount - 1)
        if (slope <= 0.0) return (many.toDouble() * count / sampleCount).roundToLong()
        return (one + slope * (count - 1)).roundToLong().coerceAtLeast(one)
    }

    private suspend fun measure(
        source: PdfSource,
        pages: List<PdfSourcePage>,
        title: String,
        compression: PdfCompression?,
    ): Long {
        scratchDirectory.mkdirs()
        val target = File(scratchDirectory, "predict-${UUID.randomUUID()}.pdf")
        // A Stop between measurements is taken here, so no further scratch file is written after it.
        currentCoroutineContext().ensureActive()
        try {
            val result = editor.assemble(
                PdfAssembly(
                    destination = target.absolutePath,
                    title = title,
                    sources = listOf(PdfSource(source.path, source.password, pages)),
                    compression = compression,
                ),
            )
            return when (result) {
                is PdfWriteResult.Written -> result.sizeBytes
                is PdfWriteResult.Failed -> throw SizePredictionException(result.reasonKey, result.cause)
            }
        } finally {
            target.delete()
        }
    }

    private companion object {
        /** Enough pages to see a trend across a document, few enough to predict a long one quickly. */
        const val SAMPLE_PAGES = 4
    }
}
