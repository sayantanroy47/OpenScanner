// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import app.openscanner.core.domain.proactive.ActionCandidate
import app.openscanner.core.domain.proactive.ActionPlan
import app.openscanner.core.domain.proactive.ActionRecord
import app.openscanner.core.domain.proactive.DocumentLink
import app.openscanner.core.domain.proactive.DueCandidate
import app.openscanner.core.domain.proactive.DuePlan
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.domain.proactive.PageFingerprint
import app.openscanner.core.domain.proactive.ProactiveStore
import app.openscanner.core.domain.proactive.ReminderData
import app.openscanner.core.domain.proactive.ReminderQueue
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * An in-memory [ProactiveStore] for the section's ViewModel tests. It keeps the same rules as the Room store: a due date is keyed by
 * its kind and date, a dismissal is kept, a link is one row per direction, and a reminder time is kept only for a reminder.
 */
internal class ProactiveFakeStore : ProactiveStore {
    private val due = MutableStateFlow<List<DueRecord>>(emptyList())
    private val actions = MutableStateFlow<List<ActionRecord>>(emptyList())
    private val links = MutableStateFlow<List<DocumentLink>>(emptyList())
    private var nextId = 1L
    private var nextActionId = 1L

    /** Puts a request in place as the pipeline would, for a test that starts with one. */
    suspend fun keepAction(documentId: DocumentId, candidate: ActionCandidate) {
        applyActions(documentId, ActionPlan(insert = listOf(candidate), delete = emptyList()), now = 0L)
    }

    override fun observeDue(documentId: DocumentId): Flow<List<DueRecord>> =
        due.map { rows -> rows.filter { it.documentId == documentId } }

    override suspend fun dueOf(documentId: DocumentId): List<DueRecord> = due.value.filter { it.documentId == documentId }

    override suspend fun dueById(id: Long): DueRecord? = due.value.firstOrNull { it.id == id }

    override suspend fun applyDue(documentId: DocumentId, plan: DuePlan, now: Long) {
        val kept = due.value.filterNot { it.id in plan.delete }
        val added = plan.insert.map { candidate ->
            DueRecord(
                id = nextId++,
                documentId = documentId,
                kind = candidate.kind,
                date = candidate.date,
                literal = candidate.literal,
                pageIndex = candidate.pageIndex,
                confidence = candidate.confidence,
                state = DueState.SUGGESTED,
                reminderAt = null,
            )
        }
        due.value = kept + added
    }

    override suspend fun setDueState(id: Long, state: DueState, reminderAt: Long?, now: Long) {
        due.value = due.value.map { row ->
            if (row.id != id) row else row.copy(state = state, reminderAt = if (state == DueState.REMINDER_SET) reminderAt else null)
        }
    }

    override suspend fun replaceFingerprints(documentId: DocumentId, rows: List<PageFingerprint>, now: Long) = Unit

    override suspend fun fingerprintsOf(documentId: DocumentId): List<PageFingerprint> = emptyList()

    override suspend fun documentsWithoutFingerprints(): List<DocumentId> = emptyList()

    override suspend fun pageHashesExcept(documentId: DocumentId): Map<DocumentId, List<Long>> = emptyMap()

    override fun observeActions(documentId: DocumentId): Flow<List<ActionRecord>> =
        actions.map { rows -> rows.filter { it.documentId == documentId } }

    override suspend fun actionsOf(documentId: DocumentId): List<ActionRecord> = actions.value.filter { it.documentId == documentId }

    override suspend fun actionById(id: Long): ActionRecord? = actions.value.firstOrNull { it.id == id }

    override suspend fun applyActions(documentId: DocumentId, plan: ActionPlan, now: Long) {
        val kept = actions.value.filterNot { it.id in plan.delete }
        val added = plan.insert.map { candidate ->
            ActionRecord(
                id = nextActionId++,
                documentId = documentId,
                kind = candidate.kind,
                literal = candidate.literal,
                itemKey = candidate.itemKey,
                pageIndex = candidate.pageIndex,
                confidence = candidate.confidence,
                state = DueState.SUGGESTED,
                reminderAt = null,
            )
        }
        actions.value = kept + added
    }

    override suspend fun setActionState(id: Long, state: DueState, reminderAt: Long?, now: Long) {
        actions.value = actions.value.map { row ->
            if (row.id != id) row else row.copy(state = state, reminderAt = if (state == DueState.REMINDER_SET) reminderAt else null)
        }
    }

    override suspend fun replaceReferences(documentId: DocumentId, values: Set<String>) = Unit

    override suspend fun referencesOf(documentId: DocumentId): List<String> = emptyList()

    override suspend fun documentsWithReferences(values: Collection<String>, excluding: DocumentId): Set<DocumentId> = emptySet()

    override suspend fun documentsWithIssuer(issuer: String, excluding: DocumentId): Set<DocumentId> = emptySet()

    override suspend fun pageTextOf(documentId: DocumentId): String = ""

    override suspend fun linksOf(documentId: DocumentId): List<DocumentLink> =
        links.value.filter { it.from == documentId || it.to == documentId }

    override suspend fun addLink(link: DocumentLink, now: Long) {
        require(link.from != link.to)
        if (links.value.none { it.from == link.from && it.to == link.to }) links.value = links.value + link
    }

    override suspend fun removeLink(from: DocumentId, to: DocumentId) {
        links.value = links.value.filterNot { it.from == from && it.to == to }
    }

    /** Puts a due date in place as the pipeline would, for a test that starts with one. */
    suspend fun keep(documentId: DocumentId, candidate: DueCandidate) {
        applyDue(documentId, DuePlan(insert = listOf(candidate), delete = emptyList()), now = 0L)
    }
}

/** Records what the scheduler asked for. */
internal class ProactiveFakeQueue : ReminderQueue {
    val enqueued = mutableListOf<Pair<String, ReminderData>>()
    val cancelled = mutableListOf<String>()

    override fun enqueue(name: String, delayMillis: Long, data: ReminderData) {
        enqueued += name to data
    }

    override fun cancel(name: String) {
        cancelled += name
    }
}
