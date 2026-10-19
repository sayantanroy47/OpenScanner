// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.DocumentActionEntity
import app.openscanner.core.database.DocumentDueEntity
import app.openscanner.core.database.DocumentLinkEntity
import app.openscanner.core.database.DocumentReferenceEntity
import app.openscanner.core.database.PageFingerprintEntity
import app.openscanner.core.database.ProactiveDao
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * What the proactive features keep (M6 6.3): due dates, page fingerprints, reference numbers and the links a person made.
 *
 * An interface so the logic that reads and writes it is tested against an in-memory store on the host. [RoomProactiveStore] is
 * the one used by the app. Nothing here schedules anything and nothing here sends anything: the store records what was read
 * and what the person decided.
 */
interface ProactiveStore {
    /** The due dates kept for [documentId], in date order, as they change. */
    fun observeDue(documentId: DocumentId): Flow<List<DueRecord>>

    suspend fun dueOf(documentId: DocumentId): List<DueRecord>

    suspend fun dueById(id: Long): DueRecord?

    /** Applies a merge made by [DueMerge.plan]: inserts the new suggestions and removes the ones no longer found. */
    suspend fun applyDue(documentId: DocumentId, plan: DuePlan, now: Long)

    /** Sets a due date's state. [reminderAt] is kept only for [DueState.REMINDER_SET]; any other state clears it. */
    suspend fun setDueState(id: Long, state: DueState, reminderAt: Long?, now: Long)

    /** Replaces the fingerprints of [documentId]'s pages. */
    suspend fun replaceFingerprints(documentId: DocumentId, rows: List<PageFingerprint>, now: Long)

    suspend fun fingerprintsOf(documentId: DocumentId): List<PageFingerprint>

    /** The documents, not in the trash, that have pages and no fingerprint kept for any of them. */
    suspend fun documentsWithoutFingerprints(): List<DocumentId>

    /**
     * The hashes of the non-blank pages of every other document, in page order, keyed by the document they belong to. A document
     * with no such page is not in the map.
     */
    suspend fun pageHashesExcept(documentId: DocumentId): Map<DocumentId, List<Long>>

    /** The requests kept for [documentId] (FR-AI-011), in page order, as they change. */
    fun observeActions(documentId: DocumentId): Flow<List<ActionRecord>>

    suspend fun actionsOf(documentId: DocumentId): List<ActionRecord>

    suspend fun actionById(id: Long): ActionRecord?

    /** Applies a merge made by [ActionMerge.plan]. */
    suspend fun applyActions(documentId: DocumentId, plan: ActionPlan, now: Long)

    /** Sets a request's state. [reminderAt] is kept only for [DueState.REMINDER_SET]. */
    suspend fun setActionState(id: Long, state: DueState, reminderAt: Long?, now: Long)

    /** Replaces the reference numbers kept for [documentId] with [values]. */
    suspend fun replaceReferences(documentId: DocumentId, values: Set<String>)

    suspend fun referencesOf(documentId: DocumentId): List<String>

    /** The other documents that carry any of [values] as a reference number. */
    suspend fun documentsWithReferences(values: Collection<String>, excluding: DocumentId): Set<DocumentId>

    /** The other documents whose issuer is [issuer], ignoring case. */
    suspend fun documentsWithIssuer(issuer: String, excluding: DocumentId): Set<DocumentId>

    /** The recognised text of every page of [documentId], joined with line breaks, in page order. */
    suspend fun pageTextOf(documentId: DocumentId): String

    /** Every link that starts or ends at [documentId]. */
    suspend fun linksOf(documentId: DocumentId): List<DocumentLink>

    suspend fun addLink(link: DocumentLink, now: Long)

    suspend fun removeLink(from: DocumentId, to: DocumentId)
}

/** The [ProactiveStore] the app uses, over the Room tables of schema 12. */
class RoomProactiveStore(
    private val dao: ProactiveDao,
    private val dispatchers: AppDispatchers,
) : ProactiveStore {
    override fun observeDue(documentId: DocumentId): Flow<List<DueRecord>> =
        dao.observeDue(documentId.value).map { rows -> rows.mapNotNull(::toDue) }

    override suspend fun dueOf(documentId: DocumentId): List<DueRecord> = withContext(dispatchers.io) {
        dao.dueOf(documentId.value).mapNotNull(::toDue)
    }

    override suspend fun dueById(id: Long): DueRecord? = withContext(dispatchers.io) {
        dao.dueById(id)?.let(::toDue)
    }

    override suspend fun applyDue(documentId: DocumentId, plan: DuePlan, now: Long) = withContext(dispatchers.io) {
        if (plan.delete.isNotEmpty()) dao.deleteDue(plan.delete)
        if (plan.insert.isNotEmpty()) {
            dao.insertDue(
                plan.insert.map { candidate ->
                    DocumentDueEntity(
                        documentId = documentId.value,
                        kind = candidate.kind.name,
                        dueDate = candidate.date.toString(),
                        literal = candidate.literal,
                        pageIndex = candidate.pageIndex,
                        confidence = candidate.confidence,
                        state = DueState.SUGGESTED.name,
                        reminderAt = null,
                        createdAt = now,
                        updatedAt = now,
                    )
                },
            )
        }
    }

    override suspend fun setDueState(id: Long, state: DueState, reminderAt: Long?, now: Long) = withContext(dispatchers.io) {
        dao.setDueState(id, state.name, if (state == DueState.REMINDER_SET) reminderAt else null, now)
    }

    override suspend fun replaceFingerprints(documentId: DocumentId, rows: List<PageFingerprint>, now: Long) =
        withContext(dispatchers.io) {
            dao.deleteFingerprints(documentId.value)
            if (rows.isNotEmpty()) {
                dao.upsertFingerprints(
                    rows.map { row ->
                        PageFingerprintEntity(
                            pageId = row.pageId,
                            documentId = documentId.value,
                            pageIndex = row.pageIndex,
                            dhash = row.dhash,
                            blank = row.blank,
                            computedAt = now,
                        )
                    },
                )
            }
        }

    override suspend fun fingerprintsOf(documentId: DocumentId): List<PageFingerprint> = withContext(dispatchers.io) {
        dao.fingerprintsOf(documentId.value).map { row ->
            PageFingerprint(pageId = row.pageId, pageIndex = row.pageIndex, dhash = row.dhash, blank = row.blank)
        }
    }

    override suspend fun documentsWithoutFingerprints(): List<DocumentId> = withContext(dispatchers.io) {
        dao.documentsWithoutFingerprints().map { DocumentId(it) }
    }

    override suspend fun pageHashesExcept(documentId: DocumentId): Map<DocumentId, List<Long>> =
        withContext(dispatchers.io) {
            dao.pageHashesExcept(documentId.value)
                .groupBy({ DocumentId(it.documentId) }, { it.dhash })
        }

    override fun observeActions(documentId: DocumentId): Flow<List<ActionRecord>> =
        dao.observeActions(documentId.value).map { rows -> rows.mapNotNull(::toAction) }

    override suspend fun actionsOf(documentId: DocumentId): List<ActionRecord> = withContext(dispatchers.io) {
        dao.actionsOf(documentId.value).mapNotNull(::toAction)
    }

    override suspend fun actionById(id: Long): ActionRecord? = withContext(dispatchers.io) {
        dao.actionById(id)?.let(::toAction)
    }

    override suspend fun applyActions(documentId: DocumentId, plan: ActionPlan, now: Long) = withContext(dispatchers.io) {
        if (plan.delete.isNotEmpty()) dao.deleteActions(plan.delete)
        if (plan.insert.isNotEmpty()) {
            dao.insertActions(
                plan.insert.map { candidate ->
                    DocumentActionEntity(
                        documentId = documentId.value,
                        kind = candidate.kind.name,
                        literal = candidate.literal,
                        itemKey = candidate.itemKey,
                        pageIndex = candidate.pageIndex,
                        confidence = candidate.confidence,
                        state = DueState.SUGGESTED.name,
                        reminderAt = null,
                        createdAt = now,
                        updatedAt = now,
                    )
                },
            )
        }
    }

    override suspend fun setActionState(id: Long, state: DueState, reminderAt: Long?, now: Long) = withContext(dispatchers.io) {
        dao.setActionState(id, state.name, if (state == DueState.REMINDER_SET) reminderAt else null, now)
    }

    private fun toAction(row: DocumentActionEntity): ActionRecord? {
        val kind = ActionKind.entries.firstOrNull { it.name == row.kind } ?: return null
        val state = DueState.entries.firstOrNull { it.name == row.state } ?: return null
        return ActionRecord(
            id = row.id,
            documentId = DocumentId(row.documentId),
            kind = kind,
            literal = row.literal,
            itemKey = row.itemKey,
            pageIndex = row.pageIndex,
            confidence = row.confidence,
            state = state,
            reminderAt = row.reminderAt,
        )
    }

    override suspend fun replaceReferences(documentId: DocumentId, values: Set<String>) = withContext(dispatchers.io) {
        dao.deleteReferences(documentId.value)
        if (values.isNotEmpty()) {
            dao.insertReferences(values.map { DocumentReferenceEntity(documentId = documentId.value, value = it) })
        }
    }

    override suspend fun referencesOf(documentId: DocumentId): List<String> = withContext(dispatchers.io) {
        dao.referencesOf(documentId.value)
    }

    override suspend fun documentsWithReferences(values: Collection<String>, excluding: DocumentId): Set<DocumentId> =
        withContext(dispatchers.io) {
            if (values.isEmpty()) {
                emptySet()
            } else {
                dao.documentsWithReferences(values.toList(), excluding.value).mapTo(HashSet()) { DocumentId(it) }
            }
        }

    override suspend fun documentsWithIssuer(issuer: String, excluding: DocumentId): Set<DocumentId> =
        withContext(dispatchers.io) {
            if (issuer.isBlank()) {
                emptySet()
            } else {
                dao.documentsWithIssuer(issuer.trim(), excluding.value).mapTo(HashSet()) { DocumentId(it) }
            }
        }

    override suspend fun pageTextOf(documentId: DocumentId): String = withContext(dispatchers.io) {
        dao.pageTextOf(documentId.value).joinToString("\n")
    }

    override suspend fun linksOf(documentId: DocumentId): List<DocumentLink> = withContext(dispatchers.io) {
        dao.linksOf(documentId.value).map { row ->
            DocumentLink(
                from = DocumentId(row.fromDocumentId),
                to = DocumentId(row.toDocumentId),
                kind = LinkKind.parse(row.kind),
            )
        }
    }

    override suspend fun addLink(link: DocumentLink, now: Long) = withContext(dispatchers.io) {
        require(link.from != link.to) { "a document cannot be linked to itself" }
        dao.insertLink(
            DocumentLinkEntity(
                fromDocumentId = link.from.value,
                toDocumentId = link.to.value,
                kind = link.kind.name,
                createdAt = now,
            ),
        )
    }

    override suspend fun removeLink(from: DocumentId, to: DocumentId) = withContext(dispatchers.io) {
        dao.deleteLink(from.value, to.value)
    }

    /** A row this build cannot read (a state or a kind a newer build wrote) is no due date, not a crash. */
    private fun toDue(row: DocumentDueEntity): DueRecord? {
        val kind = DueKind.entries.firstOrNull { it.name == row.kind } ?: return null
        val state = DueState.entries.firstOrNull { it.name == row.state } ?: return null
        val date = runCatching { LocalDate.parse(row.dueDate) }.getOrNull() ?: return null
        return DueRecord(
            id = row.id,
            documentId = DocumentId(row.documentId),
            kind = kind,
            date = date,
            literal = row.literal,
            pageIndex = row.pageIndex,
            confidence = row.confidence,
            state = state,
            reminderAt = row.reminderAt,
        )
    }
}
