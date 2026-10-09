// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel

/**
 * The review screen (FR-CAP-004, FR-EDT-001..008), as the Review artboard draws it.
 *
 * Two modes on one surface. **Result** shows the page as it will be saved, with the page strip and the filter tiles
 * under it. **Crop** swaps the result for the original with the quad over it, and the toolbar for Auto, Full and Reset;
 * Done keeps the crop and goes back to the result, re-rendered. Everything the user does here is a change to the page's
 * recipe, so every change can be undone from the snackbar (FR-UX-005).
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
    val undoHost = LocalUndoHost.current

    // The appearance is committed and re-rendered only once the user stops changing it. A slider drag emits a value per
    // frame, and rendering each one would mean a full encode per frame of a gesture.
    LaunchedEffect(state.filter, state.adjustments) {
        kotlinx.coroutines.delay(APPEARANCE_SETTLE_MS)
        if (!state.isCropping) viewModel.onAction(ReviewAction.Render)
    }

    // Every operation hands back its own undo, and the snackbar is where the user finds it (FR-UX-005).
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val undoMessage = state.undo?.let { token -> undoMessage(token.operation) }
    LaunchedEffect(state.undo) {
        val token = state.undo ?: return@LaunchedEffect
        // The snackbar owns the token from here: it carries it back in the Undo action, a second operation replaces
        // it, and one that is ignored simply stops being offered.
        undoHost?.showUndo(undoMessage.orEmpty(), undoLabel) { viewModel.onAction(ReviewAction.Undo(token)) }
        viewModel.onAction(ReviewAction.DismissUndo)
    }

    OsScreen(
        title = stringResource(
            if (state.isCropping) {
                R.string.os_feature_editor_impl_crop_title
            } else if (state.isErasing) {
                R.string.os_feature_editor_impl_erase_title
            } else {
                R.string.os_feature_editor_impl_review_title
            },
        ),
        subtitle = if (state.hasPages) {
            stringResource(R.string.os_feature_editor_impl_page_of, state.currentIndex + 1, state.pageCount)
        } else {
            null
        },
        modifier = modifier,
        trailing = {
            if (state.isCropping) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_editor_impl_done),
                    onClick = { viewModel.onAction(ReviewAction.CommitCrop) },
                )
            } else if (state.isErasing) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_editor_impl_done),
                    enabled = state.eraserStrokes.isNotEmpty(),
                    onClick = { viewModel.onAction(ReviewAction.ApplyErase) },
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_editor_impl_save),
                    enabled = state.hasPages,
                    onClick = { viewModel.commitAndExit(onDone) },
                )
            }
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    !state.hasPages && !state.loading -> {
                        Text(
                            text = stringResource(R.string.os_feature_editor_impl_empty),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }

                    state.isCropping && state.originalPath != null -> {
                        CropEditorSurface(
                            imagePath = state.originalPath!!,
                            imageWidth = state.originalWidth,
                            imageHeight = state.originalHeight,
                            quad = state.quad,
                            detectedQuad = state.detectedQuad,
                            onQuadChange = { viewModel.onAction(ReviewAction.SetQuad(it)) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    state.isErasing -> {
                        EraserSurface(
                            imagePath = state.resultPath ?: state.originalPath,
                            imageWidth = state.resultWidth,
                            imageHeight = state.resultHeight,
                            strokes = state.eraserStrokes,
                            brushRadius = state.brushRadius,
                            onStroke = { viewModel.onAction(ReviewAction.AddStroke(it)) },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    else -> {
                        ResultImage(path = state.resultPath ?: state.originalPath, modifier = Modifier.fillMaxSize())
                    }
                }
                if (state.rendering) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center), color = OsTheme.colors.accent)
                }
                if (state.retakeSuggested && !state.isCropping && !state.isErasing) {
                    RetakeNotice(
                        grade = state.quality?.grade?.name.orEmpty(),
                        onRetake = { state.currentPage?.let { onRetake(it.id) } },
                        onDismiss = { viewModel.onAction(ReviewAction.DismissRetake) },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    )
                }
            }

            if (state.isCropping) {
                CropToolbar(state = state, onAction = viewModel::onAction)
            } else if (state.isErasing) {
                EraserToolbar(state = state, onAction = viewModel::onAction)
            } else if (state.hasPages) {
                if (state.pageCount > 1) {
                    PageStrip(state = state, onAction = viewModel::onAction)
                }
                EnhancePanel(
                    filters = filters,
                    selectedFilterId = state.filter.id,
                    adjustments = state.adjustments,
                    swatches = state.swatches,
                    onFilterSelected = { viewModel.onAction(ReviewAction.SetFilter(it)) },
                    onAdjustmentsChange = { viewModel.onAction(ReviewAction.SetAdjustments(it)) },
                    ops = state.ops,
                    onOpChange = { id, parameters -> viewModel.onAction(ReviewAction.SetOpParameters(id, parameters)) },
                    onErase = { viewModel.onAction(ReviewAction.EnterErase) },
                )
                if (state.pageCount > 1) {
                    OsTextButton(
                        color = OsTheme.colors.ink,
                        text = stringResource(R.string.os_feature_editor_impl_apply_to_all),
                        onClick = { viewModel.onAction(ReviewAction.ApplyLookToAll) },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                if (state.paperSheetOpen) {
                    PaperSheet(
                        current = state.currentPage?.recipe?.pageSize ?: PageSize(),
                        onPick = { viewModel.onAction(ReviewAction.SetPaper(it)) },
                        onClose = { viewModel.onAction(ReviewAction.ShowPaperSheet(false)) },
                    )
                }
                ResultToolbar(
                    state = state,
                    onAction = viewModel::onAction,
                    onRetake = onRetake,
                    onAddPages = onAddPages,
                )
            }
        }
    }
}

/**
 * "Retake suggested" (M1 1.21-01): a chip over the top of the picture when the page's text was read badly, with the grade, a tap
 * to retake the page, and a small close that stops it being shown again for this page (FR-CAP-008). It never blocks saving.
 */
@Composable
private fun RetakeNotice(grade: String, onRetake: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_retake_suggested, grade),
            selected = true,
            onClick = onRetake,
        )
        OsIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.os_feature_editor_impl_retake_dismiss),
            onClick = onDismiss,
            size = 40.dp,
        )
    }
}

/** The eraser's controls: how big the brush is, take back the last stroke, clear them all, or leave (M1 1.19-02). */
@Composable
private fun EraserToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_editor_impl_erase_hint),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_small),
                selected = state.brushRadius == BRUSH_SMALL,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_SMALL)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_medium),
                selected = state.brushRadius == BRUSH_MEDIUM,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_MEDIUM)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_large),
                selected = state.brushRadius == BRUSH_LARGE,
                onClick = { onAction(ReviewAction.SetBrushRadius(BRUSH_LARGE)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_undo_stroke),
                enabled = state.eraserStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.UndoStroke) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_clear),
                enabled = state.eraserStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.ClearStrokes) },
            )
            OsChip(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = { onAction(ReviewAction.CancelErase) },
            )
        }
    }
}

/** The page as it will be saved, on the desk: fitted, never cropped by the box. */
@Composable
private fun ResultImage(path: String?, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_editor_impl_cd_result)
    Box(modifier.padding(16.dp), contentAlignment = Alignment.Center) {
        PageThumbnail(
            path = path,
            contentDescription = label,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}

/** The pages of the document, small; tapping one opens it, and the current one is ringed in the accent. */
@Composable
private fun PageStrip(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        itemsIndexed(state.pages, key = { _, page -> page.id.value }) { index, page ->
            val selected = index == state.currentIndex
            val label = stringResource(R.string.os_feature_editor_impl_cd_page_thumbnail, index + 1)
            Box(
                Modifier
                    .size(width = 40.dp, height = 54.dp)
                    .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                    .border(
                        width = if (selected) 2.dp else 1.dp,
                        color = if (selected) OsTheme.colors.accent else OsTheme.colors.outline,
                        shape = RoundedCornerShape(OsTheme.shape.thumbnail),
                    )
                    .clickable(role = Role.Button) { onAction(ReviewAction.SelectPage(index)) }
                    .semantics { contentDescription = label },
            ) {
                PageThumbnail(path = page.thumbPath, contentDescription = null, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

/** What the result view offers, ordered by how often each is used. */
@Composable
private fun ResultToolbar(
    state: ReviewUiState,
    onAction: (ReviewAction) -> Unit,
    onRetake: (PageId) -> Unit,
    onAddPages: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        state.messageKey?.let { key ->
            Text(
                text = stringResource(messageFor(key)),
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
                color = OsTheme.colors.ink,
                text = stringResource(R.string.os_feature_editor_impl_crop),
                enabled = state.currentPage != null,
                onClick = { onAction(ReviewAction.EnterCrop) },
            )
            OsIconButton(
                icon = Icons.Filled.Refresh,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_rotate),
                onClick = { onAction(ReviewAction.RotateClockwise) },
            )
            OsTextButton(
                color = OsTheme.colors.ink,
                text = stringResource(R.string.os_feature_editor_impl_paper),
                onClick = { onAction(ReviewAction.ShowPaperSheet(!state.paperSheetOpen)) },
            )
            OsTextButton(
                color = OsTheme.colors.ink,
                text = stringResource(R.string.os_feature_editor_impl_cd_retake),
                enabled = state.currentPage != null,
                onClick = { state.currentPage?.let { onRetake(it.id) } },
            )
        }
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
            OsIconButton(
                icon = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_delete),
                enabled = state.currentPage != null,
                onClick = { onAction(ReviewAction.DeleteCurrent) },
            )
            OsIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_add),
                onClick = onAddPages,
            )
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_move_right),
                enabled = state.currentIndex < state.pageCount - 1,
                onClick = { onAction(ReviewAction.MoveCurrent(1)) },
            )
        }
    }
}

/** What the crop view offers: where to put the corners, in one tap each (FR-EDT-001). */
@Composable
private fun CropToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_editor_impl_crop_hint),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_auto),
                onClick = { onAction(ReviewAction.AutoCrop) },
                enabled = state.detectedQuad != null,
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_full),
                onClick = { onAction(ReviewAction.FullCrop) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_cd_reset),
                onClick = { onAction(ReviewAction.ResetCrop) },
            )
            OsIconButton(
                icon = Icons.Filled.Add,
                contentDescription = stringResource(R.string.os_feature_editor_impl_cd_expand),
                onClick = { onAction(ReviewAction.ExpandCrop) },
            )
            OsTextButton(
                color = OsTheme.colors.ink,
                text = stringResource(R.string.os_feature_editor_impl_cancel),
                onClick = { onAction(ReviewAction.CancelCrop) },
            )
        }
    }
}

/** The paper the page is saved onto (FR-EDT-006), including a size the user types. */
@Composable
private fun PaperSheet(current: PageSize, onPick: (PageSize) -> Unit, onClose: () -> Unit) {
    var customOpen by remember { mutableStateOf(current.preset == PaperPreset.CUSTOM) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(OsTheme.colors.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_editor_impl_paper),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val presets = listOf(
                PaperPreset.AUTO to R.string.os_feature_editor_impl_paper_auto,
                PaperPreset.A4 to R.string.os_feature_editor_impl_paper_a4,
                PaperPreset.A5 to R.string.os_feature_editor_impl_paper_a5,
                PaperPreset.LETTER to R.string.os_feature_editor_impl_paper_letter,
                PaperPreset.LEGAL to R.string.os_feature_editor_impl_paper_legal,
                PaperPreset.ID1 to R.string.os_feature_editor_impl_paper_id1,
            )
            itemsIndexed(presets) { _, (preset, label) ->
                OsChip(
                    text = stringResource(label),
                    selected = current.preset == preset && !customOpen,
                    onClick = {
                        customOpen = false
                        onPick(current.copy(preset = preset))
                    },
                )
            }
            itemsIndexed(listOf(PaperPreset.CUSTOM)) { _, _ ->
                OsChip(
                    text = stringResource(R.string.os_feature_editor_impl_paper_custom),
                    selected = customOpen,
                    onClick = { customOpen = true },
                )
            }
        }
        if (customOpen) {
            CustomPaper(current = current, onApply = onPick)
        }
        OsTextButton(text = stringResource(R.string.os_feature_editor_impl_cancel), onClick = onClose)
    }
}

@Composable
private fun CustomPaper(current: PageSize, onApply: (PageSize) -> Unit) {
    var widthText by remember { mutableStateOf(millimetres(current.customWidthMm)) }
    var heightText by remember { mutableStateOf(millimetres(current.customHeightMm)) }
    val width = widthText.toFloatOrNull()
    val height = heightText.toFloatOrNull()
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        MillimetreField(value = widthText, label = stringResource(R.string.os_feature_editor_impl_width_mm)) {
            widthText =
                it
        }
        Spacer(Modifier.size(8.dp))
        MillimetreField(value = heightText, label = stringResource(R.string.os_feature_editor_impl_height_mm)) {
            heightText =
                it
        }
        Spacer(Modifier.size(8.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_editor_impl_apply),
            enabled = width != null && height != null && width > 0f && height > 0f,
            onClick = {
                onApply(
                    current.copy(
                        preset = PaperPreset.CUSTOM, customWidthMm = width ?: 0f,
                        customHeightMm =
                            height ?: 0f,
                    ),
                )
            },
        )
    }
}

@Composable
private fun MillimetreField(value: String, label: String, onChange: (String) -> Unit) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it.isDigit() || it == '.' }.take(MAX_MM_DIGITS)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
        ),
        modifier = Modifier.size(width = 104.dp, height = 64.dp),
    )
}

/** A size in millimetres as the text field starts out: blank until the user has typed one. */
private fun millimetres(value: Float): String = value.takeIf { it > 0f }?.toInt()?.toString().orEmpty()

private fun messageFor(key: String): Int = when (key) {
    "error_recipe_write" -> R.string.os_feature_editor_impl_error_save
    "error_render_failed" -> R.string.os_feature_editor_impl_error_render
    "error_delete_failed" -> R.string.os_feature_editor_impl_error_delete
    else -> R.string.os_feature_editor_impl_crop_hint
}

@Composable
private fun undoMessage(operation: UndoToken.Operation): String = stringResource(
    when (operation) {
        UndoToken.Operation.ROTATE -> R.string.os_feature_editor_impl_undo_rotate
        UndoToken.Operation.RESET -> R.string.os_feature_editor_impl_undo_reset
        UndoToken.Operation.MOVE -> R.string.os_feature_editor_impl_undo_move
        UndoToken.Operation.DUPLICATE -> R.string.os_feature_editor_impl_undo_duplicate
        UndoToken.Operation.CROP -> R.string.os_feature_editor_impl_undo_crop
        UndoToken.Operation.DELETE -> R.string.os_feature_editor_impl_undo_delete
        UndoToken.Operation.FILTER -> R.string.os_feature_editor_impl_undo_filter
        UndoToken.Operation.CLEANUP -> R.string.os_feature_editor_impl_undo_cleanup
    },
)

/** How long the appearance must stop changing before it is committed and rendered. */
private const val APPEARANCE_SETTLE_MS = 400L
private const val MAX_MM_DIGITS = 6

/**
 * The two route arguments, as the CreationExtras an assisted ViewModel reads.
 *
 * `START_PAGE_ID` is set only when there is a page: a `CreationExtras` slot holds a non-null value, so "no start
 * page" is the absence of the key, and the ViewModel reads it back as null either way.
 */
private fun reviewExtras(documentId: DocumentId, startPageId: PageId?): CreationExtras =
    MutableCreationExtras().apply {
        set(ReviewViewModel.DOCUMENT_ID, documentId)
        if (startPageId != null) set(ReviewViewModel.START_PAGE_ID, startPageId)
    }
