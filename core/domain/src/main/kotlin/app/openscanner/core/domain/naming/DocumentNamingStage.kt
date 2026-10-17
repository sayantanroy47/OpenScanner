// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.MetadataExtractor
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import java.time.LocalDate
import java.util.Locale

/** What the person chose for automatic naming: whether it runs, and the template it uses (FR-AI-003). */
data class NamingPolicy(
    val enabled: Boolean = true,
    val template: String = NamingTemplate.DEFAULT,
)

/**
 * Reads a document's date, issuer and title from its recognised text, and names the document from them (M1 2.3-03, FR-AI-003).
 *
 * It is a stage of the document pipeline, after the text is read, like the stages that read a card or a passport. It is
 * idempotent: the same text and the same template give the same name, so a retry or a second run changes nothing. It is
 * also one-way in the right direction: a document the person has renamed is locked (see [DocumentRepository.rename]), and the
 * write itself refuses a locked row, so a rename made while this runs is never overwritten.
 *
 * A draft is not named: its name is taken when it is saved, and a capture still in progress has no text to name it from.
 */
class DocumentNamingStage(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val fields: ExtractedFieldRepository,
    private val policy: suspend () -> NamingPolicy,
    private val locale: () -> Locale = { Locale.getDefault() },
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    /** Reads [documentId]'s values, keeps them, and names the document. True when its title changed. */
    suspend fun run(documentId: DocumentId): Boolean {
        val document = documents.document(documentId) ?: return false
        if (documents.isDraft(documentId)) return false
        val pages = documents.pages(documentId).mapNotNull { page ->
            ocr.readRecorded(page)?.let { ExtractionPage(page.id.value, page.index, it) }
        }
        val extraction = MetadataExtractor.extract(pages, locale(), today())
        fields.replace(documentId, extraction.fields.values)
        val chosen = policy()
        if (!chosen.enabled || document.titleLocked) return false
        val facts = NamingFacts(
            date = extraction.date,
            issuer = extraction.issuer,
            title = extraction.title,
            firstLine = extraction.firstLine,
        )
        val name = NamingTemplate.render(
            template = chosen.template,
            facts = facts,
            locale = locale(),
            takenTitles = documents.liveTitlesExcept(documentId),
        ) ?: return false
        if (name == document.title) return false
        return documents.nameAutomatically(documentId, name)
    }
}
