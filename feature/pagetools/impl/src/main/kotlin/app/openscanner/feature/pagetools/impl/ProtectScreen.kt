// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/**
 * Writes a password-protected copy of a PDF document (FR-PDF-007): an AES-256 file that needs its password to open, with the
 * permissions the person allows. The original is not changed.
 */
@Composable
fun ProtectScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<ProtectViewModel>(
        key = "pdf-protect-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_protect_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(ProtectAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY, OrganizeStatus.SAVING -> {
                    if (state.resultDocumentId != null) {
                        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_protect_done))
                        OsPrimaryButton(
                            text = stringResource(R.string.os_feature_pagetools_impl_done),
                            onClick = onDone,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                        )
                    } else {
                        ProtectForm(state = state, onAction = viewModel::onAction)
                    }
                }
            }
            state.errorKey?.let { PdfErrorLine(it) }
        }
    }
}

@Composable
private fun ColumnScope.ProtectForm(state: ProtectUiState, onAction: (ProtectAction) -> Unit) {
    // The rule that fails is shown once the person has started repeating the password; before then it would only nag.
    val shownProblem = state.problem?.takeIf { state.confirmation.isNotEmpty() || it != PdfPasswords.REASON_MISMATCH }
    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
        item(key = "passwords") {
            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_protect_intro))
            PdfTextField(
                value = state.userPassword,
                onValueChange = { onAction(ProtectAction.SetUserPassword(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_protect_user),
                password = true,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            PdfTextField(
                value = state.confirmation,
                onValueChange = { onAction(ProtectAction.SetConfirmation(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_protect_confirm),
                password = true,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            PdfTextField(
                value = state.ownerPassword,
                onValueChange = { onAction(ProtectAction.SetOwnerPassword(it)) },
                label = stringResource(R.string.os_feature_pagetools_impl_protect_owner),
                password = true,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            shownProblem?.let { PdfErrorLine(it) }
            OsSectionHeader(stringResource(R.string.os_feature_pagetools_impl_protect_allow))
        }
        items(PermissionSwitch.entries, key = { it.name }) { switch ->
            OsSwitchRow(
                title = stringResource(switchLabelRes(switch)),
                checked = switchValue(state, switch),
                onCheckedChange = { onAction(ProtectAction.SetPermission(switch, it)) },
            )
        }
        item(key = "run") {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_protect_run),
                onClick = { onAction(ProtectAction.Protect) },
                enabled = state.canProtect,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
            )
        }
    }
}

private fun switchValue(state: ProtectUiState, switch: PermissionSwitch): Boolean = when (switch) {
    PermissionSwitch.PRINT -> state.permissions.print
    PermissionSwitch.PRINT_HIGH_QUALITY -> state.permissions.printHighQuality
    PermissionSwitch.COPY -> state.permissions.copy
    PermissionSwitch.MODIFY -> state.permissions.modify
    PermissionSwitch.ANNOTATE -> state.permissions.annotate
    PermissionSwitch.FILL_FORMS -> state.permissions.fillForms
    PermissionSwitch.ASSEMBLE -> state.permissions.assemble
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
