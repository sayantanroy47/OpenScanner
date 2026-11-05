// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.send

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.UploadJobDao
import app.openscanner.core.database.UploadJobEntity
import app.openscanner.core.database.UploadJobState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** One send of one document to one destination, as the queue and the Sending list see it (FR-SND-007). */
data class UploadJob(
    val id: Long,
    val documentId: String,
    val destinationId: String,
    val contentHash: String,
    val displayName: String,
    val state: UploadJobState,
    val inboxRemove: Boolean,
    val attempts: Int,
    val remoteId: String?,
    val remoteSize: Long?,
    val resumeToken: String?,
    val bytesDone: Long,
    val bytesTotal: Long,
    val reasonKey: String?,
    val nextAttemptAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    /** The fraction sent, from 0 to 1, or null while the size is not known yet. */
    val progress: Float? get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else null
}

/**
 * The upload queue's storage (FR-SND-007, NFR-REL-003).
 *
 * The rules the rest of the queue relies on, each enforced here rather than in a caller:
 *
 * - **One row per document and destination.** [enqueue] for a pair that already has one updates that row.
 * - **Sent content is never sent again.** A SENT row whose content hash is unchanged is returned as it is, and [enqueue]
 *   reports it as already sent, so a second trigger (a rule, a retry, the reboot re-enqueue) does nothing.
 * - **A stale worker cannot overwrite a newer send.** [claim] only succeeds for the hash the worker was started for.
 */
class UploadQueueRepository(
    private val dao: UploadJobDao,
    private val dispatchers: AppDispatchers,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** Every job, newest first. */
    fun observeAll(): Flow<List<UploadJob>> = dao.observeAll().map { rows -> rows.map { it.toJob() } }

    suspend fun all(): List<UploadJob> = withContext(dispatchers.io) { dao.all().map { it.toJob() } }

    suspend fun find(documentId: String, destinationId: String): UploadJob? = withContext(dispatchers.io) {
        dao.find(documentId, destinationId)?.toJob()
    }

    suspend fun byId(id: Long): UploadJob? = withContext(dispatchers.io) { dao.byId(id)?.toJob() }

    /** Jobs that are not finished: what the reboot re-enqueue picks up. */
    suspend fun unfinished(): List<UploadJob> = withContext(dispatchers.io) { dao.unfinished().map { it.toJob() } }

    /**
     * Asks for [documentId] to be sent to [destinationId] as the content with [contentHash].
     *
     * Returns the job to watch, and whether the caller must start a worker for it. A job already sent with this exact content
     * returns `needsWork = false`: that is the no-duplicate rule, and it is not an error.
     */
    suspend fun enqueue(
        documentId: String,
        destinationId: String,
        contentHash: String,
        displayName: String,
        inboxRemove: Boolean = false,
    ): Enqueued = withContext(dispatchers.io) {
        val now = clock()
        val existing = dao.find(documentId, destinationId)
        if (existing == null) {
            val id = dao.insertIfAbsent(
                UploadJobEntity(
                    documentId = documentId,
                    destinationId = destinationId,
                    contentHash = contentHash,
                    displayName = displayName,
                    state = UploadJobState.QUEUED.name,
                    inboxRemove = inboxRemove,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val inserted = dao.find(documentId, destinationId)?.toJob()
            return@withContext if (id > 0 && inserted != null) {
                Enqueued(inserted, needsWork = true)
            } else {
                // A concurrent enqueue won the insert; the row it made is the one to watch.
                val winner = dao.find(documentId, destinationId)?.toJob() ?: error("No upload job for $documentId")
                Enqueued(winner, needsWork = winner.state == UploadJobState.QUEUED)
            }
        }
        val job = existing.toJob()
        when {
            // Sent, and the content is the same: nothing to do. This is the no-duplicate rule.
            job.state == UploadJobState.SENT && job.contentHash == contentHash -> Enqueued(job, needsWork = false)

            // The content changed: the new version is a new send. A copy already at the destination is not touched (the
            // destination has no way to know it is superseded), so the new version is stored as a new file.
            job.contentHash != contentHash -> reset(existing, contentHash, displayName, now, inboxRemove)

            // Already waiting or running for this content: join it. A running send is joined without a new worker.
            job.state == UploadJobState.QUEUED || job.state == UploadJobState.WAITING ||
                job.state == UploadJobState.NEEDS_SIGN_IN -> Enqueued(job, needsWork = true)

            job.state == UploadJobState.RUNNING -> Enqueued(job, needsWork = false)

            // Failed or cancelled earlier, or sent under the same content (handled above): the person asked again, so it starts again.
            else -> reset(existing, contentHash, displayName, now, inboxRemove)
        }
    }

    /**
     * Marks [id] as running for [contentHash] and counts the attempt. Returns null when the job is no longer what the worker was
     * started for: it was sent, cancelled, or the document changed since. The worker then does nothing.
     */
    suspend fun claim(id: Long, contentHash: String): UploadJob? = withContext(dispatchers.io) {
        // The check and the write are one statement, so two runners that claim at once cannot both pass the check.
        if (dao.claim(id, contentHash, clock()) == 0) return@withContext null
        dao.byId(id)?.toJob()
    }

    /**
     * Applies [change] to the job with [id], unless the content has moved on or the person cancelled it meanwhile: a stale
     * worker's result is dropped. A result that says the file reached the destination is kept even after a Cancel, because it is
     * there. The write is conditional in one statement, so a Cancel that lands between the read and the write still wins.
     */
    suspend fun update(id: Long, contentHash: String, change: (UploadJob) -> UploadJob): UploadJob? =
        withContext(dispatchers.io) {
            val row = dao.byId(id) ?: return@withContext null
            if (row.contentHash != contentHash) return@withContext null
            val next = change(row.toJob()).copy(updatedAt = clock())
            val written = dao.updateUnlessCancelled(
                id = id,
                contentHash = contentHash,
                displayName = next.displayName,
                state = next.state.name,
                inboxRemove = next.inboxRemove,
                attempts = next.attempts,
                remoteId = next.remoteId,
                remoteSize = next.remoteSize,
                resumeToken = next.resumeToken,
                bytesDone = next.bytesDone,
                bytesTotal = next.bytesTotal,
                reasonKey = next.reasonKey,
                nextAttemptAt = next.nextAttemptAt,
                updatedAt = next.updatedAt,
            )
            if (written == 0) null else next
        }

    /** Stops a job the person cancelled. A send that is already at the destination is left as it is. */
    suspend fun cancel(id: Long): UploadJob? = withContext(dispatchers.io) {
        // Conditional in one statement: a worker's write cannot land between a read of the state and this write.
        dao.cancel(id, clock())
        dao.byId(id)?.toJob()
    }

    /** Removes finished rows older than [olderThanMillis], so the Sending list does not grow without end. */
    suspend fun pruneFinished(olderThanMillis: Long): Int = withContext(dispatchers.io) {
        dao.pruneFinished(clock() - olderThanMillis)
    }

    /**
     * Re-queues [row] for [contentHash]. The write is conditional on the row being the one that was read: when it has moved since (a
     * cancel, a worker's result, or another enqueue), the row as it is now decides, so an older read never overwrites it (A14b-013).
     */
    private suspend fun reset(
        row: UploadJobEntity,
        contentHash: String,
        displayName: String,
        now: Long,
        inboxRemove: Boolean,
    ): Enqueued {
        if (!dao.resetIf(row.id, row.contentHash, row.state, contentHash, displayName, inboxRemove, now)) {
            return enqueue(row.documentId, row.destinationId, contentHash, displayName, inboxRemove)
        }
        val queued = dao.byId(row.id)?.toJob() ?: error("No upload job for ${row.documentId}")
        return Enqueued(queued, needsWork = true)
    }

    /** What [enqueue] returns: the job, and whether a worker has to be started for it. */
    data class Enqueued(val job: UploadJob, val needsWork: Boolean)
}

internal fun UploadJobEntity.toJob(): UploadJob = UploadJob(
    id = id,
    documentId = documentId,
    destinationId = destinationId,
    contentHash = contentHash,
    displayName = displayName,
    state = UploadJobState.valueOf(state),
    inboxRemove = inboxRemove,
    attempts = attempts,
    remoteId = remoteId,
    remoteSize = remoteSize,
    resumeToken = resumeToken,
    bytesDone = bytesDone,
    bytesTotal = bytesTotal,
    reasonKey = reasonKey,
    nextAttemptAt = nextAttemptAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun UploadJob.toEntity(): UploadJobEntity = UploadJobEntity(
    id = id,
    documentId = documentId,
    destinationId = destinationId,
    contentHash = contentHash,
    displayName = displayName,
    state = state.name,
    inboxRemove = inboxRemove,
    attempts = attempts,
    remoteId = remoteId,
    remoteSize = remoteSize,
    resumeToken = resumeToken,
    bytesDone = bytesDone,
    bytesTotal = bytesTotal,
    reasonKey = reasonKey,
    nextAttemptAt = nextAttemptAt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)
