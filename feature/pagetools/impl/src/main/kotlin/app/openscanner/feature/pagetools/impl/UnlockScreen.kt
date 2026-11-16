// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel

/**
 * Makes an unencrypted copy of a PDF document (FR-PDF-007: remove restrictions, an explicit action, R.14a). The desk is the cover, with
 * its password state written on it. The file must be opened with its password first; the copy is a new document, and the protected
 * original is left as it was. Nothing here is Advanced: the one decision is the primary.
 */
@Composable
fun UnlockScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the copy without its password, which the finished card offers first (A6b-022). */
    onOpenDocument: (String) -> Unit = {},
) {
    val viewModel = osAssistedViewModel<UnlockViewModel>(
        key = "pdf-unlock-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    UnlockContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

@Composable
private fun UnlockContent(
    state: UnlockUiState,
    onAction: (UnlockAction) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenDocument: (String) -> Unit,
    modifier: Modifier,
) {
    val finished = state.resultDocumentId != null
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_unlock_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(UnlockAction.Stop) },
    )
    val job: WorkbenchJob = when {
        finished -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_unlock_made),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_unlock_done),
            nextStep = stringResource(R.string.os_feature_pagetools_impl_done),
            onNextStep = onDone,
        )

        state.failedWrite -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(UnlockAction.RemoveRestrictions) },
        )

        working != null -> working

        else -> WorkbenchJob.Ready
    }
    val canRemove = state.status == OrganizeStatus.READY && state.encrypted && !state.busy

    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_unlock_title),
        onBack = onBack,
        primaryLabel = if (finished) {
            stringResource(R.string.os_feature_pagetools_impl_workbench_open_result)
        } else {
            stringResource(R.string.os_feature_pagetools_impl_unlock_run)
        },
        onPrimary = {
            when {
                finished -> state.resultDocumentId?.let(onOpenDocument) ?: onDone()
                else -> onAction(UnlockAction.RemoveRestrictions)
            }
        },
        primaryEnabled = finished || canRemove,
        page = { UnlockDesk(state = state, onBack = onBack) },
        options = { UnlockOptions(state = state, onAction = onAction) },
        modifier = modifier,
        meta = state.title.ifEmpty { null },
        job = job,
    )
}

/** The desk: the cover, with whether the file has a password written in its corner. */
@Composable
private fun UnlockDesk(state: UnlockUiState, onBack: () -> Unit) {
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
            description = stringResource(R.string.os_feature_pagetools_impl_unlock_desk_description),
            modifier = Modifier.fillMaxSize(),
            badge = stringResource(
                if (state.encrypted) {
                    R.string.os_feature_pagetools_impl_unlock_badge_locked
                } else {
                    R.string.os_feature_pagetools_impl_unlock_badge_open
                },
            ),
        )
    }
}

/** The options sheet: the password while the document is locked; otherwise what the copy is, or that there is nothing to remove. */
@Composable
private fun ColumnScope.UnlockOptions(state: UnlockUiState, onAction: (UnlockAction) -> Unit) {
    when (state.status) {
        OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> {
            PasswordGate(
                status = state.status,
                onOpen = { onAction(UnlockAction.Unlock(it)) },
            )
        }

        OrganizeStatus.READY, OrganizeStatus.SAVING -> {
            if (state.encrypted) {
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_unlock_warning))
            } else {
                PdfIntro(stringResource(R.string.os_feature_pagetools_impl_unlock_not_encrypted))
            }
            if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
        }

        OrganizeStatus.LOADING, OrganizeStatus.FAILED -> {
            Unit
        }
    }
}
