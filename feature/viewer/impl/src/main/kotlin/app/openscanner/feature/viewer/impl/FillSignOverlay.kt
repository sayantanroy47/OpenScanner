// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.component.osDatePickerColors
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.CombCells
import app.openscanner.engine.pdf.forms.FieldNavigation
import app.openscanner.engine.pdf.forms.FormDates
import app.openscanner.engine.pdf.forms.ProfileField
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.signature.SignatureKind
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import app.openscanner.feature.viewer.impl.R as ViewerR

private val FILL_BAR_SHAPE = RoundedCornerShape(28.dp)
private val FILL_BAR_INSET = 12.dp
private val FILL_SHEET_SHAPE = RoundedCornerShape(24.dp)

/**
 * The layer Fill & Sign draws on and takes taps from (M4 4.1). Each field of the form is outlined on its page, the focused one in the
 * accent colour. A tap goes to the session in page points, and the session decides whether it focuses a field or places a mark.
 *
 * A press held past the long-press time brings up the loupe (FR-FRM-002): it follows the finger, and where the finger lifts is where
 * the tap is taken, so a mark goes exactly where the loupe showed. A press that moves before the long press is a pan, and is left to the
 * pages under the layer, as it is when Fill & Sign is off.
 */
@Composable
internal fun FillSignOverlay(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latest by rememberUpdatedState(state)
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_fill_area)
    val outline = OsTheme.colors.inkMuted.copy(alpha = OUTLINE_ALPHA)
    val accent = OsTheme.colors.accent
    Box(modifier = modifier) {
        Canvas(
            modifier = Modifier.fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(Unit) {
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    val slopPx = viewConfiguration.touchSlop
                    val diameterPx = LOUPE_SIZE.roundToPx()
                    val renderStepPx = LOUPE_RENDER_STEP.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Released before the long-press time and without moving: a tap. Moved first: a pan, which the pages take.
                        var moved = false
                        val release = withTimeoutOrNull(longPressMs) {
                            var up: PointerInputChange? = null
                            while (up == null) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    up = change
                                } else if ((change.position - down.position).getDistance() > slopPx) {
                                    moved = true
                                    break
                                }
                            }
                            up
                        }
                        if (release != null && !moved) {
                            fillPageHit(latest, release.position.x, release.position.y)?.let { (page, point) ->
                                onAction(PdfViewerAction.FillSign(FillSignAction.TapPage(page, point.x, point.y)))
                            }
                            release.consume()
                            return@awaitEachGesture
                        }
                        if (moved) {
                            awaitRelease(down.id)
                            return@awaitEachGesture
                        }
                        // Held past the long-press time: the loupe comes up and follows the finger until it lifts. Where it lifts is
                        // where the tap is taken.
                        val throttle = LoupeThrottle(thresholdPx = renderStepPx)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null || change.isConsumed) {
                                // The press is gone, or something else took it: the loupe goes on every such exit, and nothing
                                // is placed.
                                onAction(PdfViewerAction.LoupeEnd)
                                break
                            }
                            change.consume()
                            if (!change.pressed) {
                                fillPageHit(latest, change.position.x, change.position.y)?.let { (page, point) ->
                                    onAction(PdfViewerAction.FillSign(FillSignAction.TapPage(page, point.x, point.y)))
                                }
                                onAction(PdfViewerAction.LoupeEnd)
                                break
                            }
                            val screen = change.position
                            val hit = fillPageHit(latest, screen.x, screen.y) ?: continue
                            val scale = latest.layout?.pixelsPerPoint ?: continue
                            onAction(
                                PdfViewerAction.Loupe(
                                    LoupeRequest(
                                        page = hit.first,
                                        pageX = hit.second.x,
                                        pageY = hit.second.y,
                                        screenX = screen.x,
                                        screenY = screen.y,
                                        pixelsPerPoint = scale,
                                        diameterPx = diameterPx,
                                        render = throttle.shouldRender(screen.x, screen.y),
                                    ),
                                ),
                            )
                        }
                    }
                },
        ) {
            val layout = state.layout ?: return@Canvas
            val scale = layout.pixelsPerPoint
            val focusedId = state.fill.focusedId
            val focusedWidth = FOCUS_STROKE.toPx()
            val outlineWidth = OUTLINE_STROKE.toPx()
            val waitingDashPx = WAITING_DASH.toPx()
            // The visible page frames are worked out once for this draw, and each field finds its page's frame among them: a
            // form can have hundreds of fields, and each one would otherwise work them out again.
            val scroll = state.scroll
            val frames = layout.framesIn(scroll.x, scroll.y, scroll.x + state.viewportWidth, scroll.y + state.viewportHeight)
                .associateBy { it.page }
            for (field in state.fill.fields) {
                val frame = frames[field.page] ?: continue
                val focused = field.id == focusedId
                drawRect(
                    color = if (focused) accent else outline,
                    topLeft = fieldOutlineTopLeft(
                        rect = field.rect,
                        crop = state.cropOf(field.page),
                        scale = scale,
                        frameLeft = frame.left,
                        frameTop = frame.top,
                        scrollX = scroll.x,
                        scrollY = scroll.y,
                    ),
                    size = Size(field.rect.width * scale, field.rect.height * scale),
                    style = Stroke(width = if (focused) focusedWidth else outlineWidth),
                )
            }
            // The mark and the pictures waiting to be written are drawn where they will go, dashed, so the place is seen before anything is
            // written. Before this they were only in the panel, and a tap put a signature on the page that could not be seen (A7b-006).
            val waitingWidth = focusedWidth
            val dash = PathEffect.dashPathEffect(floatArrayOf(waitingDashPx, waitingDashPx))
            state.fill.pendingText?.let { pending ->
                val frame = frames[pending.page]
                if (frame != null) {
                    drawWaitingBox(pending.rect, state.cropOf(pending.page), scale, frame, scroll.x, scroll.y, accent, waitingWidth, dash)
                }
            }
            for (picture in state.fill.pendingPictures) {
                val frame = frames[picture.page] ?: continue
                val size = state.sizes[picture.page] ?: continue
                val box = pendingPictureBox(picture, size.width, size.height)
                drawWaitingBox(box, state.cropOf(picture.page), scale, frame, scroll.x, scroll.y, accent, waitingWidth, dash)
            }
        }
        // Each field is also a node a screen reader can reach, with a double tap to fill it (A7c-024). They take no touch: the layer's own
        // gestures still place marks and pan.
        val nodeLayout = state.layout
        if (nodeLayout != null) {
            val scroll = state.scroll
            val frames = nodeLayout.framesIn(scroll.x, scroll.y, scroll.x + state.viewportWidth, scroll.y + state.viewportHeight)
                .associateBy { it.page }
            for (field in state.fill.fields) {
                val frame = frames[field.page] ?: continue
                FillFieldNode(state = state, field = field, frameLeft = frame.left, frameTop = frame.top, onAction = onAction)
            }
        }
    }
}

/** One field of the form as a screen-reader node over its outline: its name, and a double tap focuses it (A7c-024). */
@Composable
private fun FillFieldNode(
    state: PdfViewerState,
    field: PdfFormField,
    frameLeft: Float,
    frameTop: Float,
    onAction: (PdfViewerAction) -> Unit,
) {
    val scale = state.layout?.pixelsPerPoint ?: return
    val scroll = state.scroll
    val topLeft = fieldOutlineTopLeft(
        rect = field.rect,
        crop = state.cropOf(field.page),
        scale = scale,
        frameLeft = frameLeft,
        frameTop = frameTop,
        scrollX = scroll.x,
        scrollY = scroll.y,
    )
    val density = LocalDensity.current
    val label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_field_node, field.tooltip.ifBlank { field.name })
    val focus = stringResource(ViewerR.string.os_feature_viewer_impl_fill_field_focus)
    Box(
        modifier = Modifier
            .offset { IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()) }
            .size(with(density) { DpSize((field.rect.width * scale).toDp(), (field.rect.height * scale).toDp()) })
            .semantics {
                contentDescription = label
                onClick(label = focus) {
                    onAction(PdfViewerAction.FillSign(FillSignAction.Focus(field.id)))
                    true
                }
            },
    )
}

/**
 * The bottom panel of Fill & Sign (M4 4.1): the tools, what the focused field or the tool in use needs, the message of the last action,
 * and the commands for the whole document.
 *
 * R.14d2: one primary action at the foot (Save), Undo beside it, and the rarer commands for the whole document (My profile, Apply to
 * pages, Reset form, Flatten) in one menu. The way out is the header's back arrow, so the panel has no Close of its own.
 */
@Composable
internal fun FillSignPanel(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val ui = state.fill
    val send: (FillSignAction) -> Unit = { action -> onAction(PdfViewerAction.FillSign(action)) }
    // Reset and flatten change the whole form, so they are asked for first, as Annotate asks before removing or flattening
    // its marks.
    var confirming by remember { mutableStateOf<FillConfirm?>(null) }
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth().padding(FILL_BAR_INSET),
        shape = FILL_BAR_SHAPE,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (tool in FillTool.entries) {
                    OsChip(
                        text = stringResource(fillToolLabel(tool)),
                        selected = ui.tool == tool,
                        onClick = { send(FillSignAction.SelectTool(tool)) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }
            FillBody(ui = ui, send = send)
            ui.message?.let { message ->
                Text(
                    text = stringResource(fillMessageLabel(message)),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                )
            }
            confirming?.let { pending ->
                FillConfirmRow(
                    confirm = pending,
                    onConfirm = {
                        send(if (pending == FillConfirm.RESET) FillSignAction.ResetForm else FillSignAction.Flatten)
                        confirming = null
                    },
                    onCancel = { confirming = null },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsIconButton(
                    icon = OsIcons.Undo,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_fill_undo),
                    enabled = ui.undoable,
                    onClick = { send(FillSignAction.Undo) },
                )
                OsMenuButton(contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_fill_more)) {
                    OsMenuItem(
                        label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_profile),
                        onClick = { send(FillSignAction.ShowProfile(true)) },
                    )
                    OsMenuItem(
                        label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply),
                        onClick = { send(FillSignAction.ShowApply(true)) },
                    )
                    if (ui.fields.isNotEmpty()) {
                        OsMenuItem(
                            label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_reset),
                            onClick = { confirming = FillConfirm.RESET },
                        )
                    }
                    OsMenuItem(
                        label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_flatten),
                        onClick = { confirming = FillConfirm.FLATTEN },
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                OsPrimaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_save),
                    onClick = { send(FillSignAction.Save) },
                )
            }
        }
    }
}

/** The question asked before a command that changes the whole form. */
@Composable
private fun FillConfirmRow(confirm: FillConfirm, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val message = stringResource(
        when (confirm) {
            FillConfirm.RESET -> ViewerR.string.os_feature_viewer_impl_fill_reset_confirm
            FillConfirm.FLATTEN -> ViewerR.string.os_feature_viewer_impl_fill_flatten_confirm
        },
    )
    val action = stringResource(
        when (confirm) {
            FillConfirm.RESET -> ViewerR.string.os_feature_viewer_impl_fill_reset_yes
            FillConfirm.FLATTEN -> ViewerR.string.os_feature_viewer_impl_fill_flatten_yes
        },
    )
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_cancel),
                onClick = onCancel,
            )
            Spacer(modifier = Modifier.size(8.dp))
            OsPrimaryButton(text = action, onClick = onConfirm)
        }
    }
}

private enum class FillConfirm { RESET, FLATTEN }

/** What the panel shows under the tools: the focused field, a mark waiting for its text, pictures waiting to be written, or a hint. */
@Composable
private fun FillBody(ui: FillSignUi, send: (FillSignAction) -> Unit) {
    val focused = ui.focused
    val pending = ui.pendingText
    val pictureKind = ui.tool.pictureKind()
    when {
        focused != null -> FocusedField(ui = ui, field = focused, send = send)
        pending != null -> PendingMark(pending = pending, send = send)
        ui.pendingPictures.isNotEmpty() -> PendingPictures(count = ui.pendingPictures.size, send = send)
        pictureKind != null -> SignatureStepPanel(ui = ui, kind = pictureKind, send = send)
        else -> FillHint(ui = ui)
    }
}

@Composable
private fun FocusedField(ui: FillSignUi, field: PdfFormField, send: (FillSignAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = ui.focusedLabel,
            style = MaterialTheme.typography.titleSmall,
            color = OsTheme.colors.ink,
        )
        when (field.type) {
            FormFieldType.TEXT -> {
                val hasNext = FieldNavigation.hasNext(ui.fields, field.id)
                OsTextField(
                    value = ui.draft,
                    onValueChange = { send(FillSignAction.Draft(it)) },
                    label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_value),
                    singleLine = !field.multiline,
                    keyboardOptions = KeyboardOptions(imeAction = if (hasNext) ImeAction.Next else ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onNext = { send(FillSignAction.FocusNext) },
                        onDone = { send(FillSignAction.Unfocus) },
                    ),
                )
                if (ui.suggestions.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (suggestion in ui.suggestions) {
                            OsChip(
                                text = stringResource(
                                    if (suggestion.scanned) {
                                        ViewerR.string.os_feature_viewer_impl_fill_suggestion_scanned
                                    } else {
                                        ViewerR.string.os_feature_viewer_impl_fill_suggestion
                                    },
                                    stringResource(profileLabel(suggestion.profileField)),
                                    suggestion.value,
                                    // A scanned value names the scan it was read off; a scan with no title says it is untitled (A12b-025).
                                    suggestion.source.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_fill_untitled) },
                                ),
                                onClick = { send(FillSignAction.UseValue(suggestion.value)) },
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }
                }
                if (ui.recent.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (entry in ui.recent) {
                            OsChip(
                                text = entry,
                                onClick = { send(FillSignAction.UseValue(entry)) },
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }
                }
            }

            FormFieldType.COMBO_BOX, FormFieldType.LIST_BOX -> {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (option in field.options) {
                        OsChip(
                            text = option.label,
                            selected = option.exportValue in field.selected,
                            onClick = { send(FillSignAction.ChooseOptions(listOf(option.exportValue))) },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
            }

            FormFieldType.CHECKBOX, FormFieldType.RADIO -> {
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_checked),
                    selected = field.checked,
                    onClick = { send(FillSignAction.SetChecked(!field.checked)) },
                )
            }

            FormFieldType.SIGNATURE -> {
                // A signature field is signed from its own panel: the saved signatures, or a new one drawn or typed, placed in its box (G-001).
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_sign_box),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                )
                SignatureStepPanel(
                    ui = ui,
                    kind = SignatureKind.SIGNATURE,
                    send = send,
                    onChoose = { assetId -> send(FillSignAction.SignField(assetId)) },
                )
            }

            FormFieldType.BUTTON -> {
                Unit
            }
        }
        if (field.type == FormFieldType.TEXT && FormDates.patternOf(field) != null) {
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pick_date),
                onClick = { send(FillSignAction.ShowDatePicker(true)) },
            )
        }
        // Every field the form moves through has Previous and Next (or Done at the last), signature fields included (G-001).
        if (FieldNavigation.isNavigable(field)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_previous),
                    onClick = { send(FillSignAction.FocusPrevious) },
                )
                OsPrimaryButton(
                    text = stringResource(
                        if (FieldNavigation.hasNext(ui.fields, field.id)) {
                            ViewerR.string.os_feature_viewer_impl_fill_next
                        } else {
                            ViewerR.string.os_feature_viewer_impl_fill_done
                        },
                    ),
                    onClick = {
                        send(
                            if (FieldNavigation.hasNext(ui.fields, field.id)) {
                                FillSignAction.FocusNext
                            } else {
                                FillSignAction.Unfocus
                            },
                        )
                    },
                )
            }
        } else {
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_done),
                onClick = { send(FillSignAction.Unfocus) },
            )
        }
    }
}

@Composable
private fun PendingMark(pending: PendingTextMark, send: (FillSignAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OsTextField(
            value = pending.text,
            onValueChange = { send(FillSignAction.TypePending(it)) },
            label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_text_label),
            keyboardActions = KeyboardActions(onDone = { send(FillSignAction.PlacePending) }),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        if (pending.tool == FillTool.DATE) {
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pick_date),
                onClick = { send(FillSignAction.ShowDatePicker(true)) },
            )
        }
        if (pending.tool == FillTool.COMB_TEXT) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_fill_comb_fewer),
                    enabled = pending.combCount > CombCells.MIN_CELLS,
                    onClick = { send(FillSignAction.CombCount(-1)) },
                )
                Text(
                    text = pluralStringResource(
                        ViewerR.plurals.os_feature_viewer_impl_fill_comb_cells,
                        pending.combCount,
                        pending.combCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(end = 6.dp),
                )
                OsIconButton(
                    icon = OsIcons.Add,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_fill_comb_more),
                    onClick = { send(FillSignAction.CombCount(1)) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsPrimaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_place),
                onClick = { send(FillSignAction.PlacePending) },
            )
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                onClick = { send(FillSignAction.CancelPending) },
            )
        }
    }
}

@Composable
private fun PendingPictures(count: Int, send: (FillSignAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = pluralStringResource(ViewerR.plurals.os_feature_viewer_impl_fill_pictures_placed, count, count),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsPrimaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_write_pictures),
                onClick = { send(FillSignAction.WritePictures) },
            )
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                onClick = { send(FillSignAction.CancelPending) },
            )
        }
    }
}

@Composable
private fun FillHint(ui: FillSignUi) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(
                if (ui.fields.isNotEmpty()) {
                    ViewerR.string.os_feature_viewer_impl_fill_hint_fields
                } else {
                    ViewerR.string.os_feature_viewer_impl_fill_hint_flat
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        if (ui.dynamicXfa) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_xfa),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.ink,
            )
        }
        if (ui.unsupportedFields > 0) {
            Text(
                text = pluralStringResource(
                    ViewerR.plurals.os_feature_viewer_impl_fill_unsupported,
                    ui.unsupportedFields,
                    ui.unsupportedFields,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
    }
}

/** The "My Profile" editor (FR-FRM-005): one entry for each thing a form may ask for, kept encrypted on this device. */
@Composable
internal fun FillProfileSheet(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val send: (FillSignAction) -> Unit = { action -> onAction(PdfViewerAction.FillSign(action)) }
    var values by remember(state.fill.profile) { mutableStateOf(state.fill.profile) }
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth().padding(FILL_BAR_INSET), shape = FILL_SHEET_SHAPE) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_profile_title),
                style = MaterialTheme.typography.titleMedium,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_profile_hint),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            for (field in ProfileField.entries) {
                OsTextField(
                    value = values[field.name].orEmpty(),
                    onValueChange = { typed -> values = values + (field.name to typed) },
                    label = stringResource(profileLabel(field.name)),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsPrimaryButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_profile_save),
                    onClick = { send(FillSignAction.SaveProfile(values)) },
                )
                OsTextButton(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                    onClick = { send(FillSignAction.ShowProfile(false)) },
                )
            }
        }
    }
}

/**
 * The question a refused Fill & Sign save leaves (R07b-012): save again, leave without saving the values, or stay. Leaving without saving
 * is an explicit choice, so the person is never held on the screen with no way out.
 */
@Composable
internal fun FillLeaveSheet(
    glass: GlassState,
    onSaveAgain: () -> Unit,
    onLeaveWithoutSaving: () -> Unit,
    onStay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth().padding(FILL_BAR_INSET), shape = FILL_SHEET_SHAPE) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_leave_title),
                style = MaterialTheme.typography.titleMedium,
                color = OsTheme.colors.ink,
            )
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_leave_body),
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.ink,
            )
            OsPrimaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_leave_save),
                onClick = onSaveAgain,
            )
            OsSecondaryButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_leave_discard),
                onClick = onLeaveWithoutSaving,
            )
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_leave_stay),
                onClick = onStay,
            )
        }
    }
}

/** The apply-to-pages sheet (FR-SIG-005): initials, a signature or a stamp, placed at the same spot on the pages the person names. */
@Composable
internal fun FillApplySheet(
    state: PdfViewerState,
    onAction: (PdfViewerAction) -> Unit,
    glass: GlassState,
    modifier: Modifier = Modifier,
) {
    val send: (FillSignAction) -> Unit = { action -> onAction(PdfViewerAction.FillSign(action)) }
    val ui = state.fill
    // Saved across a rotation: the sheet stays open through one, and the page list and the stamp the person chose are not lost with it.
    var pages by rememberSaveable { mutableStateOf("all") }
    var stamp by rememberSaveable { mutableStateOf(FillStamp.SELF_ATTESTED) }
    var pictureId by rememberSaveable { mutableStateOf<String?>(null) }
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth().padding(FILL_BAR_INSET), shape = FILL_SHEET_SHAPE) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply_title),
                style = MaterialTheme.typography.titleMedium,
                color = OsTheme.colors.ink,
            )
            OsTextField(
                value = pages,
                onValueChange = { pages = it },
                label = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply_pages),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (option in FillStamp.entries) {
                    OsChip(
                        text = stringResource(stampLabel(option)),
                        selected = stamp == option,
                        onClick = { stamp = option },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }
            val kind = stamp.pictureKind()
            if (kind != null) {
                val choices = ui.pictures.filter { it.kind == kind }
                if (choices.isEmpty()) {
                    Text(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_no_pictures),
                        style = MaterialTheme.typography.bodySmall,
                        color = OsTheme.colors.inkMuted,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (choice in choices) {
                            OsChip(
                                text = choice.label.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_fill_untitled) },
                                selected = pictureId == choice.assetId,
                                onClick = { pictureId = choice.assetId },
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    }
                }
            }
            // A stamp that is asked for is confirmed first, as Reset and Flatten are: the file is written when the person says so (A7b-015).
            val awaiting = ui.pendingApply
            if (awaiting != null) {
                Text(
                    text = pluralStringResource(
                        ViewerR.plurals.os_feature_viewer_impl_fill_apply_confirm,
                        awaiting.pageCount,
                        awaiting.pageCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.ink,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OsPrimaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply_stamp),
                        onClick = { send(FillSignAction.ConfirmApplyToPages) },
                    )
                    OsSecondaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                        onClick = { send(FillSignAction.CancelApplyToPages) },
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OsPrimaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply_go),
                        onClick = { send(FillSignAction.ApplyToPages(pages, stamp, if (kind != null) pictureId else null)) },
                    )
                    OsSecondaryButton(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                        onClick = { send(FillSignAction.ShowApply(false)) },
                    )
                }
            }
        }
    }
}

/**
 * The calendar of Fill & Sign (FR-FRM-001), in the same dialog the expiry dates use. The day picked goes through the session like a typed
 * value: a date field writes it in its own pattern, and a date mark takes it as its text.
 */
@Composable
internal fun FillDatePicker(state: PdfViewerState, onAction: (PdfViewerAction) -> Unit) {
    val send: (FillSignAction) -> Unit = { action -> onAction(PdfViewerAction.FillSign(action)) }
    val (year, month, day) = remember { FillDates.initialFor(state.fill, System.currentTimeMillis()) }
    val picker = rememberDatePickerState(initialSelectedDateMillis = FillDates.pickerMillis(year, month, day))
    DatePickerDialog(
        onDismissRequest = { send(FillSignAction.ShowDatePicker(false)) },
        confirmButton = {
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_date_use),
                onClick = {
                    picker.selectedDateMillis?.let { millis ->
                        val (pickedYear, pickedMonth, pickedDay) = FillDates.pickerDay(millis)
                        send(FillSignAction.PickDate(pickedYear, pickedMonth, pickedDay))
                    }
                },
            )
        },
        dismissButton = {
            OsTextButton(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_cancel),
                onClick = { send(FillSignAction.ShowDatePicker(false)) },
            )
        },
    ) {
        DatePicker(state = picker, colors = osDatePickerColors())
    }
}

/**
 * The place a pointer is on, as a page and a point in page points; null when it is not over a page. A trimmed page is laid out from
 * its content box, so the box's corner is added back, as the tap and the annotations do.
 */
private fun fillPageHit(state: PdfViewerState, x: Float, y: Float): Pair<Int, PdfPoint>? {
    val layout = state.layout ?: return null
    val contentX = x + state.scroll.x
    val contentY = y + state.scroll.y
    val frame = layout.frameAt(contentX, contentY) ?: return null
    val scale = layout.pixelsPerPoint
    val crop = state.cropOf(frame.page)
    return frame.page to PdfPoint(
        (contentX - frame.left) / scale + (crop?.left ?: 0f),
        (contentY - frame.top) / scale + (crop?.top ?: 0f),
    )
}

/**
 * Where a field's outline is drawn, in screen pixels. A field's rectangle is in the page's own points, but a trimmed page is laid out from the
 * corner of its content box, so that corner is taken away first, as the search highlights are drawn. A tap adds it back the same way.
 */
internal fun fieldOutlineTopLeft(
    rect: PdfRect,
    crop: PdfRect?,
    scale: Float,
    frameLeft: Float,
    frameTop: Float,
    scrollX: Float,
    scrollY: Float,
): Offset = Offset(
    frameLeft + (rect.left - (crop?.left ?: 0f)) * scale - scrollX,
    frameTop + (rect.top - (crop?.top ?: 0f)) * scale - scrollY,
)

/**
 * The box a picture waiting to be written takes on its page, in the page's own points (FR-SIG-005). Its centre is a fraction of the page,
 * so the same place is the same place on a page of any size; its width and height are in points.
 */
internal fun pendingPictureBox(picture: PendingPicture, pageWidth: Float, pageHeight: Float): PdfRect {
    val centreX = picture.centreX * pageWidth
    val centreY = picture.centreY * pageHeight
    val halfWidth = picture.widthPt / 2f
    val halfHeight = picture.heightPt / 2f
    return PdfRect(centreX - halfWidth, centreY - halfHeight, centreX + halfWidth, centreY + halfHeight)
}

/** A dashed box for a place a mark or a picture is waiting to go, drawn where [rect] is on the frame of its page. */
private fun DrawScope.drawWaitingBox(
    rect: PdfRect,
    crop: PdfRect?,
    scale: Float,
    frame: PageFrame,
    scrollX: Float,
    scrollY: Float,
    color: Color,
    strokeWidth: Float,
    dash: PathEffect,
) {
    drawRect(
        color = color,
        topLeft = fieldOutlineTopLeft(rect, crop, scale, frame.left, frame.top, scrollX, scrollY),
        size = Size(rect.width * scale, rect.height * scale),
        style = Stroke(width = strokeWidth, pathEffect = dash),
    )
}

/** The word a tool is named by in the toolbar. */
private fun fillToolLabel(tool: FillTool): Int = when (tool) {
    FillTool.FIELDS -> ViewerR.string.os_feature_viewer_impl_fill_tool_fields
    FillTool.TEXT -> ViewerR.string.os_feature_viewer_impl_fill_tool_text
    FillTool.COMB_TEXT -> ViewerR.string.os_feature_viewer_impl_fill_tool_comb
    FillTool.CHECK -> ViewerR.string.os_feature_viewer_impl_fill_tool_check
    FillTool.CROSS -> ViewerR.string.os_feature_viewer_impl_fill_tool_cross
    FillTool.DOT -> ViewerR.string.os_feature_viewer_impl_fill_tool_dot
    FillTool.LINE -> ViewerR.string.os_feature_viewer_impl_fill_tool_line
    FillTool.DATE -> ViewerR.string.os_feature_viewer_impl_fill_tool_date
    FillTool.INITIALS -> ViewerR.string.os_feature_viewer_impl_fill_tool_initials
    FillTool.SIGNATURE -> ViewerR.string.os_feature_viewer_impl_fill_tool_signature
}

private fun fillMessageLabel(message: FillSignMessage): Int = when (message) {
    FillSignMessage.SAVED -> ViewerR.string.os_feature_viewer_impl_fill_msg_saved

    FillSignMessage.NOTHING_TO_SAVE -> ViewerR.string.os_feature_viewer_impl_fill_msg_nothing_to_save

    FillSignMessage.WRITE_FAILED -> ViewerR.string.os_feature_viewer_impl_fill_msg_write_failed

    // Until the viewer strings carry a words-of-their-own line for this (CROSS A4c-013), it reads as the write it could not do.
    FillSignMessage.NEEDS_COPY -> ViewerR.string.os_feature_viewer_impl_fill_msg_needs_copy

    FillSignMessage.NOT_DRAWABLE -> ViewerR.string.os_feature_viewer_impl_fill_msg_not_drawable

    FillSignMessage.FLATTENED -> ViewerR.string.os_feature_viewer_impl_fill_msg_flattened

    FillSignMessage.RESET -> ViewerR.string.os_feature_viewer_impl_fill_msg_reset

    FillSignMessage.PROFILE_SAVED -> ViewerR.string.os_feature_viewer_impl_fill_msg_profile_saved

    FillSignMessage.APPLIED -> ViewerR.string.os_feature_viewer_impl_fill_msg_applied

    FillSignMessage.WRITTEN -> ViewerR.string.os_feature_viewer_impl_fill_msg_written

    FillSignMessage.NO_PAGES -> ViewerR.string.os_feature_viewer_impl_fill_msg_no_pages

    FillSignMessage.REJECTED -> ViewerR.string.os_feature_viewer_impl_fill_msg_rejected

    FillSignMessage.PICK_PICTURE -> ViewerR.string.os_feature_viewer_impl_fill_msg_pick_picture

    FillSignMessage.NOTHING_PLACED -> ViewerR.string.os_feature_viewer_impl_fill_msg_nothing_placed

    FillSignMessage.NOT_A_DATE -> ViewerR.string.os_feature_viewer_impl_fill_msg_no_date

    FillSignMessage.MADE_TAP_TO_PLACE -> ViewerR.string.os_feature_viewer_impl_fill_msg_made
}

private fun stampLabel(stamp: FillStamp): Int = when (stamp) {
    FillStamp.INITIALS -> ViewerR.string.os_feature_viewer_impl_fill_tool_initials
    FillStamp.SIGNATURE -> ViewerR.string.os_feature_viewer_impl_fill_tool_signature
    FillStamp.SELF_ATTESTED -> ViewerR.string.os_feature_viewer_impl_fill_stamp_self
    FillStamp.TRUE_COPY -> ViewerR.string.os_feature_viewer_impl_fill_stamp_true_copy
}

/** The label of a "My Profile" entry, by its profile-field name. Unknown names read as their own text. */
private fun profileLabel(name: String): Int = when (name) {
    ProfileField.FULL_NAME.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_full_name
    ProfileField.FIRST_NAME.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_first_name
    ProfileField.LAST_NAME.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_last_name
    ProfileField.ADDRESS.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_address
    ProfileField.EMAIL.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_email
    ProfileField.PHONE.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_phone
    ProfileField.DATE_OF_BIRTH.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_date_of_birth
    ProfileField.PASSPORT_NUMBER.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_passport
    ProfileField.DRIVING_LICENCE_NUMBER.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_licence
    ProfileField.NATIONAL_ID_NUMBER.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_national_id
    ProfileField.TAX_ID_NUMBER.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_tax_id
    ProfileField.POSTCODE.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_postcode
    ProfileField.IBAN.name -> ViewerR.string.os_feature_viewer_impl_fill_profile_iban
    else -> ViewerR.string.os_feature_viewer_impl_fill_profile_full_name
}

/**
 * The round glass loupe (FR-FRM-002): the region under the finger, drawn at [LOUPE_MAGNIFICATION] times the screen's scale, hangs above
 * the finger so the finger does not cover it. It is drawn by the viewer's own renders, so it shows the page as the reading theme does.
 */
@Composable
internal fun FillLoupeBubble(loupe: FillLoupeUi, glass: GlassState) {
    val density = LocalDensity.current
    val diameterPx = with(density) { LOUPE_SIZE.roundToPx() }
    val gapPx = with(density) { LOUPE_GAP.roundToPx() }
    val description = stringResource(ViewerR.string.os_feature_viewer_impl_fill_loupe)
    Box(
        modifier = Modifier.offset {
            val (left, top) = loupeOrigin(loupe.screenX, loupe.screenY, diameterPx, gapPx)
            IntOffset(left, top)
        },
    ) {
        GlassSurface(
            state = glass,
            modifier = Modifier.size(LOUPE_SIZE).semantics { contentDescription = description },
            shape = CircleShape,
        ) {
            loupe.image?.let { image ->
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(LOUPE_SIZE),
                )
            }
        }
    }
}

/** Waits for the press [pointerId] to lift, taking nothing: a pan that started before the long press keeps the pages it moves. */
private suspend fun AwaitPointerEventScope.awaitRelease(pointerId: PointerId) {
    while (true) {
        val change: PointerInputChange = awaitPointerEvent().changes.firstOrNull { it.id == pointerId } ?: return
        if (!change.pressed) return
    }
}

/** The loupe's diameter on screen. */
private val LOUPE_SIZE = 120.dp

/** The gap between the loupe and the finger it hangs above. */
private val LOUPE_GAP = 16.dp

/** The finger must move this far before the loupe draws the region again (FR-FRM-002). */
private val LOUPE_RENDER_STEP = 4.dp

private const val OUTLINE_ALPHA = 0.55f
private val OUTLINE_STROKE = 1.dp
private val FOCUS_STROKE = 2.dp

/** The length of each dash, and of each gap, on a box a pending mark or picture is drawn in. */
private val WAITING_DASH = 5.dp
