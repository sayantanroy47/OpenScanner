// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.impl.R

/**
 * The profile editor (M7 phase 7.1, FR-SND-008): a profile's name, destination, folder, format, file name, compression, password and
 * conflict rule.
 *
 * Every choice is one the send already has, so the editor adds no new rule: the destinations are the ones the share sheet offers, the
 * formats are the single-file formats a send writes, the presets are the built-in ones for the chosen format, and the conflict rules are
 * [ConflictPolicy]. A problem is shown under the field it belongs to, once the person has tried to save.
 */
@Composable
fun ProfileEditorScreen(profileId: Long?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = osViewModel<ProfileEditorViewModel>(key = "profile-editor-${profileId ?: "new"}")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(profileId) { viewModel.load(profileId) }
    LaunchedEffect(state.done) { if (state.done) onBack() }

    val draft = state.draft
    val format = ExportFormat.fromId(draft.format)
    val presets = ExportPresets.forFormat(format)
    var confirmDelete by remember { mutableStateOf(false) }

    OsScreen(
        title = stringResource(if (state.isNew) R.string.os_feature_sendto_impl_profile_new else R.string.os_feature_sendto_impl_profile_edit),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        if (!state.loaded) return@OsScreen

        Column(
            contentModifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.sm),
        ) {
            OsTextField(
                value = draft.name,
                onValueChange = viewModel::setName,
                label = stringResource(R.string.os_feature_sendto_impl_profile_name),
            )
            problemText(state.problems, ProfileProblem.NAME, R.string.os_feature_sendto_impl_profile_error_name)

            FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_destination))
            if (state.destinations.isEmpty()) {
                HintText(stringResource(R.string.os_feature_sendto_impl_profile_no_destinations))
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                ) {
                    state.destinations.forEach { destination ->
                        OsChip(
                            text = destination.label(context),
                            selected = draft.destinationId == destination.id,
                            onClick = { viewModel.setDestination(destination.id) },
                        )
                    }
                }
            }
            problemText(state.problems, ProfileProblem.DESTINATION, R.string.os_feature_sendto_impl_profile_error_destination)
            // The folder destination has one root for every send; the profile only names a folder inside it, so say where that is.
            if (draft.destinationId == DestinationIds.FOLDER) {
                HintText(stringResource(R.string.os_feature_sendto_impl_profile_folder_hint))
            }

            OsTextField(
                value = draft.subfolder,
                onValueChange = viewModel::setSubfolder,
                label = stringResource(R.string.os_feature_sendto_impl_profile_subfolder),
            )
            HintText(stringResource(R.string.os_feature_sendto_impl_profile_subfolder_hint))
            problemText(state.problems, ProfileProblem.SUBFOLDER, R.string.os_feature_sendto_impl_profile_error_subfolder)

            FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_format))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                state.formats.forEach { choice ->
                    OsChip(
                        text = choice.id.uppercase(),
                        selected = draft.format == choice.id,
                        onClick = { viewModel.setFormat(choice.id) },
                    )
                }
            }

            OsTextField(
                value = draft.namingTemplate,
                onValueChange = viewModel::setNamingTemplate,
                label = stringResource(R.string.os_feature_sendto_impl_profile_naming),
            )
            HintText(stringResource(R.string.os_feature_sendto_impl_profile_naming_hint))
            problemText(state.problems, ProfileProblem.TEMPLATE, R.string.os_feature_sendto_impl_profile_error_template)

            if (presets.isNotEmpty()) {
                FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_compression))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                ) {
                    OsChip(
                        text = stringResource(R.string.os_feature_sendto_impl_profile_compression_none),
                        selected = draft.compressionPresetId == null,
                        onClick = { viewModel.setCompression(null) },
                    )
                    presets.forEach { preset ->
                        OsChip(
                            text = stringResource(presetLabel(preset.id)),
                            selected = draft.compressionPresetId == preset.id,
                            onClick = { viewModel.setCompression(preset.id) },
                        )
                    }
                }
            }

            if (format == ExportFormat.PDF) {
                FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_password))
                ProfilePasswordField(
                    value = draft.password,
                    onValueChange = viewModel::setPassword,
                )
                HintText(
                    stringResource(
                        if (draft.hasPassword && !draft.clearPassword) {
                            R.string.os_feature_sendto_impl_profile_password_saved
                        } else {
                            R.string.os_feature_sendto_impl_profile_password_hint
                        },
                    ),
                )
                if (draft.hasPassword && !draft.clearPassword) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_sendto_impl_profile_password_remove),
                        onClick = viewModel::removePassword,
                    )
                }
                problemText(state.problems, ProfileProblem.PASSWORD, R.string.os_feature_sendto_impl_profile_error_password)
            }

            FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_conflict))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
            ) {
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_conflict_keep),
                    selected = draft.conflict == ConflictPolicy.KEEP_BOTH,
                    onClick = { viewModel.setConflict(ConflictPolicy.KEEP_BOTH) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_conflict_replace),
                    selected = draft.conflict == ConflictPolicy.REPLACE,
                    onClick = { viewModel.setConflict(ConflictPolicy.REPLACE) },
                )
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_conflict_skip),
                    selected = draft.conflict == ConflictPolicy.SKIP,
                    onClick = { viewModel.setConflict(ConflictPolicy.SKIP) },
                )
            }

            Spacer(Modifier.height(OsSpacing.xs))
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_sendto_impl_profile_save),
                onClick = viewModel::save,
                modifier = Modifier.fillMaxWidth(),
            )
            if (!state.isNew) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_delete),
                    onClick = { confirmDelete = true },
                )
            }
            Spacer(Modifier.height(OsSpacing.lg))
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.os_feature_sendto_impl_profile_delete_title)) },
            text = { Text(stringResource(R.string.os_feature_sendto_impl_profile_delete_message)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_delete_confirm),
                    onClick = {
                        confirmDelete = false
                        viewModel.delete()
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_cancel),
                    onClick = { confirmDelete = false },
                )
            },
        )
    }
}

/** The name a built-in compression preset is shown as. The keys are the preset ids. */
private fun presetLabel(presetId: String): Int = when (presetId) {
    "smallest" -> R.string.os_feature_sendto_impl_preset_smallest
    "email_5mb" -> R.string.os_feature_sendto_impl_preset_email_5mb
    "email_10mb" -> R.string.os_feature_sendto_impl_preset_email_10mb
    "print_quality" -> R.string.os_feature_sendto_impl_preset_print_quality
    "images_zip" -> R.string.os_feature_sendto_impl_preset_images_zip
    else -> R.string.os_feature_sendto_impl_preset_searchable_text
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(top = OsSpacing.xxs),
    )
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.inkMuted,
    )
}

/** The line under a field when [problem] is one of [problems]. Nothing is shown before the person has tried to save. */
@Composable
private fun problemText(problems: Set<ProfileProblem>, problem: ProfileProblem, messageRes: Int) {
    if (problem !in problems) return
    Text(
        text = stringResource(messageRes),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.error,
    )
}

/** A password field: the characters are masked, and the keyboard is the password one (FR-PDF-007). */
@Composable
private fun ProfilePasswordField(value: String, onValueChange: (String) -> Unit) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = OsTheme.colors.ink),
        cursorBrush = SolidColor(OsTheme.colors.accent),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .background(OsTheme.colors.field)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    )
}
