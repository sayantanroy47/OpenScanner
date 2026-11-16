// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsLoadingGate
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.component.osPageOf
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.pdf.SearchableResult
import app.openscanner.core.domain.pdf.SidecarFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.AdvancedOptionRow
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState
import app.openscanner.engine.pdf.searchable.SearchableMode
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.structure.PageLabels

/**
 * The PDF structure tools for one document (M3 5.2), on the workbench (R.14d): making it searchable, its bookmarks, and its page
 * labels. The page on the desk shows the result as it will be (the outline, the labels, the page count); the glass sheet holds the
 * everyday choices and ONE primary action; the editors (the outline's list, the numbering and the sidecar files) sit under Advanced.
 * A running read shows real progress ("Reading text", "Page 3 of 12"). The section can be changed from the sheet.
 */
@Composable
fun PdfStructureScreen(
    documentId: DocumentId,
    section: PdfStructureSection,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<PdfStructureViewModel>(
        extras = extrasOf(documentId, section),
        key = "pdf-structure-${documentId.value}-${section.name}",
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Bookmarks edited and not saved are not lost to a leave by mistake: the person is asked first (A5-015).
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    // The unsaved bookmarks and label ranges are kept as text here too, so a process death does not lose them (R4). The saved text
    // is read once, on the first composition, and put back into the ViewModel; then the text follows the ViewModel's unsaved edits.
    var bookmarkDraft by rememberSaveable { mutableStateOf("") }
    var labelDraft by rememberSaveable { mutableStateOf("") }
    val restoredBookmarks = remember { bookmarkDraft }
    val restoredLabels = remember { labelDraft }
    LaunchedEffect(Unit) {
        val bookmarks = decodeBookmarkDraft(restoredBookmarks)
        val labels = decodeLabelDraft(restoredLabels)
        if (bookmarks != null || labels != null) viewModel.onAction(PdfStructureAction.RestoreDraft(bookmarks, labels))
    }
    LaunchedEffect(state.bookmarks, state.bookmarksDirty) {
        bookmarkDraft = if (state.bookmarksDirty) encodeBookmarkDraft(state.bookmarks) else ""
    }
    LaunchedEffect(state.labelRanges, state.labelsDirty) {
        labelDraft = if (state.labelsDirty) encodeLabelDraft(state.labelRanges) else ""
    }
    PdfStructureContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = {
            if (state.bookmarksDirty) {
                confirmLeave = true
            } else {
                onBack()
            }
        },
        modifier = modifier,
    )
    if (state.confirmProposal) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pdfstructure_impl_proposal_title),
            consequence = stringResource(R.string.os_feature_pdfstructure_impl_proposal_consequence),
            confirmLabel = stringResource(R.string.os_feature_pdfstructure_impl_proposal_confirm),
            onConfirm = { viewModel.onAction(PdfStructureAction.ConfirmProposal) },
            onDismiss = { viewModel.onAction(PdfStructureAction.KeepBookmarks) },
        )
    }
    if (confirmLeave) {
        ConfirmSheet(
            title = stringResource(R.string.os_feature_pdfstructure_impl_leave_title),
            consequence = stringResource(R.string.os_feature_pdfstructure_impl_leave_consequence),
            confirmLabel = stringResource(R.string.os_feature_pdfstructure_impl_leave_confirm),
            onConfirm = {
                confirmLeave = false
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
}

private fun extrasOf(documentId: DocumentId, section: PdfStructureSection): CreationExtras = MutableCreationExtras().apply {
    set(PdfStructureViewModel.DOCUMENT_ID, documentId)
    set(PdfStructureViewModel.SECTION, section)
}

/** The screen given its state. Stateless apart from the text the person is typing, so a screenshot can draw any state. */
@Composable
fun PdfStructureContent(
    state: PdfStructureUiState,
    onAction: (PdfStructureAction) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(sectionTitle(state.section))
    val sheetState = rememberWorkbenchSheetState()
    var chooseSection by rememberSaveable { mutableStateOf(false) }
    var chooseMode by rememberSaveable { mutableStateOf(false) }
    var bookmarkTitle by rememberSaveable { mutableStateOf("") }
    var bookmarkPage by rememberSaveable { mutableStateOf("1") }
    var renaming by rememberSaveable { mutableStateOf<Int?>(null) }
    var startText by rememberSaveable { mutableStateOf("1") }
    var prefix by rememberSaveable { mutableStateOf("") }
    var firstText by rememberSaveable { mutableStateOf("1") }
    var style by rememberSaveable { mutableStateOf(PageLabelStyle.DECIMAL) }

    if (chooseSection) {
        ChoiceSheet(
            title = stringResource(R.string.os_feature_pdfstructure_impl_section_title),
            options = PdfStructureSection.entries.map { it to stringResource(sectionTitle(it)) },
            selected = state.section,
            onSelect = { onAction(PdfStructureAction.SelectSection(it)) },
            onDismiss = { chooseSection = false },
        )
    }
    if (chooseMode) {
        ChoiceSheet(
            title = stringResource(R.string.os_feature_pdfstructure_impl_searchable_mode),
            options = SearchableMode.entries.map { it to stringResource(modeText(it)) },
            selected = state.mode,
            onSelect = { onAction(PdfStructureAction.SetMode(it)) },
            onDismiss = { chooseMode = false },
        )
    }

    when {
        state.pdfMissing -> {
            OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
                OsEmptyState(
                    title = stringResource(R.string.os_feature_pdfstructure_impl_missing_title),
                    message = stringResource(R.string.os_feature_pdfstructure_impl_missing_message),
                    modifier = contentModifier.padding(OsSpacing.xl),
                )
            }
        }

        // A protected file asks for its password here, as Split and Protect do (R10c-011), instead of a dead end.
        state.passwordRequired -> {
            OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
                StructurePasswordGate(
                    wrong = state.wrongPassword,
                    onOpen = { onAction(PdfStructureAction.Unlock(it)) },
                    modifier = contentModifier,
                )
            }
        }

        state.unreadable -> {
            OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
                OsEmptyState(
                    title = stringResource(R.string.os_feature_pdfstructure_impl_unreadable_title),
                    message = stringResource(R.string.os_feature_pdfstructure_impl_unreadable_message),
                    modifier = contentModifier.padding(OsSpacing.xl),
                )
            }
        }

        // Loading never shows the empty state: the skeleton shows only before the document has been read.
        state.loading && state.pageCount == 0 -> {
            OsWorkbenchListFrame(title = title, onBack = onBack, modifier = modifier) { contentModifier ->
                OsLoadingGate(
                    loading = true,
                    skeleton = { OsSkeletonPageStack(Modifier.fillMaxWidth().padding(OsSpacing.md)) },
                    modifier = contentModifier,
                ) { }
            }
        }

        else -> {
            val running = state.progress != null
            val primaryLabel = when (state.section) {
                PdfStructureSection.SEARCHABLE -> stringResource(R.string.os_feature_pdfstructure_impl_searchable_start)

                PdfStructureSection.BOOKMARKS -> stringResource(
                    if (state.proposal !=
                        null
                    )
                        R.string.os_feature_pdfstructure_impl_bookmarks_use
                    else
                        R.string.os_feature_pdfstructure_impl_bookmarks_save,
                )

                PdfStructureSection.LABELS -> stringResource(R.string.os_feature_pdfstructure_impl_labels_save)
            }
            val primaryEnabled = !state.loading && (state.section != PdfStructureSection.SEARCHABLE || (!running && state.pageCount > 0))
            val onPrimary: () -> Unit = {
                when (state.section) {
                    PdfStructureSection.SEARCHABLE -> onAction(PdfStructureAction.StartSearchable)

                    PdfStructureSection.BOOKMARKS -> if (state.proposal != null) {
                        onAction(PdfStructureAction.UseProposal)
                    } else {
                        onAction(PdfStructureAction.SaveBookmarks)
                    }

                    PdfStructureSection.LABELS -> onAction(PdfStructureAction.SaveLabels)
                }
            }
            val job = jobFor(
                state = state,
                onAction = onAction,
                onRetry = onPrimary,
                onStop = { onAction(PdfStructureAction.StopSearchable) },
            )

            val optionsBlock: @Composable ColumnScope.() -> Unit = {
                OsListRow(
                    title = stringResource(R.string.os_feature_pdfstructure_impl_section_row),
                    onClick = { chooseSection = true },
                    trailing = { SubtleText(stringResource(sectionTitle(state.section))) },
                )
                when (state.section) {
                    PdfStructureSection.SEARCHABLE -> {
                        OsListRow(
                            title = stringResource(R.string.os_feature_pdfstructure_impl_searchable_mode),
                            onClick = { chooseMode = true },
                            trailing = { SubtleText(stringResource(modeText(state.mode))) },
                        )
                    }

                    PdfStructureSection.BOOKMARKS -> {
                        OsTextField(
                            value = bookmarkTitle,
                            onValueChange = { bookmarkTitle = it },
                            label = stringResource(R.string.os_feature_pdfstructure_impl_bookmark_title),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsTextField(
                            value = bookmarkPage,
                            onValueChange = { bookmarkPage = it.filter(Char::isDigit) },
                            label = stringResource(R.string.os_feature_pdfstructure_impl_bookmark_page),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(
                                if (renaming ==
                                    null
                                )
                                    R.string.os_feature_pdfstructure_impl_bookmark_add_action
                                else
                                    R.string.os_feature_pdfstructure_impl_bookmark_rename_action,
                            ),
                            onClick = {
                                val index = renaming
                                val pageIndex = (bookmarkPage.toIntOrNull() ?: 0) - 1
                                if (index == null) {
                                    onAction(PdfStructureAction.AddBookmark(bookmarkTitle, pageIndex))
                                } else {
                                    onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Rename(index, bookmarkTitle)))
                                    renaming = null
                                }
                                bookmarkTitle = ""
                            },
                            enabled = bookmarkTitle.isNotBlank() && !state.loading,
                        )
                        if (state.autoBookmarksOffered) {
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_generate),
                                onClick = { onAction(PdfStructureAction.GenerateBookmarks) },
                                enabled = !state.loading,
                            )
                        }
                        if (state.proposal != null) {
                            OsSecondaryButton(
                                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_discard),
                                onClick = { onAction(PdfStructureAction.DiscardProposal) },
                            )
                        }
                        if (renaming != null) {
                            OsTextButton(
                                text = stringResource(R.string.os_feature_pdfstructure_impl_bookmark_rename_cancel),
                                onClick = {
                                    renaming = null
                                    bookmarkTitle = ""
                                },
                            )
                        }
                        if (state.undoable) {
                            OsTextButton(
                                text = stringResource(R.string.os_feature_pdfstructure_impl_undo),
                                onClick = { onAction(PdfStructureAction.UndoLastChange) },
                            )
                        }
                    }

                    PdfStructureSection.LABELS -> {
                        OsTextField(
                            value = startText,
                            onValueChange = { startText = it.filter(Char::isDigit) },
                            label = stringResource(R.string.os_feature_pdfstructure_impl_label_start_page),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_pdfstructure_impl_label_add_action),
                            onClick = {
                                onAction(
                                    PdfStructureAction.AddLabelRange(
                                        startPage = (startText.toIntOrNull() ?: 0) - 1,
                                        style = style,
                                        prefix = prefix,
                                        // An empty or unreadable number is 0, which the screen names as a number that is not 1 or more (R4).
                                        firstNumber = firstText.toIntOrNull() ?: 0,
                                    ),
                                )
                            },
                            enabled = startText.isNotBlank() && !state.loading,
                        )
                    }
                }
            }

            val advancedInside = listOf(
                stringResource(
                    when (state.section) {
                        PdfStructureSection.SEARCHABLE -> R.string.os_feature_pdfstructure_impl_sidecars
                        PdfStructureSection.BOOKMARKS -> R.string.os_feature_pdfstructure_impl_advanced_outline
                        PdfStructureSection.LABELS -> R.string.os_feature_pdfstructure_impl_advanced_numbering
                    },
                ),
            )
            val advancedBlock: @Composable ColumnScope.() -> Unit = {
                when (state.section) {
                    PdfStructureSection.SEARCHABLE -> SidecarSwitches(state = state, onAction = onAction)

                    PdfStructureSection.BOOKMARKS -> OutlineEditor(
                        state = state,
                        // A move, indent or delete changes which bookmark each index names, so a rename begun before it is dropped.
                        onAction = { action ->
                            if (action is PdfStructureAction.EditBookmark && action.edit !is BookmarkEdit.Rename) renaming = null
                            onAction(action)
                        },
                        onRename = { index, entry ->
                            renaming = index
                            bookmarkTitle = entry.title
                        },
                    )

                    PdfStructureSection.LABELS -> NumberingEditor(
                        state = state,
                        onAction = onAction,
                        prefix = prefix,
                        onPrefix = { prefix = it },
                        firstText = firstText,
                        onFirst = { firstText = it.filter(Char::isDigit) },
                        style = style,
                        onStyle = { style = it },
                    )
                }
            }

            OsWorkbench(
                title = title,
                onBack = onBack,
                primaryLabel = primaryLabel,
                onPrimary = onPrimary,
                primaryEnabled = primaryEnabled,
                page = { SectionPage(state = state, modifier = Modifier.fillMaxSize()) },
                options = optionsBlock,
                modifier = modifier,
                job = job,
                sheetState = sheetState,
                advancedInside = advancedInside,
                advanced = advancedBlock,
                belowPage = { SectionNotes(state = state) },
                pageDescription = title,
            )
        }
    }
}

/**
 * The job state for the section: real progress while a read runs, the result when it is done (with Undo where the change can be
 * undone), and a failure in plain words with Try again. Anything else is Ready.
 */
@Composable
private fun jobFor(
    state: PdfStructureUiState,
    onAction: (PdfStructureAction) -> Unit,
    onRetry: () -> Unit,
    onStop: () -> Unit,
): WorkbenchJob {
    val progress = state.progress
    val searchable = state.searchable
    val undo: () -> Unit = { onAction(PdfStructureAction.UndoLastChange) }
    return when {
        progress != null && progress.second > 0 -> WorkbenchJob.Working(
            title = stringResource(R.string.os_feature_pdfstructure_impl_working_reading),
            fraction = progressFraction(done = progress.first, total = progress.second),
            count = osPageOf(progress.first + 1, progress.second),
            // A long read can be stopped at any page; the file is not replaced until every page is read (R4: there was no Stop).
            onStop = onStop,
        )

        state.section == PdfStructureSection.SEARCHABLE && searchable is SearchableResult.Done -> WorkbenchJob.Done(
            title = pluralStringResource(
                R.plurals.os_feature_pdfstructure_impl_searchable_done,
                searchable.pagesRead.size,
                searchable.pagesRead.size,
                searchable.pagesKept,
            ),
            whereItWent = stringResource(R.string.os_feature_pdfstructure_impl_searchable_where),
            onUndo = if (state.undoable) undo else null,
        )

        state.message == PdfStructureMessage.FAILED -> WorkbenchJob.Failed(
            reason = stringResource(R.string.os_feature_pdfstructure_impl_message_failed),
            onTryAgain = onRetry,
        )

        else -> WorkbenchJob.Ready
    }
}

/**
 * The form for a password-protected file (R10c-011): its password, typed once and held only while this screen is open. A wrong one
 * says so, and the field is emptied for the next try. The field is not saveable, so the password never goes into saved state.
 */
@Composable
private fun StructurePasswordGate(wrong: Boolean, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    var password by remember { mutableStateOf("") }
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_password_title),
            style = MaterialTheme.typography.titleMedium,
            color = OsTheme.colors.ink,
        )
        OsTextField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.os_feature_pdfstructure_impl_password_label),
            secret = true,
            isError = wrong,
            supportingText = if (wrong) stringResource(R.string.os_feature_pdfstructure_impl_password_wrong) else null,
            modifier = Modifier.fillMaxWidth(),
        )
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_pdfstructure_impl_password_open),
            onClick = {
                onOpen(password)
                password = ""
            },
            enabled = password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The share of a read done, 0 to 1: pages done over pages in all. Zero pages in all is zero, never a division by zero. */
internal fun progressFraction(done: Int, total: Int): Float =
    if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

/** The page on the desk: the document's pages for the searchable read, the outline, or the page labels as they will print. */
@Composable
private fun SectionPage(state: PdfStructureUiState, modifier: Modifier = Modifier) {
    when (state.section) {
        PdfStructureSection.SEARCHABLE -> Column(
            modifier.padding(OsSpacing.md),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = pluralStringResource(R.plurals.os_feature_pdfstructure_impl_pages_figure, state.pageCount, state.pageCount),
                style = MaterialTheme.typography.headlineMedium,
                color = OsTheme.colors.ink,
            )
        }

        PdfStructureSection.BOOKMARKS -> Column(modifier.verticalScroll(rememberScrollState()).padding(OsSpacing.md)) {
            val entries = state.proposal ?: state.bookmarks
            if (state.proposal != null) {
                Text(
                    text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_preview),
                    style = MaterialTheme.typography.labelLarge,
                    color = OsTheme.colors.inkMuted,
                )
            }
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkFaint,
                )
            }
            entries.forEach { OutlineLine(entry = it) }
        }

        PdfStructureSection.LABELS -> Column(modifier.verticalScroll(rememberScrollState()).padding(OsSpacing.md)) {
            // Only the labels the preview shows are worked out, once per change, rather than every page's label on each redraw.
            val labels = remember(state.pageCount, state.labelRanges) {
                if (state.pageCount > 0) {
                    val normal = PageLabels.normalise(state.labelRanges, state.pageCount)
                    (0 until minOf(PREVIEW_LABELS, state.pageCount)).map { PageLabels.labelOf(it, normal) }
                } else {
                    emptyList()
                }
            }
            labels.forEachIndexed { index, label ->
                Text(
                    text = stringResource(R.string.os_feature_pdfstructure_impl_page_label_row, index + 1, label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.ink,
                    modifier = Modifier.padding(vertical = OsSpacing.xxs),
                )
            }
        }
    }
}

/** One bookmark on the page: indented by its depth, with its page number at the end. */
@Composable
private fun OutlineLine(entry: OutlineEntry) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = (entry.depth * 16).dp, top = OsSpacing.xxs, bottom = OsSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodyMedium,
            color = OsTheme.colors.ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_page_number, entry.pageIndex + 1),
            style = MaterialTheme.typography.bodySmall,
            color = OsTheme.colors.inkFaint,
        )
    }
}

/** The sidecar files the read also writes beside the PDF (hOCR and ALTO are the expert formats; W2 keeps them here). */
@Composable
private fun SidecarSwitches(state: PdfStructureUiState, onAction: (PdfStructureAction) -> Unit) {
    SidecarFormat.entries.forEach { format ->
        OsSwitchRow(
            title = stringResource(sidecarText(format)),
            checked = format in state.sidecars,
            onCheckedChange = { onAction(PdfStructureAction.ToggleSidecar(format)) },
        )
    }
}

/**
 * The outline editor under Advanced: each bookmark's name and page, with indent, outdent, move and delete. A lazy list, so several
 * hundred bookmarks open and edit quickly (R4). It is height-capped because the Advanced sheet is itself a scrolling column.
 */
@Composable
private fun OutlineEditor(
    state: PdfStructureUiState,
    onAction: (PdfStructureAction) -> Unit,
    onRename: (Int, OutlineEntry) -> Unit,
) {
    if (state.bookmarks.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_bookmarks_empty),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = OUTLINE_EDITOR_MAX_HEIGHT),
    ) {
        itemsIndexed(
            items = state.bookmarks,
            key = { index, entry -> "$index|${entry.depth}|${entry.pageIndex}|${entry.title}" },
        ) { index, entry ->
            BookmarkRow(
                entry = entry,
                index = index,
                onAction = onAction,
                onRename = { onRename(index, entry) },
            )
        }
    }
}

/** The tallest the outline editor is: enough rows to work in, with the rest of the sheet still in reach. */
private val OUTLINE_EDITOR_MAX_HEIGHT = 480.dp

/** Separators of a saved draft's text. A title or prefix never carries them: they are removed when a draft is written. */
private const val FIELD_SEP = '\u0001'
private const val RECORD_SEP = '\u0002'
private const val BOOKMARK_DRAFT = 'B'
private const val LABEL_DRAFT = 'L'

private fun String.withoutSeparators(): String = filterNot { it == FIELD_SEP || it == RECORD_SEP }

/** The unsaved bookmarks as text, so they survive a process death (R4). Written only while they differ from the file. */
internal fun encodeBookmarkDraft(entries: List<OutlineEntry>): String = BOOKMARK_DRAFT + entries.joinToString(RECORD_SEP.toString()) {
    listOf(it.depth.toString(), it.pageIndex.toString(), it.title.withoutSeparators()).joinToString(FIELD_SEP.toString())
}

/** The bookmark draft the text holds: null when there is none, an empty list when the person removed them all (R4). */
internal fun decodeBookmarkDraft(text: String): List<OutlineEntry>? {
    if (text.firstOrNull() != BOOKMARK_DRAFT) return null
    val body = text.drop(1)
    if (body.isEmpty()) return emptyList()
    return body.split(RECORD_SEP).mapNotNull { record ->
        val parts = record.split(FIELD_SEP)
        val depth = parts.getOrNull(0)?.toIntOrNull()
        val page = parts.getOrNull(1)?.toIntOrNull()
        if (parts.size != 3 || depth == null || page == null || depth < 0 || page < 0) null else OutlineEntry(parts[2], page, depth)
    }
}

/** The unsaved label ranges as text, so they survive a process death (R4). */
internal fun encodeLabelDraft(ranges: List<PageLabelRange>): String = LABEL_DRAFT + ranges.joinToString(RECORD_SEP.toString()) {
    listOf(
        it.startPage.toString(),
        it.style.name,
        it.prefix.withoutSeparators(),
        it.firstNumber.toString(),
    ).joinToString(FIELD_SEP.toString())
}

/** The label draft the text holds: null when there is none, an empty list when the person removed every range (R4). */
internal fun decodeLabelDraft(text: String): List<PageLabelRange>? {
    if (text.firstOrNull() != LABEL_DRAFT) return null
    val body = text.drop(1)
    if (body.isEmpty()) return emptyList()
    return body.split(RECORD_SEP).mapNotNull { record ->
        val parts = record.split(FIELD_SEP)
        val start = parts.getOrNull(0)?.toIntOrNull()
        val style = PageLabelStyle.entries.firstOrNull { it.name == parts.getOrNull(1) }
        val first = parts.getOrNull(3)?.toIntOrNull()
        if (parts.size != 4 || start == null || style == null || first == null || start < 0 || first < 1) {
            null
        } else {
            PageLabelRange(start, style, parts[2], first)
        }
    }
}

@Composable
private fun BookmarkRow(
    entry: OutlineEntry,
    index: Int,
    onAction: (PdfStructureAction) -> Unit,
    onRename: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = OsSpacing.xxs)) {
        AdvancedOptionRow(
            name = entry.title,
            description = stringResource(R.string.os_feature_pdfstructure_impl_page_number, entry.pageIndex + 1),
            onClick = onRename,
        )
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_nest) {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Nest(index)))
            }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_outdent) {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Outdent(index)))
            }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_up) {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.MoveUp(index)))
            }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_down) {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.MoveDown(index)))
            }
            BookmarkChip(R.string.os_feature_pdfstructure_impl_bookmark_delete) {
                onAction(PdfStructureAction.EditBookmark(BookmarkEdit.Delete(index)))
            }
        }
    }
}

@Composable
private fun BookmarkChip(text: Int, onClick: () -> Unit) {
    OsChip(text = stringResource(text), onClick = onClick, modifier = Modifier.padding(end = OsSpacing.xs))
}

/** The numbering under Advanced: the prefix, the first number and the style for a new range, and the ranges already made. */
@Composable
private fun NumberingEditor(
    state: PdfStructureUiState,
    onAction: (PdfStructureAction) -> Unit,
    prefix: String,
    onPrefix: (String) -> Unit,
    firstText: String,
    onFirst: (String) -> Unit,
    style: PageLabelStyle,
    onStyle: (PageLabelStyle) -> Unit,
) {
    OsTextField(
        value = prefix,
        onValueChange = onPrefix,
        label = stringResource(R.string.os_feature_pdfstructure_impl_label_prefix),
        modifier = Modifier.fillMaxWidth(),
    )
    OsTextField(
        value = firstText,
        onValueChange = onFirst,
        label = stringResource(R.string.os_feature_pdfstructure_impl_label_first_number),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        PageLabelStyle.entries.forEach { option ->
            OsChip(
                text = stringResource(styleText(option)),
                selected = style == option,
                onClick = { onStyle(option) },
                modifier = Modifier.padding(end = OsSpacing.xs),
            )
        }
    }
    if (state.labelRanges.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_pdfstructure_impl_labels_empty),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    state.labelRanges.forEachIndexed { index, range ->
        OsListRow(
            title = stringResource(R.string.os_feature_pdfstructure_impl_label_range, range.startPage + 1),
            subtitle = "${range.prefix}${PageLabels.format(range.style, range.firstNumber)}",
            trailing = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_pdfstructure_impl_label_remove),
                    onClick = { onAction(PdfStructureAction.RemoveLabelRange(index)) },
                )
            },
        )
    }
}

/** The notes under the page: the last message, the searchable read's garbled and failed pages, the outline's unmapped bookmarks. */
@Composable
private fun SectionNotes(state: PdfStructureUiState) {
    val message = state.message
    val searchable = state.searchable
    if (message != null && message != PdfStructureMessage.FAILED) {
        Text(
            text = stringResource(messageText(message)),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
        )
    }
    if (state.section == PdfStructureSection.SEARCHABLE) {
        if (searchable is SearchableResult.Done && searchable.garbledPages.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.os_feature_pdfstructure_impl_searchable_garbled,
                    searchable.garbledPages.map { it + 1 }.joinToString(", "),
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
            )
        }
        if (searchable is SearchableResult.Done && searchable.failedPages.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.os_feature_pdfstructure_impl_searchable_failed_pages,
                    searchable.failedPages.map { it + 1 }.joinToString(", "),
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
            )
        }
        if (searchable == SearchableResult.NothingToDo) {
            Text(
                text = stringResource(R.string.os_feature_pdfstructure_impl_searchable_nothing),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
            )
        }
    }
    if (state.section == PdfStructureSection.BOOKMARKS && state.unmappedBookmarks > 0) {
        Text(
            text = pluralStringResource(
                R.plurals.os_feature_pdfstructure_impl_bookmarks_unmapped,
                state.unmappedBookmarks,
                state.unmappedBookmarks,
            ),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = OsSpacing.md, vertical = OsSpacing.xxs),
        )
    }
}

/** A sheet of one choice per row, the chosen one marked. Choosing closes it. */
@Composable
private fun <T> ChoiceSheet(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val chosen: @Composable () -> Unit = {
        Icon(imageVector = OsIcons.Check, contentDescription = null, tint = OsTheme.colors.accent)
    }
    OsBottomSheet(onDismiss = onDismiss, title = title) {
        options.forEach { (value, label) ->
            OsListRow(
                title = label,
                onClick = {
                    onSelect(value)
                    onDismiss()
                },
                trailing = if (value == selected) chosen else null,
            )
        }
    }
}

/** A quiet value at the end of a row. */
@Composable
private fun SubtleText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyMedium, color = OsTheme.colors.inkMuted)
}

private fun sectionTitle(section: PdfStructureSection): Int = when (section) {
    PdfStructureSection.SEARCHABLE -> R.string.os_feature_pdfstructure_impl_tool_searchable_title
    PdfStructureSection.BOOKMARKS -> R.string.os_feature_pdfstructure_impl_tool_bookmarks_title
    PdfStructureSection.LABELS -> R.string.os_feature_pdfstructure_impl_tool_labels_title
}

private fun modeText(mode: SearchableMode): Int = when (mode) {
    SearchableMode.SKIP_PAGES_WITH_TEXT -> R.string.os_feature_pdfstructure_impl_mode_skip
    SearchableMode.REDO_BAD_LAYER -> R.string.os_feature_pdfstructure_impl_mode_redo
    SearchableMode.FORCE -> R.string.os_feature_pdfstructure_impl_mode_force
}

private fun sidecarText(format: SidecarFormat): Int = when (format) {
    SidecarFormat.TXT -> R.string.os_feature_pdfstructure_impl_sidecar_txt
    SidecarFormat.HOCR -> R.string.os_feature_pdfstructure_impl_sidecar_hocr
    SidecarFormat.ALTO -> R.string.os_feature_pdfstructure_impl_sidecar_alto
}

private fun styleText(style: PageLabelStyle): Int = when (style) {
    PageLabelStyle.NONE -> R.string.os_feature_pdfstructure_impl_style_none
    PageLabelStyle.DECIMAL -> R.string.os_feature_pdfstructure_impl_style_decimal
    PageLabelStyle.ROMAN_UPPER -> R.string.os_feature_pdfstructure_impl_style_roman_upper
    PageLabelStyle.ROMAN_LOWER -> R.string.os_feature_pdfstructure_impl_style_roman_lower
    PageLabelStyle.ALPHA_UPPER -> R.string.os_feature_pdfstructure_impl_style_alpha_upper
    PageLabelStyle.ALPHA_LOWER -> R.string.os_feature_pdfstructure_impl_style_alpha_lower
}

private fun messageText(message: PdfStructureMessage): Int = when (message) {
    PdfStructureMessage.SAVED -> R.string.os_feature_pdfstructure_impl_message_saved
    PdfStructureMessage.UNDONE -> R.string.os_feature_pdfstructure_impl_message_undone
    PdfStructureMessage.NOTHING_TO_UNDO -> R.string.os_feature_pdfstructure_impl_message_nothing_to_undo
    PdfStructureMessage.FAILED -> R.string.os_feature_pdfstructure_impl_message_failed
    PdfStructureMessage.NOT_ELIGIBLE -> R.string.os_feature_pdfstructure_impl_message_not_eligible
    PdfStructureMessage.NO_PAGE -> R.string.os_feature_pdfstructure_impl_message_no_page
    PdfStructureMessage.STOPPED -> R.string.os_feature_pdfstructure_impl_message_stopped
    PdfStructureMessage.NO_OCR -> R.string.os_feature_pdfstructure_impl_message_no_ocr
    PdfStructureMessage.BAD_NUMBER -> R.string.os_feature_pdfstructure_impl_message_bad_number
    PdfStructureMessage.CHANGED_SINCE_EDIT -> R.string.os_feature_pdfstructure_impl_message_changed_since
    PdfStructureMessage.ENCRYPTED_REWRITE -> R.string.os_feature_pdfstructure_impl_message_encrypted_rewrite
}

/** How many page labels the page shows: enough to see the numbering change, few enough to fit a phone. */
private const val PREVIEW_LABELS = 12
