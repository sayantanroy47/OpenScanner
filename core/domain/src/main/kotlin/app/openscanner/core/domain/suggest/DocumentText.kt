// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.learn.Tokenizer
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import java.util.Locale

/**
 * The recognised text of a document, page by page, as the suggestion stages and the inbox read it (M6 6.1).
 *
 * It reads only what OCR recorded, the same way the naming stage does, so a suggestion is always about text that is on the page.
 */
class DocumentText(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
) {
    /** The pages of [documentId] that have recorded text, in page order. */
    suspend fun pages(documentId: DocumentId): List<ExtractionPage> =
        documents.pages(documentId).mapNotNull { page ->
            ocr.readRecorded(page)?.let { ExtractionPage(page.id.value, page.index, it) }
        }.sortedBy { it.pageIndex }

    /** The text of every page, one line per recognised line, in page order. */
    fun joined(pages: List<ExtractionPage>): String = pages.joinToString("\n") { it.text.text }

    /**
     * The tokens the personal classifier compares a document on: its words, and its issuer as one token when one was read. The
     * issuer is passed in because the caller has already read it.
     */
    fun tokens(pages: List<ExtractionPage>, issuerKey: String?): List<String> =
        Tokenizer.tokens(joined(pages)) + listOfNotNull(issuerKey?.takeIf { it.isNotEmpty() }?.let(Tokenizer::issuerToken))
}

/**
 * Finds where [needle] is written on the pages: the line that holds it, and that line's box, which is the source crop of a suggestion.
 * Spaces are ignored on both sides, because an IBAN is printed in groups. Null when no line holds it.
 */
internal fun locate(pages: List<ExtractionPage>, needle: String): Evidence? {
    val wanted = needle.filterNot { it == ' ' }.uppercase(Locale.ROOT)
    if (wanted.isEmpty()) return null
    for (page in pages.sortedBy { it.pageIndex }) {
        for (line in page.text.lines) {
            val text = line.text.filterNot { it == ' ' }.uppercase(Locale.ROOT)
            if (!text.contains(wanted)) continue
            val boxes = line.words.filter { it.hasUsableBox }.map { it.bounds }
            if (boxes.isEmpty()) continue
            val box = PageBox(
                left = boxes.minOf { it[0] },
                top = boxes.minOf { it[1] },
                right = boxes.maxOf { it[2] },
                bottom = boxes.maxOf { it[3] },
            )
            return Evidence(pageId = page.pageId, pageIndex = page.pageIndex, box = box)
        }
    }
    return null
}
