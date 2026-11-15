// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

/** A folder and how many live documents sit directly in it (the count is for the folder tile, not the subtree). */
class FolderRow(
    val id: String,
    val parentId: String?,
    val name: String,
    val color: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val documentCount: Int,
)

/** A tag and how many live documents carry it. */
class TagRow(
    val id: String,
    val name: String,
    val documentCount: Int,
)

/**
 * A document's organising state (folder, colour label, pin), read before a bulk action so the action can be taken back exactly:
 * an undo puts each field back as it was, not as the bulk action left it.
 */
class DocumentLabelRow(
    val id: String,
    val folderId: String?,
    val color: String?,
    val pinned: Boolean,
)

/**
 * The folder tree (FR-LIB-002, schema 10).
 *
 * The tree is written only by `FolderRepository`, which keeps it acyclic and clears `document.folderId` in the same transaction
 * that removes a folder. The queries here are what the library and the folder picker read.
 */
@Dao
interface FolderDao {
    /** The folders directly inside [parentId] (null for the top level), by name, with their own document counts. */
    @Query(
        """
        SELECT f.id AS id, f.parentId AS parentId, f.name AS name, f.color AS color,
               f.createdAt AS createdAt, f.updatedAt AS updatedAt,
               (SELECT COUNT(*) FROM document d WHERE d.folderId = f.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM folder f
        WHERE f.parentId IS :parentId
        ORDER BY f.sortKey ASC, f.name ASC, f.id ASC
        """,
    )
    fun observeChildren(parentId: String?): Flow<List<FolderRow>>

    /** Every folder, by name: the folder picker and the search filter draw the tree from this. */
    @Query(
        """
        SELECT f.id AS id, f.parentId AS parentId, f.name AS name, f.color AS color,
               f.createdAt AS createdAt, f.updatedAt AS updatedAt,
               (SELECT COUNT(*) FROM document d WHERE d.folderId = f.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM folder f
        ORDER BY f.sortKey ASC, f.name ASC, f.id ASC
        """,
    )
    fun observeAll(): Flow<List<FolderRow>>

    @Query("SELECT * FROM folder WHERE id = :id")
    suspend fun byId(id: String): FolderEntity?

    @Query("SELECT * FROM folder WHERE parentId IS :parentId")
    suspend fun children(parentId: String?): List<FolderEntity>

    @Query("SELECT * FROM folder")
    suspend fun all(): List<FolderEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(folder: FolderEntity)

    @Update
    suspend fun update(folder: FolderEntity)

    /** Moves one folder under another (or to the top level for null). The repository checks the move keeps the tree acyclic. */
    @Query("UPDATE folder SET parentId = :parentId WHERE id = :id")
    suspend fun setParent(id: String, parentId: String?)

    /**
     * Renames one folder in place: the name, its sort key ([sortKey] is `NameSortKey.of(name)`) and the change time, and nothing
     * else. A whole-row write would put back a parent or colour that a move or a colour change made after the row was read (R14a-016).
     * Returns the rows changed, so a folder removed meanwhile reads as a failure rather than a saved rename.
     */
    @Query("UPDATE folder SET name = :name, sortKey = :sortKey, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: String, name: String, sortKey: String, now: Long): Int

    /** Sets or clears one folder's colour label in place (null for none); the change time is written with it. Returns the rows changed. */
    @Query("UPDATE folder SET color = :color, updatedAt = :now WHERE id = :id")
    suspend fun setColor(id: String, color: String?, now: Long): Int

    @Query("DELETE FROM folder WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * Takes [folderId] out of the tree and keeps what is in it (A14b-011): [moveDocuments] puts its documents where they go, its subfolders
     * [childIds] move up to [parentId], and then the folder is deleted. One transaction, so a failure part-way leaves the tree and the
     * documents as they were, rather than documents moved out of a folder that is still there. The document writes are the document DAO's,
     * passed in as a block: its calls run inside this transaction, so they land or roll back with the folder rows.
     */
    @Transaction
    suspend fun removeKeeping(folderId: String, parentId: String?, childIds: List<String>, moveDocuments: suspend () -> Unit) {
        moveDocuments()
        childIds.forEach { setParent(it, parentId) }
        delete(folderId)
    }

    /**
     * Takes the folders out of the tree and trashes what is in them (A14b-011), in one transaction. [folderIds] are given leaves first, so
     * no row is removed while a child still names it. [trashDocuments] holds the document writes, which run inside this transaction.
     */
    @Transaction
    suspend fun removeTrashing(folderIds: List<String>, trashDocuments: suspend () -> Unit) {
        trashDocuments()
        folderIds.forEach { delete(it) }
    }

    /** How many folders there are (diagnostics and the tree tests). */
    @Query("SELECT COUNT(*) FROM folder")
    suspend fun count(): Int
}

/**
 * Tags and which documents carry them (FR-LIB-002, schema 10).
 *
 * The join table is written here, by the tag repository. Rows go away with their document or their tag (cascade), so a
 * deleted document leaves no tag behind on it.
 */
@Dao
interface TagDao {
    @Query(
        """
        SELECT t.id AS id, t.name AS name,
               (SELECT COUNT(*) FROM document_tag dt JOIN document d ON d.id = dt.documentId
                WHERE dt.tagId = t.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM tag t
        ORDER BY t.sortKey ASC, t.name ASC, t.id ASC
        """,
    )
    fun observeAll(): Flow<List<TagRow>>

    /** The tags one document carries, by name. */
    @Query(
        """
        SELECT t.id AS id, t.name AS name,
               (SELECT COUNT(*) FROM document_tag dt JOIN document d ON d.id = dt.documentId
                WHERE dt.tagId = t.id AND d.trashedAt IS NULL AND d.isDraft = 0) AS documentCount
        FROM tag t
        JOIN document_tag link ON link.tagId = t.id
        WHERE link.documentId = :documentId
        ORDER BY t.sortKey ASC, t.name ASC, t.id ASC
        """,
    )
    fun observeOfDocument(documentId: String): Flow<List<TagRow>>

    @Query("SELECT * FROM tag WHERE id = :id")
    suspend fun byId(id: String): TagEntity?

    /**
     * The tags whose name has this sort key (schema 29): the candidates for "a tag with this name". The repository picks the one whose
     * name is the same to a person (`NameSortKey.sameName`: "Tax" and "tax" are one tag, "Café" and "CAFÉ" too), which
     * `COLLATE NOCASE` could only do for A to Z.
     */
    @Query("SELECT * FROM tag WHERE sortKey = :sortKey ORDER BY name ASC, id ASC")
    suspend fun withSortKey(sortKey: String): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(tag: TagEntity)

    /** Renames a tag; [sortKey] is `NameSortKey.of(name)`, written with it (schema 29). */
    @Query("UPDATE tag SET name = :name, sortKey = :sortKey WHERE id = :id")
    suspend fun rename(id: String, name: String, sortKey: String)

    @Query("DELETE FROM tag WHERE id = :id")
    suspend fun delete(id: String)

    /** Adds links; a pair that is already there is left as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(links: List<DocumentTagEntity>)

    @Query("DELETE FROM document_tag WHERE documentId = :documentId AND tagId = :tagId")
    suspend fun unlink(documentId: String, tagId: String)

    /**
     * Removes [remove] and adds [add] in one transaction: a bulk untag, or the undo of a tag change. A failure part-way leaves
     * every link as it was, rather than some documents changed and an error with nothing to undo.
     */
    @Transaction
    suspend fun changeLinks(remove: List<DocumentTagEntity>, add: List<DocumentTagEntity>) {
        remove.forEach { unlink(it.documentId, it.tagId) }
        if (add.isNotEmpty()) link(add)
    }

    /** Every link for these documents, so a bulk tag can record which pairs it actually added. */
    @Query("SELECT * FROM document_tag WHERE documentId IN (:documentIds)")
    suspend fun linksOf(documentIds: List<String>): List<DocumentTagEntity>

    /** Every link of one tag, so deleting a tag can be taken back with its links. */
    @Query("SELECT * FROM document_tag WHERE tagId = :tagId")
    suspend fun linksOfTag(tagId: String): List<DocumentTagEntity>

    /**
     * Deletes a tag and returns the links it had, read in the same transaction (R14b-C10): a link added between a separate read and the
     * delete would be removed by the cascade and missing from the undo.
     */
    @Transaction
    suspend fun removeReturningLinks(id: String): List<DocumentTagEntity> {
        val links = linksOfTag(id)
        delete(id)
        return links
    }

    /**
     * Puts a deleted tag back with its links, in one transaction (R14b-C10). Links to a document purged since the removal are left out:
     * the foreign key would refuse them, and the whole undo with them, after the tag was already back.
     */
    @Transaction
    suspend fun restoreRemoved(tag: TagEntity, links: List<DocumentTagEntity>) {
        insert(tag)
        if (links.isEmpty()) return
        val alive = links.map { it.documentId }.distinct().chunked(ID_CHUNK).flatMap { existingDocumentIds(it) }.toSet()
        val kept = links.filter { it.documentId in alive }
        if (kept.isNotEmpty()) link(kept)
    }

    /** Which of [ids] name a document row (any state): the documents a link may still point at. */
    @Query("SELECT id FROM document WHERE id IN (:ids)")
    suspend fun existingDocumentIds(ids: List<String>): List<String>

    @Query("SELECT COUNT(*) FROM tag")
    suspend fun count(): Int
}

/** How many ids one `IN` list of [TagDao.restoreRemoved] binds, under SQLite's bound-value limit. */
private const val ID_CHUNK = 900
