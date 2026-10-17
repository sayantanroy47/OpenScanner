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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * One document's notes (M2 6.6, FR-LIB-014): its typed and spoken notes, and the documents it is linked to.
 *
 * [linkable] is the live library without this document and without the ones already linked, so a link cannot point at itself or be added
 * twice.
 */
data class NotesUiState(
    val loaded: Boolean = false,
    val document: Document? = null,
    val notes: List<DocumentNote> = emptyList(),
    val linked: List<LinkedDocument> = emptyList(),
    val linkable: List<Document> = emptyList(),
    val failed: Boolean = false,
)

/** What the person can do on a document's notes. */
sealed interface NotesAction {
    data class AddText(val body: String) : NotesAction

    /** Keeps a finished recording. [source] is the recorder's temporary file; it is removed once the note is kept. */
    data class AddVoice(val source: File, val durationMs: Long) : NotesAction

    /** Deletes a note and its recording. The screen asks first. */
    data class DeleteNote(val note: NoteId) : NotesAction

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

    private val failed = MutableStateFlow(false)

    val state: StateFlow<NotesUiState> = combine(
        documents.observeDocument(documentId),
        notes.observeOf(documentId),
        links.observeLinked(documentId),
        documents.observeLive(),
        failed,
    ) { document, noteList, linked, live, broken ->
        val linkedIds = linked.map { it.id }.toSet()
        NotesUiState(
            loaded = true,
            document = document,
            notes = noteList,
            linked = linked,
            linkable = live.filter { it.id != documentId && it.id !in linkedIds },
            failed = broken,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = NotesUiState(),
    )

    fun onAction(action: NotesAction) {
        viewModelScope.launch {
            when (action) {
                is NotesAction.AddText -> {
                    failed.value = !notes.addText(documentId, action.body).isSuccess
                }

                is NotesAction.AddVoice -> {
                    val kept = notes.addVoice(documentId, action.source, action.durationMs)
                    action.source.delete()
                    failed.value = !kept.isSuccess
                }

                is NotesAction.DeleteNote -> {
                    failed.value = !notes.delete(action.note).isSuccess
                }

                is NotesAction.Link -> {
                    failed.value = !links.link(documentId, action.other).isSuccess
                }

                is NotesAction.Unlink -> {
                    failed.value = !links.unlink(documentId, action.other).isSuccess
                }

                NotesAction.DismissError -> failed.value = false
            }
        }
    }

    companion object {
        /** The extras key the document id travels under on the notes screen. */
        val NOTES_DOCUMENT_ID: CreationExtras.Key<DocumentId> = object : CreationExtras.Key<DocumentId> {}

        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
