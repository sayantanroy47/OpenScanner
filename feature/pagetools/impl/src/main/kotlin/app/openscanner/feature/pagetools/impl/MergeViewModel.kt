// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.domain.pdf.MergeRequest
import app.openscanner.core.domain.pdf.PageRanges
import app.openscanner.core.domain.pdf.PageSelection
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOpenResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One PDF document in the merge, in the order it will appear.
 *
 * [pageCount] is zero while the document is [locked]: its pages cannot be counted until its password is given. [range] is the
 * page range the person typed, blank for every page. [password] is held in memory for this merge only.
 */
data class MergeEntry(
    val documentId: DocumentId,
    val title: String,
    val pageCount: Int,
    val locked: Boolean,
    val password: String?,
    val range: String = "",
    val keepBookmarks: Boolean = true,
    /** The document's cover picture, for the strip of documents on the desk. */
    val thumbPath: String? = null,
)

data class MergeUiState(
    /** PDF documents in the library, offered to add. */
    val library: List<Document> = emptyList(),
    val entries: List<MergeEntry> = emptyList(),
    val outputTitle: String = "",
    /** One top-level bookmark per merged file, named after it (the PRD's optional bookmark per merged file). */
    val bookmarkEachFile: Boolean = true,
    val busy: Boolean = false,
    /** Pages written so far in the merge, out of [progressTotal] (both zero until the write has counted them). */
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val errorKey: String? = null,
    /** True when the merge itself failed: nothing was written, and the screen offers Try again. */
    val failedWrite: Boolean = false,
    /** The merged document's id once the merge is written; the screen opens it. */
    val resultDocumentId: String? = null,
) {
    /** Whether the merge can run: at least two documents, each open and with a page to take. */
    val canMerge: Boolean
        get() = !busy && entries.size >= 2 && entries.none { it.locked }
}

sealed interface MergeAction {
    /** Starts the merge, with [initialDocumentId] already in it when the route named one, and [defaultTitle] for the output. */
    data class Start(val initialDocumentId: DocumentId?, val defaultTitle: String) : MergeAction

    data class Add(val documentId: DocumentId) : MergeAction

    data class Remove(val index: Int) : MergeAction

    data class Move(val index: Int, val delta: Int) : MergeAction

    data class SetRange(val index: Int, val range: String) : MergeAction

    data class SetKeepBookmarks(val index: Int, val keep: Boolean) : MergeAction

    data class Unlock(val index: Int, val password: String) : MergeAction

    data class SetOutputTitle(val title: String) : MergeAction

    data class SetBookmarkEachFile(val value: Boolean) : MergeAction

    data object Merge : MergeAction

    data object DismissMessage : MergeAction
}

/**
 * Merges several PDF documents into one (FR-PDF-002). The order of the list is the order of the pages; each document can give a
 * page range, and keeps its bookmarks, and the whole can carry one bookmark per file.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class MergeViewModel(
    private val tools: PdfToolApi,
) : ViewModel() {
    private val screen = MutableStateFlow(MergeUiState())
    val state: StateFlow<MergeUiState> = screen.asStateFlow()

    private var defaultTitle: String = ""

    /** Whether the screen's first Start has been handled; the screen sends Start again on a rotation. */
    private var started = false

    /** The documents being added now, so a second tap on a document adds it once. */
    private val adding = HashSet<DocumentId>()

    init {
        viewModelScope.launch {
            tools.pdfDocuments().collect { documents -> screen.update { it.copy(library = documents) } }
        }
    }

    fun onAction(action: MergeAction) {
        when (action) {
            is MergeAction.Start -> start(action)
            is MergeAction.Add -> add(action.documentId)
            is MergeAction.Remove -> changed { it.copy(entries = it.entries.filterIndexed { i, _ -> i != action.index }) }
            is MergeAction.Move -> move(action.index, action.delta)
            is MergeAction.SetRange -> edit(action.index) { it.copy(range = action.range) }
            is MergeAction.SetKeepBookmarks -> edit(action.index) { it.copy(keepBookmarks = action.keep) }
            is MergeAction.Unlock -> unlock(action.index, action.password)
            is MergeAction.SetOutputTitle -> changed { it.copy(outputTitle = action.title) }
            is MergeAction.SetBookmarkEachFile -> changed { it.copy(bookmarkEachFile = action.value) }
            MergeAction.Merge -> merge()
            MergeAction.DismissMessage -> screen.update { it.copy(errorKey = null) }
        }
    }

    /** Changes the merge's form or list. A merge written before the change is out of date, so its Done card goes. */
    private fun changed(change: (MergeUiState) -> MergeUiState) {
        screen.update { change(it).copy(resultDocumentId = null) }
    }

    private fun start(action: MergeAction.Start) {
        if (started) return
        started = true
        defaultTitle = action.defaultTitle
        if (screen.value.outputTitle.isEmpty()) screen.update { it.copy(outputTitle = action.defaultTitle) }
        val initial = action.initialDocumentId ?: return
        if (screen.value.entries.none { it.documentId == initial }) add(initial)
    }

    private fun add(documentId: DocumentId) {
        if (screen.value.entries.any { it.documentId == documentId }) return
        // Marked before the lookup starts, so a second tap does not add the document twice.
        if (!adding.add(documentId)) return
        viewModelScope.launch {
            try {
                val document = tools.document(documentId) ?: return@launch
                val cover = document.coverThumbPath
                val entry = when (val result = tools.inspect(documentId, password = null)) {
                    is PdfOpenResult.Opened ->
                        MergeEntry(documentId, document.title, result.info.pageCount, false, null, thumbPath = cover)
                    PdfOpenResult.PasswordRequired -> MergeEntry(documentId, document.title, 0, true, null, thumbPath = cover)
                    PdfOpenResult.WrongPassword -> MergeEntry(documentId, document.title, 0, true, null, thumbPath = cover)
                    is PdfOpenResult.Unreadable -> {
                        screen.update { it.copy(errorKey = result.reasonKey) }
                        return@launch
                    }
                }
                changed { it.copy(entries = it.entries + entry, errorKey = null) }
            } finally {
                adding.remove(documentId)
            }
        }
    }

    private fun move(index: Int, delta: Int) {
        val entries = screen.value.entries
        if (index !in entries.indices) return
        val target = (index + delta).coerceIn(0, entries.lastIndex)
        if (target == index) return
        changed { current ->
            current.copy(entries = current.entries.toMutableList().apply { add(target, removeAt(index)) })
        }
    }

    private fun edit(index: Int, change: (MergeEntry) -> MergeEntry) {
        changed { current ->
            if (index !in current.entries.indices) {
                current
            } else {
                current.copy(entries = current.entries.toMutableList().apply { set(index, change(this[index])) })
            }
        }
    }

    /**
     * Applies [change] to the document [documentId], wherever it is in the list now. An unlock takes time, and the list may have
     * changed while it ran, so the document is found by its id, not by the position it had when the password was typed.
     */
    private fun editDocument(documentId: DocumentId, change: (MergeEntry) -> MergeEntry) {
        changed { current ->
            current.copy(entries = current.entries.map { if (it.documentId == documentId) change(it) else it })
        }
    }

    private fun unlock(index: Int, password: String) {
        val entry = screen.value.entries.getOrNull(index) ?: return
        viewModelScope.launch {
            when (val result = tools.inspect(entry.documentId, password)) {
                is PdfOpenResult.Opened -> editDocument(entry.documentId) {
                    it.copy(pageCount = result.info.pageCount, locked = false, password = password)
                }

                PdfOpenResult.WrongPassword -> screen.update { it.copy(errorKey = REASON_WRONG_PASSWORD) }
                PdfOpenResult.PasswordRequired -> screen.update { it.copy(errorKey = REASON_PASSWORD_REQUIRED) }
                is PdfOpenResult.Unreadable -> screen.update { it.copy(errorKey = result.reasonKey) }
            }
        }
    }

    private fun merge() {
        val current = screen.value
        if (!current.canMerge) return
        val requests = ArrayList<MergeRequest>(current.entries.size)
        for (entry in current.entries) {
            val pages = if (entry.range.isBlank()) {
                (0 until entry.pageCount).toList()
            } else {
                when (val selection = PageRanges.parse(entry.range, entry.pageCount)) {
                    is PageSelection.Parsed -> selection.flattened()
                    is PageSelection.Invalid -> {
                        screen.update { it.copy(errorKey = selection.reasonKey) }
                        return
                    }
                }
            }
            requests += MergeRequest(entry.documentId, entry.password, pages, entry.keepBookmarks)
        }
        val title = current.outputTitle.trim().ifEmpty { defaultTitle }
        screen.update { it.copy(busy = true, errorKey = null, failedWrite = false, progressDone = 0, progressTotal = 0) }
        viewModelScope.launch {
            val result = tools.merge(requests, title, current.bookmarkEachFile) { done, total ->
                screen.update { it.copy(progressDone = done, progressTotal = total) }
            }
            result.onSuccess { document ->
                screen.update { it.copy(busy = false, resultDocumentId = document.id.value) }
            }.onFailure { error ->
                screen.update { it.copy(busy = false, errorKey = error.messageKey, failedWrite = true) }
            }
        }
    }

    companion object {
        const val REASON_WRONG_PASSWORD = "pdf_wrong_password"
        const val REASON_PASSWORD_REQUIRED = "pdf_password_required"
    }
}
