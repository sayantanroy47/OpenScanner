// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsFailure
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSkeletonPageStack
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.AdvancedOptionRow
import app.openscanner.core.ui.OsBeforeAfter
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.PageThumbnail
import app.openscanner.core.ui.SplitHolder
import app.openscanner.core.ui.WorkbenchJob
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.rememberSplit
import app.openscanner.engine.pdf.PdfCompression
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** How long the setting must stay put before its preview is drawn, so a run of taps draws only the last. */
private const val PREVIEW_DELAY_MS = 200L

/**
 * Makes one PDF document smaller (FR-PDF-004, R.14a): the first page on the desk, before and after the chosen setting, a Quality and a
 * Colour the person picks, or a size limit the writer searches for. The primary action names the predicted size. [onExpert] opens the
 * expert screen from the Advanced row; null leaves that row out.
 */
@Composable
fun CompressScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    onExpert: (() -> Unit)? = null,
    /** Opens the compressed copy, which the finished card offers first (A6b-022). */
    onOpenDocument: (String) -> Unit = {},
) {
    val viewModel = osAssistedViewModel<CompressViewModel>(
        key = "pdf-compress-${documentId.value}",
        extras = documentId.asPdfExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    CompressContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        onOpenDocument = onOpenDocument,
        onExpert = onExpert,
        modifier = modifier,
    )
}

@Composable
private fun CompressContent(
    state: CompressUiState,
    onAction: (CompressAction) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenDocument: (String) -> Unit,
    onExpert: (() -> Unit)?,
    modifier: Modifier,
) {
    val title = stringResource(R.string.os_feature_pagetools_impl_action_compress)
    val predicted = state.predictedBytes
    val finished = state.resultDocumentId != null
    val ready = state.status == OrganizeStatus.READY || state.status == OrganizeStatus.SAVING
    val failedKey = state.errorKey
    val picture = rememberComparePicture(state.thumbPath, state.chosen)
    val split = rememberSplit()

    // The write counts its pages as it goes, so a long compress shows how far it has got, as Merge does (A6-021).
    val working = workingJobOrNull(
        title = stringResource(R.string.os_feature_pagetools_impl_compress_working),
        busy = state.busy,
        done = state.progressDone,
        total = state.progressTotal,
        onStop = { onAction(CompressAction.Stop) },
    )
    val job: WorkbenchJob = when {
        finished -> WorkbenchJob.Done(
            title = stringResource(R.string.os_feature_pagetools_impl_compress_made),
            whereItWent = stringResource(
                R.string.os_feature_pagetools_impl_compress_saved,
                byteText(state.resultBytes ?: predicted ?: 0L),
            ),
            nextStep = stringResource(R.string.os_feature_pagetools_impl_done),
            onNextStep = onDone,
        )

        working != null -> working

        ready && failedKey != null -> WorkbenchJob.Failed(
            reason = stringResource(errorTextRes(failedKey)),
            // In target mode the failure is about the size typed, so Try again applies the size again rather than compressing a setting not chosen.
            onTryAgain = { onAction(if (state.targetMode) CompressAction.ApplyTarget else CompressAction.Compress) },
        )

        else -> WorkbenchJob.Ready
    }

    val primaryLabel = when {
        finished -> stringResource(R.string.os_feature_pagetools_impl_workbench_open_result)
        state.busy -> stringResource(R.string.os_feature_pagetools_impl_compress_working)
        predicted != null -> stringResource(R.string.os_feature_pagetools_impl_compress_run_to, byteText(predicted))
        else -> title
    }

    OsWorkbench(
        title = title,
        onBack = onBack,
        onPrimary = {
            when {
                finished -> state.resultDocumentId?.let(onOpenDocument) ?: onDone()
                else -> onAction(CompressAction.Compress)
            }
        },
        primaryLabel = primaryLabel,
        primaryEnabled = finished || (ready && state.chosen != null && !state.busy),
        page = { ComparePage(state = state, picture = picture, split = split, onBack = onBack) },
        options = { CompressOptions(state = state, onAction = onAction) },
        modifier = modifier,
        meta = state.title.ifEmpty { null },
        job = job,
        sheetHeading = predicted?.let { byteText(it) },
        sheetHeadingMeta = if (predicted != null) {
            stringResource(R.string.os_feature_pagetools_impl_compress_from, byteText(state.originalBytes))
        } else {
            null
        },
        advancedInside = if (onExpert != null && ready) {
            listOf(stringResource(R.string.os_feature_pagetools_impl_action_expert))
        } else {
            emptyList()
        },
        advanced = if (onExpert != null && ready) ({ ExpertRow(onOpen = onExpert) }) else null,
        pageDescription = stringResource(R.string.os_feature_pagetools_impl_compress_page_description),
    )
}

/**
 * The first page on the desk: before and after the chosen setting, split by a handle. While the document opens it is a skeleton page;
 * when it will not open, the reason is said on the page.
 */
@Composable
private fun ComparePage(state: CompressUiState, picture: String?, split: SplitHolder, onBack: () -> Unit) {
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

        OrganizeStatus.READY, OrganizeStatus.SAVING -> OsBeforeAfter(
            before = { PageThumbnail(path = state.thumbPath, contentDescription = null, modifier = Modifier.fillMaxSize()) },
            after = { PageThumbnail(path = picture, contentDescription = null, modifier = Modifier.fillMaxSize()) },
            split = split.value,
            onSplitChange = split.onChange,
            modifier = Modifier.fillMaxSize(),
            beforeFigure = state.originalBytes.takeIf { it > 0L }?.let { byteText(it) },
            afterFigure = state.predictedBytes?.let { byteText(it) },
        )
    }
}

/** The options sheet: the password while the document is locked, otherwise the everyday choices. */
@Composable
private fun ColumnScope.CompressOptions(state: CompressUiState, onAction: (CompressAction) -> Unit) {
    when (state.status) {
        OrganizeStatus.PASSWORD_REQUIRED, OrganizeStatus.WRONG_PASSWORD -> PasswordGate(
            status = state.status,
            onOpen = { onAction(CompressAction.Unlock(it)) },
        )

        OrganizeStatus.READY, OrganizeStatus.SAVING -> ReadyOptions(state = state, onAction = onAction)

        OrganizeStatus.LOADING, OrganizeStatus.FAILED -> Unit
    }
}

@Composable
private fun ColumnScope.ReadyOptions(state: CompressUiState, onAction: (CompressAction) -> Unit) {
    OsSwitchRow(
        title = stringResource(R.string.os_feature_pagetools_impl_compress_target_chip),
        checked = state.targetMode,
        onCheckedChange = { on ->
            onAction(if (on) CompressAction.ChooseTarget else CompressAction.ChooseQuality(state.quality))
        },
    )
    if (state.targetMode) {
        PdfTextField(
            value = state.targetMbText,
            onValueChange = { onAction(CompressAction.SetTargetMb(it)) },
            label = stringResource(R.string.os_feature_pagetools_impl_compress_target_label),
        )
        OsSecondaryButton(
            text = stringResource(R.string.os_feature_pagetools_impl_compress_apply),
            onClick = { onAction(CompressAction.ApplyTarget) },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.chosen != null && !state.targetReached) {
            Text(
                text = stringResource(R.string.os_feature_pagetools_impl_compress_unreached),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
        }
    } else {
        OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_compress_quality_label))
        OsSegmentedControl(
            options = CompressQuality.entries,
            selected = state.quality,
            onSelect = { onAction(CompressAction.ChooseQuality(it)) },
            label = { stringResource(qualityLabelRes(it)) },
        )
        OsSectionHeader(text = stringResource(R.string.os_feature_pagetools_impl_compress_colour_label))
        OsSegmentedControl(
            options = CompressColour.entries,
            selected = state.colour,
            onSelect = { onAction(CompressAction.ChooseColour(it)) },
            label = { stringResource(colourLabelRes(it)) },
        )
    }
}

/** The Advanced row's expert compression: the same screen as before, reached from here. */
@Composable
private fun ColumnScope.ExpertRow(onOpen: () -> Unit) {
    AdvancedOptionRow(
        name = stringResource(R.string.os_feature_pagetools_impl_action_expert),
        description = stringResource(R.string.os_feature_pagetools_impl_tool_expert_subtitle),
        onClick = onOpen,
    )
}

/**
 * The picture the after side shows: the first page drawn at [setting], from the cache when it was drawn before. It waits for the setting
 * to settle, and shows nothing (the paper) until it is ready, rather than a picture of another setting.
 */
@Composable
private fun rememberComparePicture(thumbPath: String?, setting: PdfCompression?): String? {
    val context = LocalContext.current
    val picture by produceState<String?>(initialValue = null, thumbPath, setting) {
        value = null
        if (thumbPath == null || setting == null) return@produceState
        delay(PREVIEW_DELAY_MS)
        value = withContext(Dispatchers.IO) {
            CompressPreview.pictureFor(context.cacheDir, File(thumbPath), setting)?.path
        }
    }
    return picture
}

/** A size in the unit a person reads it in: kilobytes below a megabyte, megabytes above. */
@Composable
internal fun byteText(bytes: Long): String {
    val megabyte = 1_048_576.0
    return if (bytes >= megabyte) {
        stringResource(R.string.os_feature_pagetools_impl_size_megabytes, "%.1f".format(bytes / megabyte))
    } else {
        stringResource(R.string.os_feature_pagetools_impl_size_kilobytes, "%.0f".format(bytes / 1024.0))
    }
}

private fun qualityLabelRes(quality: CompressQuality): Int = when (quality) {
    CompressQuality.BEST -> R.string.os_feature_pagetools_impl_quality_best
    CompressQuality.BALANCED -> R.string.os_feature_pagetools_impl_quality_balanced
    CompressQuality.SMALLEST -> R.string.os_feature_pagetools_impl_quality_smallest
}

private fun colourLabelRes(colour: CompressColour): Int = when (colour) {
    CompressColour.IN_COLOUR -> R.string.os_feature_pagetools_impl_colour_in_colour
    CompressColour.GREY -> R.string.os_feature_pagetools_impl_colour_grey
    CompressColour.BLACK_AND_WHITE -> R.string.os_feature_pagetools_impl_colour_black_and_white
}
