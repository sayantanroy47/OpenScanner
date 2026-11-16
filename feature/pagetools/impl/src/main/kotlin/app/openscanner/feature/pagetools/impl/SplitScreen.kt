// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.WorkbenchSheetState
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState

/** The three everyday ways to split; the size mode is under Advanced, because it needs its own number. */
private val EVERYDAY_SPLITS = listOf(SplitChoice.RANGES, SplitChoice.EVERY, SplitChoice.BOOKMARKS)

/**
 * Splits one PDF document into new documents (FR-PDF-003, R.14a): the pages on the desk, each shaded by the part it goes into; a
 * segmented choice of page ranges, every N pages or bookmarks; the size mode under Advanced; and one primary that names the parts.
 */
@Composable
fun SplitScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the part the split made, when it made one document (A6b-022). */
    onOpenDocument: (String) -> Unit = {},
) {
    val viewModel = osAssistedViewModel<SplitViewModel>(
        key = "pdf-split-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The choice and the numbers typed are kept as text, so a process death does not lose them (R4). They go back into a new, empty
    // ViewModel once; a rotation keeps the ViewModel, so nothing is replayed over a finished split.
    var typedChoice by rememberSaveable { mutableStateOf("") }
    var typedRanges by rememberSaveable { mutableStateOf("") }
    var typedEvery by rememberSaveable { mutableStateOf("") }
    var typedTarget by rememberSaveable { mutableStateOf("") }
    val kept = remember { listOf(typedChoice, typedRanges, typedEvery, typedTarget) }
    LaunchedEffect(Unit) {
        val current = viewModel.state.value
        val fresh = current.rangesText.isEmpty() && current.everyText.isEmpty() && current.targetMbText.isEmpty()
        if (fresh && kept.any { it.isNotEmpty() }) {
            val choice = SplitChoice.entries.firstOrNull { it.name == kept[0] } ?: SplitChoice.RANGES
            viewModel.onAction(SplitAction.Choose(choice))
            viewModel.onAction(SplitAction.SetRanges(kept[1]))
            viewModel.onAction(SplitAction.SetEvery(kept[2]))
            viewModel.onAction(SplitAction.SetTargetMb(kept[3]))
        }
    }
    SplitContent(
        state = state,
        onAction = { action ->
            when (action) {
                is SplitAction.Choose -> typedChoice = action.choice.name
                is SplitAction.SetRanges -> typedRanges = action.text
                is SplitAction.SetEvery -> typedEvery = action.text
                is SplitAction.SetTargetMb -> typedTarget = action.text
                else -> Unit
            }
            viewModel.onAction(action)
        },
        pictureOf = viewModel::pagePicture,
        onBack = onBack,
        onDone = onDone,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

@Composable
private fun SplitContent(
    state: SplitUiState,
    onAction: (SplitAction) -> Unit,
    /** The picture of a page (from zero) at a width, for the desk. */
    pictureOf: suspend (Int, Int) -> String?,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenDocument: (String) -> Unit,
    modifier: Modifier,
) {
    val title = stringResource(R.string.os_feature_pagetools_impl_split_title)
    val sheet = rememberWorkbenchSheetState()
    val ready = state.status == OrganizeStatus.READY || state.status == OrganizeStatus.SAVING
    val finished = state.resultDocumentIds.isNotEmpty()
    val parts = state.previewParts
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_split_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(SplitAction.Stop) },
    )
    val made = state.resultDocumentIds.size
    // One document made is opened as the next step; several parts are found in the documents list, so only Done is offered for them.
    val openPart = state.resultDocumentIds.singleOrNull()
    val job: WorkbenchJob = when {
        finished -> WorkbenchJob.Done(
            title = pluralStringResource(R.plurals.os_feature_pagetools_impl_split_done, made, made),
            whereItWent = if (state.oversizedPages.isEmpty()) {
                stringResource(R.string.os_feature_pagetools_impl_split_unchanged)
            } else {
                val oversized = state.oversizedPages.size
                pluralStringResource(R.plurals.os_feature_pagetools_impl_split_oversized, oversized, oversized)
            },
            nextStep = stringResource(R.string.os_feature_pagetools_impl_done),
            onNextStep = onDone,
        )

        state.failedWrite -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            onTryAgain = { onAction(SplitAction.Split) },
        )

        working != null -> working

        else -> WorkbenchJob.Ready
    }
    // A size is named only when it reads as a positive number of megabytes; an empty or wrong field names no size.
    val sizeOk = state.choice == SplitChoice.SIZE && SplitViewModel.targetBytesOf(state.targetMbText) > 0L
    val primaryLabel = when {
        finished && openPart != null -> stringResource(R.string.os_feature_pagetools_impl_workbench_open_result)
        finished -> stringResource(R.string.os_feature_pagetools_impl_done)
        parts != null -> pluralStringResource(R.plurals.os_feature_pagetools_impl_split_run_to, parts, parts)
        sizeOk -> stringResource(R.string.os_feature_pagetools_impl_split_run_size, state.targetMbText)
        else -> stringResource(R.string.os_feature_pagetools_impl_split_run)
    }
    // Only a choice that names parts can be run: an empty range or an empty size is not a split yet, and the button says so.
    val canRun = parts != null || sizeOk

    OsWorkbench(
        title = title,
        onBack = onBack,
        primaryLabel = primaryLabel,
        onPrimary = {
            when {
                openPart != null -> onOpenDocument(openPart)
                finished -> onDone()
                else -> onAction(SplitAction.Split)
            }
        },
        primaryEnabled = finished || (ready && !state.busy && canRun),
        page = { SplitDesk(state = state, pictureOf = pictureOf, onBack = onBack) },
        options = { SplitOptions(state = state, onAction = onAction) },
        modifier = modifier,
        meta = state.title.ifEmpty { null },
        job = job,
        sheetState = sheet,
        sheetHeading = parts?.let { pluralStringResource(R.plurals.os_feature_pagetools_impl_split_parts, it, it) },
        advancedInside = if (ready) listOf(stringResource(R.string.os_feature_pagetools_impl_split_mode_size)) else emptyList(),
        advanced = if (ready) ({ SizeAdvanced(state = state, onAction = onAction, sheet = sheet) }) else null,
    )
}

/**
 * The desk: the pages of the document, each shaded by its part. A document that will not open says so on the desk, and one that is
 * still opening is a skeleton page.
 */
@Composable
private fun SplitDesk(state: SplitUiState, pictureOf: suspend (Int, Int) -> String?, onBack: () -> Unit) {
    when (state.status) {
        OrganizeStatus.FAILED -> OsFailure(
            title = stringResource(R.string.os_feature_pagetools_impl_compress_open_failed),
            reason = stringResource(errorTextRes(state.errorKey.orEmpty())),
            fixLabel = stringResource(R.string.os_feature_pagetools_impl_back),
            onFix = onBack,
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.LOADING, OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> OsSkeletonPageStack(
            modifier = Modifier.fillMaxSize(),
        )

        OrganizeStatus.READY, OrganizeStatus.SAVING -> PartsDesk(
            pageCount = state.pageCount,
            parts = state.pageParts,
            pictureOf = pictureOf,
            description = stringResource(R.string.os_feature_pagetools_impl_split_desk_description),
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** The options sheet: the password while the document is locked, otherwise the everyday ways to split. */
@Composable
private fun ColumnScope.SplitOptions(state: SplitUiState, onAction: (SplitAction) -> Unit) {
    when (state.status) {
        OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> {
            PasswordGate(
                status = state.status,
                onOpen = { onAction(SplitAction.Unlock(it)) },
            )
        }

        OrganizeStatus.READY, OrganizeStatus.SAVING -> {
            PdfIntro(pluralStringResource(R.plurals.os_feature_pagetools_impl_split_intro, state.pageCount, state.pageCount))
            if (state.choice == SplitChoice.SIZE) {
                if (SplitViewModel.targetBytesOf(state.targetMbText) > 0L) {
                    PdfIntro(stringResource(R.string.os_feature_pagetools_impl_split_size_summary, state.targetMbText))
                }
                OsTextButton(
                    text = stringResource(R.string.os_feature_pagetools_impl_split_back_to_ranges),
                    onClick = { onAction(SplitAction.Choose(SplitChoice.RANGES)) },
                )
            } else {
                OsSegmentedControl(
                    options = EVERYDAY_SPLITS,
                    selected = state.choice,
                    onSelect = { onAction(SplitAction.Choose(it)) },
                    label = { stringResource(it.labelRes()) },
                )
                when (state.choice) {
                    SplitChoice.RANGES -> PdfTextField(
                        value = state.rangesText,
                        onValueChange = { onAction(SplitAction.SetRanges(it)) },
                        label = stringResource(R.string.os_feature_pagetools_impl_split_ranges_label),
                    )

                    SplitChoice.EVERY -> PdfTextField(
                        value = state.everyText,
                        onValueChange = { onAction(SplitAction.SetEvery(it)) },
                        label = stringResource(R.string.os_feature_pagetools_impl_split_every_label),
                    )

                    else -> PdfIntro(stringResource(R.string.os_feature_pagetools_impl_split_bookmarks_hint))
                }
            }
            // A page no part names is left out of the split, and the person is told which, rather than finding it missing (DF1-005).
            if (state.leftOutPages.isNotEmpty()) {
                PdfIntro(
                    pluralStringResource(
                        R.plurals.os_feature_pagetools_impl_split_left_out,
                        state.leftOutPages.size,
                        SplitViewModel.pageRunsText(state.leftOutPages),
                    ),
                )
            }
            if (!state.failedWrite) state.errorKey?.let { PdfErrorLine(it) }
        }

        OrganizeStatus.LOADING, OrganizeStatus.FAILED -> {
            Unit
        }
    }
}

/** Advanced: the size mode. Its number is typed here, and "Split by size" makes it the choice the desk shows. */
@Composable
private fun ColumnScope.SizeAdvanced(state: SplitUiState, onAction: (SplitAction) -> Unit, sheet: WorkbenchSheetState) {
    PdfTextField(
        value = state.targetMbText,
        onValueChange = { onAction(SplitAction.SetTargetMb(it)) },
        label = stringResource(R.string.os_feature_pagetools_impl_split_size_label),
    )
    Text(
        text = stringResource(R.string.os_feature_pagetools_impl_split_mode_size),
        style = MaterialTheme.typography.bodySmall,
    )
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_pagetools_impl_split_size_button),
        onClick = {
            onAction(SplitAction.Choose(SplitChoice.SIZE))
            sheet.showOptions()
        },
        enabled = !state.busy,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The label of each everyday split choice, as a string resource. */
private fun SplitChoice.labelRes(): Int = when (this) {
    SplitChoice.RANGES -> R.string.os_feature_pagetools_impl_split_mode_ranges
    SplitChoice.EVERY -> R.string.os_feature_pagetools_impl_split_mode_every
    SplitChoice.BOOKMARKS -> R.string.os_feature_pagetools_impl_split_mode_bookmarks
    SplitChoice.SIZE -> R.string.os_feature_pagetools_impl_split_mode_size
}
