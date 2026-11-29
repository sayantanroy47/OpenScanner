// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsLoadingGate
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.AdvancedOptionRow
import app.openscanner.core.ui.OsPagePager
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.WorkbenchSheetState
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * The form designer for one PDF (M4 4.2, FR-FRM-006 to FR-FRM-008), on the workbench (R.14d). The page is the desk: its fields are
 * drawn over it, and a tap or drag places or selects one. The glass sheet holds the everyday decisions (the field type, filling from
 * a file, sharing the filled form), the field's properties while one is open, and Advanced (tab order, calculation order, XFDF).
 * Save changes ends the edit; Discard changes asks first, and only while there are changes (R.2).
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
    // Leaving the screen keeps the unsaved changes in the working copy, so a process the system kills afterwards does not lose them (R11b-012).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.onAction(FormDesignerAction.KeepDraft) }
    val resolver = LocalContext.current.contentResolver
    val exportName = stringResource(R.string.os_feature_formdesigner_impl_export_name)
    val title = stringResource(R.string.os_feature_formdesigner_impl_tool_title)

    // A file the provider will not open is said, not thrown: an exception in this callback would close the app.
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
            viewModel.onAction(if (input != null) FormDesignerAction.Import(input) else FormDesignerAction.ImportUnreadable)
        }
    }
    val fdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FDF_MIME)) { uri ->
        if (uri != null) {
            val output = runCatching { resolver.openOutputStream(uri) }.getOrNull()
            viewModel.onAction(if (output != null) FormDesignerAction.Export(output, xfdf = false) else FormDesignerAction.ExportUnwritable)
        }
    }
    val xfdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XFDF_MIME)) { uri ->
        if (uri != null) {
            val output = runCatching { resolver.openOutputStream(uri) }.getOrNull()
            viewModel.onAction(if (output != null) FormDesignerAction.Export(output, xfdf = true) else FormDesignerAction.ExportUnwritable)
        }
    }

    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var showFieldTypes by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberWorkbenchSheetState()

    // Back closes an open tab order, calculation order or proposal list first, then leaves the screen.
    BackHandler(enabled = state.sheet != DesignSheet.NONE) { viewModel.onAction(FormDesignerAction.CloseSheet) }

    // Leaving with unsaved edits asks first: the edits are only in the open document, so leaving drops them.
    // A change in the panel that is not applied yet is an edit too: Back would drop it without a word otherwise (R11b-002).
    val leaveWithEdits =
        state.status == DesignerStatus.READY && (state.dirty || state.hasUnappliedChange()) && state.sheet == DesignSheet.NONE
    val leave: () -> Unit = {
        if (leaveWithEdits) {
            confirmLeave = true
        } else {
            onBack()
        }
    }
    BackHandler(enabled = leaveWithEdits) { confirmLeave = true }

    if (confirmDiscard) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_formdesigner_impl_discard_title),
            consequence = stringResource(R.string.os_feature_formdesigner_impl_discard_body),
            confirmLabel = stringResource(R.string.os_feature_formdesigner_impl_action_discard),
            keepLabel = stringResource(R.string.os_feature_formdesigner_impl_keep_editing),
            onConfirm = {
                confirmDiscard = false
                viewModel.onAction(FormDesignerAction.Discard)
            },
            onDismiss = { confirmDiscard = false },
        )
    }
    state.leaving?.let {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_formdesigner_impl_unapplied_title),
            consequence = stringResource(R.string.os_feature_formdesigner_impl_unapplied_body),
            confirmLabel = stringResource(R.string.os_feature_formdesigner_impl_action_drop_change),
            keepLabel = stringResource(R.string.os_feature_formdesigner_impl_keep_editing),
            onConfirm = { viewModel.onAction(FormDesignerAction.LeaveAnyway) },
            onDismiss = { viewModel.onAction(FormDesignerAction.KeepEditing) },
        )
    }
    if (confirmLeave) {
        // Only an unapplied panel change is at stake: the saved fields are unchanged, so the sheet names the panel change instead.
        val onlyPanel = !state.dirty
        ConfirmSheet(
            title = stringResource(
                if (onlyPanel) {
                    R.string.os_feature_formdesigner_impl_unapplied_title
                } else {
                    R.string.os_feature_formdesigner_impl_discard_title
                },
            ),
            consequence = stringResource(
                if (onlyPanel) {
                    R.string.os_feature_formdesigner_impl_unapplied_body
                } else {
                    R.string.os_feature_formdesigner_impl_discard_body
                },
            ),
            confirmLabel = stringResource(
                if (onlyPanel) {
                    R.string.os_feature_formdesigner_impl_action_drop_change
                } else {
                    R.string.os_feature_formdesigner_impl_action_discard
                },
            ),
            keepLabel = stringResource(R.string.os_feature_formdesigner_impl_keep_editing),
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
    if (showFieldTypes) {
        FieldTypeSheet(
            selected = state.tool,
            onSelect = { viewModel.onAction(FormDesignerAction.SelectTool(it)) },
            onFind = { viewModel.onAction(FormDesignerAction.Detect) },
            onDismiss = { showFieldTypes = false },
        )
    }

    val onImport = { importPicker.launch(IMPORT_MIME_TYPES) }
    val onExportFdf = { fdfSaver.launch("$exportName.fdf") }
    val onExportXfdf = { xfdfSaver.launch("$exportName.xfdf") }

    // The sheet's Save changes and the job state: a saved edit reads as Done naming where it went; other notices sit under the page.
    val savedTitle = stringResource(R.string.os_feature_formdesigner_impl_notice_saved)
    val savedWhere = stringResource(R.string.os_feature_formdesigner_impl_done_where)
    val job: WorkbenchJob = if (state.notice == DesignNotice.Saved) {
        WorkbenchJob.Done(title = savedTitle, whereItWent = savedWhere)
    } else {
        WorkbenchJob.Ready
    }

    when (state.status) {
        DesignerStatus.LOADING -> OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
            OsLoadingGate(
                loading = true,
                skeleton = { OsSkeletonPageStack(Modifier.fillMaxWidth().padding(OsSpacing.md)) },
                modifier = contentModifier,
            ) { }
        }

        DesignerStatus.PASSWORD_REQUIRED, DesignerStatus.WRONG_PASSWORD -> OsWorkbenchListFrame(
            title = title,
            onBack = onBack,
            modifier = modifier,
            meta = state.title.ifEmpty { null },
        ) { contentModifier ->
            PasswordGate(
                wrong = state.status == DesignerStatus.WRONG_PASSWORD,
                onOpen = { viewModel.onAction(FormDesignerAction.Unlock(it)) },
                modifier = contentModifier,
            )
        }

        DesignerStatus.FAILED -> OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
            OsFailure(
                title = stringResource(R.string.os_feature_formdesigner_impl_failed_title),
                reason = stringResource(errorRes(state.errorKey.orEmpty())),
                fixLabel = stringResource(R.string.os_feature_formdesigner_impl_action_back),
                onFix = onBack,
                modifier = contentModifier,
            )
        }

        DesignerStatus.READY -> if (state.sheet != DesignSheet.NONE) {
            OsWorkbenchListFrame(
                title = stringResource(sheetTitleRes(state.sheet)),
                onBack = { viewModel.onAction(FormDesignerAction.CloseSheet) },
                modifier = modifier,
                meta = state.title.ifEmpty { null },
                job = job,
            ) { contentModifier ->
                SheetContent(state = state, onAction = viewModel::onAction, modifier = contentModifier)
            }
        } else {
            FormWorkbench(
                state = state,
                title = title,
                job = job,
                sheetState = sheetState,
                modifier = modifier,
                onBack = leave,
                onAction = viewModel::onAction,
                onImport = onImport,
                onExportFdf = onExportFdf,
                onExportXfdf = onExportXfdf,
                onConfirmDiscard = { confirmDiscard = true },
                onOpenFieldTypes = { showFieldTypes = true },
            )
        }
    }
}

/** The designer's workbench: the page on the desk, the field's properties or the everyday choices on the glass sheet. */
@Composable
private fun FormWorkbench(
    state: FormDesignerUiState,
    title: String,
    job: WorkbenchJob,
    sheetState: WorkbenchSheetState,
    modifier: Modifier,
    onBack: () -> Unit,
    onAction: (FormDesignerAction) -> Unit,
    onImport: () -> Unit,
    onExportFdf: () -> Unit,
    onExportXfdf: () -> Unit,
    onConfirmDiscard: () -> Unit,
    onOpenFieldTypes: () -> Unit,
) {
    val draft = state.draft
    val hint = when (state.tool) {
        DesignTool.SELECT -> stringResource(R.string.os_feature_formdesigner_impl_hint_select)
        DesignTool.RADIO -> stringResource(R.string.os_feature_formdesigner_impl_hint_radio)
        else -> stringResource(R.string.os_feature_formdesigner_impl_hint_draw)
    }
    val primaryLabel = when {
        draft != null && draft.id == 0 -> stringResource(R.string.os_feature_formdesigner_impl_panel_add)
        draft != null -> stringResource(R.string.os_feature_formdesigner_impl_panel_save)
        else -> stringResource(R.string.os_feature_formdesigner_impl_action_save_changes)
    }
    val pageSize = state.pageSize
    val pageAspect = pageAspectOf(pageSize)
    val pictureLabel = stringResource(R.string.os_feature_formdesigner_impl_page_picture, state.page + 1)
    val advancedNames = listOf(
        stringResource(R.string.os_feature_formdesigner_impl_tab_order_title),
        stringResource(R.string.os_feature_formdesigner_impl_calc_title),
        stringResource(R.string.os_feature_formdesigner_impl_advanced_share_data),
    )
    val advancedBlock: @Composable ColumnScope.() -> Unit = {
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_formdesigner_impl_tab_order_title),
            onClick = { onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER)) },
        )
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_formdesigner_impl_calc_title),
            onClick = { onAction(FormDesignerAction.OpenSheet(DesignSheet.CALCULATION)) },
        )
        AdvancedOptionRow(
            name = stringResource(R.string.os_feature_formdesigner_impl_advanced_share_data),
            term = stringResource(R.string.os_feature_formdesigner_impl_term_xfdf),
            onClick = onExportXfdf,
        )
    }

    OsWorkbench(
        title = title,
        meta = state.title.ifEmpty { null },
        onBack = onBack,
        primaryLabel = primaryLabel,
        primaryEnabled = !state.busy && (draft != null || state.dirty),
        onPrimary = { if (draft != null) onAction(FormDesignerAction.ApplyDraft) else onAction(FormDesignerAction.Save) },
        page = {
            if (pageSize != null) PageCanvas(state = state, onAction = onAction, modifier = Modifier.fillMaxSize())
        },
        options = {
            if (state.undoable) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_formdesigner_impl_action_undo),
                    onClick = { onAction(FormDesignerAction.Undo) },
                )
            }
            if (draft != null) {
                FieldPanel(
                    draft = draft,
                    problems = state.problems,
                    warnings = state.warnings,
                    onEdit = { onAction(FormDesignerAction.EditDraft(it)) },
                    onAction = onAction,
                )
            } else {
                OsListRow(
                    title = stringResource(R.string.os_feature_formdesigner_impl_field_type_row),
                    onClick = onOpenFieldTypes,
                    trailing = {
                        Text(
                            text = stringResource(toolRes(state.tool)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = OsTheme.colors.inkMuted,
                        )
                    },
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_formdesigner_impl_action_fill),
                    onClick = onImport,
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_formdesigner_impl_action_share_filled),
                    onClick = onExportFdf,
                )
                // A radio group is made from its boxes: the group is named and added only when the person finishes it.
                if (state.tool == DesignTool.RADIO && state.pendingOptions.size >= 2) {
                    OsSecondaryButton(
                        text = pluralStringResource(
                            R.plurals.os_feature_formdesigner_impl_finish_group,
                            state.pendingOptions.size,
                            state.pendingOptions.size,
                        ),
                        onClick = { onAction(FormDesignerAction.FinishRadioGroup) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // A group not yet made can be dropped, so the boxes are not stuck until the tool changes (A12b-029).
                if (state.tool == DesignTool.RADIO && state.pendingOptions.isNotEmpty()) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_formdesigner_impl_clear_group),
                        onClick = { onAction(FormDesignerAction.ClearRadioGroup) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.dirty) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_formdesigner_impl_action_discard),
                        onClick = onConfirmDiscard,
                    )
                }
            }
        },
        modifier = modifier,
        job = job,
        sheetState = sheetState,
        advancedInside = if (draft == null) advancedNames else emptyList(),
        advanced = if (draft == null) advancedBlock else null,
        belowPage = { FormBelowPage(state = state, hint = hint, onAction = onAction) },
        pageAspect = pageAspect,
        pageDescription = pictureLabel,
    )
}

/** The notice (when it is not a saved edit, which is the job's Done card), the page pager and the hint for the tool. */
@Composable
private fun FormBelowPage(state: FormDesignerUiState, hint: String, onAction: (FormDesignerAction) -> Unit) {
    val notice = state.notice
    if (notice != null && notice != DesignNotice.Saved) {
        NoticeLine(notice = notice, onDismiss = { onAction(FormDesignerAction.DismissNotice) })
    }
    if (state.pageCount > 1) {
        OsPagePager(
            page = state.page + 1,
            pageCount = state.pageCount,
            onPageChange = { onAction(FormDesignerAction.GoToPage(it - 1)) },
        )
    }
    Text(
        text = hint,
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
    )
}

/** The field types, one row each with the chosen one marked, and Find fields on this page. Choosing a type closes the sheet. */
@Composable
private fun FieldTypeSheet(
    selected: DesignTool,
    onSelect: (DesignTool) -> Unit,
    onFind: () -> Unit,
    onDismiss: () -> Unit,
) {
    val chosen: @Composable () -> Unit = {
        Icon(imageVector = OsIcons.Check, contentDescription = null, tint = OsTheme.colors.accent)
    }
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_formdesigner_impl_field_type_title),
    ) {
        DesignTool.entries.forEach { tool ->
            OsListRow(
                title = stringResource(toolRes(tool)),
                onClick = {
                    onSelect(tool)
                    onDismiss()
                },
                trailing = if (tool == selected) chosen else null,
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_formdesigner_impl_action_find),
            onClick = {
                onFind()
                onDismiss()
            },
        )
    }
}

/** The one-line notice after an action, in the error colour when it is a failure. */
@Composable
private fun NoticeLine(notice: DesignNotice, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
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

/**
 * The page drawn at the page's size, with its fields over it. Taps and drags are read in the page's own points. The page's
 * aspect is the workbench's, so the picture fills it.
 */
@Composable
private fun PageCanvas(
    state: FormDesignerUiState,
    onAction: (FormDesignerAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = state.pageSize ?: return
    val bitmap = remember(state.pageImage) { state.pageImage?.toImageBitmap() }
    var canvas by remember { mutableStateOf(IntSize.Zero) }
    var dragFrom by remember { mutableStateOf<Offset?>(null) }
    var dragTo by remember { mutableStateOf<Offset?>(null) }
    val accent = OsTheme.colors.accent
    val muted = OsTheme.colors.inkMuted

    fun toPoints(offset: Offset): Pair<Float, Float> {
        if (canvas.width == 0 || canvas.height == 0) return 0f to 0f
        return (offset.x / canvas.width * size.width) to (offset.y / canvas.height * size.height)
    }

    Box(
        modifier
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
            },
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
        for (field in state.fields) {
            FieldAccessNode(field = field, page = size, canvas = canvas, onAction = onAction)
        }
    }
}

/** How far a screen reader's move or resize of a field goes, in points. */
private const val FIELD_NUDGE_PT: Float = 10f

/**
 * A field of the page as a node a screen reader reaches (A12b-027): its name, a double tap selects it, and custom actions move it and make it
 * larger or smaller. The page is a picture, and its fields are drawn, so these nodes are what gives the fields a place for a screen reader.
 */
@Composable
private fun FieldAccessNode(field: PdfFormField, page: PdfSize, canvas: IntSize, onAction: (FormDesignerAction) -> Unit) {
    if (canvas.width == 0 || canvas.height == 0 || page.width <= 0f || page.height <= 0f) return
    val scaleX = canvas.width / page.width
    val scaleY = canvas.height / page.height
    val density = LocalDensity.current
    val label = stringResource(R.string.os_feature_formdesigner_impl_field_node, field.name)
    val select = stringResource(R.string.os_feature_formdesigner_impl_field_select)
    val bigger = stringResource(R.string.os_feature_formdesigner_impl_field_bigger)
    val smaller = stringResource(R.string.os_feature_formdesigner_impl_field_smaller)
    val moveLeft = stringResource(R.string.os_feature_formdesigner_impl_field_move_left)
    val moveRight = stringResource(R.string.os_feature_formdesigner_impl_field_move_right)
    val moveUp = stringResource(R.string.os_feature_formdesigner_impl_field_move_up)
    val moveDown = stringResource(R.string.os_feature_formdesigner_impl_field_move_down)
    Box(
        modifier = Modifier
            .offset { IntOffset((field.rect.left * scaleX).roundToInt(), (field.rect.top * scaleY).roundToInt()) }
            .size(with(density) { DpSize((field.rect.width * scaleX).toDp(), (field.rect.height * scaleY).toDp()) })
            .semantics {
                contentDescription = label
                onClick(label = select) {
                    onAction(FormDesignerAction.SelectField(field.id))
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction(bigger) {
                        onAction(FormDesignerAction.ResizeField(field.id, FIELD_NUDGE_PT, FIELD_NUDGE_PT))
                        true
                    },
                    CustomAccessibilityAction(smaller) {
                        onAction(FormDesignerAction.ResizeField(field.id, -FIELD_NUDGE_PT, -FIELD_NUDGE_PT))
                        true
                    },
                    CustomAccessibilityAction(moveLeft) {
                        onAction(FormDesignerAction.NudgeField(field.id, -FIELD_NUDGE_PT, 0f))
                        true
                    },
                    CustomAccessibilityAction(moveRight) {
                        onAction(FormDesignerAction.NudgeField(field.id, FIELD_NUDGE_PT, 0f))
                        true
                    },
                    CustomAccessibilityAction(moveUp) {
                        onAction(FormDesignerAction.NudgeField(field.id, 0f, -FIELD_NUDGE_PT))
                        true
                    },
                    CustomAccessibilityAction(moveDown) {
                        onAction(FormDesignerAction.NudgeField(field.id, 0f, FIELD_NUDGE_PT))
                        true
                    },
                )
            },
    )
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
    // Only a drawing tool shows the box it will place. In select mode a drag moves a field, and a box here would mislead.
    if (dragFrom != null && dragTo != null && state.tool.places) {
        val left = minOf(dragFrom.x, dragTo.x)
        val top = minOf(dragFrom.y, dragTo.y)
        val right = maxOf(dragFrom.x, dragTo.x)
        val bottom = maxOf(dragFrom.y, dragTo.y)
        drawRect(color = accent, topLeft = Offset(left, top), size = Size(right - left, bottom - top), style = dash)
    }
}

/** The password gate for an encrypted PDF. The password is held only while the screen is open, and is never stored. */
@Composable
private fun PasswordGate(wrong: Boolean, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    var password by remember { mutableStateOf("") }
    val passwordLabel = stringResource(R.string.os_feature_formdesigner_impl_password_label)
    Column(modifier.fillMaxWidth().padding(horizontal = OsSpacing.md, vertical = OsSpacing.sm)) {
        Text(
            text = stringResource(R.string.os_feature_formdesigner_impl_password_title),
            style = MaterialTheme.typography.titleMedium,
            color = OsTheme.colors.ink,
        )
        Spacer(Modifier.height(OsSpacing.sm))
        BasicTextField(
            value = password,
            onValueChange = { password = it },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            decorationBox = { innerTextField -> NamedFieldDecoration(passwordLabel, innerTextField) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        if (wrong) {
            Spacer(Modifier.height(OsSpacing.xs))
            Text(
                text = stringResource(R.string.os_feature_formdesigner_impl_password_wrong),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.error,
            )
        }
        Spacer(Modifier.height(OsSpacing.sm))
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
    val bitmap = createBitmap(width, height)
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rgba))
    return bitmap.asImageBitmap()
}

/** The text of a notice the screen shows once. */
@Composable
private fun noticeText(notice: DesignNotice): String = when (notice) {
    DesignNotice.Saved -> stringResource(R.string.os_feature_formdesigner_impl_notice_saved)

    DesignNotice.Discarded -> stringResource(R.string.os_feature_formdesigner_impl_notice_discarded)

    DesignNotice.Deleted -> stringResource(R.string.os_feature_formdesigner_impl_notice_deleted)

    // Each count has its own sentence, so each is said in the right number ("1 name is", "2 names are").
    is DesignNotice.Added -> listOfNotNull(
        stringResource(R.string.os_feature_formdesigner_impl_notice_added, notice.count),
        notice.skipped.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.os_feature_formdesigner_impl_notice_skipped, it, it)
        },
    ).joinToString(" ")

    is DesignNotice.Imported -> listOfNotNull(
        pluralStringResource(R.plurals.os_feature_formdesigner_impl_notice_imported, notice.applied, notice.applied),
        notice.unmatched.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.os_feature_formdesigner_impl_notice_unmatched, it, it)
        },
        notice.skipped.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.os_feature_formdesigner_impl_notice_left_out, it, it)
        },
    ).joinToString(" ")

    DesignNotice.ImportInvalid -> stringResource(R.string.os_feature_formdesigner_impl_notice_import_invalid)

    DesignNotice.Exported -> stringResource(R.string.os_feature_formdesigner_impl_notice_exported)

    DesignNotice.ExportFailed -> stringResource(R.string.os_feature_formdesigner_impl_notice_export_failed)

    DesignNotice.OrderSaved -> stringResource(R.string.os_feature_formdesigner_impl_notice_order_saved)

    DesignNotice.NothingFound -> stringResource(R.string.os_feature_formdesigner_impl_notice_nothing_found)

    DesignNotice.DraftRestored -> stringResource(R.string.os_feature_formdesigner_impl_notice_draft_restored)

    DesignNotice.DraftDropped -> stringResource(R.string.os_feature_formdesigner_impl_notice_draft_dropped)

    is DesignNotice.Failed -> stringResource(errorRes(notice.reasonKey))
}

/** The title of a sheet that replaces the page: the tab order, the calculation order, or the proposed fields. */
private fun sheetTitleRes(sheet: DesignSheet): Int = when (sheet) {
    DesignSheet.NONE, DesignSheet.PROPOSALS -> R.string.os_feature_formdesigner_impl_proposals_title
    DesignSheet.TAB_ORDER -> R.string.os_feature_formdesigner_impl_tab_order_title
    DesignSheet.CALCULATION -> R.string.os_feature_formdesigner_impl_calc_title
}

/** The page's width over its height, so the workbench's page is the PDF's own shape; A4 until the page size is known. */
internal fun pageAspectOf(size: PdfSize?): Float =
    if (size != null && size.height > 0f) size.width / size.height else A4_ASPECT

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
