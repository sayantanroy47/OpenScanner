// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel

/**
 * The review screen (FR-CAP-004, FR-EDT-002).
 *
 * Crop one page, check it, move on. The crop editor fills the screen because that is the only thing
 * the user is doing here; everything else - rotate, reset, include more, the page tray - stays in a
 * single strip at the bottom, where a thumb reaches and where it never covers the page.
 */
@Composable
fun ReviewScreen(
    documentId: DocumentId,
    startPageId: PageId?,
    /** The filters the strip offers, supplied by the app so this module needs no registry of its own. */
    filters: List<app.openscanner.core.domain.filter.FilterSpec>,
    onDone: () -> Unit,
    onAddPages: () -> Unit,
    onRetake: (PageId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<ReviewViewModel>(
        key = "review-${documentId.value}",
        extras = reviewExtras(documentId, startPageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // The appearance is committed and re-rendered only once the user stops changing it. A slider drag
    // emits a value per frame, and rendering each one would mean a full encode per frame of a gesture.
    androidx.compose.runtime.LaunchedEffect(state.filter, state.adjustments) {
        kotlinx.coroutines.delay(APPEARANCE_SETTLE_MS)
        viewModel.onAction(ReviewAction.Render)
    }

    OsScreen(
        title = stringResource(R.string.os_feature_editor_impl_crop_title),
        subtitle = if (state.hasPages) {
            stringResource(
                R.string.os_feature_editor_impl_page_of,
                state.currentIndex + 1,
                state.pageCount,
            )
        } else {
            null
        },
        modifier = modifier,
        trailing = {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_editor_impl_done),
                enabled = state.hasPages,
                onClick = { viewModel.commitAndExit(onDone) },
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (state.hasPages && state.imagePath != null) {
                    CropEditorSurface(
                        imagePath = state.imagePath!!,
                        imageWidth = state.imageWidth,
                        imageHeight = state.imageHeight,
                        quad = state.quad,
                        onQuadChange = { viewModel.onAction(ReviewAction.SetQuad(it)) },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (!state.loading) {
                    Text(
                        text = stringResource(R.string.os_feature_editor_impl_empty),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                if (state.rendering) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                        color = OsTheme.colors.accent,
                    )
                }
            }

            if (state.hasPages) {
                EnhancePanel(
                    filters = filters,
                    selectedFilterId = state.filter.id,
                    adjustments = state.adjustments,
                    onFilterSelected = { viewModel.onAction(ReviewAction.SetFilter(it)) },
                    onAdjustmentsChange = { viewModel.onAction(ReviewAction.SetAdjustments(it)) },
                )
            }

            CropToolbar(
                state = state,
                onAction = viewModel::onAction,
                onRetake = onRetake,
                onAddPages = onAddPages,
            )
        }
    }
}

/** One strip of actions, ordered by how often each is used. */
@Composable
private fun CropToolbar(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onRetake: (PageId) -> Unit,
    onAddPages: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        state.messageKey?.let { key ->
            Text(
                text = stringResource(
                    when (key) {
                        "error_recipe_write" -> R.string.os_feature_editor_impl_crop_title
                        else -> R.string.os_feature_editor_impl_crop_hint
                    },
                ),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(4.dp))
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsTextButton(
                text = stringResource(R.string.os_feature_editor_impl_cd_reset),
                onClick = { onAction(ReviewAction.ResetCrop) },
            )
            OsIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_expand),
                onClick = { onAction(ReviewAction.ExpandCrop) },
            )
            OsIconButton(
                icon = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_rotate),
                onClick = { onAction(ReviewAction.RotateClockwise) },
            )
        }

        Spacer(Modifier.height(4.dp))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_move_left),
                enabled = state.currentIndex > 0,
                onClick = { onAction(ReviewAction.MoveCurrent(-1)) },
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_editor_impl_cd_retake),
                enabled = state.currentPage != null,
                onClick = { state.currentPage?.let { onRetake(it.id) } },
            )
            state.currentPage?.let { page ->
                OsTextButton(
                    text = stringResource(R.string.os_feature_editor_impl_cd_delete),
                    onClick = { onAction(ReviewAction.DeleteCurrent) },
                )
            }
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_move_right),
                enabled = state.currentIndex < state.pageCount - 1,
                onClick = { onAction(ReviewAction.MoveCurrent(1)) },
            )
        }

        Spacer(Modifier.height(4.dp))

        OsTextButton(
            text = stringResource(R.string.os_feature_editor_impl_cd_add),
            onClick = onAddPages,
        )
    }
}
/** How long the appearance must stop changing before it is committed and rendered. */
private const val APPEARANCE_SETTLE_MS = 400L

/**
 * The two route arguments, as the CreationExtras an assisted ViewModel reads.
 *
 * **startPageId is set even when it is null**, which looks redundant and is not: MutableCreationExtras
 * distinguishes a key that was never set from one set to null only in that both read back as null � so
 * setting it explicitly documents that "no page" is a value this ViewModel accepts, rather than a key
 * somebody forgot. ReviewViewModel reads it without a fallback for the same reason.
 */
private fun reviewExtras(documentId: DocumentId, startPageId: PageId?): CreationExtras =
    MutableCreationExtras().apply {
        set(ReviewViewModel.DOCUMENT_ID, documentId)
        if (startPageId != null) set(ReviewViewModel.START_PAGE_ID, startPageId)
    }
