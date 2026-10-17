// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.FieldNavigation
import app.openscanner.engine.pdf.forms.FormDates
import app.openscanner.engine.pdf.forms.ProfileField
import app.openscanner.engine.signature.SignatureKind
import app.openscanner.feature.viewer.impl.R as ViewerR

private val FILL_BAR_SHAPE = RoundedCornerShape(28.dp)
private val FILL_BAR_INSET = 12.dp
private val FILL_SHEET_SHAPE = RoundedCornerShape(24.dp)

/**
 * The layer Fill & Sign draws on and takes taps from (M4 4.1). Each field of the form is outlined on its page, the focused one in the
 * accent colour. A tap goes to the session in page points, and the session decides whether it focuses a field or places a mark. Only
 * a tap is taken here, so a pan or a zoom reaches the pages under the layer as it does when Fill & Sign is off.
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
    Canvas(
        modifier = modifier
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        val (page, point) = fillPageHit(latest, offset.x, offset.y) ?: return@detectTapGestures
                        onAction(PdfViewerAction.FillSign(FillSignAction.TapPage(page, point.x, point.y)))
                    },
                )
            },
    ) {
        val layout = state.layout ?: return@Canvas
        val scale = layout.pixelsPerPoint
        val focusedId = state.fill.focusedId
        val focusedWidth = FOCUS_STROKE.toPx()
        val outlineWidth = OUTLINE_STROKE.toPx()
        for (field in state.fill.fields) {
            val frame = fillFrameOf(state, field.page) ?: continue
            val left = frame.left + field.rect.left * scale - state.scroll.x
            val top = frame.top + field.rect.top * scale - state.scroll.y
            val focused = field.id == focusedId
            drawRect(
                color = if (focused) accent else outline,
                topLeft = Offset(left, top),
                size = Size(field.rect.width * scale, field.rect.height * scale),
                style = Stroke(width = if (focused) focusedWidth else outlineWidth),
            )
        }
    }
}

/**
 * The bottom panel of Fill & Sign (M4 4.1): the tools, what the focused field or the tool in use needs, the message of the last action,
 * and the commands for the whole document.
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
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ui.undoable) {
                    OsChip(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_undo),
                        onClick = { send(FillSignAction.Undo) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_profile),
                    onClick = { send(FillSignAction.ShowProfile(true)) },
                    modifier = Modifier.padding(end = 6.dp),
                )
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_apply),
                    onClick = { send(FillSignAction.ShowApply(true)) },
                    modifier = Modifier.padding(end = 6.dp),
                )
                if (ui.fields.isNotEmpty()) {
                    OsChip(
                        text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_reset),
                        onClick = { send(FillSignAction.ResetForm) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_flatten),
                    onClick = { send(FillSignAction.Flatten) },
                    modifier = Modifier.padding(end = 6.dp),
                )
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_save),
                    onClick = { send(FillSignAction.Save) },
                    modifier = Modifier.padding(end = 6.dp),
                )
                OsChip(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_close),
                    onClick = { send(FillSignAction.Activate(false)) },
                )
            }
        }
    }
}

/** What the panel shows under the tools: the focused field, a mark waiting for its text, pictures waiting to be written, or a hint. */
@Composable
private fun FillBody(ui: FillSignUi, send: (FillSignAction) -> Unit) {
    val focused = ui.focused
    val pending = ui.pendingText
    when {
        focused != null -> FocusedField(ui = ui, field = focused, send = send)
        pending != null -> PendingMark(pending = pending, send = send)
        ui.pendingPictures.isNotEmpty() -> PendingPictures(count = ui.pendingPictures.size, send = send)
        ui.tool == FillTool.INITIALS || ui.tool == FillTool.SIGNATURE -> PictureChoices(ui = ui, send = send)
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
                            OsChip(text = entry, onClick = { send(FillSignAction.UseValue(entry)) }, modifier = Modifier.padding(end = 6.dp))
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
            FormFieldType.SIGNATURE, FormFieldType.BUTTON -> Unit
        }
        if (field.type == FormFieldType.TEXT && FormDates.patternOf(field) != null) {
            OsChip(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pick_date),
                onClick = { send(FillSignAction.ShowDatePicker(true)) },
            )
        }
        if (field.type == FormFieldType.TEXT) {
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
                OsChip(text = "-", onClick = { send(FillSignAction.CombCount(-1)) }, modifier = Modifier.padding(end = 6.dp))
                Text(
                    text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_comb_cells, pending.combCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(end = 6.dp),
                )
                OsChip(text = "+", onClick = { send(FillSignAction.CombCount(1)) })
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
            text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pictures_placed, count),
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
private fun PictureChoices(ui: FillSignUi, send: (FillSignAction) -> Unit) {
    val kind = if (ui.tool == FillTool.INITIALS) SignatureKind.INITIALS else SignatureKind.SIGNATURE
    val choices = ui.pictures.filter { it.kind == kind }
    if (choices.isEmpty()) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_no_pictures),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_pick_picture),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (choice in choices) {
                OsChip(
                    text = choice.label.ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_fill_untitled) },
                    selected = ui.chosenPictureId == choice.assetId,
                    onClick = { send(FillSignAction.ChoosePicture(choice.assetId)) },
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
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
        if (ui.unsupportedFields > 0) {
            Text(
                text = stringResource(ViewerR.string.os_feature_viewer_impl_fill_unsupported, ui.unsupportedFields),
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
    var pages by remember { mutableStateOf("all") }
    var stamp by remember { mutableStateOf(FillStamp.SELF_ATTESTED) }
    var pictureId by remember { mutableStateOf<String?>(null) }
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
        DatePicker(state = picker)
    }
}

/** The place a pointer is on, as a page and a point in page points; null when it is not over a page. */
private fun fillPageHit(state: PdfViewerState, x: Float, y: Float): Pair<Int, PdfPoint>? {
    val layout = state.layout ?: return null
    val contentX = x + state.scroll.x
    val contentY = y + state.scroll.y
    val frame = layout.frameAt(contentX, contentY) ?: return null
    val scale = layout.pixelsPerPoint
    return frame.page to PdfPoint((contentX - frame.left) / scale, (contentY - frame.top) / scale)
}

/** The on-screen frame of [page] while it is in view, or null when it is not. */
private fun fillFrameOf(state: PdfViewerState, page: Int): PageFrame? {
    val layout = state.layout ?: return null
    val scroll = state.scroll
    return layout.framesIn(scroll.x, scroll.y, scroll.x + state.viewportWidth, scroll.y + state.viewportHeight)
        .firstOrNull { it.page == page }
}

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
    FillSignMessage.FLATTENED -> ViewerR.string.os_feature_viewer_impl_fill_msg_flattened
    FillSignMessage.RESET -> ViewerR.string.os_feature_viewer_impl_fill_msg_reset
    FillSignMessage.PROFILE_SAVED -> ViewerR.string.os_feature_viewer_impl_fill_msg_profile_saved
    FillSignMessage.APPLIED -> ViewerR.string.os_feature_viewer_impl_fill_msg_applied
    FillSignMessage.WRITTEN -> ViewerR.string.os_feature_viewer_impl_fill_msg_written
    FillSignMessage.NO_PAGES -> ViewerR.string.os_feature_viewer_impl_fill_msg_no_pages
    FillSignMessage.REJECTED -> ViewerR.string.os_feature_viewer_impl_fill_msg_rejected
    FillSignMessage.PICK_PICTURE -> ViewerR.string.os_feature_viewer_impl_fill_msg_pick_picture
    FillSignMessage.NOTHING_PLACED -> ViewerR.string.os_feature_viewer_impl_fill_msg_nothing_placed
    FillSignMessage.NO_FIELDS -> ViewerR.string.os_feature_viewer_impl_fill_hint_flat
    FillSignMessage.NOT_A_DATE -> ViewerR.string.os_feature_viewer_impl_fill_msg_no_date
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

private const val OUTLINE_ALPHA = 0.55f
private val OUTLINE_STROKE = 1.dp
private val FOCUS_STROKE = 2.dp
