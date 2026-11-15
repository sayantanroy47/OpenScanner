// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.FailureNotices
import app.openscanner.core.common.launchSafely
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.camera.contract.ScanFormat
import app.openscanner.feature.camera.contract.ScanIntents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

data class ReturnUiState(
    val pages: Int = 0,
    val maxBytes: Long? = null,
    val keepCopy: Boolean = false,
    val artifact: ExportArtifact? = null,
    val estimating: Boolean = true,
    val sending: Boolean = false,
    val failed: Boolean = false,
    /** The answer, once built; the screen hands it to the activity and the activity finishes. */
    val result: Intent? = null,
) {
    val missedCap: Boolean get() = artifact?.missedCap == true
    val canSend: Boolean get() = artifact != null && !estimating && !sending

    /**
     * Cancel is not offered while the scan is being handed over: a copy that is half written into the caller's output could not be taken
     * back, and the scan could be trashed for a send that has in fact gone through (R15b-002).
     */
    val canCancel: Boolean get() = !sending
}

/**
 * The sheet a scanned page is returned from (M1 1.13-05): what is about to be sent, how big it is, and "Fit under X" for a
 * caller that has a limit.
 *
 * The export is the one the Share sheet makes, built by the same [ExportDocument], so the size shown is the size of the file
 * sent. Unless the caller or the person asked to keep a copy, the scan is removed from the library once it has been handed over:
 * a form app that asked for a picture of an ID card has no business leaving it in someone's library.
 */
class ReturnViewModel(
    private val documentId: DocumentId,
    private val request: ScanIntentRequest,
    private val repository: DocumentRepository,
    private val exportDocument: ExportDocument,
    private val delivery: ScanResultDelivery,
) : ViewModel() {
    private val state = MutableStateFlow(
        ReturnUiState(maxBytes = request.maxBytes, keepCopy = request.keepCopy),
    )
    val uiState: StateFlow<ReturnUiState> = state.asStateFlow()

    private var building: Job? = null

    init {
        viewModelScope.launchSafely("ReturnViewModel.init") {
            state.update { it.copy(pages = repository.pages(documentId).size) }
            rebuild()
        }
    }

    fun setMaxBytes(bytes: Long?) {
        state.update { it.copy(maxBytes = bytes, artifact = null) }
        rebuild()
    }

    fun setKeepCopy(keep: Boolean) {
        state.update { it.copy(keepCopy = keep) }
    }

    /** Delivers the scan; [ReturnUiState.result] is set when it is ready, or [ReturnUiState.failed] when it could not be. */
    fun send() {
        val current = state.value
        val artifact = current.artifact ?: return
        state.update { it.copy(sending = true, failed = false) }
        viewModelScope.launchSafely("ReturnViewModel.send") {
            // The copy into the caller's output and the thumbnail decode read whole files, so they run off the main thread.
            val answer = runCatching {
                withContext(Dispatchers.IO) {
                    delivery.deliver(request, artifact, current.pages, documentId.value.takeIf { current.keepCopy })
                }
            }
            if (answer.isFailure) {
                state.update { it.copy(sending = false, failed = true) }
                return@launchSafely
            }
            if (!current.keepCopy) {
                // The exports of a scan the person did not keep must not outlive it in cache, the Fit-under candidates included.
                // A file the caller reads through a URI grant is left for now: the caller may still be reading it, and deleting it
                // here would fail that read. The startup sweep of exports whose document is gone removes it later.
                // A purge that fails does not hold the answer back: the scan is already delivered, so the failure is reported and the
                // answer goes out (a throw here would leave the sheet spinning on a finished send).
                try {
                    repository.purge(documentId, deleteExports = !sharesByUri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    FailureNotices.report("ReturnViewModel.purge", failure)
                }
            }
            state.update { it.copy(sending = false, result = answer.getOrNull()) }
        }
    }

    /**
     * True when the answer hands the caller the export file itself through a URI grant (the share path of [ScanResultDelivery]),
     * rather than copying its bytes out or sending a thumbnail.
     */
    private val sharesByUri: Boolean
        get() = request.output == null && request.kind != ScanIntentRequest.Kind.IMAGE_CAPTURE

    /** The error answer, for a caller that must be told rather than left waiting. */
    fun failureResult(): Intent = Intent().putExtra(ScanIntents.EXTRA_ERROR, "export_failed")

    private fun rebuild() {
        building?.cancel()
        state.update { it.copy(estimating = true, failed = false) }
        building = viewModelScope.launchSafely("ReturnViewModel.rebuild") {
            // A document that vanished (purged or trashed meanwhile) cannot be estimated: say so, rather than leave the spinner.
            val document = repository.document(documentId) ?: run {
                state.update { it.copy(estimating = false, failed = true) }
                return@launchSafely
            }
            val spec = specFor(state.value.maxBytes)
            val exported = exportDocument.export(document, spec)
            state.update {
                it.copy(estimating = false, artifact = exported.getOrNull(), failed = exported.getOrNull() == null)
            }
        }
    }

    private fun specFor(maxBytes: Long?): ExportSpec = when (request.format) {
        ScanFormat.PDF -> ExportSpec(format = ExportFormat.PDF, maxBytes = maxBytes)

        // One picture: the first page, as a JPEG. A long image of one page is that page.
        ScanFormat.IMAGE -> ExportSpec(
            format = ExportFormat.LONG_IMAGE,
            pageRange = PageRange.Single(0),
            maxBytes = maxBytes,
        )
    }
}
