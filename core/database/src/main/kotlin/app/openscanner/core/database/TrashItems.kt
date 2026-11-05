// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/**
 * One thing in the generic Trash that is not a document (Milestone R D3, schema 26).
 *
 * The columns mirror `TrashItem` in `core:model`. Documents are not written here: they keep their `trashedAt` column. The
 * table has no foreign keys on purpose: a page's document can be purged while the page waits here, and the page's row must
 * outlive it so its handler can still delete its files for good. [payload] is the kind's own JSON, which this table never
 * reads.
 */
@Entity(tableName = "trash_item")
data class TrashItemEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "ownerRef") val ownerRef: String,
    @ColumnInfo(name = "origin") val origin: String?,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "payload") val payload: String,
    @ColumnInfo(name = "sizeBytes") val sizeBytes: Long,
    @ColumnInfo(name = "deletedAt") val deletedAt: Long,
)

@Dao
interface TrashItemDao {
    /** Everything in the generic Trash, newest first, as the Trash screen lists it. */
    @Query("SELECT * FROM trash_item ORDER BY deletedAt DESC, id")
    fun observeAll(): Flow<List<TrashItemEntity>>

    @Query("SELECT * FROM trash_item ORDER BY deletedAt DESC, id")
    suspend fun all(): List<TrashItemEntity>

    @Query("SELECT * FROM trash_item WHERE id = :id")
    suspend fun byId(id: String): TrashItemEntity?

    /** The rows of one kind, newest first: what an owning screen counts for its quiet "Trash, 1 rule" link. */
    @Query("SELECT * FROM trash_item WHERE kind = :kind ORDER BY deletedAt DESC, id")
    fun observeKind(kind: String): Flow<List<TrashItemEntity>>

    /** How many rows of one kind there are, without reading them: the owning screens' counts. */
    @Query("SELECT COUNT(*) FROM trash_item WHERE kind = :kind")
    fun observeKindCount(kind: String): Flow<Int>

    /** How many generic items are in Trash, without reading them: the Library's Trash count reads this on every change. */
    @Query("SELECT COUNT(*) FROM trash_item")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM trash_item WHERE kind = :kind ORDER BY deletedAt DESC, id")
    suspend fun ofKind(kind: String): List<TrashItemEntity>

    /** The rows the purge takes: deleted before [cutoff], in epoch milliseconds. */
    @Query("SELECT * FROM trash_item WHERE deletedAt < :cutoff ORDER BY deletedAt, id")
    suspend fun deletedBefore(cutoff: Long): List<TrashItemEntity>

    /** The space the generic Trash holds, for Storage. */
    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM trash_item")
    fun observeTotalBytes(): Flow<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: TrashItemEntity)

    /** Removes the row only (Put back and Delete forever do the kind's work first). Returns the rows removed. */
    @Query("DELETE FROM trash_item WHERE id = :id")
    suspend fun delete(id: String): Int
}
