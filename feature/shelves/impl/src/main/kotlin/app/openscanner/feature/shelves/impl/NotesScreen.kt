// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentNote
import app.openscanner.core.model.NoteId
import app.openscanner.core.model.NoteKind
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import java.util.Locale

/**
 * One document's notes (M2 6.6, FR-LIB-014): typed notes, voice notes, and the documents it is linked to.
 *
 * The microphone is asked for the first time a voice note is recorded, never before. A voice note is recorded, stopped, and kept; it plays
 * back on the same screen. Deleting a note asks first, because nothing brings a deleted recording back.
 */
@Composable
fun NotesScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<NotesViewModel>(
        key = "notes-${documentId.value}",
        extras = documentId.asNotesExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    val player = remember { VoicePlayer() }
    var recording by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf<NoteId?>(null) }
    var pendingDelete by remember { mutableStateOf<NoteId?>(null) }
    var draft by remember { mutableStateOf("") }
    var micDenied by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            recorder.cancel()
            player.stop()
        }
    }

    val askForMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted && recorder.start()) recording = true
    }
    val toggleRecording: () -> Unit = {
        if (recording) {
            recording = false
            recorder.stop()?.let { made ->
                viewModel.onAction(NotesAction.AddVoice(made.file, made.durationMs))
            }
        } else if (hasMicrophone(context)) {
            micDenied = false
            if (recorder.start()) recording = true
        } else {
            askForMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    OsScreen(
        title = state.document?.title ?: stringResource(R.string.os_feature_shelves_impl_notes_title),
        modifier = modifier,
        subtitle = stringResource(R.string.os_feature_shelves_impl_notes_subtitle),
        trailing = {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_shelves_impl_back),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
                if (micDenied) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_notes_mic_denied),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.warning,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                    )
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        minLines = 2,
                        label = { Text(stringResource(R.string.os_feature_shelves_impl_notes_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row {
                        OsPrimaryButton(
                            text = stringResource(R.string.os_feature_shelves_impl_notes_add_text),
                            enabled = draft.isNotBlank(),
                            onClick = {
                                viewModel.onAction(NotesAction.AddText(draft))
                                draft = ""
                            },
                        )
                        Spacer(Modifier.width(8.dp))
                        OsSecondaryButton(
                            text = stringResource(
                                if (recording) R.string.os_feature_shelves_impl_notes_stop else R.string.os_feature_shelves_impl_notes_record,
                            ),
                            onClick = toggleRecording,
                        )
                    }
                }
            }
            item { OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_notes_heading)) }
            if (state.loaded && state.notes.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_notes_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = OsTheme.colors.inkMuted,
                        modifier = Modifier.padding(horizontal = 22.dp),
                    )
                }
            }
            items(state.notes, key = { it.id.value }) { note ->
                NoteRow(
                    note = note,
                    isPlaying = playing == note.id,
                    onPlay = {
                        note.audioPath?.let { path ->
                            if (playing == note.id) {
                                player.stop()
                                playing = null
                            } else {
                                player.play(path) { playing = null }
                                playing = note.id
                            }
                        }
                    },
                    onDelete = { pendingDelete = note.id },
                )
            }
            item { OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_notes_linked)) }
            items(state.linked, key = { it.id.value }) { linked ->
                OsListRow(
                    title = linked.title,
                    subtitle = stringResource(R.string.os_feature_shelves_impl_notes_linked_row, linked.pageCount),
                    leading = OsIcons.Page,
                    trailing = {
                        OsIconButton(
                            icon = OsIcons.Remove,
                            contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_unlink),
                            onClick = { viewModel.onAction(NotesAction.Unlink(linked.id)) },
                        )
                    },
                    onClick = { onOpenDocument(linked.id) },
                )
            }
            item { OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_notes_link_more)) }
            items(state.linkable, key = { it.id.value }) { candidate ->
                OsListRow(
                    title = candidate.title,
                    leading = OsIcons.Add,
                    onClick = { viewModel.onAction(NotesAction.Link(candidate.id)) },
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    pendingDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.os_feature_shelves_impl_notes_delete_title)) },
            text = { Text(stringResource(R.string.os_feature_shelves_impl_notes_delete_message)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_notes_delete_confirm),
                    onClick = {
                        pendingDelete = null
                        if (playing == note) {
                            player.stop()
                            playing = null
                        }
                        viewModel.onAction(NotesAction.DeleteNote(note))
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_cancel),
                    onClick = { pendingDelete = null },
                )
            },
        )
    }
}

@Composable
private fun NoteRow(
    note: DocumentNote,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    val date = formatDay(note.createdAt)
    when (note.kind) {
        NoteKind.TEXT -> OsListRow(
            title = note.body.orEmpty().lineSequence().firstOrNull().orEmpty(),
            subtitle = date,
            leading = OsIcons.Edit,
            trailing = {
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_delete),
                    onClick = onDelete,
                )
            },
        )

        NoteKind.VOICE -> OsListRow(
            title = stringResource(R.string.os_feature_shelves_impl_notes_voice_title),
            subtitle = "${formatDuration(note.durationMs ?: 0L)} · $date",
            leading = OsIcons.Edit,
            trailing = {
                Row {
                    OsIconButton(
                        icon = if (isPlaying) OsIcons.Close else OsIcons.ChevronRight,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.os_feature_shelves_impl_notes_stop_playing else R.string.os_feature_shelves_impl_notes_play,
                        ),
                        onClick = onPlay,
                    )
                    OsIconButton(
                        icon = OsIcons.Delete,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_delete),
                        onClick = onDelete,
                    )
                }
            },
        )
    }
}

/** A length as minutes and seconds, "1:05". Digits are the same in every locale this app ships. */
internal fun formatDuration(millis: Long): String {
    val seconds = (millis / MILLIS_PER_SECOND).coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%d:%02d", seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
}

/** Whether the app already has the microphone permission, so a voice note can start without asking. */
private fun hasMicrophone(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun DocumentId.asNotesExtras(): CreationExtras =
    MutableCreationExtras().apply { set(NotesViewModel.NOTES_DOCUMENT_ID, this@asNotesExtras) }

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
