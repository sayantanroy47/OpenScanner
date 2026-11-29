// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.workbench.PageKind
import app.openscanner.core.domain.pdf.workbench.StampFont
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.TemplateTokenChips
import app.openscanner.core.ui.TemplateTokenChoice
import app.openscanner.core.ui.TemplateTokenField
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

/** What the stamps-and-order screen is doing: putting the pages in order, or stamping them with numbers or a watermark. */
private enum class PageMode { ORDER, NUMBERS, WATERMARK }

/**
 * The page workbench (phase 5.1, R.14a): one grid of pages from several PDFs. The desk shows the first page of the result with its stamps
 * drawn where they will be written. The mode (Order, Page numbers, Watermark) is the everyday choice; layout, scan, crop, blank pages and the
 * documents in the grid sit under Advanced, and a single document's pages can be organised one by one from there.
 *
 * [initialDocumentId] puts a document in the grid when the workbench opens from it, and [initialTab] opens the mode its tool is listed under.
 * [onOrganize] opens Organise pages for the one document in the grid; null leaves that row out.
 */
@Composable
fun PageWorkbenchScreen(
    initialDocumentId: DocumentId?,
    initialTab: String?,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOrganize: ((DocumentId) -> Unit)? = null,
) {
    val viewModel = osViewModel<PageWorkbenchViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // "Replace this document" offers Undo, backed by the version it kept (Y1, D4); Versions keeps the original either way.
    val undoHost = app.openscanner.core.ui.LocalUndoHost.current
    val replacedMessage = stringResource(R.string.os_feature_pagetools_impl_workbench_replaced_undo)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    LaunchedEffect(state.replacedVersion) {
        val (document, version) = state.replacedVersion ?: return@LaunchedEffect
        undoHost?.showUndo(replacedMessage, undoLabel) { viewModel.undoReplace(document, version) }
        viewModel.replaceUndoOffered()
    }
    LaunchedEffect(initialDocumentId, initialTab) {
        viewModel.onAction(PageWorkbenchAction.Start(initialDocumentId, initialTab))
    }
    // The titles of the documents the workbench writes are in the person's language, so the screen gives the words once.
    val labels = WorkbenchLabels(
        untitled = stringResource(R.string.os_feature_pagetools_impl_workbench_label_untitled),
        pictures = stringResource(R.string.os_feature_pagetools_impl_workbench_label_pictures),
        withoutImages = stringResource(R.string.os_feature_pagetools_impl_workbench_label_without_images),
    )
    LaunchedEffect(labels) { viewModel.onAction(PageWorkbenchAction.SetLabels(labels)) }
    val zipSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val output: OutputStream? = uri?.let { context.contentResolver.openOutputStream(it) }
        if (output != null) viewModel.onAction(PageWorkbenchAction.ExtractImages(output))
    }
    val scope = rememberCoroutineScope()
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val image = withContext(Dispatchers.IO) { WatermarkImages.load(context, uri) }
                viewModel.onAction(
                    if (image != null) {
                        PageWorkbenchAction.SetWatermarkImage(image)
                    } else {
                        PageWorkbenchAction.WatermarkImageUnreadable
                    },
                )
            }
        }
    }
    WorkbenchContent(
        state = state,
        onAction = viewModel::onAction,
        pictureOf = viewModel::pagePicture,
        turns = viewModel::quarterTurnsShown,
        onBack = onBack,
        onOpenDocument = onOpenDocument,
        onOrganize = onOrganize,
        onSaveZip = {
            if (state.targetDocument() != null) {
                zipSaver.launch("pages-images.zip")
            } else {
                viewModel.onAction(PageWorkbenchAction.NeedOneFile)
            }
        },
        onPickImage = { imagePicker.launch("image/*") },
        modifier = modifier,
    )
}

@Composable
private fun WorkbenchContent(
    state: PageWorkbenchUiState,
    onAction: (PageWorkbenchAction) -> Unit,
    pictureOf: suspend (WorkbenchCell, Int) -> String?,
    turns: (WorkbenchCell) -> Int,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onOrganize: ((DocumentId) -> Unit)?,
    onSaveZip: () -> Unit,
    onPickImage: () -> Unit,
    modifier: Modifier,
) {
    var mode by rememberSaveable { mutableStateOf(PageMode.ORDER) }
    // The mode the screen shows follows the tab the view model holds, so a route that opens a stamping tool opens its mode.
    // The order tab is order; the stamps tab is page numbers, or the watermark when that is the mode chosen; the layout and scan tabs
    // are reached from Advanced, so they open the order mode.
    LaunchedEffect(state.tab) {
        mode = when (state.tab) {
            WorkbenchTab.ORDER -> PageMode.ORDER
            WorkbenchTab.STAMPS -> if (mode == PageMode.WATERMARK) PageMode.WATERMARK else PageMode.NUMBERS
            WorkbenchTab.LAYOUT, WorkbenchTab.SCAN -> PageMode.ORDER
        }
    }
    var confirmDiscard by remember { mutableStateOf(false) }
    // Leaving with changes asks first, as the organizer does: the grid and the forms are only in this screen until Run writes them.
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    // A write that is running is not left: leaving would cancel it part way. Stop ends it.
    val leave: () -> Unit = {
        when {
            state.busy -> Unit
            state.hasChanges -> confirmLeave = true
            else -> onBack()
        }
    }
    BackHandler(enabled = state.hasChanges || state.busy) { leave() }
    val first = state.pages.firstOrNull()
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(PageWorkbenchAction.Stop) },
    )
    val job: WorkbenchJob = when {
        state.failedWrite -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(PageWorkbenchAction.Run) },
        )

        working != null -> working

        state.resultDocumentId != null -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_workbench_done_title),
            whereItWent = stringResource(
                if (state.replaceInPlace && state.files.size == 1) {
                    R.string.os_feature_pagetools_impl_workbench_done_replaced
                } else {
                    R.string.os_feature_pagetools_impl_workbench_done_new
                },
            ),
            nextStep = stringResource(R.string.os_feature_pagetools_impl_workbench_open_result),
            onNextStep = { onOpenDocument(state.resultDocumentId.orEmpty()) },
        )

        state.doneCount != null -> WorkbenchJob.Done(
            title = pluralStringResource(
                R.plurals.os_feature_pagetools_impl_workbench_images_done,
                state.doneCount ?: 0,
                state.doneCount ?: 0,
            ),
            whereItWent = if (state.skippedCount > 0) {
                pluralStringResource(
                    R.plurals.os_feature_pagetools_impl_workbench_zip_done_skipped,
                    state.skippedCount,
                    state.skippedCount,
                )
            } else {
                stringResource(R.string.os_feature_pagetools_impl_workbench_zip_done)
            },
        )

        state.resultDocumentIds.isNotEmpty() -> WorkbenchJob.Done(
            title = pluralStringResource(
                R.plurals.os_feature_pagetools_impl_workbench_documents_made,
                state.resultDocumentIds.size,
                state.resultDocumentIds.size,
            ),
            whereItWent = stringResource(R.string.os_feature_pagetools_impl_workbench_done_new),
        )

        else -> WorkbenchJob.Ready
    }
    val runLabel = if (state.replaceInPlace && state.files.size == 1) {
        stringResource(R.string.os_feature_pagetools_impl_workbench_run_replace)
    } else {
        stringResource(R.string.os_feature_pagetools_impl_workbench_run)
    }

    OsWorkbench(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_title),
        onBack = leave,
        primaryLabel = runLabel,
        onPrimary = { onAction(PageWorkbenchAction.Run) },
        primaryEnabled = !state.busy && state.pages.isNotEmpty(),
        page = { WorkbenchDesk(state = state, first = first, pictureOf = pictureOf, turns = turns) },
        options = {
            WorkbenchOptions(
                state = state,
                mode = mode,
                onMode = { chosen ->
                    mode = chosen
                    onAction(PageWorkbenchAction.SetTab(if (chosen == PageMode.ORDER) WorkbenchTab.ORDER else WorkbenchTab.STAMPS))
                },
                onAction = onAction,
                onPickImage = onPickImage,
                onDiscardAsk = { confirmDiscard = true },
            )
        },
        modifier = modifier,
        meta = workbenchMeta(state),
        job = job,
        belowPage = if (state.pages.isNotEmpty()) {
            ({ PageStrip(state = state, onAction = onAction, pictureOf = pictureOf, turns = turns) })
        } else {
            null
        },
        advancedInside = listOf(
            stringResource(R.string.os_feature_pagetools_impl_workbench_tab_layout),
            stringResource(R.string.os_feature_pagetools_impl_workbench_adv_scan),
            stringResource(R.string.os_feature_pagetools_impl_workbench_adv_files),
        ),
        advanced = {
            WorkbenchAdvanced(state = state, mode = mode, onAction = onAction, onSaveZip = onSaveZip, onOrganize = onOrganize)
        },
    )

    if (confirmDiscard) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pagetools_impl_workbench_discard_title),
            consequence = stringResource(R.string.os_feature_pagetools_impl_workbench_discard_body),
            confirmLabel = stringResource(R.string.os_feature_pagetools_impl_workbench_discard),
            keepLabel = stringResource(R.string.os_feature_pagetools_impl_organize_keep_editing),
            onConfirm = {
                confirmDiscard = false
                onAction(PageWorkbenchAction.Discard)
            },
            onDismiss = { confirmDiscard = false },
        )
    }
    if (confirmLeave) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pagetools_impl_workbench_discard_title),
            consequence = stringResource(R.string.os_feature_pagetools_impl_workbench_discard_body),
            confirmLabel = stringResource(R.string.os_feature_pagetools_impl_workbench_discard),
            keepLabel = stringResource(R.string.os_feature_pagetools_impl_organize_keep_editing),
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
}

/** The meta line: the one document's title, or how many documents and pages the grid holds. */
@Composable
private fun workbenchMeta(state: PageWorkbenchUiState): String? {
    if (state.files.isEmpty()) return null
    if (state.files.size == 1) return state.files.first().title.ifEmpty { null }
    return pluralStringResource(
        R.plurals.os_feature_pagetools_impl_workbench_pages,
        state.pages.size,
        state.pages.size,
    )
}

/**
 * The desk: the first page of the result, with its stamps and watermark drawn where the run will write them. The cover shows when the
 * first page is the first page of its file; otherwise the paper shows. An empty grid says what to do.
 */
@Composable
private fun WorkbenchDesk(
    state: PageWorkbenchUiState,
    first: WorkbenchCell?,
    pictureOf: suspend (WorkbenchCell, Int) -> String?,
    turns: (WorkbenchCell) -> Int,
) {
    if (first == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_desk_empty),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        return
    }
    val preview = stampPreviewOf(
        // The desk shows what the run writes: the stamps of the current mode only, and the title the run gives the document.
        form = state.stampsApplied(),
        page = 1,
        // The footer's "of N" counts the pages the result has, which an N-up or booklet layout changes from the grid's count.
        pages = state.outputPageCount(),
        title = state.files.firstOrNull()?.title.orEmpty(),
    )
    // The first page is drawn from its file as the person has turned it; a blank page, or one whose file cannot be drawn, is paper.
    val picture by produceState<String?>(null, state.revision, first) {
        value = pictureOf(first, DESK_PICTURE_PX)
    }
    // The image watermark is decoded off the main thread, once per picture: every run writes it, on whichever tab is showing (A6-012).
    val watermark by produceState<ImageBitmap?>(initialValue = null, state.watermarkImage) {
        value = state.watermarkImage?.let { image -> withContext(Dispatchers.Default) { decodeWatermark(image.jpeg) } }
    }
    StampedDesk(
        thumbPath = picture,
        quarterTurns = turns(first),
        preview = preview,
        description = stringResource(R.string.os_feature_pagetools_impl_workbench_desk_description),
        modifier = Modifier.fillMaxSize(),
        watermarkPicture = watermark,
    )
}

/**
 * The page grid under the desk: each page a tile with its picture, tapped to choose it for the order actions (A6-010). Only the tiles on
 * screen are drawn, and each picture is drawn the first time its tile shows.
 */
@Composable
private fun PageStrip(
    state: PageWorkbenchUiState,
    onAction: (PageWorkbenchAction) -> Unit,
    pictureOf: suspend (WorkbenchCell, Int) -> String?,
    turns: (WorkbenchCell) -> Int,
) {
    LazyRow(
        Modifier.fillMaxWidth().height(PAGE_STRIP_HEIGHT),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        items(state.pages, key = { it.key }) { cell ->
            val picture by produceState<String?>(null, state.revision, cell) {
                value = pictureOf(cell, STRIP_PICTURE_PX)
            }
            val label = pageLabel(cell)
            val chosen = cell.key in state.selected
            PageTile(
                picture = picture,
                quarterTurns = turns(cell),
                number = if (cell.documentId == null) "" else "${cell.pageIndex + 1}",
                chosen = chosen,
                marked = false,
                modifier = Modifier
                    .size(width = PAGE_TILE_WIDTH, height = PAGE_TILE_HEIGHT)
                    .selectable(
                        selected = chosen,
                        onClick = {
                            onAction(
                                if (state.picked !=
                                    null
                                )
                                    PageWorkbenchAction.DropBefore(cell.key)
                                else
                                    PageWorkbenchAction.ToggleSelect(cell.key),
                            )
                        },
                    )
                    .semantics { contentDescription = label },
            )
        }
    }
}

/** The options sheet: the mode, the everyday fields and actions of that mode, Undo and Redo, and Discard changes while there are changes. */
@Composable
private fun ColumnScope.WorkbenchOptions(
    state: PageWorkbenchUiState,
    mode: PageMode,
    onMode: (PageMode) -> Unit,
    onAction: (PageWorkbenchAction) -> Unit,
    onPickImage: () -> Unit,
    onDiscardAsk: () -> Unit,
) {
    OsSegmentedControl(
        options = PageMode.entries,
        selected = mode,
        onSelect = onMode,
        label = { stringResource(modeLabelRes(it)) },
    )
    when (mode) {
        PageMode.ORDER -> OrderOptions(state = state, onAction = onAction)
        PageMode.NUMBERS -> NumberOptions(state = state, onAction = onAction)
        PageMode.WATERMARK -> WatermarkOptions(state = state, onAction = onAction, onPickImage = onPickImage)
    }
    if (state.hasChanges) {
        // Only while there are changes, and it asks first (R.2): the grid and the forms cannot come back once thrown away.
        OsTextButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_discard),
            onClick = onDiscardAsk,
            enabled = !state.busy,
        )
    }
    if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
}

/** The order mode: the order actions on the chosen pages (or all of them), and the one-page actions when one page is chosen. */
@Composable
private fun ColumnScope.OrderOptions(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_order_hint))
    // The run on this tab writes the stamps and the watermark set on the other tabs too, so the tab says so (A6-012, A6b-021).
    alsoWritesOf(state)?.let { PdfIntro(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_reverse),
            onClick = { onAction(PageWorkbenchAction.Reverse) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_sort),
            onClick = { onAction(PageWorkbenchAction.SortByOrigin) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_halves),
            onClick = { onAction(PageWorkbenchAction.Split(2, 1, rightToLeft = false)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_grid),
            onClick = { onAction(PageWorkbenchAction.Split(2, 2, rightToLeft = false)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        val firstTwo = state.files.map { it.documentId }.take(2)
        if (firstTwo.size == 2) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_interleave),
                onClick = { onAction(PageWorkbenchAction.Interleave(firstTwo[0], firstTwo[1], reverseSecond = false)) },
            )
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_reverse_backs),
                onClick = { onAction(PageWorkbenchAction.Interleave(firstTwo[0], firstTwo[1], reverseSecond = true)) },
            )
        }
    }
    if (state.selected.isNotEmpty()) {
        PdfIntro(pluralStringResource(R.plurals.os_feature_pagetools_impl_workbench_selected, state.selected.size, state.selected.size))
    }
    val single = state.selected.singleOrNull()
    // Rotate and Remove act on the whole selection: the first chosen tile names it (A6-014).
    val chosen = state.selected.firstOrNull()
    if (single != null || chosen != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (single != null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_earlier),
                    onClick = { onAction(PageWorkbenchAction.MovePage(single, -1)) },
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_later),
                    onClick = { onAction(PageWorkbenchAction.MovePage(single, 1)) },
                )
            }
            if (chosen != null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_rotate),
                    onClick = { onAction(PageWorkbenchAction.RotatePage(chosen, 1)) },
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_page),
                    onClick = { onAction(PageWorkbenchAction.RemovePage(chosen)) },
                )
            }
            if (state.picked != null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_cancel_move),
                    onClick = { onAction(PageWorkbenchAction.CancelPick) },
                )
            } else if (single != null) {
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_pick),
                    onClick = { onAction(PageWorkbenchAction.PickUp(single)) },
                )
            }
        }
    }
    if (state.picked != null) PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_drop_here))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_undo),
            onClick = { onAction(PageWorkbenchAction.Undo) },
            enabled = state.undoSteps > 0,
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_redo),
            onClick = { onAction(PageWorkbenchAction.Redo) },
            enabled = state.redoSteps > 0,
        )
        if (state.selected.isNotEmpty()) {
            OsTextButton(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_clear),
                onClick = { onAction(PageWorkbenchAction.ClearSelection) },
            )
        }
    }
}

/**
 * The stamps and watermark a run on the Order tab writes as well, named for the line on that tab, or null when there are none. Stamps set
 * on another tab are written on every run (A6-012), so the person sees them before they run.
 */
@Composable
private fun alsoWritesOf(state: PageWorkbenchUiState): String? {
    val form = state.stampsApplied()
    val parts = buildList {
        if (form.headerText.isNotBlank()) add(stringResource(R.string.os_feature_pagetools_impl_workbench_also_header))
        if (form.footerText.isNotBlank()) add(stringResource(R.string.os_feature_pagetools_impl_workbench_also_footer))
        if (form.batesOn) add(stringResource(R.string.os_feature_pagetools_impl_workbench_also_bates))
        if (form.exhibitOn) add(stringResource(R.string.os_feature_pagetools_impl_workbench_also_exhibit))
        if (state.watermarkImage != null || form.watermarkText.isNotBlank()) {
            add(stringResource(R.string.os_feature_pagetools_impl_workbench_also_watermark))
        }
    }
    if (parts.isEmpty()) return null
    return stringResource(R.string.os_feature_pagetools_impl_workbench_also_writes, parts.joinToString(", "))
}

/** The numbering mode: the footer line, and whether pages get Bates numbers. The header and the rest sit under Advanced. */
@Composable
private fun ColumnScope.NumberOptions(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.stamps
    // Opening this tab writes nothing: the footer is written only once the switch is on, and it starts from the usual page numbers (A6b-021).
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_footer_switch),
        checked = form.footerText.isNotBlank(),
        onCheckedChange = { on -> onAction(PageWorkbenchAction.EditStamps(form.copy(footerText = if (on) DEFAULT_FOOTER else ""))) },
    )
    // The footer is a template: its tokens show as labelled chips, never braces (the R.13b rule the naming template follows).
    val choices = footerTokenChoices()
    TemplateTokenField(
        value = form.footerText,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(footerText = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_footer),
        choices = choices,
    )
    TemplateTokenChips(
        choices = choices,
        onInsert = { token -> onAction(PageWorkbenchAction.EditStamps(form.copy(footerText = form.footerText + token))) },
        modifier = Modifier.padding(top = 8.dp),
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_bates),
        checked = form.batesOn,
        onCheckedChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesOn = it))) },
    )
}

/** The tokens a footer can hold, each with the name the chip shows. */
@Composable
private fun footerTokenChoices(): List<TemplateTokenChoice> = listOf(
    TemplateTokenChoice(name = "page", label = stringResource(R.string.os_feature_pagetools_impl_token_page)),
    TemplateTokenChoice(name = "pages", label = stringResource(R.string.os_feature_pagetools_impl_token_pages)),
    TemplateTokenChoice(name = "title", label = stringResource(R.string.os_feature_pagetools_impl_token_title)),
    TemplateTokenChoice(name = "date", label = stringResource(R.string.os_feature_pagetools_impl_token_date)),
)

/** The watermark mode: the text, or an image chosen from the device. Opacity, angle and placement sit under Advanced. */
@Composable
private fun ColumnScope.WatermarkOptions(
    state: PageWorkbenchUiState,
    onAction: (PageWorkbenchAction) -> Unit,
    onPickImage: () -> Unit,
) {
    val form = state.stamps
    PdfTextField(
        value = form.watermarkText,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkText = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_watermark),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_image_watermark),
            onClick = onPickImage,
        )
        if (state.watermarkImage != null) {
            OsTextButton(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_image_clear),
                onClick = { onAction(PageWorkbenchAction.SetWatermarkImage(null)) },
            )
        }
    }
}

/**
 * Advanced: the mode's own extra fields first, then the layout, the scan and crop, and the documents and blank pages. Organise pages for
 * the one document is the first row, when the workbench can open it.
 */
@Composable
private fun ColumnScope.WorkbenchAdvanced(
    state: PageWorkbenchUiState,
    mode: PageMode,
    onAction: (PageWorkbenchAction) -> Unit,
    onSaveZip: () -> Unit,
    onOrganize: ((DocumentId) -> Unit)?,
) {
    val single = state.files.singleOrNull()
    if (onOrganize != null && single != null) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_adv_organise),
            onClick = { onOrganize(single.documentId) },
            modifier = Modifier.fillMaxWidth(),
        )
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_adv_organise_note))
    }
    when (mode) {
        PageMode.ORDER -> Unit
        PageMode.NUMBERS -> NumberExtras(state = state, onAction = onAction)
        PageMode.WATERMARK -> WatermarkExtras(state = state, onAction = onAction)
    }
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_workbench_tab_layout))
    LayoutExtras(state = state, onAction = onAction)
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_workbench_adv_scan))
    ScanExtras(state = state, onAction = onAction, onSaveZip = onSaveZip)
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_workbench_adv_files))
    FileExtras(state = state, onAction = onAction)
}

/** The numbering fields that are not in the everyday choices: the header, the Bates numbers, exhibit labels, the margin and the font. */
@Composable
private fun ColumnScope.NumberExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.stamps
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_workbench_stamps_header))
    PdfTextField(
        value = form.headerText,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(headerText = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_header),
    )
    if (form.batesOn) {
        PdfTextField(
            value = form.batesPrefix,
            onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesPrefix = it))) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_prefix),
        )
        PdfTextField(
            value = form.batesStart,
            onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesStart = it))) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_start),
        )
        PdfTextField(
            value = form.batesDigits,
            onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(batesDigits = it))) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_bates_digits),
        )
    }
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit),
        checked = form.exhibitOn,
        onCheckedChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitOn = it))) },
    )
    if (form.exhibitOn) {
        PdfTextField(
            value = form.exhibitPrefix,
            onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitPrefix = it))) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit_prefix),
        )
        OsSwitchRow(
            title = stringResource(R.string.os_feature_pagetools_impl_workbench_exhibit_numbers),
            checked = form.exhibitNumbers,
            onCheckedChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(exhibitNumbers = it))) },
        )
    }
    PdfTextField(
        value = form.marginText,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(marginText = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_margin),
    )
    Text(
        text = stringResource(R.string.os_feature_pagetools_impl_workbench_font),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (font in StampFont.entries) {
            OsChip(
                text = stringResource(fontLabel(font)),
                onClick = { onAction(PageWorkbenchAction.EditStamps(form.copy(font = font))) },
                selected = form.font == font,
            )
        }
    }
}

/** The watermark fields that are not in the everyday choices: the opacity, the angle, the placement and the image's width. */
@Composable
private fun ColumnScope.WatermarkExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.stamps
    OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_workbench_watermark_header))
    PdfTextField(
        value = form.watermarkOpacity,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkOpacity = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_opacity),
    )
    PdfTextField(
        value = form.watermarkAngle,
        onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkAngle = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_angle),
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_over),
        checked = form.watermarkOverContent,
        onCheckedChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkOverContent = it))) },
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_tiled),
        checked = form.watermarkTiled,
        onCheckedChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkTiled = it))) },
    )
    if (state.watermarkImage != null) {
        PdfTextField(
            value = form.watermarkImageWidth,
            onValueChange = { onAction(PageWorkbenchAction.EditStamps(form.copy(watermarkImageWidth = it))) },
            label = stringResource(R.string.os_feature_pagetools_impl_workbench_image_width),
        )
    }
}

/** The layout: one per page, N-up or booklet, and an overlay page from another file (the one-per-page layout only). */
@Composable
private fun ColumnScope.LayoutExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    val form = state.layout
    OsSegmentedControl(
        options = WorkbenchLayoutMode.entries,
        selected = form.mode,
        onSelect = { onAction(PageWorkbenchAction.EditLayout(form.copy(mode = it))) },
        label = { stringResource(layoutLabelRes(it)) },
    )
    when (form.mode) {
        WorkbenchLayoutMode.PAGES -> {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OsChip(
                    text = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay_none),
                    onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayDocumentId = null))) },
                    selected = form.overlayDocumentId == null,
                )
                for (file in state.files) {
                    OsChip(
                        text = file.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) },
                        onClick = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayDocumentId = file.documentId))) },
                        selected = form.overlayDocumentId == file.documentId,
                    )
                }
            }
            if (form.overlayDocumentId != null) {
                PdfTextField(
                    value = form.overlayPage,
                    onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayPage = it))) },
                    label = stringResource(R.string.os_feature_pagetools_impl_workbench_overlay_page),
                )
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_pagetools_impl_workbench_underneath),
                    checked = form.overlayUnderneath,
                    onCheckedChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(overlayUnderneath = it))) },
                )
            }
        }

        WorkbenchLayoutMode.NUP -> {
            PdfTextField(
                value = form.columns,
                onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(columns = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_columns),
            )
            PdfTextField(
                value = form.rows,
                onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(rows = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_rows),
            )
        }

        WorkbenchLayoutMode.BOOKLET -> {
            PdfTextField(
                value = form.pagesPerSignature,
                onValueChange = { onAction(PageWorkbenchAction.EditLayout(form.copy(pagesPerSignature = it))) },
                label = stringResource(R.string.os_feature_pagetools_impl_workbench_signature),
            )
        }
    }
}

/** The scan: the resolution, straightening, the text layer, the pictures, the ZIP of images and the removal of images, plus the crop. */
@Composable
private fun ColumnScope.ScanExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit, onSaveZip: () -> Unit) {
    val form = state.scan
    PdfTextField(
        value = form.dpi,
        onValueChange = { onAction(PageWorkbenchAction.EditScan(form.copy(dpi = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_dpi),
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_deskew),
        checked = form.deskew,
        onCheckedChange = { onAction(PageWorkbenchAction.EditScan(form.copy(deskew = it))) },
    )
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_workbench_ocr),
        checked = form.ocr,
        onCheckedChange = { onAction(PageWorkbenchAction.EditScan(form.copy(ocr = it))) },
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_workbench_rasterize),
        onClick = { onAction(PageWorkbenchAction.Rasterize) },
        enabled = !state.busy && state.pages.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_workbench_extract),
        onClick = onSaveZip,
        enabled = !state.busy && state.pages.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_images),
        onClick = { onAction(PageWorkbenchAction.RemoveImages) },
        enabled = !state.busy && state.pages.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        text = stringResource(R.string.os_feature_pagetools_impl_workbench_crop),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
    val crop = state.crop
    PdfTextField(
        value = crop.left,
        onValueChange = { onAction(PageWorkbenchAction.EditCrop(crop.copy(left = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_left),
    )
    PdfTextField(
        value = crop.bottom,
        onValueChange = { onAction(PageWorkbenchAction.EditCrop(crop.copy(bottom = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_bottom),
    )
    PdfTextField(
        value = crop.right,
        onValueChange = { onAction(PageWorkbenchAction.EditCrop(crop.copy(right = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_right),
    )
    PdfTextField(
        value = crop.top,
        onValueChange = { onAction(PageWorkbenchAction.EditCrop(crop.copy(top = it))) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_crop_top),
    )
}

/**
 * The documents in the grid and the blank-page tools: the library's PDFs as chips (a tap adds or removes one), the replacement switch
 * for one document, the page selection, and the blank and separator actions.
 */
@Composable
private fun ColumnScope.FileExtras(state: PageWorkbenchUiState, onAction: (PageWorkbenchAction) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (document in state.library) {
            val inGrid = state.files.any { it.documentId == document.id }
            OsChip(
                text = document.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) },
                onClick = {
                    onAction(
                        if (inGrid) PageWorkbenchAction.RemoveFile(document.id) else PageWorkbenchAction.AddFile(document.id),
                    )
                },
                selected = inGrid,
            )
        }
    }
    // A protected document asks for its password here, where its chip was tapped; the pages come in once it opens.
    state.pendingUnlock?.let { locked ->
        PasswordGate(
            status = if (state.wrongPassword) OrganizeStatus.WRONG_PASSWORD else OrganizeStatus.PASSWORD_REQUIRED,
            onOpen = { onAction(PageWorkbenchAction.Unlock(locked, it)) },
        )
    }
    if (state.files.isEmpty()) {
        PdfIntro(stringResource(R.string.os_feature_pagetools_impl_workbench_no_files))
    }
    for (file in state.files) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                text = "${file.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) }}, " +
                    pluralStringResource(R.plurals.os_feature_pagetools_impl_workbench_pages, file.pageCount, file.pageCount),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_file),
                onClick = { onAction(PageWorkbenchAction.RemoveFile(file.documentId)) },
            )
        }
    }
    if (state.files.size == 1) {
        OsSwitchRow(
            title = stringResource(R.string.os_feature_pagetools_impl_workbench_replace),
            checked = state.replaceInPlace,
            onCheckedChange = { onAction(PageWorkbenchAction.SetReplaceInPlace(it)) },
        )
    }
    PdfTextField(
        value = state.rangeText,
        onValueChange = { onAction(PageWorkbenchAction.SelectRange(it)) },
        label = stringResource(R.string.os_feature_pagetools_impl_workbench_range_label),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_find_blanks),
            onClick = { onAction(PageWorkbenchAction.Classify(detectSeparators = false)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_find_separators),
            onClick = { onAction(PageWorkbenchAction.Classify(detectSeparators = true)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_remove_blanks),
            onClick = { onAction(PageWorkbenchAction.RemoveBlankPages) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_split_blanks),
            onClick = { onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.BLANK, keepSeparator = false)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_workbench_split_separators),
            onClick = { onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.SEPARATOR, keepSeparator = true)) },
            enabled = !state.busy && state.pages.isNotEmpty(),
        )
    }
}

/** The label of one grid tile: its file's title and page number (1-based), or "blank", with its part or turn shown. */
@Composable
private fun pageLabel(cell: WorkbenchCell): String {
    val blank = stringResource(R.string.os_feature_pagetools_impl_workbench_blank_page)
    if (cell.documentId == null) return blank
    val part = cell.part?.let { " ${it.column + 1}.${it.row + 1}" }.orEmpty()
    return "${cell.title.ifEmpty { stringResource(R.string.os_feature_pagetools_impl_workbench_untitled) }} ${cell.pageIndex + 1}$part"
}

private fun modeLabelRes(mode: PageMode): Int = when (mode) {
    PageMode.ORDER -> R.string.os_feature_pagetools_impl_workbench_tab_order
    PageMode.NUMBERS -> R.string.os_feature_pagetools_impl_workbench_mode_numbers
    PageMode.WATERMARK -> R.string.os_feature_pagetools_impl_workbench_mode_watermark
}

private fun layoutLabelRes(mode: WorkbenchLayoutMode): Int = when (mode) {
    WorkbenchLayoutMode.PAGES -> R.string.os_feature_pagetools_impl_workbench_layout_pages
    WorkbenchLayoutMode.NUP -> R.string.os_feature_pagetools_impl_workbench_layout_nup
    WorkbenchLayoutMode.BOOKLET -> R.string.os_feature_pagetools_impl_workbench_layout_booklet
}

private fun fontLabel(font: StampFont): Int = when (font) {
    StampFont.HELVETICA -> R.string.os_feature_pagetools_impl_workbench_font_helvetica
    StampFont.TIMES -> R.string.os_feature_pagetools_impl_workbench_font_times
    StampFont.COURIER -> R.string.os_feature_pagetools_impl_workbench_font_courier
}

private val PAGE_STRIP_HEIGHT = 72.dp
private val PAGE_TILE_WIDTH = 48.dp
private val PAGE_TILE_HEIGHT = 60.dp

/** The image watermark decoded for the desk, or null when the picture does not decode. */
private fun decodeWatermark(jpeg: ByteArray): ImageBitmap? = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap()
