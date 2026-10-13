// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.idphoto.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.idphoto.BackgroundReplacer
import app.openscanner.core.domain.idphoto.CropRect
import app.openscanner.core.domain.idphoto.IdPhotoGeometry
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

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
    OsScreen(
        title = stringResource(R.string.os_feature_idphoto_impl_title),
        subtitle = state.preset?.let { presetName(it) },
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_close),
                onClick = onDismiss,
            )
        },
    ) { contentModifier ->
        when {
            state.loading -> {
                Text(
                    text = stringResource(R.string.os_feature_idphoto_impl_opening),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = contentModifier.padding(20.dp),
                )
            }

            state.step == IdPhotoStep.RESULT && state.outcome != null -> {
                ResultStep(state, state.outcome, onAction, onShare, onSave, onOpenSaved, contentModifier)
            }

            else -> {
                FrameStep(state, onAction, contentModifier)
            }
        }
    }
}

@Composable
private fun FrameStep(state: IdPhotoUiState, onAction: (IdPhotoAction) -> Unit, modifier: Modifier) {
    val preset = state.preset
    val crop = state.crop
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in state.presets) {
                OsChip(
                    text = presetName(option),
                    selected = option.id == state.presetId,
                    onClick = { onAction(IdPhotoAction.SelectPreset(option.id)) },
                )
            }
        }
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
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
        if (preset != null && crop != null) {
            FrameEditor(
                path = state.sourcePath,
                sourceWidth = state.sourceWidth,
                sourceHeight = state.sourceHeight,
                crop = crop,
                preset = preset,
                onMove = { dx, dy -> onAction(IdPhotoAction.Move(dx, dy)) },
                onZoom = { factor -> onAction(IdPhotoAction.Zoom(factor)) },
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .heightIn(max = FRAME_MAX_HEIGHT)
                    .align(Alignment.CenterHorizontally),
            )
        }
        Text(
            text = stringResource(R.string.os_feature_idphoto_impl_guide_hint),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        NudgeRow(onAction)
        SectionLabel(R.string.os_feature_idphoto_impl_background)
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in BackgroundOption.entries) {
                OsChip(
                    text = stringResource(backgroundLabel(option)),
                    selected = option == state.background,
                    onClick = { onAction(IdPhotoAction.SetBackground(option)) },
                )
            }
        }
        SectionLabel(R.string.os_feature_idphoto_impl_sheet)
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in SheetOption.entries) {
                OsChip(
                    text = stringResource(sheetLabel(option)),
                    selected = option == state.sheet,
                    onClick = { onAction(IdPhotoAction.SetSheet(option)) },
                )
            }
        }
        OsPrimaryButton(
            text = stringResource(
                if (state.working) R.string.os_feature_idphoto_impl_making else R.string.os_feature_idphoto_impl_make,
            ),
            onClick = { onAction(IdPhotoAction.Make) },
            enabled = !state.working && crop != null,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        )
    }
}

@Composable
private fun SectionLabel(label: Int) {
    Text(
        text = stringResource(label),
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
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
            icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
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
            icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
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
    sourceWidth: Int,
    sourceHeight: Int,
    crop: CropRect,
    preset: IdPhotoPreset,
    onMove: (Float, Float) -> Unit,
    onZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val picture by produceState<ImageBitmap?>(initialValue = null, path) {
        value = path?.let { withContext(Dispatchers.IO) { decodeSampled(it) } }
    }
    val guide = IdPhotoGeometry.guide(preset)
    val latestCrop by rememberUpdatedState(crop)
    val description = stringResource(R.string.os_feature_idphoto_impl_cd_frame)
    val ground = Color(preset.backgroundRgb or OPAQUE)
    Canvas(
        modifier
            .fillMaxWidth()
            .aspectRatio(preset.aspect)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(ground)
            .semantics { contentDescription = description }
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
private fun ResultStep(
    state: IdPhotoUiState,
    outcome: IdPhotoOutcome,
    onAction: (IdPhotoAction) -> Unit,
    onShare: (String) -> Unit,
    onSave: () -> Unit,
    onOpenSaved: (DocumentId) -> Unit,
    modifier: Modifier,
) {
    val preset = state.preset
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
            PageThumbnail(
                path = outcome.photoPath,
                contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_photo),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(max = PREVIEW_MAX_HEIGHT)
                    .clip(RoundedCornerShape(OsTheme.shape.card)),
            )
            if (outcome.sheetPath != null) {
                PageThumbnail(
                    path = outcome.sheetPath,
                    contentDescription = stringResource(R.string.os_feature_idphoto_impl_cd_sheet),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(max = PREVIEW_MAX_HEIGHT)
                        .clip(RoundedCornerShape(OsTheme.shape.card)),
                )
            }
        }
        Text(
            text = stringResource(
                R.string.os_feature_idphoto_impl_result_size,
                outcome.widthPx,
                outcome.heightPx,
                outcome.kilobytes,
            ),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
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
            val copies =
                pluralStringResource(R.plurals.os_feature_idphoto_impl_result_copies, outcome.copies, outcome.copies)
            Note(copies, true)
        }
        Text(
            text = stringResource(R.string.os_feature_idphoto_impl_check_rules),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
        )
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_idphoto_impl_share_photo),
            onClick = { onShare(outcome.photoPath) },
            modifier = Modifier.fillMaxWidth(),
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

private fun millimetres(value: Float): String =
    if (value % 1f < ROUND_EPS || value % 1f > 1f - ROUND_EPS) value.toInt().toString() else "%.1f".format(value)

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
}

/**
 * The picture shrunk until its long side is about [MAX_EDGE], which is plenty for a screen, and **upright**: an untouched
 * camera page's picture is its original, whose turn is in its EXIF tag, and the frame is measured on the upright picture.
 */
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
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
private val FRAME_MAX_HEIGHT = 420.dp
private val PREVIEW_MAX_HEIGHT = 260.dp
private val BUTTON_ROW = 48.dp
