// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/** The first page's hash of one other document, for the duplicate check (M6 6.3, FR-AI-016). */
class FirstPageHashRow(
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

    @Query("DELETE FROM document_due WHERE id IN (:ids)")
    suspend fun deleteDue(ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFingerprints(rows: List<PageFingerprintEntity>)

    @Query("SELECT * FROM page_fingerprint WHERE documentId = :documentId ORDER BY pageIndex ASC")
    suspend fun fingerprintsOf(documentId: String): List<PageFingerprintEntity>

    @Query("SELECT documentId AS documentId, dhash AS dhash FROM page_fingerprint WHERE pageIndex = 0 AND documentId != :excludeId")
    suspend fun firstPageHashesExcept(excludeId: String): List<FirstPageHashRow>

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
            "WHERE value IN (:values) AND documentId != :excludeId",
    )
    suspend fun documentsWithReferences(values: List<String>, excludeId: String): List<String>

    /** The other documents whose issuer, read by the naming stage, is [issuer] (ignoring case). */
    @Query(
        "SELECT DISTINCT documentId FROM extracted_field " +
            "WHERE field = 'ISSUER' AND lower(value) = lower(:issuer) AND documentId != :excludeId",
    )
    suspend fun documentsWithIssuer(issuer: String, excludeId: String): List<String>

    /** The recognised text of each page of [documentId], in page order. */
    @Query("SELECT text FROM page_text WHERE documentId = :documentId ORDER BY pageId ASC")
    suspend fun pageTextOf(documentId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLink(link: DocumentLinkEntity)

    @Query("DELETE FROM document_link WHERE fromDocumentId = :fromId AND toDocumentId = :toId")
    suspend fun deleteLink(fromId: String, toId: String)

    /** Every link that starts or ends at [documentId]. */
    @Query("SELECT * FROM document_link WHERE fromDocumentId = :documentId OR toDocumentId = :documentId")
    suspend fun linksOf(documentId: String): List<DocumentLinkEntity>
}
