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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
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
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentNote
import app.openscanner.core.model.NoteId
import app.openscanner.core.model.NoteKind
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * One document's notes (M2 6.6, FR-LIB-014): typed notes, voice notes, and the documents it is linked to.
 *
 * The microphone is asked for the first time a voice note is recorded, never before. A voice note is recorded, stopped, and kept; it plays
 * back on the same screen. An edit or a delete offers an Undo on the snackbar; a deleted voice note's recording is kept until the undo
 * window has passed.
 */
@Composable
fun NotesScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
    undoHost: UndoHost? = LocalUndoHost.current,
) {
    val viewModel = osAssistedViewModel<NotesViewModel>(
        key = "notes-${documentId.value}",
        extras = documentId.asNotesExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    val player = remember { VoicePlayer() }
    // The microphone and the player are opened off the main thread, so the work that starts them runs in this scope (library-organise #22).
    val voiceScope = rememberCoroutineScope()
    var recording by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf<NoteId?>(null) }
    var micDenied by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            // Leaving while a recording runs keeps it as a note, through the view model: only the Cancel button discards a recording (R09c-008).
            recorder.stop()?.let { viewModel.keepLeftRecording(it.file, it.durationMs) }
            player.stop()
        }
    }

    // The undo snackbar for the last edit or delete, offered once and then dismissed (the library's pattern).
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val editedMessage = stringResource(R.string.os_feature_shelves_impl_notes_edited)
    val deletedMessage = stringResource(R.string.os_feature_shelves_impl_notes_deleted)
    LaunchedEffect(state.lastChange) {
        val change = state.lastChange ?: return@LaunchedEffect
        val message = if (change is NotesChange.Deleted) deletedMessage else editedMessage
        // Cleared from the state at once, so a rotation does not offer the same Undo again. The Undo keeps the change it was offered for:
        // reading it back from the state at the tap would find nothing, because the state was cleared here.
        viewModel.onAction(NotesAction.DismissChange)
        undoHost?.showUndo(message, undoLabel) { viewModel.undoChange(change) }
    }

    // A microphone that would not open (another app or a call has it) is said, so a tap on Record does not look as if nothing happened.
    var recordFailed by remember { mutableStateOf(false) }
    // A recording the recorder would not finish is said, so a tap on Stop does not look as if the note was kept.
    var recordLost by remember { mutableStateOf(false) }
    val startRecording: () -> Unit = {
        voiceScope.launch {
            if (recorder.start()) {
                recording = true
                recordFailed = false
                recordLost = false
            } else {
                recordFailed = true
            }
        }
    }
    val askForMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) startRecording()
    }
    val toggleRecording: () -> Unit = {
        if (recording) {
            recording = false
            val made = recorder.stop()
            if (made != null) {
                viewModel.onAction(NotesAction.AddVoice(made.file, made.durationMs))
            } else {
                recordLost = true
            }
        } else if (hasMicrophone(context)) {
            micDenied = false
            startRecording()
        } else {
            askForMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    OsWorkbenchListFrame(
        title = state.document?.title ?: stringResource(R.string.os_feature_shelves_impl_notes_title),
        onBack = onBack,
        modifier = modifier,
        meta = stringResource(R.string.os_feature_shelves_impl_notes_subtitle),
    ) { contentModifier ->
        NotesContent(
            state = state,
            onDismissError = { viewModel.onAction(NotesAction.DismissError) },
            recording = recording,
            onCancelRecording = {
                recording = false
                recorder.cancel()
            },
            micDenied = micDenied,
            recordFailed = recordFailed,
            recordLost = recordLost,
            playingId = playing,
            onAddText = { viewModel.onAction(NotesAction.AddText(it)) },
            onEditText = { note, body -> viewModel.onAction(NotesAction.EditText(note, body)) },
            onDeleteNote = { note ->
                if (playing == note) {
                    player.stop()
                    playing = null
                }
                viewModel.onAction(NotesAction.DeleteNote(note))
            },
            onToggleRecording = toggleRecording,
            onPlay = { note ->
                note.audioPath?.let { path ->
                    if (playing == note.id) {
                        player.stop()
                        playing = null
                    } else {
                        playing = note.id
                        voiceScope.launch { player.play(path) { playing = null } }
                    }
                }
            },
            onUnlink = { viewModel.onAction(NotesAction.Unlink(it)) },
            onLink = { viewModel.onAction(NotesAction.Link(it)) },
            onOpenDocument = onOpenDocument,
            modifier = contentModifier,
        )
    }
}

/**
 * The notes screen's body, given its state as a value, so the screenshot tests draw it without a ViewModel, a recorder or a player.
 *
 * The draft, the note being edited and the note waiting for its delete confirmation are this body's own, because nothing outside the
 * screen needs them.
 */
@Composable
internal fun NotesContent(
    state: NotesUiState,
    recording: Boolean,
    micDenied: Boolean,
    playingId: NoteId?,
    modifier: Modifier = Modifier,
    /** True when the last Record tap could not open the microphone, so it is said beside the Record button. */
    recordFailed: Boolean = false,
    /** True when a recording could not be finished and kept, so the person is told to record it again. */
    recordLost: Boolean = false,
    onAddText: (String) -> Unit,
    onEditText: (NoteId, String) -> Unit,
    onDeleteNote: (NoteId) -> Unit,
    onToggleRecording: () -> Unit,
    onPlay: (DocumentNote) -> Unit,
    onUnlink: (DocumentId) -> Unit,
    onLink: (DocumentId) -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    onDismissError: (() -> Unit)? = null,
    /** Throws the recording in progress away. Only this discards a recording: leaving the screen keeps it (R09c-008). */
    onCancelRecording: () -> Unit = {},
) {
    // Saved, not remembered: a note being typed survives the process being killed in the background (library-organise #26).
    var draft by rememberSaveable { mutableStateOf("") }
    var pendingAdd by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.added) {
        val sent = pendingAdd ?: return@LaunchedEffect
        if (draft == sent) draft = ""
        pendingAdd = null
    }

    var editing by remember { mutableStateOf<NoteId?>(null) }
    var editDraft by rememberSaveable { mutableStateOf("") }
    // The search over the documents a note can be linked to (A9c-019).
    var linkQuery by rememberSaveable { mutableStateOf("") }
    // The edit form closes only when its save has worked; a save that fails keeps the words typed (A9c-DEF03).
    var pendingEdit by remember { mutableStateOf<NoteId?>(null) }
    LaunchedEffect(state.edited) {
        val sent = pendingEdit ?: return@LaunchedEffect
        if (editing == sent) editing = null
        pendingEdit = null
    }

    // Filtered once per change of the library or of the words typed to find a document, not on every keystroke in the draft above it.
    val linkCandidates = remember(state.linkable, linkQuery) { pickerDocuments(state.linkable, linkQuery) }
    LazyColumn(modifier) {
        item {
            OsBanner(visible = state.failed, onDismiss = onDismissError) {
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
            if (recordFailed) {
                Text(
                    text = stringResource(R.string.os_feature_shelves_impl_notes_record_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.warning,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
            if (recordLost) {
                Text(
                    text = stringResource(R.string.os_feature_shelves_impl_notes_record_lost),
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
                            pendingAdd = draft
                            onAddText(draft)
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    OsSecondaryButton(
                        text = stringResource(
                            if (recording) R.string.os_feature_shelves_impl_notes_stop else R.string.os_feature_shelves_impl_notes_record,
                        ),
                        onClick = onToggleRecording,
                    )
                }
                if (recording) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_shelves_impl_notes_cancel_recording),
                        onClick = onCancelRecording,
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
            if (editing == note.id) {
                EditRow(
                    draft = editDraft,
                    onDraft = { editDraft = it },
                    onSave = {
                        pendingEdit = note.id
                        onEditText(note.id, editDraft)
                    },
                    onCancel = { editing = null },
                )
            } else {
                NoteRow(
                    note = note,
                    isPlaying = playingId == note.id,
                    onPlay = { onPlay(note) },
                    onEdit = if (note.kind == NoteKind.TEXT) {
                        {
                            editDraft = note.body.orEmpty()
                            editing = note.id
                        }
                    } else {
                        null
                    },
                    onDelete = { onDeleteNote(note.id) },
                )
            }
        }
        item { OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_notes_linked)) }
        items(state.linked, key = { it.id.value }) { linked ->
            OsListRow(
                title = linked.title,
                subtitle = pluralStringResource(R.plurals.os_feature_shelves_impl_notes_linked_row, linked.pageCount, linked.pageCount),
                leading = OsIcons.Page,
                trailing = {
                    OsIconButton(
                        icon = OsIcons.Remove,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_unlink),
                        onClick = { onUnlink(linked.id) },
                    )
                },
                onClick = { onOpenDocument(linked.id) },
            )
        }
        item { OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_notes_link_more)) }
        item { PickerSearchField(query = linkQuery, onQuery = { linkQuery = it }) }
        items(linkCandidates, key = { it.id.value }) { candidate ->
            OsListRow(
                title = candidate.title,
                leading = OsIcons.Add,
                onClick = { onLink(candidate.id) },
            )
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun EditRow(
    draft: String,
    onDraft: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = onDraft,
            minLines = 2,
            label = { Text(stringResource(R.string.os_feature_shelves_impl_notes_edit_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row {
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_shelves_impl_notes_save_edit),
                enabled = draft.isNotBlank(),
                onClick = onSave,
            )
            Spacer(Modifier.width(8.dp))
            OsTextButton(
                text = stringResource(R.string.os_feature_shelves_impl_cancel),
                onClick = onCancel,
            )
        }
    }
}

@Composable
private fun NoteRow(
    note: DocumentNote,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val date = formatDay(note.createdAt)
    when (note.kind) {
        NoteKind.TEXT -> OsListRow(
            title = note.body.orEmpty().lineSequence().firstOrNull().orEmpty(),
            subtitle = date,
            leading = OsIcons.Edit,
            trailing = {
                Row {
                    if (onEdit != null) {
                        OsIconButton(
                            icon = OsIcons.Edit,
                            contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_edit),
                            onClick = onEdit,
                        )
                    }
                    OsIconButton(
                        icon = OsIcons.Delete,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_notes_delete),
                        onClick = onDelete,
                    )
                }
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
                            if (isPlaying) {
                                R.string.os_feature_shelves_impl_notes_stop_playing
                            } else {
                                R.string.os_feature_shelves_impl_notes_play
                            },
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
