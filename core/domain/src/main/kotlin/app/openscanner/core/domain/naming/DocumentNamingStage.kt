// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.Extraction
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.MetadataExtractor
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.suggest.ChangeSource
import app.openscanner.core.domain.suggest.Evidence
import app.openscanner.core.domain.suggest.Proposal
import app.openscanner.core.domain.suggest.Reason
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionPolicy
import app.openscanner.core.domain.suggest.SuggestionRepository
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
 * M6 6.1: a name is applied on its own only when every value it is built from was read at or above
 * [SuggestionPolicy.AUTO_APPLY]. When a less certain value changes the name, the name waits in the inbox as a `NAME` suggestion
 * with the value it was read from, and the document keeps its title until the person accepts it (FR-AI-002). An automatic rename is
 * recorded in the history with the title it replaced, so it can be undone (NFR-AI-003).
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
    /** The inbox and the history; null in a test that is not about them, which then names without recording. */
    private val suggestions: SuggestionRepository? = null,
) {
    /** Reads [documentId]'s values, keeps them, and names the document. True when its title changed. */
    suspend fun run(documentId: DocumentId): Boolean {
        if (documents.isDraft(documentId)) return false
        val pages = documents.pages(documentId).mapNotNull { page ->
            ocr.readRecorded(page)?.let { ExtractionPage(page.id.value, page.index, it) }
        }
        return name(documentId, pages, mayRename = true)
    }

    /**
     * Reads [documentId]'s values from [pages] given here rather than from recognised page records, and names it: a PDF document's own
     * text, which has no page records (A9-D02). [mayRename] false keeps the values and leaves the title, as for a file name the person
     * chose. True when the title changed.
     */
    suspend fun runOnText(documentId: DocumentId, pages: List<ExtractionPage>, mayRename: Boolean): Boolean {
        if (documents.isDraft(documentId)) return false
        return name(documentId, pages, mayRename)
    }

    private suspend fun name(documentId: DocumentId, pages: List<ExtractionPage>, mayRename: Boolean): Boolean {
        val document = documents.document(documentId) ?: return false
        val read = MetadataExtractor.extract(pages, locale(), today())
        // A value the person accepted or corrected is settled at SETTLED_CONFIDENCE, which no reading of the text reaches. A new
        // reading of the same text (every processing run, e.g. after a page is turned) must not overwrite it, so the settled rows
        // are kept and are the values naming uses.
        val settled = fields.get(documentId).filter { it.confidence >= SETTLED_CONFIDENCE }
        val settledByField = settled.associateBy { it.field }
        fields.replace(documentId, settled + read.fields.values.filter { it.field !in settledByField })
        val extraction = Extraction(
            fields = read.fields + settledByField,
            ungrounded = read.ungrounded,
            firstLine = read.firstLine,
        )
        val chosen = policy()
        if (!chosen.enabled || document.titleLocked || !mayRename) {
            clearNameSuggestion(documentId)
            return false
        }
        val takenTitles = documents.liveTitlesExcept(documentId)
        val name = NamingTemplate.render(
            template = chosen.template,
            facts = factsOf(extraction, pages, confidentOnly = false),
            locale = locale(),
            takenTitles = takenTitles,
        )
        if (name == null || name == document.title) {
            clearNameSuggestion(documentId)
            return false
        }
        val confidentName = NamingTemplate.render(
            template = chosen.template,
            facts = factsOf(extraction, pages, confidentOnly = true),
            locale = locale(),
            takenTitles = takenTitles,
        )
        if (name != confidentName) {
            proposeName(documentId, name, extraction)
            return false
        }
        clearNameSuggestion(documentId)
        val changed = documents.nameAutomatically(documentId, name)
        if (changed) {
            suggestions?.recordChange(documentId, SuggestionKinds.NAME, ChangeSource.AUTO, document.title, name, suggestionId = null)
        }
        return changed
    }

    /**
     * The facts a name is built from. When [confidentOnly], a value below the auto-apply threshold is left out, as if it were not read.
     * An issuer or title that does not look like words is left out too, and so is a first line the recogniser was not sure of
     * (review round 3, A9b-001): text that is not words never names a document, not even as a suggestion.
     */
    private fun factsOf(extraction: Extraction, pages: List<ExtractionPage>, confidentOnly: Boolean): NamingFacts {
        fun kept(field: MetadataField) = extraction.fields[field]
            ?.takeIf { !confidentOnly || it.confidence >= SuggestionPolicy.AUTO_APPLY }
            ?.takeIf { field == MetadataField.DATE || NameQuality.isWordyLine(it.value) }
        return NamingFacts(
            date = kept(MetadataField.DATE)?.let { LocalDate.parse(it.value) },
            issuer = kept(MetadataField.ISSUER)?.value,
            title = kept(MetadataField.TITLE)?.value,
            // The first line has no confidence of its own, so when only confident values may name the document it is left out,
            // and a name that falls back to it waits in the inbox.
            firstLine = NameQuality.firstLineOf(pages)?.takeUnless { confidentOnly },
        )
    }

    /** Puts the proposed name in the inbox, replacing the one that was there. The weakest value read is the one it is shown by. */
    private suspend fun proposeName(documentId: DocumentId, name: String, extraction: Extraction) {
        val store = suggestions ?: return
        val weakest = extraction.fields.values
            .filter { it.confidence < SuggestionPolicy.AUTO_APPLY }
            .minByOrNull { it.confidence }
        val proposal = Proposal(
            kind = SuggestionKinds.NAME,
            value = name,
            confidence = weakest?.confidence ?: 0f,
            reason = Reason(Reason.NAME_FROM_TEXT, weakest?.literal.orEmpty()),
            evidence = weakest?.let { Evidence(it.pageId, it.pageIndex, it.box) },
        )
        store.replacePending(documentId, SuggestionKinds.NAME, listOf(store.pendingFrom(documentId, proposal)))
    }

    private suspend fun clearNameSuggestion(documentId: DocumentId) {
        suggestions?.replacePending(documentId, SuggestionKinds.NAME, emptyList())
    }
}

/** The confidence a value the person accepted or corrected is kept at; the same as SuggestionActions.SETTLED_CONFIDENCE. */
private const val SETTLED_CONFIDENCE = 1f
