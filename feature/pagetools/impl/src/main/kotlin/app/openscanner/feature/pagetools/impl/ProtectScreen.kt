// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.pdf.PdfPermissions

/**
 * Writes a password-protected copy of a PDF document (FR-PDF-007, R.14a). The desk is the cover, with the lock the copy will have. The
 * password to open and its repeat are the everyday fields, with the print switch; the owner password and the other permissions sit under
 * Advanced. The primary names the copy; the original is not changed.
 */
@Composable
fun ProtectScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the protected copy, which the finished card offers first (A6b-022). */
    onOpenDocument: (String) -> Unit = {},
) {
    val viewModel = osAssistedViewModel<ProtectViewModel>(
        key = "pdf-protect-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The permission switches are kept as text, so a process death does not reset them (R4). The passwords are never kept here: they
    // are held in memory by the ViewModel only, as the copy needs them.
    var typedPermissions by rememberSaveable { mutableStateOf("") }
    val kept = remember { typedPermissions }
    LaunchedEffect(Unit) {
        val current = viewModel.state.value.permissions
        if (current == PdfPermissions.ALL && kept.length == PermissionSwitch.entries.size) {
            PermissionSwitch.entries.forEachIndexed { index, switch ->
                viewModel.onAction(ProtectAction.SetPermission(switch, kept[index] == '1'))
            }
        }
    }
    LaunchedEffect(state.permissions) {
        typedPermissions = PermissionSwitch.entries.joinToString("") { if (state.permissions.allows(it)) "1" else "0" }
    }
    ProtectContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

@Composable
private fun ProtectContent(
    state: ProtectUiState,
    onAction: (ProtectAction) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenDocument: (String) -> Unit,
    modifier: Modifier,
) {
    val finished = state.resultDocumentId != null
    val ready = state.status == OrganizeStatus.READY || state.status == OrganizeStatus.SAVING
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_protect_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(ProtectAction.Stop) },
    )
    val job: WorkbenchJob = when {
        finished -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_protect_made),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_protect_done),
            nextStep = stringResource(R.string.os_feature_pagetools_impl_done),
            onNextStep = onDone,
        )

        state.failedWrite -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(ProtectAction.Protect) },
        )

        working != null -> working

        else -> WorkbenchJob.Ready
    }

    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_protect_title),
        onBack = onBack,
        primaryLabel = if (finished) {
            stringResource(R.string.os_feature_pagetools_impl_workbench_open_result)
        } else {
            stringResource(R.string.os_feature_pagetools_impl_protect_run)
        },
        onPrimary = {
            when {
                finished -> state.resultDocumentId?.let(onOpenDocument) ?: onDone()
                else -> onAction(ProtectAction.Protect)
            }
        },
        primaryEnabled = finished || state.canProtect,
        page = { ProtectDesk(state = state, onBack = onBack) },
        options = { ProtectOptions(state = state, onAction = onAction) },
        modifier = modifier,
        meta = state.title.ifEmpty { null },
        job = job,
        advancedInside = if (ready) listOf(stringResource(R.string.os_feature_pagetools_impl_protect_advanced_names)) else emptyList(),
        advanced = if (ready) ({ ProtectAdvanced(state = state, onAction = onAction) }) else null,
    )
}

/**
 * The desk: the document's cover, with the lock the copy will have written on it. A document that will not open says so on the desk,
 * and one that is still opening is a skeleton page.
 */
@Composable
private fun ProtectDesk(state: ProtectUiState, onBack: () -> Unit) {
    when (state.status) {
        OrganizeStatus.FAILED -> OsFailure(
            title = stringResource(R.string.os_feature_pagetools_impl_compress_open_failed),
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            fixLabel = stringResource(R.string.os_feature_pagetools_impl_back),
            onFix = onBack,
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.LOADING, OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> OsSkeletonPageStack(
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.READY, OrganizeStatus.SAVING -> CoverDesk(
            thumbPath = state.thumbPath,
            description = stringResource(R.string.os_feature_pagetools_impl_protect_desk_description),
            modifier = Modifier.fillMaxSize(),
            badge = stringResource(
                if (state.userPassword.isEmpty()) {
                    R.string.os_feature_pagetools_impl_protect_badge_open
                } else {
                    R.string.os_feature_pagetools_impl_protect_badge_locked
                },
            ),
        )
    }
}

/** The options sheet: the password while the document is locked, otherwise the password to open, its repeat, and the print switch. */
@Composable
private fun ColumnScope.ProtectOptions(state: ProtectUiState, onAction: (ProtectAction) -> Unit) {
    when (state.status) {
        OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> {
            PasswordGate(
                status = state.status,
                onOpen = { onAction(ProtectAction.Unlock(it)) },
            )
        }

        OrganizeStatus.READY, OrganizeStatus.SAVING -> {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_protect_intro))
            PdfTextField(
                value = state.userPassword,
                onValueChange = { onAction(ProtectAction.SetUserPassword(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_protect_user),
                password = true,
            )
            PdfTextField(
                value = state.confirmation,
                onValueChange = { onAction(ProtectAction.SetConfirmation(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_protect_confirm),
                password = true,
            )
            // The rule that fails is shown once the person has started repeating the password; before then it would only nag.
            state.problem?.takeIf { state.confirmation.isNotEmpty() || it != PdfPasswords.REASON_MISMATCH }?.let { PdfErrorLine(it) }
            if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
            OsSwitchRow(
                title = stringResource(switchLabelRes(PermissionSwitch.PRINT)),
                checked = switchValue(state, PermissionSwitch.PRINT),
                onCheckedChange = { onAction(ProtectAction.SetPermission(PermissionSwitch.PRINT, it)) },
            )
        }

        OrganizeStatus.LOADING, OrganizeStatus.FAILED -> {
            Unit
        }
    }
}

/** Advanced: the owner password, and the permissions beyond printing. */
@Composable
private fun ColumnScope.ProtectAdvanced(state: ProtectUiState, onAction: (ProtectAction) -> Unit) {
    PdfTextField(
        value = state.ownerPassword,
        onValueChange = { onAction(ProtectAction.SetOwnerPassword(it)) },
        label = stringResource(R.string.os_feature_pagetools_impl_protect_owner),
        password = true,
    )
    // The reason the protected copy cannot be made is shown here too, where the owner password is typed; the sheet hides the options.
    state.problem?.takeIf { state.confirmation.isNotEmpty() || it != PdfPasswords.REASON_MISMATCH }?.let { PdfErrorLine(it) }
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_protect_more))
    PermissionSwitch.entries.filterNot { it == PermissionSwitch.PRINT }.forEach { switch ->
        OsSwitchRow(
            title = stringResource(switchLabelRes(switch)),
            checked = switchValue(state, switch),
            onCheckedChange = { onAction(ProtectAction.SetPermission(switch, it)) },
        )
    }
}

private fun switchValue(state: ProtectUiState, switch: PermissionSwitch): Boolean = state.permissions.allows(switch)

/** Whether [permissions] allows [switch]. */
private fun PdfPermissions.allows(switch: PermissionSwitch): Boolean = when (switch) {
    PermissionSwitch.PRINT -> print
    PermissionSwitch.PRINT_HIGH_QUALITY -> printHighQuality
    PermissionSwitch.COPY -> copy
    PermissionSwitch.MODIFY -> modify
    PermissionSwitch.ANNOTATE -> annotate
    PermissionSwitch.FILL_FORMS -> fillForms
    PermissionSwitch.ASSEMBLE -> assemble
}

private fun switchLabelRes(switch: PermissionSwitch): Int = when (switch) {
    PermissionSwitch.PRINT -> R.string.os_feature_pagetools_impl_perm_print
    PermissionSwitch.PRINT_HIGH_QUALITY -> R.string.os_feature_pagetools_impl_perm_print_hq
    PermissionSwitch.COPY -> R.string.os_feature_pagetools_impl_perm_copy
    PermissionSwitch.MODIFY -> R.string.os_feature_pagetools_impl_perm_modify
    PermissionSwitch.ANNOTATE -> R.string.os_feature_pagetools_impl_perm_annotate
    PermissionSwitch.FILL_FORMS -> R.string.os_feature_pagetools_impl_perm_forms
    PermissionSwitch.ASSEMBLE -> R.string.os_feature_pagetools_impl_perm_assemble
}
