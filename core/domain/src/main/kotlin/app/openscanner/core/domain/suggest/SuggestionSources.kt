// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.correspondent.CorrespondentKey
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.correspondent.Iban
import app.openscanner.core.domain.correspondent.LogoHash
import app.openscanner.core.domain.correspondent.TaxIds
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.fields.CustomFieldRules
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.fields.LabelledValues
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.learn.NaiveBayes
import app.openscanner.core.model.DocumentId

/**
 * Everything a source may read about one document when it proposes suggestions.
 *
 * [fields] are the values read from the text (each the best candidate of its field, with its confidence and where it was read).
 * [assigned] names the kinds the document already has a value for (`FOLDER`, `TAG`, `TYPE`, `CORRESPONDENT`), so no source proposes
 * a second one. [customValues] holds the ids of the custom fields that already have a value.
 */
class DocumentFacts(
    val documentId: DocumentId,
    val docType: String,
    val fields: Map<MetadataField, ExtractedField>,
    val pages: List<ExtractionPage>,
    val text: String,
    val tokens: List<String>,
    val assigned: Set<String>,
    val customValues: Set<String>,
    /** The letterhead hash of the first page, when the page could be read as an image (M6 6.1-04). */
    val letterheadHash: Long? = null,
)

/**
 * The extension point for suggestions (ADR-0014, M6 6.1-01). A source reads a document's facts and proposes what it has found; the
 * [SuggestionPolicy] and the [SuggestionStage] decide what happens to each proposal. A new kind of suggestion is one more source,
 * handed to the stage with the others; nothing else changes.
 */
interface SuggestionSource {
    suspend fun propose(facts: DocumentFacts): List<Proposal>
}

/**
 * The date and the title read from the text, when the reader was not sure enough to apply them (FR-AI-004, FR-AI-002). A value at or
 * above [SuggestionPolicy.AUTO_APPLY] is not a suggestion: it is shown with its source on the details sheet, as before.
 */
class ExtractionSuggestions : SuggestionSource {
    override suspend fun propose(facts: DocumentFacts): List<Proposal> = facts.fields.values.mapNotNull { field ->
        if (field.confidence >= SuggestionPolicy.AUTO_APPLY) return@mapNotNull null
        // A value an undo settled to nothing (a date the document never had) is no value, so there is nothing to propose.
        if (field.value.isBlank()) return@mapNotNull null
        val kind = when (field.field) {
            MetadataField.DATE -> SuggestionKinds.DATE
            MetadataField.TITLE -> SuggestionKinds.TITLE
            // An issuer is proposed as the correspondent it names, by [CorrespondentSuggestions].
            MetadataField.ISSUER -> return@mapNotNull null
        }
        val reason = if (field.field == MetadataField.DATE) Reason.DATE_UNLABELLED else Reason.TITLE_LINE
        Proposal(
            kind = kind,
            value = field.value,
            confidence = field.confidence,
            reason = Reason(reason, field.literal),
            evidence = Evidence(field.pageId, field.pageIndex, field.box),
        )
    }
}

/**
 * Correspondents (M6 6.1-04, FR-AI-006). Three ways a document can be tied to one, in order of strength:
 *
 * 1. An IBAN or tax ID that a correspondent already holds. That is an exact match on a stored identifier, so the proposal is validated
 *    and may apply on its own, but only when the issuer's block prints it. One further down the page waits in the inbox.
 * 2. The issuer read from the letterhead, which is proposed as the correspondent it names. It never applies on its own.
 * 3. An issuer that the other documents of the library name too, which is a weaker signal and is proposed the same way.
 */
class CorrespondentSuggestions(
    private val correspondents: CorrespondentRepository,
) : SuggestionSource {
    override suspend fun propose(facts: DocumentFacts): List<Proposal> {
        val proposals = mutableListOf<Proposal>()
        // An identifier applies on its own only where the issuer's own block prints it. One further down the page is the customer's
        // account (a footer, a remittance line), and filing on it would be a silent wrong change: it waits in the inbox instead (A9e-017).
        val block = IssuerBlock.of(facts.text, facts.fields[MetadataField.ISSUER]?.value)
        val blockIbans = Iban.find(block).mapTo(HashSet()) { it.value }
        val blockTaxIds = TaxIds.find(block).mapTo(HashSet()) { it.value }
        for (iban in Iban.find(facts.text)) {
            val held = correspondents.findByIdentifier(iban = iban.value, taxId = null) ?: continue
            proposals += Proposal(
                kind = SuggestionKinds.CORRESPONDENT,
                value = held.name,
                confidence = IDENTIFIER_CONFIDENCE,
                reason = Reason(Reason.IDENTIFIER_IBAN, iban.value),
                targetId = held.id,
                evidence = locate(facts.pages, iban.value),
                validated = iban.value in blockIbans,
            )
        }
        for (tax in TaxIds.find(facts.text)) {
            val held = correspondents.findByIdentifier(iban = null, taxId = tax.value) ?: continue
            proposals += Proposal(
                kind = SuggestionKinds.CORRESPONDENT,
                value = held.name,
                confidence = IDENTIFIER_CONFIDENCE,
                reason = Reason(Reason.IDENTIFIER_TAX_ID, tax.value),
                targetId = held.id,
                evidence = locate(facts.pages, tax.value),
                validated = tax.value in blockTaxIds,
            )
        }
        // A letterhead that looks like one already held for a correspondent: a reason to propose it, never a reason to file on its own.
        facts.letterheadHash?.let { hash ->
            for ((ref, known) in correspondents.withLogos()) {
                val distance = LogoHash.distance(hash, known)
                if (distance <= LogoHash.MAX_DISTANCE) {
                    proposals += Proposal(
                        kind = SuggestionKinds.CORRESPONDENT,
                        value = ref.name,
                        confidence = LOGO_CONFIDENCE,
                        reason = Reason(Reason.LOGO_MATCH, distance.toString()),
                        targetId = ref.id,
                    )
                }
            }
        }
        val issuer = facts.fields[MetadataField.ISSUER]
        if (issuer != null && CorrespondentKey.of(issuer.value).isNotEmpty()) {
            // The same name on other documents is the stronger reason, so it is the one the proposal gives when it holds.
            val others = correspondents.issuerDocumentCount(issuer.value, facts.documentId)
            val repeated = others >= REPEATED_MIN
            proposals += Proposal(
                kind = SuggestionKinds.CORRESPONDENT,
                value = issuer.value,
                confidence = if (repeated) maxOf(issuer.confidence, REPEATED_CONFIDENCE) else issuer.confidence,
                reason = if (repeated) {
                    Reason(Reason.REPEATED_ISSUER, others.toString())
                } else {
                    Reason(Reason.LETTERHEAD_CORRESPONDENT, issuer.literal)
                },
                targetId = correspondents.findByName(issuer.value)?.id,
                evidence = Evidence(issuer.pageId, issuer.pageIndex, issuer.box),
            )
        }
        return proposals
    }

    private companion object {
        const val IDENTIFIER_CONFIDENCE = 0.9f
        const val REPEATED_CONFIDENCE = 0.7f
        const val LOGO_CONFIDENCE = 0.75f
        const val REPEATED_MIN = 2
    }
}

/**
 * The personal classifier's guesses for the folder, the tags, the type and the correspondent (M6 6.1-03, FR-AI-005).
 *
 * A guess is offered only when the classifier is at least [SuggestionPolicy.LEARN_OFFER] sure of it, and only for a kind the document
 * does not have yet. Every guess is marked learned, so it waits for a tap however sure the model is.
 */
class LearnedSuggestions(
    private val classifier: ClassifierRepository,
    /** The name a learned label is shown by, for example a folder's name. Null falls back to the label itself. */
    private val nameOf: suspend (kind: String, label: String) -> String?,
) : SuggestionSource {
    override suspend fun propose(facts: DocumentFacts): List<Proposal> {
        if (facts.tokens.isEmpty()) return emptyList()
        return SuggestionKinds.LEARNED.filter { it !in facts.assigned }.mapNotNull { kind ->
            val model: NaiveBayes = classifier.model(kind)
            val prediction = model.predict(facts.tokens) ?: return@mapNotNull null
            if (prediction.probability < SuggestionPolicy.LEARN_OFFER) return@mapNotNull null
            val name = nameOf(kind, prediction.label) ?: prediction.label
            Proposal(
                kind = kind,
                value = name,
                confidence = prediction.probability,
                reason = Reason(Reason.LEARNED_LABEL, name),
                targetId = prediction.label,
                learned = true,
            )
        }
    }
}

/**
 * The custom fields of the document's type that the text can fill (M6 6.1-05, FR-AI-007).
 *
 * A date field takes the document's date when one was read: on its own when its name says it is the document's date, otherwise it
 * waits in the inbox. Any other field takes the text after its own name on the page, when the text parses as the field's kind. A
 * field that already has a value is left alone.
 */
class CustomFieldSuggestions(
    private val fields: CustomFieldRepository,
) : SuggestionSource {
    override suspend fun propose(facts: DocumentFacts): List<Proposal> {
        return fields.defsFor(facts.docType)
            .filter { it.id !in facts.customValues }
            .mapNotNull { def -> fromDate(def.id, def.name, def.kind, facts) ?: fromLabel(def.id, def.name, def.kind, def.choices, facts) }
    }

    private fun fromDate(fieldId: String, name: String, kind: FieldKind, facts: DocumentFacts): Proposal? {
        if (kind != FieldKind.DATE) return null
        val date = facts.fields[MetadataField.DATE] ?: return null
        val value = CustomFieldRules.normalise(FieldKind.DATE, date.value) ?: return null
        // A field named as the document's own date ("Invoice date", "Issued") fills on its own. Any other date field ("Expiry date",
        // "Due date") is not the document's date, so the same value waits in the inbox for a tap (A9e-018).
        return Proposal(
            kind = SuggestionKinds.field(fieldId),
            value = value,
            confidence = date.confidence,
            reason = Reason(Reason.CUSTOM_FROM_DATE, name),
            evidence = Evidence(date.pageId, date.pageIndex, date.box),
            validated = DocumentDateNames.isOwnDate(name),
        )
    }

    private fun fromLabel(fieldId: String, name: String, kind: FieldKind, choices: List<String>, facts: DocumentFacts): Proposal? {
        val hit = LabelledValues.find(name, facts.pages) ?: return null
        val value = CustomFieldRules.normalise(kind, hit.raw, choices) ?: return null
        return Proposal(
            kind = SuggestionKinds.field(fieldId),
            value = value,
            confidence = LABEL_CONFIDENCE,
            reason = Reason(Reason.CUSTOM_LABELLED, name),
            evidence = Evidence(hit.pageId, hit.pageIndex, hit.box),
            validated = true,
        )
    }

    private companion object {
        const val LABEL_CONFIDENCE = 0.85f
    }
}

/**
 * The lines printed beside the issuer's name, joined: the block an issuer's own identifiers sit in (A9e-017). Nothing when the issuer
 * is not known, because an identifier with no name to be placed by cannot be told apart from the customer's.
 */
internal object IssuerBlock {
    /** How many lines either side of the issuer's name are read as its block. */
    private const val ISSUER_BLOCK_LINES = 3

    /** Shorter names match too much of any text to say which lines belong to the issuer. */
    private const val MIN_ISSUER_LENGTH = 3

    fun of(pageText: String, issuer: String?): String {
        val name = issuer?.trim()?.takeIf { it.length >= MIN_ISSUER_LENGTH } ?: return ""
        val lines = pageText.lines()
        return lines.indices
            .filter { lines[it].contains(name, ignoreCase = true) }
            .flatMap { named -> (named - ISSUER_BLOCK_LINES..named + ISSUER_BLOCK_LINES).filter { it in lines.indices } }
            .distinct()
            .sorted()
            .joinToString("\n") { lines[it] }
    }
}

/**
 * Whether a date field's name says it is the document's own date (A9e-018). The words are the ones the extractor reads as the document's
 * date (its positive list), and a name with a word that says otherwise (expiry, due, birth, a period) is not the document's date even
 * when it also says "date". The lists are kept in step with `MetadataExtractor` by hand.
 */
internal object DocumentDateNames {
    private val OWN_DATE = Regex(
        """(?iu)(?<!\p{L})(date|datum|dated|issued|issue|fecha|data|émis|emis|emitido|emesso|uitgegeven|ausgestellt|erstellt|printed|rechnungsdatum|factuurdatum)(?!\p{L})""",
    )
    private val OTHER_DATE = Regex(
        """(?iu)(?<!\p{L})(due|fällig|faellig|échéance|echeance|vencimiento|vence|scadenza|expir\w*|valid|valable|jusqu\w*|gültig|gueltig|birth|born|geboren|geburt|naissance|né|née|nacimiento|nascita|dob|until|bis|period|zeitraum|période|periodo|from|von|to|läuft)(?!\p{L})""",
    )

    fun isOwnDate(name: String): Boolean = OWN_DATE.containsMatchIn(name) && !OTHER_DATE.containsMatchIn(name)
}
