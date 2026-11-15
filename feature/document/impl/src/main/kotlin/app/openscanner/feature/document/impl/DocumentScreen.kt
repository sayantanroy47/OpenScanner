// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberStandardBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsLoadingGate
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.glass.glassSource
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.StorageBreakdown
import app.openscanner.core.navigation.DoMoreOffer
import app.openscanner.core.ui.DoMoreSheet
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.launch

/**
 * The document screen (FR-EDT-008, FR-LIB-005; Milestone R D2, "the pages are the screen").
 *
 * The document opens on its pages: one large page at a time with a filmstrip under it, or the grid of all of them (a toggle the
 * person's choice is remembered for). The text, the details and the proactive panels sit in one pull-up sheet, and the floating bar
 * holds Share, Edit, Text and Do more. Each action has one home: Rename is the title, Delete is the overflow (and the page Delete
 * is on the selection bar), and Edit is the bar.
 *
 * The ViewModel is injected and the document id travels in `CreationExtras` (1.1-19 step 5): see [DocumentViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: () -> Unit = {},
    /**
     * Opens the editor on a page. It carries the page id, because `EditorRoute` requires one: the screen is the only thing that knows
     * which page the user is looking at.
     */
    onEdit: (pageId: String) -> Unit = {},
    /** Opens the page viewer on a page, where its text can be selected and corrected (M1 1.8-09). */
    onReadText: (pageId: String) -> Unit = {},
    /** Brings pictures or files in as more pages of this document (M1 1.12-01, FR-EDT-008). */
    onInsertFile: () -> Unit = {},
    /** Opens the passport and ID photo maker on a page (M1 1.20-02, FR-EDT-020). */
    onMakeIdPhoto: (pageId: String) -> Unit = {},
    /** Opens the table of a page as cells to read and correct (M1 1.22-02). */
    onOpenTable: (pageId: String) -> Unit = {},
    /** Opens the check of an evidence document's record (M1 1.23-04). */
    onVerify: () -> Unit = {},
    /** More pages from the camera, from the "Add pages" overflow item and tile. */
    onAddPages: () -> Unit = {},
    /** Opens the document's notes, voice notes and linked documents, from the overflow (M2 6.6, FR-LIB-014). */
    onOpenNotes: (DocumentId) -> Unit = {},
    /** The document's files by kind, read when the Details tab opens (M2 6.6, FR-LIB-013). */
    breakdownOf: suspend (DocumentId) -> StorageBreakdown = { StorageBreakdown.Empty },
    /** Opens another document, from the To do tab's linked and duplicate lists (M6 6.3). */
    onOpenDocument: (String) -> Unit = {},
    undoHost: UndoHost? = null,
    /** Puts the document in a folder, from the overflow's Move to folder (Milestone R, R.fix1); null leaves the item out. */
    documentFolders: DocumentFolders? = null,
    /** What Do more offers for this document, or null while it is being worked out. */
    doMore: DoMoreOffer? = null,
    /** Opens the screen a chosen tool goes to. */
    onOpenTool: (NavKey) -> Unit = {},
    /** Opens the full list of tools, from the Do more sheet. */
    onAllTools: () -> Unit = {},
    /** Opens the document's version history, from Advanced in the Details tab. */
    onOpenVersions: (DocumentId) -> Unit = {},
    /** Searches this document: the page the person is on and the words, which open the page viewer with the matches (Milestone R D2). */
    onSearch: (pageId: String, query: String) -> Unit = { _, _ -> },
    /** How the pages are shown: the large page with the filmstrip, or the grid. */
    layout: DocumentLayout = DocumentLayout.PAGES,
    /** Remembers the layout the person picks, per install (Milestone R D9). */
    onLayoutChange: (DocumentLayout) -> Unit = {},
    /** Opens the reading languages in Settings, for a page in a language this phone has no reading for (round 4, O2). */
    onOpenLanguages: () -> Unit = {},
) {
    val viewModel = osAssistedViewModel<DocumentViewModel>(
        key = "document-${documentId.value}",
        extras = documentId.asCreationExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val document = state.document
    val currentPage = state.pages.getOrNull(state.currentPageIndex)
    // The page on screen survives process death (A8-019): its id is kept with the screen's saved state, and a restored screen opens
    // on that page. The id is read once, at the first composition, before this screen writes its own page into the saved state.
    var keptPageId by rememberSaveable { mutableStateOf<String?>(null) }
    val restoredPageId = remember { keptPageId }
    LaunchedEffect(state.loading) {
        val wanted = restoredPageId ?: return@LaunchedEffect
        if (state.loading) return@LaunchedEffect
        val index = state.pages.indexOfFirst { it.id.value == wanted }
        if (index > 0 && index != state.currentPageIndex) viewModel.onAction(DocumentAction.GoToPage(index))
    }
    LaunchedEffect(currentPage?.id) { keptPageId = currentPage?.id?.value }
    var sheetTab by remember { mutableStateOf(DocumentSheetTab.TEXT) }
    // The document's files by kind, read when the Details tab shows, so the figures are what is on disk now.
    val storage by produceState<StorageBreakdown?>(
        initialValue = null,
        documentId,
        sheetTab,
    ) {
        value = if (sheetTab == DocumentSheetTab.DETAILS) breakdownOf(documentId) else null
    }

    // The words of each notice (the plurals included) are resolved from these resources. `LocalResources` so a configuration change
    // invalidates the reader (LocalContextResourcesRead).
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val noTextMessage = stringResource(R.string.os_feature_document_impl_copy_no_text)
    val copiedMessage = stringResource(R.string.os_feature_document_impl_copy_done)
    val noContactsMessage = stringResource(R.string.os_feature_document_impl_contact_no_app)
    val trashedMessage = stringResource(R.string.os_feature_document_impl_trashed)
    val trashFailedMessage = stringResource(R.string.os_feature_document_impl_trash_failed)
    val undoFailedMessage = stringResource(R.string.os_feature_document_impl_undo_failed)
    // A deleted document goes to Trash, and the screen closes, only once Trash has answered: the message says "In Trash" only when
    // that is true, and a failed move leaves the person on the document with the reason (A8b-018). The undo is offered on the
    // screen behind (FR-UX-005).
    val trashWithUndo: () -> Unit = {
        scope.launch {
            if (viewModel.trashDocument().isSuccess) {
                undoHost?.showUndo(trashedMessage, undoLabel) {
                    // An undo that did not bring the document back says so, rather than reading as done (A8b-019).
                    if (!viewModel.restoreFromTrash().isSuccess) undoHost?.show(undoFailedMessage)
                }
                onBack()
            } else {
                undoHost?.show(trashFailedMessage)
            }
        }
    }

    val glass = rememberGlassState()
    // The page's recognised text, re-read whenever the page or its text changes (the Text tab and the Searchable chip).
    val pageText by produceState<String?>(
        null,
        currentPage?.id,
        currentPage?.recipe,
        document?.processingState,
        currentPage?.let { state.unreadScripts[it.id] },
    ) {
        // Cleared first: produceState keeps the old value until the new one is read, so a turned page showed the last page's words
        // under its own number while its text was being read.
        value = null
        value = if (currentPage == null) null else viewModel.currentPageText()
    }
    val copyText: () -> Unit = {
        scope.launch {
            val text = viewModel.currentPageText()
            if (text.isBlank()) {
                undoHost?.show(noTextMessage)
            } else {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("OpenScanner", text)))
                undoHost?.show(copiedMessage)
            }
        }
    }

    // The pull-up sheet: closed to a peek of its tab row, opened to whichever tab was asked for.
    val sheetState = rememberStandardBottomSheetState(
        initialValue = SheetValue.PartiallyExpanded,
        skipHiddenState = true,
    )
    val scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState)
    // The sheet's peek and the room the pages keep for the floating bar both stand above the navigation bar, so the sheet's tab row
    // and the bar never sit on it (the Scaffold does not inset them). The peek is the tab row as the sheet measured it, so a large font
    // keeps the whole row above the bar. What the closed sheet holds below its tabs lies behind the navigation bar, and a strip of the
    // sheet's colour is drawn over it there (below), so no text shows through the keys (D5-003, D5-038).
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var peekContent by remember { mutableStateOf(SHEET_PEEK_CONTENT) }
    val peekAboveBar = SHEET_HANDLE + peekContent
    val sheetPeek = peekAboveBar + navBottom
    // The Scaffold pads its content by the whole peek (bar included) already, so the pages keep only the floating bar's room. Adding
    // the peek again, as before, kept 156 dp too many: the page shrank to a stamp over an empty band and the bar floated mid-screen.
    val pagesReserve = FLOATING_ROOM
    val openSheet: (DocumentSheetTab) -> Unit = { tab ->
        sheetTab = tab
        scope.launch { sheetState.expand() }
    }
    val sheetOpen = sheetState.currentValue == SheetValue.Expanded
    var searchOpen by remember { mutableStateOf(false) }
    var folderSheetOpen by remember { mutableStateOf(false) }
    var doMoreOpen by remember { mutableStateOf(false) }
    val splitTitle = stringResource(R.string.os_feature_document_impl_split_part_title)
    val contactNoApp = noContactsMessage

    Box(modifier.fillMaxSize()) {
        BottomSheetScaffold(
            sheetContent = {
                DocumentSheet(
                    tab = sheetTab,
                    onTab = openSheet,
                    documentId = documentId,
                    document = document,
                    pageNumber = state.currentPageIndex + 1,
                    pageText = pageText,
                    unreadScript = currentPage?.let { state.unreadScripts[it.id] },
                    onOpenLanguages = onOpenLanguages,
                    onCopyText = copyText,
                    onReadText = { currentPage?.let { onReadText(it.id.value) } },
                    storage = storage,
                    extracted = state.extractedFields,
                    onOpenPage = { index ->
                        viewModel.onAction(DocumentAction.GoToPage(index))
                        scope.launch { sheetState.partialExpand() }
                    },
                    customFields = state.customFields,
                    customValues = state.customValues,
                    onSaveField = { fieldId, value -> viewModel.onAction(DocumentAction.SaveField(fieldId, value)) },
                    onClearField = { fieldId -> viewModel.onAction(DocumentAction.ClearField(fieldId)) },
                    onColor = { viewModel.onAction(DocumentAction.SetColor(it)) },
                    onFields = { viewModel.onAction(DocumentAction.ShowFields) },
                    onOpenVersions = { onOpenVersions(documentId) },
                    onOpenDocument = { target -> onOpenDocument(target.value) },
                    onMessage = { message -> undoHost?.show(message) },
                    onPeekContent = { peekContent = it },
                )
            },
            modifier = Modifier.fillMaxSize(),
            scaffoldState = scaffoldState,
            sheetPeekHeight = sheetPeek,
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .glassSource(glass),
            ) {
                // The top bar sits under the status bar, as the Library's and the search's do (the Scaffold's padding does not inset it).
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    if (state.selectionMode) {
                        SelectionTopRow(
                            count = state.selected.size,
                            onClear = { viewModel.onAction(DocumentAction.ClearSelection) },
                            onSelectAll = { viewModel.onAction(DocumentAction.SelectAll) },
                        )
                    } else {
                        DocumentHeader(
                            document = document,
                            pageCount = state.pages.size,
                            layout = layout,
                            searchable = state.searchable,
                            needsLanguage = state.needsLanguage,
                            onOpenLanguages = onOpenLanguages,
                            processing = document?.processingState ?: ProcessingState.IDLE,
                            onRetry = { viewModel.onAction(DocumentAction.RetryProcessing) },
                            evidence = document?.docType == DocumentType.EVIDENCE,
                            table = document?.docType == DocumentType.TABLE && currentPage != null,
                            onBack = onBack,
                            onRename = { viewModel.onAction(DocumentAction.ShowRename) },
                            onLayoutChange = onLayoutChange,
                            onSearch = { searchOpen = true },
                            onVerify = onVerify,
                            onOpenTable = { currentPage?.let { onOpenTable(it.id.value) } },
                            overflow = {
                                OsMenuButton(contentDescription = stringResource(R.string.os_feature_document_impl_cd_more_actions)) {
                                    OsMenuItem(
                                        label = stringResource(R.string.os_feature_document_impl_add_pages),
                                        onClick = onAddPages,
                                    )
                                    OsMenuItem(
                                        label = stringResource(R.string.os_feature_document_impl_action_insert_file),
                                        onClick = onInsertFile,
                                    )
                                    if (state.pages.isNotEmpty()) {
                                        OsMenuItem(
                                            label = stringResource(R.string.os_feature_document_impl_merge_documents),
                                            onClick = { viewModel.onAction(DocumentAction.ShowMove(merge = true)) },
                                        )
                                    }
                                    if ((document?.pageCount ?: 0) > 2) {
                                        OsMenuItem(
                                            label = stringResource(R.string.os_feature_document_impl_split_at_separators),
                                            onClick = { viewModel.onAction(DocumentAction.SplitAtSeparators(splitTitle)) },
                                            // Off while a cut runs, so a second one cannot start on the same document.
                                            enabled = !state.splitting,
                                        )
                                    }
                                    val fieldsLabel = when (document?.docType) {
                                        DocumentType.BUSINESS_CARD -> R.string.os_feature_document_impl_contact_details
                                        DocumentType.PASSPORT -> R.string.os_feature_document_impl_passport_details
                                        else -> null
                                    }
                                    if (fieldsLabel != null) {
                                        OsMenuItem(
                                            label = stringResource(fieldsLabel),
                                            onClick = { viewModel.onAction(DocumentAction.ShowFields) },
                                        )
                                    }
                                    document?.let { current ->
                                        OsMenuItem(
                                            label = stringResource(R.string.os_feature_document_impl_action_notes),
                                            onClick = { onOpenNotes(current.id) },
                                        )
                                    }
                                    if (documentFolders != null && document != null) {
                                        OsMenuItem(
                                            label = stringResource(R.string.os_feature_document_impl_action_move_to_folder),
                                            onClick = { folderSheetOpen = true },
                                        )
                                    }
                                    OsMenuItem(
                                        label = stringResource(R.string.os_feature_document_impl_delete_document),
                                        onClick = trashWithUndo,
                                        danger = true,
                                    )
                                }
                            },
                        )
                    }

                    OsLoadingGate(
                        loading = state.loading,
                        skeleton = { OsSkeletonPageStack(modifier = Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 12.dp)) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        loadingLabel = stringResource(R.string.os_feature_document_impl_loading),
                    ) {
                        when {
                            state.pages.isEmpty() -> Box(
                                Modifier
                                    .fillMaxSize()
                                    .padding(bottom = pagesReserve),
                                contentAlignment = Alignment.Center,
                            ) {
                                // A document that is no longer in the library (deleted, or trashed, while this screen was open, as in the
                                // library's detail pane) is said so; it is not called an empty document that can be captured into.
                                val gone = document == null
                                OsEmptyState(
                                    title = stringResource(
                                        if (gone) {
                                            R.string.os_feature_document_impl_pdf_copy_gone_title
                                        } else {
                                            R.string.os_feature_document_impl_empty_title
                                        },
                                    ),
                                    art = PaperCutArt.PAGE,
                                    message = stringResource(
                                        if (gone) {
                                            R.string.os_feature_document_impl_pdf_copy_gone_reason
                                        } else {
                                            R.string.os_feature_document_impl_empty_message
                                        },
                                    ),
                                )
                            }

                            layout == DocumentLayout.GRID -> DocumentGrid(
                                documentId = documentId.value,
                                pages = state.pages,
                                currentIndex = state.currentPageIndex,
                                selected = state.selected,
                                retake = state.retake,
                                selectionMode = state.selectionMode,
                                onGoTo = { index -> viewModel.onAction(DocumentAction.GoToPage(index)) },
                                onEdit = onEdit,
                                onToggle = { id -> viewModel.onAction(DocumentAction.ToggleSelection(id)) },
                                onMove = { id, delta -> viewModel.onAction(DocumentAction.MovePage(id, delta)) },
                                onRotate = { id -> viewModel.onAction(DocumentAction.RotatePage(id, 90)) },
                                onAddPages = onAddPages,
                                bottomPadding = pagesReserve,
                            )

                            // The filmstrip stands on the pages' reserve, so the floating bar sits below it and never covers it.
                            else -> Column(
                                Modifier
                                    .fillMaxSize()
                                    .padding(bottom = pagesReserve),
                            ) {
                                DocumentPages(
                                    documentId = documentId.value,
                                    pages = state.pages,
                                    currentIndex = state.currentPageIndex,
                                    onPageSettled = { index -> viewModel.onAction(DocumentAction.GoToPage(index)) },
                                    onEdit = onEdit,
                                    modifier = Modifier.weight(1f),
                                )
                                DocumentFilmstrip(
                                    pages = state.pages,
                                    currentIndex = state.currentPageIndex,
                                    selected = state.selected,
                                    onGoTo = { index -> viewModel.onAction(DocumentAction.GoToPage(index)) },
                                    onToggle = { id -> viewModel.onAction(DocumentAction.ToggleSelection(id)) },
                                    onMove = { id, delta -> viewModel.onAction(DocumentAction.MovePage(id, delta)) },
                                    onRotate = { id -> viewModel.onAction(DocumentAction.RotatePage(id, 90)) },
                                )
                            }
                        }
                    }
                }

                // The floating bar sits above the sheet's peek, and gives way while the sheet is open, so the two never overlap.
                if (state.selectionMode) {
                    SelectionBar(
                        state = state,
                        glass = glass,
                        onAction = viewModel::onAction,
                        onMakeIdPhoto = onMakeIdPhoto,
                        // In the Scaffold's padding, which already stands on the peek and the navigation bar: only the gap is added.
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                } else if (currentPage != null && !sheetOpen) {
                    DocumentActionBar(
                        glass = glass,
                        onShare = onShare,
                        onEdit = { onEdit(currentPage.id.value) },
                        onText = { openSheet(DocumentSheetTab.TEXT) },
                        onDoMore = { doMoreOpen = true },
                        // In the Scaffold's padding, which already stands on the peek and the navigation bar: only the gap is added.
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
            }
        }
        // The navigation bar's own strip in the sheet's colour, over the sheet: the three-button bar is see-through, and the closed sheet's
        // content under its tabs (the Text tab's heading and Copy all) showed through the keys (D5-003). The open sheet pads its end for
        // the bar, so nothing it holds is hidden by this.
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(BottomSheetDefaults.ContainerColor),
        )
    }

    // A cut at the separator sheets reads every page, so it can take a while: the screen says it is working, until the notice says what it did.
    val splittingMessage = stringResource(R.string.os_feature_document_impl_splitting)
    LaunchedEffect(state.splitting) {
        if (state.splitting) undoHost?.show(splittingMessage)
    }
    // What the screen opens over the pages, one at a time.
    val notice = state.notice
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        val message = moveNoticeText(resources, notice)
        if (notice.undo != null) {
            undoHost?.showUndo(message, undoLabel) {
                // An undo that did not finish says so: the pages may be as the notice left them, and that must not read as undone (A8b-019).
                if (!notice.undo.invoke().isSuccess) undoHost?.show(undoFailedMessage)
            }
        } else {
            undoHost?.show(message)
        }
        viewModel.onAction(DocumentAction.NoticeShown)
        // A merge empties this document into another and trashes it, so there is nothing left to show here: the screen closes,
        // and the Undo shown above still takes the pages back.
        if (notice.kind == MoveNotice.Kind.MERGED) onBack()
    }

    if (doMoreOpen) {
        doMore?.let { offer ->
            DoMoreSheet(
                top = offer.top,
                rest = offer.rest,
                advanced = offer.advanced,
                documentTitle = document?.title.orEmpty(),
                onPick = { tool ->
                    doMoreOpen = false
                    onOpenTool(tool.destination)
                },
                onAllTools = {
                    doMoreOpen = false
                    onAllTools()
                },
                onDismiss = { doMoreOpen = false },
            )
        }
    }

    if (searchOpen) {
        SearchSheet(
            onSearch = { query ->
                searchOpen = false
                currentPage?.let { onSearch(it.id.value, query) }
            },
            onDismiss = { searchOpen = false },
        )
    }

    val splitTitleFormat = stringResource(R.string.os_feature_document_impl_split_title)
    state.moveSheet?.let { sheet ->
        MoveSheetContent(
            merge = sheet == MoveSheet.MERGE,
            targets = state.moveTargets,
            onPick = { target ->
                viewModel.onAction(
                    if (sheet == MoveSheet.MERGE) {
                        DocumentAction.MergeInto(target!!)
                    } else {
                        DocumentAction.MoveSelected(target, splitTitleFormat)
                    },
                )
            },
            onDismiss = { viewModel.onAction(DocumentAction.DismissMove) },
        )
    }

    if (state.fieldsVisible) {
        FieldsSheets(
            docType = document?.docType,
            fields = state.fields,
            reading = state.fieldsReading,
            onReadAgain = { viewModel.onAction(DocumentAction.ReadFields) },
            onDismiss = { viewModel.onAction(DocumentAction.DismissFields) },
            onNoContactsApp = { undoHost?.show(contactNoApp) },
        )
    }

    if (state.renameVisible) {
        document?.let { current ->
            RenameSheet(
                initial = current.title,
                onConfirm = { viewModel.onAction(DocumentAction.Rename(it)) },
                onDismiss = { viewModel.onAction(DocumentAction.DismissRename) },
            )
        }
    }

    if (folderSheetOpen && document != null && documentFolders != null) {
        MoveToFolderHost(
            documentId = documentId,
            current = document.folder,
            documentFolders = documentFolders,
            undoHost = undoHost,
            onDone = { folderSheetOpen = false },
        )
    }
}

/**
 * The top bar over the pages: back, the title with a pen (tap it to rename), the metadata line and the chips under it, then search,
 * the pages/grid toggle and the overflow. The title is a heading for a screen reader.
 */
@Composable
private fun DocumentHeader(
    document: Document?,
    pageCount: Int,
    layout: DocumentLayout,
    searchable: Boolean,
    needsLanguage: Boolean,
    onOpenLanguages: () -> Unit,
    processing: ProcessingState,
    onRetry: () -> Unit,
    evidence: Boolean,
    table: Boolean,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onLayoutChange: (DocumentLayout) -> Unit,
    onSearch: () -> Unit,
    onVerify: () -> Unit,
    onOpenTable: () -> Unit,
    overflow: @Composable () -> Unit,
) {
    val gridOn = layout == DocumentLayout.GRID
    Column(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_back),
                onClick = onBack,
            )
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                // Nothing is drawn for the title until the document is read, so no placeholder word flashes before the real title.
                document?.let { current ->
                    Row(
                        Modifier
                            // The whole title is the rename target, at least 48 dp tall (a one-line title is shorter than that).
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = onRename),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The title gives way to the pencil, so the rename mark stays on screen; on a narrow phone a name wraps to a
                        // second line before it is cut.
                        Text(
                            text = current.title,
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                        )
                        Icon(
                            OsIcons.Edit,
                            contentDescription = stringResource(R.string.os_feature_document_impl_cd_rename),
                            tint = OsTheme.colors.inkFaint,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(16.dp),
                        )
                    }
                    // The size is left out of the line until it is known, rather than shown as "0 KB". The line may wrap to a
                    // second line rather than cut a word off at the end (the metadata is the only place its parts are read).
                    Text(
                        text = documentMetadataLine(current, pageCount),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            OsIconButton(
                icon = OsIcons.Search,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_search),
                onClick = onSearch,
            )
            OsIconButton(
                icon = if (gridOn) OsIcons.Page else OsIcons.Grid,
                contentDescription = stringResource(
                    if (gridOn) {
                        R.string.os_feature_document_impl_cd_show_pages
                    } else {
                        R.string.os_feature_document_impl_cd_show_grid
                    },
                ),
                onClick = {
                    onLayoutChange(if (gridOn) DocumentLayout.PAGES else DocumentLayout.GRID)
                },
            )
            overflow()
        }
        DocumentChips(
            searchable = searchable,
            needsLanguage = needsLanguage,
            onOpenLanguages = onOpenLanguages,
            processing = processing,
            onRetry = onRetry,
            evidence = evidence,
            table = table,
            onVerify = onVerify,
            onOpenTable = onOpenTable,
        )
    }
}

/**
 * The board's metadata line: `3 pages · 1.9 MB · saved 09:14`.
 *
 * Composed of the parts that exist, in the board's order, and **each part is omitted rather than faked when its value is unknown**:
 * a size of zero is left out instead of shown as "0 KB", because a wrong metadata line is read as fact.
 */
@Composable
private fun documentMetadataLine(document: Document, pageCount: Int): String {
    val context = LocalContext.current
    val parts = buildList {
        if (pageCount > 0) {
            add(
                pluralStringResource(
                    R.plurals.os_feature_document_impl_meta_pages,
                    pageCount,
                    pageCount,
                ),
            )
        }
        // The size in the phone's own units and wording, as the Details rows give it.
        document.sizeBytes.takeIf { it > 0 }?.let { add(Formatter.formatShortFileSize(context, it)) }
        // `updatedAt` is the board's "saved 09:14". A paper size is not drawn, because `Document` does not carry one.
        add(
            stringResource(
                R.string.os_feature_document_impl_meta_saved,
                formatClock(document.updatedAt),
            ),
        )
    }
    return parts.joinToString(" · ")
}

/**
 * `09:14` in the device's own locale and time zone, through OsDates like every other clock in the app, so a phone set to a 12-hour
 * clock shows 9:14 AM. The metadata line is read at a glance, so it follows the phone.
 */
private fun formatClock(instant: kotlin.time.Instant): String = OsDates.clock(OsDates.at(instant.toEpochMilliseconds()))

/**
 * The chips under the title: "Searchable text" once the page has been read, the reading state while the pages are being read (and a
 * Try again when the reading failed, so a failed read is not silent), and the doors an evidence or a table document has into its own
 * screen.
 */
@Composable
private fun DocumentChips(
    searchable: Boolean,
    needsLanguage: Boolean,
    onOpenLanguages: () -> Unit,
    processing: ProcessingState,
    onRetry: () -> Unit,
    evidence: Boolean,
    table: Boolean,
    onVerify: () -> Unit,
    onOpenTable: () -> Unit,
) {
    val reading = processing == ProcessingState.QUEUED || processing == ProcessingState.PROCESSING
    val failed = processing == ProcessingState.FAILED
    if (!searchable && !needsLanguage && !evidence && !table && !reading && !failed) return
    Row(
        Modifier
            .padding(start = 10.dp, top = 8.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (searchable) {
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_searchable),
                leading = OsIcons.Check,
                onClick = {},
                enabled = false,
            )
        }
        // A page in a language this phone has no reading for (round 4, O2): the document is not searchable, and the chip says why and
        // opens the reading languages.
        if (needsLanguage && !reading) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_needs_language), onClick = onOpenLanguages)
        }
        if (reading) {
            OsChip(
                text = stringResource(R.string.os_feature_document_impl_reading_pages),
                onClick = {},
                enabled = false,
            )
        }
        if (failed) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_reading_failed_retry), onClick = onRetry)
        }
        if (evidence) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_verify_open), onClick = onVerify)
        }
        if (table) {
            OsChip(text = stringResource(R.string.os_feature_document_impl_table_open), onClick = onOpenTable)
        }
    }
}

/** Where to put the pages (or this document): a new document, or one of the others (M1 1.18-03). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveSheetContent(
    merge: Boolean,
    targets: List<Document>,
    onPick: (DocumentId?) -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
    ) {
        MoveTargets(merge, targets, onPick)
    }
}

/** What the move sheet holds, apart from the sheet itself, so it can be drawn on its own (a screenshot). */
@Composable
internal fun MoveTargets(merge: Boolean, targets: List<Document>, onPick: (DocumentId?) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
            text = stringResource(
                if (merge) {
                    R.string.os_feature_document_impl_merge_title
                } else {
                    R.string.os_feature_document_impl_move_title
                },
            ),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (!merge) {
            OsListRow(
                title = stringResource(R.string.os_feature_document_impl_move_new_document),
                // The row's 16 dp inset and these 4 line it up with the title at 20.
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                onClick = { onPick(null) },
            )
        }
        if (targets.isEmpty() && merge) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_move_no_other),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
        targets.forEach { target ->
            OsListRow(
                title = target.title,
                subtitle = pluralStringResource(
                    R.plurals.os_feature_document_impl_meta_pages,
                    target.pageCount,
                    target.pageCount,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                onClick = { onPick(target.id) },
            )
        }
    }
}

private fun plural(resources: android.content.res.Resources, id: Int, count: Int): String =
    resources.getQuantityString(id, count, count)

/** What a move, merge or stitch did, in words (M1 1.18-03). */
private fun moveNoticeText(resources: android.content.res.Resources, notice: MoveNotice): String = when (notice.kind) {
    MoveNotice.Kind.MOVED -> plural(resources, R.plurals.os_feature_document_impl_notice_moved, notice.pages)

    MoveNotice.Kind.SPLIT -> plural(resources, R.plurals.os_feature_document_impl_notice_split, notice.pages)

    MoveNotice.Kind.MERGED -> plural(resources, R.plurals.os_feature_document_impl_notice_merged, notice.pages)

    MoveNotice.Kind.STITCHED -> resources.getString(R.string.os_feature_document_impl_notice_stitched_one)

    MoveNotice.Kind.STITCH_NO_OVERLAP -> resources.getString(R.string.os_feature_document_impl_stitch_no_overlap)

    MoveNotice.Kind.STITCH_AMBIGUOUS -> resources.getString(R.string.os_feature_document_impl_stitch_ambiguous)

    MoveNotice.Kind.STITCH_FAILED -> resources.getString(R.string.os_feature_document_impl_stitch_failed)

    MoveNotice.Kind.GLARE_FUSED -> resources.getString(R.string.os_feature_document_impl_notice_glare_fused, notice.pages)

    MoveNotice.Kind.GLARE_NO_MATCH -> resources.getString(R.string.os_feature_document_impl_glare_no_match)

    MoveNotice.Kind.GLARE_FAILED -> resources.getString(R.string.os_feature_document_impl_glare_failed)

    MoveNotice.Kind.CUT_AT_SEPARATORS -> plural(resources, R.plurals.os_feature_document_impl_notice_cut, notice.pages)

    MoveNotice.Kind.NO_SEPARATORS -> resources.getString(R.string.os_feature_document_impl_no_separators)

    MoveNotice.Kind.CUT_FAILED -> resources.getString(R.string.os_feature_document_impl_cut_failed)

    MoveNotice.Kind.DELETE_FAILED -> resources.getString(R.string.os_feature_document_impl_pages_delete_failed)

    MoveNotice.Kind.MOVE_FAILED -> resources.getString(R.string.os_feature_document_impl_pages_move_failed)

    MoveNotice.Kind.MERGE_FAILED -> resources.getString(R.string.os_feature_document_impl_merge_failed)

    MoveNotice.Kind.COLORED -> resources.getString(R.string.os_feature_document_impl_notice_colored)

    MoveNotice.Kind.DELETED -> plural(resources, R.plurals.os_feature_document_impl_pages_deleted, notice.pages)

    MoveNotice.Kind.DUPLICATED -> plural(resources, R.plurals.os_feature_document_impl_notice_duplicated, notice.pages)

    MoveNotice.Kind.DUPLICATE_FAILED -> resources.getString(R.string.os_feature_document_impl_duplicate_failed)

    MoveNotice.Kind.ROTATED -> plural(resources, R.plurals.os_feature_document_impl_notice_rotated, notice.pages)

    MoveNotice.Kind.ROTATE_FAILED -> resources.getString(R.string.os_feature_document_impl_rotate_failed)

    MoveNotice.Kind.RESET -> plural(resources, R.plurals.os_feature_document_impl_notice_reset, notice.pages)

    MoveNotice.Kind.RESET_FAILED -> resources.getString(R.string.os_feature_document_impl_reset_failed)
    MoveNotice.Kind.PAGE_MOVED -> resources.getString(R.string.os_feature_document_impl_notice_page_moved)
    MoveNotice.Kind.RENAME_FAILED -> resources.getString(R.string.os_feature_document_impl_rename_failed)

    MoveNotice.Kind.FIELD_SAVED -> resources.getString(R.string.os_feature_document_impl_notice_field_saved)
    MoveNotice.Kind.FIELD_CLEARED -> resources.getString(R.string.os_feature_document_impl_notice_field_cleared)
    MoveNotice.Kind.FIELD_REFUSED -> resources.getString(R.string.os_feature_document_impl_notice_field_refused)
}

/** The sheet for what was read off a card or a passport, and the hand-off to the Contacts app (M1 1.14). */
@Composable
private fun FieldsSheets(
    docType: DocumentType?,
    fields: DocumentFields?,
    reading: Boolean,
    onReadAgain: () -> Unit,
    onDismiss: () -> Unit,
    onNoContactsApp: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (docType) {
        DocumentType.BUSINESS_CARD -> ContactSheet(
            draft = (fields as? DocumentFields.Contact)?.draft,
            reading = reading,
            onAdd = { draft ->
                try {
                    context.startActivity(ContactIntent.insert(draft))
                    onDismiss()
                } catch (_: ActivityNotFoundException) {
                    onNoContactsApp()
                }
            },
            // The card as a vCard file, shared from the share sheet (FR-SND-017). The file is written off the main thread.
            onShare = { draft -> scope.launch { context.startActivity(ShareFiles.vCard(context, draft)) } },
            onReadAgain = onReadAgain,
            onDismiss = onDismiss,
        )

        DocumentType.PASSPORT -> PassportSheet(
            mrz = (fields as? DocumentFields.Passport)?.mrz,
            reading = reading,
            onReadAgain = onReadAgain,
            onDismiss = onDismiss,
        )

        else -> Unit
    }
}

/** Rename, as a sheet rather than a dialog: the field is the whole content (FR-LIB-005). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenameSheet(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    OsBottomSheet(
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_rename_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_document_impl_rename_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OsPrimaryButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_done),
                onClick = { onConfirm(value) },
                enabled = value.isNotBlank(),
            )
        }
    }
}

/**
 * Search this document (Milestone R D2): the words go to the page viewer, which opens on the matches, so the search lands where the
 * text is rather than in a second list of results.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchSheet(
    onSearch: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_document_impl_search_title),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_document_impl_search_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_document_impl_search_action),
                onClick = { onSearch(query.trim()) },
                enabled = query.isNotBlank(),
            )
        }
    }
}

/**
 * The route's document id, as the `CreationExtras` an assisted ViewModel reads.
 *
 * Built per call rather than remembered, so two documents cannot share an entry: the property `DocumentSession` got wrong by being one
 * app-scoped holder with one mutable field.
 */
private fun DocumentId.asCreationExtras(): CreationExtras =
    MutableCreationExtras().apply { set(DocumentViewModel.DOCUMENT_ID, this@asCreationExtras) }

/**
 * The room the floating bar needs above the sheet's peek, so it never sits over the last row of pages or the filmstrip: the bar's
 * 12 dp gap, its 68 dp height and an 8 dp breath above it.
 */
private val FLOATING_ROOM = 88.dp
