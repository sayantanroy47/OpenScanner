// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.correspondent.CorrespondentKey
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.correspondent.Iban
import app.openscanner.core.domain.correspondent.TaxIds
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.flow.first

/**
 * The pipeline step that turns what the text says into suggestions and applies the few that may apply on their own (M6 6.1-01,
 * FR-AI-002, NFR-AI-003). It runs after the naming stage, which owns the `NAME` suggestion, and it replaces the pending suggestions of
 * every other kind on each run, so a suggestion that the text no longer supports goes away and a rejected one stays rejected.
 *
 * A document that is still a draft is left alone: it has no finished text to read yet.
 */
class SuggestionStage(
    private val documents: DocumentRepository,
    private val text: DocumentText,
    private val extracted: ExtractedFieldRepository,
    private val store: SuggestionRepository,
    private val actions: SuggestionActions,
    private val correspondents: CorrespondentRepository,
    private val tags: TagRepository,
    private val sources: List<SuggestionSource>,
    /** The letterhead hash of a document's first page, or null when there is no page image to read (M6 6.1-04). */
    private val letterhead: suspend (DocumentId) -> Long? = { null },
    /**
     * False when the organisation's managed configuration turns on-device AI off (`disable_ai`, A11d-026): no suggestion is read,
     * offered or applied, learned filing included.
     */
    private val aiAllowed: () -> Boolean = { true },
) {
    /** Reads the suggestions for [documentId] and stores them. Returns how many are waiting in the inbox. */
    suspend fun run(documentId: DocumentId): Int {
        if (!aiAllowed()) return 0
        val document = documents.document(documentId) ?: return 0
        if (documents.isDraft(documentId)) return 0
        val pages = text.pages(documentId)
        val fields = extracted.get(documentId).associateBy { it.field }
        val pageText = text.joined(pages)
        val issuerKey = fields[MetadataField.ISSUER]?.value?.let(CorrespondentKey::of)?.takeIf { it.isNotEmpty() }
        val correspondentId = correspondents.correspondentOf(documentId)
        val tagIds = tags.observeOf(documentId).first()
        val assigned = buildSet {
            if (document.folder != null) add(SuggestionKinds.FOLDER)
            if (tagIds.isNotEmpty()) add(SuggestionKinds.TAG)
            if (document.docType != DocumentType.UNKNOWN) add(SuggestionKinds.TYPE)
            if (correspondentId != null) add(SuggestionKinds.CORRESPONDENT)
        }
        val letterheadHash = letterhead(documentId)
        val facts = DocumentFacts(
            documentId = documentId,
            docType = document.docType.id,
            fields = fields,
            pages = pages,
            text = pageText,
            tokens = text.tokens(pages, issuerKey),
            assigned = assigned,
            customValues = actions.customValueIds(documentId),
            letterheadHash = letterheadHash,
        )
        // A field the person cleared stays clear: the text would otherwise fill it again on every run (library-organise #4).
        val clearedByPerson = store.clearedFieldKinds(documentId)
        val proposals = sources.flatMap { it.propose(facts) }
            .distinctBy { it.kind to (it.targetId ?: it.value) }
            // A kind the document already has a value for is not offered again, and a field that has one is left alone.
            .filterNot { it.kind in assigned }
            .filterNot { proposal -> SuggestionKinds.fieldIdOf(proposal.kind)?.let { it in facts.customValues } == true }
            .filterNot { it.kind in clearedByPerson }

        val waiting = mutableListOf<Proposal>()
        // A document is filed under one correspondent. Two held correspondents, each matched by an identifier, are a question for the
        // person: the first is applied and the rest wait in the inbox, rather than the last one applied silently winning.
        var appliedCorrespondentId: String? = null
        for (proposal in proposals) {
            val isCorrespondent = proposal.kind == SuggestionKinds.CORRESPONDENT
            val applies = SuggestionPolicy.route(proposal) == Route.APPLY &&
                (!isCorrespondent || (proposal.targetId != null && appliedCorrespondentId == null))
            if (applies && actions.applyAutomatically(documentId, proposal)) {
                if (isCorrespondent) appliedCorrespondentId = proposal.targetId
                continue
            }
            waiting += proposal
        }

        // The first IBAN or tax ID printed beside the issuer's name is kept on its correspondent when that correspondent has none yet,
        // so the next document from it, or with the same IBAN, is recognised. Only the issuer's own identifiers qualify: an account
        // number further down the page is the customer's, and keeping it would file every later document that carries it under this one.
        // A correspondent this run applied counts as the document's: its identifiers and letterhead are learned on this run, too.
        val ownedBy = appliedCorrespondentId ?: correspondentId
        if (ownedBy != null) {
            val block = IssuerBlock.of(pageText, fields[MetadataField.ISSUER]?.value)
            val iban = Iban.find(block).firstOrNull()?.value
            val taxId = TaxIds.find(block).firstOrNull()?.value
            if (iban != null || taxId != null) correspondents.attachIdentifiers(ownedBy, taxId = taxId, iban = iban)
            // The same for the letterhead: a correspondent that has none learns this one, so the next letterhead like it is recognised.
            if (letterheadHash != null) correspondents.attachLogo(ownedBy, letterheadHash)
        }

        store.replacePendingExcept(documentId, SuggestionKinds.NAME, waiting.map { store.pendingFrom(documentId, it) })
        return waiting.size
    }
}
