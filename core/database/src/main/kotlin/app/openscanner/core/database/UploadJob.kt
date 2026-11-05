// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

/**
 * One document's send to one destination (FR-SND-007, NFR-REL-003).
 *
 * The row is the queue's memory: it survives a reboot, it is what the Sending list shows, and it is what makes a retry safe.
 * The unique index on ([documentId], [destinationId]) is the "no duplicate uploads" rule at the storage layer: a second
 * enqueue for the same pair updates this row rather than adding one.
 *
 * [state] is `UploadJobState.name`. [resumeToken] is the destination's open resumable session, kept so a transfer that stopped
 * halfway continues rather than starting again (FR-SND-006).
 */
@Entity(
    tableName = "upload_job",
    indices = [
        // Its leading column also serves the foreign key below, so a document's delete finds its rows without a scan.
        Index(value = ["documentId", "destinationId"], unique = true),
        Index(value = ["state"]),
    ],
    foreignKeys = [
        // A document deleted for good takes its sends with it (schema 29, X3-006): a queue row for a document that is gone could
        // only fail, and stayed in the Sending list for good.
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class UploadJobEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "destinationId") val destinationId: String,
    /**
     * The revision this row is about: a hash of the document's state (its last update and page count) and the export settings,
     * so it is known before anything is exported. A changed document or a changed format is a new revision and so a new send.
     * The SHA-256 of the exported file is a different thing: the destination records it, and it is the file's identity there.
     */
    @ColumnInfo(name = "contentHash") val contentHash: String,
    @ColumnInfo(name = "displayName") val displayName: String,
    @ColumnInfo(name = "state") val state: String,
    /** True for a send that came from auto-export with inbox mode on: its local copy goes to the trash once it is verified. */
    @ColumnInfo(name = "inboxRemove") val inboxRemove: Boolean = false,
    @ColumnInfo(name = "attempts") val attempts: Int = 0,
    /** The destination's id for the file once it is stored there; null until then. Idempotency depends on it. */
    @ColumnInfo(name = "remoteId") val remoteId: String? = null,
    @ColumnInfo(name = "remoteSize") val remoteSize: Long? = null,
    @ColumnInfo(name = "resumeToken") val resumeToken: String? = null,
    @ColumnInfo(name = "bytesDone") val bytesDone: Long = 0,
    @ColumnInfo(name = "bytesTotal") val bytesTotal: Long = 0,
    /** A reason key the Sending list turns into words, when the last attempt did not succeed. */
    @ColumnInfo(name = "reasonKey") val reasonKey: String? = null,
    /** When the next attempt may run, for a retry the service asked for. Null when the queue's backoff decides. */
    @ColumnInfo(name = "nextAttemptAt") val nextAttemptAt: Long? = null,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/** Where a send stands. The name is what is stored. */
enum class UploadJobState {
    /** Waiting for a worker, or for its constraints. */
    QUEUED,

    /** A worker is sending it now. */
    RUNNING,

    /** The last attempt failed for a reason that may clear: the queue will try again. */
    WAITING,

    /** The destination needs the person to sign in before anything else is sent there. */
    NEEDS_SIGN_IN,

    /** It is at the destination. Terminal, unless the file changes. */
    SENT,

    /** It cannot succeed without the person changing something. Terminal until they retry. */
    FAILED,

    /** The person cancelled it. Terminal until they send it again. */
    CANCELLED,
    ;

    /** True for a row no worker should pick up again on its own. */
    val isTerminal: Boolean get() = this == SENT || this == FAILED || this == CANCELLED
}

@Dao
interface UploadJobDao {
    /** Inserts a new row, or nothing when the document and destination already have one; the caller then updates it. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(job: UploadJobEntity): Long

    @Query("SELECT * FROM upload_job WHERE documentId = :documentId AND destinationId = :destinationId LIMIT 1")
    suspend fun find(documentId: String, destinationId: String): UploadJobEntity?

    @Query("SELECT * FROM upload_job WHERE id = :id")
    suspend fun byId(id: Long): UploadJobEntity?

    @Query("SELECT * FROM upload_job ORDER BY updatedAt DESC, id DESC")
    suspend fun all(): List<UploadJobEntity>

    @Query("SELECT * FROM upload_job ORDER BY updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<UploadJobEntity>>

    @Query("SELECT * FROM upload_job WHERE state NOT IN ('SENT', 'FAILED', 'CANCELLED') ORDER BY id")
    suspend fun unfinished(): List<UploadJobEntity>

    @Query("SELECT * FROM upload_job WHERE documentId = :documentId")
    suspend fun forDocument(documentId: String): List<UploadJobEntity>

    @Update
    suspend fun update(job: UploadJobEntity)

    /**
     * Re-queues a job for new content, in one transaction, and only while the row is still the one the caller read: the same content
     * hash and state. A cancel, a worker's result or another enqueue that landed after that read makes it return false, and the caller
     * reads the row again rather than writing its older copy over the newer one (A14b-013). Returns true when the row was re-queued.
     */
    @Transaction
    suspend fun resetIf(
        id: Long,
        oldHash: String,
        oldState: String,
        contentHash: String,
        displayName: String,
        inboxRemove: Boolean,
        now: Long,
    ): Boolean {
        val row = byId(id) ?: return false
        if (row.contentHash != oldHash || row.state != oldState) return false
        update(
            row.copy(
                contentHash = contentHash,
                displayName = displayName,
                inboxRemove = inboxRemove,
                state = UploadJobState.QUEUED.name,
                attempts = 0,
                remoteId = null,
                remoteSize = null,
                resumeToken = null,
                bytesDone = 0,
                bytesTotal = 0,
                reasonKey = null,
                nextAttemptAt = null,
                updatedAt = now,
            ),
        )
        return true
    }

    /**
     * Marks a job running and counts the attempt, in one statement: only while it is still about [contentHash] and is not sent or
     * cancelled. Returns the rows changed, so two runners that claim at once cannot both read a claimable row and both write it.
     */
    @Query(
        "UPDATE upload_job SET state = 'RUNNING', attempts = attempts + 1, nextAttemptAt = NULL, updatedAt = :now " +
            "WHERE id = :id AND contentHash = :contentHash AND state NOT IN ('SENT', 'CANCELLED')",
    )
    suspend fun claim(id: Long, contentHash: String, now: Long): Int

    /**
     * A worker's result, written only while the job is still about [contentHash] and was not cancelled meanwhile; a send that
     * reached the destination ([state] SENT) is recorded even then, since the file is there. Returns the rows changed.
     */
    @Query(
        """
        UPDATE upload_job SET
            displayName = :displayName, state = :state, inboxRemove = :inboxRemove, attempts = :attempts,
            remoteId = :remoteId, remoteSize = :remoteSize, resumeToken = :resumeToken, bytesDone = :bytesDone,
            bytesTotal = :bytesTotal, reasonKey = :reasonKey, nextAttemptAt = :nextAttemptAt, updatedAt = :updatedAt
        WHERE id = :id AND contentHash = :contentHash AND (state != 'CANCELLED' OR :state = 'SENT')
        """,
    )
    suspend fun updateUnlessCancelled(
        id: Long,
        contentHash: String,
        displayName: String,
        state: String,
        inboxRemove: Boolean,
        attempts: Int,
        remoteId: String?,
        remoteSize: Long?,
        resumeToken: String?,
        bytesDone: Long,
        bytesTotal: Long,
        reasonKey: String?,
        nextAttemptAt: Long?,
        updatedAt: Long,
    ): Int

    /** Cancels a job that is not finished, in one statement, so a worker's write cannot fall between a read and this write. */
    @Query(
        "UPDATE upload_job SET state = 'CANCELLED', nextAttemptAt = NULL, updatedAt = :now " +
            "WHERE id = :id AND state NOT IN ('SENT', 'FAILED', 'CANCELLED')",
    )
    suspend fun cancel(id: Long, now: Long): Int

    @Query("DELETE FROM upload_job WHERE state IN ('SENT', 'FAILED', 'CANCELLED') AND updatedAt < :before")
    suspend fun pruneFinished(before: Long): Int
}
