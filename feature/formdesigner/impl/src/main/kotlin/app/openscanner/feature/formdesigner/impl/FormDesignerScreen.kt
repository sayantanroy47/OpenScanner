// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import java.nio.ByteBuffer

/**
 * The form designer for one PDF (M4 4.2, FR-FRM-006 to FR-FRM-008). The page is drawn with its fields over it; a tool places a field by a
 * drag or a tap, and the panel edits the field that is open. Save writes the changes into the file; Discard reopens it as it was.
 */
@Composable
fun FormDesignerScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<FormDesignerViewModel>(
        key = "pdf-form-designer-${documentId.value}",
        extras = documentId.asFormDesignerExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val closeLabel = stringResource(R.string.os_feature_formdesigner_impl_cd_close)
    val resolver = LocalContext.current.contentResolver
    val exportName = stringResource(R.string.os_feature_formdesigner_impl_export_name)

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) resolver.openInputStream(uri)?.let { viewModel.onAction(FormDesignerAction.Import(it)) }
    }
    val fdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FDF_MIME)) { uri ->
        if (uri != null) resolver.openOutputStream(uri)?.let { viewModel.onAction(FormDesignerAction.Export(it, xfdf = false)) }
    }
    val xfdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XFDF_MIME)) { uri ->
        if (uri != null) resolver.openOutputStream(uri)?.let { viewModel.onAction(FormDesignerAction.Export(it, xfdf = true)) }
    }

    OsScreen(
        title = stringResource(R.string.os_feature_formdesigner_impl_title),
        subtitle = state.title.ifEmpty { null },
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = closeLabel,
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.status) {
                DesignerStatus.LOADING -> Text(
                    text = stringResource(R.string.os_feature_formdesigner_impl_busy),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.inkMuted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )

                DesignerStatus.PASSWORD_REQUIRED, DesignerStatus.WRONG_PASSWORD -> PasswordGate(
                    wrong = state.status == DesignerStatus.WRONG_PASSWORD,
                    onOpen = { viewModel.onAction(FormDesignerAction.Unlock(it)) },
                )

                DesignerStatus.FAILED -> Text(
                    text = stringResource(errorRes(state.errorKey.orEmpty())),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.error,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )

                DesignerStatus.READY -> Workspace(
                    state = state,
                    onAction = viewModel::onAction,
                    onImport = { importPicker.launch(IMPORT_MIME_TYPES) },
                    onExportFdf = { fdfSaver.launch("$exportName.fdf") },
                    onExportXfdf = { xfdfSaver.launch("$exportName.xfdf") },
                )
            }
        }
    }
}

/** The designer's working area: the actions, the page with its fields, the tools, and the panel for the field that is open. */
@Composable
private fun Workspace(
    state: FormDesignerUiState,
    onAction: (FormDesignerAction) -> Unit,
    onImport: () -> Unit,
    onExportFdf: () -> Unit,
    onExportXfdf: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        ActionRow(state = state, onAction = onAction, onImport = onImport, onExportFdf = onExportFdf, onExportXfdf = onExportXfdf)
        state.notice?.let { NoticeLine(notice = it, onDismiss = { onAction(FormDesignerAction.DismissNotice) }) }
        PageBar(state = state, onAction = onAction)
        if (state.sheet == DesignSheet.NONE) {
            PageCanvas(state = state, onAction = onAction, modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp))
        } else {
            SheetContent(state = state, onAction = onAction, modifier = Modifier.weight(1f).fillMaxWidth())
        }
        state.draft?.let { draft ->
            FieldPanel(
                draft = draft,
                problems = state.problems,
                warnings = state.warnings,
                onEdit = { onAction(FormDesignerAction.EditDraft(it)) },
                onAction = onAction,
            )
        }
        Text(
            text = when {
                state.busy -> stringResource(R.string.os_feature_formdesigner_impl_busy)
                state.tool == DesignTool.SELECT -> stringResource(R.string.os_feature_formdesigner_impl_hint_select)
                state.tool == DesignTool.RADIO -> stringResource(R.string.os_feature_formdesigner_impl_hint_radio)
                else -> stringResource(R.string.os_feature_formdesigner_impl_hint_draw)
            },
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkMuted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        ToolRow(state = state, onAction = onAction)
        if (state.tool == DesignTool.RADIO && state.pendingOptions.size >= 2 && state.draft == null) {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_formdesigner_impl_finish_group, state.pendingOptions.size),
                onClick = { onAction(FormDesignerAction.FinishRadioGroup) },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ActionRow(
    state: FormDesignerUiState,
    onAction: (FormDesignerAction) -> Unit,
    onImport: () -> Unit,
    onExportFdf: () -> Unit,
    onExportXfdf: () -> Unit,
) {
    val actions = listOf(
        ActionChip(R.string.os_feature_formdesigner_impl_action_save, enabled = state.dirty && !state.busy) {
            onAction(FormDesignerAction.Save)
        },
        ActionChip(R.string.os_feature_formdesigner_impl_action_discard, enabled = state.dirty && !state.busy) {
            onAction(FormDesignerAction.Discard)
        },
        ActionChip(R.string.os_feature_formdesigner_impl_action_find, enabled = !state.busy) { onAction(FormDesignerAction.Detect) },
        ActionChip(R.string.os_feature_formdesigner_impl_action_tab_order, enabled = !state.busy) {
            onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER))
        },
        ActionChip(R.string.os_feature_formdesigner_impl_action_calc_order, enabled = !state.busy) {
            onAction(FormDesignerAction.OpenSheet(DesignSheet.CALCULATION))
        },
        ActionChip(R.string.os_feature_formdesigner_impl_action_import, enabled = !state.busy, onClick = onImport),
        ActionChip(R.string.os_feature_formdesigner_impl_action_export_fdf, enabled = !state.busy, onClick = onExportFdf),
        ActionChip(R.string.os_feature_formdesigner_impl_action_export_xfdf, enabled = !state.busy, onClick = onExportXfdf),
    )
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
    ) {
        items(actions) { action ->
            OsChip(
                text = stringResource(action.labelRes),
                onClick = action.onClick,
                enabled = action.enabled,
            )
        }
    }
}

/** One chip of the action row: its label, whether it can be taken now, and what it does. */
private class ActionChip(val labelRes: Int, val enabled: Boolean, val onClick: () -> Unit)

@Composable
private fun NoticeLine(notice: DesignNotice, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = noticeText(notice),
            style = MaterialTheme.typography.bodySmall,
            color = if (notice is DesignNotice.Failed || notice == DesignNotice.ImportInvalid || notice == DesignNotice.ExportFailed) {
                OsTheme.colors.error
            } else {
                OsTheme.colors.ink
            },
            modifier = Modifier.weight(1f),
        )
        OsTextButton(text = stringResource(R.string.os_feature_formdesigner_impl_cd_dismiss), onClick = onDismiss)
    }
}

@Composable
private fun PageBar(state: FormDesignerUiState, onAction: (FormDesignerAction) -> Unit) {
    if (state.pageCount <= 1) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        OsIconButton(
            icon = OsIcons.Back,
            contentDescription = stringResource(R.string.os_feature_formdesigner_impl_cd_previous_page),
            onClick = { onAction(FormDesignerAction.GoToPage(state.page - 1)) },
            enabled = state.page > 0 && !state.busy,
        )
        Text(
            text = stringResource(R.string.os_feature_formdesigner_impl_page_of, state.page + 1, state.pageCount),
            style = MaterialTheme.typography.labelLarge,
            color = OsTheme.colors.ink,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        OsIconButton(
            icon = OsIcons.ChevronRight,
            contentDescription = stringResource(R.string.os_feature_formdesigner_impl_cd_next_page),
            onClick = { onAction(FormDesignerAction.GoToPage(state.page + 1)) },
            enabled = state.page < state.pageCount - 1 && !state.busy,
        )
    }
}

@Composable
private fun ToolRow(state: FormDesignerUiState, onAction: (FormDesignerAction) -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        items(DesignTool.entries) { tool ->
            OsChip(
                text = stringResource(toolRes(tool)),
                onClick = { onAction(FormDesignerAction.SelectTool(tool)) },
                selected = state.tool == tool,
                enabled = !state.busy,
            )
        }
    }
}

/** The page drawn at the largest size that fits, with its fields over it. Taps and drags are read in the page's own points. */
@Composable
private fun PageCanvas(
    state: FormDesignerUiState,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = state.pageSize ?: return
    val bitmap = remember(state.pageImage) { state.pageImage?.toImageBitmap() }
    val pictureLabel = stringResource(R.string.os_feature_formdesigner_impl_page_picture, state.page + 1)
    var canvas by remember { mutableStateOf(IntSize.Zero) }
    var dragFrom by remember { mutableStateOf<Offset?>(null) }
    var dragTo by remember { mutableStateOf<Offset?>(null) }
    val accent = OsTheme.colors.accent
    val muted = OsTheme.colors.inkMuted

    fun toPoints(offset: Offset): Pair<Float, Float> {
        if (canvas.width == 0 || canvas.height == 0) return 0f to 0f
        return (offset.x / canvas.width * size.width) to (offset.y / canvas.height * size.height)
    }

    BoxWithConstraints(modifier) {
        val ratio = size.width / size.height
        val pageWidth = minOf(maxWidth, maxHeight * ratio)
        val pageHeight = pageWidth / ratio
        Box(
            Modifier
                .align(Alignment.Center)
                .size(pageWidth, pageHeight)
                .onSizeChanged { canvas = it }
                .pointerInput(state.tool, size, canvas) {
                    detectTapGestures(
                        onTap = { offset ->
                            val (x, y) = toPoints(offset)
                            onAction(FormDesignerAction.Tapped(x, y))
                        },
                    )
                }
                .pointerInput(state.tool, size, canvas) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragFrom = offset
                            dragTo = offset
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            dragTo = change.position
                        },
                        onDragEnd = {
                            val from = dragFrom
                            val to = dragTo
                            dragFrom = null
                            dragTo = null
                            if (from != null && to != null) {
                                val (startX, startY) = toPoints(from)
                                val (endX, endY) = toPoints(to)
                                onAction(FormDesignerAction.Dragged(startX, startY, endX, endY))
                            }
                        },
                        onDragCancel = {
                            dragFrom = null
                            dragTo = null
                        },
                    )
                }
                .semantics { contentDescription = pictureLabel },
        ) {
            if (bitmap != null) {
                Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.fillMaxSize())
            } else {
                Spacer(Modifier.fillMaxSize().background(OsTheme.colors.field))
            }
            Canvas(Modifier.fillMaxSize()) {
                drawDesign(
                    state = state,
                    page = size,
                    accent = accent,
                    muted = muted,
                    dragFrom = dragFrom,
                    dragTo = dragTo,
                )
            }
        }
    }
}

/** The fields, the field open in the panel, the boxes of a radio group not yet made, and the drag in progress, drawn over the page. */
private fun DrawScope.drawDesign(
    state: FormDesignerUiState,
    page: PdfSize,
    accent: androidx.compose.ui.graphics.Color,
    muted: androidx.compose.ui.graphics.Color,
    dragFrom: Offset?,
    dragTo: Offset?,
) {
    val scaleX = this.size.width / page.width
    val scaleY = this.size.height / page.height
    val line = 1.5.dp.toPx()
    val dash = Stroke(width = line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))

    fun PdfRect.inView(): Rect = Rect(left * scaleX, top * scaleY, right * scaleX, bottom * scaleY)

    for (field in state.fields) {
        val box = field.rect.inView()
        val color = if (field.id == state.selectedId) accent else muted
        drawRect(color = color, topLeft = box.topLeft, size = box.size, style = Stroke(width = line))
    }
    state.draft?.takeIf { it.id == 0 }?.let { draft ->
        val box = draft.rect.inView()
        drawRect(color = accent, topLeft = box.topLeft, size = box.size, style = dash)
    }
    for (option in state.pendingOptions) {
        val box = option.inView()
        drawRect(color = accent, topLeft = box.topLeft, size = box.size, style = dash)
    }
    if (dragFrom != null && dragTo != null) {
        val left = minOf(dragFrom.x, dragTo.x)
        val top = minOf(dragFrom.y, dragTo.y)
        val right = maxOf(dragFrom.x, dragTo.x)
        val bottom = maxOf(dragFrom.y, dragTo.y)
        drawRect(color = accent, topLeft = Offset(left, top), size = Size(right - left, bottom - top), style = dash)
    }
}

/** The password gate for an encrypted PDF. The password is held only while the screen is open, and is never stored. */
@Composable
private fun PasswordGate(wrong: Boolean, onOpen: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.os_feature_formdesigner_impl_password_title),
            style = MaterialTheme.typography.titleMedium,
            color = OsTheme.colors.ink,
        )
        Spacer(Modifier.height(12.dp))
        BasicTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { contentDescription = stringResource(R.string.os_feature_formdesigner_impl_password_label) },
        )
        if (wrong) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.os_feature_formdesigner_impl_password_wrong),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
            )
        }
        Spacer(Modifier.height(12.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_formdesigner_impl_action_unlock),
            onClick = { onOpen(password) },
            enabled = password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The page's picture as the bitmap the screen draws. The tile's pixels are RGBA, as the renderer writes them. */
internal fun RenderedTile.toImageBitmap(): ImageBitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
    return bitmap.asImageBitmap()
}

/** The text of a notice the screen shows once. */
@Composable
private fun noticeText(notice: DesignNotice): String = when (notice) {
    DesignNotice.Saved -> stringResource(R.string.os_feature_formdesigner_impl_notice_saved)
    DesignNotice.Discarded -> stringResource(R.string.os_feature_formdesigner_impl_notice_discarded)
    DesignNotice.Deleted -> stringResource(R.string.os_feature_formdesigner_impl_notice_deleted)
    is DesignNotice.Added -> stringResource(R.string.os_feature_formdesigner_impl_notice_added, notice.count)
    is DesignNotice.Imported -> stringResource(R.string.os_feature_formdesigner_impl_notice_imported, notice.applied, notice.unmatched)
    DesignNotice.ImportInvalid -> stringResource(R.string.os_feature_formdesigner_impl_notice_import_invalid)
    DesignNotice.Exported -> stringResource(R.string.os_feature_formdesigner_impl_notice_exported)
    DesignNotice.ExportFailed -> stringResource(R.string.os_feature_formdesigner_impl_notice_export_failed)
    DesignNotice.OrderSaved -> stringResource(R.string.os_feature_formdesigner_impl_notice_order_saved)
    DesignNotice.NothingFound -> stringResource(R.string.os_feature_formdesigner_impl_notice_nothing_found)
    is DesignNotice.Failed -> stringResource(errorRes(notice.reasonKey))
}

/** The string for a reason the domain gives. An unknown key reads as the generic failure, never as nothing. */
internal fun errorRes(reasonKey: String): Int = when (reasonKey) {
    "pdf_missing" -> R.string.os_feature_formdesigner_impl_error_missing
    "pdf_unreadable" -> R.string.os_feature_formdesigner_impl_error_unreadable
    "form_design_edit_failed" -> R.string.os_feature_formdesigner_impl_error_edit
    "pdf_snapshot_failed" -> R.string.os_feature_formdesigner_impl_error_snapshot
    "form_design_save_failed" -> R.string.os_feature_formdesigner_impl_error_save
    else -> R.string.os_feature_formdesigner_impl_error_generic
}

private const val FDF_MIME: String = "application/vnd.fdf"
private const val XFDF_MIME: String = "application/vnd.adobe.xfdf"
private val IMPORT_MIME_TYPES: Array<String> = arrayOf(FDF_MIME, XFDF_MIME, "application/xml", "text/xml", "application/octet-stream")
