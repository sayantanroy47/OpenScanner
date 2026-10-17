// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.sha256Hex
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.io.File

/**
 * What the queue needs from the document side, as an interface so the queue is tested without the library (FR-SND-007).
 *
 * [DocumentSendSource] is the app's; a test supplies its own.
 */
interface SendSource {
    suspend fun document(id: DocumentId): Document?

    suspend fun pageCount(id: DocumentId): Int

    /** Builds the file for [spec], as the share sheet would. */
    suspend fun export(document: Document, spec: ExportSpec): OsResult<ExportArtifact>

    /** Moves the document to the trash, which keeps it for 30 days (inbox mode). */
    suspend fun trash(id: DocumentId): OsResult<Unit>
}

/** [SendSource] over the real repository and export pipeline. */
@ContributesBinding(AppScope::class, binding = binding<SendSource>())
@SingleIn(AppScope::class)
@Inject
class DocumentSendSource(
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    private val actions: DocumentActions,
) : SendSource {
    override suspend fun document(id: DocumentId): Document? = repository.document(id)

    override suspend fun pageCount(id: DocumentId): Int = repository.pages(id).size

    override suspend fun export(document: Document, spec: ExportSpec): OsResult<ExportArtifact> =
        exportDocument.export(document, spec)

    override suspend fun trash(id: DocumentId): OsResult<Unit> = actions.trash(id)
}

/** How a queued send is started and stopped. The app uses WorkManager ([WorkUploadScheduler]); a test uses a recorder. */
interface UploadScheduler {
    /** Starts (or replaces, when [replace] is true) the worker for [job], under the constraints the settings ask for. */
    suspend fun schedule(job: UploadJob, replace: Boolean)

    /** Stops the worker for job [id], if there is one. */
    fun cancel(id: Long)
}

/** The answer to asking for a send. */
sealed interface SendRequest {
    /** The job to watch. [started] is false when the same content was already queued or running and nothing new was started. */
    data class Queued(val job: UploadJob, val started: Boolean) : SendRequest

    /** The same content is already at the destination: nothing is sent again (NFR-REL-003). */
    data class AlreadySent(val job: UploadJob) : SendRequest

    /** There is no such destination in this build, or it is not offered. */
    data object NoDestination : SendRequest

    /** The document no longer exists, so there is nothing to send. */
    data object NoDocument : SendRequest
}

/** What one worker run came to, which the worker turns into WorkManager's answer. */
enum class SendStep {
    /** Finished, one way or another. Not retried. */
    DONE,

    /** Try again, under WorkManager's backoff. */
    RETRY,
}

/**
 * The upload queue's behaviour (FR-SND-003, FR-SND-006, FR-SND-007, NFR-REL-003): what is asked for, what a worker does, and
 * what each destination's answer means for the row.
 *
 * Idempotency is layered, and each layer is enforced somewhere it cannot be skipped:
 *
 * 1. the row is unique per document and destination, and a SENT row with the same revision is never started again ([UploadQueueRepository]);
 * 2. a worker only sends the revision its row holds, and a stale worker is dropped ([UploadQueueRepository.claim]);
 * 3. the destination checks the file's hash before it writes, so a retry after a lost reply does not make a second copy.
 */
@Inject
@SingleIn(AppScope::class)
class SendQueue(
    private val queue: UploadQueueRepository,
    private val destinations: Set<UploadDestination>,
    private val source: SendSource,
    private val settings: TypedSettingsStore<SendToSettings>,
    private val scheduler: UploadScheduler,
) {
    /**
     * Asks for [documentId] to be sent to [destinationId].
     *
     * Nothing is exported here. The revision is computed from the document's state and the send settings, so the same request
     * twice is recognised without building the file again.
     */
    suspend fun request(documentId: DocumentId, destinationId: String, inboxRemove: Boolean = false): SendRequest {
        val destination = destinationFor(destinationId) ?: return SendRequest.NoDestination
        val document = source.document(documentId) ?: return SendRequest.NoDocument
        val current = settings.get()
        val format = sendFormat(current)
        val pages = source.pageCount(documentId)
        val revision = revisionOf(document, pages, format, current.filenameTemplate)
        val name = displayNameOf(document, pages, format, current.filenameTemplate)
        val enqueued = queue.enqueue(
            documentId = documentId.value,
            destinationId = destination.id,
            contentHash = revision,
            displayName = name,
            inboxRemove = inboxRemove,
        )
        return when {
            enqueued.job.state == UploadJobState.SENT && !enqueued.needsWork -> SendRequest.AlreadySent(enqueued.job)
            enqueued.needsWork -> {
                scheduler.schedule(enqueued.job, replace = true)
                SendRequest.Queued(enqueued.job, started = true)
            }
            else -> SendRequest.Queued(enqueued.job, started = false)
        }
    }

    /** Asks again for a send that failed, was cancelled, or is waiting for a sign-in the person has now made. */
    suspend fun retry(jobId: Long): SendRequest {
        val job = queue.byId(jobId) ?: return SendRequest.NoDocument
        return request(DocumentId(job.documentId), job.destinationId, inboxRemove = job.inboxRemove)
    }

    /** The row for job [jobId], for the worker's notifications and a test; null when there is none. */
    suspend fun jobFor(jobId: Long): UploadJob? = queue.byId(jobId)

    /** The ids of the destinations the person has turned on, for the rules' send action (FR-WFL-001). */
    fun offeredDestinationIds(): List<String> = destinations.filter { it.isOffered() }.map { it.id }

    /** The name a destination shows for itself, or its id when this build does not have it. */
    fun labelFor(destinationId: String, context: Context): String =
        destinations.firstOrNull { it.id == destinationId }?.label(context) ?: destinationId

    /** Cancels a send. A send already at its destination is left as it is. */
    suspend fun cancel(jobId: Long): UploadJob? {
        scheduler.cancel(jobId)
        return queue.cancel(jobId)
    }

    /**
     * Starts again every send that had not finished, after a restart or a reboot (NFR-REL-003).
     *
     * WorkManager keeps its own queue across a reboot; this covers a row whose work was lost any other way. It does not replace
     * running work (`replace` is false), so starting it twice is harmless.
     */
    suspend fun resumeUnfinished() {
        queue.unfinished().forEach { job ->
            if (job.state == UploadJobState.NEEDS_SIGN_IN) return@forEach
            scheduler.schedule(job, replace = false)
        }
    }

    /**
     * What a worker does for job [jobId]. Called once per attempt, from the worker, and never from the UI.
     *
     * The destination's answer is recorded on the row before this returns, so the Sending list shows what happened even if the
     * worker is then killed.
     */
    suspend fun run(jobId: Long, progress: suspend (UploadJob) -> Unit = {}): SendStep {
        val job = queue.byId(jobId) ?: return SendStep.DONE
        if (job.state.isTerminal) return SendStep.DONE
        val destination = destinationFor(job.destinationId)
            ?: return fail(job, REASON_DESTINATION_GONE)

        when (destination.connection()) {
            DestinationConnection.NotConnected, DestinationConnection.SignInAgain -> {
                queue.update(job.id, job.contentHash) { it.copy(state = UploadJobState.NEEDS_SIGN_IN, reasonKey = REASON_SIGN_IN) }
                return SendStep.DONE
            }

            else -> Unit
        }

        // A stale worker, or one for a row that was sent meanwhile, does nothing: the claim is what makes that so.
        val claimed = queue.claim(job.id, job.contentHash) ?: return SendStep.DONE
        val document = source.document(DocumentId(claimed.documentId)) ?: return fail(claimed, REASON_DOCUMENT_GONE)
        val current = settings.get()
        val format = sendFormat(current)
        val artifact = source.export(document, exportSpec(document, source.pageCount(DocumentId(claimed.documentId)), format, current.filenameTemplate))
            .getOrNull() ?: return fail(claimed, REASON_EXPORT_FAILED)
        val file = File(artifact.path)
        if (file.isDirectory) return fail(claimed, REASON_FORMAT_NOT_SENDABLE)

        queue.update(claimed.id, claimed.contentHash) { it.copy(bytesTotal = file.length(), bytesDone = 0) }
        val request = UploadRequest(
            file = file,
            displayName = claimed.displayName,
            mimeType = artifact.mimeType,
            contentHash = file.sha256Hex(),
            resumeToken = claimed.resumeToken,
            subfolder = null,
            onProgress = { sent ->
                queue.update(claimed.id, claimed.contentHash) { it.copy(bytesDone = sent) }?.let { progress(it) }
            },
        )
        return when (val result = destination.upload(request)) {
            is UploadResult.Stored -> {
                queue.update(claimed.id, claimed.contentHash) {
                    it.copy(
                        state = UploadJobState.SENT,
                        remoteId = result.remoteId,
                        remoteSize = result.remoteSize,
                        bytesDone = file.length(),
                        bytesTotal = file.length(),
                        reasonKey = null,
                        nextAttemptAt = null,
                    )
                }
                if (claimed.inboxRemove && destination.id == DestinationIds.FOLDER && result.remoteSize == file.length()) {
                    // Inbox mode: the copy is verified in the folder, so the local document goes to the trash (undoable for 30 days).
                    source.trash(document.id)
                }
                SendStep.DONE
            }

            is UploadResult.Partial -> {
                queue.update(claimed.id, claimed.contentHash) {
                    it.copy(state = UploadJobState.WAITING, resumeToken = result.resumeToken, bytesDone = result.sentBytes)
                }
                SendStep.RETRY
            }

            is UploadResult.Retry -> {
                if (claimed.attempts >= MAX_ATTEMPTS) {
                    fail(claimed, REASON_GAVE_UP)
                } else {
                    queue.update(claimed.id, claimed.contentHash) {
                        it.copy(state = UploadJobState.WAITING, reasonKey = result.reasonKey, nextAttemptAt = result.afterMillis?.let { wait -> System.currentTimeMillis() + wait })
                    }
                    SendStep.RETRY
                }
            }

            is UploadResult.NeedsSignIn -> {
                queue.update(claimed.id, claimed.contentHash) { it.copy(state = UploadJobState.NEEDS_SIGN_IN, reasonKey = REASON_SIGN_IN) }
                SendStep.DONE
            }

            is UploadResult.Failed -> fail(claimed, result.reasonKey)
        }
    }

    private suspend fun fail(job: UploadJob, reason: String): SendStep {
        queue.update(job.id, job.contentHash) { it.copy(state = UploadJobState.FAILED, reasonKey = reason, nextAttemptAt = null) }
        return SendStep.DONE
    }

    private fun destinationFor(id: String): UploadDestination? =
        destinations.firstOrNull { it.id == id && it.isOffered() }

    companion object {
        /** After this many attempts the send is failed rather than retried forever (the queue's backoff caps each wait). */
        const val MAX_ATTEMPTS = 8

        const val REASON_DESTINATION_GONE = "destination_unavailable"
        const val REASON_DOCUMENT_GONE = "document_missing"
        const val REASON_EXPORT_FAILED = "export_failed"
        const val REASON_FORMAT_NOT_SENDABLE = "format_not_sendable"
        const val REASON_SIGN_IN = "sign_in_needed"
        const val REASON_GAVE_UP = "gave_up"

        /** The format a send writes. An unknown id falls back to PDF, the format every destination accepts. */
        fun sendFormat(settings: SendToSettings): ExportFormat = ExportFormat.entries.firstOrNull { it.id == settings.sendFormat } ?: ExportFormat.PDF

        /** The export a send builds: the chosen format, the document's title as the name, every page. */
        fun exportSpec(document: Document, pageCount: Int, format: ExportFormat, template: String?): ExportSpec =
            ExportSpec(format = format, filename = baseName(document, pageCount, template))

        /** The file name at the destination: the template resolved, made safe, with the format's extension. */
        fun displayNameOf(document: Document, pageCount: Int, format: ExportFormat, template: String?): String =
            FilenameTemplate.withExtension(baseName(document, pageCount, template), format)

        private fun baseName(document: Document, pageCount: Int, template: String?): String =
            FilenameTemplate.sanitise(FilenameTemplate.resolve(template ?: FilenameTemplate.DEFAULT, document, pageCount))

        /**
         * The revision of a send: a hash of what would be exported. A change to the document's update time or page count, or to
         * the format or the name template, makes a new revision; the same inputs make the same one.
         */
        fun revisionOf(document: Document, pageCount: Int, format: ExportFormat, template: String?): String =
            "${document.id.value}|${document.updatedAt.toEpochMilliseconds()}|$pageCount|${format.id}|${template.orEmpty()}"
                .byteInputStream().sha256Hex()
    }
}
