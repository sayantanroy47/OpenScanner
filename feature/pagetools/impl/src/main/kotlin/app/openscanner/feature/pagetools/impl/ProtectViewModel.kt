// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.common.launchSafely
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfPermissions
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

/** The permissions a protected PDF can withhold, one switch each (FR-PDF-007). */
enum class PermissionSwitch { PRINT, PRINT_HIGH_QUALITY, COPY, MODIFY, ANNOTATE, FILL_FORMS, ASSEMBLE }

/**
 * What the protect screen shows. The passwords are held here only while the screen is open. [problem] is the reason the pair
 * cannot protect the file yet, or null when it can; a password the person has not started typing is not yet a problem.
 */
data class ProtectUiState(
    val title: String = "",
    val status: OrganizeStatus = OrganizeStatus.LOADING,
    val userPassword: String = "",
    val ownerPassword: String = "",
    val confirmation: String = "",
    val permissions: PdfPermissions = PdfPermissions.ALL,
    /** The cover picture of the document, for the desk. */
    val thumbPath: String? = null,
    val busy: Boolean = false,
    /** Pages written so far, out of [progressTotal] (both zero until the write has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    /** True when the copy itself could not be written: the original is unchanged, and the screen offers Try again. */
    val failedWrite: Boolean = false,
    val resultDocumentId: String? = null,
) {
    val problem: String?
        get() = if (userPassword.isEmpty()) null else PdfPasswords.problem(userPassword, ownerPassword, confirmation)

    /** Whether the file can be written now: a user password that passes the rules, and no write already running. */
    val canProtect: Boolean
        get() = userPassword.isNotEmpty() && problem == null && !busy && status == OrganizeStatus.READY
}

sealed interface ProtectAction {
    /** Stops the protected copy that is being written. Nothing is kept from it (A6b-020). */
    data object Stop : ProtectAction

    /** Opens the file, when it is encrypted, with the password the person typed. */
    data class Unlock(val password: String) : ProtectAction

    data class SetUserPassword(val password: String) : ProtectAction

    data class SetOwnerPassword(val password: String) : ProtectAction

    data class SetConfirmation(val password: String) : ProtectAction

    data class SetPermission(val switch: PermissionSwitch, val allowed: Boolean) : ProtectAction

    data object Protect : ProtectAction

    data object DismissMessage : ProtectAction
}

/** Writes an AES-256 copy of one PDF document, with the permissions the person chose (FR-PDF-007). */
@AssistedInject
class ProtectViewModel(
    @Assisted private val documentId: DocumentId,
    private val tools: PdfToolApi,
) : ViewModel() {
    @AssistedFactory
    @ViewModelAssistedFactoryKey(ProtectViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ProtectViewModel =
            create(extras[PDF_DOCUMENT_ID] ?: error("ProtectViewModel needs a document id"))

        fun create(@Assisted documentId: DocumentId): ProtectViewModel
    }

    private val screen = MutableStateFlow(ProtectUiState())

    /** The write running now, so Stop can cancel it. */
    private var writing: Job? = null

    /** Stops the protected copy that is being written: cancelled, and the screen says nothing was changed (A6b-020). */
    private fun stop() {
        val job = writing ?: return
        writing = null
        job.cancel()
        screen.update { it.copy(busy = false, progressDone = 0, progressTotal = 0, errorKey = REASON_STOPPED, failedWrite = false) }
    }
    val state: StateFlow<ProtectUiState> = screen.asStateFlow()

    private var opened: OpenedPdf? = null

    init {
        open(password = null)
    }

    fun onAction(action: ProtectAction) {
        when (action) {
            is ProtectAction.Unlock -> open(action.password)

            is ProtectAction.SetUserPassword -> screen.update { it.copy(userPassword = action.password, errorKey = null) }

            is ProtectAction.SetOwnerPassword -> screen.update { it.copy(ownerPassword = action.password, errorKey = null) }

            is ProtectAction.SetConfirmation -> screen.update { it.copy(confirmation = action.password, errorKey = null) }

            is ProtectAction.SetPermission -> screen.update {
                it.copy(permissions = withSwitch(it.permissions, action.switch, action.allowed))
            }

            ProtectAction.Protect -> protect()

            ProtectAction.Stop -> stop()

            ProtectAction.DismissMessage -> screen.update { it.copy(errorKey = null) }
        }
    }

    private fun open(password: String?) {
        screen.update { it.copy(status = OrganizeStatus.LOADING, errorKey = null) }
        viewModelScope.launchSafely("ProtectViewModel.open") {
            when (val result = tools.openForTool(documentId, password)) {
                is OpenState.Ready -> {
                    opened = result.opened
                    screen.update {
                        it.copy(title = result.opened.title, status = OrganizeStatus.READY, thumbPath = result.opened.thumbPath)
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

    private fun protect() {
        val document = opened ?: return
        val current = screen.value
        if (!current.canProtect) return
        screen.update { it.copy(busy = true, errorKey = null, failedWrite = false, progressDone = 0, progressTotal = 0) }
        writing = viewModelScope.launchSafely("ProtectViewModel.protect") {
            val result = try {
                tools.protect(
                    documentId = documentId,
                    password = document.password,
                    info = document.info,
                    userPassword = current.userPassword,
                    ownerPassword = current.ownerPassword,
                    permissions = current.permissions,
                    onProgress = { done, total -> screen.update { it.copy(progressDone = done, progressTotal = total) } },
                )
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
            // The passwords have done their job once the copy is written: they are not kept on the screen state after that.
            result.onSuccess { created ->
                screen.update {
                    it.copy(busy = false, resultDocumentId = created.id.value, userPassword = "", ownerPassword = "", confirmation = "")
                }
            }
                .onFailure { error -> screen.update { it.copy(busy = false, errorKey = error.messageKey, failedWrite = true) } }
        }
    }

    companion object {
        /** [permissions] with one switch set; the rest stay as they were. */
        fun withSwitch(permissions: PdfPermissions, switch: PermissionSwitch, allowed: Boolean): PdfPermissions = when (switch) {
            PermissionSwitch.PRINT -> permissions.copy(print = allowed)
            PermissionSwitch.PRINT_HIGH_QUALITY -> permissions.copy(printHighQuality = allowed)
            PermissionSwitch.COPY -> permissions.copy(copy = allowed)
            PermissionSwitch.MODIFY -> permissions.copy(modify = allowed)
            PermissionSwitch.ANNOTATE -> permissions.copy(annotate = allowed)
            PermissionSwitch.FILL_FORMS -> permissions.copy(fillForms = allowed)
            PermissionSwitch.ASSEMBLE -> permissions.copy(assemble = allowed)
        }
    }
}
