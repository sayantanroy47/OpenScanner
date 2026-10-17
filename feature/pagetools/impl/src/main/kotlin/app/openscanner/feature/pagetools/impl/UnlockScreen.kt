// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/**
 * Makes an unencrypted copy of a PDF document (FR-PDF-007: remove restrictions, an explicit action). The file must be opened
 * with its password first; the copy is written beside it as a new document, and the protected original is left as it was.
 */
@Composable
fun UnlockScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<UnlockViewModel>(
        key = "pdf-unlock-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_pagetools_impl_cd_close)

    OsScreen(
        title = stringResource(R.string.os_feature_pagetools_impl_unlock_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = { OsIconButton(icon = OsIcons.Close, contentDescription = closeLabel, onClick = onBack) },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                OrganizeStatus.LOADING -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_busy))

                OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
                    status = state.status,
                    onOpen = { viewModel.onAction(UnlockAction.Unlock(it)) },
                )

                OrganizeStatus.FAILED -> PdfErrorLine(state.errorKey.orEmpty())

                OrganizeStatus.READY, OrganizeStatus.SAVING -> {
                    when {
                        state.resultDocumentId != null -> {
                            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_unlock_done))
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_pagetools_impl_done),
                                onClick = onDone,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                            )
                        }

                        !state.encrypted -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_unlock_not_encrypted))

                        else -> {
                            PdfIntro(stringResource(R.string.os_feature_pagetools_impl_unlock_warning))
                            OsPrimaryButton(
                                text = stringResource(R.string.os_feature_pagetools_impl_unlock_run),
                                onClick = { viewModel.onAction(UnlockAction.RemoveRestrictions) },
                                enabled = !state.busy,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            state.errorKey?.let { PdfErrorLine(it) }
        }
    }
}
