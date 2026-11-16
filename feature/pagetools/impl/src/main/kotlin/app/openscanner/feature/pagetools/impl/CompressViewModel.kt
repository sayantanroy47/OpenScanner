// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What the compress screen shows (FR-PDF-004, R.14a).
 *
 * [quality] and [colour] are the two everyday choices; [chosen] is the setting the write will use, and [predictedBytes] its predicted
 * size: the screen shows the size before the person commits. [targetReached] is false when a target size was asked for and no setting
 * in the ladder met it, so the screen can say so instead of implying the target was met. [thumbPath] is the first page's picture, which
 * the before and after are drawn from; null until the library has made one.
 */
data class CompressUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val originalBytes: Long = 0L,
    val thumbPath: String? = null,
    val quality: CompressQuality = CompressQuality.BALANCED,
    val colour: CompressColour = CompressColour.IN_COLOUR,
    val targetMode: Boolean = false,
    val targetMbText: String = "",
    val chosen: PdfCompression? = null,
    val predictedBytes: Long? = null,
    val targetReached: Boolean = true,
    val busy: Boolean = false,
    /** Pages written so far in the compress, out of [progressTotal] (both zero until the write has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    val resultDocumentId: String? = null,
    /** The size of the copy that was written, once it is; the screen reports this, not the size before. */
    val resultBytes: Long? = null,
)

sealed interface CompressAction {
    /** Stops the compressed copy that is being written (A6b-020). */
    data object Stop : CompressAction

    data class Unlock(val password: String) : CompressAction

    /** Picks the quality; the setting is the quality in the chosen colour, and its size is predicted at once. */
    data class ChooseQuality(val quality: CompressQuality) : CompressAction

    /** Picks the colour; the setting is the chosen quality in this colour, and its size is predicted at once. */
    data class ChooseColour(val colour: CompressColour) : CompressAction

    /** Switches to the target-size mode; the target itself is set by [SetTargetMb] and applied by [ApplyTarget]. */
    data object ChooseTarget : CompressAction

    data class SetTargetMb(val text: String) : CompressAction

    data object ApplyTarget : CompressAction

    data object Compress : CompressAction

    data object DismissMessage : CompressAction
}

/** Writes a compressed copy of one PDF document as a new document (FR-PDF-004). The predicted size comes first, from the writer. */
@AssistedInject
class CompressViewModel(
    @Assisted private val documentId: DocumentId,
    private val tools: PdfToolApi,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(CompressViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): CompressViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("CompressViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): CompressViewModel
    }

    private val screen = MutableStateFlow(CompressUiState())
    val state: StateFlow<CompressUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null

    /** The size prediction of the setting now chosen, if one is being measured. */
    private var predicting: Job? = null

    /** The write running now, so Stop can cancel it (A6b-020). */
    private var writing: Job? = null

    /** The search for the setting that fits a target size, which writes scratch copies, so Stop can cancel it too (A6b-031). */
    private var searching: Job? = null

    /** Stops the compressed copy that is being written, or the search for a target: cancelled, and the screen says nothing was changed. */
    private fun stop() {
        // A stop is offered only while a write or a search is running; a job that has finished has nothing left to stop.
        if (!screen.value.busy) return
        val job = writing ?: searching ?: return
        writing = null
        searching = null
        job.cancel()
        screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED) }
    }

    init {
        open(password = null)
    }

    fun onAction(action: CompressAction) {
        when (action) {
            is CompressAction.Unlock -> {
                open(action.password)
            }

            is CompressAction.ChooseQuality -> {
                screen.update { it.copy(quality = action.quality) }
                choose()
            }

            is CompressAction.ChooseColour -> {
                screen.update { it.copy(colour = action.colour) }
                choose()
            }

            CompressAction.ChooseTarget -> {
                screen.update {
                    it.copy(targetMode = true, chosen = null, predictedBytes = null, targetReached = true)
                }
            }

            is CompressAction.SetTargetMb -> {
                screen.update { it.copy(targetMbText = action.text) }
            }

            CompressAction.ApplyTarget -> {
                applyTarget()
            }

            CompressAction.Compress -> {
                compress()
            }

            CompressAction.Stop -> {
                stop()
            }

            CompressAction.DismissMessage -> {
                screen.update { it.copy(errorKey = null) }
            }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("CompressViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    val document = tools.document(documentId)
                    screen.update {
                        it.copy(
                            title = result.opened.title,
                            status = OrganizeStatus.READY,
                            originalBytes = document?.sizeBytes ?: 0L,
                            thumbPath = document?.coverThumbPath,
                        )
                    }
                    // The default choice is shown with its size from the start, so the person sees a result on the page at once.
                    choose()
                }

                OpenState.PasswordRequired -> {
                    screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }
                }

                OpenState.WrongPassword -> {
                    screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                }

                is OpenState.Failed -> {
                    screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = result.reasonKey) }
                }
            }
        }
    }

    /** Chooses the setting of the current quality and colour, and predicts its size. */
    private fun choose() {
        val document = opened ?: return
        val current = screen.value
        val setting = CompressChoice(current.quality, current.colour).setting
        screen.update { it.copy(targetMode = false, chosen = setting, predictedBytes = null, targetReached = true, errorKey = null) }
        // A measurement of a setting that has been left is not wanted, so a newer choice stops it rather than letting each tap's
        // full write to a scratch file run to the end.
        predicting?.cancel()
        predicting = viewModelScope.launchSafely("CompressViewModel.choose") {
            val result = tools.predictCompression(documentId, document.password, document.info, setting)
            // A prediction for a setting the person has since left is dropped, so the size on screen is the one for the choice shown.
            result.onSuccess { bytes ->
                screen.update { if (it.chosen == setting) it.copy(predictedBytes = bytes) else it }
            }.onFailure { error ->
                screen.update { if (it.chosen == setting) it.copy(errorKey = error.messageKey) else it }
            }
        }
    }

    private fun applyTarget() {
        val document = opened ?: return
        if (screen.value.busy) return
        val targetBytes = targetBytesOf(screen.value.targetMbText)
        if (targetBytes <= 0L) {
            screen.update { it.copy(errorKey = REASON_TARGET) }
            return
        }
        screen.update { it.copy(busy = true, errorKey = null, progressDone = 0, progressTotal = 0) }
        searching = viewModelScope.launchSafely("CompressViewModel.applyTarget") {
            val outcome = tools.fitToTarget(documentId, document.password, document.info, targetBytes) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            val fit = outcome.getOrNull()
            searching = null
            screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0) }
            // An answer for a target the person has since left is dropped, so the quality chips and the copy agree.
            if (!screen.value.targetMode) return@launchSafely
            when (fit) {
                is CompressFit.Fits -> screen.update {
                    it.copy(chosen = fit.setting, predictedBytes = fit.predictedBytes, targetReached = true, errorKey = null)
                }

                is CompressFit.Closest -> screen.update {
                    it.copy(chosen = fit.setting, predictedBytes = fit.predictedBytes, targetReached = false, errorKey = null)
                }

                // The reason the search gave (a missing file, a scan that needs its copy), not a prediction failure it did not have.
                null -> screen.update { it.copy(errorKey = outcome.errorOrNull()?.messageKey ?: REASON_PREDICTION) }
            }
        }
    }

    private fun compress() {
        val document = opened ?: return
        val current = screen.value
        val setting = current.chosen ?: return
        if (current.busy || current.status != OrganizeStatus.READY) return
        screen.update { it.copy(busy = true, errorKey = null, progressDone = 0, progressTotal = 0) }
        writing = viewModelScope.launchSafely("CompressViewModel.compress") {
            val result = tools.compress(documentId, document.password, document.info, setting) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            result.onSuccess { created ->
                screen.update { it.copy(busy = false, resultDocumentId = created.id.value, resultBytes = created.sizeBytes) }
            }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey) } }
        }
    }

    companion object {
        const val REASON_TARGET = "pdf_compress_target_invalid"
        const val REASON_PREDICTION = "pdf_compress_prediction_failed"

        /** Megabytes as typed, to bytes; zero for a text that is not a positive number. */
        fun targetBytesOf(megabytes: String): Long = SplitViewModel.targetBytesOf(megabytes)
    }
}
