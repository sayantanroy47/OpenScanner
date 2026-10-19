// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.Inject

/** The recognised text of a document, by its library id, for the message that goes with the file. */
interface SlackDocuments {
    /** Every page's text in reading order, one blank line between pages. Empty when the document has none, or is not in the library. */
    suspend fun textOf(documentId: String?): String
}

/** [SlackDocuments] over the library's repository and the OCR store (FR-SND-014). */
@Inject
class SlackSource(
    private val documents: DocumentRepository,
    // Lazy: the OCR engine is heavy to build, and this is built with the destination list even when nothing is sent.
    private val ocr: Lazy<OcrJob>,
) : SlackDocuments {
    override suspend fun textOf(documentId: String?): String {
        if (documentId.isNullOrBlank()) return ""
        val id = DocumentId(documentId)
        if (documents.document(id) == null) return ""
        val text = StringBuilder()
        for (page in documents.pages(id)) {
            val words = ocr.value.textOf(page)
            if (words.isBlank()) continue
            if (text.isNotEmpty()) text.append("\n\n")
            text.append(words)
        }
        return text.toString()
    }
}
