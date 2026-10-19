// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import app.openscanner.core.common.OsError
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
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfProtection
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    /**
     * Writes a copy of the PDF [artifact] that opens with [password] (FR-PDF-007), beside it. The same password and the same artifact
     * give the same file, so a retry sends the same bytes.
     */
    suspend fun protect(artifact: ExportArtifact, password: String): OsResult<ExportArtifact>

    /** Moves the document to the trash, which keeps it for 30 days (inbox mode). */
    suspend fun trash(id: DocumentId): OsResult<Unit>
}

/** [SendSource] over the real repository, export pipeline and PDF engine. */
@ContributesBinding(AppScope::class, binding = binding<SendSource>())
@SingleIn(AppScope::class)
@Inject
class DocumentSendSource(
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    private val actions: DocumentActions,
    private val editor: PdfEditor,
) : SendSource {
    override suspend fun document(id: DocumentId): Document? = repository.document(id)

    /** A PDF document has no page rows, so its count is the PDF's own; a scan's is its pages. */
    override suspend fun pageCount(id: DocumentId): Int =
        repository.document(id)?.takeIf { it.kind == DocumentKind.PDF }?.pageCount ?: repository.pages(id).size

    override suspend fun export(document: Document, spec: ExportSpec): OsResult<ExportArtifact> =
        exportDocument.export(document, spec)

    override suspend fun protect(artifact: ExportArtifact, password: String): OsResult<ExportArtifact> =
        withContext<OsResult<ExportArtifact>>(Dispatchers.IO) {
            val source = File(artifact.path)
            // The name carries a digest of the password, so a changed password is a different file and an unchanged one is reused.
            val digest = password.byteInputStream().sha256Hex().take(PROTECTED_KEY_CHARS)
            val target = File("${source.path}.$digest$PROTECTED_SUFFIX")
            if (target.isFile && target.length() > 0) {
                return@withContext OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = target.length()))
            }
            val info = when (val opened = editor.inspect(source.absolutePath, null)) {
                is PdfOpenResult.Opened -> opened.info
                else -> return@withContext OsResult.failure(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
            }
            // Written under a partial name and renamed only when whole, so an interrupted write is never reused.
            val partial = File("${target.path}.partial")
            val assembly = PdfAssembly(
                destination = partial.absolutePath,
                title = artifact.displayName,
                sources = listOf(
                    PdfSource(
                        path = source.absolutePath,
                        password = null,
                        pages = info.pages.mapIndexed { index, page -> PdfSourcePage(index, page.rotation) },
                    ),
                ),
                bookmarks = info.bookmarks.filter { it.pageIndex in 0 until info.pageCount },
                protection = PdfProtection(
                    userPassword = password,
                    ownerPassword = password,
                    permissions = PdfPermissions(print = true, copy = true, modify = false, annotate = false),
                ),
            )
            when (editor.assemble(assembly)) {
                is PdfWriteResult.Written -> {
                    if (!partial.renameTo(target)) {
                        partial.delete()
                        return@withContext OsResult.failure(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
                    }
                    OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = target.length()))
                }

                is PdfWriteResult.Failed -> {
                    partial.delete()
                    OsResult.failure(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
                }
            }
        }

    override suspend fun trash(id: DocumentId): OsResult<Unit> = actions.trash(id)

    private companion object {
        /** How many hex characters of the password's digest name the protected copy. */
        const val PROTECTED_KEY_CHARS = 16
        const val PROTECTED_SUFFIX = ".protected.pdf"
    }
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

    /** There is no such destination or profile in this build, or it is not offered or not allowed. */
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
 * The upload queue's behaviour (FR-SND-003, FR-SND-006, FR-SND-007, FR-SND-008, NFR-REL-003): what is asked for, what a worker does, and
 * what each destination's answer means for the row.
 *
 * A destination id is either an upload destination's id or a profile's, `profile:<id>` (D4). A profile is resolved when a send is asked
 * for and again when it is run: its destination, format, naming, compression, password, subfolder and conflict policy come from the
 * profile, and everything else from the send settings. A destination that the [DestinationPolicy] refuses is treated as not offered.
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
    private val profiles: ProfileStore,
    private val policy: DestinationPolicy,
) {
    /**
     * Asks for [documentId] to be sent to [destinationId] (a destination or `profile:<id>`).
     *
     * Nothing is exported here. The revision is computed from the document's state and the send's options, so the same request
     * twice is recognised without building the file again.
     */
    suspend fun request(documentId: DocumentId, destinationId: String, inboxRemove: Boolean = false): SendRequest {
        val profileId = DestinationIds.profileIdOf(destinationId)
        val profile = if (profileId != null) profiles.get(profileId) ?: return SendRequest.NoDestination else null
        usableDestination(profile?.destinationId ?: destinationId) ?: return SendRequest.NoDestination
        val document = source.document(documentId) ?: return SendRequest.NoDocument
        val current = settings.get()
        val options = optionsFor(profile, current)
        val pages = source.pageCount(documentId)
        val revision = revisionOf(document, pages, options.format, options.template, options.presetId)
        val name = displayNameOf(document, pages, options.format, options.template)
        val enqueued = queue.enqueue(
            documentId = documentId.value,
            destinationId = destinationId,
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

    /**
     * The ids the person can send to, for the rules' send action (FR-WFL-001): every upload destination that is offered and allowed,
     * and every profile whose destination is.
     */
    suspend fun offeredDestinationIds(): List<String> {
        val usable = destinations.filter { it.isOffered() && policy.allows(it.id) }.map { it.id }
        val profileIds = profiles.all().filter { it.destinationId in usable }.map { DestinationIds.profile(it.id) }
        return usable + profileIds
    }

    /** The name a destination or profile shows for itself, or its id when this build does not have it. */
    suspend fun labelFor(destinationId: String, context: Context): String {
        val profileId = DestinationIds.profileIdOf(destinationId)
        if (profileId != null) {
            return profiles.get(profileId)?.name ?: context.getString(R.string.os_feature_sendto_impl_profile_missing)
        }
        return destinations.firstOrNull { it.id == destinationId }?.label(context) ?: destinationId
    }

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
        val profileId = DestinationIds.profileIdOf(job.destinationId)
        val profile = if (profileId != null) profiles.get(profileId) ?: return fail(job, REASON_PROFILE_GONE) else null
        val destinationId = profile?.destinationId ?: job.destinationId
        val destination = destinations.firstOrNull { it.id == destinationId && it.isOffered() }
            ?: return fail(job, REASON_DESTINATION_GONE)
        if (!policy.allows(destinationId)) return fail(job, ReasonKeys.NOT_ALLOWED)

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
        val options = optionsFor(profile, current)
        val pages = source.pageCount(DocumentId(claimed.documentId))
        val exported = source.export(document, exportSpec(document, pages, options.format, options.template, options.presetId))
            .getOrNull() ?: return fail(claimed, REASON_EXPORT_FAILED)
        val artifact = if (profile != null && profile.hasPassword && options.format == ExportFormat.PDF) {
            val password = profiles.password(profile) ?: return fail(claimed, REASON_PASSWORD_MISSING)
            source.protect(exported, password).getOrNull() ?: return fail(claimed, REASON_PROTECT_FAILED)
        } else {
            exported
        }
        val file = File(artifact.path)
        if (file.isDirectory) return fail(claimed, REASON_FORMAT_NOT_SENDABLE)

        queue.update(claimed.id, claimed.contentHash) { it.copy(bytesTotal = file.length(), bytesDone = 0) }
        val request = UploadRequest(
            file = file,
            displayName = claimed.displayName,
            mimeType = artifact.mimeType,
            contentHash = file.sha256Hex(),
            resumeToken = claimed.resumeToken,
            subfolder = options.subfolder,
            conflict = options.conflict,
            documentId = claimed.documentId,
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

    /** The destination with [id] when this build offers it and the policy allows it; null otherwise. */
    private fun usableDestination(id: String): UploadDestination? =
        destinations.firstOrNull { it.id == id && it.isOffered() && policy.allows(it.id) }

    /** The options one send is built with: the profile's when there is one, the send settings' otherwise. */
    private fun optionsFor(profile: DestinationProfile?, current: SendToSettings): SendOptions =
        if (profile == null) {
            SendOptions(
                format = sendFormat(current),
                template = current.filenameTemplate,
                presetId = null,
                subfolder = null,
                conflict = ConflictPolicy.KEEP_BOTH,
            )
        } else {
            SendOptions(
                format = ProfileStore.formatOf(profile),
                template = profile.namingTemplate ?: current.filenameTemplate,
                presetId = profile.compressionPresetId,
                subfolder = profile.subfolder,
                conflict = ProfileStore.conflictOf(profile),
            )
        }

    /** What a send is built with, once the profile (if any) and the settings are read. */
    private class SendOptions(
        val format: ExportFormat,
        val template: String?,
        val presetId: String?,
        val subfolder: String?,
        val conflict: ConflictPolicy,
    )

    companion object {
        /** After this many attempts the send is failed rather than retried forever (the queue's backoff caps each wait). */
        const val MAX_ATTEMPTS = 8

        const val REASON_DESTINATION_GONE = "destination_unavailable"
        const val REASON_PROFILE_GONE = "profile_unavailable"
        const val REASON_DOCUMENT_GONE = "document_missing"
        const val REASON_EXPORT_FAILED = "export_failed"
        const val REASON_FORMAT_NOT_SENDABLE = "format_not_sendable"
        const val REASON_PASSWORD_MISSING = "profile_password_missing"
        const val REASON_PROTECT_FAILED = "profile_protect_failed"
        const val REASON_SIGN_IN = "sign_in_needed"
        const val REASON_GAVE_UP = "gave_up"

        /** The format a send writes. An unknown id falls back to PDF, the format every destination accepts. */
        fun sendFormat(settings: SendToSettings): ExportFormat = ExportFormat.entries.firstOrNull { it.id == settings.sendFormat } ?: ExportFormat.PDF

        /**
         * The export a send builds: the chosen format, the document's title as the name, every page. A compression preset applies only
         * when it produces the same format; a preset for another format is ignored rather than changing what the profile asked for.
         */
        fun exportSpec(document: Document, pageCount: Int, format: ExportFormat, template: String?, presetId: String? = null): ExportSpec {
            val name = baseName(document, pageCount, template)
            val preset = presetId?.let { id -> ExportPresets.builtIn().firstOrNull { it.id == id && it.format == format } }
            return preset?.specFor()?.copy(format = format, filename = name) ?: ExportSpec(format = format, filename = name)
        }

        /** The file name at the destination: the template resolved, made safe, with the format's extension. */
        fun displayNameOf(document: Document, pageCount: Int, format: ExportFormat, template: String?): String =
            FilenameTemplate.withExtension(baseName(document, pageCount, template), format)

        private fun baseName(document: Document, pageCount: Int, template: String?): String =
            FilenameTemplate.sanitise(FilenameTemplate.resolve(template ?: FilenameTemplate.DEFAULT, document, pageCount))

        /**
         * The revision of a send: a hash of what would be exported. A change to the document's update time or page count, or to
         * the format, the name template or the compression preset, makes a new revision; the same inputs make the same one.
         */
        fun revisionOf(document: Document, pageCount: Int, format: ExportFormat, template: String?, presetId: String? = null): String {
            val base = "${document.id.value}|${document.updatedAt.toEpochMilliseconds()}|$pageCount|${format.id}|${template.orEmpty()}"
            val preset = presetId?.let { "|preset=$it" }.orEmpty()
            return (base + preset).byteInputStream().sha256Hex()
        }
    }
}
