// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImagesToPdfOptions
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import app.openscanner.core.ui.OsWorkbench
import app.openscanner.core.ui.WorkbenchSheetValue
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberWorkbenchSheetState
import java.io.File

/**
 * The Images to PDF tool (FR-CNV-001), wired to its ViewModel, on the workbench (R.14b).
 *
 * A [pickedUri] is a picture the person chose on "Convert a file": it is added as the first picture, once. The content is in
 * [ImagesToPdfContent] so a screenshot can draw it from a plain state.
 */
@Composable
fun ImagesToPdfScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    pickedUri: String? = null,
) {
    val viewModel = osViewModel<ImagesToPdfViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    OpenedWithFile(uri = remember(pickedUri) { pickedUri?.let(Uri::parse) }) { uri ->
        viewModel.onAction(ImagesToPdfAction.Picked(listOf(uri)))
    }
    ImagesToPdfContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        modifier = modifier,
    )
}

/**
 * The screen with its state given: the composed page on the desk, the pictures under it, three everyday decisions on the sheet, the
 * orientation under Advanced, and the one action that makes the PDF.
 */
@Composable
fun ImagesToPdfContent(
    state: ImagesToPdfUiState,
    onAction: (ImagesToPdfAction) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) onAction(ImagesToPdfAction.Picked(uris))
    }
    // The photo picker lists only the gallery, so a picture saved in Downloads or a cloud folder could not be added (D2). The system file
    // picker reaches every folder and provider; the picture is copied in as soon as it is chosen, so no lasting grant is needed.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onAction(ImagesToPdfAction.Picked(uris))
    }
    val plan = state.plan
    val options = plan.options
    val working = state.phase == ConvertPhase.Working
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val index = chosen.coerceIn(0, (plan.images.size - 1).coerceAtLeast(0))
    val picture: File? = plan.images.getOrNull(index)?.file
    val pictureSize by produceState<IntSize?>(initialValue = null, picture?.absolutePath) {
        value = picture?.let { readPictureSize(it) }
    }
    val layout = ImagesPageLayout.of(
        pageSize = options.pageSize,
        orientation = options.orientation,
        margin = options.margin,
        pictureWidth = pictureSize?.width ?: 1,
        pictureHeight = pictureSize?.height ?: 1,
    )
    val sizeEnabled = !working
    val marginEnabled = !working && options.pageSize != ImagePageSize.ORIGINAL
    val orientationEnabled = !working && options.pageSize != ImagePageSize.ORIGINAL
    val job = convertJob(
        phase = state.phase,
        workingTitle = stringResource(R.string.os_feature_convert_impl_images_working),
        doneTitle = stringResource(R.string.os_feature_convert_impl_images_done_title),
        doneWhere = if (state.skipped > 0) {
            pluralStringResource(R.plurals.os_feature_convert_impl_images_skipped, state.skipped, state.skipped)
        } else {
            stringResource(R.string.os_feature_convert_impl_images_done_where)
        },
        fraction = progressFraction(state.pagesDone, state.pagesTotal),
        count = progressCount(state.pagesDone, state.pagesTotal),
        nextLabel = stringResource(R.string.os_feature_convert_impl_done_back),
        onNext = {
            onAction(ImagesToPdfAction.Reset)
            onDone()
        },
        onTryAgain = { onAction(ImagesToPdfAction.Create) },
        onStop = { onAction(ImagesToPdfAction.Stop) },
    )

    // With no picture yet the options wait folded, so the desk has room to say what to do; they open once pictures are in.
    val imagesSheet = rememberWorkbenchSheetState(
        if (plan.images.isEmpty()) WorkbenchSheetValue.PEEK else WorkbenchSheetValue.OPTIONS,
    )
    LaunchedEffect(plan.images.isEmpty()) {
        if (plan.images.isNotEmpty() && imagesSheet.value == WorkbenchSheetValue.PEEK) imagesSheet.showOptions()
    }
    OsWorkbench(
        title = stringResource(R.string.os_feature_convert_impl_images_title),
        onBack = onBack,
        primaryLabel = stringResource(R.string.os_feature_convert_impl_images_create),
        onPrimary = { onAction(ImagesToPdfAction.Create) },
        primaryEnabled = plan.canCreate && !working,
        page = {
            if (plan.images.isEmpty()) {
                ConvertDeskPage(title = stringResource(R.string.os_feature_convert_impl_images_empty))
            } else {
                ImagesPagePreview(picture = picture, layout = layout)
            }
        },
        pageAspect = layout.aspect,
        pageDescription = picture?.let { plan.images.getOrNull(index)?.name },
        options = {
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_images_section_size))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_size_original) to ImagePageSize.ORIGINAL,
                    stringResource(R.string.os_feature_convert_impl_size_a4) to ImagePageSize.A4,
                    stringResource(R.string.os_feature_convert_impl_size_letter) to ImagePageSize.LETTER,
                ),
                selected = options.pageSize,
                enabled = sizeEnabled,
                onPick = { onAction(ImagesToPdfAction.SetPageSize(it)) },
            )
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_images_section_margin))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_margin_none) to PageMargin.NONE,
                    stringResource(R.string.os_feature_convert_impl_margin_small) to PageMargin.SMALL,
                    stringResource(R.string.os_feature_convert_impl_margin_large) to PageMargin.LARGE,
                ),
                selected = options.margin,
                enabled = marginEnabled,
                onPick = { onAction(ImagesToPdfAction.SetMargin(it)) },
            )
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_images_section_quality))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_quality_smaller) to 70,
                    stringResource(R.string.os_feature_convert_impl_quality_balanced) to ImagesToPdfOptions.DEFAULT_QUALITY,
                    stringResource(R.string.os_feature_convert_impl_quality_sharper) to 100,
                ),
                selected = options.quality,
                enabled = !working,
                onPick = { onAction(ImagesToPdfAction.SetQuality(it)) },
            )
        },
        sheetHeading = if (plan.images.isEmpty()) {
            null
        } else {
            pluralStringResource(R.plurals.os_feature_convert_impl_images_count, plan.images.size, plan.images.size)
        },
        job = job,
        sheetState = imagesSheet,
        advancedInside = listOf(stringResource(R.string.os_feature_convert_impl_advanced_orientation)),
        advanced = {
            ConvertLabel(stringResource(R.string.os_feature_convert_impl_images_section_orientation))
            ConvertChoices(
                choices = listOf(
                    stringResource(R.string.os_feature_convert_impl_orientation_auto) to PageOrientation.AUTO,
                    stringResource(R.string.os_feature_convert_impl_orientation_portrait) to PageOrientation.PORTRAIT,
                    stringResource(R.string.os_feature_convert_impl_orientation_landscape) to PageOrientation.LANDSCAPE,
                ),
                selected = options.orientation,
                enabled = orientationEnabled,
                onPick = { onAction(ImagesToPdfAction.SetOrientation(it)) },
            )
        },
        belowPage = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                // A removed picture can be put back for a few seconds, so a removal by mistake costs nothing (A5b-022).
                state.removed?.let {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_convert_impl_images_undo_remove),
                        onClick = { onAction(ImagesToPdfAction.UndoRemove) },
                    )
                }
                if (plan.images.isNotEmpty()) {
                    PictureStrip(images = plan.images, selected = index, onSelect = { chosen = it })
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs)) {
                        OsIconButton(
                            icon = OsIcons.ChevronUp,
                            contentDescription = stringResource(R.string.os_feature_convert_impl_images_move_up),
                            onClick = {
                                onAction(ImagesToPdfAction.Move(index, -1))
                                chosen = index - 1
                            },
                            enabled = index > 0 && !working,
                        )
                        OsIconButton(
                            icon = OsIcons.ChevronDown,
                            contentDescription = stringResource(R.string.os_feature_convert_impl_images_move_down),
                            onClick = {
                                onAction(ImagesToPdfAction.Move(index, 1))
                                chosen = index + 1
                            },
                            enabled = index < plan.images.lastIndex && !working,
                        )
                        OsIconButton(
                            icon = OsIcons.Remove,
                            contentDescription = stringResource(R.string.os_feature_convert_impl_images_remove),
                            onClick = { onAction(ImagesToPdfAction.Remove(index)) },
                            enabled = !working,
                        )
                    }
                }
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_images_add),
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    enabled = !working,
                    icon = OsIcons.Add,
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_images_add_files),
                    onClick = { filePicker.launch(arrayOf("image/*")) },
                    enabled = !working,
                    icon = OsIcons.Page,
                )
            }
        },
        modifier = modifier,
    )
}

/** A small heading over one everyday choice on the sheet, in the muted ink the sheet's notes use. */
@Composable
internal fun ConvertLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.labelLarge,
        modifier = modifier,
    )
}
