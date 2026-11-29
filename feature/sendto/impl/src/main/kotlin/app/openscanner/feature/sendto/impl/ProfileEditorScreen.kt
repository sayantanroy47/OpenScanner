// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.NamedFieldDecoration
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.ui.LocalUndoHost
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
    // The draft is kept in the saved state, so a process the system ends in the background does not lose what was typed. The password
    // is never kept there (see ProfileDraftSaver).
    var kept by rememberSaveable(profileId, stateSaver = ProfileDraftSaver) { mutableStateOf<ProfileDraft?>(null) }
    LaunchedEffect(state.loaded, state.draft) {
        if (!state.loaded) return@LaunchedEffect
        val saved = kept
        // Read before it is written. A ViewModel made after the process was ended holds the profile as it is saved, and the draft the
        // person was typing is put back over it; nothing typed into this ViewModel is ever overwritten this way.
        if (saved != null && state.draft == state.original && saved != state.original) {
            viewModel.restoreDraft(saved)
        } else {
            kept = state.draft
        }
    }
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    // A deleted profile is in Trash (Y1 + Y2): the editor closes and the screen behind offers Undo.
    LaunchedEffect(state.done) {
        if (!state.done) return@LaunchedEffect
        state.trashed?.let { (item, name) ->
            undoHost?.showUndo(resources.getString(R.string.os_feature_sendto_impl_profile_in_trash, name), undoLabel) {
                viewModel.putBack(item)
            }
        }
        onBack()
    }

    // Closing with unsaved edits asks first: the draft is kept nowhere once the editor closes, so a stray tap would lose it.
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave: () -> Unit = { if (state.dirty) confirmDiscard = true else onBack() }
    BackHandler(enabled = state.dirty) { confirmDiscard = true }

    val draft = state.draft
    val format = ExportFormat.fromId(draft.format)
    val presets = ExportPresets.forFormat(format)

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.os_feature_sendto_impl_profile_discard_title)) },
            text = { Text(stringResource(R.string.os_feature_sendto_impl_profile_discard_body)) },
            confirmButton = {
                OsTextButton(text = stringResource(R.string.os_feature_sendto_impl_profile_discard_confirm), onClick = onBack)
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_discard_keep),
                    onClick = { confirmDiscard = false },
                )
            },
        )
    }

    OsScreen(
        title = stringResource(
            if (state.isNew) R.string.os_feature_sendto_impl_profile_new else R.string.os_feature_sendto_impl_profile_edit,
        ),
        modifier = modifier,
        onBack = leave,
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
            ProblemText(state.problems, ProfileProblem.NAME, R.string.os_feature_sendto_impl_profile_error_name)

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
            ProblemText(state.problems, ProfileProblem.DESTINATION, R.string.os_feature_sendto_impl_profile_error_destination)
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
            ProblemText(state.problems, ProfileProblem.SUBFOLDER, R.string.os_feature_sendto_impl_profile_error_subfolder)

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
            ProblemText(state.problems, ProfileProblem.TEMPLATE, R.string.os_feature_sendto_impl_profile_error_template)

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
                FieldLabel(stringResource(R.string.os_feature_sendto_impl_profile_password), Modifier.clearAndSetSemantics { })
                ProfilePasswordField(
                    value = draft.password,
                    onValueChange = viewModel::setPassword,
                    label = stringResource(R.string.os_feature_sendto_impl_profile_password),
                )
                HintText(
                    stringResource(
                        when {
                            // X3-007: a restored profile has the flag but not the secret; it does not send until a password is typed.
                            state.passwordLost && !draft.clearPassword && draft.password.isEmpty() -> {
                                R.string.os_feature_sendto_impl_profile_password_lost
                            }

                            draft.hasPassword && !draft.clearPassword -> {
                                R.string.os_feature_sendto_impl_profile_password_saved
                            }

                            else -> {
                                R.string.os_feature_sendto_impl_profile_password_hint
                            }
                        },
                    ),
                )
                if (draft.hasPassword && !draft.clearPassword) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_sendto_impl_profile_password_remove),
                        onClick = viewModel::removePassword,
                    )
                }
                ProblemText(state.problems, ProfileProblem.PASSWORD, R.string.os_feature_sendto_impl_profile_error_password)
            } else if (draft.hasPassword && !draft.clearPassword) {
                // A10b-101: the saved password stays, unused, so switching back to PDF protects the files again.
                HintText(stringResource(R.string.os_feature_sendto_impl_profile_password_kept))
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_password_remove),
                    onClick = viewModel::removePassword,
                )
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

            if (state.saveFailed) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_profile_save_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = OsTheme.colors.error,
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
                    onClick = viewModel::delete,
                )
            }
            Spacer(Modifier.height(OsSpacing.lg))
        }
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
private fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = OsTheme.colors.inkMuted,
        modifier = modifier.padding(top = OsSpacing.xxs),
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
private fun ProblemText(problems: Set<ProfileProblem>, problem: ProfileProblem, messageRes: Int) {
    if (problem !in problems) return
    Text(
        text = stringResource(messageRes),
        style = MaterialTheme.typography.bodySmall,
        color = OsTheme.colors.error,
    )
}

/**
 * A password field: the characters are masked, and the keyboard is the password one (FR-PDF-007). A Show button beside it reveals the
 * characters while the person checks what they typed; the reveal is not saved, so a process the system ends hides them again.
 */
@Composable
private fun ProfilePasswordField(value: String, onValueChange: (String) -> Unit, label: String) {
    var revealed by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OsSpacing.xs),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.accent),
            visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(OsTheme.shape.chip))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            // The field's label is the line of text above it; the field carries that name here, and the line above is not read again.
            decorationBox = { innerTextField -> NamedFieldDecoration(label, innerTextField) },
        )
        val toggleDescription = stringResource(
            if (revealed) {
                R.string.os_feature_sendto_impl_profile_password_hide_cd
            } else {
                R.string.os_feature_sendto_impl_profile_password_show_cd
            },
        )
        OsTextButton(
            text = stringResource(
                if (revealed) {
                    R.string.os_feature_sendto_impl_profile_password_hide
                } else {
                    R.string.os_feature_sendto_impl_profile_password_show
                },
            ),
            onClick = { revealed = !revealed },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = toggleDescription },
        )
    }
}

/**
 * The draft as the saved state keeps it: every field except the password. A password is never written to the saved state, because the
 * system keeps a copy of it with the app's state; a password typed and not yet saved is the one thing a process death still loses.
 */
private val ProfileDraftSaver: Saver<ProfileDraft?, Any> = listSaver<ProfileDraft?, Any>(
    save = { draft ->
        draft?.let {
            listOf<Any>(
                it.id,
                it.name,
                it.destinationId.orEmpty(),
                it.subfolder,
                it.format,
                it.namingTemplate,
                it.compressionPresetId.orEmpty(),
                it.hasPassword,
                it.clearPassword,
                it.conflict.name,
            )
        } ?: emptyList()
    },
    restore = { list ->
        // Nothing was waiting: the empty list stands for none.
        if (list.isEmpty()) return@listSaver null
        ProfileDraft(
            id = list[0] as Long,
            name = list[1] as String,
            destinationId = (list[2] as String).ifEmpty { null },
            subfolder = list[3] as String,
            format = list[4] as String,
            namingTemplate = list[5] as String,
            compressionPresetId = (list[6] as String).ifEmpty { null },
            hasPassword = list[7] as Boolean,
            clearPassword = list[8] as Boolean,
            conflict = ConflictPolicy.valueOf(list[9] as String),
        )
    },
)
