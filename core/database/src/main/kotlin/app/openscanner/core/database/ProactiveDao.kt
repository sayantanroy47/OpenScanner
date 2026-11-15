// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import app.openscanner.core.model.NameSortKey
import kotlinx.coroutines.flow.Flow

/** One page's hash of another document, for the duplicate check (M6 6.3, FR-AI-016). */
class PageHashRow(
    val documentId: String,
    val dhash: Long,
)

/**
 * The proactive tables (M6 6.3): due dates, page fingerprints, reference numbers and the links a person made.
 *
 * Every write is made by `ProactiveStore`, and the reads that answer "see also" and "duplicate" are here so the queries
 * can be checked against the schema. A caller never passes an empty list to an `IN (...)` query; it returns before asking.
 */
@Dao
interface ProactiveDao {
    @Query("SELECT * FROM document_due WHERE documentId = :documentId ORDER BY dueDate ASC, kind ASC")
    suspend fun dueOf(documentId: String): List<DocumentDueEntity>

    @Query("SELECT * FROM document_due WHERE documentId = :documentId ORDER BY dueDate ASC, kind ASC")
    fun observeDue(documentId: String): Flow<List<DocumentDueEntity>>

    @Query("SELECT * FROM document_due WHERE id = :id")
    suspend fun dueById(id: Long): DocumentDueEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDue(rows: List<DocumentDueEntity>)

    @Query("UPDATE document_due SET state = :state, reminderAt = :reminderAt, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setDueState(id: Long, state: String, reminderAt: Long?, updatedAt: Long)

    /** Only a plain suggestion is removed: a reminder or a dismissal set while the reading ran is the person's and is not lost to the merge. */
    @Query("DELETE FROM document_due WHERE id IN (:ids) AND state = 'SUGGESTED'")
    suspend fun deleteDue(ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFingerprints(rows: List<PageFingerprintEntity>)

    @Query("SELECT * FROM page_fingerprint WHERE documentId = :documentId ORDER BY pageIndex ASC")
    suspend fun fingerprintsOf(documentId: String): List<PageFingerprintEntity>

    /**
     * The hashes of every page that is not blank, of every document but [excludeId] that is not in the trash, in page order within
     * a document. A trashed copy is not offered as a duplicate: the person has already put it away.
     */
    @Query(
        "SELECT f.documentId AS documentId, f.dhash AS dhash FROM page_fingerprint f " +
            "JOIN document d ON d.id = f.documentId " +
            "WHERE f.blank = 0 AND f.documentId != :excludeId AND d.trashedAt IS NULL " +
            "ORDER BY f.documentId ASC, f.pageIndex ASC",
    )
    suspend fun pageHashesExcept(excludeId: String): List<PageHashRow>

    /** The documents not in the trash that have pages and no fingerprint at all: made before fingerprints were kept. */
    @Query(
        "SELECT DISTINCT p.documentId FROM page p JOIN document d ON d.id = p.documentId " +
            "WHERE d.trashedAt IS NULL AND p.documentId NOT IN (SELECT documentId FROM page_fingerprint)",
    )
    suspend fun documentsWithoutFingerprints(): List<String>

    @Query("DELETE FROM page_fingerprint WHERE documentId = :documentId")
    suspend fun deleteFingerprints(documentId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReferences(rows: List<DocumentReferenceEntity>)

    @Query("DELETE FROM document_reference WHERE documentId = :documentId")
    suspend fun deleteReferences(documentId: String)

    @Query("SELECT value FROM document_reference WHERE documentId = :documentId ORDER BY value ASC")
    suspend fun referencesOf(documentId: String): List<String>

    /** The other documents that carry any of [values] as a reference number. */
    @Query(
        "SELECT DISTINCT documentId FROM document_reference " +
            "WHERE value IN (:values) AND documentId != :excludeId " +
            "AND documentId IN (SELECT id FROM document WHERE trashedAt IS NULL)",
    )
    suspend fun documentsWithReferences(values: List<String>, excludeId: String): List<String>

    /**
     * The other documents whose issuer, read by the naming stage, is [issuer] as a person would read it: case and accents do not count,
     * which is [NameSortKey]. SQLite's `lower()` folds ASCII only, so "SOCIÉTÉ" and "Société" never met through it (R14c-015). The rows are
     * compared in Kotlin: there is one issuer per document, so the read is small.
     */
    @Transaction
    suspend fun documentsWithIssuer(issuer: String, excludeId: String): List<String> {
        val key = NameSortKey.of(issuer)
        if (key.isEmpty()) return emptyList()
        return issuerRowsExcept(excludeId)
            .filter { NameSortKey.of(it.value) == key }
            .map { it.documentId }
            .distinct()
    }

    /** The issuer rows of the live documents other than [excludeId]. */
    @Query(
        "SELECT documentId AS documentId, value AS value FROM extracted_field " +
            "WHERE field = 'ISSUER' AND documentId != :excludeId " +
            "AND documentId IN (SELECT id FROM document WHERE trashedAt IS NULL)",
    )
    suspend fun issuerRowsExcept(excludeId: String): List<IssuerValueRow>

    /**
     * The recognised text of each page of [documentId], in page order. The order comes from the page's index, not its id: page ids
     * are random, so ordering by id would shuffle a document's pages.
     */
    @Query(
        "SELECT pt.text FROM page_text pt JOIN page p ON p.id = pt.pageId " +
            "WHERE pt.documentId = :documentId ORDER BY p.pageIndex ASC",
    )
    suspend fun pageTextOf(documentId: String): List<String>

    @Query("SELECT * FROM document_action WHERE documentId = :documentId ORDER BY pageIndex ASC, id ASC")
    suspend fun actionsOf(documentId: String): List<DocumentActionEntity>

    @Query("SELECT * FROM document_action WHERE documentId = :documentId ORDER BY pageIndex ASC, id ASC")
    fun observeActions(documentId: String): Flow<List<DocumentActionEntity>>

    @Query("SELECT * FROM document_action WHERE id = :id")
    suspend fun actionById(id: Long): DocumentActionEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertActions(rows: List<DocumentActionEntity>)

    @Query("UPDATE document_action SET state = :state, reminderAt = :reminderAt, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setActionState(id: Long, state: String, reminderAt: Long?, updatedAt: Long)

    @Query("DELETE FROM document_action WHERE id IN (:ids) AND state = 'SUGGESTED'")
    suspend fun deleteActions(ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLink(link: DocumentLinkEntity)

    @Query("DELETE FROM document_link WHERE fromDocumentId = :fromId AND toDocumentId = :toId")
    suspend fun deleteLink(fromId: String, toId: String)

    /** Every link that starts or ends at [documentId]. */
    @Query("SELECT * FROM document_link WHERE fromDocumentId = :documentId OR toDocumentId = :documentId")
    suspend fun linksOf(documentId: String): List<DocumentLinkEntity>
}
