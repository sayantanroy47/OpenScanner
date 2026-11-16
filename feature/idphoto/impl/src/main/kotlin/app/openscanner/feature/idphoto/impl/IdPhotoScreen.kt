// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.osSkeleton
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.idphoto.BackgroundReplacer
import app.openscanner.core.domain.idphoto.CropRect
import app.openscanner.core.domain.idphoto.IdPhotoGeometry
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.share.SaveToPhone
import app.openscanner.engine.imaging.PixelImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The passport and ID photo maker (M1 1.20-02, FR-EDT-020).
 *
 * Two steps on one screen. **Frame** shows the picture through a window of the preset's shape with the guide of a head on it:
 * the person drags and pinches (or taps the arrows) until the head fills the oval, and chooses the background and the print
 * sheet. **Result** shows what was made, with its size in pixels and kilobytes, what could not be done, and the three things
 * to do with it: share the photograph, share the sheet, or save both to the library.
 */
@Composable
fun IdPhotoScreen(
    documentId: DocumentId,
    pageId: PageId,
    onDismiss: () -> Unit,
    onOpenSaved: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<IdPhotoViewModel>(
        key = "idphoto-${pageId.value}",
        extras = idPhotoExtras(documentId, pageId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val undoHost = LocalUndoHost.current

    val message = state.message
    val text = message?.let { stringResource(messageText(it)) }
    LaunchedEffect(message) {
        if (message != null && text != null) {
            undoHost?.show(text)
            viewModel.onAction(IdPhotoAction.MessageShown)
        }
    }
    val savedTitle =
        state.preset?.let { stringResource(R.string.os_feature_idphoto_impl_document_title, presetName(it)) }
            ?: stringResource(R.string.os_feature_idphoto_impl_title)

    IdPhotoContent(
        state = state,
        onAction = viewModel::onAction,
        onShare = { path -> shareJpeg(context, File(path)) },
        onSave = { viewModel.onAction(IdPhotoAction.SaveToLibrary(savedTitle)) },
        onDismiss = onDismiss,
        onOpenSaved = onOpenSaved,
        modifier = modifier,
    )
}

/** The screen as a function of its state, so that it can be drawn without a ViewModel. */
@Composable
internal fun IdPhotoContent(
    state: IdPhotoUiState,
    onAction: (IdPhotoAction) -> Unit,
    onShare: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSaved: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val outcome = state.outcome
    if (state.step == IdPhotoStep.RESULT && outcome != null) {
        ResultWorkbench(
            state = state,
            outcome = outcome,
            onAction = onAction,
            onShare = onShare,
            onSave = onSave,
            onOpenSaved = onOpenSaved,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    } else {
        FrameWorkbench(state = state, onAction = onAction, onDismiss = onDismiss, modifier = modifier)
    }
}

/** The three everyday decisions of the frame step, each a row that opens its own sheet. */
private enum class FrameChoice { SIZE, BACKGROUND, SHEET }

/**
 * The frame step as a workbench (R.14): the picture on the desk, cut to the preset's window with the head guide on it, the nudge
 * buttons under the page, and the photo size, the background and the print sheet as three rows. Make photo is the one primary
 * action. While the maker runs the primary says so and no progress is invented, because the maker reports none.
 */
@Composable
private fun FrameWorkbench(
    state: IdPhotoUiState,
    onAction: (IdPhotoAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
) {
    val preset = state.preset
    val crop = state.crop
    var choosing by rememberSaveable { mutableStateOf<FrameChoice?>(null) }
    OsWorkbench(
        title = stringResource(R.string.os_feature_idphoto_impl_title),
        onBack = onDismiss,
        meta = preset?.let { presetName(it) },
        modifier = modifier,
        primaryLabel = stringResource(
            if (state.working) R.string.os_feature_idphoto_impl_making else R.string.os_feature_idphoto_impl_make,
        ),
        onPrimary = { onAction(IdPhotoAction.Make) },
        primaryEnabled = !state.working && crop != null,
        sheetHeading = preset?.let { sizeText(it) },
        page = { FramePage(state = state, onAction = onAction) },
        pageAspect = preset?.aspect ?: A4_ASPECT,
        pageDescription = stringResource(R.string.os_feature_idphoto_impl_cd_frame),
        belowPage = { NudgeRow(onAction = onAction) },
        options = { FrameOptions(state = state, onOpen = { choosing = it }) },
    )
    choosing?.let { choice ->
        FrameChoiceSheet(choice = choice, state = state, onAction = onAction, onDone = { choosing = null })
    }
}

/**
 * The window onto the picture, or the paper while the picture is still being opened. A picture that could not be opened leaves
 * the paper plain: a shimmer there would say it is still coming.
 */
@Composable
private fun BoxScope.FramePage(state: IdPhotoUiState, onAction: (IdPhotoAction) -> Unit) {
    val preset = state.preset
    val crop = state.crop
    if (preset != null && crop != null) {
        // The chosen background is drawn over the picture, so the frame is the photo Make will give (R11b-007). The white or colour
        // preview is only for the background and preset it was made for; Keep shows the picture as it is.
        val preview = state.framePreview?.takeIf {
            state.background != BackgroundOption.KEEP && it.background == state.background && it.presetId == state.presetId
        }
        FrameEditor(
            path = state.sourcePath,
            pixels = preview?.image,
            sourceWidth = state.sourceWidth,
            sourceHeight = state.sourceHeight,
            crop = crop,
            preset = preset,
            onMove = { dx, dy -> onAction(IdPhotoAction.Move(dx, dy)) },
            onZoom = { factor -> onAction(IdPhotoAction.Zoom(factor)) },
            modifier = Modifier.align(Alignment.Center),
        )
    } else if (state.loading) {
        Box(Modifier.matchParentSize().osSkeleton())
    }
}

/** The frame step's glass sheet: the guide's words, the preset's rule, and the three rows. Loading says so in place of them. */
@Composable
private fun ColumnScope.FrameOptions(state: IdPhotoUiState, onOpen: (FrameChoice) -> Unit) {
    val preset = state.preset
    if (state.loading) {
        Text(
            text = stringResource(R.string.os_feature_idphoto_impl_opening),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    if (state.sourceWidth <= 0 || state.sourceHeight <= 0) {
        // The picture could not be opened: the passing message has gone, so the sheet keeps saying it, in place of a guide
        // to a picture that is not there.
        Text(
            text = stringResource(R.string.os_feature_idphoto_impl_could_not_read),
            color = OsTheme.colors.warning,
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    Text(
        text = stringResource(R.string.os_feature_idphoto_impl_guide_hint),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodySmall,
    )
    if (preset != null) {
        Text(
            text = stringResource(
                R.string.os_feature_idphoto_impl_preset_rule,
                sizeText(preset),
                preset.headMinPercent,
                preset.headMaxPercent,
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    ChoiceRow(
        label = stringResource(R.string.os_feature_idphoto_impl_size_label),
        value = preset?.let { presetName(it) }.orEmpty(),
        onClick = { onOpen(FrameChoice.SIZE) },
    )
    ChoiceRow(
        label = stringResource(R.string.os_feature_idphoto_impl_background),
        value = stringResource(backgroundLabel(state.background)),
        onClick = { onOpen(FrameChoice.BACKGROUND) },
    )
    ChoiceRow(
        label = stringResource(R.string.os_feature_idphoto_impl_sheet),
        value = stringResource(sheetLabel(state.sheet)),
        onClick = { onOpen(FrameChoice.SHEET) },
    )
}

/** One of the frame step's rows: its name, what is chosen, and a chevron that says it opens. */
@Composable
private fun ChoiceRow(label: String, value: String, onClick: () -> Unit) {
    OsListRow(
        title = label,
        subtitle = value,
        onClick = onClick,
        trailing = { OsIcon(icon = OsIcons.ChevronDown, contentDescription = null, tint = OsTheme.colors.inkMuted) },
    )
}

/** The sheet a row opens, with the choice it offers. Picking one applies it and closes the sheet. */
@Composable
private fun FrameChoiceSheet(
    choice: FrameChoice,
    state: IdPhotoUiState,
    onAction: (IdPhotoAction) -> Unit,
    onDone: () -> Unit,
) {
    when (choice) {
        FrameChoice.SIZE -> ChoiceSheet(
            title = stringResource(R.string.os_feature_idphoto_impl_size_label),
            options = state.presets,
            selected = state.preset,
            label = { presetName(it) },
            onPick = { onAction(IdPhotoAction.SelectPreset(it.id)) },
            onDone = onDone,
        )

        FrameChoice.BACKGROUND -> ChoiceSheet(
            title = stringResource(R.string.os_feature_idphoto_impl_background),
            options = BackgroundOption.entries,
            selected = state.background,
            label = { stringResource(backgroundLabel(it)) },
            onPick = { onAction(IdPhotoAction.SetBackground(it)) },
            onDone = onDone,
        )

        FrameChoice.SHEET -> ChoiceSheet(
            title = stringResource(R.string.os_feature_idphoto_impl_sheet),
            options = SheetOption.entries,
            selected = state.sheet,
            label = { stringResource(sheetLabel(it)) },
            onPick = { onAction(IdPhotoAction.SetSheet(it)) },
            onDone = onDone,
        )
    }
}

/** A sheet of one choice: the options in order, the one chosen marked with a check. */
@Composable
private fun <T> ChoiceSheet(
    title: String,
    options: List<T>,
    selected: T?,
    label: @Composable (T) -> String,
    onPick: (T) -> Unit,
    onDone: () -> Unit,
) {
    OsBottomSheet(onDismiss = onDone, title = title) {
        options.forEach { option ->
            val chosen = option == selected
            OsListRow(
                title = label(option),
                // The check mark is drawn without words, so the row itself tells a screen reader that it is the one chosen.
                modifier = Modifier.semantics { this.selected = chosen },
                onClick = {
                    onPick(option)
                    onDone()
                },
                trailing = if (chosen) {
                    { OsIcon(icon = OsIcons.Check, contentDescription = null, tint = OsTheme.colors.accent) }
                } else {
                    null
                },
            )
        }
    }
}

/**
 * The result as a workbench (R.14): the made photo on the desk, its size and kilobytes as the sheet's heading, the notes about the
 * rules and the background, the sharing and saving choices, and Share the photo as the one primary action.
 */
@Composable
private fun ResultWorkbench(
    state: IdPhotoUiState,
    outcome: IdPhotoOutcome,
    onAction: (IdPhotoAction) -> Unit,
    onShare: (String) -> Unit,
    onSave: () -> Unit,
    onOpenSaved: (DocumentId) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
) {
    val preset = state.preset
    val pageAspect = if (outcome.widthPx > 0 && outcome.heightPx > 0) {
        outcome.widthPx.toFloat() / outcome.heightPx.toFloat()
    } else {
        A4_ASPECT
    }
    OsWorkbench(
        title = stringResource(R.string.os_feature_idphoto_impl_title),
        onBack = onDismiss,
        meta = preset?.let { presetName(it) },
        modifier = modifier,
        primaryLabel = stringResource(R.string.os_feature_idphoto_impl_share_photo),
        onPrimary = { onShare(outcome.photoPath) },
        sheetHeading = stringResource(
            R.string.os_feature_idphoto_impl_result_size,
            outcome.widthPx,
            outcome.heightPx,
            outcome.kilobytes,
        ),
        page = {
            PageThumbnail(
                path = outcome.photoPath,
                // The page around it carries the description; saying it here as well read it twice.
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.matchParentSize(),
            )
        },
        pageAspect = pageAspect,
        pageDescription = stringResource(R.string.os_feature_idphoto_impl_cd_photo),
        options = {
            ResultOptions(
                state = state,
                outcome = outcome,
                onAction = onAction,
                onShare = onShare,
                onSave = onSave,
                onOpenSaved = onOpenSaved,
            )
        },
    )
}

/** What the made photo says about the rules, the background and the sheet, then the other things to do with it. */
@Composable
private fun ColumnScope.ResultOptions(
    state: IdPhotoUiState,
    outcome: IdPhotoOutcome,
    onAction: (IdPhotoAction) -> Unit,
    onShare: (String) -> Unit,
    onSave: () -> Unit,
    onOpenSaved: (DocumentId) -> Unit,
) {
    val preset = state.preset
    if (preset != null && preset.maxKb > 0) {
        val line = if (outcome.fits) {
            stringResource(R.string.os_feature_idphoto_impl_result_fits, preset.maxKb)
        } else {
            stringResource(R.string.os_feature_idphoto_impl_result_too_big, outcome.kilobytes, preset.maxKb)
        }
        Note(line, good = outcome.fits)
    }
    if (outcome.belowMinimum && preset != null) {
        Note(stringResource(R.string.os_feature_idphoto_impl_result_too_small, preset.minKb), good = false)
    }
    when {
        outcome.backgroundReplaced -> {
            Note(stringResource(R.string.os_feature_idphoto_impl_background_replaced), true)
        }

        outcome.backgroundFailure == BackgroundReplacer.Failure.NO_PLAIN_BACKGROUND -> {
            Note(stringResource(R.string.os_feature_idphoto_impl_background_busy), false)
        }

        outcome.backgroundFailure == BackgroundReplacer.Failure.NO_SUBJECT -> {
            Note(stringResource(R.string.os_feature_idphoto_impl_background_no_subject), false)
        }
    }
    if (outcome.sheetPath != null) {
        val copies = pluralStringResource(R.plurals.os_feature_idphoto_impl_result_copies, outcome.copies, outcome.copies)
        Note(copies, true)
    }
    Text(
        text = stringResource(R.string.os_feature_idphoto_impl_check_rules),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodySmall,
    )
    if (outcome.sheetPath != null) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_idphoto_impl_share_sheet),
            onClick = { onShare(outcome.sheetPath) },
            modifier = Modifier.fillMaxWidth(),
        )
        // The sheet as a PDF of its true size, to the system's print dialog: copies print at the millimetres the rules give.
        val sheet = state.sheet.sheet
        if (sheet != null) {
            val context = LocalContext.current
            val name = stringResource(R.string.os_feature_idphoto_impl_print_name)
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_idphoto_impl_print_sheet),
                onClick = { SheetPrint.print(context, File(outcome.sheetPath), sheet, name) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    val saved = state.savedDocument
    if (saved == null) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_idphoto_impl_save),
            onClick = onSave,
            enabled = !state.working,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_idphoto_impl_open_saved),
            onClick = { onOpenSaved(saved) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    OsTextButton(
        text = stringResource(R.string.os_feature_idphoto_impl_back_to_frame),
        onClick = { onAction(IdPhotoAction.BackToFrame) },
        modifier = Modifier
            .align(Alignment.CenterHorizontally)
            .height(BUTTON_ROW),
    )
}

/** The same moves as the gestures, as buttons: moving the frame a little each way, and a bigger or smaller head. */
@Composable
private fun NudgeRow(onAction: (IdPhotoAction) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsIconButton(
            icon = OsIcons.NudgeLeft,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_left),
            onClick = { onAction(IdPhotoAction.Move(-NUDGE, 0f)) },
        )
        OsIconButton(
            icon = OsIcons.ChevronUp,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_up),
            onClick = { onAction(IdPhotoAction.Move(0f, -NUDGE)) },
        )
        OsIconButton(
            icon = OsIcons.ChevronDown,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_down),
            onClick = { onAction(IdPhotoAction.Move(0f, NUDGE)) },
        )
        OsIconButton(
            icon = OsIcons.NudgeRight,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_right),
            onClick = { onAction(IdPhotoAction.Move(NUDGE, 0f)) },
        )
        OsIconButton(
            icon = IdPhotoIcons.Minus,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_smaller_head),
            onClick = { onAction(IdPhotoAction.Zoom(1f / ZOOM_STEP)) },
        )
        OsIconButton(
            icon = OsIcons.Add,
            contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_bigger_head),
            onClick = { onAction(IdPhotoAction.Zoom(ZOOM_STEP)) },
        )
    }
}

/**
 * The window onto the picture: what is inside it is exactly what the photograph will be, and the oval is where the head has to
 * go. Dragging moves the picture under the window, pinching makes the head bigger or smaller.
 */
@Composable
private fun FrameEditor(
    path: String?,
    pixels: PixelImage?,
    sourceWidth: Int,
    sourceHeight: Int,
    crop: CropRect,
    preset: IdPhotoPreset,
    onMove: (Float, Float) -> Unit,
    onZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val picture by produceState<ImageBitmap?>(initialValue = null, path, pixels) {
        value = if (pixels != null) {
            withContext(Dispatchers.Default) { pixelsToBitmap(pixels) }
        } else {
            path?.let { withContext(Dispatchers.IO) { decodeSampled(it) } }
        }
    }
    val guide = IdPhotoGeometry.guide(preset)
    val latestCrop by rememberUpdatedState(crop)
    val ground = Color(preset.backgroundRgb or OPAQUE)
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(preset.aspect)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(ground)
            // No description of its own: the workbench's page around it already says what it is and how to move it, and a
            // second one made TalkBack read the same sentence twice.
            .pointerInput(sourceWidth, sourceHeight) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val view = size
                    if (view.width > 0 && sourceWidth > 0) {
                        // Dragging the picture right moves the window left over it: the opposite way, in shares of the picture.
                        val dx = -pan.x / view.width * latestCrop.width / sourceWidth
                        val dy = -pan.y / view.height * latestCrop.height / sourceHeight
                        if (dx != 0f || dy != 0f) onMove(dx, dy)
                        if (zoom != 1f) onZoom(zoom)
                    }
                }
            },
    ) {
        drawFrame(picture, sourceWidth, sourceHeight, crop)
        drawGuide(guide)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFrame(
    picture: ImageBitmap?,
    sourceWidth: Int,
    sourceHeight: Int,
    crop: CropRect,
) {
    val bitmap = picture ?: return
    if (sourceWidth <= 0 || sourceHeight <= 0) return
    // The part of the window that lies over the picture; the rest stays the preset's colour.
    val left = max(crop.left, 0f)
    val top = max(crop.top, 0f)
    val right = min(crop.right, sourceWidth.toFloat())
    val bottom = min(crop.bottom, sourceHeight.toFloat())
    if (right <= left || bottom <= top) return
    val scale = bitmap.width.toFloat() / sourceWidth
    val dstScaleX = size.width / crop.width
    val dstScaleY = size.height / crop.height
    drawImage(
        image = bitmap,
        srcOffset = IntOffset((left * scale).toInt(), (top * scale).toInt()),
        srcSize = IntSize(
            max(1, ((right - left) * scale).toInt()),
            max(1, ((bottom - top) * scale).toInt()),
        ),
        dstOffset = IntOffset(((left - crop.left) * dstScaleX).toInt(), ((top - crop.top) * dstScaleY).toInt()),
        dstSize = IntSize(
            max(1, ((right - left) * dstScaleX).toInt()),
            max(1, ((bottom - top) * dstScaleY).toInt()),
        ),
    )
}

/** The head's oval between the crown and chin lines, and the line the eyes go on, drawn twice so it shows on light and dark. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGuide(guide: IdPhotoGeometry.Guide) {
    val top = guide.crown * size.height
    val bottom = guide.chin * size.height
    val headHeight = bottom - top
    val headWidth = headHeight * HEAD_WIDTH_IN_HEIGHT
    val oval = Offset((size.width - headWidth) / 2f, top)
    val dash = PathEffect.dashPathEffect(floatArrayOf(DASH, DASH), 0f)
    val eye = guide.eyeLine * size.height
    for ((colour, width) in listOf(Color.Black.copy(alpha = SHADOW_ALPHA) to SHADOW_WIDTH, Color.White to LINE_WIDTH)) {
        drawOval(colour, oval, Size(headWidth, headHeight), style = Stroke(width = width))
        drawLine(colour, Offset(0f, eye), Offset(size.width, eye), strokeWidth = width, pathEffect = dash)
        drawLine(colour, Offset(0f, top), Offset(size.width * TICK, top), strokeWidth = width)
        drawLine(colour, Offset(size.width * (1f - TICK), top), Offset(size.width, top), strokeWidth = width)
        drawLine(colour, Offset(0f, bottom), Offset(size.width * TICK, bottom), strokeWidth = width)
        drawLine(colour, Offset(size.width * (1f - TICK), bottom), Offset(size.width, bottom), strokeWidth = width)
    }
}

@Composable
private fun Note(text: String, good: Boolean) {
    Text(
        text = text,
        color = if (good) OsTheme.colors.inkMuted else OsTheme.colors.warning,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun presetName(preset: IdPhotoPreset): String {
    val kind = stringResource(
        when (preset.kind) {
            IdPhotoPreset.KIND_PASSPORT -> R.string.os_feature_idphoto_impl_kind_passport
            IdPhotoPreset.KIND_VISA -> R.string.os_feature_idphoto_impl_kind_visa
            IdPhotoPreset.KIND_ID -> R.string.os_feature_idphoto_impl_kind_id
            else -> R.string.os_feature_idphoto_impl_kind_generic
        },
    )
    // The country is named by the platform in the person's language, so there is nothing to translate here.
    val language = LocalLocale.current.platformLocale
    // A region the builder will not take (not two letters or three digits) is shown by its code, as a name it has none.
    val country = preset.country.takeIf { it.isNotBlank() }
        ?.let { code ->
            runCatching {
                Locale.Builder().setRegion(code).build().getDisplayCountry(language)
            }.getOrDefault(code)
        }
    return if (country != null) {
        stringResource(R.string.os_feature_idphoto_impl_preset_name, country, kind)
    } else {
        stringResource(R.string.os_feature_idphoto_impl_preset_name_generic, kind, sizeText(preset))
    }
}

@Composable
private fun sizeText(preset: IdPhotoPreset): String = stringResource(
    R.string.os_feature_idphoto_impl_size_mm,
    millimetres(preset.widthMm),
    millimetres(preset.heightMm),
)

/**
 * A size in millimetres as the guide shows it: a whole number when the size is within [ROUND_EPS] of one (34.97 is 35, not 34, since
 * `toInt` cuts the fraction off), otherwise one decimal.
 */
internal fun millimetres(value: Float): String {
    val whole = value.roundToInt()
    return if (abs(value - whole) < ROUND_EPS) whole.toString() else "%.1f".format(value)
}

private fun backgroundLabel(option: BackgroundOption): Int = when (option) {
    BackgroundOption.PRESET -> R.string.os_feature_idphoto_impl_background_preset
    BackgroundOption.WHITE -> R.string.os_feature_idphoto_impl_background_white
    BackgroundOption.LIGHT_GREY -> R.string.os_feature_idphoto_impl_background_grey
    BackgroundOption.LIGHT_BLUE -> R.string.os_feature_idphoto_impl_background_blue
    BackgroundOption.KEEP -> R.string.os_feature_idphoto_impl_background_keep
}

private fun sheetLabel(option: SheetOption): Int = when (option) {
    SheetOption.NONE -> R.string.os_feature_idphoto_impl_sheet_none
    SheetOption.FOUR_BY_SIX -> R.string.os_feature_idphoto_impl_sheet_4x6
    SheetOption.FIVE_BY_SEVEN -> R.string.os_feature_idphoto_impl_sheet_5x7
    SheetOption.A4 -> R.string.os_feature_idphoto_impl_sheet_a4
    SheetOption.LETTER -> R.string.os_feature_idphoto_impl_sheet_letter
}

private fun messageText(message: IdPhotoMessage): Int = when (message) {
    IdPhotoMessage.COULD_NOT_READ -> R.string.os_feature_idphoto_impl_could_not_read
    IdPhotoMessage.COULD_NOT_MAKE -> R.string.os_feature_idphoto_impl_could_not_make
    IdPhotoMessage.SAVED -> R.string.os_feature_idphoto_impl_saved
    IdPhotoMessage.COULD_NOT_SAVE -> R.string.os_feature_idphoto_impl_could_not_save
    IdPhotoMessage.NO_FACE -> R.string.os_feature_idphoto_impl_no_face
    IdPhotoMessage.SEVERAL_FACES -> R.string.os_feature_idphoto_impl_several_faces
    IdPhotoMessage.FACES_UNAVAILABLE -> R.string.os_feature_idphoto_impl_faces_unavailable
}

/*
 * The picture shrunk until its long side is about [MAX_EDGE], which is plenty for a screen, and **upright**: an untouched
 * camera page's picture is its original, whose turn is in its EXIF tag, and the frame is measured on the upright picture.
 */

/** The pixels of a picture as a bitmap the frame can draw (R11b-007). */
private fun pixelsToBitmap(image: PixelImage): ImageBitmap {
    val argb = IntArray(image.width * image.height)
    for (y in 0 until image.height) {
        for (x in 0 until image.width) {
            argb[y * image.width + x] = OPAQUE or (image.red(x, y) shl 16) or (image.green(x, y) shl 8) or image.blue(x, y)
        }
    }
    return Bitmap.createBitmap(argb, image.width, image.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private fun decodeSampled(path: String): ImageBitmap? =
    app.openscanner.core.common.UprightBitmap.decodeFile(path, maxEdge = MAX_EDGE)?.asImageBitmap()

/** Hands a JPEG to another app through the app's file provider, with a temporary read grant and no other access. */
private fun shareJpeg(context: Context, file: File) {
    runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = SaveToPhone.withAction(Intent.createChooser(send, null), context, uri, "image/jpeg", file.name)
        context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun idPhotoExtras(documentId: DocumentId, pageId: PageId): CreationExtras = MutableCreationExtras().apply {
    set(IdPhotoViewModel.DOCUMENT_ID, documentId)
    set(IdPhotoViewModel.PAGE_ID, pageId)
}

private const val NUDGE = 0.01f
private const val ZOOM_STEP = 1.08f
private const val MAX_EDGE = 2048
private const val OPAQUE = 0xFF000000.toInt()
private const val HEAD_WIDTH_IN_HEIGHT = 0.72f
private const val DASH = 12f
private const val SHADOW_ALPHA = 0.55f
private const val SHADOW_WIDTH = 6f
private const val LINE_WIDTH = 2.5f
private const val TICK = 0.08f
private const val ROUND_EPS = 0.05f
private val BUTTON_ROW = 48.dp
