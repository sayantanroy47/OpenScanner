// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.structure.toPdfPageText
import app.openscanner.engine.pdf.text.GarbledTextDetector
import app.openscanner.engine.pdf.text.TextLayerState
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The OCR text of a page whose own text is unusable, for the viewer (M3 5.2, FR-OCR-008).
 *
 * [replacement] answers only for a page the [GarbledTextDetector] calls garbled. It renders the page, reads it with the active
 * recogniser, and keeps the result in a small cache, so search and selection on the same page read it once. A page that cannot
 * be rendered or read, or a device with no recogniser, gets no replacement: the page keeps its own text, and nothing is invented.
 */
class GarbledPageFallback(
    private val dispatchers: AppDispatchers,
    private val rasterizer: DocumentRasterizer,
    private val recognizers: RecognizerRegistry,
) {
    private val mutex = Mutex()
    private val cache = object : LinkedHashMap<String, PdfPageText>(CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PdfPageText>?): Boolean = size > CACHE_ENTRIES
    }

    /** The replacement text of page [index] of [file], or null when the page's own text is usable or cannot be replaced. */
    suspend fun replacement(file: File, index: Int, original: PdfPageText, pageSize: PdfSize): PdfPageText? {
        if (GarbledTextDetector.stateOf(original) != TextLayerState.GARBLED) return null
        val key = "${file.absolutePath}#$index#${pageSize.width}x${pageSize.height}"
        mutex.withLock { cache[key] }?.let { return it }
        val recognizer = recognizers.active() ?: return null
        val read = withContext(dispatchers.io) { read(file, index, recognizer) } ?: return null
        val text = read.toPdfPageText(pageSize)
        mutex.withLock { cache[key] = text }
        return text
    }

    private suspend fun read(file: File, index: Int, recognizer: TextRecognizer): app.openscanner.engine.ocr.OcrPageResult? {
        return try {
            val picture = rasterizer.render(file, index, OCR_DPI, OCR_MAX_EDGE_PX) ?: return null
            when (val outcome = recognizer.recognize(OcrRequest(jpeg = picture.jpeg, pageId = index.toString(), languageTags = listOf(Locale.getDefault().toLanguageTag())))) {
                is OcrOutcome.Recognised -> outcome.result
                else -> null
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            null
        }
    }

    private companion object {
        const val CACHE_ENTRIES = 32
        const val OCR_DPI = 300
        const val OCR_MAX_EDGE_PX = 3400
    }
}

/**
 * A document whose garbled pages read their OCR text instead (M3 5.2, FR-OCR-008). Everything else is the wrapped document: the
 * pages, outline, links and tiles are its own. [onReplaced] is told each page whose text was replaced, so the viewer can say so.
 */
class FallbackPdfDocument(
    private val delegate: PdfDocument,
    private val file: File,
    private val fallback: GarbledPageFallback,
    private val onReplaced: (Int) -> Unit = {},
) : PdfDocument {
    override val pageCount: Int get() = delegate.pageCount

    override suspend fun pageSize(index: Int): PdfSize = delegate.pageSize(index)

    override suspend fun pageLabel(index: Int): String = delegate.pageLabel(index)

    override suspend fun outline(): List<PdfOutlineItem> = delegate.outline()

    override suspend fun links(index: Int): List<PdfLink> = delegate.links(index)

    override suspend fun renderTile(request: TileRequest): RenderedTile? = delegate.renderTile(request)

    override suspend fun pageText(index: Int): PdfPageText {
        val original = delegate.pageText(index)
        val replacement = fallback.replacement(file, index, original, delegate.pageSize(index)) ?: return original
        onReplaced(index)
        // The pictures stay where they were: the reading themes still need them after the text is replaced.
        return PdfPageText(replacement.codePoints, replacement.boxes, original.images)
    }

    override suspend fun close() = delegate.close()
}
