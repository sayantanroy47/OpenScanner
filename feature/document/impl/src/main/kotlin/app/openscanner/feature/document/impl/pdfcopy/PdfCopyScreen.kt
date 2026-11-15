// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.pdfcopy

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.navigation.PdfCopyRoute
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.feature.document.impl.R

/**
 * "Make a PDF copy?" (critique 2026-10-26, P0, the owner's "show, then convert"): a PDF tool chosen for a scan says what it needs,
 * makes the copy on a yes, and then [onOpen]s the tool on the copy in place of this screen. The scan is never changed.
 */
@Composable
fun PdfCopyScreen(
    route: PdfCopyRoute,
    onBack: () -> Unit,
    onOpen: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<PdfCopyViewModel>(
        key = "pdf-copy-${route.documentId}-${route.actionId}-${route.toolId}",
        extras = pdfCopyExtras(route),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(state.next) { state.next?.let(onOpen) }
    val copyTitle = stringResource(R.string.os_feature_document_impl_pdf_copy_name, state.title.orEmpty())
    PdfCopyContent(
        state = state,
        onMake = { viewModel.makeCopy(copyTitle) },
        onBack = onBack,
        onRetryLoad = viewModel::retryLoad,
        modifier = modifier,
    )
}

/** The step with its state given, so a screenshot test can draw each state. */
@Composable
fun PdfCopyContent(
    state: PdfCopyUiState,
    onMake: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onRetryLoad: () -> Unit = {},
) {
    val colors = OsTheme.colors
    // The system back gesture and key leave the screen too, and that would end the view model (and the copy being written with it):
    // while the copy is made, back waits, as the arrow and the Cancel button do.
    BackHandler(enabled = state.working) { }
    OsScreen(
        title = stringResource(R.string.os_feature_document_impl_pdf_copy_title),
        // Leaving while the copy is being written would cancel it part-way (the view model is cleared with the screen), so the way out
        // waits for it, as the disabled Cancel button says.
        onBack = { if (!state.working) onBack() },
        modifier = modifier.fillMaxSize(),
    ) { body ->
        when {
            state.gone -> OsFailure(
                title = stringResource(R.string.os_feature_document_impl_pdf_copy_gone_title),
                reason = stringResource(R.string.os_feature_document_impl_pdf_copy_gone_reason),
                fixLabel = stringResource(R.string.os_feature_document_impl_pdf_copy_back),
                onFix = onBack,
                modifier = body,
            )

            state.loadFailed -> OsFailure(
                title = stringResource(R.string.os_feature_document_impl_pdf_copy_load_failed_title),
                reason = stringResource(R.string.os_feature_document_impl_pdf_copy_load_failed_reason),
                fixLabel = stringResource(R.string.os_feature_document_impl_pdf_copy_try_again),
                onFix = onRetryLoad,
                otherWayLabel = stringResource(R.string.os_feature_document_impl_pdf_copy_back),
                onOtherWay = onBack,
                modifier = body,
            )

            state.failed -> OsFailure(
                title = stringResource(R.string.os_feature_document_impl_pdf_copy_failed_title),
                reason = if (state.pagesNotDrawn.isNotEmpty()) {
                    pluralStringResource(
                        R.plurals.os_feature_document_impl_pdf_copy_pages_not_drawn,
                        state.pagesNotDrawn.size,
                        state.pagesNotDrawn.joinToString(", "),
                    )
                } else {
                    stringResource(R.string.os_feature_document_impl_pdf_copy_failed_reason)
                },
                fixLabel = stringResource(R.string.os_feature_document_impl_pdf_copy_try_again),
                onFix = onMake,
                otherWayLabel = stringResource(R.string.os_feature_document_impl_pdf_copy_back),
                onOtherWay = onBack,
                modifier = body,
            )

            else -> Column(
                body.padding(horizontal = OsSpacing.xl, vertical = OsSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.md),
            ) {
                val tool = if (state.toolLabelRes != 0) {
                    stringResource(state.toolLabelRes)
                } else {
                    stringResource(R.string.os_feature_document_impl_pdf_copy_this_tool)
                }
                Text(
                    text = stringResource(R.string.os_feature_document_impl_pdf_copy_needs, tool),
                    color = colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (state.title != null) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.os_feature_document_impl_pdf_copy_what,
                            state.pageCount,
                            state.title,
                            state.pageCount,
                        ),
                        color = colors.inkMuted,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                state.reusedCopyMadeAt?.let { madeAt ->
                    Text(
                        text = stringResource(
                            R.string.os_feature_document_impl_pdf_copy_reused,
                            OsDates.dayMonth(OsDates.at(madeAt)),
                        ),
                        color = colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                OsPrimaryButton(
                    text = stringResource(
                        when {
                            state.working -> R.string.os_feature_document_impl_pdf_copy_working
                            state.reusedCopyMadeAt != null -> R.string.os_feature_document_impl_pdf_copy_use
                            else -> R.string.os_feature_document_impl_pdf_copy_make
                        },
                    ),
                    onClick = onMake,
                    enabled = !state.working && state.title != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_document_impl_pdf_copy_cancel),
                    onClick = onBack,
                    enabled = !state.working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun pdfCopyExtras(route: PdfCopyRoute): CreationExtras = MutableCreationExtras().apply {
    set(PdfCopyViewModel.ROUTE, route)
}
