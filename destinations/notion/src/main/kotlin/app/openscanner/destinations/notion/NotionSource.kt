// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlin.time.Instant

/** What a Notion page says about its document, read from the library by id. */
data class NotionDocument(
    val title: String,
    val createdAt: Instant,
    /** The document type's id, such as `receipt`. */
    val docType: String,
    val pageCount: Int,
    val tags: List<String>,
    /** The recognised text of every page, in reading order, one blank line between pages. Empty when there is none. */
    val text: String,
)

/** The document a send is about, by its library id. Null when there is none, or it was deleted meanwhile. */
interface NotionDocuments {
    suspend fun read(documentId: String?): NotionDocument?
}

/** [NotionDocuments] over the library's repositories (FR-SND-014). */
@Inject
class NotionSource(
    private val documents: DocumentRepository,
    private val tags: TagRepository,
    // Lazy: the OCR engine is heavy to build, and this is built with the destination list even when nothing is sent.
    private val ocr: Lazy<OcrJob>,
) : NotionDocuments {
    override suspend fun read(documentId: String?): NotionDocument? {
        if (documentId.isNullOrBlank()) return null
        val document = documents.document(DocumentId(documentId)) ?: return null
        val names = tags.observeOf(document.id).first().map { it.name }
        val text = StringBuilder()
        for (page in documents.pages(document.id)) {
            val words = ocr.value.textOf(page)
            if (words.isBlank()) continue
            if (text.isNotEmpty()) text.append("\n\n")
            text.append(words)
        }
        return NotionDocument(
            title = document.title,
            createdAt = document.createdAt,
            docType = document.docType.id,
            pageCount = document.pageCount,
            tags = names,
            text = text.toString(),
        )
    }
}
