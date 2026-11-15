// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.correspondent

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.CorrespondentDao
import app.openscanner.core.database.CorrespondentEntity
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Clock

/** A correspondent as the list shows it: the name, the identifiers kept for it, and how many live documents come from it. */
data class Correspondent(
    val id: String,
    val name: String,
    val taxId: String?,
    val iban: String?,
    val documentCount: Int,
)

/** A correspondent by its id and name, which is all a suggestion needs to attach a document to one. */
data class CorrespondentRef(val id: String, val name: String)

/** A document in a correspondent's list. */
data class CorrespondentDocument(
    val documentId: DocumentId,
    val title: String,
    val updatedAt: Long,
)

/**
 * The people and firms documents come from (M6 6.1-04, FR-AI-006).
 *
 * A correspondent is matched by [CorrespondentKey] on its name, and by an exact IBAN or tax ID once one is stored. Creating one from a
 * suggestion, attaching a document to one, and detaching it are the only writes; deleting a correspondent takes it off every document
 * that named it, in the same call, so no document points at a correspondent that is gone.
 */
class CorrespondentRepository(
    private val dao: CorrespondentDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun observeAll(): Flow<List<Correspondent>> = dao.observeAll().map { rows ->
        rows.map { Correspondent(it.id, it.name, it.taxId, it.iban, it.documentCount) }
    }

    /** The live documents of one correspondent, most recently changed first: the "all documents from ‹issuer›" view. */
    fun observeDocuments(correspondentId: String): Flow<List<CorrespondentDocument>> =
        dao.observeDocuments(correspondentId).map { rows -> rows.map(DocumentEntity::toCorrespondentDocument) }

    suspend fun byId(correspondentId: String): Correspondent? = withContext(dispatchers.io) {
        dao.byId(correspondentId)?.let { Correspondent(it.id, it.name, it.taxId, it.iban, documentCount = 0) }
    }

    /** The correspondent a document names, or null. */
    suspend fun correspondentOf(documentId: DocumentId): String? = withContext(dispatchers.io) {
        dao.correspondentOf(documentId.value)
    }

    /** The correspondent whose key is the key of [name], or null. Reads only: a suggestion does not create one. */
    suspend fun findByName(name: String): CorrespondentRef? = withContext(dispatchers.io) {
        val key = CorrespondentKey.of(name)
        if (key.isEmpty()) return@withContext null
        byNameKey(name, key)?.let { CorrespondentRef(it.id, it.name) }
    }

    /** The correspondent with an exact IBAN or tax ID, or null. */
    suspend fun findByIdentifier(iban: String?, taxId: String?): CorrespondentRef? = withContext(dispatchers.io) {
        if (iban == null && taxId == null) return@withContext null
        dao.byIdentifier(iban, taxId)?.let { CorrespondentRef(it.id, it.name) }
    }

    /**
     * The correspondent called [name], made if there is none. Identifiers given here are kept on an existing correspondent that has
     * none yet, so a later document with the same IBAN finds it. Null when the name has no letters or digits to match on.
     */
    suspend fun ensure(name: String, taxId: String? = null, iban: String? = null): CorrespondentRef? = withContext(dispatchers.io) {
        val displayName = name.trim().take(MAX_NAME)
        val key = CorrespondentKey.of(displayName)
        if (key.isEmpty()) return@withContext null
        val existing = byNameKey(displayName, key)
        if (existing != null) {
            if ((existing.taxId == null && taxId != null) || (existing.iban == null && iban != null)) {
                dao.setIdentifiers(existing.id, existing.taxId ?: taxId, existing.iban ?: iban)
            }
            return@withContext CorrespondentRef(existing.id, existing.name)
        }
        val row = CorrespondentEntity(
            id = newId(),
            matchKey = key,
            name = displayName,
            taxId = taxId,
            iban = iban,
            createdAt = now(),
        )
        try {
            dao.insert(row)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (clash: Exception) {
            // Two accepts can both read no correspondent and both insert: the unique key on the match key refuses the second. The row that
            // won is the correspondent, so it is read back and used; if there is no such row, the failure was something else.
            val winner = byNameKey(displayName, key) ?: throw clash
            if ((winner.taxId == null && taxId != null) || (winner.iban == null && iban != null)) {
                dao.setIdentifiers(winner.id, winner.taxId ?: taxId, winner.iban ?: iban)
            }
            return@withContext CorrespondentRef(winner.id, winner.name)
        }
        CorrespondentRef(row.id, row.name)
    }

    /**
     * The row a name matches: the one with its key, or one stored under the key the name had before diacritics were folded
     * ([CorrespondentKey.legacyOf]), which an earlier build wrote and which this build must still find.
     */
    private suspend fun byNameKey(name: String, key: String): CorrespondentEntity? =
        dao.byKey(key) ?: CorrespondentKey.legacyOf(name).takeIf { it.isNotEmpty() && it != key }?.let { dao.byKey(it) }

    /** Puts [documentId] under [correspondentId], or takes it off for null. Writes nothing else on the document. */
    suspend fun assign(documentId: DocumentId, correspondentId: String?) = withContext(dispatchers.io) {
        dao.setForDocument(documentId.value, correspondentId)
    }

    /** The correspondents that have a letterhead hash, with the hash, for matching a new letterhead against them. */
    suspend fun withLogos(): List<Pair<CorrespondentRef, Long>> = withContext(dispatchers.io) {
        dao.withLogos().map { CorrespondentRef(it.id, it.name) to it.logoHash }
    }

    /** Keeps [logoHash] as the letterhead of [correspondentId] when the correspondent has none yet. */
    suspend fun attachLogo(correspondentId: String, logoHash: Long) = withContext(dispatchers.io) {
        val current = dao.byId(correspondentId) ?: return@withContext
        if (current.logoHash == null) dao.setLogo(correspondentId, logoHash)
    }

    /** Keeps the identifiers a document showed for its correspondent, where the correspondent has none yet. */
    suspend fun attachIdentifiers(correspondentId: String, taxId: String?, iban: String?) = withContext(dispatchers.io) {
        val current = dao.byId(correspondentId) ?: return@withContext
        val newTax = current.taxId ?: taxId
        val newIban = current.iban ?: iban
        if (newTax != current.taxId || newIban != current.iban) dao.setIdentifiers(correspondentId, newTax, newIban)
    }

    /**
     * How many documents other than [except] name the same issuer, where the issuer is read from their text. The count is over distinct
     * documents: an issuer read twice on one document is one document.
     */
    suspend fun issuerDocumentCount(issuerName: String, except: DocumentId): Int = withContext(dispatchers.io) {
        val key = CorrespondentKey.of(issuerName)
        if (key.isEmpty()) return@withContext 0
        dao.issuerValues()
            .asSequence()
            .filter { it.documentId != except.value && CorrespondentKey.of(it.value) == key }
            .map { it.documentId }
            .distinct()
            .count()
    }

    /** Removes a correspondent, and takes it off every document that named it, in one transaction. */
    suspend fun remove(correspondentId: String) = withContext(dispatchers.io) {
        // One transaction: a failure between the two writes cannot leave documents naming a removed correspondent.
        dao.removeEverywhere(correspondentId)
    }

    companion object {
        /** A correspondent's name is kept to this many characters; a longer one is a sentence, not a name. */
        const val MAX_NAME: Int = 120
    }
}

internal fun DocumentEntity.toCorrespondentDocument(): CorrespondentDocument =
    CorrespondentDocument(documentId = DocumentId(id), title = title, updatedAt = updatedAt)
