// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.CompressPreset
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the compress screen shows (FR-PDF-004).
 *
 * [chosen] is the setting the write will use, and [predictedBytes] its predicted size: the screen shows the second before the
 * person commits to the first. [targetReached] is false when a target size was asked for and no setting in the ladder met it,
 * so the screen can say so instead of implying the target was met.
 */
data class CompressUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val originalBytes: Long = 0L,
    val preset: CompressPreset? = null,
    val targetMode: Boolean = false,
    val targetMbText: String = "",
    val chosen: PdfCompression? = null,
    val predictedBytes: Long? = null,
    val targetReached: Boolean = true,
    val busy: Boolean = false,
    val errorKey: String? = null,
    val resultDocumentId: String? = null,
)

sealed interface CompressAction {
    data class Unlock(val password: String) : CompressAction

    data class ChoosePreset(val preset: CompressPreset) : CompressAction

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

    init {
        open(password = null)
    }

    fun onAction(action: CompressAction) {
        when (action) {
            is CompressAction.Unlock -> open(action.password)
            is CompressAction.ChoosePreset -> choose(action.preset)
            CompressAction.ChooseTarget -> screen.update {
                it.copy(targetMode = true, preset = null, chosen = null, predictedBytes = null, targetReached = true)
            }

            is CompressAction.SetTargetMb -> screen.update { it.copy(targetMbText = action.text) }
            CompressAction.ApplyTarget -> applyTarget()
            CompressAction.Compress -> compress()
            CompressAction.DismissMessage -> screen.update { it.copy(errorKey = null) }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launch {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    val original = tools.document(documentId)?.sizeBytes ?: 0L
                    screen.update {
                        it.copy(title = result.opened.title, status = OrganizeStatus.READY, originalBytes = original)
                    }
                }

                OpenState.PasswordRequired -> screen.update { it.copy(status = OrganizeStatus.PASSWORD_REQUIRED) }
                OpenState.WrongPassword -> screen.update { it.copy(status = OrganizeStatus.WRONG_PASSWORD) }
                is OpenState.Failed -> screen.update { it.copy(status = OrganizeStatus.FAILED, errorKey = result.reasonKey) }
            }
        }
    }

    private fun choose(preset: CompressPreset) {
        val document = opened ?: return
        screen.update {
            it.copy(preset = preset, targetMode = false, chosen = preset.setting, predictedBytes = null, errorKey = null)
        }
        viewModelScope.launch {
            val result = tools.predictCompression(documentId, document.password, document.info, preset.setting)
            result.onSuccess { bytes -> screen.update { it.copy(predictedBytes = bytes) } }
                .onFailure { error -> screen.update { it.copy(errorKey = error.messageKey) } }
        }
    }

    private fun applyTarget() {
        val document = opened ?: return
        val targetBytes = targetBytesOf(screen.value.targetMbText)
        if (targetBytes <= 0L) {
            screen.update { it.copy(errorKey = REASON_TARGET) }
            return
        }
        viewModelScope.launch {
            when (val result = tools.fitToTarget(documentId, document.password, document.info, targetBytes).getOrNull()) {
                is CompressFit.Fits -> screen.update {
                    it.copy(chosen = result.setting, predictedBytes = result.predictedBytes, targetReached = true, errorKey = null)
                }

                is CompressFit.Closest -> screen.update {
                    it.copy(chosen = result.setting, predictedBytes = result.predictedBytes, targetReached = false, errorKey = null)
                }

                null -> screen.update { it.copy(errorKey = REASON_PREDICTION) }
            }
        }
    }

    private fun compress() {
        val document = opened ?: return
        val current = screen.value
        val setting = current.chosen ?: return
        if (current.busy || current.status != OrganizeStatus.READY) return
        screen.update { it.copy(busy = true, errorKey = null) }
        viewModelScope.launch {
            val result = tools.compress(documentId, document.password, document.info, setting)
            result.onSuccess { created -> screen.update { it.copy(busy = false, resultDocumentId = created.id.value) } }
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
