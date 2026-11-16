// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.correspondent.CorrespondentKey
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.fields.CustomFieldRules
import app.openscanner.core.domain.fields.ValueSource
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A label the person can file a document under: a folder, a tag or a type, with the name the inbox shows it by. */
data class Choice(val targetId: String, val label: String)

/** The kinds the person can pick an alternative for, and how many alternatives the picker offers first. */
object SuggestionPicker {
    const val ALTERNATIVES: Int = 3
    val KINDS: Set<String> = setOf(SuggestionKinds.FOLDER, SuggestionKinds.TAG, SuggestionKinds.TYPE)
}

/**
 * What the inbox and the pipeline do with suggestions: apply an accepted one, record it in the history, take a change back, and
 * teach the classifier what the person chose (M6 6.1-01, 6.1-02, 6.1-03).
 *
 * Every write here is recorded as an AI change with the value it replaced, so [undo] can write that value back. An undo of a filing
 * also takes back what the filing taught the classifier, so a choice the person reversed does not keep counting as a lesson.
 */
class SuggestionActions(
    private val store: SuggestionRepository,
    private val documents: DocumentRepository,
    private val tags: TagRepository,
    private val folders: FolderRepository,
    private val correspondents: CorrespondentRepository,
    private val fields: CustomFieldRepository,
    private val classifier: ClassifierRepository,
    private val extracted: ExtractedFieldRepository,
    private val text: DocumentText,
    /** The rules engine's held matches: Apply and Dismiss on a rule match go through it; null in a build with no rules. */
    private val held: HeldRuleActions? = null,
) {
    /**
     * Accept, reject and undo run one at a time. A second tap on the same suggestion, or on the same change, then reads the row after the
     * first has written it, so it is refused rather than applied twice (which would leave a "from X to X" line in the history).
     */
    private val gate = Mutex()

    /** The custom fields of [documentId] that already hold a value. */
    suspend fun customValueIds(documentId: DocumentId): Set<String> = fields.valuesOf(documentId).keys

    /**
     * The person typed [value] into a custom field of [documentId] (M6 6.1-05). The value is checked against the field's kind and written
     * in its canonical form; a value that does not parse is refused and nothing changes. An edit that leaves the value as it was records
     * nothing. Success carries the change's id, or null when nothing changed. The change is undone by [undo] like any other.
     */
    suspend fun setFieldByPerson(documentId: DocumentId, fieldId: String, value: String): OsResult<String?> {
        val before = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
        if (!fields.setValue(documentId, fieldId, value, ValueSource.PERSON)) return refused()
        val after = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
        if (after == before) return OsResult.success(null)
        return OsResult.success(
            store.recordChange(documentId, SuggestionKinds.field(fieldId), ChangeSource.PERSON, before, after, suggestionId = null),
        )
    }

    /** The person cleared a custom field. Recorded like an edit, so undo puts the value back. Success carries the change's id, or null when it was empty. */
    suspend fun clearFieldByPerson(documentId: DocumentId, fieldId: String): OsResult<String?> {
        val before = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
        fields.clearValue(documentId, fieldId)
        if (before.isEmpty()) return OsResult.success(null)
        return OsResult.success(
            store.recordChange(documentId, SuggestionKinds.field(fieldId), ChangeSource.PERSON, before, "", suggestionId = null),
        )
    }

    /**
     * The learned alternatives to a folder, tag or type suggestion: the [limit] labels the classifier ranks next after the one it
     * proposed, most probable first (M6 6.1-03). Empty for any other kind, and when the document has no words to rank on.
     */
    suspend fun alternatives(suggestionId: String, limit: Int = SuggestionPicker.ALTERNATIVES): List<Choice> {
        val suggestion = store.get(suggestionId) ?: return emptyList()
        if (suggestion.kind !in SuggestionPicker.KINDS) return emptyList()
        val pages = text.pages(suggestion.documentId)
        val tokens = text.tokens(pages, issuerKeyOf(suggestion.documentId))
        val proposed = suggestion.targetId ?: suggestion.value
        return classifier.model(suggestion.kind).rank(tokens, limit + 1)
            .filter { it.label != proposed }
            .take(limit)
            .map { Choice(targetId = it.label, label = nameOf(suggestion.kind, it.label) ?: it.label) }
    }

    /** Every folder, tag or type the person could file under instead: the full list behind "choose another". */
    suspend fun choices(kind: String): List<Choice> = when (kind) {
        SuggestionKinds.FOLDER -> folders.observeAll().first().map { Choice(it.id.value, it.name) }
        SuggestionKinds.TAG -> tags.observeAll().first().map { Choice(it.id.value, it.name) }
        SuggestionKinds.TYPE -> DocumentType.entries.filter { it != DocumentType.UNKNOWN }.map { Choice(it.id, it.id) }
        else -> emptyList()
    }

    private suspend fun nameOf(kind: String, label: String): String? = when (kind) {
        SuggestionKinds.FOLDER -> folders.folder(FolderId(label))?.name
        SuggestionKinds.TAG -> tags.observeAll().first().firstOrNull { it.id.value == label }?.name
        else -> label
    }

    /**
     * Applies a proposal the policy said applies on its own: a correspondent a validated identifier named, or a custom field the text
     * filled. Recorded as an AI change with its source `AUTO`. False when the proposal could not be applied, and it then waits in the
     * inbox instead.
     */
    suspend fun applyAutomatically(documentId: DocumentId, proposal: Proposal): Boolean = gate.withLock {
        val fieldId = SuggestionKinds.fieldIdOf(proposal.kind)
        when {
            proposal.kind == SuggestionKinds.CORRESPONDENT -> {
                val target = proposal.targetId ?: return@withLock false
                // Read now, not when the proposal was made: the pipeline's snapshot can be older than a filing the person has since made,
                // and that choice stands. The proposal then waits in the inbox instead of overwriting it.
                val before = correspondents.correspondentOf(documentId).orEmpty()
                if (before.isNotEmpty()) return@withLock false
                correspondents.assign(documentId, target)
                store.recordChange(documentId, proposal.kind, ChangeSource.AUTO, before, target, suggestionId = null)
                true
            }

            fieldId != null -> {
                // The same for a field: a value the person typed since the snapshot is not overwritten by the text.
                val before = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
                if (before.isNotEmpty()) return@withLock false
                if (!fields.setValue(documentId, fieldId, proposal.value, ValueSource.AUTO)) return@withLock false
                val after = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
                store.recordChange(documentId, proposal.kind, ChangeSource.AUTO, before, after, suggestionId = null)
                true
            }

            else -> {
                false
            }
        }
    }

    /**
     * Accepts a pending suggestion. [editedValue] and [editedTarget] are what the person changed it to, if they changed it; otherwise the
     * suggestion's own value and target apply. A changed correspondent name means a correspondent by that name, not the one proposed.
     *
     * Success carries the id of the AI change this made, or null when the document already had that value and nothing changed.
     */
    suspend fun accept(
        suggestionId: String,
        editedValue: String? = null,
        editedTarget: String? = null,
    ): OsResult<String?> = gate.withLock { acceptOnce(suggestionId, editedValue, editedTarget) }

    private suspend fun acceptOnce(
        suggestionId: String,
        editedValue: String?,
        editedTarget: String?,
    ): OsResult<String?> {
        // A rule match is applied by the rules engine, which runs its actions and logs them.
        RuleMatchSuggestions.entryIdOf(suggestionId)?.let { entry ->
            return if (held?.apply(entry) == true) OsResult.success(null) else refused()
        }
        val suggestion = store.get(suggestionId)
        if (suggestion == null || suggestion.status != SuggestionStatus.PENDING) return refused()
        val value = (editedValue ?: suggestion.value).trim()
        val nameChanged = editedValue != null && value != suggestion.value
        val target = editedTarget ?: if (nameChanged && suggestion.kind == SuggestionKinds.CORRESPONDENT) null else suggestion.targetId
        val applied = apply(suggestion, value, target) ?: return refused()
        store.resolve(suggestion.id, SuggestionStatus.ACCEPTED, value)
        return OsResult.success(applied.changeId)
    }

    /** Rejects a pending suggestion. It stays rejected: the same proposal is not offered again for the same document. */
    suspend fun reject(suggestionId: String): OsResult<Unit> = gate.withLock { rejectOnce(suggestionId) }

    private suspend fun rejectOnce(suggestionId: String): OsResult<Unit> {
        // A rule match is dropped by the rules engine, which keeps it in the log as dismissed.
        RuleMatchSuggestions.entryIdOf(suggestionId)?.let { entry ->
            return if (held?.dismiss(entry) == true) OsResult.success(Unit) else OsResult.failure(OsError.Failed(REFUSED))
        }
        val suggestion = store.get(suggestionId)
        if (suggestion == null || suggestion.status != SuggestionStatus.PENDING) return OsResult.failure(OsError.Failed(REFUSED))
        store.resolve(suggestion.id, SuggestionStatus.REJECTED, suggestion.value)
        return OsResult.success(Unit)
    }

    /**
     * Takes one AI change back: the document gets the value it had before, and the change is marked undone. The history keeps the entry.
     * An undone change to a name locks the title, so automatic naming does not put the change back.
     */
    suspend fun undo(changeId: String): OsResult<Unit> = gate.withLock { undoOnce(changeId) }

    private suspend fun undoOnce(changeId: String): OsResult<Unit> {
        val change = store.change(changeId)
        if (change == null || change.isUndone) return OsResult.failure(OsError.Failed(REFUSED))
        val documentId = change.documentId
        val ok = when (change.kind) {
            SuggestionKinds.NAME, SuggestionKinds.TITLE -> {
                documents.rename(documentId, change.oldValue).isSuccess
            }

            SuggestionKinds.DATE -> {
                val (value, confidence) = splitDateState(change.oldValue)
                extracted.settle(documentId, MetadataField.DATE, value, confidence)
                true
            }

            SuggestionKinds.CORRESPONDENT -> {
                correspondents.assign(documentId, change.oldValue.ifEmpty { null })
                unlearn(change, SuggestionKinds.CORRESPONDENT)
                true
            }

            SuggestionKinds.FOLDER -> {
                val folder = change.oldValue.ifEmpty { null }?.let(::FolderId)
                val result = documents.moveToFolder(listOf(documentId), folder)
                unlearn(change, SuggestionKinds.FOLDER)
                result.isSuccess
            }

            SuggestionKinds.TAG -> {
                // Only a tag this change added is taken off again; one the document already had stays.
                val ok = change.oldValue.isNotEmpty() ||
                    tags.unassign(listOf(documentId), listOf(TagId(change.newValue))).isSuccess
                unlearn(change, SuggestionKinds.TAG)
                ok
            }

            SuggestionKinds.TYPE -> {
                val result = documents.setDocumentType(documentId, DocumentType.fromId(change.oldValue), confidence = null)
                unlearn(change, SuggestionKinds.TYPE)
                result.isSuccess
            }

            else -> {
                val fieldId = SuggestionKinds.fieldIdOf(change.kind)
                if (fieldId == null) {
                    false
                } else if (change.oldValue.isEmpty()) {
                    fields.clearValue(documentId, fieldId)
                    true
                } else {
                    fields.setValue(documentId, fieldId, change.oldValue, ValueSource.PERSON)
                }
            }
        }
        if (!ok) return OsResult.failure(OsError.Failed(REFUSED))
        store.markUndone(changeId)
        return OsResult.success(Unit)
    }

    /** What applying one suggestion did: the AI change it made. */
    private class Applied(val changeId: String?)

    /** Applies [suggestion] with its settled [value] and [target]. Null when it cannot be applied, which the caller reports. */
    private suspend fun apply(suggestion: Suggestion, value: String, target: String?): Applied? {
        val documentId = suggestion.documentId
        return when (suggestion.kind) {
            SuggestionKinds.NAME, SuggestionKinds.TITLE -> {
                if (value.isBlank()) return null
                val before = documents.document(documentId)?.title ?: return null
                if (value == before) return Applied(null)
                if (!documents.rename(documentId, value).isSuccess) return null
                Applied(store.recordChange(documentId, suggestion.kind, ChangeSource.ACCEPTED, before, value, suggestion.id))
            }

            SuggestionKinds.DATE -> {
                val iso = CustomFieldRules.date(value)?.toString() ?: return null
                val current = extracted.valueOf(documentId, MetadataField.DATE)
                val before = joinDateState(current?.value.orEmpty(), current?.confidence ?: 0f)
                extracted.settle(documentId, MetadataField.DATE, iso, SETTLED_CONFIDENCE)
                Applied(
                    store.recordChange(
                        documentId,
                        suggestion.kind,
                        ChangeSource.ACCEPTED,
                        before,
                        joinDateState(iso, SETTLED_CONFIDENCE),
                        suggestion.id,
                    ),
                )
            }

            SuggestionKinds.CORRESPONDENT -> {
                val chosen = target ?: correspondents.ensure(value)?.id ?: return null
                val before = correspondents.correspondentOf(documentId).orEmpty()
                correspondents.assign(documentId, chosen)
                learn(documentId, SuggestionKinds.CORRESPONDENT, chosen)
                Applied(store.recordChange(documentId, suggestion.kind, ChangeSource.ACCEPTED, before, chosen, suggestion.id))
            }

            SuggestionKinds.FOLDER -> {
                val folder = target ?: return null
                val before = documents.labelsOf(listOf(documentId)).firstOrNull()?.folder?.value.orEmpty()
                if (!documents.moveToFolder(listOf(documentId), FolderId(folder)).isSuccess) return null
                learn(documentId, SuggestionKinds.FOLDER, folder)
                Applied(store.recordChange(documentId, suggestion.kind, ChangeSource.ACCEPTED, before, folder, suggestion.id))
            }

            SuggestionKinds.TAG -> {
                val tag = target ?: return null
                val tagId = TagId(tag)
                val linked = tags.observeOf(documentId).first().any { it.id == tagId }
                if (!tags.assign(listOf(documentId), listOf(tagId)).isSuccess) return null
                learn(documentId, SuggestionKinds.TAG, tag)
                Applied(
                    store.recordChange(
                        documentId,
                        suggestion.kind,
                        ChangeSource.ACCEPTED,
                        oldValue = if (linked) tag else "",
                        newValue = tag,
                        suggestionId = suggestion.id,
                    ),
                )
            }

            SuggestionKinds.TYPE -> {
                val type = DocumentType.fromId(value).takeIf { it != DocumentType.UNKNOWN } ?: return null
                val before = documents.document(documentId)?.docType?.id.orEmpty()
                if (!documents.setDocumentType(documentId, type, suggestion.confidence).isSuccess) return null
                learn(documentId, SuggestionKinds.TYPE, type.id)
                Applied(store.recordChange(documentId, suggestion.kind, ChangeSource.ACCEPTED, before, type.id, suggestion.id))
            }

            else -> {
                val fieldId = SuggestionKinds.fieldIdOf(suggestion.kind) ?: return null
                val before = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
                if (!fields.setValue(documentId, fieldId, value, ValueSource.PERSON)) return null
                val after = fields.valuesOf(documentId)[fieldId]?.value.orEmpty()
                Applied(store.recordChange(documentId, suggestion.kind, ChangeSource.ACCEPTED, before, after, suggestion.id))
            }
        }
    }

    /** Teaches the classifier that [documentId] belongs under [label] of [kind], with the words it is made of now. */
    private suspend fun learn(documentId: DocumentId, kind: String, label: String) {
        val pages = text.pages(documentId)
        classifier.learn(documentId, kind, label, text.tokens(pages, issuerKeyOf(documentId)))
    }

    /** The normalised issuer of the document, if one was read: the token the classifier keeps for an issuer. */
    private suspend fun issuerKeyOf(documentId: DocumentId): String? =
        extracted.valueOf(documentId, MetadataField.ISSUER)?.value?.let(CorrespondentKey::of)?.takeIf { it.isNotEmpty() }

    /**
     * Takes back what a filing taught, but only when the person made it: an automatic change taught nothing. The document's earlier accepted
     * filing of the same kind, when it still stands, is taught again, so the lesson it gave survives the later filing being undone. With no
     * earlier filing, the example goes.
     */
    private suspend fun unlearn(change: AiChange, kind: String) {
        if (change.source != ChangeSource.ACCEPTED) return
        val earlier = store.changesOf(change.documentId)
            .dropWhile { it.id != change.id }
            .drop(1)
            .firstOrNull { it.kind == kind && it.source == ChangeSource.ACCEPTED && !it.isUndone }
        if (earlier != null) learn(change.documentId, kind, earlier.newValue) else classifier.forget(change.documentId, kind)
    }

    private fun refused(): OsResult<String?> = OsResult.failure(OsError.Failed(REFUSED))

    private companion object {
        const val REFUSED = "error_suggestion_refused"

        /** A date the person settled is certain: its confidence is the top of the scale. */
        const val SETTLED_CONFIDENCE = 1f

        /** Encodes an extracted date's value and confidence in one history value, separated by the unit separator. */
        fun joinDateState(value: String, confidence: Float): String = value + SEP + confidence

        fun splitDateState(raw: String): Pair<String, Float> {
            val at = raw.indexOf(SEP)
            if (at < 0) return raw to 0f
            return raw.substring(0, at) to (raw.substring(at + 1).toFloatOrNull() ?: 0f)
        }

        const val SEP = '\u001F'
    }
}
