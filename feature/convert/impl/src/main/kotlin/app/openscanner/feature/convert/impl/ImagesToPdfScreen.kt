// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImagesToPdfOptions
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.osViewModel

/**
 * The Images to PDF tool (FR-CNV-001), wired to its ViewModel.
 *
 * The content is in [ImagesToPdfContent] so a screenshot can draw it from a plain state, without a graph.
 */
@Composable
fun ImagesToPdfScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<ImagesToPdfViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ImagesToPdfContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onDone = onDone,
        modifier = modifier,
    )
}

/** The screen with its state given: the pictures, the options, the one primary action and the outcome. */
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
    val working = state.phase == ConvertPhase.Working
    val done = state.phase == ConvertPhase.Done
    val options = state.plan.options

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 6.dp, end = 18.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_convert_impl_cd_back),
                onClick = onBack,
            )
            Text(
                text = stringResource(R.string.os_feature_convert_impl_images_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            text = stringResource(R.string.os_feature_convert_impl_images_subtitle),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
        )

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
        ) {
            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_convert_impl_images_title),
                art = PaperCutArt.PAGE,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    if (state.plan.images.isEmpty()) {
                        Text(
                            text = stringResource(R.string.os_feature_convert_impl_images_empty),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            text = pluralStringResource(
                                R.plurals.os_feature_convert_impl_images_count,
                                state.plan.images.size,
                                state.plan.images.size,
                            ),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    state.plan.images.forEachIndexed { index, image ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${index + 1}. ${image.name}",
                                color = OsTheme.colors.ink,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            OsIconButton(
                                icon = OsIcons.ChevronUp,
                                contentDescription = stringResource(R.string.os_feature_convert_impl_images_move_up),
                                onClick = { onAction(ImagesToPdfAction.Move(index, -1)) },
                                enabled = index > 0 && !working,
                            )
                            OsIconButton(
                                icon = OsIcons.ChevronDown,
                                contentDescription = stringResource(R.string.os_feature_convert_impl_images_move_down),
                                onClick = { onAction(ImagesToPdfAction.Move(index, 1)) },
                                enabled = index < state.plan.images.lastIndex && !working,
                            )
                            OsIconButton(
                                icon = OsIcons.Remove,
                                contentDescription = stringResource(R.string.os_feature_convert_impl_images_remove),
                                onClick = { onAction(ImagesToPdfAction.Remove(index)) },
                                enabled = !working,
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_convert_impl_images_add),
                        onClick = {
                            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        enabled = !working,
                        icon = OsIcons.Add,
                    )
                }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_images_section_size)) {
                ChoiceRow(
                    listOf(
                        stringResource(R.string.os_feature_convert_impl_size_original) to ImagePageSize.ORIGINAL,
                        stringResource(R.string.os_feature_convert_impl_size_a4) to ImagePageSize.A4,
                        stringResource(R.string.os_feature_convert_impl_size_letter) to ImagePageSize.LETTER,
                    ),
                    selected = options.pageSize,
                    enabled = !working,
                ) { onAction(ImagesToPdfAction.SetPageSize(it)) }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_images_section_orientation)) {
                val auto = stringResource(R.string.os_feature_convert_impl_orientation_auto)
                val portrait = stringResource(R.string.os_feature_convert_impl_orientation_portrait)
                val landscape = stringResource(R.string.os_feature_convert_impl_orientation_landscape)
                ChoiceRow(
                    listOf(
                        auto to PageOrientation.AUTO,
                        portrait to PageOrientation.PORTRAIT,
                        landscape to PageOrientation.LANDSCAPE,
                    ),
                    selected = options.orientation,
                    enabled = !working && options.pageSize != ImagePageSize.ORIGINAL,
                ) { onAction(ImagesToPdfAction.SetOrientation(it)) }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_images_section_margin)) {
                ChoiceRow(
                    listOf(
                        stringResource(R.string.os_feature_convert_impl_margin_none) to PageMargin.NONE,
                        stringResource(R.string.os_feature_convert_impl_margin_small) to PageMargin.SMALL,
                        stringResource(R.string.os_feature_convert_impl_margin_large) to PageMargin.LARGE,
                    ),
                    selected = options.margin,
                    enabled = !working && options.pageSize != ImagePageSize.ORIGINAL,
                ) { onAction(ImagesToPdfAction.SetMargin(it)) }
            }

            OptionGroup(stringResource(R.string.os_feature_convert_impl_images_section_quality)) {
                ChoiceRow(
                    listOf(
                        stringResource(R.string.os_feature_convert_impl_quality_smaller) to 70,
                        stringResource(R.string.os_feature_convert_impl_quality_balanced) to ImagesToPdfOptions.DEFAULT_QUALITY,
                        stringResource(R.string.os_feature_convert_impl_quality_sharper) to 100,
                    ),
                    selected = options.quality,
                    enabled = !working,
                ) { onAction(ImagesToPdfAction.SetQuality(it)) }
            }

            when (val phase = state.phase) {
                ConvertPhase.Working -> StatusLine(stringResource(R.string.os_feature_convert_impl_images_working))
                ConvertPhase.Done -> StatusLine(stringResource(R.string.os_feature_convert_impl_images_queued))
                is ConvertPhase.Failed -> StatusLine(stringResource(phase.failure.messageRes()))
                ConvertPhase.Choosing -> Unit
            }
            if (done && state.skipped > 0) {
                StatusLine(
                    pluralStringResource(
                        R.plurals.os_feature_convert_impl_images_skipped,
                        state.skipped,
                        state.skipped,
                    ),
                )
            }
            Spacer(Modifier.height(24.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            if (done) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_done),
                    onClick = {
                        onAction(ImagesToPdfAction.Reset)
                        onDone()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_convert_impl_images_create),
                    onClick = { onAction(ImagesToPdfAction.Create) },
                    enabled = state.plan.canCreate && !working,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** One option's heading and its choices, in the same card style as every settings group. */
@Composable
internal fun OptionGroup(title: String, content: @Composable () -> Unit) {
    OsSettingsSectionFrame(title = title) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) { content() }
    }
}

/**
 * A row of choices, one selected. Scrolls sideways rather than wrapping, so the choices keep their order at any font size.
 */
@Composable
internal fun <T> ChoiceRow(
    choices: List<Pair<String, T>>,
    selected: T,
    enabled: Boolean,
    onPick: (T) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { (label, value) ->
            OsChip(
                text = label,
                selected = value == selected,
                enabled = enabled,
                onClick = { onPick(value) },
            )
        }
    }
}

/** A status sentence under the options: the progress, the outcome or what went wrong. */
@Composable
internal fun StatusLine(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, start = 4.dp, end = 4.dp),
    )
}
