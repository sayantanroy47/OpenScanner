// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.sha256Hex
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.FolderId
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

    /**
     * "Move to a folder after sending": moves the document to the library folder [folderId], or to the default "Sent" folder
     * when it is null or gone. Nothing goes to Trash after sending (Milestone R, the owner's answer).
     */
    suspend fun moveAfterSending(id: DocumentId, folderId: String?): OsResult<Unit>
}

/** [SendSource] over the real repository, export pipeline and PDF engine. */
@ContributesBinding(AppScope::class, binding = binding<SendSource>())
@SingleIn(AppScope::class)
@Inject
class DocumentSendSource(
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    private val editor: PdfEditor,
    /** The library's folders, for "Move to a folder after sending". */
    private val folders: FolderRepository,
    private val context: Context,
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
            // The key is random and kept with the app's own files, so neither the name nor the owner password is an unsalted hash that a
            // guess could check. The name carries a keyed digest of the password, so a changed password is a different file.
            val key = ProtectionKey.load(File(context.filesDir, ProtectionKey.FILE))
            val digest = ProtectionKey.digest(key, password).take(PROTECTED_KEY_CHARS)
            if (source.isDirectory) return@withContext protectParts(artifact, source, digest, password, key)
            val target = File("${source.path}.$digest$PROTECTED_SUFFIX")
            if (target.isFile && target.length() > 0) {
                return@withContext OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = target.length()))
            }
            if (!protectFile(source, target, artifact.displayName, password, key)) {
                return@withContext OsResult.failure(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
            }
            OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = target.length()))
        }

    /**
     * A folder of parts (a PDF cut to fit a size cap) protected part by part, under the same password, into a folder of its own with each
     * part's name. The folder appears whole or not at all: any part that cannot be protected fails the whole, so nothing is sent part-way.
     */
    private suspend fun protectParts(
        artifact: ExportArtifact,
        source: File,
        digest: String,
        password: String,
        key: ByteArray,
    ): OsResult<ExportArtifact> {
        val failed = OsResult.failure<ExportArtifact>(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
        val target = File("${source.path}.$digest$PROTECTED_FOLDER_SUFFIX")
        val existing = ShareIntents.partFilesOf(target)
        if (target.isDirectory && existing.isNotEmpty()) {
            return OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = existing.sumOf { it.length() }))
        }
        val parts = ShareIntents.partFilesOf(source)
        if (parts.isEmpty()) return failed
        val partial = File("${target.path}.partial").apply {
            deleteRecursively()
            mkdirs()
        }
        for (part in parts) {
            if (!protectFile(part, File(partial, part.name), part.name, password, key)) {
                partial.deleteRecursively()
                return failed
            }
        }
        target.deleteRecursively()
        if (!partial.renameTo(target)) {
            partial.deleteRecursively()
            return failed
        }
        val whole = ShareIntents.partFilesOf(target)
        return OsResult.success(artifact.copy(path = target.absolutePath, sizeBytes = whole.sumOf { it.length() }))
    }

    /**
     * Writes [source] as a copy that opens with [password] to [target]. The copy is written under a partial name and renamed only when whole,
     * so an interrupted write is never reused. False when it cannot be written.
     */
    private suspend fun protectFile(source: File, target: File, title: String, password: String, key: ByteArray): Boolean {
        val info = when (val opened = editor.inspect(source.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info
            else -> return false
        }
        val partial = File("${target.path}.partial")
        val assembly = PdfAssembly(
            destination = partial.absolutePath,
            title = title,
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
                // The owner password unlocks the permissions above, so it must not be the password the recipient is given: with the same
                // one, anyone who can open the file can also lift the no-modify and no-annotate restriction. It is derived from the install's
                // key, so a retry writes the same owner password and the person never has to know it.
                ownerPassword = PdfPasswords.keyedOwner(key, password),
                permissions = PdfPermissions(print = true, copy = true, modify = false, annotate = false),
            ),
        )
        return when (editor.assemble(assembly)) {
            is PdfWriteResult.Written -> {
                partial.renameTo(target).also { if (!it) partial.delete() }
            }

            is PdfWriteResult.Failed -> {
                partial.delete()
                false
            }
        }
    }

    override suspend fun moveAfterSending(id: DocumentId, folderId: String?): OsResult<Unit> {
        val chosen = folderId?.let { folders.folder(FolderId(it)) }?.id
        val target = chosen ?: sentFolder() ?: return OsResult.failure(OsError.Failed(SendQueue.REASON_MOVE_FAILED, null))
        return repository.moveToFolder(listOf(id), target)
    }

    /** The default folder sent documents move to: a top-level "Sent", made the first time it is needed. */
    private suspend fun sentFolder(): FolderId? {
        val name = context.getString(R.string.os_feature_sendto_impl_sent_folder)
        folders.observeChildren(null).first().firstOrNull { it.name == name }?.let { return it.id }
        return folders.create(name, parent = null).getOrNull()?.id
    }

    private companion object {
        /** How many hex characters of the password's digest name the protected copy. */
        const val PROTECTED_KEY_CHARS = 16
        const val PROTECTED_SUFFIX = ".protected.pdf"

        /** The folder a protected copy of a folder of parts is kept in, beside the export it was made from. */
        const val PROTECTED_FOLDER_SUFFIX = ".protected"
    }
}

/** How a queued send is started and stopped. The app uses WorkManager ([WorkUploadScheduler]); a test uses a recorder. */
interface UploadScheduler {
    /** Starts (or replaces, when [replace] is true) the worker for [job], under the constraints the settings ask for. */
    suspend fun schedule(job: UploadJob, replace: Boolean)

    /** Stops the worker for job [id], if there is one. */
    fun cancel(id: Long)

    /**
     * Starts the worker for [job] now, without the constraints its settings ask for (Wi-Fi only, charging only): the person chose
     * "Send now" on a send that was waiting for them. An attempt that still cannot reach the destination backs off as usual.
     */
    suspend fun scheduleNow(job: UploadJob) {
        schedule(job, replace = true)
    }

    /**
     * Starts the worker for [job] after [delayMillis]: the wait a destination named with a rate limit or an outage. The attempt that
     * stopped hands the next one to this and ends, because WorkManager's own backoff would try sooner than the service asked.
     */
    suspend fun scheduleAfter(job: UploadJob, delayMillis: Long) {
        schedule(job, replace = true)
    }
}

/** The answer to asking for a send. */
sealed interface SendRequest {
    /** The job to watch. [started] is false when the same content was already queued or running and nothing new was started. */
    data class Queued(val job: UploadJob, val started: Boolean) : SendRequest

    /** The same content is already at the destination: nothing is sent again (NFR-REL-003). */
    data class AlreadySent(val job: UploadJob) : SendRequest

    /**
     * There is no such destination or profile in this build, or it is not offered or not allowed; or it is the folder and no folder
     * is chosen yet (see [SendQueue.needsFolder]). Nothing is queued in either case, so no send is left to fail.
     */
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
    /** The last SHA-256 read of each file this queue sent, by path, so a retry of an unchanged file does not read it again. */
    private val hashes = ConcurrentHashMap<String, Fingerprint>()

    /**
     * Asks for [documentId] to be sent to [destinationId] (a destination or `profile:<id>`).
     *
     * Nothing is exported here. The revision is computed from the document's state and the send's options, so the same request
     * twice is recognised without building the file again.
     *
     * [askedByPerson] is true for a send the person asked for on the share sheet. Save to phone is then done again even when the same
     * pages were saved there before: the file may have been deleted or moved since, which the app cannot see, and "already sent" for
     * a save the person has just asked for read as a button that does nothing (DT7-C7a). A send to a server keeps the no-duplicate rule.
     */
    suspend fun request(
        documentId: DocumentId,
        destinationId: String,
        inboxRemove: Boolean = false,
        askedByPerson: Boolean = false,
    ): SendRequest {
        val profileId = DestinationIds.profileIdOf(destinationId)
        val profile = if (profileId != null) profiles.get(profileId) ?: return SendRequest.NoDestination else null
        val destination = usableDestination(profile?.destinationId ?: destinationId) ?: return SendRequest.NoDestination
        val document = source.document(documentId) ?: return SendRequest.NoDocument
        val current = settings.get()
        // A send to the folder with no folder chosen could only fail when it ran (the Sending list then says "the destination said no").
        // It is refused here instead, and the share sheet asks the person to choose a folder (see [needsFolder]).
        if (destination.id == DestinationIds.FOLDER && current.defaultFolderUri == null) return SendRequest.NoDestination
        val options = optionsFor(profile, current, destinationId)
        val pages = source.pageCount(documentId)
        val location = locationOf(destination, current, options.subfolder)
        val again = if (askedByPerson && destination.id == DestinationIds.FOLDER) "|asked=${System.currentTimeMillis()}" else ""
        val revision = revisionOf(document, pages, options.format, options.template, options.presetId, location + again)
        val name = displayNameOf(document, pages, options.format, options.template)
        val enqueued = queue.enqueue(
            documentId = documentId.value,
            destinationId = destinationId,
            contentHash = revision,
            displayName = name,
            inboxRemove = inboxRemove,
        )
        return when {
            enqueued.job.state == UploadJobState.SENT && !enqueued.needsWork -> {
                SendRequest.AlreadySent(enqueued.job)
            }

            enqueued.needsWork -> {
                scheduler.schedule(enqueued.job, replace = true)
                SendRequest.Queued(enqueued.job, started = true)
            }

            else -> {
                SendRequest.Queued(enqueued.job, started = false)
            }
        }
    }

    /**
     * True when a send to [destinationId] (a destination or a profile) would go to the folder and no folder is chosen. [request] refuses
     * such a send, so the caller asks the person to choose a folder rather than reporting that there is no destination (F2).
     */
    suspend fun needsFolder(destinationId: String): Boolean {
        val profileId = DestinationIds.profileIdOf(destinationId)
        val target = if (profileId != null) profiles.get(profileId)?.destinationId else destinationId
        return target == DestinationIds.FOLDER && settings.get().defaultFolderUri == null
    }

    /** Asks again for a send that failed, was cancelled, or is waiting for a sign-in the person has now made. */
    suspend fun retry(jobId: Long): SendRequest {
        val job = queue.byId(jobId) ?: return SendRequest.NoDocument
        return request(DocumentId(job.documentId), job.destinationId, inboxRemove = job.inboxRemove)
    }

    /**
     * "Send now" (Milestone R, the work sheet): starts a send that is waiting for its constraints, without them. False when there is no
     * such send, or it is already sending or finished, so the sheet's stale button does nothing.
     */
    suspend fun sendNow(jobId: Long): Boolean {
        val job = queue.byId(jobId) ?: return false
        if (job.state != UploadJobState.WAITING && job.state != UploadJobState.QUEUED) return false
        scheduler.scheduleNow(job)
        return true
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
     * Undoes a send that was queued a moment ago (Milestone R, R.fix1): cancels it when no worker has started it, and returns true.
     *
     * A send that is running, waiting to retry, asking for a sign-in, sent or cancelled is left as it is and returns false: once a worker
     * has begun, the send finishes and the Undo says so.
     */
    suspend fun undoQueued(jobId: Long): Boolean {
        val job = queue.byId(jobId) ?: return false
        if (job.state != UploadJobState.QUEUED) return false
        cancel(jobId)
        return true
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

            else -> {
                Unit
            }
        }

        // A stale worker, or one for a row that was sent meanwhile, does nothing: the claim is what makes that so.
        val claimed = queue.claim(job.id, job.contentHash) ?: return SendStep.DONE
        // Where the attempt starts: a resumed session's offset, or nothing. Bytes past that point are progress.
        val floor = if (job.resumeToken != null) job.bytesDone else 0L
        return try {
            attempt(claimed, profile, destination, floor, progress)
        } catch (cancelled: CancellationException) {
            // WorkManager stopped the worker part way. The attempt is given back, so an interruption never uses up one of the send's attempts.
            withContext(NonCancellable) {
                queue.update(claimed.id, claimed.contentHash) { it.copy(attempts = refunded(it.attempts, progressed = true)) }
            }
            throw cancelled
        }
    }

    /** The attempt after the claim: the export, the upload, and what the destination answered, recorded on the row before it returns. */
    private suspend fun attempt(
        claimed: UploadJob,
        profile: DestinationProfile?,
        destination: UploadDestination,
        floor: Long,
        progress: suspend (UploadJob) -> Unit,
    ): SendStep {
        val destinationId = destination.id
        val document = source.document(DocumentId(claimed.documentId)) ?: return fail(claimed, REASON_DOCUMENT_GONE)
        val current = settings.get()
        val options = optionsFor(profile, current, destinationId)
        val pages = source.pageCount(DocumentId(claimed.documentId))
        val exported = source.export(document, exportSpec(document, pages, options.format, options.template, options.presetId))
            .getOrNull() ?: return fail(claimed, REASON_EXPORT_FAILED)
        val artifact = if (profile != null && profile.hasPassword && options.format == ExportFormat.PDF) {
            val password = profiles.password(profile) ?: return fail(claimed, REASON_PASSWORD_MISSING)
            // A PDF cut to fit a size cap is a folder of parts: each part is protected, and a part that fails fails the send before anything is sent.
            source.protect(exported, password).getOrNull() ?: return fail(claimed, REASON_PROTECT_FAILED)
        } else {
            exported
        }
        // A picture export is a folder with a file per page, and a PDF cut to fit a size cap is a folder of parts. Each file is sent in
        // turn, so the destination gets every page or part the sheet showed, not just the folder.
        val root = File(artifact.path)
        val files = if (root.isDirectory) ShareIntents.partFilesOf(root) else listOf(root)
        if (files.isEmpty()) return fail(claimed, REASON_EXPORT_FAILED)
        val single = files.size == 1
        val totalBytes = files.sumOf { it.length() }
        queue.update(claimed.id, claimed.contentHash) { it.copy(bytesTotal = totalBytes, bytesDone = 0) }
        var sentBytes = 0L
        var stored: UploadResult.Stored? = null
        var verified = true
        for (file in files) {
            val request = UploadRequest(
                file = file,
                displayName = if (single) claimed.displayName else file.name,
                mimeType = artifact.mimeType,
                contentHash = hashOf(file),
                // A resumable session belongs to one file, so only a send of a single file continues one.
                resumeToken = if (single) claimed.resumeToken else null,
                subfolder = options.subfolder,
                conflict = options.conflict,
                documentId = claimed.documentId,
                onProgress = { sent ->
                    queue.update(claimed.id, claimed.contentHash) { it.copy(bytesDone = sentBytes + sent) }?.let { progress(it) }
                },
            )
            when (val result = destination.upload(request)) {
                is UploadResult.Stored -> {
                    stored = result
                    sentBytes += file.length()
                    if (result.remoteSize != file.length()) verified = false
                }

                is UploadResult.Partial -> {
                    // A session that moves bytes is progress, so its attempt is not counted against the send. A session that keeps stopping
                    // with no bytes past where it began is capped like a retry that keeps failing: it must end in a row that says why.
                    val progressed = sentBytes + result.sentBytes > floor
                    if (!progressed && claimed.attempts >= MAX_ATTEMPTS) return fail(claimed, REASON_GAVE_UP)
                    queue.update(claimed.id, claimed.contentHash) {
                        it.copy(
                            state = UploadJobState.WAITING,
                            resumeToken = result.resumeToken.takeIf { single },
                            bytesDone = sentBytes + result.sentBytes,
                            nextAttemptAt = result.afterMillis?.let { wait -> System.currentTimeMillis() + wait },
                            attempts = refunded(it.attempts, progressed),
                        )
                    }
                    return waitFor(claimed, result.afterMillis)
                }

                is UploadResult.Retry -> {
                    // The bytes this attempt has confirmed so far, as the progress callback recorded them on the row.
                    val progressed = (queue.byId(claimed.id)?.bytesDone ?: 0L) > floor
                    if (!progressed && claimed.attempts >= MAX_ATTEMPTS) return fail(claimed, REASON_GAVE_UP)
                    queue.update(claimed.id, claimed.contentHash) {
                        it.copy(
                            state = UploadJobState.WAITING,
                            reasonKey = result.reasonKey,
                            nextAttemptAt = result.afterMillis?.let { wait -> System.currentTimeMillis() + wait },
                            attempts = refunded(it.attempts, progressed),
                        )
                    }
                    return waitFor(claimed, result.afterMillis)
                }

                is UploadResult.NeedsSignIn -> {
                    queue.update(claimed.id, claimed.contentHash) {
                        it.copy(state = UploadJobState.NEEDS_SIGN_IN, reasonKey = REASON_SIGN_IN)
                    }
                    return SendStep.DONE
                }

                is UploadResult.Failed -> {
                    return fail(claimed, result.reasonKey)
                }
            }
        }
        // Every file is at the destination. A retry after a lost reply sends the same files again, and the destination recognises each
        // by its hash, so no part is written twice.
        val last = stored ?: return fail(claimed, REASON_EXPORT_FAILED)
        queue.update(claimed.id, claimed.contentHash) {
            it.copy(
                state = UploadJobState.SENT,
                remoteId = last.remoteId,
                remoteSize = last.remoteSize.takeIf { single },
                bytesDone = totalBytes,
                bytesTotal = totalBytes,
                reasonKey = null,
                nextAttemptAt = null,
            )
        }
        if (claimed.inboxRemove && destination.id == DestinationIds.FOLDER && verified) {
            // "Move to a folder after sending": the copy is verified in the device folder, so the document moves to the chosen library
            // folder. Nothing goes to Trash after sending (Milestone R). A move that fails stays on the row, which says so and offers Try again.
            if (!source.moveAfterSending(document.id, settings.get().inboxFolderId).isSuccess) {
                queue.update(claimed.id, claimed.contentHash) { it.copy(reasonKey = REASON_MOVE_FAILED) }
            }
        }
        return SendStep.DONE
    }

    /**
     * Tries the "Move to a folder after sending" move again for a send that is SENT but whose move failed (see [attempt]). The row's
     * reason is cleared when the move works. False when the row has no failed move, or the move fails again.
     */
    suspend fun retryMove(jobId: Long): Boolean {
        val job = queue.byId(jobId) ?: return false
        if (job.state != UploadJobState.SENT || job.reasonKey != REASON_MOVE_FAILED) return false
        val moved = source.moveAfterSending(DocumentId(job.documentId), settings.get().inboxFolderId).isSuccess
        if (moved) queue.update(job.id, job.contentHash) { it.copy(reasonKey = null) }
        return moved
    }

    /**
     * Settles a row whose attempt raised an exception rather than answering. The claim has already marked it Running, so without this it
     * would stay Running while no worker runs. It is failed once its attempts are used up, and otherwise waits for the retry.
     */
    suspend fun attemptCrashed(jobId: Long): SendStep {
        val job = queue.byId(jobId) ?: return SendStep.DONE
        if (job.state.isTerminal) return SendStep.DONE
        if (job.attempts >= MAX_ATTEMPTS) return fail(job, REASON_GAVE_UP)
        queue.update(job.id, job.contentHash) { it.copy(state = UploadJobState.WAITING, nextAttemptAt = null) }
        return SendStep.RETRY
    }

    /**
     * The answer an attempt that stopped gives WorkManager. With no wait named it is a plain retry under WorkManager's backoff. With a
     * wait, the next attempt is scheduled for after it and this attempt is done, so the service's wait is the one that holds.
     */
    private suspend fun waitFor(job: UploadJob, afterMillis: Long?): SendStep {
        if (afterMillis == null) return SendStep.RETRY
        scheduler.scheduleAfter(job, afterMillis)
        return SendStep.DONE
    }

    private suspend fun fail(job: UploadJob, reason: String): SendStep {
        queue.update(job.id, job.contentHash) { it.copy(state = UploadJobState.FAILED, reasonKey = reason, nextAttemptAt = null) }
        return SendStep.DONE
    }

    /**
     * The SHA-256 of [file]. A retry of an export that has not changed (the same size and time) is not read again: a send that waits
     * for Wi-Fi or charging is retried many times, and each read of a large scan costs seconds.
     */
    private fun hashOf(file: File): String {
        val length = file.length()
        val modified = file.lastModified()
        val key = file.absolutePath
        hashes[key]?.takeIf { it.length == length && it.modified == modified }?.let { return it.hash }
        val hash = file.sha256Hex()
        hashes[key] = Fingerprint(length, modified, hash)
        return hash
    }

    /** The destination with [id] when this build offers it and the policy allows it; null otherwise. */
    private fun usableDestination(id: String): UploadDestination? =
        destinations.firstOrNull { it.id == id && it.isOffered() && policy.allows(it.id) }

    /**
     * Where a send lands: the destination, its account, the folder the device sends to and the subfolder. Part of the revision, so a
     * send to the same place after its folder or account changed is a new copy rather than "already sent".
     */
    private suspend fun locationOf(destination: UploadDestination, current: SendToSettings, subfolder: String?): String {
        val account = (destination.connection() as? DestinationConnection.Connected)?.account.orEmpty()
        val folder = if (destination.id == DestinationIds.FOLDER) current.defaultFolderUri.orEmpty() else ""
        return listOf(destination.id, account, folder, subfolder.orEmpty()).joinToString("|")
    }

    /**
     * The options one send is built with: the profile's when there is one. A destination that is not a profile sends with its own place
     * defaults (R.9), which the share sheet saves, and with the send settings' format and template for anything not set.
     */
    private fun optionsFor(profile: DestinationProfile?, current: SendToSettings, destinationId: String): SendOptions =
        if (profile == null) {
            val place = SharePlaces.ofDestination(current, destinationId)
            SendOptions(
                format = place.format,
                template = current.filenameTemplate,
                presetId = place.presetId,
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

    /** The SHA-256 of a file, with the size and time it was read at. */
    private class Fingerprint(val length: Long, val modified: Long, val hash: String)

    /** What a send is built with, once the profile (if any) and the settings are read. */
    private class SendOptions(
        val format: ExportFormat,
        val template: String?,
        val presetId: String?,
        val subfolder: String?,
        val conflict: ConflictPolicy,
    )

    companion object {
        /**
         * After this many attempts that moved no bytes the send is failed rather than retried forever (the queue's backoff caps each wait).
         * An attempt that moved bytes, or that WorkManager interrupted, is given back and does not count (see [refunded]).
         */
        const val MAX_ATTEMPTS = 8

        /**
         * The attempts a row holds after an attempt: an attempt that moved bytes, or was interrupted, is given back, so only the attempts
         * that failed with nothing to show for them count towards [MAX_ATTEMPTS].
         */
        fun refunded(attempts: Int, progressed: Boolean): Int = if (progressed) (attempts - 1).coerceAtLeast(0) else attempts

        const val REASON_DESTINATION_GONE = "destination_unavailable"
        const val REASON_PROFILE_GONE = "profile_unavailable"
        const val REASON_DOCUMENT_GONE = "document_missing"
        const val REASON_EXPORT_FAILED = "export_failed"
        const val REASON_FORMAT_NOT_SENDABLE = "format_not_sendable"
        const val REASON_PASSWORD_MISSING = "profile_password_missing"
        const val REASON_PROTECT_FAILED = "profile_protect_failed"
        const val REASON_SIGN_IN = "sign_in_needed"
        const val REASON_GAVE_UP = "gave_up"

        /** "Move to a folder after sending" could not find or make the folder; the document stays where it was. */
        const val REASON_MOVE_FAILED = "move_after_sending_failed"

        /** The format a send writes. An unknown id falls back to PDF, the format every destination accepts. */
        fun sendFormat(settings: SendToSettings): ExportFormat =
            ExportFormat.entries.firstOrNull { it.id == settings.sendFormat } ?: ExportFormat.PDF

        /**
         * The export a send builds: the chosen format, the document's title as the name, every page. A compression preset applies only
         * when it produces the same format; a preset for another format is ignored rather than changing what the profile asked for.
         */
        fun exportSpec(document: Document, pageCount: Int, format: ExportFormat, template: String?, presetId: String? = null): ExportSpec {
            val name = baseName(document, pageCount, template)
            SharePlaces.ceilingOf(presetId, format)?.let { ceiling ->
                return ExportSpec(format = format, filename = name, maxBytes = ceiling)
            }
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
         * the format, the name template, the compression preset or the place it goes to makes a new revision; the same inputs make the
         * same one.
         */
        fun revisionOf(
            document: Document,
            pageCount: Int,
            format: ExportFormat,
            template: String?,
            presetId: String? = null,
            location: String = "",
        ): String {
            val base = "${document.id.value}|${document.updatedAt.toEpochMilliseconds()}|$pageCount|${format.id}|${template.orEmpty()}"
            val preset = presetId?.let { "|preset=$it" }.orEmpty()
            return (base + preset + "|at=$location").byteInputStream().sha256Hex()
        }
    }
}
