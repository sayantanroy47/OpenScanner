// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.note.LinkRepository
import app.openscanner.core.data.note.LinkedDocument
import app.openscanner.core.data.note.NoteRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentNote
import app.openscanner.core.model.NoteId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.time.Clock

/**
 * The last change the notes screen made that an Undo can take back (FR-LIB-014).
 *
 * [Edited] carries the words the note had before, so the undo writes them back. [Deleted] needs nothing more: the note is hidden, not
 * removed, until its undo window has passed.
 */
sealed interface NotesChange {
    val note: NoteId

    data class Edited(override val note: NoteId, val previous: String) : NotesChange

    data class Deleted(override val note: NoteId) : NotesChange
}

/**
 * One document's notes (M2 6.6, FR-LIB-014): its typed and spoken notes, and the documents it is linked to.
 *
 * [linkable] is the live library without this document and without the ones already linked, so a link cannot point at itself or be added
 * twice. [lastChange] is the edit or delete the screen offers to undo, or null once it has been offered and dismissed.
 */
data class NotesUiState(
    val loaded: Boolean = false,
    val document: Document? = null,
    val notes: List<DocumentNote> = emptyList(),
    val linked: List<LinkedDocument> = emptyList(),
    val linkable: List<Document> = emptyList(),
    val lastChange: NotesChange? = null,
    val failed: Boolean = false,
    /** How many notes were saved; the screen clears its draft when this moves (A9c-DEF03). */
    val added: Int = 0,
    /** How many text edits were saved; the edit form closes when this moves, and stays open with its words when a save fails. */
    val edited: Int = 0,
)

/** What the person can do on a document's notes. */
sealed interface NotesAction {
    data class AddText(val body: String) : NotesAction

    /** Replaces the words of a text note. The change can be undone until the screen dismisses it. */
    data class EditText(val note: NoteId, val body: String) : NotesAction

    /** Deletes a note, and its recording with it once the undo window has passed. The change can be undone. */
    data class DeleteNote(val note: NoteId) : NotesAction

    /** The undo has been offered and the snackbar has gone; the change is now final. */
    data object DismissChange : NotesAction

    /** Keeps a finished recording. [source] is the recorder's temporary file; it is removed once the note is kept. */
    data class AddVoice(val source: File, val durationMs: Long) : NotesAction

    data class Link(val other: DocumentId) : NotesAction

    data class Unlink(val other: DocumentId) : NotesAction

    data object DismissError : NotesAction
}

/** The notes screen's ViewModel. The document id arrives through the route, so this is an assisted ViewModel. */
@AssistedInject
class NotesViewModel(
    @Assisted private val documentId: DocumentId,
    private val documents: DocumentRepository,
    private val notes: NoteRepository,
    private val links: LinkRepository,
) : ViewModel() {
    /** The extras key the document id travels under. */
    @AssistedFactory
    @ViewModelAssistedFactoryKey(NotesViewModel::class)
    @ContributesIntoMap(AppScope::class, binding<ViewModelAssistedFactory>())
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): NotesViewModel =
            create(extras.get(NOTES_DOCUMENT_ID) ?: error("NotesViewModel needs $NOTES_DOCUMENT_ID"))

        fun create(@Assisted documentId: DocumentId): NotesViewModel
    }

    /** Saves a recording left behind by the screen. Not tied to [viewModelScope]: see [keepLeftRecording]. */
    private val keeping = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val failed = MutableStateFlow(false)
    private val added = MutableStateFlow(0)
    private val edited = MutableStateFlow(0)
    private val lastChange = MutableStateFlow<NotesChange?>(null)

    /** The flags the screen's own changes set, combined into one flow so the state keeps a small arity. */
    private data class Own(val failed: Boolean, val change: NotesChange?, val saved: Int, val edits: Int)

    private val own = combine(failed, lastChange, added, edited) { broken, change, saved, edits ->
        Own(broken, change, saved, edits)
    }

    val state: StateFlow<NotesUiState> = combine(
        documents.observeDocument(documentId),
        notes.observeOf(documentId),
        links.observeLinked(documentId),
        documents.observeLive(),
        own,
    ) { document, noteList, linked, live, flags ->
        val linkedIds = linked.map { it.id }.toSet()
        NotesUiState(
            loaded = true,
            document = document,
            notes = noteList,
            linked = linked,
            linkable = live.filter { it.id != documentId && it.id !in linkedIds },
            lastChange = flags.change,
            failed = flags.failed,
            added = flags.saved,
            edited = flags.edits,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = NotesUiState(),
    )

    init {
        // A deletion older than the undo window can no longer be taken back, so its recording goes now (schema 21).
        viewModelScope.launch {
            // Housekeeping: a purge that fails is tried again at the next start, and nothing on screen waits for it (A9c-X03).
            try {
                notes.purgeDeletedBefore(Clock.System.now().toEpochMilliseconds() - UNDO_WINDOW_MILLIS)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Unit
            }
        }
    }

    /** A write that the repository throws from is shown as a failure, not allowed to end the app (A9c-X03). */
    private fun launchGuarded(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            failed.value = true
        }
    }

    fun onAction(action: NotesAction) {
        launchGuarded {
            when (action) {
                is NotesAction.AddText -> {
                    val saved = notes.addText(documentId, action.body).isSuccess
                    failed.value = !saved
                    if (saved) added.update { it + 1 }
                }

                is NotesAction.EditText -> {
                    val before = notes.editText(action.note, action.body)
                    failed.value = !before.isSuccess
                    if (before.isSuccess) edited.update { it + 1 }
                    before.getOrNull()?.let { lastChange.value = NotesChange.Edited(action.note, it) }
                }

                is NotesAction.DeleteNote -> {
                    val done = notes.delete(action.note)
                    failed.value = !done.isSuccess
                    if (done.isSuccess) lastChange.value = NotesChange.Deleted(action.note)
                }

                NotesAction.DismissChange -> {
                    lastChange.value = null
                }

                is NotesAction.AddVoice -> {
                    val kept = notes.addVoice(documentId, action.source, action.durationMs)
                    // The cache file is the only copy of the recording until the note is kept, so it stays when the save fails.
                    if (kept.isSuccess) action.source.delete()
                    failed.value = !kept.isSuccess
                }

                is NotesAction.Link -> {
                    failed.value = !links.link(documentId, action.other).isSuccess
                }

                is NotesAction.Unlink -> {
                    failed.value = !links.unlink(documentId, action.other).isSuccess
                }

                NotesAction.DismissError -> {
                    failed.value = false
                }
            }
        }
    }

    /**
     * Keeps a recording the screen was making when the person left it (R09c-008): stopped on the way out, it is saved as a note rather
     * than thrown away. It runs on [keeping], which is not cancelled with the view model: the save is still under way when the screen
     * and its view model are cleared. Only the screen's Cancel discards a recording. A save that fails leaves the recording in the cache,
     * as an explicit Stop does.
     */
    fun keepLeftRecording(source: File, durationMs: Long) {
        keeping.launch {
            try {
                if (notes.addVoice(documentId, source, durationMs).isSuccess) source.delete()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Unit
            }
        }
    }

    /**
     * Takes back [change], which is the snackbar's Undo. A plain suspend call rather than an action on [viewModelScope]: an action
     * launched there does nothing once the screen has closed, so an Undo tapped after leaving the notes would silently fail.
     */
    suspend fun undoChange(change: NotesChange): Boolean {
        val restored = try {
            when (change) {
                is NotesChange.Edited -> notes.editText(change.note, change.previous).isSuccess
                is NotesChange.Deleted -> notes.restore(change.note).isSuccess
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            false
        }
        failed.value = !restored
        return restored
    }

    companion object {
        /** The extras key the document id travels under on the notes screen. */
        val NOTES_DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        /** How long a deleted note stays restorable before its recording is removed: the undo snackbar's life, with room to spare. */
        const val UNDO_WINDOW_MILLIS: Long = 5 * 60_000L

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
