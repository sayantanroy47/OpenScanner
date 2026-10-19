// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.document.UndoToken
import app.openscanner.core.domain.ops.BlurMode
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    onBack: () -> Unit = {},
    /** Saves the pages and shares the document at once (FR-UX-003: Done, Share, the app); null hides the button. */
    onShare: (() -> Unit)? = null,
) {
    val viewModel = osAssistedViewModel<ReviewViewModel>(
        key = "review-${documentId.value}",
        extras = reviewExtras(documentId, startPageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    var moreOpen by remember { mutableStateOf(false) }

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

    // Leaving commits what has not been yet: a crop still being dragged, or a look tapped less than the settle time ago. Both
    // the header's back and the system's go this way, or a quick back after a filter tap left the page as it was.
    val leave: () -> Unit = { viewModel.commitAndExit(onBack) }
    BackHandler(onBack = leave)
    // An open More panel closes first; registered after, so it takes the press before [leave] does.
    BackHandler(enabled = moreOpen) { moreOpen = false }

    Column(modifier.fillMaxSize().statusBarsPadding()) {
        ReviewHeader(
            title = stringResource(
                if (state.isCropping) {
                    R.string.os_feature_editor_impl_crop_title
                } else if (state.isErasing) {
                    R.string.os_feature_editor_impl_erase_title
                } else if (state.isBlurring) {
                    R.string.os_feature_editor_impl_blur_title
                } else {
                    R.string.os_feature_editor_impl_review_title
                },
            ),
            // "Page 1 of 3 · Auto": where the user is, and the look the page has.
            subtitle = if (state.hasPages) {
                stringResource(R.string.os_feature_editor_impl_page_of, state.currentIndex + 1, state.pageCount) +
                    " · " + filterLabel(state.filter.id, state.autoChoice)
            } else {
                null
            },
            onBack = leave,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        state.isCropping -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            onClick = { viewModel.onAction(ReviewAction.CommitCrop) },
                        )

                        state.isErasing -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            enabled = state.eraserStrokes.isNotEmpty(),
                            onClick = { viewModel.onAction(ReviewAction.ApplyErase) },
                        )

                        state.isBlurring -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_done),
                            color = OsTheme.colors.ink,
                            enabled = state.blurStrokes.isNotEmpty(),
                            onClick = { viewModel.onAction(ReviewAction.ApplyBlur) },
                        )

                        // The board's Reset: back to the look the page arrived with.
                        !state.adjustments.isDefault || state.ops.isNotEmpty() -> OsTextButton(
                            text = stringResource(R.string.os_feature_editor_impl_reset),
                            onClick = {
                                viewModel.onAction(ReviewAction.SetAdjustments(Adjustments()))
                                state.ops.keys.forEach { viewModel.onAction(ReviewAction.SetOpParameters(it, null)) }
                            },
                        )
                    }
                    if (onShare != null && state.hasPages && !state.isCropping && !state.isBrushing) {
                        OsIconButton(
                            icon = OsIcons.Share,
                            contentDescription = stringResource(R.string.os_feature_editor_impl_share),
                            onClick = { viewModel.commitAndExit(onShare) },
                        )
                    }
                }
            },
        )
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
                        wand = state.wand,
                        onWand = { (x, y) -> viewModel.onAction(ReviewAction.Wand(x, y)) },
                    )
                }

                state.isBlurring -> {
                    EraserSurface(
                        imagePath = state.resultPath ?: state.originalPath,
                        imageWidth = state.resultWidth,
                        imageHeight = state.resultHeight,
                        strokes = state.blurStrokes,
                        brushRadius = state.brushRadius,
                        onStroke = { viewModel.onAction(ReviewAction.AddBlurStroke(it)) },
                        modifier = Modifier.fillMaxSize(),
                        shade = OsTheme.colors.accent.copy(alpha = BLUR_SHADE_ALPHA),
                    )
                }

                else -> {
                    ResultImage(
                        path = state.resultPath ?: state.originalPath,
                        filterKey = state.filter.id,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (state.rendering) {
                // A thin bar along the page's foot rather than a spinner over the text.
                LinearProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 64.dp, vertical = 6.dp)
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp)),
                    color = OsTheme.colors.ink,
                    trackColor = OsTheme.colors.outline,
                    gapSize = 0.dp,
                )
            }
            if (state.retakeSuggested && !state.isCropping && !state.isBrushing) {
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
        } else if (state.isBlurring) {
            BlurToolbar(state = state, onAction = viewModel::onAction)
        } else if (state.hasPages) {
            PageStrip(state = state, onAction = viewModel::onAction, onAddPages = onAddPages)
            // The tools scroll inside a capped band, so the page above keeps most of the screen: with the sliders open it is
            // the picture they change, and pushing it off screen would make the live preview pointless.
            val toolsMax =
                with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * TOOLS_SHARE).toDp() }
            Column(Modifier.heightIn(max = toolsMax).verticalScroll(rememberScrollState())) {
                EnhancePanel(
                    filters = filters,
                    selectedFilterId = state.filter.id,
                    adjustments = state.adjustments,
                    swatches = state.swatches,
                    placeholder = state.currentPage?.thumbPath,
                    autoPreview = state.resultPath.takeIf { state.filter.id == FilterIds.AUTO },
                    autoChoice = state.autoChoice.takeIf { state.filter.id == FilterIds.AUTO },
                    onFilterSelected = { viewModel.onAction(ReviewAction.SetFilter(it)) },
                    onAdjustmentsChange = { viewModel.onAction(ReviewAction.SetAdjustments(it)) },
                    ops = state.ops,
                    onOpChange = { id, parameters -> viewModel.onAction(ReviewAction.SetOpParameters(id, parameters)) },
                    onErase = {
                        moreOpen = false
                        viewModel.onAction(ReviewAction.EnterErase)
                    },
                    onBlur = {
                        moreOpen = false
                        viewModel.onAction(ReviewAction.EnterBlur)
                    },
                    showTools = moreOpen,
                )
                if (moreOpen) {
                    MorePanel(state = state, onAction = viewModel::onAction)
                }
            }
            if (state.paperSheetOpen) {
                PaperSheet(
                    current = state.currentPage?.recipe?.pageSize ?: PageSize(),
                    onPick = { viewModel.onAction(ReviewAction.SetPaper(it)) },
                    onClose = { viewModel.onAction(ReviewAction.ShowPaperSheet(false)) },
                )
            }
            ReviewBar(
                state = state,
                moreOpen = moreOpen,
                onToggleMore = { moreOpen = !moreOpen },
                onAction = viewModel::onAction,
                onRetake = onRetake,
                onSave = { viewModel.commitAndExit(onDone) },
            )
        }
    }
}

/** The board's Review header: back, the title with "Page 1 of 3 · Auto" under it, and one quiet action on the right. */
@Composable
private fun ReviewHeader(
    title: String,
    subtitle: String?,
    onBack: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsIconButton(
            icon = OsIcons.Back,
            contentDescription = stringResource(R.string.os_feature_editor_impl_cd_back),
            onClick = onBack,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                )
            }
        }
        trailing()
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
            icon = OsIcons.Close,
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
            text = stringResource(
                if (state.wand) {
                    R.string.os_feature_editor_impl_wand_hint
                } else {
                    R.string.os_feature_editor_impl_erase_hint
                },
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        BrushMessage(state.messageKey)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_small),
                selected = !state.wand && state.brushRadius == BRUSH_SMALL,
                onClick = { brush(onAction, BRUSH_SMALL) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_medium),
                selected = !state.wand && state.brushRadius == BRUSH_MEDIUM,
                onClick = { brush(onAction, BRUSH_MEDIUM) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_brush_large),
                selected = !state.wand && state.brushRadius == BRUSH_LARGE,
                onClick = { brush(onAction, BRUSH_LARGE) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_wand),
                selected = state.wand,
                onClick = { onAction(ReviewAction.SetWand(true)) },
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

private fun brush(onAction: (ReviewAction) -> Unit, radius: Int) {
    onAction(ReviewAction.SetWand(false))
    onAction(ReviewAction.SetBrushRadius(radius))
}

/**
 * The blur brush's controls (FR-EDT-018): pixelate or blur, how strong, how big the brush is, take back the last stroke, clear
 * them, or leave. The mode and the strength belong to the whole blur on the page, so they apply to every stroke it holds.
 */
@Composable
private fun BlurToolbar(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_editor_impl_blur_hint),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        BrushMessage(state.messageKey)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_pixelate),
                selected = state.blurMode == BlurMode.PIXELATE,
                onClick = { onAction(ReviewAction.SetBlurMode(BlurMode.PIXELATE)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_soften),
                selected = state.blurMode == BlurMode.BLUR,
                onClick = { onAction(ReviewAction.SetBlurMode(BlurMode.BLUR)) },
            )
            Text(
                text = stringResource(R.string.os_feature_editor_impl_blur_strength),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelMedium,
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_light),
                selected = state.blurStrength == BLUR_LIGHT,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_LIGHT)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_medium),
                selected = state.blurStrength == BLUR_MEDIUM,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_MEDIUM)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_blur_strong),
                selected = state.blurStrength == BLUR_STRONG,
                onClick = { onAction(ReviewAction.SetBlurStrength(BLUR_STRONG)) },
            )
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
                enabled = state.blurStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.UndoBlurStroke) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_erase_clear),
                enabled = state.blurStrokes.isNotEmpty(),
                onClick = { onAction(ReviewAction.ClearBlurStrokes) },
            )
            OsChip(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = { onAction(ReviewAction.CancelBlur) },
            )
        }
    }
}

/** A brush that could not keep its strokes says so on its own toolbar: the page's bar is not shown while a brush is on. */
@Composable
private fun BrushMessage(key: String?) {
    if (key != null) {
        Text(
            text = stringResource(messageFor(key)),
            color = OsTheme.colors.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}

/**
 * The page as it will be saved, on the desk: fitted, never cropped by the box, with the paper's own shadow.
 *
 * ## The darkroom reveal (idea board 21)
 *
 * Choosing another filter develops the page: the new look is uncovered by a diagonal sweep with a faint band of light
 * at its edge, over the old one, like a print coming up in the tray. It waits for the new render to load, so the
 * sweep never uncovers an empty page, and it plays only for a change of filter: the sliders' live preview changes the
 * picture several times a second and simply keeps the last frame until the next one is ready.
 *
 * Under reduce motion the new look replaces the old one in place.
 */
@Composable
private fun ResultImage(path: String?, filterKey: String, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.os_feature_editor_impl_cd_result)
    val motion = OsTheme.motion.animationsEnabled
    val scope = rememberCoroutineScope()
    // The look before the filter changed, kept underneath while the new one is uncovered.
    var under by remember { mutableStateOf<String?>(null) }
    var lastLoaded by remember { mutableStateOf<String?>(null) }
    var armed by remember { mutableStateOf(false) }
    val sweep = remember { Animatable(1f) }
    val firstKey = remember { arrayOf(filterKey) }

    fun develop() {
        armed = false
        scope.launch {
            sweep.animateTo(1f, tween(REVEAL_MILLIS, easing = FastOutSlowInEasing))
            under = null
        }
    }

    LaunchedEffect(filterKey) {
        if (filterKey == firstKey[0] || !motion || lastLoaded == null) {
            firstKey[0] = filterKey
            return@LaunchedEffect
        }
        firstKey[0] = filterKey
        under = lastLoaded
        sweep.snapTo(0f)
        armed = true
        // A filter that renders to the very same file, or a render that never arrives, must not leave the new look hidden.
        delay(REVEAL_TIMEOUT_MILLIS)
        if (armed) develop()
    }

    Box(modifier.padding(horizontal = 28.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
        under?.let { old ->
            PageThumbnail(
                path = old,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                background = Color.Transparent,
            )
        }
        PageThumbnail(
            path = path,
            contentDescription = label,
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val t = sweep.value
                    if (under == null || t >= 1f) {
                        drawContent()
                        return@drawWithContent
                    }
                    // The developed area: everything left of a diagonal that crosses the page from left to right.
                    val top = size.width * (REVEAL_OVERSHOOT * t)
                    val bottom = top - size.width * (REVEAL_OVERSHOOT - 1f)
                    val developed = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(top, 0f)
                        lineTo(bottom, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    clipPath(developed) { this@drawWithContent.drawContent() }
                    if (t > 0f) {
                        val a = Offset(top, 0f)
                        val b = Offset(bottom, size.height)
                        drawLine(Color.White.copy(alpha = 0.10f), a, b, strokeWidth = 34.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.18f), a, b, strokeWidth = 14.dp.toPx())
                        drawLine(Color.White.copy(alpha = 0.55f), a, b, strokeWidth = 2.dp.toPx())
                    }
                },
            contentScale = ContentScale.Fit,
            background = Color.Transparent,
            keepPrevious = true,
            onLoaded = { loaded ->
                lastLoaded = loaded
                if (armed && loaded != under) develop()
            },
        )
    }
}

/**
 * The pages of the document as the board draws them: small sheets, the current one ringed in ink, and a dashed tile at the
 * end that adds pages. Tapping a sheet opens it.
 */
@Composable
private fun PageStrip(state: ReviewUiState, onAction: (ReviewAction) -> Unit, onAddPages: () -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        contentPadding = PaddingValues(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(state.pages, key = { _, page -> page.id.value }) { index, page ->
            val selected = index == state.currentIndex
            val label = stringResource(R.string.os_feature_editor_impl_cd_page_thumbnail, index + 1)
            Box(
                Modifier
                    .size(width = 38.dp, height = 50.dp)
                    .border(width = if (selected) 2.dp else 0.dp, color = OsTheme.colors.ink, shape = shape)
                    .padding(if (selected) 3.dp else 0.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .clickable(role = Role.Button) { onAction(ReviewAction.SelectPage(index)) }
                    .semantics { contentDescription = label },
            ) {
                // Fitted, so a page turned on its side shows its turn here rather than an upright crop of its middle.
                PageThumbnail(
                    path = page.thumbPath,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        item(key = "add") {
            val label = stringResource(R.string.os_feature_editor_impl_cd_add)
            Box(
                Modifier
                    .size(width = 38.dp, height = 50.dp)
                    .dashedBorder(OsTheme.colors.inkFaint, 4.dp)
                    .clickable(role = Role.Button, onClick = onAddPages)
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    OsIcons.Add,
                    contentDescription = null,
                    tint = OsTheme.colors.inkFaint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** A 1.5dp dashed outline, as the board's add tile. */
private fun Modifier.dashedBorder(color: Color, radius: Dp): Modifier =
    drawBehind {
        drawRoundRect(
            color = color,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
            ),
        )
    }

/**
 * The board's tool bar: Rotate, Crop and Retake as icon-over-label tools, More for everything the board does not draw,
 * and the one saffron thing on the screen — "Save 3 pages" — on the right.
 */
@Composable
private fun ReviewBar(
    state: ReviewUiState,
    moreOpen: Boolean,
    onToggleMore: () -> Unit,
    onAction: (ReviewAction) -> Unit,
    onRetake: (PageId) -> Unit,
    onSave: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(OsTheme.colors.outline))
        state.messageKey?.let { key ->
            Text(
                text = stringResource(messageFor(key)),
                color = OsTheme.colors.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The tools share what the Save button leaves: on a narrow screen or with large text they narrow, and the
            // button keeps its words on one line instead of breaking "Save page" letter by letter.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                ReviewTool(
                    modifier = Modifier.weight(1f),
                    icon = OsIcons.Rotate,
                    label = stringResource(R.string.os_feature_editor_impl_cd_rotate),
                    onClick = { onAction(ReviewAction.RotateClockwise) },
                )
                ReviewTool(
                    modifier = Modifier.weight(1f),
                    icon = OsIcons.Crop,
                    label = stringResource(R.string.os_feature_editor_impl_crop),
                    enabled = state.currentPage != null,
                    onClick = { onAction(ReviewAction.EnterCrop) },
                )
                ReviewTool(
                    modifier = Modifier.weight(1f),
                    icon = OsIcons.Camera,
                    label = stringResource(R.string.os_feature_editor_impl_cd_retake),
                    enabled = state.currentPage != null,
                    onClick = { state.currentPage?.let { onRetake(it.id) } },
                )
                ReviewTool(
                    modifier = Modifier.weight(1f),
                    icon = OsIcons.Settings,
                    label = stringResource(R.string.os_feature_editor_impl_more),
                    selected = moreOpen,
                    onClick = onToggleMore,
                )
            }
            Spacer(Modifier.width(8.dp))
            OsPrimaryButton(
                text = pluralStringResource(
                    R.plurals.os_feature_editor_impl_save_pages,
                    state.pageCount,
                    state.pageCount,
                ),
                enabled = state.hasPages,
                onClick = onSave,
            )
        }
    }
}

/** One tool in the bar: a 22dp line icon over an 11sp label. */
@Composable
private fun ReviewTool(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    val color = when {
        !enabled -> OsTheme.colors.inkFaint
        selected -> OsTheme.colors.ink
        else -> OsTheme.colors.inkMuted
    }
    var taps by remember { mutableIntStateOf(0) }
    Column(
        modifier
            .widthIn(max = 58.dp)
            .height(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) OsTheme.colors.field else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button) {
                taps++
                onClick()
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        OsIcon(
            icon,
            contentDescription = null,
            tint = color,
            active = selected,
            play = taps,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * What the board leaves out but a document still needs: the paper size, one look for every page, and moving or removing
 * the current page. The clean-up tools sit above it in the enhance panel while it is open.
 */
@Composable
private fun MorePanel(state: ReviewUiState, onAction: (ReviewAction) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_paper),
            selected = state.paperSheetOpen,
            onClick = { onAction(ReviewAction.ShowPaperSheet(!state.paperSheetOpen)) },
        )
        if (state.pageCount > 1) {
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_apply_to_all),
                onClick = { onAction(ReviewAction.ApplyLookToAll) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_cd_move_left),
                enabled = state.currentIndex > 0,
                onClick = { onAction(ReviewAction.MoveCurrent(-1)) },
            )
            OsChip(
                text = stringResource(R.string.os_feature_editor_impl_cd_move_right),
                enabled = state.currentIndex < state.pageCount - 1,
                onClick = { onAction(ReviewAction.MoveCurrent(1)) },
            )
        }
        OsChip(
            text = stringResource(R.string.os_feature_editor_impl_cd_delete),
            enabled = state.currentPage != null,
            onClick = { onAction(ReviewAction.DeleteCurrent) },
        )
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
                icon = OsIcons.Add,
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
    ERROR_BRUSH_FULL -> R.string.os_feature_editor_impl_error_brush_full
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

/** How long the darkroom sweep takes to cross the page. */
private const val REVEAL_MILLIS = 640

/** The longest the sweep waits for a new render before uncovering whatever is there. */
private const val REVEAL_TIMEOUT_MILLIS = 1600L

/** How far past the page the sweep's top runs, so its slanted edge clears the bottom corner too. */
private const val REVEAL_OVERSHOOT = 1.3f

/** The most of the screen's height the filters, sliders and More panel may take; they scroll inside it. */
private const val TOOLS_SHARE = 0.4f

/** How much of the accent a blur stroke's band covers the page with, so the picture under it still shows. */
private const val BLUR_SHADE_ALPHA = 0.45f
