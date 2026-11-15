// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.AiChangeDao
import app.openscanner.core.database.AiChangeEntity
import app.openscanner.core.database.SuggestionDao
import app.openscanner.core.database.SuggestionEntity
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Clock

/**
 * Where a change came from: the app on its own (`AUTO`), the person's accept of a suggestion (`ACCEPTED`), or the person's own edit of a
 * value (`PERSON`, a custom field typed on the document screen). All three are in the history and all three can be undone.
 */
enum class ChangeSource { AUTO, ACCEPTED, PERSON }

/**
 * One entry of the history of AI changes (M6 6.1-02). [oldValue] is what the document had before the change, which is what an undo
 * writes back; [undoneAt] is set once it has been undone, and the entry stays in the history.
 */
data class AiChange(
    val id: String,
    val documentId: DocumentId,
    val kind: String,
    val source: ChangeSource,
    val oldValue: String,
    val newValue: String,
    val suggestionId: String?,
    val createdAt: Long,
    val undoneAt: Long?,
) {
    val isUndone: Boolean get() = undoneAt != null
}

/**
 * The inbox and the history, as storage (M6 6.1-01, 6.1-02). It keeps what the rules decided; it decides nothing itself. Applying an
 * accepted suggestion, and undoing a change, are in [SuggestionActions], because they touch the document, its folder and tags.
 *
 * Like [app.openscanner.core.domain.naming.ExtractedFieldRepository], it talks to its DAOs directly: the rows are written by the
 * pipeline and the inbox only, and no other feature reads them.
 */
class SuggestionRepository(
    private val suggestions: SuggestionDao,
    private val history: AiChangeDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /**
     * False when the organisation's managed configuration turns on-device AI off (`disable_ai`, A11d-026): the inbox shows no
     * suggestion and none is written, the naming stage's included. The history of changes already made stays readable and undoable.
     */
    private val aiAllowed: () -> Boolean = { true },
) {
    /** The pending suggestions, most confident first. */
    fun observePending(): Flow<List<Suggestion>> =
        suggestions.observePending().map { rows -> if (aiAllowed()) rows.map(::toDomain) else emptyList() }

    fun observePendingCount(): Flow<Int> = suggestions.observePendingCount().map { count -> if (aiAllowed()) count else 0 }

    /** Every AI change, newest first, as far as [limit]. */
    fun observeHistory(limit: Int = HISTORY_LIMIT): Flow<List<AiChange>> =
        history.observeRecent(limit).map { rows -> rows.map(::toChange) }

    suspend fun get(suggestionId: String): Suggestion? = withContext(dispatchers.io) {
        suggestions.byId(suggestionId)?.let(::toDomain)
    }

    suspend fun forDocument(documentId: DocumentId): List<Suggestion> = withContext(dispatchers.io) {
        suggestions.forDocument(documentId.value).map(::toDomain)
    }

    suspend fun change(changeId: String): AiChange? = withContext(dispatchers.io) {
        history.byId(changeId)?.let(::toChange)
    }

    /** The history of one document, newest first: the order its changes were made in. */
    suspend fun changesOf(documentId: DocumentId): List<AiChange> = withContext(dispatchers.io) {
        history.forDocument(documentId.value).map(::toChange)
    }

    /**
     * The custom-field kinds the person cleared and has not filled since: the latest change to the field that is not undone is a clear
     * the person made. A field cleared this way is not filled again by the pipeline, the same as a rejected suggestion stays rejected
     * (library-organise #4). The history is newest first, so the first change of a kind is its latest.
     */
    suspend fun clearedFieldKinds(documentId: DocumentId): Set<String> = withContext(dispatchers.io) {
        history.forDocument(documentId.value)
            .filter { it.undoneAt == null && SuggestionKinds.fieldIdOf(it.kind) != null }
            .groupBy { it.kind }
            .mapNotNull { (kind, changes) ->
                kind.takeIf { changes.first().source == ChangeSource.PERSON.name && changes.first().newValue.isEmpty() }
            }
            .toSet()
    }

    /**
     * Replaces the pending suggestions of [kind] for [documentId] with [proposals]. Resolved ones stay, so a rejected suggestion does
     * not come back: its id is the same and the insert leaves the existing row alone.
     */
    suspend fun replacePending(documentId: DocumentId, kind: String, proposals: List<Suggestion>) = withContext(dispatchers.io) {
        if (!aiAllowed()) return@withContext
        suggestions.replacePendingOfKind(documentId.value, kind, proposals.map(::toEntity))
    }

    /** Replaces every pending suggestion of [documentId] except those of [kind]. */
    suspend fun replacePendingExcept(documentId: DocumentId, kind: String, proposals: List<Suggestion>) = withContext(dispatchers.io) {
        if (!aiAllowed()) return@withContext
        suggestions.replacePendingExcept(documentId.value, kind, proposals.map(::toEntity))
    }

    /** Builds a pending suggestion from a proposal, with its id, at the time this repository is asked. */
    fun pendingFrom(documentId: DocumentId, proposal: Proposal): Suggestion = Suggestion(
        id = suggestionId(documentId.value, proposal.kind, proposal.value),
        documentId = documentId,
        kind = proposal.kind,
        value = proposal.value,
        targetId = proposal.targetId,
        confidence = proposal.confidence,
        reason = proposal.reason,
        evidence = proposal.evidence,
        status = SuggestionStatus.PENDING,
        createdAt = now(),
        resolvedAt = null,
    )

    /** Records how a suggestion was resolved: its status, and the value the person settled on. */
    suspend fun resolve(suggestionId: String, status: SuggestionStatus, value: String) = withContext(dispatchers.io) {
        suggestions.resolve(suggestionId, status.name, value, now())
    }

    /**
     * Puts a resolved suggestion back in the inbox as pending, under its own id: the undo of a rejection, and of an acceptance whose
     * change was taken back (A9e-019). Nothing is written while the organisation has AI turned off, as for every other write here.
     */
    suspend fun reopen(suggestionId: String) = withContext(dispatchers.io) {
        if (!aiAllowed()) return@withContext
        val row = suggestions.byId(suggestionId) ?: return@withContext
        suggestions.resolve(suggestionId, SuggestionStatus.PENDING.name, row.value, now())
    }

    /** Writes one AI change to the history and returns its id. */
    suspend fun recordChange(
        documentId: DocumentId,
        kind: String,
        source: ChangeSource,
        oldValue: String,
        newValue: String,
        suggestionId: String?,
    ): String = withContext(dispatchers.io) {
        val id = newId()
        history.insert(
            AiChangeEntity(
                id = id,
                documentId = documentId.value,
                kind = kind,
                source = source.name,
                oldValue = oldValue,
                newValue = newValue,
                suggestionId = suggestionId,
                createdAt = now(),
                undoneAt = null,
            ),
        )
        id
    }

    suspend fun markUndone(changeId: String) = withContext(dispatchers.io) {
        history.markUndone(changeId, now())
    }

    private fun toEntity(suggestion: Suggestion): SuggestionEntity = SuggestionEntity(
        id = suggestion.id,
        documentId = suggestion.documentId.value,
        kind = suggestion.kind,
        value = suggestion.value,
        targetId = suggestion.targetId,
        confidence = suggestion.confidence,
        reason = suggestion.reason.encode(),
        pageId = suggestion.evidence?.pageId,
        pageIndex = suggestion.evidence?.pageIndex,
        boxLeft = suggestion.evidence?.box?.left,
        boxTop = suggestion.evidence?.box?.top,
        boxRight = suggestion.evidence?.box?.right,
        boxBottom = suggestion.evidence?.box?.bottom,
        status = suggestion.status.name,
        createdAt = suggestion.createdAt,
        resolvedAt = suggestion.resolvedAt,
    )

    companion object {
        /** How far back the history reaches in one screen. Older changes are kept; the screen shows the newest. */
        const val HISTORY_LIMIT: Int = 200
    }
}

/** A stored row as the domain reads it. A row this build cannot read (a status it does not know) is shown as pending, not hidden. */
internal fun toDomain(row: SuggestionEntity): Suggestion {
    // Locals, not the row's properties: the entity is in another module, so its nullable properties cannot be smart-cast.
    val left = row.boxLeft
    val top = row.boxTop
    val right = row.boxRight
    val bottom = row.boxBottom
    val pageId = row.pageId
    val pageIndex = row.pageIndex
    val evidence = if (left != null && top != null && right != null && bottom != null && pageId != null && pageIndex != null) {
        Evidence(pageId = pageId, pageIndex = pageIndex, box = PageBox(left, top, right, bottom))
    } else {
        null
    }
    return Suggestion(
        id = row.id,
        documentId = DocumentId(row.documentId),
        kind = row.kind,
        value = row.value,
        targetId = row.targetId,
        confidence = row.confidence,
        reason = Reason.decode(row.reason),
        evidence = evidence,
        status = runCatching { SuggestionStatus.valueOf(row.status) }.getOrDefault(SuggestionStatus.PENDING),
        createdAt = row.createdAt,
        resolvedAt = row.resolvedAt,
    )
}

internal fun toChange(row: AiChangeEntity): AiChange = AiChange(
    id = row.id,
    documentId = DocumentId(row.documentId),
    kind = row.kind,
    source = runCatching { ChangeSource.valueOf(row.source) }.getOrDefault(ChangeSource.AUTO),
    oldValue = row.oldValue,
    newValue = row.newValue,
    suggestionId = row.suggestionId,
    createdAt = row.createdAt,
    undoneAt = row.undoneAt,
)
