// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

/** A person with how many live documents are assigned to it (for the entity's tile). */
class PersonRow(
    val id: String,
    val kind: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val documentCount: Int,
)

/** A document assigned to a person, with the expiry of that assignment. */
class PersonDocumentRow(
    @Embedded val document: DocumentEntity,
    val expiresAt: Long?,
)

/** A kit with its checklist counts: [filledCount] lines have a live document in them. */
class KitRow(
    val id: String,
    val name: String,
    val template: String?,
    val sizeCapBytes: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val itemCount: Int,
    val filledCount: Int,
)

/** A document linked to another, the fields the links list shows. */
class LinkedDocumentRow(
    val id: String,
    val title: String,
    val pageCount: Int,
    val updatedAt: Long,
)

/**
 * The IDs & Cards shelf and the sensitive flag (FR-LIB-016, schema 12). Kept apart from `DocumentDao` so that DAO keeps its
 * existing shape: the shelf is a query over documents, not a change to how documents are written.
 */
@Dao
interface CardDao {
    /**
     * The live cards: documents whose source mode is one of [sourceModes]. Ordered by name, so the shelf reads like a wallet
     * and not like a timeline.
     */
    @Query(
        """
        SELECT * FROM document
        WHERE trashedAt IS NULL AND isDraft = 0 AND sourceMode IN (:sourceModes)
        ORDER BY sortTitle ASC, title ASC, id ASC
        """,
    )
    fun observeShelf(sourceModes: List<String>): Flow<List<DocumentEntity>>

    /**
     * Marks a live card sensitive or not. Returns the rows changed: a card trashed or purged meanwhile changes nothing, and the caller
     * must report that rather than a saved flag (R14a-015).
     */
    @Query(
        "UPDATE document SET sensitive = :sensitive, updatedAt = :updatedAt " +
            "WHERE id = :id AND trashedAt IS NULL AND isDraft = 0",
    )
    suspend fun setSensitive(id: String, sensitive: Boolean, updatedAt: Long): Int

    /** Live documents by id, in no particular order: a kit export or a Home tile reads several at once. */
    @Query("SELECT * FROM document WHERE id IN (:ids) AND trashedAt IS NULL AND isDraft = 0")
    suspend fun liveByIds(ids: List<String>): List<DocumentEntity>
}

/**
 * Notes and voice notes on a document (FR-LIB-014). Written only by `NoteRepository`.
 */
@Dao
interface NoteDao {
    /** The kept notes on one document, oldest first, so a list reads in the order the person made them. */
    @Query(
        "SELECT * FROM document_note WHERE documentId = :documentId AND deletedAt IS NULL ORDER BY createdAt ASC, id ASC",
    )
    fun observeOf(documentId: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM document_note WHERE id = :id")
    suspend fun byId(id: String): NoteEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(note: NoteEntity)

    @Update
    suspend fun update(note: NoteEntity)

    /** Every note id, kept or deleted: the startup sweep keeps a voice-note file only while its note row is here (R14a-017). */
    @Query("SELECT id FROM document_note")
    suspend fun allIds(): List<String>

    /** Hides a note and keeps its row and recording, so the undo can bring it back (schema 21). */
    @Query("UPDATE document_note SET deletedAt = :deletedAt WHERE id = :id")
    suspend fun markDeleted(id: String, deletedAt: Long)

    /** Shows a deleted note again: the undo of [markDeleted]. */
    @Query("UPDATE document_note SET deletedAt = NULL WHERE id = :id")
    suspend fun unmarkDeleted(id: String)

    /** Deleted notes that were deleted before [cutoff]: the ones no undo can reach any more, to be removed with their recordings. */
    @Query("SELECT * FROM document_note WHERE deletedAt IS NOT NULL AND deletedAt < :cutoff")
    suspend fun deletedBefore(cutoff: Long): List<NoteEntity>

    @Query("DELETE FROM document_note WHERE id = :id")
    suspend fun delete(id: String)
}

/**
 * Links between documents (FR-LIB-014). Both directions are written together by the repository.
 */
@Dao
interface LinkDao {
    /** The live documents a document is linked to, by title. */
    @Query(
        """
        SELECT d.id AS id, d.title AS title, d.pageCount AS pageCount, d.updatedAt AS updatedAt
        FROM linked_document l
        JOIN document d ON d.id = l.linkedId
        WHERE l.documentId = :documentId AND d.trashedAt IS NULL AND d.isDraft = 0
        ORDER BY d.sortTitle ASC, d.title ASC, d.id ASC
        """,
    )
    fun observeLinked(documentId: String): Flow<List<LinkedDocumentRow>>

    /** Adds links; a pair already there is left as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(links: List<LinkedDocumentEntity>)

    @Query("DELETE FROM linked_document WHERE documentId = :documentId AND linkedId = :linkedId")
    suspend fun unlink(documentId: String, linkedId: String)

    /**
     * Removes the link between two documents in both directions, in one transaction: a process that dies between the two deletes
     * would otherwise leave a link that only one document can see (A14b-012).
     */
    @Transaction
    suspend fun unlinkBoth(first: String, second: String) {
        unlink(first, second)
        unlink(second, first)
    }

    @Query("SELECT COUNT(*) FROM linked_document WHERE documentId = :documentId AND linkedId = :linkedId")
    suspend fun countOf(documentId: String, linkedId: String): Int
}

/**
 * People, pets, vehicles and homes, and the documents assigned to them (FR-LIB-015).
 */
@Dao
interface PersonDao {
    @Query(
        """
        SELECT p.id AS id, p.kind AS kind, p.name AS name, p.createdAt AS createdAt, p.updatedAt AS updatedAt,
               (SELECT COUNT(*) FROM document_person dp JOIN document d ON d.id = dp.documentId
                WHERE dp.personId = p.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM person p
        ORDER BY p.sortKey ASC, p.name ASC, p.id ASC
        """,
    )
    fun observeAll(): Flow<List<PersonRow>>

    /** The people and things one document is assigned to. */
    @Query(
        """
        SELECT p.id AS id, p.kind AS kind, p.name AS name, p.createdAt AS createdAt, p.updatedAt AS updatedAt,
               (SELECT COUNT(*) FROM document_person dp JOIN document d ON d.id = dp.documentId
                WHERE dp.personId = p.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM person p
        JOIN document_person link ON link.personId = p.id
        WHERE link.documentId = :documentId
        ORDER BY p.sortKey ASC, p.name ASC, p.id ASC
        """,
    )
    fun observeOfDocument(documentId: String): Flow<List<PersonRow>>

    @Query("SELECT * FROM person WHERE id = :id")
    suspend fun byId(id: String): PersonEntity?

    @Query("SELECT * FROM person WHERE id = :id")
    fun observeEntity(id: String): Flow<PersonEntity?>

    /** The live documents assigned to a person, the ones with an expiry first (soonest), then by title. */
    @Query(
        """
        SELECT d.*, dp.expiresAt AS expiresAt
        FROM document d
        JOIN document_person dp ON dp.documentId = d.id
        WHERE dp.personId = :personId AND d.trashedAt IS NULL AND d.isDraft = 0
        ORDER BY dp.expiresAt IS NULL ASC, dp.expiresAt ASC, d.sortTitle ASC, d.title ASC, d.id ASC
        """,
    )
    fun observeDocuments(personId: String): Flow<List<PersonDocumentRow>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(person: PersonEntity)

    /**
     * Writes an entity and its assignments in one transaction (a put back from Trash), so the entity never exists without the
     * links it came back with: a later put back would see it present and drop the Trash row with the links in it.
     */
    @Transaction
    suspend fun insertWithLinks(person: PersonEntity, links: List<DocumentPersonEntity>) {
        insert(person)
        if (links.isNotEmpty()) assign(links)
    }

    @Update
    suspend fun update(person: PersonEntity)

    @Query("DELETE FROM person WHERE id = :id")
    suspend fun delete(id: String)

    /** Assigns documents to a person; an assignment already there is left as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun assign(links: List<DocumentPersonEntity>)

    @Query("DELETE FROM document_person WHERE documentId = :documentId AND personId = :personId")
    suspend fun unassign(documentId: String, personId: String)

    @Query("UPDATE document_person SET expiresAt = :expiresAt WHERE documentId = :documentId AND personId = :personId")
    suspend fun setExpiry(documentId: String, personId: String, expiresAt: Long?)

    /**
     * Links [links] and, when [expiresAt] is given, sets that expiry on every one of them (new links and ones already there), in one
     * transaction (R14b-C11): a death between the links and the expiries would leave some documents linked with no expiry.
     */
    @Transaction
    suspend fun assignWithExpiry(links: List<DocumentPersonEntity>, expiresAt: Long?) {
        assign(links)
        if (expiresAt != null) links.forEach { setExpiry(it.documentId, it.personId, expiresAt) }
    }

    @Query("SELECT * FROM document_person WHERE documentId IN (:documentIds)")
    suspend fun assignmentsOf(documentIds: List<String>): List<DocumentPersonEntity>

    /**
     * Every document a person is assigned to, trashed and draft ones included. [observeDocuments] leaves those out because the
     * person's screen lists only live documents, but a delete that cascades the links must keep all of them for its Undo.
     */
    @Query("SELECT * FROM document_person WHERE personId = :personId")
    suspend fun assignmentsOfPerson(personId: String): List<DocumentPersonEntity>

    @Query("SELECT * FROM document_person WHERE documentId = :documentId AND personId = :personId")
    suspend fun assignment(documentId: String, personId: String): DocumentPersonEntity?
}

/**
 * Application kits and their checklists (FR-LIB-017). Written only by `KitRepository`.
 */
@Dao
interface KitDao {
    @Query(
        """
        SELECT k.id AS id, k.name AS name, k.template AS template, k.sizeCapBytes AS sizeCapBytes,
               k.createdAt AS createdAt, k.updatedAt AS updatedAt,
               (SELECT COUNT(*) FROM kit_item i WHERE i.kitId = k.id) AS itemCount,
               (SELECT COUNT(*) FROM kit_item i JOIN document d ON d.id = i.documentId
                WHERE i.kitId = k.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS filledCount
        FROM kit k
        ORDER BY k.sortKey ASC, k.name ASC, k.id ASC
        """,
    )
    fun observeAll(): Flow<List<KitRow>>

    @Query("SELECT * FROM kit WHERE id = :id")
    suspend fun byId(id: String): KitEntity?

    @Query("SELECT * FROM kit WHERE id = :id")
    fun observeEntity(id: String): Flow<KitEntity?>

    @Query("SELECT * FROM kit_item WHERE kitId = :kitId ORDER BY position ASC, id ASC")
    fun observeItems(kitId: String): Flow<List<KitItemEntity>>

    @Query("SELECT * FROM kit_item WHERE kitId = :kitId ORDER BY position ASC, id ASC")
    suspend fun items(kitId: String): List<KitItemEntity>

    @Query("SELECT * FROM kit_item WHERE id = :id")
    suspend fun item(id: String): KitItemEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(kit: KitEntity)

    @Update
    suspend fun update(kit: KitEntity)

    /**
     * Renames one kit in place: the name, its sort key ([sortKey] is `NameSortKey.of(name)`) and the change time only, so a size cap
     * or a template written meanwhile is not put back to what the row held when it was read (R14a-016). Returns the rows changed.
     */
    @Query("UPDATE kit SET name = :name, sortKey = :sortKey, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: String, name: String, sortKey: String, now: Long): Int

    /** Sets or clears one kit's default size cap in place (null for no cap). Returns the rows changed. */
    @Query("UPDATE kit SET sizeCapBytes = :sizeCapBytes, updatedAt = :now WHERE id = :id")
    suspend fun setSizeCap(id: String, sizeCapBytes: Long?, now: Long): Int

    @Query("DELETE FROM kit WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<KitItemEntity>)

    /**
     * Writes a kit and its checklist in one transaction (a new kit from a template, or a put back from Trash), so the kit never
     * exists without its lines: a later put back would see it present and drop the Trash row with the checklist in it.
     */
    @Transaction
    suspend fun insertWithItems(kit: KitEntity, items: List<KitItemEntity>) {
        insert(kit)
        if (items.isNotEmpty()) insertItems(items)
    }

    @Update
    suspend fun updateItem(item: KitItemEntity)

    @Query("DELETE FROM kit_item WHERE id = :id")
    suspend fun deleteItem(id: String)

    /** Points a checklist line at a document, or empties it with null. */
    @Query("UPDATE kit_item SET documentId = :documentId WHERE id = :id")
    suspend fun setItemDocument(id: String, documentId: String?)
}

/**
 * The Home screen's pinned tiles (FR-UX-013). Written only by `HomeTileRepository`.
 */
@Dao
interface HomeTileDao {
    @Query("SELECT * FROM home_tile ORDER BY position ASC, id ASC")
    fun observeAll(): Flow<List<HomeTileEntity>>

    @Query("SELECT * FROM home_tile ORDER BY position ASC, id ASC")
    suspend fun all(): List<HomeTileEntity>

    @Query("SELECT * FROM home_tile WHERE kind = :kind AND targetId = :targetId")
    suspend fun find(kind: String, targetId: String): HomeTileEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(tile: HomeTileEntity)

    @Update
    suspend fun update(tile: HomeTileEntity)

    @Query("DELETE FROM home_tile WHERE kind = :kind AND targetId = :targetId")
    suspend fun delete(kind: String, targetId: String)

    @Query("SELECT COALESCE(MAX(position), -1) FROM home_tile")
    suspend fun maxPosition(): Int

    @Query("UPDATE home_tile SET position = position + 1 WHERE position >= :position")
    suspend fun shiftFrom(position: Int)

    @Query("UPDATE home_tile SET position = position - 1 WHERE position > :position")
    suspend fun closeGapAfter(position: Int)

    /**
     * Adds [tile] at the end of Home, after the highest position, in one transaction. The position [tile] carries is ignored, so two pins
     * at once cannot read the same maximum and write the same position (R14a-019).
     */
    @Transaction
    suspend fun pinAtEnd(tile: HomeTileEntity) {
        insert(tile.copy(position = maxPosition() + 1))
    }

    /**
     * Adds [tile] at [position] (clamped to the Home order), moving the tiles at and after it one place down, in one transaction.
     */
    @Transaction
    suspend fun pinAt(tile: HomeTileEntity, position: Int) {
        val at = position.coerceIn(0, maxPosition() + 1)
        shiftFrom(at)
        insert(tile.copy(position = at))
    }

    /** Removes the tile for [kind] and [targetId] and closes the gap it leaves, in one transaction. A tile not there changes nothing. */
    @Transaction
    suspend fun unpin(kind: String, targetId: String) {
        val gone = find(kind, targetId) ?: return
        delete(kind, targetId)
        closeGapAfter(gone.position)
    }

    /**
     * Moves the tile for [kind] and [targetId] to [position] in the Home order, and renumbers every tile to 0, 1, 2, ... in one transaction,
     * so no two tiles share a position after a move that fails part-way (R14a-019).
     */
    @Transaction
    suspend fun move(kind: String, targetId: String, position: Int) {
        val ordered = all().toMutableList()
        val index = ordered.indexOfFirst { it.kind == kind && it.targetId == targetId }
        if (index < 0) return
        val tile = ordered.removeAt(index)
        ordered.add(position.coerceIn(0, ordered.size), tile)
        ordered.forEachIndexed { i, row -> if (row.position != i) update(row.copy(position = i)) }
    }
}
