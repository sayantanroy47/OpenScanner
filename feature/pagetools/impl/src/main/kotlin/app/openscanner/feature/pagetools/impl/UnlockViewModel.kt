// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the unlock screen shows. Removing the password is explicit: the screen offers it once the file has opened. */
data class UnlockUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    /** Whether the file is encrypted at all; an unencrypted file has nothing to remove. */
    val encrypted: Boolean = false,
    /** The cover picture of the document, for the desk. */
    val thumbPath: String? = null,
    val busy: Boolean = false,
    /** Pages written so far, out of [progressTotal] (both zero until the write has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    /** True when the unlocked copy could not be written: the original is unchanged, and the screen offers Try again. */
    val failedWrite: Boolean = false,
    val resultDocumentId: String? = null,
)

sealed interface UnlockAction {
    data class Unlock(val password: String) : UnlockAction

    /** Writes a copy of the file without its password or restrictions (FR-PDF-007). The original is not changed. */
    data object RemoveRestrictions : UnlockAction

    /** Stops the copy that is being written. Nothing is kept from it (A6b-020). */
    data object Stop : UnlockAction

    data object DismissMessage : UnlockAction
}

/** Makes an unencrypted copy of a PDF document, as the explicit "remove restrictions" action (FR-PDF-007). */
@AssistedInject
class UnlockViewModel(
    @Assisted private val documentId: DocumentId,
    private val tools: PdfToolApi,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(UnlockViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): UnlockViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("UnlockViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): UnlockViewModel
    }

    private val screen = MutableStateFlow(UnlockUiState())

    /** The write running now, so Stop can cancel it. */
    private var writing: Job? = null
    val state: StateFlow<UnlockUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null

    init {
        open(password = null)
    }

    fun onAction(action: UnlockAction) {
        when (action) {
            is UnlockAction.Unlock -> open(action.password)
            UnlockAction.RemoveRestrictions -> removeRestrictions()
            UnlockAction.Stop -> stop()
            UnlockAction.DismissMessage -> screen.update { it.copy(errorKey = null) }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("UnlockViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    screen.update {
                        it.copy(
                            title = result.opened.title,
                            status = OrganizeStatus.READY,
                            encrypted = result.opened.info.encrypted,
                            thumbPath = result.opened.thumbPath,
                        )
                    }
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

    /** Stops the copy that is being written: the write is cancelled and the screen says nothing was changed (A6b-020). */
    private fun stop() {
        val job = writing ?: return
        writing = null
        job.cancel()
        screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED, failedWrite = false) }
    }

    private fun removeRestrictions() {
        val document = opened ?: return
        val current = screen.value
        if (current.busy || current.status != OrganizeStatus.READY) return
        screen.update { it.copy(busy = true, errorKey = null, failedWrite = false, progressDone = 0, progressTotal = 0) }
        writing = viewModelScope.launchSafely("UnlockViewModel.removeRestrictions") {
            val result = try {
                tools.unlock(documentId, document.password, document.info) { done, total ->
                    screen.update { it.copy(progressDone = done, progressTotal = total) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A copy that throws has failed: the screen says so and is not left busy with no message (R4).
                null
            }
            if (result == null) {
                screen.update { it.copy(busy = false, errorKey = PdfToolActions.REASON_WRITE, failedWrite = true) }
                return@launchSafely
            }
            result.onSuccess { created -> screen.update { it.copy(busy = false, resultDocumentId = created.id.value) } }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey, failedWrite = true) } }
        }
    }
}
