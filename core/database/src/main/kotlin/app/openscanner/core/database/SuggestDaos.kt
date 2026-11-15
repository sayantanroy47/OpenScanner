// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/** A correspondent and how many live documents come from it. */
class CorrespondentRow(
    val id: String,
    val name: String,
    val taxId: String?,
    val iban: String?,
    val documentCount: Int,
)

/** A correspondent that has a letterhead hash, with the hash, for matching a new letterhead against it. */
class LogoRow(
    val id: String,
    val name: String,
    val logoHash: Long,
)

/** The issuer read from one document's text, for finding the issuers that repeat across documents. */
class IssuerValueRow(
    val documentId: String,
    val value: String,
)

/**
 * The inbox of proposals (M6 6.1-01). Written by the suggestion repository, which decides what a proposal is worth; the queries
 * here are what the inbox reads.
 */
@Dao
interface SuggestionDao {
    /**
     * Every pending suggestion of a document that is not in the trash, most confident first. A suggestion of a trashed document is
     * not offered: accepting it would change a document the person has put away.
     */
    @Query(
        "SELECT s.* FROM suggestion s JOIN document d ON d.id = s.documentId " +
            "WHERE s.status = 'PENDING' AND d.trashedAt IS NULL " +
            "ORDER BY s.confidence DESC, s.createdAt DESC, s.id ASC",
    )
    fun observePending(): Flow<List<SuggestionEntity>>

    /**
     * The count the inbox badge shows: the pending suggestions the list shows, plus the held rule matches the list adds to them. The held
     * matches are the newest 200 rule log entries that are still held, as the inbox reads them, so the badge and the list agree.
     */
    @Query(
        "SELECT (SELECT COUNT(*) FROM suggestion s JOIN document d ON d.id = s.documentId " +
            "WHERE s.status = 'PENDING' AND d.trashedAt IS NULL) + " +
            "(SELECT COUNT(*) FROM (SELECT status FROM rule_log ORDER BY at DESC, id DESC LIMIT 200) WHERE status = 'HELD')",
    )
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM suggestion WHERE id = :id")
    suspend fun byId(id: String): SuggestionEntity?

    @Query("SELECT * FROM suggestion WHERE documentId = :documentId ORDER BY createdAt ASC, id ASC")
    suspend fun forDocument(documentId: String): List<SuggestionEntity>

    /** Adds rows. A row whose id is already here is left as it is, so a rejected suggestion never comes back by itself. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(rows: List<SuggestionEntity>)

    @Query("DELETE FROM suggestion WHERE documentId = :documentId AND status = 'PENDING' AND kind = :kind")
    suspend fun deletePendingOfKind(documentId: String, kind: String)

    @Query("DELETE FROM suggestion WHERE documentId = :documentId AND status = 'PENDING' AND kind != :kind")
    suspend fun deletePendingOtherThan(documentId: String, kind: String)

    /**
     * Replaces the pending suggestions of [kind] for one document, in one transaction. Resolved rows are kept as the record. The
     * naming stage owns the `NAME` kind; the suggestion stage owns every other kind, so each replaces only its own.
     */
    @Transaction
    suspend fun replacePendingOfKind(documentId: String, kind: String, rows: List<SuggestionEntity>) {
        deletePendingOfKind(documentId, kind)
        if (rows.isNotEmpty()) insertAll(rows)
    }

    /** Replaces every pending suggestion of a document except those of [kind]; see [replacePendingOfKind]. */
    @Transaction
    suspend fun replacePendingExcept(documentId: String, kind: String, rows: List<SuggestionEntity>) {
        deletePendingOtherThan(documentId, kind)
        if (rows.isNotEmpty()) insertAll(rows)
    }

    /** Records how a suggestion was resolved: its status, the value the person settled on, and when. */
    @Query("UPDATE suggestion SET status = :status, value = :value, resolvedAt = :resolvedAt WHERE id = :id")
    suspend fun resolve(id: String, status: String, value: String, resolvedAt: Long)
}

/** The history of AI changes (M6 6.1-02). Rows are only added and marked undone; nothing here deletes history. */
@Dao
interface AiChangeDao {
    @Query("SELECT * FROM ai_change ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AiChangeEntity>>

    @Query("SELECT * FROM ai_change WHERE id = :id")
    suspend fun byId(id: String): AiChangeEntity?

    @Query("SELECT * FROM ai_change WHERE documentId = :documentId ORDER BY createdAt DESC, id DESC")
    suspend fun forDocument(documentId: String): List<AiChangeEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: AiChangeEntity)

    @Query("UPDATE ai_change SET undoneAt = :undoneAt WHERE id = :id")
    suspend fun markUndone(id: String, undoneAt: Long)
}

/** The examples the personal classifier learns from (M6 6.1-03). */
@Dao
interface ClassifierDao {
    @Query("SELECT * FROM classifier_example WHERE labelKind = :labelKind ORDER BY learnedAt ASC, documentId ASC")
    suspend fun examples(labelKind: String): List<ClassifierExampleEntity>

    @Query("SELECT * FROM classifier_example WHERE documentId = :documentId")
    suspend fun forDocument(documentId: String): List<ClassifierExampleEntity>

    /** One example per document and kind: filing a document again replaces what the learner had. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ClassifierExampleEntity)

    @Query("SELECT COUNT(*) FROM classifier_example WHERE labelKind = :labelKind")
    suspend fun count(labelKind: String): Int

    /** Removes what a document taught the learner for [labelKind], when the filing that taught it was taken back. */
    @Query("DELETE FROM classifier_example WHERE documentId = :documentId AND labelKind = :labelKind")
    suspend fun forget(documentId: String, labelKind: String)
}

/** Correspondents, and which documents they hold (M6 6.1-04, FR-AI-006). */
@Dao
interface CorrespondentDao {
    @Query(
        """
        SELECT c.id AS id, c.name AS name, c.taxId AS taxId, c.iban AS iban,
               (SELECT COUNT(*) FROM document d WHERE d.correspondentId = c.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM correspondent c
        ORDER BY c.sortKey ASC, c.name ASC, c.id ASC
        """,
    )
    fun observeAll(): Flow<List<CorrespondentRow>>

    @Query("SELECT * FROM correspondent WHERE id = :id")
    suspend fun byId(id: String): CorrespondentEntity?

    @Query("SELECT * FROM correspondent WHERE matchKey = :matchKey LIMIT 1")
    suspend fun byKey(matchKey: String): CorrespondentEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: CorrespondentEntity)

    /**
     * The correspondent with [row]'s match key: the one already there, or [row], written now. The look-up and the insert are one
     * transaction, so two accepts of one sender at once find one row rather than the second failing on the unique key.
     */
    @Transaction
    suspend fun insertIfAbsent(row: CorrespondentEntity): CorrespondentEntity {
        byKey(row.matchKey)?.let { return it }
        insert(row)
        return row
    }

    @Query("UPDATE correspondent SET taxId = :taxId, iban = :iban WHERE id = :id")
    suspend fun setIdentifiers(id: String, taxId: String?, iban: String?)

    /** Every correspondent that has a letterhead hash, for matching a letterhead against them. */
    @Query("SELECT id AS id, name AS name, logoHash AS logoHash FROM correspondent WHERE logoHash IS NOT NULL")
    suspend fun withLogos(): List<LogoRow>

    @Query("UPDATE correspondent SET logoHash = :logoHash WHERE id = :id")
    suspend fun setLogo(id: String, logoHash: Long)

    /** The correspondent holding this IBAN or tax ID, if one does: an exact match on a stored identifier. */
    @Query("SELECT * FROM correspondent WHERE (:iban IS NOT NULL AND iban = :iban) OR (:taxId IS NOT NULL AND taxId = :taxId) LIMIT 1")
    suspend fun byIdentifier(iban: String?, taxId: String?): CorrespondentEntity?

    /** Takes a correspondent off every document that names it, in the same transaction that removes it. */
    @Query("UPDATE document SET correspondentId = NULL WHERE correspondentId = :correspondentId")
    suspend fun clearDocuments(correspondentId: String)

    @Query("DELETE FROM correspondent WHERE id = :id")
    suspend fun delete(id: String)

    /** Removes a correspondent and takes it off every document, in one transaction, so no document is left naming a removed one. */
    @Transaction
    suspend fun removeEverywhere(id: String) {
        clearDocuments(id)
        delete(id)
    }

    /** The live documents of one correspondent, most recently changed first. */
    @Query(
        """
        SELECT * FROM document
        WHERE correspondentId = :correspondentId AND trashedAt IS NULL AND isDraft = 0
        ORDER BY updatedAt DESC, id ASC
        """,
    )
    fun observeDocuments(correspondentId: String): Flow<List<DocumentEntity>>

    @Query("UPDATE document SET correspondentId = :correspondentId WHERE id = :documentId")
    suspend fun setForDocument(documentId: String, correspondentId: String?)

    @Query("SELECT correspondentId FROM document WHERE id = :documentId")
    suspend fun correspondentOf(documentId: String): String?

    /** Every issuer read from every document's text, for finding the names that repeat. */
    @Query("SELECT documentId AS documentId, value AS value FROM extracted_field WHERE field = 'ISSUER'")
    suspend fun issuerValues(): List<IssuerValueRow>
}

/** Custom typed fields per document type, and their values per document (M6 6.1-05, FR-AI-007). */
@Dao
interface CustomFieldDao {
    @Query("SELECT * FROM custom_field_def WHERE docType = :docType ORDER BY sortOrder ASC, sortKey ASC, name ASC, id ASC")
    fun observeDefs(docType: String): Flow<List<CustomFieldDefEntity>>

    @Query("SELECT * FROM custom_field_def WHERE docType = :docType ORDER BY sortOrder ASC, sortKey ASC, name ASC, id ASC")
    suspend fun defsFor(docType: String): List<CustomFieldDefEntity>

    @Query("SELECT * FROM custom_field_def WHERE id = :id")
    suspend fun defById(id: String): CustomFieldDefEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDef(row: CustomFieldDefEntity)

    @Query("DELETE FROM custom_field_def WHERE id = :id")
    suspend fun deleteDefRow(id: String)

    /** Removes every value of one field, on every document. */
    @Query("DELETE FROM custom_field_value WHERE fieldId = :fieldId")
    suspend fun deleteValuesOfField(fieldId: String)

    /**
     * Removes a field and its values together, in one transaction: a field removed without its values leaves them on documents with no
     * definition to show them (the custom-field screen never lists them again). The values go first, so a failure part-way changes nothing.
     */
    @Transaction
    suspend fun deleteDef(id: String) {
        deleteValuesOfField(id)
        deleteDefRow(id)
    }

    @Query("SELECT * FROM custom_field_value WHERE documentId = :documentId")
    fun observeValues(documentId: String): Flow<List<CustomFieldValueEntity>>

    @Query("SELECT * FROM custom_field_value WHERE documentId = :documentId")
    suspend fun values(documentId: String): List<CustomFieldValueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertValue(row: CustomFieldValueEntity)

    @Query("DELETE FROM custom_field_value WHERE documentId = :documentId AND fieldId = :fieldId")
    suspend fun deleteValue(documentId: String, fieldId: String)
}
