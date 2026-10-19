// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.first
import kotlin.time.Instant

/** What a note says about its document, read from the library by id. */
data class ObsidianDocument(
    /** The library's id, written into the frontmatter so a note can be traced back to its document. */
    val id: String,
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
interface ObsidianDocuments {
    suspend fun read(documentId: String?): ObsidianDocument?
}

/** [ObsidianDocuments] over the library's repositories (FR-SND-015). */
@Inject
class ObsidianSource(
    private val documents: DocumentRepository,
    private val tags: TagRepository,
    // Lazy: the OCR engine is heavy to build, and this destination is built whenever the destination list is, even when nothing is sent.
    private val ocr: Lazy<OcrJob>,
) : ObsidianDocuments {
    override suspend fun read(documentId: String?): ObsidianDocument? {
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
        return ObsidianDocument(
            id = document.id.value,
            title = document.title,
            createdAt = document.createdAt,
            docType = document.docType.id,
            pageCount = document.pageCount,
            tags = names,
            text = text.toString(),
        )
    }
}
