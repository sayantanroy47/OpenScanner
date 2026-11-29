// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.applock.api.AppLock
import app.openscanner.feature.applock.api.AppLockState
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * The automation's work (M7 7.5, FR-WFL-004, decision D10): what a request does once the guard has let it through, what it answers,
 * and the events the rest of the app reports.
 *
 * The receivers and the scan activity hand every request to [submit]. A request that the guard refuses gets no answer at all. A
 * request that passes gets one reply to the package it named, and the events go to the packages the person ticked in Settings.
 * Data commands (export, upload, search) wait behind the app lock: while it is up, they are answered `locked`. Events carry no
 * title and no text while it is up, only the identifier and the counts (A11-011).
 */
@Inject
@SingleIn(AppScope::class)
class AutomationService(
    private val context: Context,
    private val settings: TypedSettingsStore<AutomationSettings>,
    private val vault: SecretVault,
    private val documents: DocumentRepository,
    // Lazy: the export, search, OCR and upload pipelines are heavy to build, and the Settings section builds this service too.
    private val export: Lazy<ExportDocument>,
    private val search: Lazy<SearchProvider>,
    private val ocr: Lazy<OcrJob>,
    private val uploads: Lazy<AutomationUploads>,
    private val appLock: AppLock,
    private val dispatchers: AppDispatchers,
    // Lazy: Trash's handlers include the key's, which works through this service, so Trash is read only when a key moves.
    private val trash: Lazy<TrashRepository>,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)

    /** Serialises the writes to the automation key (copy, replace, put back, delete forever). */
    private val keyLock = Mutex()
    private val delivery = AutomationDelivery(context)
    private val keyTrash = AutomationKeyTrash(
        vault = vault,
        trash = { trash.value },
        titleOfOldKey = { context.getString(R.string.os_feature_automation_impl_trash_old_key) },
    )

    /** The settings as they change, for the Settings section. */
    val settingsFlow: Flow<AutomationSettings> get() = settings.flow

    /** The settings as they are now. */
    suspend fun current(): AutomationSettings = settings.get()

    suspend fun setEnabled(on: Boolean) = settings.update { it.copy(enabled = on) }

    suspend fun setIncludeText(on: Boolean) = settings.update { it.copy(includeText = on) }

    suspend fun setEventPackage(packageName: String, on: Boolean) = settings.update { it.withEventPackage(packageName, on) }

    /** Sets the output folder to the tree URI [uri], or clears it with null. */
    suspend fun setOutputFolder(uri: String?) = settings.update { it.copy(outputFolder = uri) }

    /**
     * The key to copy: the stored one, or a new one when none has been made yet. Serialised with the other key writes, so two taps
     * on a first copy cannot each make a key, which would leave the one that was copied not working.
     */
    suspend fun keyForCopy(): String = withContext(dispatchers.io) { keyLock.withLock { storedKey() ?: makeKey() } }

    /**
     * Replaces the key (Y2): the old one stops working at once and goes to Trash, where Put back makes it the key again.
     * Returns its Trash item for the snackbar's Undo, or null when there was no key yet.
     */
    suspend fun regenerateKey(): TrashItemId? = withContext(dispatchers.io) { keyLock.withLock { keyTrash.replace() } }

    /** The Undo after [regenerateKey]: the old key is the key again, and the one just made goes to Trash. */
    suspend fun undoRegenerate(item: TrashItemId): Boolean = trash.value.putBack(item)

    /** Put back from Trash: the trashed key becomes the key, and the current one takes its place in Trash. */
    suspend fun putBackKey(item: TrashItem): Boolean = withContext(dispatchers.io) { keyLock.withLock { keyTrash.putBack(item) } }

    /** Delete forever: the trashed key leaves the vault. */
    suspend fun deleteKeyForever(item: TrashItem) = withContext(dispatchers.io) { keyLock.withLock { keyTrash.deleteForever(item) } }

    /** The known automation apps that are installed, in the order the Settings list shows them. */
    suspend fun installedKnownApps(): List<String> = withContext(dispatchers.io) {
        KnownAutomationApps.packages.filter { isInstalled(it) }
    }

    /**
     * Runs one request from a receiver or the scan activity.
     *
     * @param permissionEnforced true when the system already checked the permission for this request.
     * @param scanOnly true for the scan activity, which takes a scan and nothing else.
     * @param onDone runs when the work has ended, which is when a broadcast's pending result is finished.
     */
    fun submit(action: String?, extras: CommandExtras, permissionEnforced: Boolean, scanOnly: Boolean, onDone: () -> Unit) {
        scope.launch {
            try {
                handle(action, extras, permissionEnforced, scanOnly)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                OsLog.e(TAG, "automation request failed", failure)
            } finally {
                onDone()
            }
        }
    }

    /** A scan has finished and its document is in the library. Tells the packages the person ticked, while automation is on. */
    fun scanFinished(documentId: DocumentId, created: Boolean) {
        // A read that fails (the database, the settings file) is reported as a notice, not left to end the process (A14).
        scope.launchSafely("automation.scanEvent") {
            val current = settings.get()
            if (!current.enabled) return@launchSafely
            val document = visibleDocument(documentId) ?: return@launchSafely
            // While the app lock is up, the event carries the identifier and the count, never the title (A11-011).
            val locked = isLocked()
            val outcome = AutomationOutcome(
                command = EVENT_SCAN_FINISHED,
                requestId = null,
                ok = true,
                documentId = documentId.value,
                title = if (locked) null else document.title,
                pageCount = document.pageCount,
                created = created,
            )
            broadcastEvent(AutomationContract.EVENT_SCAN_FINISHED, outcome, current)
        }
    }

    /** A document's text has been read and it is whole (the pipeline has finished it). Tells the packages the person ticked. */
    fun ocrDone(documentId: DocumentId) {
        scope.launchSafely("automation.ocrEvent") {
            val current = settings.get()
            if (!current.enabled) return@launchSafely
            val document = visibleDocument(documentId) ?: return@launchSafely
            // While the app lock is up, neither the title nor the recognised text leaves the app. The text is not read at all (A11-011).
            val locked = isLocked()
            val text = if (current.includeText && !locked) readText(documentId) else null
            val outcome = AutomationOutcome(
                command = EVENT_OCR_DONE,
                requestId = null,
                ok = true,
                documentId = documentId.value,
                title = if (locked) null else document.title,
                pageCount = document.pageCount,
                text = text,
            )
            broadcastEvent(AutomationContract.EVENT_OCR_DONE, outcome, current)
        }
    }

    private suspend fun handle(action: String?, extras: CommandExtras, permissionEnforced: Boolean, scanOnly: Boolean) {
        val current = settings.get()
        // A scan goes through the activity, because only a foreground app may start one; a scan broadcast is ignored, and so is
        // a command sent to the scan activity that is not a scan.
        if (scanOnly != (action == AutomationContract.ACTION_SCAN)) return
        val decision = AutomationGuard.decide(
            enabled = current.enabled,
            permissionEnforced = permissionEnforced,
            suppliedKey = extras.string(AutomationContract.EXTRA_KEY),
            storedKey = withContext(dispatchers.io) { storedKey() },
        )
        // A refused request is not answered: the caller learns nothing about the switch or the key.
        if (decision !is GuardDecision.Allowed) return
        // A reply goes only to a known automation app or to a package the person ticked for events (A11c-020).
        val replyAllowed = KnownAutomationApps.packages.toSet() + current.eventPackages
        when (val parsed = AutomationCommandParser.parse(action, extras, replyAllowed)) {
            is ParseResult.Invalid -> answer(
                replyPackage = parsed.replyPackage,
                outcome = AutomationOutcome(
                    command = commandName(action),
                    requestId = parsed.requestId,
                    ok = false,
                    error = "invalid_${parsed.field}",
                ),
                current = current,
            )

            is ParseResult.Parsed -> run(parsed.request, current)
        }
    }

    private suspend fun run(request: ParsedRequest, current: AutomationSettings) {
        val command = request.command
        if (command is AutomationCommand.Scan) {
            startScan(command.mode)
            return
        }
        if (isLocked()) {
            answer(request.replyPackage, failed(command, request, ERROR_LOCKED), current)
            return
        }
        try {
            when (command) {
                is AutomationCommand.Export -> queueExport(command, request, current)
                is AutomationCommand.Upload -> runUpload(command, request, current)
                is AutomationCommand.Query -> runQuery(command, request, current)
                is AutomationCommand.Scan -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The app that asked waits for a RESULT: a step that throws is answered as a failure, then logged as before.
            answer(request.replyPackage, failed(command, request, ERROR_FAILED), current)
            throw failure
        }
    }

    /**
     * Hands an export to [AutomationExportWorker], so the receiver returns at once and the export is not bound to its time limit.
     * A request that cannot be queued is answered here as a failure, because nothing else would answer it.
     */
    private fun queueExport(command: AutomationCommand.Export, request: ParsedRequest, current: AutomationSettings) {
        val queued = runCatching { AutomationExportWorker.enqueue(context, command, request) }.isSuccess
        if (!queued) answer(request.replyPackage, failed(command, request, ERROR_FAILED), current)
    }

    /**
     * Runs an export that [AutomationExportWorker] was queued for, on the IO dispatcher as the requests on the receiver path are.
     * The app lock is checked again, because the export runs after the request that asked for it and the lock may have come up
     * in between.
     */
    suspend fun runQueuedExport(request: ParsedRequest) {
        val command = request.command as? AutomationCommand.Export ?: return
        withContext(dispatchers.io) {
            val current = settings.get()
            if (isLocked()) {
                answer(request.replyPackage, failed(command, request, ERROR_LOCKED), current)
                return@withContext
            }
            try {
                runExport(command, request, current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A queued export that throws is answered as a failure here, since nothing else answers the app that asked.
                answer(request.replyPackage, failed(command, request, ERROR_FAILED), current)
                throw failure
            }
        }
    }

    /**
     * Whether the lock keeps data commands out now.
     *
     * A request that starts the process arrives before the lock has read its settings, while the state is still Unknown; read
     * at once, that would answer `locked` to a person who has no lock. So this waits briefly for the lock's first decision.
     * A decision that does not come in that time still counts as locked: the safe side.
     */
    private suspend fun isLocked(): Boolean {
        val decided = withTimeoutOrNull(LOCK_DECISION_MILLIS) { appLock.state.first { it != AppLockState.Unknown } }
        return decided != AppLockState.Open
    }

    /** Opens the camera through the app's own scan intent, in [mode] when one was named. Nothing is returned to the caller. */
    private fun startScan(mode: String?) {
        val intent = Intent(AutomationContract.APP_SCAN_ACTION)
            .setComponent(ComponentName(context.packageName, AutomationContract.MAIN_ACTIVITY))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (mode != null) intent.putExtra(AutomationContract.LAUNCH_MODE_EXTRA, mode)
        context.startActivity(intent)
    }

    private suspend fun runExport(command: AutomationCommand.Export, request: ParsedRequest, current: AutomationSettings) {
        val document = visibleDocument(DocumentId(command.documentId))
        if (document == null) {
            answer(request.replyPackage, failed(command, request, ERROR_NOT_FOUND), current)
            return
        }
        val artifact = export.value.export(document, ExportSpec(format = command.format.toFormat())).getOrNull()
        if (artifact == null) {
            answer(request.replyPackage, failed(command, request, ERROR_FAILED), current)
            return
        }
        val folder = current.outputFolder
        val saved = folder?.let { delivery.saveToFolder(it.toUri(), File(artifact.path), artifact.displayName, artifact.mimeType) }
        val shared = request.replyPackage?.let { delivery.shareWithReply(File(artifact.path), artifact.displayName, it) }
        val uri = shared ?: saved
        if (uri == null) {
            val error = if (folder != null) ERROR_FOLDER_WRITE_FAILED else ERROR_FAILED
            answer(request.replyPackage, failed(command, request, error), current)
            return
        }
        val outcome = AutomationOutcome(
            command = commandName(command),
            requestId = request.requestId,
            ok = true,
            documentId = document.id.value,
            title = document.title,
            pageCount = document.pageCount,
            uri = uri.toString(),
            mime = artifact.mimeType,
            fileName = artifact.displayName,
        )
        answer(request.replyPackage, outcome, current, grant = shared)
    }

    private suspend fun runUpload(command: AutomationCommand.Upload, request: ParsedRequest, current: AutomationSettings) {
        // The upload queue takes any document in the library, so the visibility rule is applied here, as for export and query.
        if (visibleDocument(DocumentId(command.documentId)) == null) {
            answer(request.replyPackage, failed(command, request, ERROR_NOT_FOUND), current)
            return
        }
        val outcome = when (val start = uploads.value.request(DocumentId(command.documentId), command.destination)) {
            is AutomationUploadStart.Queued -> AutomationOutcome(
                command = commandName(command),
                requestId = request.requestId,
                ok = true,
                documentId = command.documentId,
                jobId = start.jobId,
                started = start.started,
            )

            is AutomationUploadStart.AlreadySent -> AutomationOutcome(
                command = commandName(command),
                requestId = request.requestId,
                ok = true,
                documentId = command.documentId,
                jobId = start.jobId,
                started = false,
            )

            AutomationUploadStart.NoDestination -> failed(command, request, ERROR_NO_DESTINATION)

            AutomationUploadStart.NoDocument -> failed(command, request, ERROR_NOT_FOUND)
        }
        answer(request.replyPackage, outcome, current)
    }

    private suspend fun runQuery(command: AutomationCommand.Query, request: ParsedRequest, current: AutomationSettings) {
        val hits = search.value.search(command.text, limit = MAX_RESULTS).getOrNull()
        if (hits == null) {
            answer(request.replyPackage, failed(command, request, ERROR_FAILED), current)
            return
        }
        val rows = ArrayList<QueryHit>()
        val seen = HashSet<String>()
        for (hit in hits) {
            if (rows.size >= MAX_RESULTS) break
            if (!seen.add(hit.documentId)) continue
            // A search result is shown only for a document the person may see, as the library shows it.
            if (visibleDocument(DocumentId(hit.documentId)) == null) continue
            rows += QueryHit(
                documentId = hit.documentId,
                title = hit.title,
                snippet = if (current.includeText) hit.snippet else null,
            )
        }
        val outcome = AutomationOutcome(
            command = commandName(command),
            requestId = request.requestId,
            ok = true,
            count = rows.size,
            results = AutomationPayload.queryResults(rows).toString(),
        )
        answer(request.replyPackage, outcome, current)
    }

    /** The document, when it is in the library and the automation may see it: not trashed and not one the person marked sensitive. */
    private suspend fun visibleDocument(id: DocumentId): Document? =
        documents.document(id)?.takeUnless { it.isTrashed || it.sensitive }

    /** The whole text of a document, in page order. Read only when the person allowed recognised text. */
    private suspend fun readText(id: DocumentId): String {
        val pages = documents.pages(id).sortedBy { it.index }
        val text = StringBuilder()
        for (page in pages) {
            val pageText = ocr.value.textOf(page)
            if (pageText.isEmpty()) continue
            if (text.isNotEmpty()) text.append('\n')
            text.append(pageText)
        }
        return text.toString()
    }

    /** Sends the reply to [replyPackage], when the request named one. */
    private fun answer(replyPackage: String?, outcome: AutomationOutcome, current: AutomationSettings, grant: Uri? = null) {
        if (replyPackage == null) return
        AutomationBroadcasts.send(
            context = context,
            action = AutomationContract.EVENT_RESULT,
            extras = AutomationPayload.extras(outcome, includeText = current.includeText),
            packages = listOf(replyPackage),
            grant = grant,
        )
    }

    /** Sends an event to the packages the person ticked. Nothing is sent to any other package. */
    private fun broadcastEvent(action: String, outcome: AutomationOutcome, current: AutomationSettings) {
        AutomationBroadcasts.send(
            context = context,
            action = action,
            extras = AutomationPayload.extras(outcome, includeText = current.includeText),
            packages = current.eventPackages,
            grant = null,
        )
    }

    private fun failed(command: AutomationCommand, request: ParsedRequest, error: String) = AutomationOutcome(
        command = commandName(command),
        requestId = request.requestId,
        ok = false,
        error = error,
        documentId = (command as? AutomationCommand.Export)?.documentId ?: (command as? AutomationCommand.Upload)?.documentId,
    )

    private fun commandName(command: AutomationCommand): String = when (command) {
        is AutomationCommand.Scan -> "SCAN"
        is AutomationCommand.Export -> "EXPORT"
        is AutomationCommand.Upload -> "UPLOAD"
        is AutomationCommand.Query -> "QUERY"
    }

    private fun commandName(action: String?): String = when (action) {
        AutomationContract.ACTION_SCAN -> "SCAN"
        AutomationContract.ACTION_EXPORT -> "EXPORT"
        AutomationContract.ACTION_UPLOAD -> "UPLOAD"
        AutomationContract.ACTION_QUERY -> "QUERY"
        else -> "UNKNOWN"
    }

    private fun storedKey(): String? = vault.read(AutomationKey.VAULT_NAME)?.takeIf { AutomationKey.isWellFormed(it) }

    private fun makeKey(): String = AutomationKey.generate().also { vault.write(AutomationKey.VAULT_NAME, it) }

    @Suppress("DEPRECATION")
    private fun isInstalled(packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
    }.isSuccess

    private fun ExportKind.toFormat(): ExportFormat = when (this) {
        ExportKind.PDF -> ExportFormat.PDF
        ExportKind.JPG -> ExportFormat.JPG
        ExportKind.TXT -> ExportFormat.TXT
    }

    private companion object {
        const val TAG = "Automation"
        const val EVENT_SCAN_FINISHED = "SCAN_FINISHED"
        const val EVENT_OCR_DONE = "OCR_DONE"
        const val MAX_RESULTS = 20
        const val ERROR_LOCKED = "locked"

        /** How long a request waits for the lock to read its settings at a cold start. A DataStore read takes far less. */
        const val LOCK_DECISION_MILLIS = 3_000L
        const val ERROR_NOT_FOUND = "not_found"
        const val ERROR_FAILED = "failed"
        const val ERROR_FOLDER_WRITE_FAILED = "folder_write_failed"
        const val ERROR_NO_DESTINATION = "no_destination"
    }
}
