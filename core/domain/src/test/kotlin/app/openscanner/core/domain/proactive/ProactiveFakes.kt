// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.time.LocalDate

/** An in-memory [ProactiveStore] with the same rules as the Room one: keys, cascades to a document, and state kept per key. */
internal class FakeProactiveStore : ProactiveStore {
    val due = mutableListOf<DueRecord>()
    val fingerprints = HashMap<DocumentId, List<PageFingerprint>>()
    val references = HashMap<DocumentId, Set<String>>()
    val texts = HashMap<DocumentId, String>()
    val issuers = HashMap<DocumentId, String>()
    val links = mutableListOf<DocumentLink>()
    var applyCount = 0
    private var nextId = 1L

    /** Puts a document's text, issuer and fingerprints in place, as the naming and pipeline stages would. */
    fun seed(
        documentId: DocumentId,
        text: String = "",
        issuer: String? = null,
        hashes: List<Long> = emptyList(),
        blank: List<Boolean> = emptyList(),
    ) {
        texts[documentId] = text
        if (issuer != null) issuers[documentId] = issuer
        fingerprints[documentId] = hashes.mapIndexed { index, hash ->
            PageFingerprint(
                pageId = "${documentId.value}-p$index",
                pageIndex = index,
                dhash = hash,
                blank = blank.getOrElse(index) { false },
            )
        }
    }

    override fun observeDue(documentId: DocumentId): Flow<List<DueRecord>> = flowOf(due.filter { it.documentId == documentId })

    override suspend fun dueOf(documentId: DocumentId): List<DueRecord> = due.filter { it.documentId == documentId }

    override suspend fun dueById(id: Long): DueRecord? = due.firstOrNull { it.id == id }

    override suspend fun applyDue(documentId: DocumentId, plan: DuePlan, now: Long) {
        applyCount++
        due.removeAll { it.id in plan.delete }
        plan.insert.forEach { candidate ->
            due += DueRecord(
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
    }

    override suspend fun setDueState(id: Long, state: DueState, reminderAt: Long?, now: Long) {
        val index = due.indexOfFirst { it.id == id }
        if (index < 0) return
        due[index] = due[index].copy(state = state, reminderAt = if (state == DueState.REMINDER_SET) reminderAt else null)
    }

    override suspend fun replaceFingerprints(documentId: DocumentId, rows: List<PageFingerprint>, now: Long) {
        fingerprints[documentId] = rows
    }

    override suspend fun fingerprintsOf(documentId: DocumentId): List<PageFingerprint> =
        fingerprints[documentId].orEmpty().sortedBy { it.pageIndex }

    /** The documents a test says have pages; those with no fingerprints are the ones a backfill reads. */
    val documentsWithPages = mutableSetOf<DocumentId>()

    override suspend fun documentsWithoutFingerprints(): List<DocumentId> =
        documentsWithPages.filter { fingerprints[it].isNullOrEmpty() }

    override suspend fun pageHashesExcept(documentId: DocumentId): Map<DocumentId, List<Long>> =
        fingerprints.filterKeys { it != documentId }
            .mapValues { (_, rows) -> rows.filterNot { it.blank }.sortedBy { it.pageIndex }.map { it.dhash } }
            .filterValues { it.isNotEmpty() }

    val actions = mutableListOf<ActionRecord>()
    private var nextActionId = 1L

    override fun observeActions(documentId: DocumentId): Flow<List<ActionRecord>> =
        flowOf(actions.filter { it.documentId == documentId })

    override suspend fun actionsOf(documentId: DocumentId): List<ActionRecord> = actions.filter { it.documentId == documentId }

    override suspend fun actionById(id: Long): ActionRecord? = actions.firstOrNull { it.id == id }

    override suspend fun applyActions(documentId: DocumentId, plan: ActionPlan, now: Long) {
        actions.removeAll { it.id in plan.delete }
        plan.insert.forEach { candidate ->
            actions += ActionRecord(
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
    }

    override suspend fun setActionState(id: Long, state: DueState, reminderAt: Long?, now: Long) {
        val index = actions.indexOfFirst { it.id == id }
        if (index < 0) return
        actions[index] = actions[index].copy(state = state, reminderAt = if (state == DueState.REMINDER_SET) reminderAt else null)
    }

    override suspend fun replaceReferences(documentId: DocumentId, values: Set<String>) {
        references[documentId] = values
    }

    override suspend fun referencesOf(documentId: DocumentId): List<String> = references[documentId].orEmpty().sorted()

    override suspend fun documentsWithReferences(values: Collection<String>, excluding: DocumentId): Set<DocumentId> =
        references.filter { (id, set) -> id != excluding && set.any { it in values } }.keys.toSet()

    override suspend fun documentsWithIssuer(issuer: String, excluding: DocumentId): Set<DocumentId> =
        issuers.filter { (id, name) -> id != excluding && name.equals(issuer, ignoreCase = true) }.keys.toSet()

    override suspend fun pageTextOf(documentId: DocumentId): String = texts[documentId].orEmpty()

    override suspend fun linksOf(documentId: DocumentId): List<DocumentLink> =
        links.filter { it.from == documentId || it.to == documentId }

    override suspend fun addLink(link: DocumentLink, now: Long) {
        require(link.from != link.to)
        if (links.none { it.from == link.from && it.to == link.to }) links += link
    }

    override suspend fun removeLink(from: DocumentId, to: DocumentId) {
        links.removeAll { it.from == from && it.to == to }
    }
}

/** Records what the scheduler asked the queue to do. */
internal class FakeReminderQueue : ReminderQueue {
    data class Enqueued(val name: String, val delayMillis: Long, val data: ReminderData)

    val enqueued = mutableListOf<Enqueued>()
    val cancelled = mutableListOf<String>()

    override fun enqueue(name: String, delayMillis: Long, data: ReminderData) {
        enqueued += Enqueued(name, delayMillis, data)
    }

    override fun cancel(name: String) {
        cancelled += name
    }
}

/** A due date as it is kept, for tests that start from one. */
internal fun dueRecord(
    id: Long,
    documentId: DocumentId = DocumentId("doc-a"),
    kind: DueKind = DueKind.DUE,
    date: LocalDate = LocalDate.of(2026, 11, 1),
    state: DueState = DueState.SUGGESTED,
    reminderAt: Long? = null,
) = DueRecord(
    id = id,
    documentId = documentId,
    kind = kind,
    date = date,
    literal = date.toString(),
    pageIndex = 0,
    confidence = 0.8f,
    state = state,
    reminderAt = reminderAt,
)
